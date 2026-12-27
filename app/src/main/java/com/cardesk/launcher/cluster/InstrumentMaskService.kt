package com.cardesk.launcher.cluster

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import com.cardesk.launcher.MainActivity
import com.cardesk.launcher.R
import com.cardesk.launcher.core.NightResolver
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.a11y.LeapA11y
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx

/**
 * 仪表遮罩（第328轮）—— 参考车友 LeapTool2 的 `InstrumentProjectionMaskService`。
 *
 * 在**仪表屏最右侧 720×720**贴一张渐变遮罩图：把投到仪表的应用画面右缘
 * 做成平滑过渡（盖住硬边）。**第329轮起 APK 不再内置任何 PNG**：
 * 日间 / 夜间图片由用户在设置页分别选，拷进 [InstrumentMaskStore] 的私有目录，
 * 跟随系统日夜态自动切换；两张都没选就不贴窗。
 *
 * ## 落地口径（跟车友一致）
 * - 窗口加在**仪表屏自己的 WindowManager**上（`createDisplayContext`），不是主屏；
 * - `TYPE_APPLICATION_OVERLAY` + `NOT_FOCUSABLE/NOT_TOUCHABLE`：不抢焦点、手指穿透；
 * - `gravity=TOP|START`，`x = 屏宽 - 720`（车友固定 1200，这里按实际屏宽算更稳），`y=0`；
 * - 只对**指定应用处于前台**时显示（包名集合来自设置页；空集合 = 不限制）。
 *
 * 前台包名由无障碍服务（`LeapA11y.lastTopPkg`）提供，读一个 volatile 即可，
 * 不再起额外轮询。目标屏找不到 / 权限没给 / 应用不在列表里 → 拆窗，
 * 条件恢复后自动贴回。
 */
class InstrumentMaskService : Service() {

