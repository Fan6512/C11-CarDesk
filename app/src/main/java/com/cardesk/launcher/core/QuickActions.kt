package com.cardesk.launcher.core

import android.content.Context
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx

/**
 * 下滑快捷面板的「自动任务动作」快捷方式清单。
 *
 * 自动任务编辑器里有几十个执行动作（[ScheduledTasks.actions]），此前快捷面板的
 * 「快捷胶囊」只能选 [SceneQuickControls.ALL] 里的 50 个车控开关 —— 温度 / 风量 /
 * Wi-Fi / 蓝牙 / 白天夜间模式 / 能量模式等自动任务动作在面板里根本选不到。
 *
 * 这里把 [ScheduledTasks.actions] 全量接进快捷面板：
 * - 存储 id 用 `auto:<ACTION>` 前缀，与 [SceneQuickControls] 的 id 不冲突；
 * - 需要目标值的动作（设定温度 / 风量 / 驾驶模式 / 座椅档位）在点击时用
 *   [ScheduledTasks.defaultActionTarget] 铺一个确定的目标（界面标签里写明）；
 * - 「打开应用 / 打开链接 / 语音播报」必须由用户填内容，不属于一键动作，不列入。
 */
object QuickActions {

    const val PREFIX = "auto:"

    data class Def(
        val id: String,
        val action: String,
        val label: String,
        val shortLabel: String,
        val category: String,
        val glyph: CtlGlyph,
        val target: String = "",
        val detail: String? = null,
    ) {
        /** 编辑器里显示的名字（带目标值说明）。 */
        val editorLabel: String
            get() = if (detail == null) label else "$label（$detail）"
    }

    /** 这些动作需要用户在自动任务编辑器里填应用 / 链接 / 播报文本，不能做成无参数的一键快捷。 */
    private val NEEDS_USER_INPUT = setOf(
        ScheduledTasks.ACTION_APP,
        ScheduledTasks.ACTION_URL,
        ScheduledTasks.ACTION_TTS,
    )

    /** 编辑器的分组顺序。 */
    val CATEGORY_ORDER = listOf(
        "座椅舒适", "空调", "车身与视野", "灯光", "驾驶模式", "场景模式", "能量", "系统", "其他",
    )

    private data class Meta(
        val short: String,
        val category: String,
        val glyph: CtlGlyph,
        val detail: String? = null,
    )

    private const val C_SEAT = "座椅舒适"
    private const val C_HVAC = "空调"
    private const val C_BODY = "车身与视野"
    private const val C_LIGHT = "灯光"
    private const val C_DRIVE = "驾驶模式"
    private const val C_SCENE = "场景模式"
    private const val C_ENERGY = "能量"
    private const val C_SYS = "系统"
    private const val C_OTHER = "其他"

