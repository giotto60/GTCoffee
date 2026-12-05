package com.ebarlite

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import java.util.UUID

/**
 * BLE link to a Bookoo scale (Themis Mini / Themis Ultra): weight notifications on 0xFF11, commands on 0xFF12.
 *
 * Weight packet: `03 0B`, then (byte 6) sign '+'/'-', (bytes 7..9) grams × 100 big-endian, (byte 13) battery %.
 * The scale is remembered by address once chosen in Settings, and reconnected to whenever it wakes up.
 */
@SuppressLint("MissingPermission")
class Scale(private val context: Context, private val listener: Listener) {

    enum class State { NOT_SET_UP, CONNECTING, CONNECTED, OFFLINE }

    interface Listener {
        /** Called on the main thread. */
        fun onScaleState(state: State, text: String)

        /** Called on the main thread for every weight notification (about 10 a second). */
        fun onWeight(r: Reading)
    }

    class Reading(val timeMs: Long, val grams: Float, val battery: Int?)
    class Found(val name: String, val address: String, val rssi: Int)

    private val prefs = context.getSharedPreferences("ebarlite", Context.MODE_PRIVATE)
    private val thread = HandlerThread("scale").apply { start() }
    private val handler = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())

    private var gatt: BluetoothGatt? = null
    private var command: BluetoothGattCharacteristic? = null
    private var wanted = false
    private var failures = 0
    private var lastDataAt = 0L
    @Volatile var state = State.NOT_SET_UP
        private set
    @Volatile var battery: Int? = null
        private set
    /** The last status text, as shown on the main screen. */
    @Volatile var statusText = "Not set up"
        private set

    val address: String? get() = prefs.getString(KEY_ADDRESS, null)
    val name: String? get() = prefs.getString(KEY_NAME, null)

    /** Connects to the remembered scale, if there is one, and keeps reconnecting. */
    fun start() = handler.post {
        wanted = true
        if (address == null) status(State.NOT_SET_UP, "Not set up") else if (gatt == null) open()
    }

    fun close() = handler.post {
        wanted = false
        stopScanNow()
        teardown()
        thread.quitSafely()
    }

    /** Remembers [f] as the scale to use and connects to it. */
    fun use(f: Found) = handler.post {
        prefs.edit().putString(KEY_ADDRESS, f.address).putString(KEY_NAME, f.name).apply()
        teardown()
        failures = 0
        wanted = true
        open()
    }

    fun forget() = handler.post {
        prefs.edit().remove(KEY_ADDRESS).remove(KEY_NAME).apply()
        teardown()
        status(State.NOT_SET_UP, "Not set up")
    }

    /** Zeroes the scale. Ignored while it is not connected. */
    fun tare() = handler.post { send(TARE) }

    // --- scanning ------------------------------------------------------------------------------

    private var scanCallback: ScanCallback? = null

    /**
     * Looks for Bookoo scales for [seconds]; [onFound] gets each one once, [onDone] gets null or an error. Main thread.
     * Needs BLUETOOTH_SCAN (Android 12+) or location permission with Location turned on (Android 11 and older).
     */
    fun scan(seconds: Int, onFound: (Found) -> Unit, onDone: (String?) -> Unit) = handler.post {
        stopScanNow()
        val scanner = adapter()?.takeIf { it.isEnabled }?.bluetoothLeScanner
        if (scanner == null) {
            main.post { onDone("Bluetooth is off") }
            return@post
        }
        val seen = HashSet<String>()
        val cb = object : ScanCallback() {
            override fun onScanResult(type: Int, r: ScanResult) {
                val n = r.scanRecord?.deviceName ?: r.device.name ?: ""
                val bookoo = n.contains("BOOKOO", ignoreCase = true) ||
                    r.scanRecord?.serviceUuids?.contains(ParcelUuid(SERVICE)) == true
                if (!bookoo || !seen.add(r.device.address)) return
                val f = Found(n.ifEmpty { "Bookoo scale" }, r.device.address, r.rssi)
                main.post { onFound(f) }
            }

            override fun onScanFailed(errorCode: Int) {
                scanCallback = null
                main.post { onDone("Search failed (error $errorCode)") }
            }
        }
        try {
            scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), cb)
        } catch (e: SecurityException) {
            main.post { onDone("No permission to search for Bluetooth devices") }
            return@post
        }
        scanCallback = cb
        handler.postDelayed({
            if (scanCallback === cb) {
                stopScanNow()
                main.post { onDone(null) }
            }
        }, seconds * 1000L)
    }

    fun stopScan() = handler.post { stopScanNow() }

    private fun stopScanNow() {
        val cb = scanCallback ?: return
        scanCallback = null
        try { adapter()?.bluetoothLeScanner?.stopScan(cb) } catch (_: Exception) {}
    }

    // --- connection ----------------------------------------------------------------------------

    private fun adapter() = context.getSystemService(BluetoothManager::class.java)?.adapter

    private fun open() {
        val addr = address ?: return status(State.NOT_SET_UP, "Not set up")
        val adapter = adapter()
        if (adapter == null || !adapter.isEnabled) {
            status(State.OFFLINE, "Bluetooth is off")
            retryLater()
            return
        }
        status(State.CONNECTING, if (failures < 2) "Connecting…" else "Off")
        gatt = try {
            adapter.getRemoteDevice(addr).connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE, BluetoothDevice.PHY_LE_1M_MASK, handler)
        } catch (e: Exception) {
            null
        }
        if (gatt == null) retryLater()
        // A connect attempt to a scale that is asleep can hang without a callback; give up on it after a while.
        handler.removeCallbacks(connectTimeout)
        handler.postDelayed(connectTimeout, CONNECT_TIMEOUT_MS)
    }

    private val connectTimeout = Runnable {
        if (state != State.CONNECTED && gatt != null) {
            teardown()
            failures++
            status(State.OFFLINE, "Off")
            retryLater()
        }
    }

    /** No weight for a while on an open link: the scale went to sleep without saying so. */
    private val watchdog = object : Runnable {
        override fun run() {
            if (state == State.CONNECTED && SystemClock.elapsedRealtime() - lastDataAt > STALE_MS) {
                teardown()
                status(State.OFFLINE, "Reconnecting…")
                retryLater()
            } else if (state == State.CONNECTED) handler.postDelayed(this, 1000)
        }
    }

    private fun teardown() {
        handler.removeCallbacks(connectTimeout)
        handler.removeCallbacks(watchdog)
        command = null
        battery = null
        gatt?.let { try { it.disconnect(); it.close() } catch (_: Exception) {} }
        gatt = null
    }

    private fun retryLater() {
        // quick retries at first, then every 10 s while the scale is off
        val delay = if (failures < 3) 2000L else 10_000L
        if (wanted) handler.postDelayed({ if (wanted && gatt == null && address != null) open() }, delay)
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, st: Int, newState: Int) {
            if (g !== gatt) return
            if (newState == BluetoothProfile.STATE_CONNECTED && st == BluetoothGatt.GATT_SUCCESS) {
                g.discoverServices()
            } else {
                val wasConnected = state == State.CONNECTED
                teardown()
                failures++
                status(State.OFFLINE, if (wasConnected) "Reconnecting…" else "Off")
                retryLater()
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, st: Int) {
            val service = g.getService(SERVICE)
            val weight = service?.getCharacteristic(WEIGHT)
            command = service?.getCharacteristic(COMMAND)
            if (weight == null) {
                status(State.OFFLINE, "Not a Bookoo scale?")
                g.disconnect()
                return
            }
            g.setCharacteristicNotification(weight, true)
            val d = weight.getDescriptor(CCCD)
            @Suppress("DEPRECATION")
            if (d == null) onSubscribed()
            else if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            else {
                d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                g.writeDescriptor(d)
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, st: Int) = onSubscribed()

        @Deprecated("Used below API 33")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            onData(c, c.value ?: return)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) = onData(c, value)
    }

    private fun onSubscribed() {
        handler.removeCallbacks(connectTimeout)
        failures = 0
        lastDataAt = SystemClock.elapsedRealtime()
        status(State.CONNECTED, "Connected")
        handler.postDelayed(watchdog, 1000)
    }

    private fun onData(c: BluetoothGattCharacteristic, d: ByteArray) {
        if (c.uuid != WEIGHT || d.size < 10 || d[0] != 0x03.toByte() || d[1] != 0x0B.toByte()) return
        val raw = ((d[7].toInt() and 0xFF) shl 16) or ((d[8].toInt() and 0xFF) shl 8) or (d[9].toInt() and 0xFF)
        val grams = (if (d[6] == '-'.code.toByte()) -raw else raw) / 100f
        val b = if (d.size >= 14) (d[13].toInt() and 0xFF).takeIf { it in 0..100 } else null
        val now = SystemClock.elapsedRealtime()
        lastDataAt = now
        if (b != battery) {
            battery = b
            status(State.CONNECTED, "Connected")
        }
        val r = Reading(now, grams, b)
        main.post { listener.onWeight(r) }
    }

    @Suppress("DEPRECATION")
    private fun send(frame: ByteArray) {
        val g = gatt ?: return
        val c = command ?: return
        if (state != State.CONNECTED) return
        val type = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(c, frame, type)
        else {
            c.writeType = type
            c.value = frame
            g.writeCharacteristic(c)
        }
    }

    private fun status(s: State, text: String) {
        state = s
        statusText = text
        main.post { listener.onScaleState(s, text) }
    }

    companion object {
        const val KEY_ADDRESS = "scale_address"
        const val KEY_NAME = "scale_name"
        const val CONNECT_TIMEOUT_MS = 12_000L
        const val STALE_MS = 4_000L

        val SERVICE: UUID = UUID.fromString("00000ffe-0000-1000-8000-00805f9b34fb")
        val WEIGHT: UUID = UUID.fromString("0000ff11-0000-1000-8000-00805f9b34fb")
        val COMMAND: UUID = UUID.fromString("0000ff12-0000-1000-8000-00805f9b34fb")
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        val TARE = byteArrayOf(0x03, 0x0A, 0x01, 0x00, 0x00, 0x08)
    }
}
