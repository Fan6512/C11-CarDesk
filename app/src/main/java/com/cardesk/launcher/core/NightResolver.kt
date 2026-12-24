package com.cardesk.launcher.core

import android.content.Context
import java.util.Calendar

/**
 * 日夜判定的**统一入口** —— 桌面主题和仪表歌词投射服务都用它。
 *
 * ## 为什么要抽出来（第一百三十七轮）
 *
 * 仪表歌词的配色要跟着日夜走。最初的做法是让投射服务直接读
 * [Skin.isNight]（桌面主题的单例），看着够简单，实测有两个坑：
 *
 * 1. **桌面没起来时这个值是死的**。
 *    开机广播（`BootReceiver`）会**独立**把投射服务拉起来 ——
 *    那时桌面还没跑过一次，`Skin.apply()` 从没被调过，
 *    `Skin.isNight` 停在初始值（夜间）。
 *    结果就是：白天的白色仪表上，投的是浅青字 —— 跟用户反馈的一模一样。
 * 2. **桌面被销毁后这个值会过期**。
 *    投射服务是前台服务、活在桌面那个进程里；桌面 Activity 一旦被销毁，
 *    每秒的刷新循环就停了，`Skin.isNight` 冻在最后一次的值上。
 *
 * 所以改成：**两边各自去问同一个解析器**。
 * 解析器把四个来源按优先级排好（见 [DayNight.resolveNightUi]），
 * 桌面和仪表歌词问的是同一个函数、读的是同一批缓存，
 * 所以「桌面是日间、仪表歌词是夜间」这种劈叉不会发生。
 *
 * ## 四个来源（优先级见 [DayNight]）
 *
 * 1. **系统 UI 夜间态**（`UiModeManager`）—— 默认那一档「跟随安卓」就走它；
 * 2. 车机光感（AdaptAPI 昼夜通道 `Twlibrists` 真光照）；
 * 3. 车机日间模式功能值（真车恒为 AUTO，明暗要从第 2 条拿）；
 * 4. 上次应用的夜间态（全读不到时的兜底）。
 *
 * 高德广播的日夜信号（[amapNightUi]）**已不参与判定**（第三百四十一轮）：
 * 高德不发 / 发得晚 / 导航没开就不发，与其悬在那上面，不如直接跟系统。
 * 这个值还留着，只给诊断页看。
 *
 * 再加「跟随本地时间」这一档（用户自己设的时段表）。
 */
object NightResolver {

    /**
     * 高德最近一次报的日夜态（`null` = 没收到过高德信号）。
     *
     * **只用于诊断显示**，不参与日夜判定 —— 见类注释。
     */
    @Volatile
    var amapNightUi: Boolean? = null
        private set

    /** 桌面收到高德「我切成白天/黑夜了」的广播时调这个。 */
    fun onAmapDayNight(nightUi: Boolean) {
        amapNightUi = nightUi
    }

