package com.cardesk.launcher.ui.map

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Rect
import android.os.IBinder
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 「悬浮地图」：让高德**自己的悬浮窗**贴到卡片那块矩形里。
 *
 * 这是「零动桌面」里那条老路（也是金驰/深蓝那几套桌面的做法）：高德把它的窗口按卡片
 * 矩形摆到桌面上层，Z 序在桌面之上。第335轮按用户要求删除了内嵌那条路，现在地图卡只走悬浮。
 *
 * 悬浮不用系统签名、不用改高德，只要地图应用认 `showmap` 广播（高德系、百度车机导航版）。
 *
 * ## 协议（对方定的，我们只负责发）
 *
 * - `publicPlus`：`com.autonavi.plus.showmap`，extras `x/y/w/h`（**int**）加 `r`（int，圆角）。
 *   `w`/`h` 是矩形的**右边界 / 下边界**，不是宽高 —— 传成宽高的话对方会得到一个小得离谱的
 *   矩形，通常直接不显示。收起是 `com.autonavi.plus.closemap`。
 * - `publicLegacy`（深蓝那套）：`club.deepal.floatmap`，`KEY_CMD` 0=显示 1=收起，
 *   `KEY_X/KEY_Y/KEY_WIDTH/KEY_HEIGHT`（int）、`KEY_RADIUS`（float）、`coordinateBaseTop=0`。
 *
 * 坐标一律是**屏幕绝对像素**。
 */
object FloatMap {

    private const val PLUS_SHOW = "com.autonavi.plus.showmap"
    private const val PLUS_CLOSE = "com.autonavi.plus.closemap"
    private const val LEGACY = "club.deepal.floatmap"

    /**
     * 高德系包名（含车厂换皮、手机版）：它们都认 `showmap`，但接收器多半是**动态注册**的，
     * `queryBroadcastReceivers` 查不到 —— 按静态表判断会在真车上永远进不了悬浮。
     * 这几个包不探测，直接按 Plus 发；只有真把窗口拉起来以后，广播才有人接。
     */
    private fun isAmap(pkg: String): Boolean =
        pkg.startsWith("com.autonavi.amapauto") ||
            pkg == "com.leapmotor.autonavi" ||
            pkg == "com.autonavi.amapautolite" ||
            pkg == "com.autonavi.minimap" ||
            pkg.contains("autonavi", true) ||
            pkg.contains("amap", true)

    /**
     * 第324轮：百度**车机导航包**里的「悬浮工程版」（如 20.13.2，包名 `com.baidu.naviauto`）
     * 内置了 `tech.touka.floatplugin`，它的 `FloatReceiver` 收的正是 `com.autonavi.plus.showmap`
     * / `closemap` —— 和高德同一套 action，只是接收器是动态注册、Manifest 查不到。
     * 注意只认**车机导航包**，不能把普通手机百度地图（`com.baidu.BaiduMap`）算进来：
     * 后者没有这套桥，发了也没人接。
     */
    private fun isBaiduNav(pkg: String): Boolean =
        pkg == "com.baidu.naviauto" ||
            pkg == "com.baidu.navi" ||
            pkg == "com.baidu.navi.hd" ||
            pkg.startsWith("com.baidu.naviauto.")

    /**
     * 第338轮：百度 CarLife 车机版（`com.baidu.carlifevehicle`，含「木叶涂歌」改版
     * `com.muyetuge.carlifevehicle` 的 Activity）**也认 showmap / closemap**。
     *
     * 反编译 v2026.09.02.2206 确认：`h8.k` 是它的「应用悬浮 / 支持桌面悬浮应用」模块，
     * 动态注册 `com.autonavi.plus.showmap` / `closemap` / `offset`（RECEIVER_EXPORTED）；
     * `showmap` 读的正是 `x / y / w / h`（int；w/h 是右/下边界，内部 `width = w - x`、
     * `height = h - y`），然后以 `TYPE_APPLICATION_OVERLAY` 把自己的悬浮窗摆到这块矩形上。
     * 开关在 CarLife 自己的设置里（「悬浮(配合桌面使用)」+「显示悬浮窗」权限）。
     *
     * 它和高德/百度悬浮工程版一样是**动态注册**，`queryBroadcastReceivers` 查不到 ——
     * 只能按包名直接当 Plus 发，不能靠静态 receiver 探测。
     */
    private fun isCarLife(pkg: String): Boolean = pkg == "com.baidu.carlifevehicle"

    enum class Protocol { Plus, Legacy, None }

    private val cache = Collections.synchronizedMap(mutableMapOf<String, Protocol>())

