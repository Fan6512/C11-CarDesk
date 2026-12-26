package com.cardesk.launcher.vehicle.leap

import android.content.Context
import com.cardesk.launcher.core.Camera360Policy
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.vehicle.Camera360Link
import com.cardesk.launcher.vehicle.HvacCodec
import com.cardesk.launcher.vehicle.HvacIds
import com.cardesk.launcher.vehicle.VehicleGateway
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 零跑 C11 车控通道。
 *
 * 桌面只认识 [VehicleGateway] 这套接口，所以这里做的事只有一件：**把零跑的车辆状态
 * 翻译成 ECARX 那套功能号的数值**，再把空调写入翻成官方广播 / 全局键。
 * UI、设置面板、动效、布局一行都不用改。
 *
 * ## 接口按 `Mariobolo/c11assistant` 适配
 *
 * 读写接口、键名、广播名都取自该开源项目的《C11车机控制接口文档》+
 * `C11CarControlManager`，eventId 再用同车实测的 `c11cartool` 信号表校正。
 * 通道选择（直连 / ADB）见 [LeapIo]：能用直连的绝不叫 ADB。
 */
class LeapmotorGateway(private val context: Context) : VehicleGateway {

    override val id: String = VehicleGateway.CHANNEL_LEAP
    override val displayName: String = "零跑 C11（车机日志 + 官方广播）"

    override var on360State: ((Boolean) -> Unit)? = null

    private val listeners = CopyOnWriteArrayList<(Int, Int, Int) -> Unit>()

    @Volatile
    private var alive = false

    @Volatile
    private var lastError: String? = null

    @Volatile
    var state: LeapState = LeapState()
        private set

    /** 上一次已经推给 UI 的值，用来判断哪一项真的变了。 */
    private var lastPushed = LeapState()

    private var poller: Thread? = null

