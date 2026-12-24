package com.cardesk.launcher.core

/**
 * 「快捷车控」的可自定义清单（纯 Kotlin，可 JVM 单测）。
 *
 * ## 2.0.20 起：清单从 19 项扩到 44 项；2.0.21 补上车窗锁 / 后备箱 → 46 项
 *
 * 2.0.19 只有在设置页那张 32 键面板里才能摸到灯光 / 驾驶模式 / 场景 / 童锁，
 * 而**桌面卡片与 Dock 栏只能用 19 项**。用户要的是「这些键也能摆到桌面和 Dock」，
 * 所以把《C11 车机控制接口文档》（`Mariobolo/c11assistant`）里打通的能力
 * **全部并进这一份清单**，让卡片、Dock、设置页读同一个模型。
 *
 * ## 图标
 *
 * [ControlDef.glyph] 非空 = 用 [CtlGlyph] 自绘矢量线稿（桌面卡片、Dock 槽位共用）；
 * 为空 = 桌面卡片本来就有专属画法（座椅 / 空调 / 车身那一批，见 `ScenePage`）。
 */
object SceneQuickControls {

    const val MIN_SLOTS = 1

    /**
     * 卡片槽位上限。
     *
     * 卡片是 338×150 的固定格子：4 个键时窄卡会自动切 2×2，再多就挤不下，
     * 所以上限仍是 4（Dock 另有 [DockQuickApps.SLOTS] 个独立槽位）。
     */
    const val MAX_SLOTS = 4

    /** 持久化键：逗号分隔的车控动作 ID 列表。 */
    const val KEY = "scene_quick_controls_v1"

    /**
     * 单选类（驾驶模式）共用的「当前选中项」键。
     *
     * 键名与设置页那张 32 键面板**完全一致**（`drive_radio`，写进 `car_ctl_s_drive_radio`），
     * 否则同一个「驾驶模式」在两处会各记一套、高亮对不上。
     */
    fun radioKey(group: String): String = "${group}_radio"

    // —— 座椅舒适（4 项，三档循环 0→1→2→3→0）——
    const val SEAT_HEAT_DRIVER = "seat_heat_driver"
    const val SEAT_VENT_DRIVER = "seat_vent_driver"
    const val SEAT_HEAT_PASSENGER = "seat_heat_passenger"
    const val SEAT_VENT_PASSENGER = "seat_vent_passenger"

    // —— 空调快捷（8 项，走 VehicleController 真实状态）——
    const val MAX_FAN = "max_fan"
    const val HVAC_POWER = "hvac_power"
    const val HVAC_AC = "hvac_ac"
    const val HVAC_AUTO = "hvac_auto"
    const val HVAC_CIRC = "hvac_circ"
    const val DEFROST_FRONT = "defrost_front"
    const val DEFROST_REAR = "defrost_rear"
    const val HVAC_SYNC = "hvac_sync"

    /** 2026-12-14：方向盘加热（SOME/IP 1214 / 语义双通道）。 */
    const val STEER_HEAT = "steer_heat"

    // —— 空调快捷（3 项，2.0.20 新增：风量步进与面板）——
    const val FAN_UP = "ac_fan_up"
    const val FAN_DOWN = "ac_fan_down"
    const val AC_PANEL = "ac_panel"

    // —— 车身与视野（6 项；2.0.21 新增车窗锁）——
    const val CAM_360 = "cam_360"
    const val WINDOWS_CLOSE = "windows_close"
    const val WINDOWS_OPEN = "windows_open"
    const val WINDOW_LOCK = "window_lock"
    const val ISS_TOGGLE = "iss_toggle"

    // —— 尾门（2.0.21 新增）——
    const val TRUNK = "trunk"