    /**
     * 上一次真正贴出去的矩形（每个包一份）。
     *
     * 高德的悬浮窗**只认创建那一刻的宽高** —— 之后单纯补一枪 `showmap` 不会改大小，
     * 窗还是老尺寸挂在老位置。所以「框被放大 / 缩小」必须走 `closemap` + `showmap`
     * 让它按新矩形重建（参考车友那套桌面就是这么做的，2.3.8 反编译可见同一分支）。
     */
    private val lastRect = Collections.synchronizedMap(mutableMapOf<String, Rect>())

    /**
     * 当前贴在地图卡片上的悬浮地图包名（第339轮）。
     *
     * 用于仪表遮罩判定「CarLife 正悬浮在桌面上」：CarLife 悬浮时桌面在前台，
     * 无障碍读到的 `lastTopPkg` 是桌面自身而不是 CarLife，光看前台包名会把遮罩收掉。
     * [place] 成功时写入，[close] 收起该包时清空。
     */
    @Volatile
    var shownPkg: String = ""
        private set

    fun protocol(context: Context, pkg: String?): Protocol {
        if (pkg.isNullOrEmpty()) return Protocol.None
        cache[pkg]?.let { return it }
        val pm = context.packageManager
        val found = when {
            hasReceiver(pm, pkg, LEGACY) -> Protocol.Legacy
            isAmap(pkg) -> Protocol.Plus
            isBaiduNav(pkg) -> Protocol.Plus
            isCarLife(pkg) -> Protocol.Plus
            hasReceiver(pm, pkg, PLUS_SHOW) && hasReceiver(pm, pkg, PLUS_CLOSE) -> Protocol.Plus
            else -> Protocol.None
        }
        cache[pkg] = found
        return found
    }

    fun supports(context: Context, pkg: String?): Boolean = protocol(context, pkg) != Protocol.None

    private fun hasReceiver(pm: android.content.pm.PackageManager, pkg: String, action: String) =
        runCatching { pm.queryBroadcastReceivers(Intent(action).setPackage(pkg), 0).isNotEmpty() }
            .getOrDefault(false)

    /**
     * 贴到 [rect]。
     *
     * - 矩形没变：只补一枪 `show`（防掉窗；对方重排一次，不会闪）；
     * - 矩形变了：先 `close` 再 `show` —— 高德那口窗不会自己 resize，
     *   只补 `show` 的话「框放大了、地图还是原来那块」，看起来就是**没在框里**。
     *   参考车友桌面（野菜 2.3.8）也是同一条分支：矩形不同 ⇒ closemap → showmap。
     */
    fun place(context: Context, pkg: String, rect: Rect, radiusPx: Float = 24f): Boolean {
        if (rect.width() <= 0 || rect.height() <= 0) return false
        val mode = protocol(context, pkg)
        if (mode == Protocol.None) return false
        val last = lastRect[pkg]
        if (last != null && last != rect) {
            // 只发 close，不动 lastRect（马上会重新写）。
            sendClose(context, pkg, mode)
        }
        lastRect[pkg] = Rect(rect)
        val intent = Intent(if (mode == Protocol.Legacy) LEGACY else PLUS_SHOW).setPackage(pkg)
        if (mode == Protocol.Legacy) {
            intent.putExtra("KEY_CMD", 0)
            intent.putExtra("KEY_X", rect.left)
            intent.putExtra("KEY_Y", rect.top)
            intent.putExtra("KEY_WIDTH", rect.width())
            intent.putExtra("KEY_HEIGHT", rect.height())
            intent.putExtra("KEY_RADIUS", radiusPx)
            intent.putExtra("coordinateBaseTop", 0)
        } else {
            // x/y 左上角；w/h 是右边界、下边界（不是宽高）。
            intent.putExtra("x", rect.left)
            intent.putExtra("y", rect.top)
            intent.putExtra("w", rect.right)
            intent.putExtra("h", rect.bottom)
            if (radiusPx > 0f) intent.putExtra("r", radiusPx.toInt())
            // 第324轮：百度悬浮工程版（点点桌面同款）除了高德式 x/y/w/h 还读 width/height/
            // radiusPx（宽高，不是右/下边界）—— 一起发，两套实现都能吃到，key 不冲突。
            if (isBaiduNav(pkg)) {
                intent.putExtra("width", rect.width())
                intent.putExtra("height", rect.height())
                intent.putExtra("radiusPx", radiusPx.toInt())
                intent.putExtra("mapPackage", pkg)
            }
        }
        return runCatching {
            context.sendBroadcast(intent)
            shownPkg = pkg
            true
        }.getOrElse { error ->
            Logx.w(LogTags.NAV_UI, "悬浮地图：广播被拒", error, "action" to intent.action)
            false
        }
    }