    private val META: Map<String, Meta> = mapOf(
        ScheduledTasks.ACTION_SEAT_HEAT_DRIVER to Meta("主驾加热", C_SEAT, CtlGlyph.SEAT_HEAT, "2 档"),
        ScheduledTasks.ACTION_SEAT_HEAT_PASSENGER to Meta("副驾加热", C_SEAT, CtlGlyph.SEAT_HEAT, "2 档"),
        ScheduledTasks.ACTION_SEAT_VENT_DRIVER to Meta("主驾通风", C_SEAT, CtlGlyph.SEAT_VENT, "2 档"),
        ScheduledTasks.ACTION_SEAT_VENT_PASSENGER to Meta("副驾通风", C_SEAT, CtlGlyph.SEAT_VENT, "2 档"),

        ScheduledTasks.ACTION_CIRC_INNER to Meta("内循环", C_HVAC, CtlGlyph.LOOP),
        ScheduledTasks.ACTION_CIRC_OUTSIDE to Meta("外循环", C_HVAC, CtlGlyph.LOOP),
        ScheduledTasks.ACTION_HVAC_AC_ON to Meta("A/C开", C_HVAC, CtlGlyph.SNOW),
        ScheduledTasks.ACTION_HVAC_AC_OFF to Meta("A/C关", C_HVAC, CtlGlyph.SNOW),
        ScheduledTasks.ACTION_HVAC_AUTO_ON to Meta("AUTO开", C_HVAC, CtlGlyph.AUTO),
        ScheduledTasks.ACTION_HVAC_AUTO_OFF to Meta("AUTO关", C_HVAC, CtlGlyph.AUTO),
        ScheduledTasks.ACTION_HVAC_POWER_ON to Meta("空调开", C_HVAC, CtlGlyph.POWER),
        ScheduledTasks.ACTION_HVAC_POWER_OFF to Meta("空调关", C_HVAC, CtlGlyph.POWER),
        ScheduledTasks.ACTION_HVAC_MAX to Meta("最大制冷", C_HVAC, CtlGlyph.SNOW),
        ScheduledTasks.ACTION_SET_TEMP_DRIVER to Meta("主驾24℃", C_HVAC, CtlGlyph.PANEL, "24℃"),
        ScheduledTasks.ACTION_SET_TEMP_PASSENGER to Meta("副驾24℃", C_HVAC, CtlGlyph.PANEL, "24℃"),
        ScheduledTasks.ACTION_SET_FAN to Meta("风量3档", C_HVAC, CtlGlyph.FAN_UP, "3 档"),
        ScheduledTasks.ACTION_DEFROST_REAR_ON to Meta("后除霜", C_HVAC, CtlGlyph.DEFROST_REAR),
        ScheduledTasks.ACTION_DEFROST_REAR_OFF to Meta("关后除霜", C_HVAC, CtlGlyph.DEFROST_REAR),

        ScheduledTasks.ACTION_CLOSE_WINDOWS to Meta("关所有窗", C_BODY, CtlGlyph.WINDOW_CLOSE),
        ScheduledTasks.ACTION_OPEN_WINDOWS to Meta("开所有窗", C_BODY, CtlGlyph.WINDOW_OPEN),
        ScheduledTasks.ACTION_TRUNK_OPEN to Meta("开后备箱", C_BODY, CtlGlyph.TRUNK),
        ScheduledTasks.ACTION_TRUNK_CLOSE to Meta("关后备箱", C_BODY, CtlGlyph.TRUNK),
        ScheduledTasks.ACTION_WINDOW_LOCK_ON to Meta("窗锁开", C_BODY, CtlGlyph.WINDOW_LOCK),
        ScheduledTasks.ACTION_WINDOW_LOCK_OFF to Meta("窗锁关", C_BODY, CtlGlyph.WINDOW_LOCK),
        ScheduledTasks.ACTION_CHILD_LOCK_ON to Meta("童锁开", C_BODY, CtlGlyph.LOCK),
        ScheduledTasks.ACTION_CHILD_LOCK_OFF to Meta("童锁关", C_BODY, CtlGlyph.LOCK),
        ScheduledTasks.ACTION_MIRROR_FOLD to Meta("折后视镜", C_BODY, CtlGlyph.MIRROR),
        ScheduledTasks.ACTION_MIRROR_HEAT_ON to Meta("后视热开", C_BODY, CtlGlyph.MIRROR_HEAT),
        ScheduledTasks.ACTION_MIRROR_HEAT_OFF to Meta("后视热关", C_BODY, CtlGlyph.MIRROR_HEAT),
        ScheduledTasks.ACTION_WIPER_MAINT to Meta("雨刷维护", C_BODY, CtlGlyph.WIPER),

        ScheduledTasks.ACTION_LIGHT_OFF to Meta("灯光全关", C_LIGHT, CtlGlyph.OFF),
        ScheduledTasks.ACTION_LIGHT_AUTO to Meta("自动大灯", C_LIGHT, CtlGlyph.AUTO),
        ScheduledTasks.ACTION_LIGHT_LOW_ON to Meta("近光开", C_LIGHT, CtlGlyph.LAMP_LOW),
        ScheduledTasks.ACTION_LIGHT_LOW_OFF to Meta("近光关", C_LIGHT, CtlGlyph.LAMP_LOW),
        ScheduledTasks.ACTION_LIGHT_REAR_FOG_ON to Meta("后雾开", C_LIGHT, CtlGlyph.FOG_R),
        ScheduledTasks.ACTION_LIGHT_REAR_FOG_OFF to Meta("后雾关", C_LIGHT, CtlGlyph.FOG_R),

        ScheduledTasks.ACTION_DRIVE_MODE to Meta("舒适模式", C_DRIVE, CtlGlyph.WHEEL, "舒适"),

        ScheduledTasks.ACTION_SCENE_GUARD to Meta("守护模式", C_SCENE, CtlGlyph.SHIELD),
        ScheduledTasks.ACTION_SCENE_REST to Meta("小憩模式", C_SCENE, CtlGlyph.MOON),
        ScheduledTasks.ACTION_SCENE_CAMPING to Meta("露营模式", C_SCENE, CtlGlyph.TENT),
        ScheduledTasks.ACTION_SCENE_POWER_SAVE to Meta("省电模式", C_SCENE, CtlGlyph.BATTERY),
        ScheduledTasks.ACTION_SCENE_SENTINEL_ON to Meta("哨兵开", C_SCENE, CtlGlyph.LEAF),
        ScheduledTasks.ACTION_SCENE_SENTINEL_OFF to Meta("哨兵关", C_SCENE, CtlGlyph.LEAF),

        ScheduledTasks.ACTION_FORCE_CHARGE_ON to Meta("强制保电", C_ENERGY, CtlGlyph.BOLT),
        ScheduledTasks.ACTION_FORCE_CHARGE_OFF to Meta("关保电", C_ENERGY, CtlGlyph.BOLT),
        ScheduledTasks.ACTION_ENERGY_MODE_FUEL to Meta("燃油优先", C_ENERGY, CtlGlyph.LEAF),
        ScheduledTasks.ACTION_ENERGY_MODE_EV to Meta("纯电优先", C_ENERGY, CtlGlyph.BATTERY),

        ScheduledTasks.ACTION_WIFI_ON to Meta("WiFi开", C_SYS, CtlGlyph.WIFI),
        ScheduledTasks.ACTION_WIFI_OFF to Meta("WiFi关", C_SYS, CtlGlyph.WIFI),
        ScheduledTasks.ACTION_BLUETOOTH_ON to Meta("蓝牙开", C_SYS, CtlGlyph.BLUETOOTH),
        ScheduledTasks.ACTION_BLUETOOTH_OFF to Meta("蓝牙关", C_SYS, CtlGlyph.BLUETOOTH),
        ScheduledTasks.ACTION_HOTSPOT_ON to Meta("热点开", C_SYS, CtlGlyph.WIFI),
        ScheduledTasks.ACTION_HOTSPOT_OFF to Meta("热点关", C_SYS, CtlGlyph.WIFI),
        ScheduledTasks.ACTION_DAY_MODE to Meta("白天模式", C_SYS, CtlGlyph.SUN),
        ScheduledTasks.ACTION_NIGHT_MODE to Meta("夜间模式", C_SYS, CtlGlyph.MOON),

        ScheduledTasks.ACTION_PEDESTRIAN_OFF to Meta("行人音关", C_OTHER, CtlGlyph.PERSON),
        ScheduledTasks.ACTION_PEDESTRIAN_ON to Meta("行人音开", C_OTHER, CtlGlyph.PERSON),
        ScheduledTasks.ACTION_BACK_HOME to Meta("回桌面", C_OTHER, CtlGlyph.HOME),
    )

