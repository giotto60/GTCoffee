package com.ebarlite

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import java.util.ArrayDeque
import java.util.UUID

/**
 * BLE link to the Wendougee E-Bar: Modbus RTU frames over a Telink serial characteristic.
 * See docs/protocol.md for how this was worked out.
 *
 * Only one Modbus request is ever in flight (the machine answers them one at a time);
 * as soon as a reply arrives the next request goes out, so status polling runs as fast
 * as the BLE link and the machine allow.
 */
@SuppressLint("MissingPermission")
class Machine(private val context: Context, private val listener: Listener) {

    interface Listener {
        /** Called on the main thread. */
        fun onConnection(connected: Boolean, text: String)

        /** Called on the main thread for every status poll. */
        fun onSample(s: Sample)
    }

    class Sample(
        val timeMs: Long,
        val brewing: Boolean,
        val shotSeconds: Float,
        val steamTemp: Float,
        val brewTemp: Float,
        val pressureBar: Float,
        val waterMl: Float,
        /** Counter at +13 that ended at 22 when the pump total was 68 — assumed to be what reached the cup. */
        val cupMl: Float,
        /** Pump flow in whole ml/s from the machine's flow meter (register +18). */
        val pumpFlow: Float,
        val raw: IntArray,
        val pollHz: Float,
    )

    private class Request(
        val frame: ByteArray,
        val onFail: (() -> Unit)? = null,
        val onReply: ((ByteArray) -> Unit)? = null,
    )

    private val prefs = context.getSharedPreferences("ebarlite", Context.MODE_PRIVATE)