    // —— 灯光（7 项，2.0.20 新增）——
    const val LIGHT_LOW = "light_low"
    const val LIGHT_HIGH = "light_high"
    const val LIGHT_FOG_FRONT = "light_fogf"
    const val LIGHT_FOG_REAR = "light_fogr"
    const val LIGHT_POSITION = "light_pos"
    const val LIGHT_AUTO = "light_auto"
    const val LIGHT_OFF = "light_off"

    // —— 驾驶模式（5 项单选，2.0.20 新增）——
    const val MODE_COMFORT = "mode_comfort"
    const val MODE_SPORT = "mode_sport"
    const val MODE_CUSTOM = "mode_custom"
    const val MODE_EXTREME = "mode_extreme"
    const val MODE_ECO = "mode_eco"

    // —— 驾驶与座舱（3 项）——
    const val DRIVE_MODE_CYCLE = "drive_mode_cycle"
    const val HOTSPOT_TOGGLE = "hotspot_toggle"

    // —— 场景模式（6 项，2.0.20 新增）——
    const val SCENE_GUARD = "scn_guard"
    const val SCENE_REST = "scn_rest"
    const val SCENE_EXPERIENCE = "scn_exp"
    const val SCENE_CAMPING = "scn_camp"
    const val SCENE_POWER_SAVE = "scn_save"
    const val SCENE_SENTINEL = "scn_sentinel"

    // —— 其他（4 项，2.0.20 新增）——
    const val CHILD_LOCK = "child_lock"
    const val AMBIENT_LIGHT = "ambient"
    const val PEDESTRIAN = "pedestrian"
    const val BACK_HOME = "back_home"

    // —— 2.0.23：按车友那套免权限通道补的四项 ——

    /** 后视镜折叠（`REARVIEW_MIRROR`，1 折叠 / 0 展开）。 */
    const val MIRROR_FOLD = "mirror_fold"

    /** 后视镜加热（语义通道 `后视镜加热`）。 */
    const val MIRROR_HEAT = "mirror_heat"

    /** 雨刷维护位（`WIPER_MAINTENANCE`）。 */
    const val WIPER_MAINT = "wiper_maint"

    /** 打开原车座椅设置页（`SEAT_SETTINGS_PAGE`）。 */
    const val SEAT_PAGE = "seat_page"

    enum class Category(val title: String) {
        SEAT("座椅舒适"),
        HVAC("空调快捷"),
        BODY("车身与视野"),
        LIGHT("灯光"),
        DRIVE("驾驶模式"),
        CABIN("驾驶与座舱"),
        SCENE("场景模式"),
        OTHER("其他"),
    }

    /** 按键的交互类型：决定点击后怎么下发、亮不亮。 */
    enum class Kind {
        /** 开关：点一下翻转，亮 = 我们最后发过的「开」。 */
        TOGGLE,

        /** 瞬时动作：只下发一次，永不常亮。 */
        MOMENT,

        /** 档位循环：0→1→2→3→0。 */
        LEVEL,

        /** 单选：点亮当前选中项，[ControlDef.group] 相同的键互斥。 */
        RADIO,
    }

    data class ControlDef(
        val id: String,
        val label: String,
        val description: String,
        val category: Category,
        val kind: Kind = Kind.TOGGLE,
        /** 单选分组（`Kind.RADIO` 用）。 */
        val group: String = "",
        /** 自绘图标；为空时桌面卡片用专属画法。 */
        val glyph: CtlGlyph? = null,
    )