    /** 收起悬浮窗（离开导航页 / 换模式时必须调，不然它会一直盖在桌面上）。 */
    fun close(context: Context, pkg: String?) {
        if (pkg.isNullOrEmpty()) return
        if (shownPkg == pkg) shownPkg = ""
        // 收起后矩形缓存就没意义了：下次贴回来必须按当时的框重新 show。
        lastRect.remove(pkg)
        val mode = protocol(context, pkg)
        if (mode == Protocol.None) return
        sendClose(context, pkg, mode)
        Logx.i(LogTags.NAV_UI, "悬浮地图：收起", "pkg" to pkg)
    }

    /** 只发收起广播（[close] 与 place 的「改大小」共用）。 */
    private fun sendClose(context: Context, pkg: String, mode: Protocol) {
        val intent = Intent(if (mode == Protocol.Legacy) LEGACY else PLUS_CLOSE).setPackage(pkg)
        if (mode == Protocol.Legacy) intent.putExtra("KEY_CMD", 1)
        runCatching { context.sendBroadcast(intent) }
    }

    /**
     * 「高德现在活着吗」——用它的触摸桥服务做探针。
     *
     * 普通应用在 Android 5 以后看不到别人的进程（`getRunningAppProcesses` 只回自己的），
     * 而悬浮窗的接收器是**高德进程里**动态注册的：进程没起来，广播就没人接。
     * 这个服务在高德进程活着时才能被 bind 到，正好当探针；`BIND_AUTO_CREATE` 还会顺手
     * 把进程拉起来 —— 但**不会**把高德的界面推到前台，比 `startActivity` 温和。
     *
     * 返回 false 只代表「没探到」，不代表悬浮一定不行：接下来还会走「拉起 + 回桌面」那条路。
     */
    fun probeAlive(context: Context, pkg: String, timeoutMs: Long = 1_400): Boolean {
        val latch = CountDownLatch(1)
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                latch.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName?) = Unit
        }
        // 第338轮：CarLife 没有高德那个 AmapAutoService 探针。它导出的前台服务 MainService
        // 带 MEDIA_BUTTON filter、随 CarLife 主进程常驻，用它当「进程活着」的探针：
        // flags=0（不带 BIND_AUTO_CREATE）→ 只探不拉；没起来就返回 false，走「拉起 → 回桌面」。
        val isCarLifePkg = pkg == com.cardesk.launcher.core.MapTargets.CARLIFE_PKG
        val intent = if (isCarLifePkg) {
            val resolved = runCatching {
                context.packageManager.queryIntentServices(
                    Intent(Intent.ACTION_MEDIA_BUTTON).setPackage(pkg), 0,
                ).firstOrNull()?.serviceInfo?.name
            }.getOrNull() ?: "com.muyetuge.carlifevehicle.service.MainService"
            Intent().setClassName(pkg, resolved)
        } else {
            Intent("com.car.leapbridge.BIND")
                .setClassName(pkg, "com.autonavi.amapauto.adapter.internal.AmapAutoService")
        }
        val flags = if (isCarLifePkg) 0 else Context.BIND_AUTO_CREATE
        val bound = runCatching {
            context.bindService(intent, connection, flags)
        }.getOrDefault(false)
        val alive = if (bound) latch.await(timeoutMs, TimeUnit.MILLISECONDS) else false
        if (bound) runCatching { context.unbindService(connection) }
        Logx.d(LogTags.NAV_UI, "悬浮地图：进程探针", "pkg" to pkg, "bound" to bound, "alive" to alive)
        return alive
    }

    /** 把高德拉到前台（只为让它的悬浮服务醒过来），调用方随后会立刻回桌面。 */
    fun wake(context: Context, pkg: String): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { context.startActivity(intent); true }.getOrDefault(false)
    }

    /**
     * 回到**我们的桌面**，地图的浮窗留在原地。
     *
     * 第323轮：不再只发 `CATEGORY_HOME` —— 它交给系统解析「默认桌面」，
     * 这台车上若默认桌面不是 CarDesk（或者被原车桌面接管），就会回到别处，
     * 我们的导航页收不到 `onActivityStarted`，悬浮窗也就贴不回来。
     * 改成明确拉起自己的 `MainActivity`（singleTask），失败才退回 `CATEGORY_HOME`。
     */
    fun goHome(context: Context) {
        val self = Intent(Intent.ACTION_MAIN)
            .setClassName(context.packageName, "com.cardesk.launcher.MainActivity")
            .addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED,
            )
        if (runCatching { context.startActivity(self); true }.getOrDefault(false)) return
        runCatching {
            val home = Intent(Intent.ACTION_MAIN)
            home.addCategory(Intent.CATEGORY_HOME)
            home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(home)
        }
    }
}
