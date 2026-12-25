package com.cardesk.launcher.vehicle.powertrain

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.energy.EnergyCloud
import com.cardesk.launcher.vehicle.VehicleController
import com.cardesk.launcher.vehicle.leap.LeapSpec
import com.cardesk.launcher.vehicle.leap.LeapState
import com.cardesk.launcher.vehicle.leap.LeapmotorGateway
import com.cardesk.launcher.vehicle.signal.VehicleSignalHub
import com.cardesk.launcher.vehicle.signal.SignalKey
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 动力类型运行时服务（Android 胶水层）：
 * - 包装 [PowertrainStore]（持久化到 `Prefs`）；
 * - 管理首启 13s 本地采样窗口、云端辅助识别与手动选择；
 * - 向 UI 与后台任务分发状态变化，提供 [capabilities] 门控矩阵。
 */
object PowertrainService {

    const val WINDOW_MS = 13_000L
    const val SAMPLE_INTERVAL_MS = 1_000L

    private val attached = AtomicBoolean(false)
    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<(PowertrainState) -> Unit>()

    @Volatile
    private var store: PowertrainStore? = null

    @Volatile
    private var appContext: Context? = null

    private val localSampling = AtomicBoolean(false)
    private val cloudSampling = AtomicBoolean(false)

    @Volatile
    private var lastLocalDecisionReason: String = ""

    @Volatile
    private var lastCloudDecisionReason: String = ""

    @Volatile
    private var localSamplingEndsAtMs: Long = 0L

    /** 首启确认卡「稍后再说」：本进程内不再自动弹出（设置页可随时手动打开）。 */
    @Volatile
    var cardDismissedThisProcess: Boolean = false

    /** 初始化（幂等、主线程友好：只读 SharedPreferences；加锁避免多线程首次进入竞态）。 */
    @Synchronized
    fun attach(context: Context): PowertrainState {
        appContext = context.applicationContext
        val existing = store
        if (existing != null) return existing.current()
        val p = Prefs(context.applicationContext)
        val kv = object : PowertrainStore.KeyValue {
            override fun getString(key: String, def: String): String = p.stringValue(key, def)
            override fun putString(key: String, value: String) { p.setStringValue(key, value) }
            override fun getLong(key: String, def: Long): Long = p.longValue(key, def)
            override fun putLong(key: String, value: Long) { p.setLongValue(key, value) }
        }
        val s = PowertrainStore(kv)
        val loaded = s.current()
        store = s
        attached.set(true)
        Logx.i(LogTags.VEHICLE, "PowertrainService 已加载", "type" to loaded.type.name, "source" to loaded.source.storageId)
        return loaded
    }

    fun current(context: Context? = null): PowertrainState {
        val ctx = context ?: appContext
        if (ctx != null && store == null) attach(ctx)
        return store?.current() ?: PowertrainState.UNKNOWN
    }

    fun capabilities(context: Context? = null): PowertrainCapabilities =
        PowertrainCapabilities.from(current(context))

    /** 启动本地信号采集循环 + 若未判定则启动首启本地窗口（非阻塞，立即返回）。 */
    fun startFirstLaunchDetection(context: Context, forceWindow: Boolean = false) {
        val app = context.applicationContext
        attach(app)
        runCatching { VehicleSignalHub.start(app) }
            .onFailure { Logx.w(LogTags.SIGNAL, "启动 VehicleSignalHub 失败", "err" to it.message) }
        val st = current(app)
        if (forceWindow || st.type == PowertrainType.UNKNOWN) {
            // 启动强制采样也不是用户点「重新识别」；不能替换手动选择。
            startLocalDetection(app, userInitiated = false)
        }
    }