    /** 全车目前支持的一键车控清单（共 50 项，均已打通真实车控通道；2.0.23 新增后视镜折叠/加热、雨刷维护、座椅页）。 */
    val ALL: List<ControlDef> = listOf(
        // 座椅舒适
        ControlDef(SEAT_HEAT_DRIVER, "主驾加热", "三档循环切换", Category.SEAT, Kind.LEVEL, glyph = CtlGlyph.SEAT_HEAT),
        ControlDef(SEAT_VENT_DRIVER, "主驾通风", "三档循环切换", Category.SEAT, Kind.LEVEL, glyph = CtlGlyph.SEAT_VENT),
        ControlDef(SEAT_HEAT_PASSENGER, "副驾加热", "三档循环切换", Category.SEAT, Kind.LEVEL, glyph = CtlGlyph.SEAT_HEAT),
        ControlDef(SEAT_VENT_PASSENGER, "副驾通风", "三档循环切换", Category.SEAT, Kind.LEVEL, glyph = CtlGlyph.SEAT_VENT),

        // 空调快捷
        ControlDef(MAX_FAN, "最大风挡", "MAX 7↔3 切换", Category.HVAC),
        ControlDef(HVAC_POWER, "空调电源", "一键开/关空调", Category.HVAC),
        ControlDef(HVAC_AC, "A/C 制冷", "压缩机开关", Category.HVAC),
        ControlDef(HVAC_AUTO, "AUTO 自动", "自动空调开关", Category.HVAC),
        ControlDef(HVAC_CIRC, "内外循环", "内循环↔外循环", Category.HVAC, glyph = CtlGlyph.LOOP),
        ControlDef(DEFROST_FRONT, "前除霜", "前风挡除霜开关", Category.HVAC, glyph = CtlGlyph.DEFROST_FRONT),
        ControlDef(DEFROST_REAR, "后除霜", "后窗/后视镜除霜", Category.HVAC, glyph = CtlGlyph.DEFROST_REAR),
        ControlDef(
            STEER_HEAT, "方向盘加热", "开/关方向盘加热",
            Category.HVAC, glyph = CtlGlyph.STEER_HEAT,
        ),
        ControlDef(HVAC_SYNC, "双区同步", "主副驾温度同步", Category.HVAC),
        ControlDef(FAN_UP, "风量 ＋", "风量升一档", Category.HVAC, Kind.MOMENT, glyph = CtlGlyph.FAN_UP),
        ControlDef(FAN_DOWN, "风量 −", "风量降一档", Category.HVAC, Kind.MOMENT, glyph = CtlGlyph.FAN_DOWN),
        ControlDef(AC_PANEL, "空调面板", "打开原车空调页", Category.HVAC, Kind.MOMENT, glyph = CtlGlyph.PANEL),
        ControlDef(SEAT_PAGE, "座椅设置", "打开原车座椅页", Category.SEAT, Kind.MOMENT, glyph = CtlGlyph.PANEL),

        // 车身与视野
        ControlDef(CAM_360, "360 全景", "一键开/关环影", Category.BODY, glyph = CtlGlyph.CAM_360),
        ControlDef(WINDOWS_CLOSE, "一键关窗", "四扇车窗全关", Category.BODY, glyph = CtlGlyph.WINDOW_CLOSE),
        ControlDef(WINDOWS_OPEN, "一键透气", "四扇车窗半开", Category.BODY, glyph = CtlGlyph.WINDOW_OPEN),
        ControlDef(
            WINDOW_LOCK, "车窗锁", "锁定后排车窗按键",
            Category.BODY, glyph = CtlGlyph.WINDOW_LOCK,
        ),
        ControlDef(ISS_TOGGLE, "自动启停", "切换发动机启停", Category.BODY),
        ControlDef(
            TRUNK, "后备箱", "尾门开 / 关（下发指令）",
            Category.BODY, glyph = CtlGlyph.TRUNK,
        ),
        ControlDef(
            MIRROR_FOLD, "后视镜折叠", "锁车折叠 / 展开外后视镜",
            Category.BODY, glyph = CtlGlyph.MIRROR,
        ),
        ControlDef(
            MIRROR_HEAT, "后视镜加热", "雨雪天除雾（语义通道）",
            Category.BODY, glyph = CtlGlyph.MIRROR_HEAT,
        ),
        ControlDef(
            WIPER_MAINT, "雨刷维护位", "雨刷立起来换胶条",
            Category.BODY, glyph = CtlGlyph.WIPER,
        ),

        // 灯光
        ControlDef(LIGHT_LOW, "近光灯", "近光开/关", Category.LIGHT, glyph = CtlGlyph.LAMP_LOW),
        ControlDef(LIGHT_HIGH, "远光灯", "远光开/关", Category.LIGHT, glyph = CtlGlyph.LAMP_HIGH),
        ControlDef(LIGHT_FOG_FRONT, "前雾灯", "前雾灯开/关", Category.LIGHT, glyph = CtlGlyph.FOG_F),
        ControlDef(LIGHT_FOG_REAR, "后雾灯", "后雾灯开/关", Category.LIGHT, glyph = CtlGlyph.FOG_R),
        ControlDef(LIGHT_POSITION, "示廓灯", "示廓灯开/关", Category.LIGHT, glyph = CtlGlyph.POS),
        ControlDef(LIGHT_AUTO, "自动大灯", "切到 AUTO 档", Category.LIGHT, Kind.MOMENT, glyph = CtlGlyph.AUTO),
        ControlDef(LIGHT_OFF, "灯光全关", "所有灯光熄灭", Category.LIGHT, Kind.MOMENT, glyph = CtlGlyph.OFF),

        // 驾驶模式
        ControlDef(MODE_COMFORT, "舒适模式", "悬挂/转向舒适", Category.DRIVE, Kind.RADIO, "drive", CtlGlyph.WHEEL),
        ControlDef(MODE_SPORT, "运动模式", "动力响应更积极", Category.DRIVE, Kind.RADIO, "drive", CtlGlyph.WHEEL),
        ControlDef(MODE_CUSTOM, "自定义模式", "个人化驾驶设定", Category.DRIVE, Kind.RADIO, "drive", CtlGlyph.WHEEL),
        ControlDef(MODE_EXTREME, "极致模式", "最强动力输出", Category.DRIVE, Kind.RADIO, "drive", CtlGlyph.WHEEL),
        ControlDef(MODE_ECO, "经济模式", "能耗优先", Category.DRIVE, Kind.RADIO, "drive", CtlGlyph.WHEEL),

        // 驾驶与座舱
        ControlDef(DRIVE_MODE_CYCLE, "驾驶模式", "按顺序循环切换", Category.CABIN),
        ControlDef(HOTSPOT_TOGGLE, "车载热点", "Wi-Fi 热点开关", Category.CABIN),

        // 场景模式
        ControlDef(SCENE_GUARD, "守护模式", "驻车监控开启", Category.SCENE, glyph = CtlGlyph.SHIELD),
        ControlDef(SCENE_REST, "小憩模式", "座椅放倒+空调", Category.SCENE, glyph = CtlGlyph.MOON),
        ControlDef(SCENE_EXPERIENCE, "体验模式", "展车演示状态", Category.SCENE, glyph = CtlGlyph.EYE),
        ControlDef(SCENE_CAMPING, "露营模式", "长时间驻车供电", Category.SCENE, glyph = CtlGlyph.TENT),
        ControlDef(SCENE_POWER_SAVE, "省电模式", "限制非必要用电", Category.SCENE, glyph = CtlGlyph.BATTERY),
        ControlDef(SCENE_SENTINEL, "哨兵模式", "异常震动留证", Category.SCENE, glyph = CtlGlyph.LEAF),

        // 其他
        ControlDef(CHILD_LOCK, "儿童锁", "后排车窗/车门锁定", Category.OTHER, glyph = CtlGlyph.LOCK),
        ControlDef(AMBIENT_LIGHT, "原车氛围灯", "内饰氛围灯开关", Category.OTHER, glyph = CtlGlyph.GLOW),
        ControlDef(PEDESTRIAN, "行人警示", "低速提示音开关", Category.OTHER, glyph = CtlGlyph.PERSON),
        ControlDef(BACK_HOME, "回桌面", "原车回到桌面", Category.OTHER, Kind.MOMENT, glyph = CtlGlyph.HOME),
    )