    /** 当前这一分钟是当天第几分钟（给「跟随本地时间」用）。 */
    fun minuteOfDay(): Int {
        val cal = Calendar.getInstance()
        return DayNight.minuteOfDay(cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE))
    }

    /** 后台采样缓存的车机日间模式原始功能值（避免主线程 1Hz 同步 Binder 读）。 */
    @Volatile
    private var cachedCarDayModeRaw: Int? = null

    /** 后台采样器是否已采过至少一轮日夜信号。 */
    @Volatile
    private var backgroundSampled: Boolean = false

    /**
     * 在后台线程刷新车机光感与日间模式功能值缓存（由 [com.cardesk.launcher.vehicle.VehicleSignalSampler] 调用）。
     *
     * 主线程 [resolve] 只读 `@Volatile` 缓存，彻底避免 1Hz 刷新循环里发生同步 Binder IPC
     * 或固件异常堆栈打印导致的 `slow_ui_thread`。
     */
    fun refreshBackgroundSignals() {
        com.cardesk.launcher.vehicle.AdaptapiDayNight.pollNightUiIfNeeded()
        cachedCarDayModeRaw = try {
            com.cardesk.launcher.vehicle.VehicleController.gateway.readValue(
                DayNightSource.FUNCTION_DAYMODE_SETTING,
                com.cardesk.launcher.vehicle.HvacIds.ZONE_GLOBAL,
            )
        } catch (_: Throwable) {
            null
        }
        backgroundSampled = true
    }

    /** 清空后台缓存（仅供单测）。 */
    fun resetCacheForTest() {
        cachedCarDayModeRaw = null
        backgroundSampled = false
    }

    /**
     * 当前是夜间吗 —— 桌面与投射服务共用的那一份判定。
     *
     * @param prefs 用户的日夜模式设置（总开关 / 模式 / 时段表）。
     * @param context 读系统 UI 夜间态要 Context；传 `null` 就跳过这一路。
     */
    fun resolve(prefs: Prefs, context: Context?): Boolean =
        resolve(prefs, context, minuteOfDay())

    /** [resolve] 的重载：分钟数由调用方给（便于测试）。 */
    fun resolve(prefs: Prefs, context: Context?, minuteOfDay: Int): Boolean {
        // 快路径 1：未开启日夜自动切换，直接返回上次应用值，零 Binder / 零 SDK 调用
        if (!prefs.dayNightEnabled) return prefs.lastAppliedNight() ?: true
        val mode = DayNight.normalizeMode(prefs.dayNightMode)
        // 快路径 2：跟随本地时间，纯内存分钟段计算，零 Binder / 零 SDK 调用
        if (mode == DayNight.MODE_FOLLOW_TIME) {
            return DayNight.isNight(minuteOfDay, prefs.dayStartMin, prefs.nightStartMin)
        }
        // 快路径 3：跟随安卓 → 系统夜间态直接命中（高德灯带项目一直走这条路，最稳）
        if (mode == DayNight.MODE_FOLLOW_SYSTEM) {
            systemNightUi(context)?.let { return it }
        }
        // 需要光感/车端/系统信号回落：优先读取后台缓存，不在主线程同步打 Binder
        val lightNight = com.cardesk.launcher.vehicle.AdaptapiDayNight.cachedNightUi()
        if (lightNight != null) return lightNight
        val sysNight = systemNightUi(context)
        val carNight = cachedCarDayModeNight(sysNight)
        return DayNight.resolveNightUi(
            enabled = true,
            mode = mode,
            minuteOfDay = minuteOfDay,
            dayStartMin = prefs.dayStartMin,
            nightStartMin = prefs.nightStartMin,
            amapNightUi = amapNightUi,
            sensorNightUi = null,
            carNightUi = carNight,
            systemNightUi = sysNight,
            lastAppliedNightUi = prefs.lastAppliedNight(),
        )
    }

    /**
     * 六个信号源 + 解析结果的**全量快照**（实车闪屏诊断，第三百零三轮）。
     *
     * 优先读后台缓存，不在主线程同步打车控 Binder。
     */
    fun snapshotSignals(prefs: Prefs, context: Context?): List<Pair<String, Any?>> {
        val lightNight = com.cardesk.launcher.vehicle.AdaptapiDayNight.cachedNightUi()
        val sysNight = systemNightUi(context)
        val carNight = cachedCarDayModeNight(sysNight)
        val minute = minuteOfDay()
        val result = DayNight.resolveNightUi(
            enabled = prefs.dayNightEnabled,
            mode = prefs.dayNightMode,
            minuteOfDay = minute,
            dayStartMin = prefs.dayStartMin,
            nightStartMin = prefs.nightStartMin,
            amapNightUi = amapNightUi,
            sensorNightUi = lightNight,
            carNightUi = carNight,
            systemNightUi = sysNight,
            lastAppliedNightUi = prefs.lastAppliedNight(),
        )
        return listOf(
            "night" to result,
            "amap" to amapNightUi,
            "sensor" to lightNight,
            "car" to carNight,
            "system" to sysNight,
            "minute" to minute,
            "enabled" to prefs.dayNightEnabled,
            "mode" to prefs.dayNightMode,
        )
    }

    private fun cachedCarDayModeNight(systemNight: Boolean?): Boolean? {
        if (backgroundSampled) {
            return cachedCarDayModeRaw?.let { DayNightSource.nightFromCarValue(it, systemNight) }
        }
        return carDayModeNight(systemNight)
    }

    /**
     * 车机日间模式功能值（`538247424`）。
     *
     * 真车上这个值**恒为 AUTO**，而 AUTO 的明暗只能从光感通道拿 ——
     * 所以 AUTO 时这里回落到系统 UI 的夜间态（由 [systemNightUi] 传入）。
     */
    private fun carDayModeNight(systemNight: Boolean?): Boolean? = try {
        val gateway = com.cardesk.launcher.vehicle.VehicleController.gateway
        val value = gateway.readValue(
            DayNightSource.FUNCTION_DAYMODE_SETTING,
            com.cardesk.launcher.vehicle.HvacIds.ZONE_GLOBAL,
        )
        value?.let { DayNightSource.nightFromCarValue(it, systemNight) }
    } catch (e: Throwable) {
        // 车控通道还没连上（服务比桌面先起来时就是这样）⇒ 这一路读不到，
        // 让 DayNight 按优先级回落到下一路。
        null
    }

    /**
     * 系统当前的**实际昼夜** —— 「跟随安卓」那一档的主来源。
     *
     * ## 为什么不能只看 `UiModeManager.getNightMode()`（2.0.18 修）
     *
     * `getNightMode()` 返回的是**设置值**：`NIGHT_AUTO(0)` / `NIGHT_NO(1)` / `NIGHT_YES(2)`。
     * 车机的日夜是**自动**的，这个值恒为 `AUTO`，于是老代码走进 `else -> null`，
     * 判成「读不到」—— 日间/夜间就永远停在第一次应用的那个值上，**切换不生效**。
     *
     * 真正随时随刻算好的是**配置里的 `uiMode`**：系统按时间/日出日落算出明暗后
     * 会派发 configuration 变化，`UI_MODE_NIGHT_MASK` 这一位就是当前明暗。
     * 这台车机（Android 9）实测有效，且系统日夜一切换，下一帧就能读到新值。
     *
     * 读不到（`NIGHT_UNDEFINED`）时才退回 `UiModeManager` 的设置值 ——
     * 此时返回明确的日/夜仍然可用。
     */
    fun systemNightUi(context: Context?): Boolean? {
        val ctx = context ?: return null
        // 主路径：当前生效的配置（自动模式下也是准的）。
        runCatching {
            val mask = ctx.resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK
            if (mask == android.content.res.Configuration.UI_MODE_NIGHT_YES) return true
            if (mask == android.content.res.Configuration.UI_MODE_NIGHT_NO) return false
        }
        // 兜底：设置值（只在用户明确「始终日间 / 始终夜间」时有意义）。
        return try {
            val um = ctx.getSystemService(Context.UI_MODE_SERVICE) as? android.app.UiModeManager
            when (um?.nightMode) {
                android.content.res.Configuration.UI_MODE_NIGHT_YES -> true
                android.content.res.Configuration.UI_MODE_NIGHT_NO -> false
                else -> null
            }
        } catch (e: Throwable) {
            null
        }
    }
}
