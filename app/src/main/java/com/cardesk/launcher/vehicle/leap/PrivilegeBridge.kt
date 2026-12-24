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

/**
 * **车友权限底座 `C11Privilege`（`com.c11.privilege`）的本地 HTTP 客户端**（2.0.63）。
 *
 * ## 为什么接它
 *
 * 底座常驻一个 `127.0.0.1:8092` 的 Web 服务，把普通 App 做不到的几件事包成了接口：
 *
 * | 接口 | 做什么 | 我们为什么需要 |
 * |---|---|---|
 * | `/api/someip?native=1&…` | 用 vsomeip 真栈发 SOME/IP 事件（DF hook + `/dev/pubinit`） | 我们的反射通道 `VSomeipPubNative` 在这台车是 `ClassNotFoundException`，直发从来没通 |
 * | `/api/state?source=settings` | 22 项 `Settings.Global` 车辆/整机信号（档位、故障、红绿灯、座椅、音乐、导航…） | 车辆信息补充 |
 * | `/api/exec?cmd=…` | 以 shell 身份执行命令（底座自带自动 ADB 连接 + 无障碍点授权框） | 我们自己连 ADB 经常停在「等授权」 |
 * | `/api/info` | 在线探测 + 底座自述 | 诊断 |
 *
 * ## 鉴权：每日 token
 *
 * 算法照底座 `AuthToken.derive()` 逐行还原（已用 README 的两组样本核对）：
 *
 * ```
 * seed  = "c11suite|" + yyyyMMdd
 * h     = FNV-1a 64(seed)
 * h2    = SHA-256(seed) 的前 8 字节按**小端**拼成 long
 * hex   = "%016X" % (h xor h2)
 * token = "c11" + hex.substring(2, 14)
 * ```
 *
 * 例：`20261215 → c110AD695173CF6`（README 原样）。
 *
 * ## 失败不报错
 *
 * 底座没装 / 没跑 / token 过期时所有方法都返回 null，调用方自行降级 ——
 * 这里只把原因记在 [lastError]，诊断页能看。
 */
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
    fun today(now: Long = System.currentTimeMillis()): String =
        SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(now))

    /** 每日 token（见类头注释）。 */
    fun token(day: String = today()): String {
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

    /** 底座在不在线（带 15 秒缓存）。 */
    fun online(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (lastProbeAt != 0L && now - lastProbeAt < PROBE_TTL_MS) return probedOnline
        lastProbeAt = now
        val info = request("/api/info", emptyMap(), PROBE_TIMEOUT_MS)
        probedOnline = info != null
        if (info != null) {
            lastInfo = info.toString().take(160)
            lastError = ""
        }
        return probedOnline
    }

    /** 诊断一句话。 */
    fun statusLine(): String = when {
        !online() -> "未连接（" + lastError.ifEmpty { "127.0.0.1:$PORT 无响应" } + "）"
        else -> "在线（$HOST:$PORT token=" + token() + "）"
    }

    // ------------------------------------------------------------------ 接口

    /**
     * 发一条 SOME/IP 事件（底座 native 路径 —— 真 vsomeip）。
     *
     * 参数沿用我们反射版同一套身份：`speech_pub` / 36899 / 36900 / 36870
     * （底座自己 `SomeIpDaemon` 的默认参数也是 `-s 36899 -i 36900 -g 36870`）。
     *
     * **会阻塞**：底座 native 每次走 force-stop → 拷 pubinit → 执行 → 读日志，
     * 实测可能十几秒到 30 秒，调用方必须在后台线程且别等它太久。
     */
    fun someIpPublish(
        event: Int,
        value: String,
        app: String = "speech_pub",
        service: Int = 36899,
        instance: Int = 36900,
        group: Int = 36870,
        timeoutMs: Int = 40_000,
    ): JSONObject? {
        if (!online()) return null
        return request(
            "/api/someip",
            linkedMapOf(
                "native" to "1",
                "app" to app,
                "service" to service.toString(),
                "instance" to instance.toString(),
                "group" to group.toString(),
                "event" to event.toString(),
                "value" to value,
            ),
            timeoutMs,
        )
    }

    /**
     * 发一条 SOME/IP 事件 —— **底座快速 UDP 通道**（不带 `native=1`）。
     *
     * 底座服务端直接把 SOME/IP Notify 帧发到车内已知订阅端（`SomeIpPublisher`），
     * 毫秒级返回，不走 `/dev/pubinit`（那条慢，十几秒起）。
     * 用来给「按一下必须马上动」的开关（A/C 制冷 1400 等）兜底；
     * 返回 `sent > 0` 只表示帧发出去了，车端是否执行仍以回读状态为准。
     */
    fun someIpPublishQuick(
        event: Int,
        value: String,
        service: Int = 36899,
        timeoutMs: Int = 1_500,
    ): JSONObject? {
        if (!online()) return null
        return request(
            "/api/someip",
            linkedMapOf(
                "service" to service.toString(),
                "event" to event.toString(),
                "value" to value,
            ),
            timeoutMs,
        )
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
    fun exec(cmd: String, timeoutMs: Int = 8_000): JSONObject? {
        if (!online()) return null
        synchronized(execLock) {
            return request(
                "/api/exec",
                linkedMapOf("cmd" to cmd, "timeout" to timeoutMs.toString()),
                timeoutMs + 5_000,
            )
        }
    }

    // ------------------------------------------------------------------ HTTP

    private fun request(api: String, params: Map<String, String>, timeoutMs: Int): JSONObject? {
        val query = StringBuilder("t=").append(enc(token()))
        for ((k, v) in params) {
            query.append('&').append(enc(k)).append('=').append(enc(v))
        }
        val url = "http://$HOST:$PORT$api?$query"
        return try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = timeoutMs.coerceAtMost(3_000)
            conn.readTimeout = timeoutMs
            conn.requestMethod = "GET"
            conn.useCaches = false
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
            conn.disconnect()
            if (code !in 200..299) {
                lastError = "HTTP $code " + body.take(80)
                return null
            }
            val json = runCatching { JSONObject(body) }.getOrNull()
            if (json == null) {
                lastError = "响应不是 JSON：" + body.take(80)
            } else if (json.has("success") && !json.optBoolean("success", true)) {
                lastError = json.optString("error").take(80)
                Logx.w(LogTags.VEHICLE, "底座接口返回失败", "api" to api, "why" to lastError)
                return null
            }
            json
        } catch (t: Throwable) {
            lastError = t.javaClass.simpleName + ": " + (t.message ?: "")
            null
        }
    }

    private fun enc(s: String): String = runCatching { URLEncoder.encode(s, "UTF-8") }.getOrDefault(s)
}