    private val BY_ID: Map<String, ControlDef> = ALL.associateBy { it.id }

    /** 默认 3 个槽位（与原版快捷车控卡片完全一致）。 */
    val DEFAULT_SLOTS: List<String> = listOf(
        SEAT_HEAT_DRIVER,
        SEAT_VENT_DRIVER,
        MAX_FAN,
    )

    fun defOf(id: String): ControlDef? = BY_ID[id]

    /**
     * 返回该车控项在 `ScenePage.hits` 中的命中键。
     *
     * 默认三项保留历史键名（`seatHeat` / `seatVent` / `maxFan`），确保既有交互与回归测试完全兼容。
     */
    fun hitKeyFor(id: String): String = when (id) {
        SEAT_HEAT_DRIVER -> "seatHeat"
        SEAT_VENT_DRIVER -> "seatVent"
        MAX_FAN -> "maxFan"
        else -> "qctrl_$id"
    }

    /**
     * 该项当前是否「亮」。
     *
     * 车机对这些广播不回执，所以只能以**我们最后发过的值**为准（`Prefs.ctlXxx`）。
     * 桌面卡片上原有的 19 项走 `VehicleController` 的真实状态，不经过这里。
     */
    fun isOn(prefs: Prefs, id: String): Boolean {
        val def = defOf(id) ?: return false
        // 2.0.23：能回读的项**以车机状态为准**（用户在原车面板 / 语音里改过也能同步）。
        // 回读不到（null）才落回「我们最后发过的值」。
        if (def.kind == Kind.TOGGLE) {
            stateSource?.invoke(id)?.let { return it }
        }
        return localIsOn(prefs, def)
    }

