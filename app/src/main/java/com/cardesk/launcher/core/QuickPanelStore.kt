package com.cardesk.launcher.core

/**
 * 快捷车控面板的存储（设计稿 v2，第 276 轮）。
 *
 * ## 为什么单独一个 Store
 *
 * 面板有四组可自定义的东西（车控、快捷胶囊、车辆信息、两张滑杆）外加一张用户车图，
 * 全是「读不到就用默认、解析失败也回落默认」的同一套语义。散在 [Prefs] 里会变成
 * 十几个 getter，这里统一收口，也让面板本身不碰 SharedPreferences。
 *
 * ## 键名
 *
 * | key | 类型 | 说明 |
 * | --- | --- | --- |
 * | `quick_panel_enabled` | Bool | 下滑手势总开关，默认 true |
 * | `quick_panel_controls` | CSV | 车控 id，4–8 个，顺序即显示顺序 |
 * | `quick_panel_pills` | CSV | 底部快捷胶囊 id，最多 6 个 |
 * | `quick_panel_infos` | CSV | 车辆信息 id，2–9 个 |
 * | `quick_panel_sliders` | CSV | 两张滑杆的 id，默认 `bright,vol` |
 * | `quick_panel_vehicle` | String | 自定义车图文件名，空 = 默认剪影 |
 * | `quick_panel_car_hint_seen` | Bool | 「长按更换图片」提示是否看过 |
 *
 * 车控 id 直接用 [SceneQuickControls] 里那 50 项，不另建一套 —— 面板、桌面「快捷车控」
 * 卡片、设置页「车控快捷键」共享同一份清单。
 */
class QuickPanelStore(private val prefs: Prefs) {

    companion object {
        const val KEY_ENABLED = "quick_panel_enabled"
        const val KEY_CONTROLS = "quick_panel_controls"
        const val KEY_PILLS = "quick_panel_pills"
        const val KEY_INFOS = "quick_panel_infos"
        const val KEY_SLIDERS = "quick_panel_sliders"
        const val KEY_VEHICLE = "quick_panel_vehicle"
        const val KEY_CAR_HINT_SEEN = "quick_panel_car_hint_seen"

        /** 宫格上限：4 列 × 2 行。 */
        const val MAX_CONTROLS = 8

        /** 下限：一排都排不满就没意义了。 */
        const val MIN_CONTROLS = 4

        /** 快捷胶囊最多 6 个（一排等分）。 */
        const val MAX_PILLS = 6

        /** 信息格上限：3 列 × 3 行。 */
        const val MAX_INFOS = 9

        const val MIN_INFOS = 2

        /** 默认八控：用户上车第一分钟会按的那八个。 */
        val DEFAULT_CONTROLS = listOf(
            SceneQuickControls.SEAT_HEAT_DRIVER,
            SceneQuickControls.SEAT_VENT_DRIVER,
            SceneQuickControls.SEAT_HEAT_PASSENGER,
            SceneQuickControls.SEAT_VENT_PASSENGER,
            SceneQuickControls.WINDOWS_CLOSE,
            SceneQuickControls.WINDOWS_OPEN,
            SceneQuickControls.DEFROST_REAR,
            SceneQuickControls.HVAC_CIRC,
        )

        /** 默认六胶囊。 */
        val DEFAULT_PILLS = listOf(
            SceneQuickControls.DEFROST_FRONT,
            SceneQuickControls.CHILD_LOCK,
            SceneQuickControls.WINDOW_LOCK,
            SceneQuickControls.MIRROR_HEAT,
            SceneQuickControls.CAM_360,
            SceneQuickControls.BACK_HOME,
        )

        /** 默认六项车辆信息。 */
        val DEFAULT_INFOS = listOf(
            InfoSpec.RANGE, InfoSpec.SOC, InfoSpec.FUEL,
            InfoSpec.TRIP, InfoSpec.ODO, InfoSpec.AVG_FUEL,
        )

        /** 两张滑杆。顺序即左右顺序。 */
        val DEFAULT_SLIDERS = listOf(SliderSpec.BRIGHTNESS, SliderSpec.VOLUME)

        /** 所有可选信息项（面板「编辑信息」抽屉按这个顺序排）。 */
        val ALL_INFOS: List<InfoSpec> = InfoSpec.entries.toList()
    }

    /**
     * 车辆信息项。
     *
     * 数值来源是 `VehicleInfo` / 云端能量包，读不到一律显示 `--` ——
     * 沿用桌面既有约定，**绝不用 0 冒充**（0 续航和读不到是两件事）。
     */
    enum class InfoSpec(val id: String, val label: String, val unit: String) {
        RANGE("range", "剩余续航", "km"),
        SOC("soc", "电量", "%"),
        FUEL("fuel", "油量", "%"),
        FUEL_L("fuel_l", "剩余油量", "L"),
        TRIP("trip", "小计里程", "km"),
        ODO("odo", "总里程", "km"),
        AVG_FUEL("avg_fuel", "平均油耗", "L/100km"),
        AVG_KWH("avg_kwh", "平均电耗", "kWh/100km"),
        TIRE("tire", "四轮胎压", "kPa"),
        TEMP_IN("temp_in", "车内温度", "℃"),
        TEMP_OUT("temp_out", "车外温度", "℃"),
        AQI("aqi", "空气质量", ""),
        GEAR("gear", "挡位", ""),
        SPEED("speed", "车速", "km/h"),
        VOLT("volt", "12V 电压", "V"),
        MAINT("maint", "保养剩余", "km"),
        ;

