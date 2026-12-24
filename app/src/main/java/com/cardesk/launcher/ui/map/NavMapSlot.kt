package com.cardesk.launcher.ui.map

import android.content.Context
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx

/**
 * 导航页地图卡：只走**悬浮**一条路。
 *
 * 第335轮按用户要求删除内嵌地图 —— 之前内嵌（私有虚拟屏 + `TextureView`）需要 ADB 搬屏、
 * 改造版地图，维护成本高；现在地图卡统一用悬浮：地图应用把自己的悬浮窗按卡片矩形贴上来，
 * 高德系 / 百度车机导航版认 `showmap` 广播，Z 序在桌面之上，天然可点。
 *
 * 这个 View 只做三件事：**按矩形贴窗 / 拆窗**、**跟着卡片矩形走**、**把状态说人话**。
 * 它不碰画中画，也不改导航页的版式 —— 导航页只负责把它放进地图卡并转达「这页现在可不可见」。
 *
 * `Mode` 枚举保留 `FLOAT` 一项：`EMBED` 值已从所有入口移除，留枚举是为了兼容上层传入的接口，
 * 内部判断恒为 FLOAT。
 */
class NavMapSlot(context: Context) : FrameLayout(context) {

    enum class Mode { FLOAT }

    /** 状态变化（“建屏…”“画面已出”“ADB 未连接”），给上层显示人话 / 落诊断日志。 */
    var onStatus: ((String) -> Unit)? = null

    private val handler = Handler(Looper.getMainLooper())

    private var mode = Mode.FLOAT
    private var pkg = ""
    private var pageVisible = false
    private var statusView: TextView? = null

    /** 悬浮模式这次进页面已经做过「拉起 + 回桌面」没有（做过就不再闪一次）。 */
    private var floatWarmed = false
    private var floatPlaced = false

    /**
     * 分隔条正在拖动改卡片大小（第323轮）。
     *
     * 拖动中卡片每 12px 一档地变宽/变窄，`onLayout` 会不停触发。以前每档都排一次
     * `settle`（260ms 防抖），车机上一帧超过 260ms 就会在拖动途中真的去 `close→show`
     * 重造高德悬浮窗 —— 表现为地图一闪一闪、拖动严重掉帧。拖动期间彻底不贴窗，
     * 松手后只按最终矩形贴一次。
     */
    private var resizing = false

    /** 「高德活着吗」的探针正在后台跑：别每 220ms 就再开一个线程。 */
    private var probeInFlight = false

    /**
     * 上层判定「此刻该不该让位」（第296轮）。
     *
     * 悬浮窗是高德自己的系统窗（`TYPE_APPLICATION_OVERLAY`），**层级在所有应用窗口之上** ——
     * 它不会像我们窗口里的 View 那样被设置页 / 应用抽屉 / 空调页盖住，也不会被原车弹出来的
     * 空调 / 座椅面板盖住（用户第296轮三条反馈是同一个根因）。
     *
     * 唯一能做的就是在这些界面出现时把悬浮窗**收起**，走了再贴回来。判定交给上层
     * （`LauncherView`：桌面自己的浮层 + 窗口焦点），这里只管照着做。
     */
    var blockedCheck: (() -> Boolean)? = null

    /** 第330轮：让位原因（上层给），打进日志，避免再靠猜是哪一层干的。 */
    var yieldReasonProvider: (() -> String)? = null

    /**
     * 圆角遮罩要的壁纸切片：给一个**屏幕矩形**，换回那张壁纸在矩形里的画面。
     *
     * 高德的窗是方角的（反编译确认它只读 `x/y/w/h`，没有圆角参数），见 [FloatCornerMaskWindow]。
     * 上层给不了（视频壁纸 / 还没量出尺寸）就返回 null ⇒ 不画遮罩，保持方角。
     */
    var wallpaperSlice: ((Rect) -> android.graphics.Bitmap?)? = null

    private val maskWindow = FloatCornerMaskWindow(context)

    /** 现在是不是「因为我们自己 / 原车界面挡着而收起」的状态。 */
    private var floatBlocked = false

    /**
     * 第325轮：「拉起地图 → 回桌面」的让位宽限期（uptimeMillis 截止点）。
     *
     * 这个过程里地图在前台，桌面必然失焦（`windowFocused=false` 正是让位条件之一）。
     * 若照常判让位就会把刚贴上的窗立刻收掉、并卡在 `floatBlocked=true` —— 表现为
     * 日志里反复「让位」、点空白卡「没反应」、悬浮怎么都不出来。
     * 宽限期内强制不判让位，让窗稳定贴住；到期后恢复正常（真有设置页 / 原车面板仍会让位）。
     */
    private var wakeGraceUntil = 0L