    companion object {
        internal val selection = DisplayPicker.MaskSelection<Display> { it.name }
        private var watchedManager: DisplayManager? = null

        // 选择在服务停用时仍有效，因此在生成选项前就监听，生命周期与进程内选择一致。
        internal fun watchDisplays(context: Context): DisplayManager? {
            watchedManager?.let { return it }
            val dm = context.applicationContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
                ?: return null
            dm.registerDisplayListener(object : DisplayManager.DisplayListener {
                override fun onDisplayAdded(displayId: Int) = Unit
                override fun onDisplayChanged(displayId: Int) = Unit
                override fun onDisplayRemoved(displayId: Int) = selection.removed(displayId)
            }, Handler(Looper.getMainLooper()))
            watchedManager = dm
            return dm
        }

        private const val CHANNEL_ID = "cardesk_instrument_mask"
        private const val NOTIFICATION_ID = 8137
        private const val ACTION_STOP = "com.cardesk.launcher.INST_MASK_STOP"

        /** 遮罩方块边长（车友固定 720px）。 */
        private const val MASK_PX = 720

        /** 巡检间隔（日夜 2s 级别的低频变化，1s 足够跟手又很轻）。 */
        private const val TICK_MS = 1_000L

        /** 从目标应用切回桌面后，等待地图卡把悬浮贴回来的宽限（第339轮）。 */
        private const val RETURN_GRACE_MS = 2_000L

        /** 启动服务（幂等，已开则不重复）。 */
        fun start(context: Context) {
            val i = Intent(context, InstrumentMaskService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(i)
            } else {
                context.startService(i)
            }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, InstrumentMaskService::class.java)) }
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var displayManager: DisplayManager? = null
    private var displayListener: DisplayManager.DisplayListener? = null

    /** 当前挂着的窗口（那块屏的 WindowManager + view）。 */
    private var attached: Pair<WindowManager, View>? = null
    private var attachedDisplayId = -1

    /** 上次目标应用处于显示态的时刻（uptimeMillis，用于回桌面宽限）。 */
    private var lastActiveAt = 0L

    /** 上次贴图用的文件状态键（避免每秒 setImageBitmap 造成闪烁/重绘）。 */
    private var shownMaskKey = ""

    /** 当前 ImageView 持有的位图（换图 / 收窗时回收，车机内存小）。 */
    private var shownBitmap: Bitmap? = null

    private val ticker = object : Runnable {
        override fun run() {
            reconcile("tick")
            handler.postDelayed(this, TICK_MS)
        }
    }

    // ------------------------------------------------------------ 生命周期

    override fun onCreate() {
        super.onCreate()
        startForeground(NOTIFICATION_ID, buildNotification())
        displayManager = watchDisplays(this)
        displayListener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) {
                if (displayId == attachedDisplayId) detach("display-removed")
            }
            override fun onDisplayChanged(displayId: Int) {
                if (displayId == attachedDisplayId) reconcile("display-changed")
            }
        }
        displayManager?.registerDisplayListener(displayListener, handler)
        handler.post(ticker)
        Logx.i(LogTags.CLUSTER, "仪表遮罩服务已启动")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, buildNotification())
        if (intent?.action == ACTION_STOP || !Prefs(this).instrumentMaskEnabled) {
            detach("stopped")
            stopForeground(true)
            stopSelf()
            return START_NOT_STICKY
        }
        reconcile("start")
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        displayListener?.let { displayManager?.unregisterDisplayListener(it) }
        detach("destroy")
        runCatching { stopForeground(true) }
        Logx.i(LogTags.CLUSTER, "仪表遮罩服务已停止")
        super.onDestroy()
    }

    // ------------------------------------------------------------ 巡检

    private fun reconcile(reason: String) {
        val prefs = Prefs(this)
        if (!prefs.instrumentMaskEnabled) {
            detach("$reason:disabled")
            return
        }
        // 指定应用判定：填了包名才拦；空集合 = 不限制。
        //
        // 第339轮：目标应用（CarLife）悬浮在桌面地图卡上时，桌面自己才是前台
        // （`lastTopPkg == packageName`），只看前台包名会把刚贴上的遮罩一秒后收掉。
        // 所以两种「目标应用正在显示」都算：
        //   1. 目标应用本身在前台（全屏运行）；
        //   2. 桌面在前台，且当前贴在地图卡上的悬浮应用就是目标应用。
        val apps = prefs.instrumentMaskApps.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        if (apps.isNotEmpty()) {
            val top = LeapA11y.lastTopPkg
            val shown = com.cardesk.launcher.ui.map.FloatMap.shownPkg
            val direct = top.isNotEmpty() && top in apps
            val floating = shown.isNotEmpty() && shown in apps && (top.isEmpty() || top == packageName)
            val active = direct || floating
            // 从目标应用切回桌面那一下，地图卡要等布局 / place 才把悬浮贴回来；
            // 这段空窗先别收，否则回桌面会「闪一下又没」。
            val grace = top == packageName && SystemClock.uptimeMillis() - lastActiveAt < RETURN_GRACE_MS
            if (!active && !grace) {
                detach("$reason:app-not-active")
                return
            }
            if (active) lastActiveAt = SystemClock.uptimeMillis()
        }
        val display = resolveDisplay(prefs) ?: run {
            detach("$reason:no-display")
            return
        }
        val night = NightResolver.resolve(prefs, this)
        val store = InstrumentMaskStore(this)
        val maskFile = store.activeFile(night) ?: run {
            detach("$reason:no-png-selected")
            return
        }
        val key = store.keyOf(maskFile)
        // 已经挂在同一块屏、同一张图 → 什么都不做（省掉每秒 addView 的抖动）。
        if (attached != null && attachedDisplayId == display.displayId && shownMaskKey == key) return
        attach(display, maskFile, key, reason)
    }

    /** 解析目标屏：优先设置里的 id，否则跟随歌词投射那块屏。 */
    private fun resolveDisplay(prefs: Prefs): Display? {
        val dm = displayManager ?: return null
        // 与歌词在同一全集上选屏，再检查最终目标，避免转投同名屏。
        val screens = dm.displays.toList()
        return selection.resolve(prefs.instrumentMaskDisplayId, screens, follow = {
            DisplayPicker.pick(
                IntArray(screens.size) { screens[it].displayId },
                Array(screens.size) { screens[it].name },
                prefs.clusterDisplayName, prefs.clusterDisplayId,
            )
        }) { it.displayId > 0 && it.isValid && it.flags and Display.FLAG_PRIVATE == 0 }
    }

    private fun attach(display: Display, maskFile: java.io.File, key: String, reason: String) {
        detach("$reason:reattach")
        val displayContext = createDisplayContext(display)
        val windows = displayContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        if (windows == null) {
            Logx.w(LogTags.CLUSTER, "仪表遮罩：拿不到那块屏的 WindowManager")
            return
        }
        val metrics = DisplayMetrics()
        display.getRealMetrics(metrics)
        if (!Settings.canDrawOverlays(this)) {
            Logx.w(LogTags.CLUSTER, "仪表遮罩：没有悬浮窗权限")
            return
        }
        val bitmap = InstrumentMaskStore(this).decode(maskFile) ?: run {
            Logx.w(LogTags.CLUSTER, "仪表遮罩：选中的 PNG 解不出来", "file" to maskFile.name)
            return
        }
        shownBitmap = bitmap
        val view = ImageView(displayContext).apply {
            setImageBitmap(bitmap)
            scaleType = ImageView.ScaleType.FIT_XY
        }
        val size = MASK_PX.coerceAtMost(metrics.widthPixels)
        val x = (metrics.widthPixels - size).coerceAtLeast(0)
        val params = WindowManager.LayoutParams(
            size,
            size,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            },
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        )
        params.gravity = Gravity.TOP or Gravity.START
        params.x = x
        params.y = 0
        params.title = "CarDesk 仪表遮罩"
        try {
            windows.addView(view, params)
            attached = windows to view
            attachedDisplayId = display.displayId
            shownMaskKey = key
            Logx.i(
                LogTags.CLUSTER,
                "仪表遮罩已贴上",
                "display" to display.name,
                "x" to x, "size" to size,
                "png" to maskFile.name,
            )
        } catch (t: Throwable) {
            Logx.w(LogTags.CLUSTER, "仪表遮罩：贴窗失败", t)
            releaseBitmap()
        }
    }

    private fun releaseBitmap() {
        shownBitmap?.let { bitmap ->
            (attached?.second as? ImageView)?.setImageBitmap(null)
            if (!bitmap.isRecycled) bitmap.recycle()
        }
        shownBitmap = null
    }

    private fun detach(reason: String) {
        val cur = attached
        if (cur != null) {
            runCatching { cur.first.removeViewImmediate(cur.second) }
        }
        attached = null
        attachedDisplayId = -1
        shownMaskKey = ""
        releaseBitmap()
        if (cur != null) Logx.i(LogTags.CLUSTER, "仪表遮罩已收起", "reason" to reason)
    }

    // ------------------------------------------------------------ 通知

    private fun buildNotification(): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, "仪表遮罩", NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "仪表遮罩投射时保持服务常驻"
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            nm.createNotificationChannel(channel)
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, InstrumentMaskService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setSmallIcon(R.drawable.ic_cardesk)
            .setContentTitle("仪表遮罩")
            .setContentText("在仪表屏右侧显示遮罩图")
            .setContentIntent(open)
            .addAction(android.R.drawable.ic_media_pause, "停止", stop)
            .setOngoing(true)
            .build()
    }
}
