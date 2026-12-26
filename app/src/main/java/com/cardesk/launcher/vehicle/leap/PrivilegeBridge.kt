package com.cardesk.launcher.vehicle.leap

import android.os.SystemClock
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Existing optional local C11Privilege transport. Protocol reachability is not authorization.
 * No raw server bodies, request URLs or authentication values may enter diagnostics.
 * Never initiate a new write route after an authorization denial or uncertain dispatch. */
object PrivilegeBridge {

    const val HOST = "127.0.0.1"
    const val PORT = 8092

    /** 在线探测缓存：探测本身是一次 HTTP，不需要每帧做。 */
    private const val PROBE_TTL_MS = 15_000L

    /** `/api/info` 探测超时：本机回环，连不上就是立刻 refused。 */
    private const val PROBE_TIMEOUT_MS = 600

    @Volatile
    private var lastProbeAt = 0L

    @Volatile
    private var probedOnline = false
    private var probeFailure: PrivilegeProtocol.Failure? = null
    @Volatile private var lastWriteOutcome: WriteOutcome? = null

    @Volatile
    var lastError: String = ""
        private set

    /** 最近一次探测到的底座自述（`/api/info` 截一段，诊断页用）。 */
    @Volatile
    var lastInfo: String = "未探测"
        private set

    /** 命令泵一次只让一条命令在跑：并发写 `/sdcard/.c/c_<seq>.sh` 会互相覆盖。 */
    private val execLock = Any()

    // ------------------------------------------------------------------ token