    /** 让位要连续成立两拍（400ms）才生效，滤掉切页那一瞬间的焦点抖动。 */
    private var blockedStreak = 0

    private fun extendWakeGrace(ms: Long = 5_000) {
        // 取更晚的截止点：切页的短 grace 不能把唤醒流程设的长 grace 缩短。
        val until = android.os.SystemClock.uptimeMillis() + ms
        if (until > wakeGraceUntil) wakeGraceUntil = until
        blockedStreak = 0
    }

    /** 遮罩切片的缓存键：矩形 + 版本（换壁纸 / 切日夜时上层 [refreshMask] 自增）。 */
    private var maskVersion = 0
    private var sliceRect: Rect? = null
    private var sliceVersion = -1
    private var sliceBitmap: android.graphics.Bitmap? = null

    /**
     * 「该不该让位」看门狗。
     *
     * 为什么不直接在 `showPage()` / 设置页开关上打点：这些浮层有十几处入口
     * （设置 / 应用抽屉 / 空调页 / 车辆页 / 最近任务 / 各种对话框 / 快捷面板…），
     * 逐个挂钩一定会漏。200ms 一次的空判代价可以忽略，且**开关两侧都能覆盖**。
     */
    private val occlusionWatch = object : Runnable {
        override fun run() {
            if (!pageVisible || mode != Mode.FLOAT) return
            tickBlocked()
            handler.postDelayed(this, 200)
        }
    }

    private val placeFloat = Runnable { placeFloatNow() }
    private val settle = Runnable {
        if (pageVisible && mode == Mode.FLOAT) placeFloatNow()
    }

    /**
     * 「拉起地图 → 回桌面」的回家一步（第323轮修）。
     *
     * 以前这一步写成 `afterProbe` 里 800ms 后的匿名 `postDelayed`，还带
     * `if (!pageVisible) return` —— 可 `wake()` 把地图拉到前台时，我们自己的 Activity
     * 立刻 `onStop` → `setMapPageVisible(false)`，于是回家那一步被跳过，高德一直留在前台，
     * 就成了用户说的「开机后要手动打开一次高德再回桌面，悬浮才完成」。
     *
     * 现在回家是**独立的具名任务**：不依赖 pageVisible，只有换模式 / 换包 / 销毁时才取消。
     */
    private val wakeHome = Runnable {
        FloatMap.goHome(context)
        floatWarmed = true
        // 第325轮：刚回桌面，焦点/浮层引用还在抖，再续一段宽限让三次补贴都贴得稳。
        extendWakeGrace(4_000)
        floatBlocked = false
        Logx.i(LogTags.NAV_UI, "悬浮地图：唤醒完成，已回到桌面", "pkg" to pkg)
        if (pageVisible && mode == Mode.FLOAT && !floatBlocked && !resizing) {
            floatShot(0)
            floatShot(700)
            floatShot(1_500)
        }
    }

    init {
        // 自己是透明的：内嵌时由 TextureView 盖满，悬浮时地图窗在系统层，卡片底色照旧露出。
        setBackgroundColor(0x00000000)
        clipChildren = false
        // 第323轮：悬浮模式下卡片是空的时候，点一下 = 拉起地图 → 立刻回桌面（见 wakeByTap）。
        isClickable = true
        setOnClickListener { if (mode == Mode.FLOAT) wakeByTap() }
    }

    // ------------------------------------------------------------------ 对外

