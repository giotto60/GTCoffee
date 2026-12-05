package com.ebarlite

import android.content.Context
import android.os.Handler
import android.os.Looper
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * Grind values from Home Assistant: one helper per shot button, `input_number.coffee_grind` (Normal) and
 * `input_number.decaf_grind` (Decaf) unless changed in the profile screen (see [ButtonSettings]).
 * They are read over REST on connect and then kept current over the WebSocket `state_changed` feed;
 * after any disconnect it reconnects with backoff and re-reads both. The access token lives encrypted
 * (see [Secrets]) and is only ever sent in the Authorization header / WebSocket auth message.
 */
class HaGrind(context: Context, private val onChange: () -> Unit) : GrindProvider {

    private val prefs = context.getSharedPreferences("ebarlite", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private val socketClient = OkHttpClient.Builder().pingInterval(30, TimeUnit.SECONDS).readTimeout(0, TimeUnit.SECONDS).build()
    private val restClient = socketClient.newBuilder().pingInterval(0, TimeUnit.SECONDS).callTimeout(8, TimeUnit.SECONDS).build()

    private val buttons = ButtonSettings(context)
    private val values = HashMap<String, Int?>()   // entity id -> value
    override var live = false
        private set

    var status = "Not configured"
        private set
    var statusListener: ((String) -> Unit)? = null

    private var running = false
    private var generation = 0          // bumped on every (re)connect so callbacks from old sockets are ignored
    private var socket: WebSocket? = null
    private var backoffMs = BACKOFF_MIN_MS
    private val reconnect = Runnable { connect() }

    val url: String get() = prefs.getString(KEY_URL, DEFAULT_URL) ?: DEFAULT_URL
    val hasToken: Boolean get() = token() != null

    override fun grindFor(button: ShotButton): Int? = buttons.grindEntity(button)?.let { values[it] }

    private fun entities(): List<String> = ShotButton.values().mapNotNull { buttons.grindEntity(it) }.distinct()

    /** A button's helper changed: read the new one now rather than waiting for it to change. */
    fun buttonsChanged() {
        if (live) {
            refreshAll(generation)
            setLive(true, "Connected")
        }
        onChange()
    }

    // --- configuration ----------------------------------------------------------------------

    /** Saves the address and, if [newToken] is not blank, replaces the stored token; then reconnects. */
    fun save(address: String, newToken: String?) {
        prefs.edit().putString(KEY_URL, address.trim().trimEnd('/')).apply {
            if (!newToken.isNullOrBlank()) putString(KEY_TOKEN, Secrets.encrypt(newToken.trim()))
        }.apply()
        restart()
    }

    fun forgetToken() {
        prefs.edit().remove(KEY_TOKEN).apply()
        values.clear()
        restart()
        onChange()
    }

    private fun token(): String? = prefs.getString(KEY_TOKEN, null)?.let { Secrets.decrypt(it) }

    // --- lifecycle --------------------------------------------------------------------------

    fun start() {
        running = true
        connect()
    }

    fun stop() {
        running = false
        generation++
        main.removeCallbacks(reconnect)
        socket?.cancel()
        socket = null
    }

    private fun restart() {
        stop()
        backoffMs = BACKOFF_MIN_MS
        start()
    }

    private fun connect() {
        if (!running) return
        val token = token()
        if (token == null) {
            setLive(false, "No token saved")
            return
        }
        val gen = ++generation
        setLive(false, "Connecting to Home Assistant…")
        val request = try {
            Request.Builder().url("$url/api/websocket").build()
        } catch (e: IllegalArgumentException) {
            setLive(false, "That address isn't valid")
            return
        }
        socket = socketClient.newWebSocket(request, object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                val msg = try { JSONObject(text) } catch (e: Exception) { return }
                main.post { if (gen == generation) onMessage(webSocket, msg, token) }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                main.post { if (gen == generation) lost("Can't reach Home Assistant") }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                main.post { if (gen == generation) lost("Disconnected from Home Assistant") }
            }
        })
    }

    private fun onMessage(ws: WebSocket, msg: JSONObject, token: String) {
        when (msg.optString("type")) {
            "auth_required" -> ws.send(JSONObject().put("type", "auth").put("access_token", token).toString())
            "auth_ok" -> {
                backoffMs = BACKOFF_MIN_MS
                ws.send(JSONObject().put("id", 1).put("type", "subscribe_events").put("event_type", "state_changed").toString())
                setLive(true, "Connected")
                refreshAll(generation)
            }
            "auth_invalid" -> {
                generation++   // no retries with a token Home Assistant has refused
                ws.cancel()
                setLive(false, "Home Assistant rejected the token")
            }
            "event" -> {
                val data = msg.optJSONObject("event")?.optJSONObject("data") ?: return
                val entity = data.optString("entity_id")
                if (entity in entities()) {
                    val state = data.optJSONObject("new_state")?.optString("state")
                    update(entity, parse(state))
                }
            }
        }
    }

    private fun lost(reason: String) {
        generation++    // ignore anything else the dead socket or an in-flight REST call reports
        socket = null
        setLive(false, "$reason, retrying in ${backoffMs / 1000} s")
        main.removeCallbacks(reconnect)
        main.postDelayed(reconnect, backoffMs)
        backoffMs = (backoffMs * 2).coerceAtMost(BACKOFF_MAX_MS)
    }

    // --- values -----------------------------------------------------------------------------

    /** Reads every button's entity over REST (done after every (re)connect so nothing missed while offline is lost). */
    private fun refreshAll(gen: Int) {
        val token = token() ?: return
        for (entity in entities()) {
            val request = Request.Builder().url("$url/api/states/$entity").header("Authorization", "Bearer $token").build()
            restClient.newCall(request).enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: IOException) = Unit

                override fun onResponse(call: okhttp3.Call, response: Response) {
                    response.use {
                        val state = if (it.isSuccessful) try { JSONObject(it.body?.string() ?: "").optString("state") } catch (e: Exception) { null } else null
                        main.post { if (gen == generation) update(entity, parse(state)) }
                    }
                }
            })
        }
    }

    /** "24.0" -> 24; "unavailable", "unknown" or anything else -> null. */
    private fun parse(state: String?): Int? = state?.toDoubleOrNull()?.roundToInt()

    private fun update(entity: String, value: Int?) {
        values[entity] = value
        setLive(true, "Connected")
    }

    private fun setLive(isLive: Boolean, text: String) {
        val grinds = ShotButton.values().filter { buttons.grindEntity(it) != null }
            .joinToString("") { " · ${buttons.label(it)} ${grindFor(it) ?: "–"}" }
        val shown = if (isLive) "$text$grinds" else text
        val changed = live != isLive || status != shown
        live = isLive
        status = shown
        if (changed) {
            statusListener?.invoke(shown)
            onChange()
        }
    }

    private companion object {
        const val KEY_URL = "ha_url"
        const val KEY_TOKEN = "ha_token_enc"
        val DEFAULT_URL: String = BuildConfig.HA_DEFAULT_URL   // from machine.properties
        const val BACKOFF_MIN_MS = 2_000L
        const val BACKOFF_MAX_MS = 60_000L
    }
}
