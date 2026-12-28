package com.cardesk.launcher.vehicle.signal

import com.cardesk.launcher.vehicle.leap.PrivilegeBridge
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL

/** C11CarTool ActiveLink v1. Only invalidates the display cache. No callbacks or vehicle writes. */
internal class PrivilegeStream(
    private val open: (URL) -> HttpURLConnection = { it.openConnection(Proxy.NO_PROXY) as HttpURLConnection },
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private val base = "http://${PrivilegeBridge.HOST}:${PrivilegeBridge.PORT}/api/link/"

    private fun connection(path: String) = open(URL(base + path)).apply {
        instanceFollowRedirects = false
        useCaches = false
        connectTimeout = 1_200
        readTimeout = 1_500
    }

    private fun post(path: String, body: JSONObject): JSONObject {
        val conn = connection(path)
        try {
            val payload = body.put("token", PrivilegeBridge.token()).toString().toByteArray()
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setFixedLengthStreamingMode(payload.size)
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.outputStream.use { it.write(payload) }
            check(conn.responseCode == 200)
            val result = conn.inputStream.bufferedReader().use { reader ->
                val text = StringBuilder()
                val chunk = CharArray(1024)
                while (true) {
                    val n = reader.read(chunk)
                    if (n < 0) break
                    check(text.length + n <= 16384)
                    text.append(chunk, 0, n)
                }
                JSONObject(text.toString())
            }
            check(result.opt("success") == true)
            return result
        } finally {
            conn.disconnect()
        }
    }

    /** A single foreground session. A fresh hello always causes a snapshot, never event replay. */
    fun listen(pkg: String, visible: () -> Boolean, hint: () -> Unit) {
        if (!visible()) return
        val subscriptions = JSONArray()
        for (topic in listOf("signal.turn", "signal.gear")) {
            subscriptions.put(JSONObject().put("topic", topic).put("mode", "edge"))
        }
        subscriptions.put(JSONObject().put("topic", "telemetry.vehicle").put("mode", "continuous")
            .put("rateHz", 1).put("fields", JSONArray().put("speed").put("steeringAngle")))
        val registered = post("register", JSONObject().put("appId", "$pkg.display")
            .put("package", pkg).put("subscriptions", subscriptions))
        val id = registered.getString("clientId")
        val session = registered.getString("sessionToken")
        check(id.matches(Regex("[0-9a-fA-F]{16}")) && session.matches(Regex("[0-9a-fA-F]{32}")))
        val identity = JSONObject().put("clientId", id).put("sessionToken", session)
        try {
            val epoch = registered.getString("epoch")
            fun renewal(reply: JSONObject): Long {
                check(reply.getString("protocol") == "c11-link/1" && reply.getString("epoch") == epoch)
                check(reply.getString("clientId") == id && reply.getString("sessionToken") == session)
                val delay = reply.getLong("renewAfterMs")
                check(delay in 1000L..60000L && delay < reply.getLong("leaseTtlMs"))
                return clock() + delay
            }
            var renewAt = renewal(registered)
            if (!visible()) return
            // Never follow a server-supplied URL or forward the token to another host.
            val conn = connection("stream?t=${PrivilegeBridge.token()}&clientId=$id&sessionToken=$session")
            try {
                conn.readTimeout = 13_000 // Server sends a ping every 10 s when idle.
                conn.setRequestProperty("Accept", "text/event-stream")
                check(conn.responseCode == 200 && conn.contentType?.substringBefore(';') == "text/event-stream")
                conn.inputStream.bufferedReader().use { reader ->
                    var ready = false
                    var lastSeq = -1L
                    var speed: Double? = null
                    var angle: Double? = null
                    val line = StringBuilder()
                    while (true) {
                        val ch = reader.read()
                        if (ch == -1) throw IOException("SSE closed")
                        if (ch != 10) {
                            check(line.length < 65536)
                            line.append(ch.toChar())
                            continue
                        }
                        val raw = line.toString().trimEnd('\r')
                        line.setLength(0)
                        if (!visible()) return
                        val due = clock() >= renewAt
                        if (due) renewAt = renewal(post("register", identity))
                        // The upstream writer emits exactly one JSON data line per frame.
                        if (!raw.startsWith("data:")) continue
                        val frame = JSONObject(raw.substring(5).trim())
                        val type = frame.getString("type")
                        if (!ready) {
                            check(type == "hello" && frame.getString("protocol") == "c11-link/1")
                            check(frame.getString("epoch") == epoch && frame.getString("clientId") == id)
                            lastSeq = frame.getLong("latestSeq")
                            ready = true
                            hint()
                            continue
                        }
                        when (type) {
                            "lease_expired" -> throw IOException("Lease expired")
                            "lease_expiring" -> if (!due) renewAt = renewal(post("register", identity))
                            "event" -> {
                                val seq = frame.getLong("seq")
                                if (seq <= lastSeq) continue
                                lastSeq = seq
                                when (frame.optString("topic")) {
                                    "signal.turn", "signal.gear" -> hint()
                                }
                            }
                            "telemetry" -> {
                                if (frame.optString("topic") != "telemetry.vehicle") continue
                                val data = frame.getJSONObject("data")
                                val nextSpeed = (data.opt("speed") as? Number)?.toDouble()
                                val nextAngle = (data.opt("steeringAngle") as? Number)?.toDouble()
                                if (nextSpeed != speed || nextAngle != angle) hint()
                                speed = nextSpeed
                                angle = nextAngle
                            }
                        }
                    }
                }
            } finally {
                conn.disconnect()
            }
        } finally {
            // The base also expires the lease if it disappears before cleanup.
            runCatching { post("unregister", identity) }
        }
    }
}