    /**
     * 设定模式与应用，并立即应用。
     *
     * 模式和包名都没变时是**空操作** —— 切页、换肤、改设置都会调到这里，不能每次都拆屏。
     */
    fun configure(mode: Mode, pkg: String, pageVisible: Boolean) {
        val changed = mode != this.mode || pkg != this.pkg
        val wasVisible = this.pageVisible
        val oldPkg = this.pkg
        this.mode = mode
        this.pkg = pkg
        this.pageVisible = pageVisible
        if (changed) {
            Logx.i(LogTags.NAV_UI, "地图卡模式", "mode" to mode.name, "pkg" to pkg)
            handler.removeCallbacks(wakeHome)
            floatWarmed = false
            floatPlaced = false
            wakeGraceUntil = 0L
            blockedStreak = 0
            floatBlocked = false
            if (oldPkg.isNotEmpty()) FloatMap.close(context, oldPkg)
        }
        // 第326轮：切页走的是 refreshPip → configure（**不经过 setPageVisible**），
        // 这里是「导航页从看不见变成看得见」的真正入口。上一版只给 setPageVisible
        // 加了 900ms 宽限，切页时 grace 仍是 0 → 抽屉关闭动画那一下直接判让位，
        // 日志就是「切页 / 收起 / 让位」打印在同一秒。必须放在 changed 重置**之后**，
        // 否则会被 wakeGraceUntil = 0 冲掉。
        if (pageVisible && !wasVisible) extendWakeGrace(1_200)
        apply()
    }

    /** 导航页是不是当前页：悬浮窗只在看得见的时候贴，离开就收起。 */
    fun setPageVisible(visible: Boolean) {
        if (visible == pageVisible) return
        pageVisible = visible
        // 第325轮：切到导航页的头一拍给个短宽限，滤掉切页动画/抽屉关闭那 240ms 的
        // 焦点与浮层抖动（日志里「关闭应用抽屉」紧跟「让位」就是这条），免得窗一贴就被收。
        if (visible) extendWakeGrace(900)
        apply()
    }

    /**
     * 上层拖动分隔条时通知：true = 开始拖（暂停按布局重贴悬浮窗），false = 松手（按最终矩形贴一次）。
     */
    fun setResizing(value: Boolean) {
        if (resizing == value) return
        resizing = value
        handler.removeCallbacks(settle)
        handler.removeCallbacks(placeFloat)
        if (!value && pageVisible && mode == Mode.FLOAT && !floatBlocked) {
            handler.postDelayed(settle, 140)
        }
    }

    /** 彻底拆掉（桌面销毁）。 */
    fun release() {
        handler.removeCallbacksAndMessages(null)
        hideMask()
        floatBlocked = false
        FloatMap.close(context, pkg)
        floatPlaced = false
    }

    /**
     * 壁纸 / 日夜 / 配色换了 → 遮罩里的壁纸切片要按新的重画（第296轮）。
     *
     * 不重画的话四角还是上一张壁纸的颜色，切日夜时最明显：桌面已经变深，四个角还是白天的。
     */
    fun refreshMask() {
        maskVersion++
        val showing = maskWindow.isShowing
        sliceBitmap = null
        sliceRect = null
        if (!showing || !pageVisible || mode != Mode.FLOAT || floatBlocked) return
        val rect = screenRect()
        if (rect.width() < 80) return
        val slice = sliceFor(rect) ?: return
        maskWindow.show(rect, slice, radiusPx(), false)
    }

    // ------------------------------------------------------------------ 内部

    private fun apply() {
        if (pkg.isEmpty()) {
            stopWatch()
            hideMask()
            FloatMap.close(context, pkg)
            say("还没选地图应用")
            return
        }
        // 只走悬浮（第335轮删除内嵌）。
        isClickable = true
        if (pageVisible) {
            startWatch()
            // 布局还没量出来时先别发：矩形是 0 的话高德会把窗贴成一条缝。
            handler.removeCallbacks(placeFloat)
            handler.post(placeFloat)
        } else {
            stopWatch()
            hideMask()
            floatBlocked = false
            handler.removeCallbacks(placeFloat)
            if (floatPlaced || floatWarmed) {
                FloatMap.close(context, pkg)
                floatPlaced = false
            }
        }
    }