    /** `yyyyMMdd`（车机本地时区）。 */
    private fun today(now: Long = System.currentTimeMillis()): String =
        SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(now))

    /** 每日 token（见类头注释）。 */
    private fun token(day: String = today()): String {
        val seed = ("c11suite|" + day).toByteArray(Charsets.UTF_8)
        var h = FNV_OFFSET_BASIS
        for (b in seed) {
            h = h xor (b.toLong() and 0xFF)
            h *= FNV_PRIME
        }
        val digest = runCatching { MessageDigest.getInstance("SHA-256").digest(seed) }.getOrNull()
        var h2 = 0L
        if (digest != null) {
            // 小端：d[0] 在最低字节。
            for (i in 7 downTo 0) h2 = (h2 shl 8) or (digest[i].toLong() and 0xFF)
        }
        val hex = String.format(Locale.US, "%016X", h xor h2)
        return "c11" + hex.substring(2, 14)
    }

    private const val FNV_OFFSET_BASIS = -3750763034362895579L // 14695981039346656037 的有符号形式
    private const val FNV_PRIME = 1099511628211L

    // ------------------------------------------------------------------ 探测

    /** Read-only probe: matching protocol/reachability is not an authorization or a trusted identity. */
    @Synchronized
    fun online(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (lastProbeAt != 0L && now >= lastProbeAt && now - lastProbeAt < PROBE_TTL_MS) return probedOnline
        val reply = requestDetail("/api/info", emptyMap(), PROBE_TIMEOUT_MS, authenticated = false)
        val info = reply.json
        val valid = info != null && PrivilegeProtocol.infoMatches(
            info.opt("success"), info.opt("app"), info.opt("pid"), info.opt("port"), PORT
        ) && info.optJSONObject("endpoints")?.has("state") == true
        probedOnline = valid
        probeFailure = if (valid) null else reply.failure ?: PrivilegeProtocol.Failure.INVALID
        lastProbeAt = SystemClock.elapsedRealtime()
        lastInfo = if (valid) "底座协议响应已确认，授权独立判断" else "底座响应未确认"
        lastError = probeFailure?.label.orEmpty()
        return valid
    }

    /** Only a definitely absent service permits selection of a previously allowed other route. */
    @Synchronized
    internal fun writePreflight(): WriteOutcome? =
        if (online()) null else PrivilegeProtocol.preflightFailure(probeFailure)

    /** Diagnostics contain only local fixed labels, never response bodies, URLs or credentials. */
    fun statusLine(): String {
        val state = if (online()) "在线（协议已确认，授权及执行效果需独立判断）"
            else "未连接（" + lastError.ifEmpty { "不可用" } + "）"
        val write = when (lastWriteOutcome) {
            WriteOutcome.ACCEPTED -> "已接受，效果待确认"
            WriteOutcome.NOT_DISPATCHED -> "未派发"
            WriteOutcome.DENIED -> "授权被拒绝"
            WriteOutcome.UNCONFIRMED -> "结果未确认"
            null -> "尚无记录"
        }
        return "$state · 最近写入投递：$write"
    }

    private fun recordWrite(outcome: WriteOutcome): WriteOutcome {
        lastWriteOutcome = outcome
        return outcome
    }

    // ------------------------------------------------------------------ 接口

    /**
     * 发一条 SOME/IP 事件 —— **底座快速 UDP 通道**（不带 `native=1`）。
     *
     * 底座服务端直接把 SOME/IP Notify 帧发到车内已知订阅端（`SomeIpPublisher`），
     * 毫秒级返回，不走 `/dev/pubinit`（那条慢，十几秒起）。
     * 用来给「按一下必须马上动」的开关（A/C 制冷 1400 等）兜底；
     * 返回 `sent > 0` 只表示帧发出去了，车端是否执行仍以回读状态为准。
     */
    internal fun someIpPublishQuick(
        event: Int,
        value: String,
        service: Int = 36899,
        timeoutMs: Int = 1_500,
    ): WriteOutcome {
        writePreflight()?.let { return recordWrite(it) }
        val reply = requestDetail(
            "/api/someip",
            linkedMapOf(
                "service" to service.toString(),
                "event" to event.toString(),
                "value" to value,
            ),
            timeoutMs,
        )
        val sent = reply.json?.opt("sent") as? Number
        return recordWrite(PrivilegeProtocol.dispatched(reply.failure, sent != null && sent.toDouble() > 0))
    }

    /** 22 项 `Settings.Global` 车辆/整机信号（档位、故障、红绿灯、座椅、音乐、导航…）。 */
    fun stateSettings(timeoutMs: Int = 2_500): JSONObject? {
        if (!online()) return null
        return request("/api/state", linkedMapOf("source" to "settings"), timeoutMs)
    }

    /** 底座 vsomeip `leap_link` 实时快照（`/api/state?source=live`，须在后台线程调用）。 */
    fun stateLive(timeoutMs: Int = 2_000): JSONObject? {
        if (!online()) return null
        return request("/api/state", linkedMapOf("source" to "live"), timeoutMs)
    }

    /** 实时状态（`what=turn|speed|gear|steering`，来自底座 `VehicleState`）。 */
    fun stateWhat(what: String, timeoutMs: Int = 2_000): JSONObject? {
        if (!online()) return null
        return request("/api/state", linkedMapOf("what" to what), timeoutMs)
    }

    /**
     * 系统 SDK 车辆信息（底座 `/api/vehicle?get=…`）：
     * `vin` / `model` / `location` / `address` / `audio` / `hwaudio` / `logenable` …
     */
    fun vehicleInfo(get: String, timeoutMs: Int = 2_000): JSONObject? {
        if (!online()) return null
        return request("/api/vehicle", linkedMapOf("get" to get), timeoutMs)
    }

    /**
     * 以底座的身份执行一条 shell 命令（DF hook 命令泵，uid=0，不需要 USB 授权）。
     *
     * 串行执行，避免并发请求在底座侧互相覆盖队列文件；HTTP 读超时比命令超时多留 5 秒。
     */
    internal data class CommandReply(val outcome: WriteOutcome, val out: String = "")

    internal fun exec(cmd: String, timeoutMs: Int = 8_000): CommandReply {
        synchronized(execLock) {
            writePreflight()?.let { return CommandReply(recordWrite(it)) }
            val reply = requestDetail(
                "/api/exec",
                linkedMapOf("cmd" to cmd, "timeout" to timeoutMs.toString()),
                timeoutMs + 5_000,
            )
            return CommandReply(
                recordWrite(PrivilegeProtocol.dispatched(reply.failure, reply.json?.opt("out") is String)),
                reply.json?.optString("out").orEmpty(),
            )
        }
    }

    // ------------------------------------------------------------------ HTTP

    private data class Reply(val json: JSONObject? = null, val failure: PrivilegeProtocol.Failure? = null)

    @Synchronized
    private fun failed(reason: PrivilegeProtocol.Failure): Reply {
        // A later caller must re-probe, not reuse a cached positive response after loss/denial.
        probedOnline = false
        probeFailure = reason
        lastProbeAt = 0L
        lastInfo = "底座响应未确认"
        lastError = reason.label
        Logx.w(LogTags.VEHICLE, "底座通信未确认", "reason" to reason.name)
        return Reply(failure = reason)
    }

    private fun request(api: String, params: Map<String, String>, timeoutMs: Int): JSONObject? =
        requestDetail(api, params, timeoutMs).json

    private fun requestDetail(api: String, params: Map<String, String>, timeoutMs: Int,
                              authenticated: Boolean = true): Reply {
        val query = StringBuilder()
        if (authenticated) query.append("t=").append(enc(token()))
        for ((k, v) in params) {
            if (query.isNotEmpty()) query.append('&')
            query.append(enc(k)).append('=').append(enc(v))
        }
        val url = "http://$HOST:$PORT$api" + if (query.isEmpty()) "" else "?$query"
        val limit = if (api == "/api/info") PrivilegeProtocol.INFO_LIMIT else PrivilegeProtocol.RESPONSE_LIMIT
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        var conn: HttpURLConnection? = null
        return try {
            conn = URL(url).openConnection(java.net.Proxy.NO_PROXY) as HttpURLConnection
            conn.connectTimeout = timeoutMs.coerceAtMost(3_000)
            conn.readTimeout = timeoutMs
            conn.instanceFollowRedirects = false
            conn.requestMethod = "GET"
            conn.useCaches = false
            conn.setRequestProperty("Connection", "close")
            val code = conn.responseCode
            PrivilegeProtocol.responseFailure(code)?.let { return failed(it) }
            if (conn.contentLengthLong > limit) return failed(PrivilegeProtocol.Failure.OVERSIZE)
            val body = conn.inputStream.use {
                PrivilegeProtocol.readBounded(it, limit) { SystemClock.elapsedRealtime() >= deadline }
            }
            val json = try {
                val decoded = Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(body)).toString()
                val tokener = org.json.JSONTokener(decoded)
                (tokener.nextValue() as? JSONObject)?.takeIf { tokener.nextClean() == '\u0000' }
            } catch (_: Exception) { null }
            when {
                json == null -> failed(PrivilegeProtocol.Failure.INVALID)
                json.opt("success") == false -> failed(PrivilegeProtocol.Failure.REJECTED)
                json.opt("success") != true -> failed(PrivilegeProtocol.Failure.INVALID)
                else -> Reply(json = json)
            }
        } catch (_: PrivilegeProtocol.ResponseTooLarge) {
            failed(PrivilegeProtocol.Failure.OVERSIZE)
        } catch (_: PrivilegeProtocol.DeadlineExceeded) {
            failed(PrivilegeProtocol.Failure.TIMEOUT)
        } catch (_: java.net.SocketTimeoutException) {
            failed(PrivilegeProtocol.Failure.TIMEOUT)
        } catch (_: java.net.ConnectException) {
            failed(PrivilegeProtocol.Failure.OFFLINE)
        } catch (_: Exception) {
            failed(PrivilegeProtocol.Failure.IO)
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    private fun enc(s: String): String = runCatching { URLEncoder.encode(s, "UTF-8") }.getOrDefault(s)
}