    /**
     * 车控写入队列：一次 `settings put` + 回读最慢能占住一个 shell 好几秒，
     * 而 [VehicleGateway.setHvac] 是**主线程**调的（点一下空调就调）。压在主线程上
     * 就是「点完卡住不动」，所以一律丢到这条单线程队列里串行下发。
     */
    private val writer = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "leap-write").apply { isDaemon = true }
    }

    // ------------------------------------------------------------------ 连接

    override fun connect(onResult: (Boolean) -> Unit) {
        if (alive) {
            onResult(true)
            return
        }
        LeapIo.init(context)
        state = state.invalidateMotion(System.currentTimeMillis())
        alive = true
        startPolling()
        // 不自作主张地等授权：数据一到位就推给 UI；真的读不到会在 [lastError] 里说实话。
        Logx.i(LogTags.VEHICLE, "零跑通道启动", "impl" to displayName)
        onResult(true)
    }

    override fun disconnect() {
        alive = false
        state = state.invalidateMotion(System.currentTimeMillis())
        poller?.interrupt()
        poller = null
        LeapLink.stop()
        listeners.clear()
    }

    override fun isConnected(): Boolean = alive

    /**
     * 「车机服务连上了」= **有数据通路**。
     *
     * 广播那条路不需要 ADB 也能开车控，所以判断不能只看 shell：
     * 日志读到了（直连或 ADB）、或者 shell 已连上，都算通。
     */
    override fun isServiceConnected(): Boolean =
        LeapIo.logPath != LeapIo.Path.NONE || LeapLink.connected()

    override fun lastError(): String? = lastError ?: run {
        if (LeapIo.logPath != LeapIo.Path.NONE) return null
        "读不到车辆日志（${LeapIo.statusLine()}）；空调开关/灯光/童锁仍可用官方广播直发"
    }

    // ------------------------------------------------------------------ 轮询

    private fun startPolling() {
        if (poller != null) return
        poller = Thread({ pollLoop() }, "leap-signals").apply {
            isDaemon = true
            start()
        }
    }

    private fun pollLoop() {
        var seeded = false
        var ticks = 0L
        var lastDeepAt = 0L
        var lastUdsAt = 0L
        var turnLogPath = LeapIo.Path.NONE
        var turnBaseline = false
        var turnSeenAt = 0L
        var turnLeft: Boolean? = null
        var turnRight: Boolean? = null
        while (alive) {
            try {
                if (!seeded) {
                    seeded = true
                    seedFromSettings()
                }

                // ── 深度抓取（2.0.33）──────────────────────────────────────
                // 电量 / 续航 / 油量都是「只在变化时推」的低频事件：车停着时它们
                // 上一次出现可能在几分钟前，400 行的常规窗口里根本轮不到 ——
                // 桌面于是永远 `--`。这里在冷启动、以及「仍缺值」时把窗口放大重抓一次。
                val nowMs = System.currentTimeMillis()
                val missingLowFreq = state.socPercent == null || state.rangeKm == null ||
                    state.fuelPercent == null
                val deepDue = missingLowFreq || nowMs - lastDeepAt >= DEEP_IDLE_MS
                if (nowMs - lastDeepAt >= DEEP_MIN_GAP_MS && deepDue && LeapIo.logPath != LeapIo.Path.NONE) {
                    lastDeepAt = nowMs
                    val deep = LeapIo.logDeepDump()
                    if (deep.isNotEmpty()) {
                        val (next, changed) = LeapSignals.merge(
                            state,
                            deep.lineSequence().filter { interesting(it) }.toList(),
                            System.currentTimeMillis(), pairRawTpms = false,
                        )
                        if (changed) {
                            state = next
                            pushChanges(next)
                        }
                        Logx.i(
                            LogTags.VEHICLE, "车辆低频信号深挖",
                            "lines" to deep.count { it == '\n' },
                            "soc" to state.socPercent, "range" to state.rangeKm,
                            "fuel" to state.fuelPercent,
                        )
                    }
                }

                // ── UDS 兜底（2.0.33）：logcat 读不到电量时直接问 BMS ──────
                // Only the existing read-only UDS fallback, with its original 60s throttle.
                // A historical raw SOC must not permanently suppress it.
                if (state.freshObservation(com.cardesk.launcher.vehicle.signal.SignalKey.SOC_PERCENT, nowMs) == null &&
                    nowMs - lastUdsAt >= UDS_INTERVAL_MS) {
                    lastUdsAt = System.currentTimeMillis()
                    val soc = UdsBms.soc()
                    if (soc != null && soc.toDouble() in 0.0..100.0) {
                        val v = soc.toInt()
                        // 存进独立的 socUds：不占 logcat 那一格，避免把 SOC 冻在 UDS 的旧值上
                        state = state.copy(socUds = v, udsObservedAt = System.currentTimeMillis())
                        pushChanges(state)
                        Logx.i(LogTags.VEHICLE, "电量取自 UDS（BMS 0x722 / DID 0x01F0）", "soc" to v)
                    }
                }

                val dump = LeapIo.logDump()
                val out = dump.text
                val path = LeapIo.logPath
                if (dump.actionPath != turnLogPath) {
                    turnLogPath = dump.actionPath
                    // A different/mixed/cold source cannot finish the previous wheel's carousel.
                    state = state.copy(rawTpms = state.rawTpms.copy(position = null, pressures = emptyMap(), temperatures = emptyMap()))
                    turnBaseline = false
                    turnSeenAt = 0L
                    turnLeft = null
                    turnRight = null
                    Camera360Link.onTurnLogSourceChanged(this)
                }
                if (path == LeapIo.Path.NONE) {
                    state = state.invalidateMotion(System.currentTimeMillis())

                    // 第三百二十七轮：**不再主动拉 adbd**。
                    // 以前这里每 1.5 秒调一次 ensureAdb()，等于每次开机都把 adbd 拽起来，
                    // 屏幕上就跟着弹一次「允许 USB 调试」——而用户点了也不会永久生效。
                    // 现在缺权限只把状态写清楚，等用户去设置里点「一次性授权」。
                    lastError = if (PermGrant.logGranted(context)) {
                        "日志读取不可用（" + LeapLink.detail + "）"
                    } else {
                        "缺 READ_LOGS：设置 → 车控与数据 → 一次性授权"
                    }
                    Thread.sleep(3_000)
                    continue
                }

                lastError = null
                if (out.isNotEmpty()) {
                    val lines = out.lineSequence().filter { interesting(it) }.toList()
                    val sampledAt = System.currentTimeMillis()
                    val (next, changed) = LeapSignals.merge(state, lines, sampledAt,
                        pairRawTpms = dump.actionPath != LeapIo.Path.NONE)
                    if (changed) {
                        state = next
                        pushChanges(next)
                    }
                    // Deep, historical, cold-file and mixed batches never advance the camera edge state.
                    val turnEvidence = if (dump.actionPath != LeapIo.Path.NONE)
                        LeapSignals.freshTurnLines(lines, sampledAt, turnSeenAt) else emptyList()
                    if (turnEvidence.isNotEmpty()) {
                        turnSeenAt = turnEvidence.last().first
                        val (lamps, _) = LeapSignals.merge(
                            LeapState(turnLeft = turnLeft, turnRight = turnRight), turnEvidence.map { it.second }, sampledAt,
                        )
                        val previous = Camera360Policy.turnActive(turnLeft, turnRight)
                        val current = Camera360Policy.turnActive(lamps.turnLeft, lamps.turnRight)
                        turnLeft = lamps.turnLeft
                        turnRight = lamps.turnRight
                        if (turnBaseline && previous != current && current != null) {
                            Camera360Link.onTurnLogChanged(this, current)
                        }
                        // First eligible edge batch establishes the baseline; it cannot dispatch.
                        turnBaseline = true
                    }
                }
                ticks++
                // 2.0.58：`Settings.Global` 的空调/座椅状态**每 5 拍回读一次**。
                //
                // 为什么不能只靠日志：`strCarAirSwitch` / `strCarSeat1505` 是车机自己在
                // 原车面板、语音、座椅页里改的，很多固件**只写键、不推日志**。
                // 读 global 不需要任何权限，成本就是 4~6 次 ContentResolver 调用。
                if (ticks % 5L == 0L) syncHvacFromSettings()
                if (ticks % 60L == 0L) {
                    Logx.i(
                        LogTags.VEHICLE, "零跑通道心跳",
                        "io" to LeapIo.statusLine(),
                        "gear" to state.gear,
                        "soc" to state.socPercent,
                        "range" to state.rangeKm,
                        "ac" to state.acOn,
                    )
                }
                // 第318轮：900ms → 1500ms。车机上盲区辅助（blindcam）自己也在常驻读 logcat，
                // 桌面这边每 0.9 秒 fork 一个 `logcat -d` 太抢 CPU；慢 0.6 秒对仪表信号无感。
                Thread.sleep(1_500)
            } catch (_: InterruptedException) {
                return
            } catch (t: Throwable) {
                Logx.w(LogTags.VEHICLE, "零跑信号轮询异常", t)
                Thread.sleep(2_000)
            }
        }
    }

    private fun interesting(line: String): Boolean =
        line.contains("eventId") || line.contains("eventid") || line.contains("TPMSBean") ||
            line.contains("node_name") ||
            // 能耗 / 续航 / 充电：日志文件通道里这些行没有 eventId 前缀，
            // 以前会被这条过滤器整条丢掉（车辆页的功耗与能耗因此一直空着）。
            line.contains("updateEnergyData") || line.contains("CHARGE_REMAIN_DISTANCE") ||
            line.contains("mCurElectricity") || line.contains("mChargingState") ||
            // 整车 XML 报文（`NodeLength: 10 xmlStr: <carcontrol>…`）：电量 figure 只在这里出现
            line.contains("xmlStr") ||
            // 2.0.33：XML 也可能是**裸标签**形态（不带 `xmlStr:` 前缀），
            // 电量 / 续航就藏在这些标签里 —— 预过滤放开，交给 LeapSignals 的 XML_TAG 解析。
            line.contains("<figure") || line.contains("rangeStandard") ||
            line.contains("rangeDynamic") || line.contains("<fuel")

    /**
     * 空调温度/风量不一定有事件推送，开机先用 `Settings.Global` 播种一次。
     *
     * 这一步**不需要 ADB**：global 键普通 App 就能读。读不到（车机没写过）就保持 null。
     */
    private fun seedFromSettings() {
        var s = state
        LeapIo.readTempRaw(false)?.let { s = s.copy(tempDriverC = LeapSignals.tempC(it.toDouble())) }
        LeapIo.readTempRaw(true)?.let { s = s.copy(tempPassengerC = LeapSignals.tempC(it.toDouble())) }
        LeapIo.readGlobalInt(LeapSpec.AC_FAN)?.let { s = s.copy(fanLevel = it.coerceIn(0, 7)) }
        LeapIo.readGlobalInt(LeapSpec.AC_SWITCH)?.let { s = s.copy(acOn = it != 0) }
        // 第三百一十轮：不再拿 `strCarAirStatus == 0` 当 AUTO 真值播种。
        // 这个键是**写入通道**（0 自动 / 1 制冷），车机不会随原车面板回写；开机时它常年停在 0，
        // 于是网关一开始就认为「AUTO 已开」，用户点 AUTO 反而被 toggle 成关 → 表现就是 AUTO 没用。
        // AUTO 状态只认我们自己的写入（setHvac(AUTO) / 电源级联）与本机镜像。
        LeapIo.readGlobalInt(LeapSpec.AC_INNER)?.let { s = s.copy(innerLoop = it != 0) }
        state = s
        Logx.i(
            LogTags.HVAC, "零跑空调播种",
            "driverC" to s.tempDriverC,
            "passengerC" to s.tempPassengerC,
            "fan" to s.fanLevel,
            "io" to LeapIo.statusLine(),
        )
        // 顺手把车机上的 strCar* 键名留下来：找未标定的键（循环/除霜/氛围灯）只能靠这份清单。
        // 这条要 shell，没连上就跳过，别为此拉起 ADB。
        if (LeapLink.connected()) {
            val keys = LeapActuator.dumpStrCarKeys()
            if (keys.isNotEmpty()) {
                Logx.i(
                    LogTags.VEHICLE, "车机 strCar 键清单",
                    "count" to keys.size, "keys" to keys.joinToString("; ").take(1200),
                )
            }
        }
    }

    /**
     * 周期回读空调 / 座椅状态（2.0.58）。
     *
     * 只读 `Settings.Global`（不需要权限），读到就合并进快照；**读不到保持原值**，
     * 绝不拿 0 覆盖 —— 否则车机没写这个键时会把「开」刷成「关」。
     */
    private fun syncHvacFromSettings() {
        var s = state
        // 空调开关：`strCarAirSwitch` 0/1
        LeapIo.readGlobalInt(LeapSpec.AC_SWITCH)?.let { s = s.copy(acOn = it != 0) }
        LeapIo.readGlobalInt(LeapSpec.AC_FAN)?.let { s = s.copy(fanLevel = it.coerceIn(0, 7)) }
        LeapIo.readGlobalInt(LeapSpec.AC_INNER)?.let { s = s.copy(innerLoop = it != 0) }
        LeapIo.readTempRaw(false)?.let { s = s.copy(tempDriverC = LeapSignals.tempC(it.toDouble())) }
        LeapIo.readTempRaw(true)?.let { s = s.copy(tempPassengerC = LeapSignals.tempC(it.toDouble())) }
        // 座椅加热档位：0..3（写进去的就是这三个值的键）
        LeapIo.readGlobalInt(LeapSpec.SEAT_HEAT_DRIVER)
            ?.let { if (it in 0..3) s = s.copy(seatHeatDriver = it) }
        LeapIo.readGlobalInt(LeapSpec.SEAT_HEAT_PASSENGER)
            ?.let { if (it in 0..3) s = s.copy(seatHeatPassenger = it) }
        if (s != state) {
            state = s
            pushChanges(s)
        }
    }


    private fun pushChanges(next: LeapState) {
        // 快照先落地：设置页 / 其它模块读的是这个，不要等 UI 回调。
        lastState = next
        val before = lastPushed
        lastPushed = next
        // 空调开关：日志/设置键里的一个值，对应 UI 的**电源**与 **A/C** 两个键
        // （零跑只有一个「空调开关」，A/C 制冷跟着它走）。2.0.58 起两个都推，
        // 否则空调页的 A/C 键一直画成关。
        if (before.acOn != next.acOn) {
            next.acOn?.let {
                val v = if (it) 1 else 0
                emit(HvacIds.POWER, HvacIds.ZONE_GLOBAL, v)
                emit(HvacIds.AC, HvacIds.ZONE_GLOBAL, v)
            }
        }
        if (before.acAuto != next.acAuto) {
            next.acAuto?.let { emit(HvacIds.AUTO, HvacIds.ZONE_GLOBAL, if (it) 1 else 0) }
        }
        if (before.fanLevel != next.fanLevel) {
            next.fanLevel?.let { emit(HvacIds.FAN_SPEED, HvacIds.ZONE_GLOBAL, HvacCodec.fanRaw(it)) }
        }
        if (before.tempDriverC != next.tempDriverC) {
            next.tempDriverC?.let { emit(HvacIds.TEMP, HvacIds.ZONE_DRIVER, HvacCodec.tempRaw(it)) }
        }
        if (before.tempPassengerC != next.tempPassengerC) {
            next.tempPassengerC?.let { emit(HvacIds.TEMP, HvacIds.ZONE_PASSENGER, HvacCodec.tempRaw(it)) }
        }
        if (before.innerLoop != next.innerLoop) {
            next.innerLoop?.let { emit(HvacIds.CIRCULATION, HvacIds.ZONE_GLOBAL, if (it) 1 else 0) }
        }
        // 座椅加热（2.0.58）：以前只解析不推送，桌面上的「主驾/副驾加热」永远 0 档 ——
        // 用户反馈的「座椅加热不显示」就是这条断链。
        if (before.seatHeatDriver != next.seatHeatDriver) {
            next.seatHeatDriver?.let {
                emit(HvacIds.SEAT_HEAT, HvacIds.ZONE_DRIVER, HvacCodec.seatRaw(HvacIds.SEAT_HEAT, it))
            }
        }
        if (before.seatHeatPassenger != next.seatHeatPassenger) {
            next.seatHeatPassenger?.let {
                emit(HvacIds.SEAT_HEAT, HvacIds.ZONE_PASSENGER, HvacCodec.seatRaw(HvacIds.SEAT_HEAT, it))
            }
        }
    }

    private fun emit(func: Int, zone: Int, value: Int) {
        listeners.forEach { runCatching { it(func, zone, value) } }
    }

    override fun registerListener(listener: (Int, Int, Int) -> Unit) {
        if (!listeners.contains(listener)) listeners.add(listener)
    }

    override fun unregisterListener(listener: (Int, Int, Int) -> Unit) {
        listeners.remove(listener)
    }

    // ------------------------------------------------------------------ 读

    override fun readAll(): Map<Int, Int> {
        val s = state
        val map = HashMap<Int, Int>(10)
        s.acOn?.let { map[HvacIds.POWER] = if (it) 1 else 0 }
        s.acAuto?.let { map[HvacIds.AUTO] = if (it) 1 else 0 }
        s.fanLevel?.let { map[HvacIds.FAN_SPEED] = HvacCodec.fanRaw(it) }
        s.tempDriverC?.let { map[HvacIds.TEMP] = HvacCodec.tempRaw(it) }
        s.innerLoop?.let { map[HvacIds.CIRCULATION] = if (it) 1 else 0 }
        return map
    }

    override fun readValue(func: Int, zone: Int): Int? {
        val s = state
        return when (func) {
            HvacIds.POWER -> s.acOn?.let { if (it) 1 else 0 }
            HvacIds.AUTO -> s.acAuto?.let { if (it) 1 else 0 }
            HvacIds.FAN_SPEED -> s.fanLevel?.let { HvacCodec.fanRaw(it) }
            HvacIds.CIRCULATION -> s.innerLoop?.let { if (it) 1 else 0 }
            HvacIds.TEMP -> when (zone) {
                HvacIds.ZONE_PASSENGER -> s.tempPassengerC?.let { HvacCodec.tempRaw(it) }
                else -> s.tempDriverC?.let { HvacCodec.tempRaw(it) }
            }
            else -> null
        }
    }

    override fun rangeKm(): Int? = state.rangeKm

    /**
     * 油量百分比。
     *
     * **2.0.24 修正**：原来这里返回的是 [state] 的 `socPercent`（电量），
     * 于是增程车上「油量」那一行显示的是电量 —— 两个数被混成一个。
     * 现在油量只认 `eventId 3161`（内燃机能量百分比）；电量单独走 [socPercent]。
     */
    override fun fuelPercent(): Int? = state.fuelPercent

    /** 动力电池电量百分比（SOC）：logcat 优先，UDS（BMS）兜底。 */
    fun socPercent(): Int? = state.socPercent ?: state.socUds

    override fun ambientTempC(): Float? =
        state.freshNumber(com.cardesk.launcher.vehicle.signal.SignalKey.OUTSIDE_TEMP_C, System.currentTimeMillis())?.toFloat()

    fun insideTempC(): Float? =
        state.freshNumber(com.cardesk.launcher.vehicle.signal.SignalKey.INSIDE_TEMP_C, System.currentTimeMillis())?.toFloat()

    override fun tirePressures(): FloatArray? = state.freshTirePressures(System.currentTimeMillis())

    override fun speedKmhInt(): Int? =
        if (!alive) null else (state.freshObservation(com.cardesk.launcher.vehicle.signal.SignalKey.SPEED_KMH, System.currentTimeMillis())?.value as? Number)?.toInt()

    override fun gear(): Char? =
        if (!alive) null else (state.freshObservation(com.cardesk.launcher.vehicle.signal.SignalKey.GEAR, System.currentTimeMillis())?.value as? String)?.singleOrNull()

    /**
     * 总里程：优先 `eventId 10103`（仪表总里程）；不回填日志 `KMA`
     * （那是能量页的行程口径，不能冒充总里程）。
     */
    override fun odometerKm(): Int? =
        state.freshNumber(com.cardesk.launcher.vehicle.signal.SignalKey.ODOMETER_KM, System.currentTimeMillis())?.toInt()

    /** 瞬时功率（kW，由高压侧电压 × 电流算出来；正 = 放电，负 = 充电）。 */
    fun instantPowerKw(): Float? = state.freshPowerKw(System.currentTimeMillis())

    /** 平均油耗（L/100km，增程版）。 */
    fun avgOilL100(): Float? = state.avgOilL100

    /** 平均电耗（kWh/100km，`KWHA`）；纯电车上用它替代「平均油耗」那一行。 */
    fun avgKwhL100(): Float? = state.avgKwh

    /** 近光灯开/关（`C11CarXml` 的 `Close` / eventId 9112）；读不到 null。 */
    fun lowBeamOn(): Boolean? = state.lowBeam

    /** 左 / 右转向灯（eventId 9106 / 9107）；读不到 null。 */
    fun turnLeftOn(): Boolean? = state.turnLeft

    fun turnRightOn(): Boolean? = state.turnRight

    /** 6 项车身开口（4 门 + 机盖 + 后备箱），**true = 关**；未知项为 null。 */
    override fun bodyClosedItems(): List<Boolean?>? {
        val s = state
        val doors = s.doorsOpen
        if (doors == null && s.hoodOpen == null && s.trunkOpen == null) return null
        val out = ArrayList<Boolean?>(6)
        for (i in 0 until 4) out.add(doors?.getOrNull(i)?.let { !it })
        out.add(s.hoodOpen?.let { !it })
        out.add(s.trunkOpen?.let { !it })
        return out
    }

    /** 4 扇车窗，**true = 开**；未知项为 null。 */
    override fun windowsOpenItems(): List<Boolean?>? {
        val w = state.windowsPct ?: return null
        return List(4) { i -> w.getOrNull(i)?.let { it > 0 } }
    }

    // ------------------------------------------------------------------ 写

    /**
     * 车窗走 AdaptAPI 浮点通道的那条路，在零跑上换成**零跑自己的 SOME/IP**。
     *
     * [OemWindowController] 调的是
     * `writeCustomizeFunctionValue(BCM_FUNC_WINDOW_POS, 816, percent)`（领克 820A 口径），
     * 零跑车机没有这个功能号 —— 以前这一步直接返回 false，界面就报「车窗下发失败」。
     *
     * 全表给出的是 `1100~1103`（逐窗）/ `1120`（四窗同控），值域 **0..10**：
     * 百分比先四舍五入成档位再发，四窗一律同发（原车「一键开/关窗」就是 1120）。
     */
    override fun writeCustomizeFunctionValue(func: Int, zone: Int, value: Float): Boolean {
        if (func != WINDOW_POS_FUNC) return false
        val percent = value.coerceIn(0f, 100f).toInt()
        val ok = LeapActuator.windowPercent(percent)
        Logx.i(
            LogTags.WINDOW, "零跑车窗下发（SOME/IP 1120）",
            "percent" to percent, "pos" to SomeIpCtl.positionOf(percent), "ok" to ok,
        )
        return ok
    }

    /**
     * 写入一律排队、立即返回 true：车机落地有 0.3~1 秒延迟，
     * 让 UI 等这一次下发会把整屏卡住；真值和失败都由下一轮日志/回读纠正。
     */
    override fun setHvac(func: Int, zone: Int, value: Int): Boolean {
        when (func) {
            HvacIds.POWER -> {
                val on = value != 0
                // 关电源时车机一并退出 AUTO，本地也清掉，避免下次点 AUTO 被 toggle 成关
                state = state.copy(acOn = on, acAuto = if (on) state.acAuto else false)
                ask {
                    val ok = LeapActuator.acPower(on)
                    Logx.i(LogTags.HVAC, "零跑空调开关下发", "on" to on, "ok" to ok, "io" to LeapIo.statusLine())
                }
                return true
            }

            HvacIds.AC -> {
                // 只切压缩机，**不动总开关**：`acOn` 是「空调电源」，
                // 原来这里顺手写 acOn 会让点一下 A/C 就把整台空调关掉。
                val on = value != 0
                ask {
                    val ok = LeapActuator.acCompressor(on)
                    Logx.i(LogTags.HVAC, "零跑 AC 制冷下发", "on" to on, "ok" to ok)
                }
                return true
            }

            HvacIds.AC_MAX -> {
                val on = value != 0
                ask {
                    val ok = LeapActuator.acMax(on)
                    Logx.i(LogTags.HVAC, "零跑最大制冷下发", "on" to on, "ok" to ok)
                }
                return true
            }

            HvacIds.AUTO -> {
                val on = value != 0
                state = state.copy(acAuto = on)
                ask {
                    val ok = LeapActuator.autoMode(on)
                    Logx.i(LogTags.HVAC, "零跑 AUTO 下发", "on" to on, "ok" to ok)
                }
                return true
            }

            HvacIds.FAN_SPEED -> {
                val level = HvacCodec.fanLevel(value)
                state = state.copy(fanLevel = level)
                ask {
                    val ok = LeapActuator.setFan(level)
                    Logx.i(LogTags.HVAC, "零跑风量下发", "level" to level, "ok" to ok)
                }
                return true
            }

            HvacIds.TEMP -> return setTemp(zone, HvacCodec.tempFromRaw(value))

            HvacIds.CIRCULATION, HvacIds.CIRC_INNER -> {
                // 这里拿到的是 `HvacCodec.circulationRaw()` 的**功能号编码**
                // （内 0x10030101 / 外 0x10030102），两个都非 0。
                // 2.0.35 前用的是 `value != 0`，于是「外循环」也被判成内循环 ——
                // 再点一次永远写 1，车停在內循环不动，Dock 那个键看着就失效了。
                val inner = HvacCodec.circulationInner(value)
                state = state.copy(innerLoop = inner)
                ask {
                    val ok = LeapActuator.setInnerLoop(inner)
                    Logx.i(LogTags.HVAC, "零跑内循环下发", "inner" to inner, "ok" to ok)
                }
                return true
            }

            HvacIds.DEFROST_FRONT_MAX -> {
                val on = value != 0
                ask { LeapActuator.setDefrost(front = true, on = on) }
                return true
            }

            HvacIds.DEFROST_REAR -> {
                val on = value != 0
                ask { LeapActuator.setDefrost(front = false, on = on) }
                return true
            }

            HvacIds.SEAT_HEAT, HvacIds.SEAT_VENT -> {
                val heat = func == HvacIds.SEAT_HEAT
                val level = HvacCodec.seatLevel(func, value)
                val driver = zone == HvacIds.ZONE_DRIVER
                // 本地快照先跟手：`LeapState` 只解析得到**加热**两座（日志里是
                // FrontSeat01/02），通风没有对应字段 —— 通风的界面乐观更新由
                // `HvacLogic` 在调用前就做掉了，这里只补加热。
                state = if (heat) {
                    if (driver) state.copy(seatHeatDriver = level) else state.copy(seatHeatPassenger = level)
                } else {
                    state
                }
                ask {
                    val ok = LeapActuator.setSeat(driver, heat, level)
                    if (!ok) lastError = "座椅键没写进去（键名未标定或缺少写设置权限）"
                    Logx.i(
                        LogTags.HVAC, "零跑座椅下发",
                        "zone" to if (driver) "主驾" else "副驾",
                        "heat" to heat, "level" to level, "ok" to ok,
                    )
                }
                return true
            }

            else -> {
                // 座椅 / 吹风模式：这台车的键名还没标定，宁可不写也不乱写。
                Logx.w(
                    LogTags.HVAC, "零跑通道暂不支持该功能号",
                    "func" to "0x%08X".format(func),
                    "zone" to zone,
                )
                return false
            }
        }
    }

    override fun setTemp(zone: Int, celsius: Float): Boolean {
        val passenger = zone == HvacIds.ZONE_PASSENGER
        // 本地快照先跟手，UI 立刻变；下一轮日志再对齐真值。
        state = if (passenger) {
            state.copy(tempPassengerC = celsius)
        } else {
            state.copy(tempDriverC = celsius)
        }
        ask {
            val ok = LeapActuator.setTempC(passenger, celsius)
            Logx.i(LogTags.HVAC, "零跑温度下发", "zone" to zone, "celsius" to celsius, "ok" to ok)
        }
        return true
    }

    /**
     * 360 环影开/关。
     *
     * 零跑没有可写的 360 功能号（第三方 App 只能把环视**界面**拉起来，
     * 参数与视角都在它自己的服务里），所以这里就走公开的那条：
     * 开 = 启动环视 Activity，关 = 官方「返回桌面」广播（360 是全屏页，返回即关）。
     */
    override fun set360(on: Boolean): Boolean {
        if (on) {
            val pkgs = listOf("com.leapmotor.aroundview", "com.leapmotor.avm")
            for (p in pkgs) {
                val intent = runCatching { context.packageManager.getLaunchIntentForPackage(p) }
                    .getOrNull() ?: continue
                intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                val ok = runCatching { context.startActivity(intent) }.isSuccess
                Logx.i(LogTags.VEHICLE, "零跑 360 拉起", "pkg" to p, "ok" to ok)
                if (ok) return true
            }
            Logx.w(LogTags.VEHICLE, "车机上没有环视包", "tried" to pkgs.joinToString(","))
            return false
        }
        val outcome = LeapIo.broadcastRawOutcome(LeapSpec.ACT_BACK_HOME)
            .ifNotDispatched {
                val back = LeapShell.runResult("input keyevent 4; echo done", 5_000, allowBridge = false)
                // The existing completion marker is transport evidence only, not proof
                // that the OEM UI really closed.
                if (back.outcome.accepted && !back.out.contains("done")) WriteOutcome.UNCONFIRMED
                else back.outcome
            }
        return outcome.accepted
    }

    private inline fun ask(crossinline body: () -> Unit) {
        writer.execute { runCatching(body) }
    }

    companion object {

        /** 领克口径的车窗位置功能号（见 [com.cardesk.launcher.vehicle.OemWindowController]）。 */
        private const val WINDOW_POS_FUNC = 553845504
        /**
         * 深度抓取的最小间隔（毫秒）。
         *
         * 8000 行的 `-d` 要读上几百毫秒，绝不能跟着 900ms 的常规轮询跑；
         * 缺值期间 20 秒一次，值齐了以后 2 分钟一次（续航会随空调/驾驶慢慢变，
         * 但变化频率低到不需要更密）。
         */
        private const val DEEP_MIN_GAP_MS = 20_000L
        private const val DEEP_IDLE_MS = 120_000L

        /** UDS 电量兜底的间隔：网关是共享资源，一分钟一次足够。 */
        private const val UDS_INTERVAL_MS = 60_000L

        /**
         * 最近一次解析出来的车辆状态（只读快照，给设置页诊断与其它模块看）。
         *
         * 以前这些值只能从心跳日志里看，设置页想显示「续航读到了没」无从下手。
         */
        @Volatile
        var lastState: LeapState = LeapState()
            private set

        /**
         * 这台车是不是零跑：有零跑的车控/语音包，或系统属性里写着 Leapmotor。
         * 命中才把这个通道排到最前；其他车机上行为与原来完全一致。
         *
         * ## 第三百四十轮：判据从「包名 + 属性」放宽到「任何零跑痕迹」
         *
         * 原来的三条判据在**增程版**上会全部落空（`com.leapmotor.mediac11` 这类
         * 媒体包只有纯电版有），于是 `VehicleController` 直接跳到 AdaptAPI、
         * 再跳到模拟车 —— 界面上就是一片「模拟车辆」的假数据。
         *
         * 现在加了三条**与车型无关**的证据，任一命中即可：
         * - `/sdcard/leap_logcat` 目录存在（零跑车机日志服务专用目录）；
         * - `Settings.Global` 里有 `strCar*` 车控键（零跑车控键族）；
         * - 安装列表里有任意 `com.leapmotor.` 包。
         */
        fun probe(context: Context): Boolean {
            // ① 零跑自家的包（纯电版常见）
            val pkgs = listOf(
                "com.leapmotor.leapmotoriflyspeechservice",
                "com.leapmotor.mediac11",
                "com.leapmotor.appmarket",
            )
            for (p in pkgs) {
                val ok = runCatching {
                    context.packageManager.getPackageInfo(p, 0)
                    true
                }.getOrDefault(false)
                if (ok) return Logx.i(LogTags.VEHICLE, "零跑探测命中", "by" to "pkg", "pkg" to p).let { true }
            }

            // ② 车机日志目录（零跑日志服务 `/sdcard/leap_logcat`，增程/纯电都有）
            if (runCatching { java.io.File(LeapIo.LOG_DIR).isDirectory }.getOrDefault(false)) {
                Logx.i(LogTags.VEHICLE, "零跑探测命中", "by" to "logDir", "dir" to LeapIo.LOG_DIR)
                return true
            }

            // ③ `Settings.Global` 的车控键族（普通 App 可读，不需要权限）
            val cr = runCatching { context.contentResolver }.getOrNull()
            if (cr != null) {
                val hit = LeapSpec.STATUS_KEYS.any { key ->
                    runCatching { android.provider.Settings.Global.getString(cr, key) }
                        .getOrNull() != null
                }
                if (hit) {
                    Logx.i(LogTags.VEHICLE, "零跑探测命中", "by" to "strCarKey")
                    return true
                }
            }

            // ④ 任意零跑包（不点名，扫前缀；targetSdk 29 不受包可见性限制）
            val anyLeap = runCatching {
                context.packageManager.getInstalledPackages(0).any {
                    it.packageName.startsWith("com.leapmotor")
                }
            }.getOrDefault(false)
            if (anyLeap) {
                Logx.i(LogTags.VEHICLE, "零跑探测命中", "by" to "pkgPrefix")
                return true
            }

            // ⑤ 系统属性
            val props = listOf(
                "ro.product.brand", "ro.product.model", "ro.product.manufacturer",
                "ro.build.product", "ro.product.device", "ro.build.version.incremental",
            )
            return props.any { name ->
                val v = runCatching {
                    val clazz = Class.forName("android.os.SystemProperties")
                    val get = clazz.getMethod("get", String::class.java)
                    (get.invoke(null, name) as? String).orEmpty()
                }.getOrDefault("")
                v.contains("leapmotor", true) || v.contains("零跑")
            }
        }
    }
}