    private fun placeFloatNow() {
        if (!pageVisible || mode != Mode.FLOAT || pkg.isEmpty()) return
        // 拖动分隔条期间不贴窗：松手后 setResizing(false) 会再排一次 settle。
        if (resizing) return
        // 被设置页 / 应用抽屉 / 原车空调座椅面板挡着的时候不要往前提：
        // 一提就是「盖在人家上面」，正是用户第296轮反馈的现象。
        if (floatBlocked) return
        if (!FloatMap.supports(context, pkg)) {
            say("这个地图没有悬浮协议（showmap/closemap）；点卡片空白处可拉起它再回桌面")
            return
        }
        val rect = screenRect()
        if (rect.width() < 80 || rect.height() < 80) {
            // 卡片还没量出来 / 正在切页动画里 —— 等一帧再来。
            hideMask()
            handler.removeCallbacks(placeFloat)
            handler.postDelayed(placeFloat, 220)
            return
        }
        FloatMap.place(context, pkg, rect, radiusPx())
        floatPlaced = true
        syncMask(rect, refront = true)
        refrontMaskLater()
        if (floatWarmed) {
            say("悬浮地图：已贴到卡片")
            // 刚唤醒回来的地图可能还在注册它的悬浮接收器：隔一会儿补两枪（矩形没变时只是冗余 show）。
            floatShot(700)
            floatShot(1_600)
            return
        }
        if (probeInFlight) return
        probeInFlight = true
        // 第一次进这一页：先看高德活着没有。活着就只补枪；没活着才「拉起 → 回桌面 → 贴」，
        // 这样正常开车（高德在后台导航）时不会莫名其妙跳一下。
        //
        // 探针要 bindService 等回调（最长 1.4 秒），**不能压在主线程上** ——
        // 那一下就是切到导航页时肉眼可见的卡顿。
        Thread({
            val alive = FloatMap.probeAlive(context, pkg)
            handler.post {
                probeInFlight = false
                if (!pageVisible || mode != Mode.FLOAT) return@post
                afterProbe(alive)
            }
        }, "cardesk-map-probe").start()
    }

    /**
     * 悬浮模式下点空白卡片：拉起当前地图应用，然后立刻回桌面（第323轮）。
     *
     * - 认 `showmap` 协议的地图（高德系）：回家后由 [wakeHome] / [floatShot] 把悬浮窗贴到卡片；
     * - 不认协议的地图（百度等）：贴窗不归我们管，但这类地图（如「氢桌面悬浮版」）在退到后台后
     *   会弹自己的悬浮窗，所以照样「拉起 → 回桌面」把舞台让给它。
     */
    private fun wakeByTap() {
        // 第325轮：不再因 floatBlocked 吞掉点击 —— 用户主动点空白卡就是明确要地图出来，
        // 哪怕此刻正处于让位误判里，也要先清掉再走。否则就是日志里反复「让位」却「没反应」。
        if (pkg.isEmpty() || resizing) return
        // 第338轮：CarLife（com.baidu.carlifevehicle，2026.09 悬浮版）也吃 showmap 协议，
        // 不再拦它 —— 点空白卡同样「拉起 → 回桌面 → 贴到卡片」。
        floatBlocked = false
        extendWakeGrace()
        val proto = FloatMap.supports(context, pkg)
        Logx.i(LogTags.NAV_UI, "悬浮地图：点空白卡片，拉起地图", "pkg" to pkg, "proto" to proto)
        say(if (proto) "悬浮地图：正在打开地图…" else "这个地图没有悬浮协议：拉起它，由它自己的悬浮窗接管")
        if (!FloatMap.wake(context, pkg)) {
            say("悬浮地图：地图启动不了")
            return
        }
        floatWarmed = true
        handler.removeCallbacks(wakeHome)
        handler.postDelayed(wakeHome, 1_000)
    }

    private fun afterProbe(alive: Boolean) {
        if (alive) {
            floatWarmed = true
            floatShot(600)
            floatShot(1_400)
            say("悬浮地图：已贴到卡片")
            return
        }
        say("悬浮地图：正在唤醒地图…")
        if (!FloatMap.wake(context, pkg)) {
            say("悬浮地图：地图启动不了")
            return
        }
        // 先标记已唤醒，避免拉前台期间 apply() 又排一次探针。
        floatWarmed = true
        // 第325轮：拉起地图到回家这段时间桌面必然失焦，开宽限期压住让位判定。
        extendWakeGrace(8_000)
        // 车机冷启动地图要一两秒才把主界面和悬浮接收器准备好；等它起来再回桌面。
        // 这一步不检查 pageVisible（拉起地图后我们自己在后台），换模式/换包时才取消。
        handler.removeCallbacks(wakeHome)
        handler.postDelayed(wakeHome, 2_200)
    }

    private fun floatShot(delayMs: Long) {
        handler.postDelayed({
            if (!pageVisible || mode != Mode.FLOAT || floatBlocked || resizing) return@postDelayed
            val rect = screenRect()
            if (rect.width() >= 80 && FloatMap.supports(context, pkg)) {
                FloatMap.place(context, pkg, rect, radiusPx())
                syncMask(rect, refront = true)
            }
        }, delayMs)
    }