    fun addListener(listener: (PowertrainState) -> Unit) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: (PowertrainState) -> Unit) {
        listeners.remove(listener)
    }

    fun isLocalSampling(): Boolean = localSampling.get()
    fun isCloudSampling(): Boolean = cloudSampling.get()
    fun localSamplingRemainingSec(nowMs: Long = System.currentTimeMillis()): Int =
        if (!localSampling.get()) 0 else ((localSamplingEndsAtMs - nowMs) / 1000L).toInt().coerceAtLeast(0) + 1

    fun lastReasonSummary(): String = buildString {
        if (lastLocalDecisionReason.isNotEmpty()) append("本地：").append(lastLocalDecisionReason)
        if (lastCloudDecisionReason.isNotEmpty()) {
            if (isNotEmpty()) append("；")
            append("云端：").append(lastCloudDecisionReason)
        }
        if (isEmpty()) append("尚未执行判型")
    }

    /**
     * 跑一次本地采样窗口（后台线程执行，结果回主线程）。
     *
     * @param userInitiated 用户主动点「重新识别」时传 true（可覆盖已有判定，但不覆盖未知为旧值）
     * @param onFinished 主线程回调 `(本次裁决, 实际生效的持久化状态)`
     */
    fun startLocalDetection(
        context: Context,
        userInitiated: Boolean = false,
        windowMs: Long = WINDOW_MS,
        onFinished: ((PowertrainDecision, PowertrainState) -> Unit)? = null,
    ) {
        val app = context.applicationContext
        attach(app)
        val st = store ?: return
        if (!localSampling.compareAndSet(false, true)) {
            onFinished?.let { cb -> main.post { cb(PowertrainDecision(PowertrainType.UNKNOWN, PowertrainSource.LOCAL_AUTO, 0, System.currentTimeMillis(), "", "上一次本地采集仍在进行，请稍候"), current(app)) } }
            return
        }
        val expectedRevision = st.revision()
        Thread({
            val acc = PowertrainEvidence.Accumulator()
            val startAt = System.currentTimeMillis()
            localSamplingEndsAtMs = startAt + windowMs
            try {
                val deadline = startAt + windowMs
                while (System.currentTimeMillis() < deadline) {
                    val now = System.currentTimeMillis()
                    feedEvidenceSample(app, acc)
                    val remain = deadline - now
                    Thread.sleep(minOf(SAMPLE_INTERVAL_MS, remain.coerceAtLeast(200L)))
                }
                val localDecision = PowertrainDetector.decideLocal(acc.build(), System.currentTimeMillis(), PowertrainSource.LOCAL_AUTO)
                // 本地判出 BEV 时，用云端原始 signalMap 交叉校验，防静止增程车无低频燃油事件被误判纯电。
                synchronized(com.cardesk.launcher.energy.LmSession::class.java) {
                    val lease = EnergyCloud.last()
                    val rawCloud = runCatching {
                        val age = System.currentTimeMillis() - EnergyCloud.rawSignalMapAtMs()
                        if (lease.asBoolean && EnergyCloud.isLoggedIn() && age in 0L..300_000L) EnergyCloud.rawSignalMap() else null
                    }.getOrNull()
                    val decision = PowertrainDetector.crossCheckBevWithCloud(localDecision, rawCloud)
                    lastLocalDecisionReason = decision.reason + "（" + decision.evidenceSummary + "）"
                    val effective = applyDecision(st, decision, userInitiated, expectedRevision)
                    Logx.i(
                        LogTags.VEHICLE, "本地动力类型窗口判型完成",
                        "type" to decision.type.name, "score" to decision.score,
                        "appliedType" to effective.type.name, "source" to effective.source.storageId,
                        "summary" to decision.evidenceSummary,
                    )
                    if (onFinished != null) main.post {
                        onFinished(if (rawCloud == null || lease.asBoolean) decision else localDecision, current(app))
                    }
                }
            } catch (t: Throwable) {
                Logx.w(LogTags.VEHICLE, "本地动力类型采集异常", t)
                lastLocalDecisionReason = "采集异常: ${t.message}"
                if (onFinished != null) {
                    main.post {
                        onFinished(
                            PowertrainDecision(PowertrainType.UNKNOWN, PowertrainSource.LOCAL_AUTO, 0, System.currentTimeMillis(), "", lastLocalDecisionReason),
                            current(app),
                        )
                    }
                }
            } finally {
                localSampling.set(false)
            }
        }, "powertrain-detect-local").apply { isDaemon = true }.start()
    }

    /**
     * 用户主动点击的「根据云端信号区分」（后台拉原始 signalMap）。
     */
    fun detectFromCloud(context: Context, onResult: ((PowertrainDecision, PowertrainState) -> Unit)? = null) {
        val app = context.applicationContext
        attach(app)
        val st = store ?: return
        runCatching { EnergyCloud.attach(app) }
        if (!cloudSampling.compareAndSet(false, true)) {
            onResult?.let { cb -> main.post { cb(PowertrainDecision(PowertrainType.UNKNOWN, PowertrainSource.CLOUD_AUTO, 0, System.currentTimeMillis(), "", "云端识别正在请求中，请稍候"), current(app)) } }
            return
        }
        val expectedRevision = st.revision()
        val lease = EnergyCloud.last()
        Thread({
            try {
                if (!lease.loggedIn) {
                    val d = PowertrainDecision(PowertrainType.UNKNOWN, PowertrainSource.CLOUD_AUTO, 0, System.currentTimeMillis(), "", "未登录零跑账号，无法云端判型（可在设置登录，或直接手动选择）")
                    synchronized(com.cardesk.launcher.energy.LmSession::class.java) {
                        if (!EnergyCloud.isLoggedIn()) lastCloudDecisionReason = d.reason
                    }
                    onResult?.let { cb -> main.post { if (!EnergyCloud.isLoggedIn()) cb(d, current(app)) } }
                    return@Thread
                }
                if (!lease.asBoolean) return@Thread
                // 把原 lease 交给网络入口再次核对，避免竞争时为新会话发出旧请求。
                val raw = EnergyCloud.queryRawSignalMapForDetect(lease)
                val d = PowertrainDetector.decideFromCloudRaw(raw, System.currentTimeMillis())
                synchronized(com.cardesk.launcher.energy.LmSession::class.java) {
                    if (!lease.asBoolean || !EnergyCloud.isLoggedIn()) return@Thread
                    lastCloudDecisionReason = if (d.evidenceSummary.isNotEmpty()) {
                        d.reason + "（" + d.evidenceSummary + "）"
                    } else {
                        d.reason
                    }
                    applyDecision(st, d, true, expectedRevision)
                    Logx.i(LogTags.VEHICLE, "云端辅助动力类型判型", "type" to d.type.name, "reason" to d.reason, "summary" to d.evidenceSummary)
                    onResult?.let { cb -> main.post { if (lease.asBoolean) cb(d, current(app)) } }
                }
            } catch (t: Throwable) {
                if (!lease.asBoolean) return@Thread
                val d = PowertrainDecision(PowertrainType.UNKNOWN, PowertrainSource.CLOUD_AUTO, 0, System.currentTimeMillis(), "", "云端请求失败：${t.message}")
                synchronized(com.cardesk.launcher.energy.LmSession::class.java) {
                    if (lease.asBoolean) lastCloudDecisionReason = d.reason
                }
                onResult?.let { cb -> main.post { if (lease.asBoolean) cb(d, current(app)) } }
            } finally {
                cloudSampling.set(false)
            }
        }, "powertrain-detect-cloud").apply { isDaemon = true }.start()
    }

    /** 用户手动指定纯电 / 增程（最高优先级，立即生效）。 */
    @Synchronized
    fun setManual(context: Context, type: PowertrainType): PowertrainState {
        val app = context.applicationContext
        attach(app)
        val next = store?.setManual(type, System.currentTimeMillis(), "用户手动选择${type.label}") ?: current(app)
        publishCurrent()
        Logx.event(LogTags.SETTING, "手动指定动力类型", "type" to next.type.name)
        return next
    }

    /**
     * 清除判型结果并重置为未判定（设置页调试 / 实车验证首启流程用）。
     * 同时清空最近判型说明并恢复首启确认卡弹出资格；不改动其它设置。
     */
    @Synchronized
    fun resetToUnknown(context: Context): PowertrainState {
        val app = context.applicationContext
        attach(app)
        val st = store
        val next = if (st != null) {
            st.resetToUnknown(System.currentTimeMillis())
            st.current()
        } else {
            current(app)
        }
        lastLocalDecisionReason = ""
        lastCloudDecisionReason = ""
        cardDismissedThisProcess = false
        publishCurrent()
        Logx.event(LogTags.SETTING, "动力类型已重置为未判定")
        return next
    }

    @Synchronized
    private fun applyDecision(st: PowertrainStore, decision: PowertrainDecision, userInitiated: Boolean, expectedRevision: Long): PowertrainState {
        val before = st.current()
        val after = st.applyAuto(decision, userInitiated, expectedRevision)
        if (before != after) publishCurrent()
        return after
    }

    /** Read the single owner at delivery time, not a stale background snapshot. */
    private fun publishCurrent() {
        main.post { for (l in listeners) runCatching { l(current()) } }
    }

    private fun feedEvidenceSample(app: Context, acc: PowertrainEvidence.Accumulator) {
        val ls: LeapState? = VehicleSignalHub.currentLeapState()
            ?: (runCatching { VehicleController.gateway }.getOrNull() as? LeapmotorGateway)?.state
        val now = System.currentTimeMillis()
        fun local(key: SignalKey): Any? = ls?.freshObservation(key, now)?.value
        val cr = app.contentResolver
        val powerMode = runCatching { Settings.Global.getInt(cr, LeapSpec.ST_POWER_MODE, -999) }.getOrDefault(-999)
            .takeIf { it in 0..2 }
        val forceCharge = runCatching { Settings.Global.getInt(cr, LeapSpec.ST_FORCE_CHARGE, -999) }.getOrDefault(-999)
            .takeIf { it == 0 || it == 1 }
        acc.addSample(
            fuelPercent = (local(SignalKey.FUEL_PERCENT) as? Number)?.toInt(),
            avgOilL100 = (local(SignalKey.AVG_OIL_L100) as? Number)?.toFloat(),
            powerMode = powerMode,
            forceCharge = forceCharge,
            socPercent = (local(SignalKey.SOC_PERCENT) as? Number)?.toInt()
                ?: ls?.freshUdsSoc(now),
            rangeEvKm = (local(SignalKey.RANGE_EV_KM) as? Number)?.toInt(),
            observedKeys = buildList {
                local(SignalKey.GEAR)?.let { add("gear") }
                local(SignalKey.SPEED_KMH)?.let { add("speedKmh") }
            },
        )
    }
}
