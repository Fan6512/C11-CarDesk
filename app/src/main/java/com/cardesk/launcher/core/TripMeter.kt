package com.cardesk.launcher.core

/**
 * 当次行程里程（「每次开机清零」那一格）。
 *
 * ## 为什么要自己算
 *
 * 车机上能读到的里程有两种，**都不是**「本次开机跑了多少」：
 * - `odometerKm`（总里程，`10103` / `KMA`）：从出厂累计，永不归零；
 * - `updateEnergyData` 的 `EV_MILE` / `RE_ELEC_MILE`：车机自己的小计，
 *   要**手动**在能量页清零，锁车再上电不会归零。
 *
 * 用户要的是「这次开机到现在跑了多少」，所以只能在桌面进程里自己累计 ——
 * 进程重启（也就是每次开机 / 桌面被重启）就从 0 开始，正好是要的语义。
 *
 * ## 两个来源，各管一段
 *
 * - **仪表总里程差值**当「地板」：准（车机自己算的），但分辨率只有 1 km；
 * - **车速积分**当「细分」：0.1 km 级，但会漂（停车抖动、GPS 无关，纯轮速）。
 *
 * 取 `积分值` 夹在 `[总里程差值, 总里程差值 + 0.99]` 之间：
 * 仪表给整数、积分补小数，漂移最多 1 km —— 不会出现「跑 3 km 显示 7 km」。
 *
 * ## 边界
 *
 * - 总里程读不到（`-1`）：只用积分；
 * - 总里程**回退**（换仪表 / 车机复位）：基线跟着重设，不产生负数；
 * - 车速读不到：这一拍不加，避免拿 0 当真实速度；
 * - 两样都没有：返回 `null`，界面显示 `--`（不编 0）。
 *
 * 纯 Kotlin，不碰 Android —— 单测直接喂 `now` 就行。
 */
object TripMeter {

    /** 起始总里程（km）；-1 = 还没读到过。 */
    private var baseOdometer = -1

    /** 车速积分累计（km），用于补小数位。 */
    private var integratedKm = 0.0

    /** 上一拍的时间戳（ms，调用方给 `elapsedRealtime`）。 */
    private var lastAt = 0L

    /** 有没有拿到过任何可用数据。 */
    private var hasData = false

    /**
     * 每拍调一次（[com.cardesk.launcher.vehicle.currentVehicleInfo] 里 1 Hz）。
     *
     * @param odometerKm 总里程（km），读不到传 null / 负数
     * @param speedKmh 车速（km/h），读不到传 null
     * @param now 单调时钟（ms）；两拍间隔超过 10 秒按 0 处理（进程被冻过，别一次补一大段）
     * @return 当次行程里程（km）；完全没数据时 null
     */
    fun onTick(odometerKm: Int?, speedKmh: Float?, now: Long): Double? {
        val dt = if (lastAt == 0L) 0.0 else ((now - lastAt) / 1000.0).coerceIn(0.0, 10.0)
        lastAt = now

        val odo = odometerKm?.takeIf { it > 0 }
        if (odo != null && (baseOdometer < 0 || odo < baseOdometer)) {
            // 第一次见到总里程，或者总里程倒退了（换表 / 复位）→ 重新立基线。
            baseOdometer = odo
        }

        val speed = speedKmh?.takeIf { it.isFinite() && it > 0.5f }
        if (speed != null && dt > 0.0) {
            integratedKm += speed * dt / 3600.0
            hasData = true
        }

        val base = baseOdometer
        if (odo != null && base >= 0) {
            val byOdo = (odo - base).toDouble()
            hasData = true
            // 不足 1 km 时仪表还没动，用积分给个小数；够 1 km 后以仪表为准，
            // 积分只在 1 km 的格子里补小数（最多超出 0.99）。
            return if (byOdo <= 0.0) {
                integratedKm.coerceIn(0.0, 0.99)
            } else {
                integratedKm.coerceIn(byOdo, byOdo + 0.99)
            }
        }
        return if (hasData) integratedKm else null
    }

    /** 清零（手动「本程归零」时用；开机不需要，进程重启本身就是清零）。 */
    fun reset() {
        baseOdometer = -1
        integratedKm = 0.0
        lastAt = 0L
        hasData = false
    }
}