    /** 可加入快捷面板的全部自动任务动作（按 [ScheduledTasks.actions] 顺序）。 */
    val ALL: List<Def> = ScheduledTasks.actions().mapNotNull { (action, label) ->
        if (action in NEEDS_USER_INPUT) return@mapNotNull null
        val meta = META[action] ?: Meta(
            short = label.take(4),
            category = C_OTHER,
            glyph = CtlGlyph.POWER,
        )
        Def(
            id = PREFIX + action,
            action = action,
            label = label,
            shortLabel = meta.short,
            category = meta.category,
            glyph = meta.glyph,
            target = ScheduledTasks.defaultActionTarget(action, ""),
            detail = meta.detail,
        )
    }

    private val BY_ID: Map<String, Def> = ALL.associateBy { it.id }

    fun isAction(id: String): Boolean = id.startsWith(PREFIX)

    fun defOf(id: String): Def? = BY_ID[id]

    fun isValid(id: String): Boolean = BY_ID.containsKey(id)

    /**
     * 执行一个自动任务动作（用确定的目标值，不看自动任务条件）。
     *
     * @return true 已下发；false id 不认识
     */
    fun execute(context: Context, id: String): Boolean {
        val def = BY_ID[id] ?: return false
        val task = ScheduledTask(
            id = "quick-${def.action}",
            condition = ScheduledTasks.COND_BOOT,
            action = def.action,
            target = def.target,
            enabled = true,
        )
        // 动作会走车控广播 / shell / SOME/IP，别压在主线程的点击回调里。
        val app = context.applicationContext
        Thread({
            runCatching { AutomationEngine.executeAction(app, task) }
                .onFailure { Logx.w(LogTags.QUICK_PANEL, "快捷动作执行失败", it, "action" to def.action) }
        }, "quick-action").start()
        return true
    }
}