    /**
     * 车机状态回读钩子（2.0.23）。
     *
     * core 不直接依赖 vehicle 包，由 App 启动时挂上 `LeapStates::of`。
     * 返回 null 表示「这项没有可读状态」，不要覆盖本地记忆值。
     */
    @Volatile
    var stateSource: ((String) -> Boolean?)? = null

    private fun localIsOn(prefs: Prefs, def: ControlDef): Boolean = when (def.kind) {
        Kind.LEVEL -> prefs.ctlInt(def.id, 0) > 0
        Kind.RADIO -> prefs.ctlString(radioKey(def.group), "") == def.id
        Kind.TOGGLE -> prefs.ctlBool(def.id)
        Kind.MOMENT -> false
    }

    /** 解析逗号分隔字符串，过滤未知项与重复项，空时回落 [DEFAULT_SLOTS]。 */
    fun parse(csv: String): List<String> {
        if (csv.isBlank()) return DEFAULT_SLOTS
        return normalize(csv.split(','))
    }

    fun toCsv(ids: List<String>): String = normalize(ids).joinToString(",")

    /** 规整为合法 ID 列表（1..4 项，去重、剔除未知项；结果为空时回落默认）。 */
    fun normalize(raw: List<String>): List<String> {
        val seen = LinkedHashSet<String>(MAX_SLOTS)
        for (item in raw) {
            val id = item.trim()
            if (id in BY_ID && seen.size < MAX_SLOTS) {
                seen.add(id)
            }
        }
        return if (seen.isEmpty()) DEFAULT_SLOTS else seen.toList()
    }

    /** 追加一个车控项（已存在或已满 [MAX_SLOTS] 时原样返回）。 */
    fun add(current: List<String>, id: String): List<String> {
        val base = normalize(current)
        if (id !in BY_ID || id in base || base.size >= MAX_SLOTS) return base
        return base + id
    }

    /** 移除一个车控项（至少保留 [MIN_SLOTS] 项，避免卡片空白）。 */
    fun remove(current: List<String>, id: String): List<String> {
        val base = normalize(current)
        if (base.size <= MIN_SLOTS || id !in base) return base
        return base.filterNot { it == id }
    }