    private val thread = HandlerThread("machine").apply { start() }
    private val handler = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())

    private var gatt: BluetoothGatt? = null
    private var modbusChar: BluetoothGattCharacteristic? = null
    private var auxChar: BluetoothGattCharacteristic? = null
    private var ready = false
    private var wanted = false

    // Setup steps that must run one GATT operation at a time (CCCD writes, handshake writes).
    private val setupSteps = ArrayDeque<() -> Unit>()

    private val commands = ArrayDeque<Request>()
    private var inFlight: Request? = null
    private val rx = ByteArray(512)
    private var rxLen = 0
    private var pollCount = 0L
    private var nextPollAt = 0L
    private var coilDue = false
    private val pollTick = Runnable { pump() }
    private var brewing = false

    private var hzWindowStart = 0L
    private var hzCount = 0
    private var pollHz = 0f

    private val timeout = Runnable {
        inFlight?.onFail?.invoke()
        inFlight = null
        rxLen = 0
        pump()
    }

    fun connect() = handler.post {
        wanted = true
        openGatt()
    }

    fun close() = handler.post {
        wanted = false
        teardown()
        thread.quitSafely()
    }

    /**
     * The app, not the machine, stores profiles: the whole profile is written right before every shot.
     * Segment blocks the machine still holds from a longer earlier profile are blanked (a block with 0 s is skipped).
     */
    fun startShot(profile: Profile) = handler.post {
        val blocks = maxOf(MIN_BLOCKS, profile.segments.size, prefs.getInt(KEY_BLOCKS, 0))
        for ((addr, values) in profile.registerBlocks(blocks)) commands.add(Request(Modbus.writeRegisters(SLAVE, addr, values)))
        prefs.edit().putInt(KEY_BLOCKS, maxOf(MIN_BLOCKS, profile.segments.size)).apply()
        commands.add(Request(Modbus.writeRegister(SLAVE, 0x0057, 2)))
        pressBrewButton()
        pump()
    }

    fun stopShot() = handler.post {
        pressBrewButton()
        pump()
    }

    /**
     * Stops the shot only if the machine says it is still running. The brew button is a toggle, so pulsing it after the
     * machine has already stopped would start a new shot; the flag is therefore read fresh, not taken from the last poll.
     */
    fun stopShotIfBrewing() = handler.post {
        commands.add(Request(Modbus.readCoils(SLAVE, 0x00B6, 1)) { r ->
            val running = (r[3].toInt() and 1) != 0
            android.util.Log.d("Machine", "end of profile: machine reports brewing=$running")
            if (running) pressBrewButton()   // runs on this thread; pump() follows in onNotify and sends it next
        })
        pump()
    }

    /** Reads boiler target temperatures (°C); both values are null if the machine didn't answer. */
    fun readTargets(onResult: (brew: Int?, steam: Int?) -> Unit) = readRegisters(REG_STEAM_TARGET, 2) { regs ->
        onResult(regs?.get(1), regs?.get(0))
    }

    /** Reads [count] holding registers; [onResult] gets null if the machine didn't answer. Called on the main thread. */
    fun readRegisters(addr: Int, count: Int, onResult: (IntArray?) -> Unit) = handler.post {
        commands.add(Request(Modbus.readRegisters(SLAVE, addr, count), onFail = { main.post { onResult(null) } }) { r ->
            val regs = IntArray((r[2].toInt() and 0xFF) / 2) { i ->
                ((r[3 + 2 * i].toInt() shl 8) or (r[4 + 2 * i].toInt() and 0xFF)).toShort().toInt()
            }
            main.post { onResult(regs) }
        })
        pump()
    }

    fun setTargets(brew: Int?, steam: Int?) = handler.post {
        brew?.let { commands.add(Request(Modbus.writeRegisters(SLAVE, REG_BREW_TARGET, intArrayOf(it)))) }
        steam?.let { commands.add(Request(Modbus.writeRegisters(SLAVE, REG_STEAM_TARGET, intArrayOf(it)))) }
        pump()
    }

    /** The brew button is a coil that the app pulses on then off; the same pulse starts and stops a shot. */
    private fun pressBrewButton() {
        commands.add(Request(Modbus.writeCoil(SLAVE, 0x0096, true)))
        commands.add(Request(Modbus.writeCoil(SLAVE, 0x0096, false)))
    }

    // --- connection -------------------------------------------------------------------------

    private fun openGatt() {
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null || !adapter.isEnabled) {
            status(false, "Bluetooth is off")
            retryLater()
            return
        }
        if (!BluetoothAdapter.checkBluetoothAddress(ADDRESS)) {
            status(false, "No machine address: set machine.address in machine.properties and rebuild")
            return
        }
        status(false, "Connecting…")
        val device = adapter.getRemoteDevice(ADDRESS)
        gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE, BluetoothDevice.PHY_LE_1M_MASK, handler)
    }

    private fun teardown() {
        ready = false
        handler.removeCallbacks(timeout)
        handler.removeCallbacks(pollTick)
        inFlight = null
        commands.clear()
        setupSteps.clear()
        rxLen = 0
        gatt?.close()
        gatt = null
    }

    private fun retryLater() {
        if (wanted) handler.postDelayed({ if (wanted && gatt == null) openGatt() }, 2000)
    }

    private fun nextSetupStep() {
        val step = setupSteps.pollFirst()
        if (step != null) step() else onReady()
    }

    private fun onReady() {
        ready = true
        status(true, "Connected")
        pump()
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, st: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && st == BluetoothGatt.GATT_SUCCESS) {
                status(false, "Discovering…")
                g.discoverServices()
            } else {
                teardown()
                status(false, "Reconnecting…")
                retryLater()
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, st: Int) {
            val chars = g.services.flatMap { it.characteristics }
            modbusChar = chars.firstOrNull { it.uuid == MODBUS }
            auxChar = chars.firstOrNull { it.uuid == AUX }
            if (modbusChar == null) {
                status(false, "Not an E-Bar? Modbus characteristic missing")
                g.disconnect()
                return
            }
            g.requestMtu(200)
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, st: Int) {
            // Shortest connection interval Android offers (7.5–15 ms) for the fastest round trips.
            g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
            setupSteps.clear()
            setupSteps.add { enableNotify(g, modbusChar!!) }
            auxChar?.let { aux ->
                setupSteps.add { enableNotify(g, aux) }
                // Replay of the original app's connect handshake on the aux channel.
                for (frame in HANDSHAKE) setupSteps.add { write(g, aux, frame) }
            }
            nextSetupStep()
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, st: Int) = nextSetupStep()

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, st: Int) {
            if (!ready) nextSetupStep()
        }

        @Deprecated("Used below API 33")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            onNotify(c, c.value ?: return)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) =
            onNotify(c, value)
    }

    @Suppress("DEPRECATION")
    private fun enableNotify(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
        g.setCharacteristicNotification(c, true)
        val d = c.getDescriptor(CCCD) ?: return nextSetupStep()
        if (Build.VERSION.SDK_INT >= 33) {
            g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
        } else {
            d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            g.writeDescriptor(d)
        }
    }

    @Suppress("DEPRECATION")
    private fun write(g: BluetoothGatt, c: BluetoothGattCharacteristic, data: ByteArray): Boolean {
        val type = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        return if (Build.VERSION.SDK_INT >= 33) {
            g.writeCharacteristic(c, data, type) == BluetoothGatt.GATT_SUCCESS
        } else {
            c.writeType = type
            c.value = data
            g.writeCharacteristic(c)
        }
    }

    // --- Modbus request loop ------------------------------------------------------------------

    private fun pump() {
        if (!ready || inFlight != null) return
        val g = gatt ?: return
        val c = modbusChar ?: return
        val req = commands.peekFirst() ?: run {
            val wait = if (coilDue) 0L else nextPollAt - SystemClock.elapsedRealtime()
            if (wait > 0) {
                handler.removeCallbacks(pollTick)
                handler.postDelayed(pollTick, wait)
                return
            }
            nextPoll()
        }
        rxLen = 0
        if (!write(g, c, req.frame)) {
            // Stack busy with a previous write; try again very shortly.
            handler.postDelayed({ pump() }, 3)
            return
        }
        if (req === commands.peekFirst()) commands.pollFirst()
        inFlight = req
        handler.postDelayed(timeout, TIMEOUT_MS)
    }

    /**
     * Status is read 5 times a second like the official app (the whole block each time); the brewing flag is read
     * straight after every second status read. Commands (start, stop, settings) never wait for the poll timer.
     */
    private fun nextPoll(): Request {
        if (coilDue) {
            coilDue = false
            return Request(Modbus.readCoils(SLAVE, 0x00B6, 1)) { r -> brewing = (r[3].toInt() and 1) != 0 }
        }
        pollCount++
        coilDue = pollCount % 2 == 0L
        nextPollAt = SystemClock.elapsedRealtime() + POLL_INTERVAL_MS
        return Request(Modbus.readRegisters(SLAVE, STATUS_BASE, STATUS_COUNT), onReply = ::onStatus)
    }

    private fun onNotify(c: BluetoothGattCharacteristic, value: ByteArray) {
        if (c.uuid != MODBUS) return
        if (rxLen + value.size > rx.size) rxLen = 0
        System.arraycopy(value, 0, rx, rxLen, value.size)
        rxLen += value.size

        val expected = Modbus.expectedLength(rx, rxLen) ?: return
        if (expected < 0 || rxLen < expected) {
            if (expected < 0) rxLen = 0
            return
        }
        val frame = rx.copyOf(expected)
        rxLen = 0
        val req = inFlight ?: return
        if (!Modbus.crcOk(frame) || !Modbus.answers(req.frame, frame)) return // stray/late reply: keep waiting
        handler.removeCallbacks(timeout)
        inFlight = null
        req.onReply?.invoke(frame)
        pump()
    }

    private fun onStatus(r: ByteArray) {
        val regs = IntArray((r[2].toInt() and 0xFF) / 2) { i ->
            ((r[3 + 2 * i].toInt() shl 8) or (r[4 + 2 * i].toInt() and 0xFF)).toShort().toInt()
        }
        if (regs.size != STATUS_COUNT) return
        val now = SystemClock.elapsedRealtime()
        hzCount++
        if (now - hzWindowStart >= 1000) {
            pollHz = hzCount * 1000f / (now - hzWindowStart)
            hzWindowStart = now
            hzCount = 0
        }
        val s = Sample(
            timeMs = now,
            brewing = brewing,
            shotSeconds = regs[1] / 10f,
            steamTemp = regs[4] / 10f,
            brewTemp = regs[5] / 10f,
            pressureBar = regs[6] / 10f,
            waterMl = regs[7].toFloat(),
            cupMl = regs[13].toFloat(),
            pumpFlow = regs[18].toFloat(),
            raw = regs,
            pollHz = pollHz,
        )
        main.post { listener.onSample(s) }
    }

    private fun status(connected: Boolean, text: String) = main.post { listener.onConnection(connected, text) }

    companion object {
        /** Your machine's Bluetooth address, from machine.properties (git-ignored). */
        val ADDRESS: String = BuildConfig.MACHINE_ADDRESS

        val MODBUS: UUID = UUID.fromString("00010203-0405-0607-0809-0a0b0c0d2b10")
        val AUX: UUID = UUID.fromString("00010203-0405-0607-0809-0a0b0c0d2c10")
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        const val SLAVE = 1
        const val STATUS_BASE = 0x057C
        const val REG_STEAM_TARGET = 0x0008
        const val REG_BREW_TARGET = 0x0009
        const val STATUS_COUNT = 20
        const val MIN_BLOCKS = 4              // the original app always wrote four segment blocks
        const val KEY_BLOCKS = "blocks_written"
        const val TIMEOUT_MS = 400L
        const val POLL_INTERVAL_MS = 200L

        /**
         * Frames the original app sends on the aux channel right after connecting: `FF 55 FF FF <cmd> 00 <len> <data> <sum>`,
         * where sum = (all bytes + 1) mod 256. Command 04 carries a 10-character ID of the machine (or its pairing), which
         * comes from machine.properties; it is left out when not set.
         */
        val HANDSHAKE: List<ByteArray> = listOfNotNull(
            aux(0x8C, byteArrayOf(0)),
            BuildConfig.MACHINE_BIND_CODE.takeIf { it.isNotEmpty() }?.let { aux(0x04, it.toByteArray(Charsets.US_ASCII)) },
            aux(0x9A, byteArrayOf()),
            aux(0x07, byteArrayOf(1)),
        )

        private fun aux(cmd: Int, data: ByteArray): ByteArray {
            val head = byteArrayOf(0xFF.toByte(), 0x55, 0xFF.toByte(), 0xFF.toByte(), cmd.toByte(), 0, data.size.toByte())
            val body = head + data
            return body + ((body.sumOf { it.toInt() and 0xFF } + 1) and 0xFF).toByte()
        }
    }
}
