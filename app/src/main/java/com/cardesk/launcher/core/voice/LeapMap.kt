package com.cardesk.launcher.core.voice

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx

/**
 * 语音目的地 → 第三方地图（P2 的「导航流转」）。
 *
 * ## 通道顺序（原版 `MapLauncher.go` 的口径）
 *
 * 1. **高德车机版的私有广播**（最好用：不弹选择框、不重启地图进程）：
 *
 * ```
 * action: AUTONAVI_STANDARD_BROADCAST_RECV   (setPackage com.autonavi.amapauto)
 * extras: KEY_TYPE=10037  KEYWORDS=<目的地>  DEV=0  SOURCE_APP=CarDesk
 * ```
 *
 * 2. `androidauto://keywordNavi?keywords=…&sourceApplication=…&style=0&dev=0` ——
 *    零跑原车导航（`com.leapmotor.autonavi`）认这个 scheme；
 * 3. `androidamap://route?sourceApplication=…&dname=…&dev=0&t=0`（高德手机 / 共存版）；
 * 4. `androidamap://keywordNavi?…&keywords=…&dev=0&style=0`。
 *
 * ## 退出导航
 *
 * 没有 API，只能给原车导航的接收器发一条「静音」协议：
 *
 * ```
 * ComponentName(com.leapmotor.autonavi, com.leapmotor.autonavi.service.AutoNaviCtrlReceiver)
 * extra: value = {"data":{"actionType":3,"operaType":1},"protocolId":30006}
 * ```
 *
 * 注意这是**让原车导航静音 / 退出**，不是关掉高德车机版。
 */
object LeapMap {

    /** 高德车机版包名。 */
    const val PKG_AMAP_AUTO = "com.autonavi.amapauto"

    /** 零跑原车导航包名。 */
    const val PKG_STOCK_NAV = "com.leapmotor.autonavi"

    /** 高德车机版的私有广播 action。 */
    const val ACT_AMAP_RECV = "AUTONAVI_STANDARD_BROADCAST_RECV"

    /** 私有广播里的「关键词导航」类型（0x2735 = 10037）。 */
    const val KEY_TYPE_KEYWORD = 10037

    /** 原车导航控制接收器。 */
    const val STOCK_NAV_RECEIVER = "com.leapmotor.autonavi.service.AutoNaviCtrlReceiver"

    /** 原车导航「退出」协议。 */
    const val STOCK_NAV_EXIT = "{\"data\":{\"actionType\":3,\"operaType\":1},\"protocolId\":30006}"

    /** 候选地图包名（按优先级）。 */
    val MAP_PKGS = listOf(PKG_AMAP_AUTO, "com.autonavi.minimap", "com.baidu.naviauto", "com.tencent.map")

    fun installed(context: Context, pkg: String): Boolean =
        runCatching { context.packageManager.getPackageInfo(pkg, 0) != null }.getOrDefault(false)

    /** 挑一个地图包：用户指定优先，其次已装的高德车机 / 高德手机 / 百度 / 腾讯。 */
    fun pickPackage(context: Context, prefs: Prefs): String {
        val manual = prefs.leapVoiceMapPkg
        if (manual.isNotEmpty()) return manual
        return MAP_PKGS.firstOrNull { installed(context, it) } ?: PKG_AMAP_AUTO
    }

    /**
     * 导航到某地。
     *
     * @return 用了哪条通道（人话，设置页 / 日志直接显示）
     */
    fun go(context: Context, dest: String, prefs: Prefs): String {
        val target = dest.trim()
        if (target.isEmpty()) return "目的地为空"
        val pkg = pickPackage(context, prefs)
        val app = context.packageName

        // ① 高德车机版私有广播
        if (installed(context, pkg)) {
            val ok = runCatching {
                context.sendBroadcast(
                    Intent(ACT_AMAP_RECV).apply {
                        setPackage(pkg)
                        putExtra("KEY_TYPE", KEY_TYPE_KEYWORD)
                        putExtra("KEYWORDS", target)
                        putExtra("DEV", 0)
                        putExtra("SOURCE_APP", app)
                        addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                    },
                )
                true
            }.getOrElse { false }
            if (ok) {
                Logx.i(LogTags.NAV_UI, "语音导航：高德车机广播", "dest" to target, "pkg" to pkg)
                return "高德广播 → $target"
            }
        }

        // ② 原车导航 scheme（androidauto://）
        val auto = "androidauto://keywordNavi?keywords=" + Uri.encode(target) +
            "&sourceApplication=CarDesk&style=0&dev=0"
        if (view(context, pkg, auto)) {
            Logx.i(LogTags.NAV_UI, "语音导航：androidauto scheme", "dest" to target)
            return "androidauto → $target"
        }

        // ③ 高德 route
        val route = "androidamap://route?sourceApplication=CarDesk&dname=" + Uri.encode(target) + "&dev=0&t=0"
        if (view(context, pkg, route)) return "amap route → $target"

        // ④ 高德 keywordNavi
        val keyword = "androidamap://keywordNavi?sourceApplication=CarDesk&keywords=" +
            Uri.encode(target) + "&dev=0&style=0"
        if (view(context, pkg, keyword)) return "amap keyword → $target"

        Logx.w(LogTags.NAV_UI, "语音导航：所有通道都不通", "dest" to target, "pkg" to pkg)
        return "导航失败（没有可用的地图）"
    }

    /** 回家 / 回公司：先按名字走，原车收藏点由原车语音自己处理。 */
    fun goFavorite(context: Context, home: Boolean, prefs: Prefs): String =
        go(context, if (home) "家" else "公司", prefs)

    /** 让原车导航让位（静音 / 退出）。 */
    fun exitStockNav(context: Context): Boolean = runCatching {
        val intent = Intent("com.iflytek.adapter.navi").apply {
            component = ComponentName(PKG_STOCK_NAV, STOCK_NAV_RECEIVER)
            putExtra("value", STOCK_NAV_EXIT)
        }
        context.sendBroadcast(intent)
        Logx.i(LogTags.NAV_UI, "语音导航：已让原车导航静音")
        true
    }.getOrElse {
        Logx.w(LogTags.NAV_UI, "语音导航：退出原车导航失败", it)
        false
    }

    /** 启一个 VIEW intent；指定包解析不到就退回隐式。 */
    private fun view(context: Context, pkg: String, uri: String): Boolean = runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uri)).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            setPackage(pkg)
        }
        val pm = context.packageManager
        if (intent.resolveActivity(pm) != null) {
            context.startActivity(intent)
            return true
        }
        val implicit = Intent(intent).setPackage(null)
        if (implicit.resolveActivity(pm) != null) {
            context.startActivity(implicit)
            return true
        }
        false
    }.getOrElse { false }
}
