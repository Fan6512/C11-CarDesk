package com.cardesk.launcher.vehicle.signal

import android.content.Context
import android.provider.Settings
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.energy.EnergyCloud
import com.cardesk.launcher.vehicle.VehicleController
import com.cardesk.launcher.vehicle.leap.LeapSignals
import com.cardesk.launcher.vehicle.leap.LeapSpec
import com.cardesk.launcher.vehicle.leap.LeapState
import com.cardesk.launcher.vehicle.leap.LeapmotorGateway
import com.cardesk.launcher.vehicle.leap.LogFileChannel
import com.cardesk.launcher.vehicle.leap.PrivilegeBridge
import com.cardesk.launcher.core.HomeForeground
import android.os.SystemClock
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 车辆信号融合中枢（`docs/02` §1）。
 *
 * - **本地为主**：已验证的本地信号优先；可选 C11Privilege live-snapshot 中尚未标定的
 *   gear/speed 只作显示候选，不进入判型、车控或自动化。P0-b 桌面本地补充
 *   （`LeapmotorGateway` 已合并的 `LeapState`（内含 `LogFileChannel`/`LeapSignals` 结果）、
 *   非 `LeapmotorGateway` 时的独立 `LogFileChannel` 增量兜底、`Settings.Global`、`socUds`）。
 * - **云端为辅**：`EnergyCloud` 30s 前台轮询结果（保留其前台/后台生命周期，不自建高频云端轮询），
 *   只有本地字段缺失或超过 TTL 才进入输出。
 * - 所有值经 [SignalFusionEngine] 仲裁，带 `value + source + timestamp`。
 *
 * **线程纪律**：本对象所有公开查询方法都是纯内存读，主线程可直接调用；
 * 网络/文件采集只在内部守护线程或显式后台调用里执行。
 */
object VehicleSignalHub {

    private const val LOOP_INTERVAL_MS = 3_000L
    private const val LIVE_HTTP_TIMEOUT_MS = 1_200
    private const val INVALID_SETTING = -999

    private val started = AtomicBoolean(false)
    private val refreshHints = ArrayBlockingQueue<Unit>(1)
    @Volatile private var streamStatus = "轮询"
    @Volatile private var retryAfter = 0L
    private var reader: Thread? = null

    // Only the existing sampler starts sessions. A slow reader cannot stall local or cloud sampling.
    private fun ensureStream(pkg: String) {
        if (!HomeForeground.isOnScreen || reader?.isAlive == true ||
            SystemClock.elapsedRealtime() < retryAfter || !runCatching { PrivilegeBridge.online() }.getOrDefault(false)) return
        reader = Thread({
            streamStatus = "连接中"
            try {
                PrivilegeStream().listen(pkg, { HomeForeground.isOnScreen }) {
                    streamStatus = "已订阅"
                    refreshHints.offer(Unit)
                }
                streamStatus = "轮询"
            } catch (_: Exception) {
                // Exceptions may contain a session URL. Do not put them in logs.
                streamStatus = "订阅不可用，继续轮询"
                retryAfter = SystemClock.elapsedRealtime() + 30_000
            }
        }, "privilege-display").apply { isDaemon = true; start() }
    }

    val engine = SignalFusionEngine()

    @Volatile
    private var lastLeapState: LeapState? = null

    /** 非 LeapmotorGateway 网关时自用的合并状态（避免抢 LogFileChannel 单例偏移量）。 */
    private var fallbackState = LeapState()

    @Volatile
    private var lastLiveSummary: String = "未请求"

    @Volatile
    private var liveSnapshot: PrivilegeLiveSchema.Snapshot? = null

    fun steeringForDisplay(nowMs: Long = System.currentTimeMillis()): String? =
        liveSnapshot?.steeringSummary(nowMs)

    @Volatile
    private var lastLiveKeys: Set<String> = emptySet()

    @Volatile
    private var lastSettingsRawPowerMode: Int = INVALID_SETTING

    @Volatile
    private var lastSettingsRawForceCharge: Int = INVALID_SETTING

    @Volatile
    private var lastLoopAtMs: Long = 0L

