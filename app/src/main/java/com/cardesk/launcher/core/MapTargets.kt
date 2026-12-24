package com.cardesk.launcher.core

/**
 * 地图卡「锁定」哪个应用 —— 内嵌 / 悬浮这两种显示方式的**目标**（第 5 轮 CarLife 接入新增）。
 *
 * 画中画（`pip`）那条路仍按 `prefs.pipApp` 走任意应用；这里只管内嵌 / 悬浮：
 *
 * | 键 | 常量 | 实际包名 |
 * |---|---|---|
 * | `amap`（默认） | [AMAP] | `prefs.pipApp`（车机上高德/换皮版的包名） |
 * | `carlife` | [CARLIFE] | [CARLIFE_PKG] |
 *
 * 单独抽出来是因为三处都要用同一份判定：三点单击切换、设置页锁定应用、以及
 * `LauncherView` 算「这次该把哪个包交给地图卡」。
 */
object MapTargets {

    const val AMAP = "amap"
    const val CARLIFE = "carlife"

    /** 百度 CarLife 车机版（换皮包也叫这个包名：`com.muyetuge.carlifevehicle` 只是 Activity）。 */
    const val CARLIFE_PKG = "com.baidu.carlifevehicle"

    val ALL: List<String> = listOf(AMAP, CARLIFE)

    fun normalize(target: String?): String = when (target) {
        CARLIFE -> CARLIFE
        else -> AMAP
    }

    /**
     * 这个目标实际用哪个包名。
     *
     * 高德一律用用户选过的 `pipApp`（车机上常见零跑换皮 / 跑哒改造版，包名不固定）；
     * CarLife 固定一个包名。
     */
    fun pkgOf(target: String?, amapPkg: String): String = when (normalize(target)) {
        CARLIFE -> CARLIFE_PKG
        else -> amapPkg
    }

    /** 锁定的目标显示名（Toast / 设置页文案）。 */
    fun labelOf(target: String?): String = when (normalize(target)) {
        CARLIFE -> "百度 CarLife"
        else -> "高德地图"
    }

    /**
     * 短名（地图卡右上角小字）。
     *
     * 第323轮：悬浮 / 内嵌的「地图应用」不再只认高德 —— 用户选了什么就显示什么，
     * 百度系（含百度地图汽车版、氢桌面悬浮版 `com.miktone.fmt`）显示「百度」。
     */
    fun shortLabelOf(pkg: String?): String = when {
        pkg.isNullOrEmpty() -> ""
        pkg == CARLIFE_PKG -> "CarLife"
        pkg.contains("baidu", true) -> "百度"
        pkg.contains("tencent", true) -> "腾讯"
        else -> "高德"
    }
}