        companion object {
            fun of(id: String): InfoSpec? = entries.firstOrNull { it.id == id }
        }
    }

    /** 两张滑杆的 id。 */
    enum class SliderSpec(val id: String, val label: String) {
        BRIGHTNESS("bright", "屏幕亮度"),
        VOLUME("vol", "媒体音量"),
        ;

        companion object {
            fun of(id: String): SliderSpec? = entries.firstOrNull { it.id == id }
        }
    }

    // ------------------------------------------------------------------ 开关

    var enabled: Boolean
        get() = prefs.flag(KEY_ENABLED, true)
        set(value) = prefs.setFlag(KEY_ENABLED, value)

    var carHintSeen: Boolean
        get() = prefs.flag(KEY_CAR_HINT_SEEN, false)
        set(value) = prefs.setFlag(KEY_CAR_HINT_SEEN, value)

    // ------------------------------------------------------------------ 车控

    var controls: List<String>
        get() {
            val raw = prefs.stringValue(KEY_CONTROLS, "")
            // 没配过 = 用默认八控。这里必须**先判空**再进下面的补齐逻辑，
            // 否则「空串」会被当成「用户删到 0 个」，补到下限 4 个就停了 ——
            // 面板第二排会整排空掉（模拟器首测就是这么暴露的）。
            if (raw.isBlank()) return DEFAULT_CONTROLS
            val kept = raw.split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() && SceneQuickControls.defOf(it) != null }
                .distinct()
                .take(MAX_CONTROLS)
            if (kept.size >= MIN_CONTROLS) return kept
            // 不够下限：用默认项补齐，而不是整份丢掉 —— 用户删到 3 个时至少还能看到东西。
            val out = kept.toMutableList()
            for (d in DEFAULT_CONTROLS) {
                if (out.size >= MIN_CONTROLS) break
                if (d !in out) out.add(d)
            }
            return out
        }
        set(value) {
            prefs.setStringValue(
                KEY_CONTROLS,
                value.filter { SceneQuickControls.defOf(it) != null }.distinct().take(MAX_CONTROLS).joinToString(","),
            )
        }

    // ------------------------------------------------------------------ 胶囊

    var pills: List<String>
        get() {
            val raw = prefs.stringValue(KEY_PILLS, "")
            if (raw.isBlank()) return DEFAULT_PILLS
            val kept = raw.split(',')
                .map { it.trim() }
                .filter { isPillId(it) }
                .distinct()
                .take(MAX_PILLS)
            return if (kept.isEmpty()) DEFAULT_PILLS else kept
        }
        set(value) {
            prefs.setStringValue(
                KEY_PILLS,
                value.filter { isPillId(it) }.distinct().take(MAX_PILLS).joinToString(","),
            )
        }

        /** 快捷胶囊可用项：车控开关 + [QuickActions] 里的自动任务动作。 */
        fun isPillId(id: String): Boolean =
            SceneQuickControls.defOf(id) != null || QuickActions.isValid(id)

    // ------------------------------------------------------------------ 车辆信息

    var infos: List<InfoSpec>
        get() {
            val raw = prefs.stringValue(KEY_INFOS, "")
            if (raw.isBlank()) return DEFAULT_INFOS
            val kept = raw.split(',').mapNotNull { InfoSpec.of(it.trim()) }.distinct()
            return if (kept.size < MIN_INFOS) DEFAULT_INFOS else kept.take(MAX_INFOS)
        }
        set(value) {
            prefs.setStringValue(KEY_INFOS, value.distinct().take(MAX_INFOS).joinToString(",") { it.id })
        }

    // ------------------------------------------------------------------ 滑杆

    var sliders: List<SliderSpec>
        get() {
            val raw = prefs.stringValue(KEY_SLIDERS, "")
            if (raw.isBlank()) return DEFAULT_SLIDERS
            val kept = raw.split(',').mapNotNull { SliderSpec.of(it.trim()) }.distinct()
            return if (kept.isEmpty()) DEFAULT_SLIDERS else kept.take(2)
        }
        set(value) {
            prefs.setStringValue(KEY_SLIDERS, value.distinct().take(2).joinToString(",") { it.id })
        }

    // ------------------------------------------------------------------ 车图

    /** 自定义车图的文件名（不含目录）；空串表示用默认剪影。 */
    var vehicleFile: String
        get() = prefs.stringValue(KEY_VEHICLE, "")
        set(value) = prefs.setStringValue(KEY_VEHICLE, value)

    /** 恢复默认：只清文件名，文件本身由 [CarImageStore] 删。 */
    fun resetAll() {
        prefs.setStringValue(KEY_CONTROLS, "")
        prefs.setStringValue(KEY_PILLS, "")
        prefs.setStringValue(KEY_INFOS, "")
        prefs.setStringValue(KEY_SLIDERS, "")
    }
}