    /** 启动后台本地采集循环（幂等，不阻塞调用线程）。 */
    fun start(context: Context) {
        if (!started.compareAndSet(false, true)) return
        val app = context.applicationContext
        Thread({
            while (!Thread.currentThread().isInterrupted) {
                try {
                    val t0 = SystemClock.elapsedRealtime()
                    lastLoopAtMs = System.currentTimeMillis()
                    sampleLocalOnce(app)
                    sampleCloudOnce()
                    ensureStream(app.packageName)
                    // At most one extra snapshot between two regular samples.
                    val next = maxOf(t0 + LOOP_INTERVAL_MS, SystemClock.elapsedRealtime() + 500)
                    val wait = next - 1_000 - SystemClock.elapsedRealtime()
                    if (wait > 0 && refreshHints.poll(wait, TimeUnit.MILLISECONDS) != null) {
                        Thread.sleep((t0 + 1_000 - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                        if (HomeForeground.isOnScreen) refreshLive()
                    }
                    Thread.sleep((next - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                } catch (_: InterruptedException) {
                    return@Thread
                } catch (t: Throwable) {
                    Logx.w(LogTags.SIGNAL, "VehicleSignalHub 采集异常", t, "phase" to "READ")
                    try { Thread.sleep(2_000L) } catch (_: InterruptedException) { return@Thread }
                }
            }
        }, "vehicle-signal-hub").apply { isDaemon = true }.start()
        Logx.i(LogTags.SIGNAL, "VehicleSignalHub 本地主/云端辅融合循环已启动")
    }

    /** 执行一轮本地采集（后台线程调用）。 */
    fun sampleLocalOnce(context: Context) {
        val now = System.currentTimeMillis()
        val gateway = runCatching { VehicleController.gateway }.getOrNull()
        val leapState: LeapState? = if (gateway is LeapmotorGateway) {
            gateway.state
        } else {
            // 网关不是零跑通道时，自己增量读日志文件兜底（不与网关抢同一偏移）
            val text = runCatching { LogFileChannel.readRecent(false) }.getOrNull().orEmpty()
            val hasNew = text.isNotEmpty()
            if (hasNew) {
                val lines = text.lineSequence().toList()
                val (next, _) = LeapSignals.merge(fallbackState, lines, now)
                fallbackState = next
            }
            fallbackState.takeIf { it.updatedAt > 0L }
        }
        lastLeapState = leapState

        if (leapState != null) {
            for ((key, observation) in leapState.observations) {
                engine.offer(key, observation.value, observation.source, observation.timestampMs)
            }
            engine.offer(SignalKey.SOC_PERCENT, leapState.socUds, SignalOrigin.UDS_BMS, leapState.udsObservedAt)
        }

        // Settings.Global 直读（无需权限）
        val cr = context.contentResolver
        val powerMode = runCatching {
            Settings.Global.getInt(cr, LeapSpec.ST_POWER_MODE, INVALID_SETTING)
        }.getOrDefault(INVALID_SETTING)
        lastSettingsRawPowerMode = powerMode
        val forceCharge = runCatching {
            Settings.Global.getInt(cr, LeapSpec.ST_FORCE_CHARGE, INVALID_SETTING)
        }.getOrDefault(INVALID_SETTING)
        lastSettingsRawForceCharge = forceCharge

        refreshLive()
    }

    private fun refreshLive() {
        refreshHints.clear()
        // The actual read-only bottom-layer snapshot is nested; settings/old flat responses
        // lack per-field age and cannot refresh a fused signal. Settings.Global reads above stay.
        val online = runCatching { PrivilegeBridge.online() }.getOrDefault(false)
        val live = if (online) runCatching { PrivilegeBridge.stateLive(LIVE_HTTP_TIMEOUT_MS) }.getOrNull() else null
        val accepted = acceptLive(live, System.currentTimeMillis())
        lastLiveKeys = live?.keys()?.asSequence()?.filter {
            it in setOf("success", "source", "ts", "daemonActive", "fieldAgeMs", "signals", "telemetry", "schemaVersion")
        }?.toSet() ?: emptySet()
        lastLiveSummary = when {
            !online -> "底座离线"
            live == null -> "请求失败"
            !accepted -> "快照无效、过期或未知协议"
            else -> "live-snapshot（未标定字段仅显示候选）"
        }
    }

    /** 把 `EnergyCloud` 最新结果按「本地优先」写入融合引擎（纯内存操作，主线程也可调）。 */
    fun sampleCloudOnce() {
        synchronized(com.cardesk.launcher.energy.LmSession::class.java) {
            sampleCurrentCloud()
        }
    }

    private fun sampleCurrentCloud() {
        val cloud = runCatching { EnergyCloud.last() }.getOrNull() ?: return
        if (!cloud.loggedIn || !EnergyCloud.isLoggedIn()) {
            engine.clearSource(SignalOrigin.CLOUD)
            return
        }
        // Batch C 的 Snap 自身是无锁 epoch lease；引擎持锁时不再反向取会话锁。
        if (!engine.bindCloud(cloud)) return

        val raw = runCatching { EnergyCloud.rawSignalMap() }.getOrDefault(emptyMap())
        val rawTs = EnergyCloud.rawSignalMapAtMs()
        val rawFresh = raw.isNotEmpty() && rawTs > 0L

        // SOC：优先原始 key（100003 高精 / 1204），否则用 Snap.soc（带其自身采集时间戳，陈旧缓存会被 TTL 拦掉）
        if (rawFresh) {
            val precise = numOf(raw["100003"])
            val socInt = numOf(raw["1204"])
            when {
                precise != null && precise in 0.0..100.0 -> {
                    engine.offer(SignalKey.SOC_PRECISE, precise.toFloat(), SignalOrigin.CLOUD, rawTs)
                    engine.offer(SignalKey.SOC_PERCENT, Math.round(precise).toInt(), SignalOrigin.CLOUD, rawTs)
                }
                socInt != null && socInt in 0.0..100.0 ->
                    engine.offer(SignalKey.SOC_PERCENT, socInt.toInt(), SignalOrigin.CLOUD, rawTs)
            }
            // 燃油：只认原始 3235，绝不用反推的 Snap.fuel
            numOf(raw["3235"])?.takeIf { it in 0.0..100.0 }?.let {
                engine.offer(SignalKey.FUEL_PERCENT, it.toInt(), SignalOrigin.CLOUD, rawTs)
            }
            fun range(key: SignalKey, vararg names: String): Int? = names.firstNotNullOfOrNull { name ->
                numOf(raw[name])?.takeIf { SignalFusionEngine.isValid(key, it) }?.toInt()
            }
            engine.offer(SignalKey.FUEL_RANGE_KM, range(SignalKey.FUEL_RANGE_KM, "3259", "3256"), SignalOrigin.CLOUD, rawTs)
            engine.offer(SignalKey.RANGE_EV_KM, range(SignalKey.RANGE_EV_KM, "3260", "3257"), SignalOrigin.CLOUD, rawTs)
            engine.offer(SignalKey.COMBINED_RANGE_KM, range(SignalKey.COMBINED_RANGE_KM, "3261"), SignalOrigin.CLOUD, rawTs)
        }

        // Snap fields may be inferred/rounded or restored from cache. Only the explicit raw map
        // carries the original value and sample time needed by the fusion boundary.
        // Snap.charging 默认 false，缺字段不能当作「未充电」。用原始明确采样和原时间戳。
        val charging = numOf(raw["1149"])
        if (rawFresh && (charging == 0.0 || charging == 1.0)) {
            engine.offer(SignalKey.CHARGING, charging == 1.0, SignalOrigin.CLOUD, rawTs)
        }
    }

    // ------------------------------------------------------------------ 查询接口（纯内存，主线程可用）

    fun currentLeapState(): LeapState? = lastLeapState

    fun powerModeSettingRaw(): Int? = lastSettingsRawPowerMode.takeIf { it != INVALID_SETTING }

    fun forceChargeSettingRaw(): Int? = lastSettingsRawForceCharge.takeIf { it == 0 || it == 1 }

    fun socPercent(nowMs: Long = System.currentTimeMillis()): Int? =
        engine.resolveInt(SignalKey.SOC_PERCENT, nowMs)?.value

    fun rangeEvKm(nowMs: Long = System.currentTimeMillis()): Int? =
        engine.resolveInt(SignalKey.RANGE_EV_KM, nowMs)?.value

    fun fuelPercent(nowMs: Long = System.currentTimeMillis()): Int? =
        engine.resolveInt(SignalKey.FUEL_PERCENT, nowMs)?.value

    fun fuelRangeKm(nowMs: Long = System.currentTimeMillis()): Int? =
        engine.resolveInt(SignalKey.FUEL_RANGE_KM, nowMs)?.value

    fun combinedRangeKm(nowMs: Long = System.currentTimeMillis()): Int? =
        engine.resolveInt(SignalKey.COMBINED_RANGE_KM, nowMs)?.value

    fun charging(nowMs: Long = System.currentTimeMillis()): Boolean? =
        engine.resolveBool(SignalKey.CHARGING, nowMs)?.value

    fun gear(nowMs: Long = System.currentTimeMillis()): String? =
        engine.resolve(SignalKey.GEAR, nowMs)?.value as? String

    fun speedKmh(nowMs: Long = System.currentTimeMillis()): Int? =
        engine.resolveFloat(SignalKey.SPEED_KMH, nowMs)?.value?.toInt()

    /** Explicit UI entry points. Do not call from automation, camera or vehicle-control paths. */
    fun gearForDisplay(nowMs: Long = System.currentTimeMillis()): String? =
        engine.resolveForDisplay(SignalKey.GEAR, nowMs)?.let {
            (it.value as? String)?.plus(if (it.source == SignalOrigin.PRIVILEGE_LIVE) "?" else "")
        }

    fun speedForDisplay(nowMs: Long = System.currentTimeMillis()): String? =
        engine.resolveForDisplay(SignalKey.SPEED_KMH, nowMs)?.let {
            (it.value as? Number)?.toInt()?.toString()?.plus(
                if (it.source == SignalOrigin.PRIVILEGE_LIVE) "?" else "")
        }

    fun avgOilL100(nowMs: Long = System.currentTimeMillis()): Float? =
        engine.resolveFloat(SignalKey.AVG_OIL_L100, nowMs)?.value

    fun avgKwh(nowMs: Long = System.currentTimeMillis()): Float? =
        engine.resolveFloat(SignalKey.AVG_KWH, nowMs)?.value

    fun describe(nowMs: Long = System.currentTimeMillis()): String = buildString {
        append("循环最近运行: ").append(if (lastLoopAtMs > 0) "${nowMs - lastLoopAtMs}ms 前" else "未运行").append('\n')
        append("基座推送: ").append(streamStatus).append('\n')
        append("底座 live: ").append(lastLiveSummary).append('\n')
        if (lastLiveKeys.isNotEmpty()) append("底座 live keys: ").append(lastLiveKeys.take(24).joinToString(",")).append('\n')
        append("strCar1609=").append(lastSettingsRawPowerMode).append(" strCar1621=").append(lastSettingsRawForceCharge).append('\n')
        append(engine.describe(nowMs))
    }

    // ------------------------------------------------------------------ 内部解析

    private fun numOf(v: Any?): Double? {
        if (v == null) return null
        if (v is Number) return v.toDouble().takeIf { it.isFinite() }
        val s = v.toString().trim()
        if (s.isEmpty() || s.startsWith("{")) return null
        return s.toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    internal fun acceptLive(live: JSONObject?, receivedAt: Long): Boolean {
        val snapshot = PrivilegeLiveSchema.parse(live?.liveFields(), receivedAt)
        val accepted = engine.replacePrivilegeLive(snapshot, receivedAt)
        liveSnapshot = if (accepted) snapshot else null
        return accepted
    }

    /** Only decode the actual known envelope and the three documented nested objects. */
    private fun JSONObject.liveFields(): Map<String, Any?> = buildMap {
        for (key in listOf("success", "source", "ts", "daemonActive", "schemaVersion")) {
            if (has(key)) put(key, opt(key))
        }
        for ((key, fields) in listOf(
            "telemetry" to listOf("gear", "speed", "steeringAngle"),
            "signals" to listOf("signal.gear", "signal.turn"),
            "fieldAgeMs" to listOf("gearMs", "speedMs", "turnMs", "steeringMs"),
        )) {
            val obj = optJSONObject(key) ?: continue
            put(key, fields.associateWith { obj.opt(it) })
        }
    }
}
