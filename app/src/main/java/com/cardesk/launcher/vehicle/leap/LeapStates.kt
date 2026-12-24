package com.cardesk.launcher.vehicle.leap

import com.cardesk.launcher.core.SceneQuickControls

/**
 * 车辆开关的**真实状态回读**（2.0.23）。
 *
 * 之前卡片上的亮暗全是「我们最后发过的值」，车机自己在别处（原车面板、语音）
 * 改了也不会同步，用户看到的就是「键亮着但车里没开」。车友那版的做法是：
 * 状态一律从 `Settings.Global` 的 `strCar*` 键读 —— **读不需要任何权限**，
 * 写才需要。
 *
 * 这里只做「读 + 归一化成开关」，不做任何写入；写走 [SpeechCtl]。
 */
object LeapStates {

    /**
     * 状态缓存：桌面每帧都会问「这个键亮不亮」，直接进 ContentResolver
     * 每帧 4 次 IPC 会把绘制拖慢，所以 1.5 秒内复用同一个结果。
     */
    private val cache = HashMap<String, Pair<Long, Boolean?>>()
    private const val TTL_MS = 1_500L

    /** 数值型状态（能量模式 `strCar1609`）自己的缓存，别和开关型混在一个 Map 里。 */
    private val intCache = HashMap<String, Pair<Long, Int?>>()

    private fun cached(key: String): Boolean? {
        val now = android.os.SystemClock.elapsedRealtime()
        cache[key]?.let { (at, v) -> if (now - at < TTL_MS) return v }
        val v = readSwitch(key)
        cache[key] = now to v
        return v
    }

    private fun cachedInt(key: String): Int? {
        val now = android.os.SystemClock.elapsedRealtime()
        intCache[key]?.let { (at, v) -> if (now - at < TTL_MS) return v }
        val v = LeapIo.readGlobalInt(key)
        intCache[key] = now to v
        return v
    }

    /** 手动失效（刚下发完要立刻看结果）。 */
    fun invalidate() {
        cache.clear()
        intCache.clear()
    }

    /** 读一个开关型状态；读不到返回 null（界面保持原样，不误判成「关」）。 */
    private fun readSwitch(key: String): Boolean? {
        val raw = LeapIo.readGlobal(key) ?: return null
        val v = raw.trim().lowercase()
        return when (v) {
            "1", "true", "on", "open", "opened" -> true
            "0", "false", "off", "close", "closed" -> false
            else -> v.toIntOrNull()?.let { it != 0 }
        }
    }

    fun childLock(): Boolean? = cached(LeapSpec.ST_CHILD_LOCK)
    fun windowLock(): Boolean? = cached(LeapSpec.ST_WINDOW_LOCK)
    fun mirrorHeat(): Boolean? = cached(LeapSpec.ST_MIRROR_HEAT)
    fun rearDefrost(): Boolean? = cached(LeapSpec.ST_REAR_DEFROST)
    fun sentinel(): Boolean? = cached(LeapSpec.ST_SENTINEL)
    fun ambientOn(): Boolean? = cached(LeapSpec.ST_AMBIENT_ON)

    /** 强制保电开关（增程；`strCar1621`，读不需要权限）。 */
    fun forceCharge(): Boolean? = cached(LeapSpec.ST_FORCE_CHARGE)

    /**
     * 能量模式原始值（增程；`strCar1609`）：0 纯电优先 / 1 燃油优先 / 2 极限纯电。
     *
     * 读不到返回 null（纯电车型没有这个键）—— 调用方不要拿 0 兜底。
     */
    fun powerMode(): Int? = cachedInt(LeapSpec.ST_POWER_MODE)

    /** 能量模式短标签（`极限纯电` / `纯电优先` / `燃油优先`）；读不到返回 null。 */
    fun powerModeLabel(): String? = EnergyMode.labelForSetting(powerMode())

    /** 氛围灯颜色序号（0..16），读不到返回 null。 */
    fun ambientColor(): Int? = LeapIo.readGlobalInt(LeapSpec.ST_AMBIENT_COLOR)

    /** 主/副驾温度（℃）。车机存的是 0.5℃ 编码，这里除回人类读法。 */
    fun tempC(passenger: Boolean): Float? {
        val raw = LeapIo.readGlobalInt(if (passenger) LeapSpec.TEMP_PASSENGER else LeapSpec.TEMP_DRIVER)
            ?: return null
        if (raw < 32 || raw > 64) return null
        return raw / 2f
    }

    /** 当前是不是白天（`C11_SREENMODE` = 1 白天 / 0 夜间）。 */
    fun isDayMode(): Boolean? = readSwitch(LeapSpec.ST_DAY_MODE)

    /** 空调开关（`strCarAirSwitch`）；读不到 null。2.0.58 起快捷面板磁贴也吃这个值。 */
    fun acOn(): Boolean? = cached(LeapSpec.AC_SWITCH)

    /** 座椅加热档位（0..3）；读不到 null（不拿 0 冒充「关」）。 */
    fun seatHeatLevel(driver: Boolean): Int? {
        val raw = cachedInt(if (driver) LeapSpec.SEAT_HEAT_DRIVER else LeapSpec.SEAT_HEAT_PASSENGER)
        return raw?.takeIf { it in 0..3 }
    }

    /**
     * 快捷车控清单里那些**能回读**的项。
     *
     * 返回 null 表示「这项没有可读状态」（例如灯光 / 驾驶模式 / 场景），
     * 调用方继续用本地记忆值，不要因为读不到就把键画灰。
     */
    fun of(id: String): Boolean? = when (id) {
        SceneQuickControls.CHILD_LOCK -> childLock()
        SceneQuickControls.WINDOW_LOCK -> windowLock()
        SceneQuickControls.AMBIENT_LIGHT -> ambientOn()
        SceneQuickControls.DEFROST_REAR -> rearDefrost()
        SceneQuickControls.SCENE_SENTINEL -> sentinel()
        // `strCarMirrorHeart` 是车友 smali 里的相机键：后视镜加热
        SceneQuickControls.MIRROR_HEAT -> mirrorHeat()
        // 2.0.58：空调开关 / 座椅加热（原来这两项只有本地记忆值，车机在别处改了桌面不跟）
        SceneQuickControls.HVAC_POWER, SceneQuickControls.HVAC_AC -> acOn()
        SceneQuickControls.SEAT_HEAT_DRIVER -> seatHeatLevel(true)?.let { it > 0 }
        SceneQuickControls.SEAT_HEAT_PASSENGER -> seatHeatLevel(false)?.let { it > 0 }
        else -> null
    }

    /** 诊断一行：这批状态键在车上到底读不读得到。 */
    fun statusLine(): String {
        fun f(v: Boolean?): String = when (v) {
            true -> "开"
            false -> "关"
            null -> "—"
        }
        return "童锁 " + f(childLock()) + " 车窗锁 " + f(windowLock()) +
            " 后视镜加热 " + f(mirrorHeat()) + " 后除霜 " + f(rearDefrost()) +
            " 哨兵 " + f(sentinel()) + " 氛围灯 " + f(ambientOn()) +
            " 强制保电 " + f(forceCharge()) +
            " 能量模式 " + (powerModeLabel() ?: "—") +
            "(strCar1609=" + (powerMode()?.toString() ?: "—") + ")" +
            " 温度 " + (tempC(false)?.toString() ?: "—")
    }
}
