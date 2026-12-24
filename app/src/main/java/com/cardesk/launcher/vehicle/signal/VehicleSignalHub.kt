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
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 车辆信号融合中枢（`docs/02` §1）。
 *
 * - **本地为主**：P0-a 基座 `C11Privilege`（live/settings）→ P0-b 桌面本地补充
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
    private const val SETTINGS_HTTP_TIMEOUT_MS = 1_500
    private const val INVALID_SETTING = -999

    private val started = AtomicBoolean(false)

    val engine = SignalFusionEngine()

    @Volatile
    private var lastLeapState: LeapState? = null

    /** 非 LeapmotorGateway 网关时自用的合并状态（避免抢 LogFileChannel 单例偏移量）。 */
    private var fallbackState = LeapState()

    @Volatile
    private var lastLiveSummary: String = "未请求"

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
                    val t0 = System.currentTimeMillis()
                    lastLoopAtMs = t0
                    sampleLocalOnce(app)
                    sampleCloudOnce()
                    val cost = System.currentTimeMillis() - t0
                    Thread.sleep((LOOP_INTERVAL_MS - cost).coerceAtLeast(500L))
                } catch (_: InterruptedException) {
                    return@Thread
                } catch (t: Throwable) {
                    Logx.w(LogTags.SIGNAL, "VehicleSignalHub 采集异常", "err" to "${t.javaClass.simpleName}: ${t.message}")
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
        var dataPathAlive = true
        val leapState: LeapState? = if (gateway is LeapmotorGateway) {
            // 数据通路（车机日志/ADB）断开时不能把旧快照一直当新鲜值重打时间戳，否则本地信号永不过期。
            dataPathAlive = runCatching { gateway.isServiceConnected() }.getOrDefault(true)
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
            dataPathAlive = hasNew
            fallbackState.takeIf { it.updatedAt > 0L }
        }
        lastLeapState = leapState

        if (leapState != null) {
            // `updatedAt` 是「最后一次有字段变化」的时间（LeapSignals.merge 仅在 touched 时更新），
            // 不能当「最后观测时间」用：车停着 SOC/续航不变超过 15s 会被误判过期而回落到云端/--。
            // 数据通路在线时用本次观测时刻 now 作为新鲜度时间戳；通路断开时退回 updatedAt 让旧值自然过期。
            val ts = if (dataPathAlive) now else leapState.updatedAt.takeIf { it > 0L } ?: 0L
            if (ts > 0L) {
                engine.offer(SignalKey.SOC_PERCENT, leapState.socPercent, SignalOrigin.LOCAL_LOG, ts)
                engine.offer(SignalKey.RANGE_EV_KM, leapState.rangeKm, SignalOrigin.LOCAL_LOG, ts)
                engine.offer(SignalKey.FUEL_PERCENT, leapState.fuelPercent, SignalOrigin.LOCAL_LOG, ts)
                engine.offer(SignalKey.AVG_OIL_L100, leapState.avgOilL100, SignalOrigin.LOCAL_LOG, ts)
                engine.offer(SignalKey.AVG_KWH, leapState.avgKwh, SignalOrigin.LOCAL_LOG, ts)
                engine.offer(SignalKey.CHARGING, leapState.charging, SignalOrigin.LOCAL_LOG, ts)
                engine.offer(SignalKey.GEAR, leapState.gear?.toString(), SignalOrigin.LOCAL_LOG, ts)
                engine.offer(SignalKey.SPEED_KMH, leapState.speedKmh, SignalOrigin.LOCAL_LOG, ts)
            }
            // UDS 单独来源与 logcat 分存：tierRank 低，只有 logcat 缺失/过期才生效
            engine.offer(SignalKey.SOC_PERCENT, leapState.socUds, SignalOrigin.UDS_BMS, now)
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

        // P0-a 基座实时与设置信号（仅在线时请求，避免每拍等 HTTP 超时）
        if (runCatching { PrivilegeBridge.online() }.getOrDefault(false)) {
            val live = runCatching { PrivilegeBridge.stateLive(LIVE_HTTP_TIMEOUT_MS) }.getOrNull()
            if (live != null) {
                lastLiveSummary = live.toString().take(300)
                val body = unwrapBody(live)
                lastLiveKeys = body.keys().asSequence().toSet()
                applyJsonSignals(body, SignalOrigin.PRIVILEGE_LIVE, now)
            } else {
                lastLiveSummary = "请求失败: " + PrivilegeBridge.lastError
            }
            val settingsJson = runCatching { PrivilegeBridge.stateSettings(SETTINGS_HTTP_TIMEOUT_MS) }.getOrNull()
            if (settingsJson != null) {
                applyJsonSignals(unwrapBody(settingsJson), SignalOrigin.PRIVILEGE_SETTINGS, now)
            }
        } else {
            lastLiveSummary = "底座离线"
        }
    }

    /** 把 `EnergyCloud` 最新结果按「本地优先」写入融合引擎（纯内存操作，主线程也可调）。 */
    @Synchronized
    fun sampleCloudOnce() {
        val now = System.currentTimeMillis()
        val cloud = runCatching { EnergyCloud.last() }.getOrNull() ?: return
        if (!cloud.loggedIn) return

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
            val fDyn = numOf(raw["3259"])
            val fStd = numOf(raw["3256"])
            val fKm = fDyn?.takeIf { it >= 0 } ?: fStd?.takeIf { it >= 0 }
            engine.offer(SignalKey.FUEL_RANGE_KM, fKm?.toInt(), SignalOrigin.CLOUD, rawTs)

            val eDyn = numOf(raw["3260"])
            val eStd = numOf(raw["3257"])
            val eKm = eDyn?.takeIf { it >= 0 } ?: eStd?.takeIf { it >= 0 }
            engine.offer(SignalKey.RANGE_EV_KM, eKm?.toInt(), SignalOrigin.CLOUD, rawTs)

            engine.offer(SignalKey.COMBINED_RANGE_KM, numOf(raw["3261"])?.takeIf { it >= 0 }?.toInt(), SignalOrigin.CLOUD, rawTs)
        }

        val snapTs = cloud.ts.takeIf { it > 0L } ?: return
        // `Snap.stale == true` 表示当前 soc/fuel/fuelKm 是失败回退的旧缓存（`EnergyCloud.applyCache` 未回拨 ts），
        // 不能拿它当新鲜云端值写入融合引擎，否则陈旧云端值会冒充实时兜底。
        if (cloud.stale) return
        if (!rawFresh) {
            engine.offer(SignalKey.SOC_PERCENT, cloud.soc.takeIf { it >= 0 }, SignalOrigin.CLOUD, snapTs)
            engine.offer(SignalKey.RANGE_EV_KM, cloud.rangeEv.takeIf { it >= 0 }, SignalOrigin.CLOUD, snapTs)
            engine.offer(SignalKey.FUEL_RANGE_KM, cloud.fuelKm.takeIf { it >= 0 }, SignalOrigin.CLOUD, snapTs)
            engine.offer(SignalKey.COMBINED_RANGE_KM, cloud.rangeTotal.takeIf { it >= 0 }, SignalOrigin.CLOUD, snapTs)
            if (cloud.fuel in 0..100) {
                engine.offer(SignalKey.FUEL_PERCENT, cloud.fuel, SignalOrigin.CLOUD, snapTs)
            }
        }
        engine.offer(SignalKey.CHARGING, cloud.charging, SignalOrigin.CLOUD, snapTs)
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

    fun describe(nowMs: Long = System.currentTimeMillis()): String = buildString {
        append("循环最近运行: ").append(if (lastLoopAtMs > 0) "${nowMs - lastLoopAtMs}ms 前" else "未运行").append('\n')
        append("底座 live: ").append(lastLiveSummary).append('\n')
        if (lastLiveKeys.isNotEmpty()) append("底座 live keys: ").append(lastLiveKeys.take(24).joinToString(",")).append('\n')
        append("strCar1609=").append(lastSettingsRawPowerMode).append(" strCar1621=").append(lastSettingsRawForceCharge).append('\n')
        append(engine.describe(nowMs))
    }

    // ------------------------------------------------------------------ 内部解析

    private fun numOf(v: Any?): Double? {
        if (v == null) return null
        if (v is Number) return v.toDouble()
        val s = v.toString().trim()
        if (s.isEmpty() || s.startsWith("{")) return null
        return s.toDoubleOrNull()
    }

    private fun unwrapBody(obj: JSONObject): JSONObject {
        for (k in listOf("data", "result", "state", "live", "settings")) {
            val child = obj.optJSONObject(k)
            if (child != null && child.length() > 0) return child
        }
        return obj
    }

    /** 宽松提取底座 JSON 数值字段（键名按候选集匹配；未标定出的键忽略，不乱猜）。 */
    private fun applyJsonSignals(obj: JSONObject, origin: SignalOrigin, now: Long) {
        fun firstNum(names: List<String>): Double? {
            for (n in names) {
                if (obj.has(n)) numOf(obj.opt(n))?.let { return it }
            }
            return null
        }
        firstNum(listOf("socPercent", "soc", "batterySoc", "batteryPercent"))?.let {
            engine.offer(SignalKey.SOC_PERCENT, Math.round(it).toInt(), origin, now)
        }
        firstNum(listOf("rangeEvKm", "rangeEv", "evRangeKm", "pureRangeKm", "rangeKm"))?.let {
            engine.offer(SignalKey.RANGE_EV_KM, it.toInt(), origin, now)
        }
        firstNum(listOf("fuelPercent", "fuelPct", "oilPercent"))?.let {
            engine.offer(SignalKey.FUEL_PERCENT, it.toInt(), origin, now)
        }
        firstNum(listOf("fuelRangeKm", "rangeFuelKm", "fuelRange"))?.let {
            engine.offer(SignalKey.FUEL_RANGE_KM, it.toInt(), origin, now)
        }
        firstNum(listOf("speedKmh", "speed", "vehicleSpeed"))?.let {
            engine.offer(SignalKey.SPEED_KMH, it.toFloat(), origin, now)
        }
        val gearRaw = obj.opt("gear") ?: obj.opt("gearPos")
        // JSONObject.opt 对 JSON null 返回 JSONObject.NULL（非 Java null），直接 toString 会变成 "null" 再被取首字母成 "N"。
        if (gearRaw != null && gearRaw != JSONObject.NULL) {
            val g = gearRaw.toString().trim()
            if (g.isNotEmpty() && !g.equals("null", ignoreCase = true)) {
                val mapped = when (g) {
                    "0" -> "P"; "1" -> "R"; "2" -> "N"; "3" -> "D"
                    else -> g.firstOrNull()?.uppercaseChar()?.toString()
                }
                if (mapped != null) engine.offer(SignalKey.GEAR, mapped, origin, now)
            }
        }
    }
}