    // ------------------------------------------------------------------ 让位 / 圆角遮罩

    /** 让位看门狗：只有「导航页 + 悬浮模式」时才转。 */
    private fun startWatch() {
        handler.removeCallbacks(occlusionWatch)
        handler.post(occlusionWatch)
    }

    private fun stopWatch() {
        handler.removeCallbacks(occlusionWatch)
    }

    /**
     * 每 200ms 校一次「该不该在场」。
     *
     * 收起是**立刻**的（被盖住的那一帧画面已经错了），回来要等 240ms：
     * 浮层关闭动画、切页那一瞬间的焦点抖动都会让判定短暂翻转，
     * 不等的话会看到悬浮窗「关上又闪一下」。
     */
    private fun tickBlocked() {
        // 第299轮：先让「原车空调 / 座椅面板」的探测跑一拍（它内部自己限频），
        // 再用 blockedCheck 读结果 —— 那两个面板是 NOT_FOCUSABLE 的，
        // 桌面失焦那条路对它们不生效，只能靠 OemPanelGuard。
        runCatching {
            com.cardesk.launcher.vehicle.leap.OemPanelGuard.tick(context)
        }
        val rawBlocked = blockedCheck?.invoke() == true
        // 第325轮：拉起地图 → 回桌面期间不判让位（桌面失焦是必然的，不是「被挡住」）。
        val inGrace = android.os.SystemClock.uptimeMillis() < wakeGraceUntil
        val blocked = if (inGrace) false else rawBlocked
        // 连成两拍才真让位，滤掉切页瞬间的焦点抖动；解除则立刻恢复。
        blockedStreak = if (blocked) blockedStreak + 1 else 0
        val settled = blocked && blockedStreak >= 2
        if (settled == floatBlocked) return
        floatBlocked = settled
        if (blocked) {
            handler.removeCallbacks(placeFloat)
            handler.removeCallbacks(settle)
            handler.removeCallbacks(refrontMask)
            if (floatPlaced || floatWarmed) FloatMap.close(context, pkg)
            floatPlaced = false
            hideMask()
            // 第326轮：带上原车面板判据的实时状态 —— 下次日志能一眼区分
            // 是「桌面自己的浮层」还是「原车面板误判」（键卡住 / 窗口命中）导致的收起。
            Logx.i(
                LogTags.NAV_UI,
                "悬浮地图：让位（桌面浮层 / 原车界面挡在上面）",
                "reason" to (yieldReasonProvider?.invoke() ?: "unknown"),
                "panel" to com.cardesk.launcher.vehicle.leap.OemPanelGuard.statusLine(),
            )
        } else {
            handler.removeCallbacks(placeFloat)
            handler.postDelayed(placeFloat, 240)
            Logx.i(LogTags.NAV_UI, "悬浮地图：让位结束，重新贴回卡片")
        }
    }

    /**
     * 贴圆角遮罩。
     *
     * @param refront 是否重新 add（把自己顶到高德那口窗之上 —— 只在对方刚 `showmap`
     *                过的时候需要，`updateViewLayout` 不会改变 Z 序）。
     */
    private fun syncMask(rect: Rect, refront: Boolean) {
        if (floatBlocked) {
            hideMask()
            return
        }
        val radius = radiusPx()
        if (radius < 1f) {
            hideMask()
            return
        }
        val slice = sliceFor(rect)
        if (slice == null) {
            hideMask()
            return
        }
        maskWindow.show(rect, slice, radius, refront)
    }

    /**
     * 高德那头刚重建窗（矩形一变我们就 close→show）：广播是异步的，
     * 遮罩立刻 add 可能反而比它更早 ⇒ 落在它下面、四角又变方。过一会儿再顶一次。
     */
    private fun refrontMaskLater() {
        handler.removeCallbacks(refrontMask)
        handler.postDelayed(refrontMask, 220)
    }

    private val refrontMask = Runnable {
        if (!pageVisible || mode != Mode.FLOAT || floatBlocked) return@Runnable
        val rect = screenRect()
        if (rect.width() < 80) return@Runnable
        val slice = sliceFor(rect) ?: return@Runnable
        maskWindow.show(rect, slice, radiusPx(), true)
    }