    /** 交换相邻或指定两个位置，用于调整卡片内按钮顺序。 */
    fun swap(current: List<String>, from: Int, to: Int): List<String> {
        val out = normalize(current).toMutableList()
        if (from !in out.indices || to !in out.indices || from == to) return out
        val tmp = out[from]
        out[from] = out[to]
        out[to] = tmp
        return out
    }

    interface Store {
        fun load(): List<String>
        fun save(ids: List<String>)
        fun resetDefault()
    }

    class PrefsStore(private val prefs: Prefs) : Store {
        override fun load(): List<String> = parse(prefs.stringValue(KEY, ""))
        override fun save(ids: List<String>) {
            prefs.setStringValue(KEY, toCsv(ids))
        }
        override fun resetDefault() {
            prefs.setStringValue(KEY, "")
        }
    }
}

/**
 * 自绘矢量图标清单（2.0.20 从 `ui/CarControlPanel.kt` 提到 core）。
 *
 * 提到 core 的原因：清单（[SceneQuickControls.ControlDef.glyph]）在 core，
 * 而图标画法在 ui —— 中间必须有一个**谁都能引用**的枚举，否则 core 要反向依赖 ui。
 * 画法仍在 `ui/CarIcons`，Dock 槽位另有一份位图工厂（`ui/CtlGlyphIcon`）。
 */
enum class CtlGlyph {
    POWER, SNOW, RECIRC, FAN_UP, FAN_DOWN, PANEL,
    SEAT_HEAT, SEAT_VENT,
    LAMP_LOW, LAMP_HIGH, FOG_F, FOG_R, POS, AUTO, OFF,
    WHEEL, SHIELD, MOON, EYE, TENT, BATTERY, LEAF,
    LOCK, GLOW, PERSON, HOME,
    /** 2.0.21：车窗锁（车窗轮廓 + 锁扣）。 */
    WINDOW_LOCK,
    /** 2.0.21：后备箱（车尾轮廓 + 抬起的尾门）。 */
    TRUNK,

    /** 2.0.23：后视镜折叠（镜面轮廓 + 折线）。 */
    MIRROR,

    /** 2.0.23：后视镜加热（镜面轮廓 + 热浪）。 */
    MIRROR_HEAT,

    /** 2.0.23：雨刷维护（雨刷臂 + 水滴）。 */
    WIPER,

    /**
     * 2026-12-14：方向盘加热（方向盘轮廓 + 上方三条热浪，对齐车友版）。
     *
     * 与 [MIRROR] / [MIRROR_HEAT] 同一路线 —— **解析绘制**，不用点集：
     * 方向盘是纯几何（圆 + 辐条），矢量化素材反而会在 28px 上长出锯齿。
     */
    STEER_HEAT,

    /** 2.0.42：一键关窗（车窗轮廓 + 合上的玻璃线）。 */
    WINDOW_CLOSE,

    /** 2.0.42：一键透气（车窗轮廓 + 三道进风线）。 */
    WINDOW_OPEN,

    /** 2.0.42：前除霜（前风挡梯形 + 热浪）。 */
    DEFROST_FRONT,

    /** 2.0.42：后除霜（后窗矩形 + 三条竖热浪）。 */
    DEFROST_REAR,

    /**
     * 2.0.42：内外循环（两条带箭头的环）。
     *
     * 与 [RECIRC] 分开：RECIRC 是「内循环」单项（缺口环 + 单箭头，用在空调页），
     * 这个画的是**切换**（两个环互相接），面板上「内外循环」这个开关语义是后者。
     */
    LOOP,

    /** 2.0.42：360 全景（车头正视 + 环视弧）。 */
    CAM_360,

    /** 快捷面板「自动任务动作」用到：Wi-Fi / 蓝牙 / 白天 / 强制保电。 */
    WIFI, BLUETOOTH, SUN, BOLT,
}