    /** 壁纸切片（按「矩形 + 版本」缓存：拖分隔条时不会每帧重画整屏壁纸）。 */
    private fun sliceFor(rect: Rect): android.graphics.Bitmap? {
        val cached = sliceBitmap
        if (cached != null && !cached.isRecycled && sliceRect == rect && sliceVersion == maskVersion) {
            return cached
        }
        val fresh = wallpaperSlice?.invoke(rect) ?: return null
        sliceBitmap = fresh
        sliceRect = Rect(rect)
        sliceVersion = maskVersion
        return fresh
    }

    private fun hideMask() {
        handler.removeCallbacks(refrontMask)
        maskWindow.hide()
        // 窗口收起时会回收位图，缓存必须一起丢掉（留着就是一张 recycled 图）。
        sliceBitmap = null
        sliceRect = null
    }

    /**
     * 立刻校一次让位（第296轮）。
     *
     * 窗口焦点丢失这种「等不起 200ms」的时机由上层主动叫 —— 原车空调 / 座椅面板弹出时
     * 被地图压住的那一瞬间最刺眼，不能等看门狗下一轮。
     */
    fun tickBlockedNow() {
        if (pageVisible && mode == Mode.FLOAT) tickBlocked()
    }

    /** 卡片在屏幕上的绝对矩形（悬浮协议的坐标口径）。 */
    private fun screenRect(): Rect {
        val loc = IntArray(2)
        getLocationOnScreen(loc)
        return Rect(loc[0], loc[1], loc[0] + width, loc[1] + height)
    }

    /**
     * 卡片圆角（**屏幕像素**）。
     *
     * `Shape.CARD` 是设计坐标（1920 宽那套），这台车屏不一定是 1920 宽，
     * 直接用会让遮罩的圆角小一圈（4K/1280 屏上肉眼可见）。
     * 比例就用「卡片屏幕宽 ÷ 卡片设计宽」反推，和桌面 content 的缩放是同一套。
     */
    private fun radiusPx(): Float {
        val designW = width.coerceAtLeast(1)
        val scale = screenRect().width().toFloat() / designW
        return com.cardesk.launcher.core.Shape.CARD * scale
    }

    /** 卡片矩形一变（分隔条拖动 / 左右换位 / 全屏还原）就把悬浮窗挪过去。 */
    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (mode == Mode.FLOAT && pageVisible && !resizing) {
            handler.removeCallbacks(settle)
            handler.postDelayed(settle, 260)
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        handler.removeCallbacksAndMessages(null)
        // 手动摘窗：onDetached 之后 handler 已经被清，遮罩窗口不会自己收，得在这里收掉。
        hideMask()
        if (mode == Mode.FLOAT) FloatMap.close(context, pkg)
        floatPlaced = false
        floatBlocked = false
    }

    // ------------------------------------------------------------------ 状态条

    /**
     * 左上角一条小字：只在「正在做 / 失败了」时出现，成功就收起来。
     *
     * 车机上没法看 logcat，这条字就是唯一能一眼定位原因的东西（ADB、搬屏、协议）。
     * **失败的信息不自动消失** —— 它要一直挂在那儿等人看见，直到下一条状态把它换掉。
     */
    private fun say(text: String) {
        Logx.i(LogTags.NAV_UI, "地图卡：$text")
        onStatus?.invoke(text)
        if (text.contains("已贴到卡片") || text.contains("画面已出") || text.contains("触摸已就绪")) {
            hideStatus()
            return
        }
        var view = statusView
        if (view == null) {
            view = TextView(context).also { tv ->
                tv.setTextColor(0xF2FFFFFF.toInt())
                tv.setTextSize(TypedValue.COMPLEX_UNIT_PX, 17f)
                tv.setBackgroundColor(0x73000000)
                tv.setPadding(12, 6, 12, 6)
                tv.isClickable = false
                tv.isFocusable = false
                val lp = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
                lp.gravity = Gravity.TOP or Gravity.START
                lp.leftMargin = 14
                lp.topMargin = 14
                addView(tv, lp)
            }
            statusView = view
        }
        // 第323轮：只在文字变了才 setText / 加视图时 bringToFront 一次。
        // 以前每调一次 say() 都 bringToFront() → requestLayout → onLayout → settle →
        // placeFloatNow → say() 死循环（对「没有悬浮协议」的地图每 260ms 刷一次日志）。
        if (view.text.toString() != text) view.text = text
        if (view.visibility != View.VISIBLE) view.visibility = View.VISIBLE
    }

    private fun hideStatus() {
        statusView?.let { if (it.visibility != View.GONE) it.visibility = View.GONE }
    }
}
