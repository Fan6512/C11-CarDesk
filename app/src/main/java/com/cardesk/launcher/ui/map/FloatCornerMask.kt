package com.cardesk.launcher.ui.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx

/**
 * 悬浮地图的**圆角遮罩**（第296轮）。
 *
 * ## 为什么需要
 *
 * 悬浮走的是高德自己的窗（`TYPE_APPLICATION_OVERLAY`，见 [FloatMap]）。反编译确认它的接收器
 * 只读 `x/y/w/h` 四个 extra —— **没有圆角参数**，`showMap()` 里就是 `setFloatRect` + `addView`
 * 一块方角的画面，`r` 这种 extra 发过去会被直接忽略。所以高德的窗一贴到卡片矩形上，
 * 地图卡原本的圆角（`Shape.CARD`）就被方角盖掉了 —— 用户看到的就是「圆角没了」。
 *
 * 只能自己补：在悬浮窗**上面**再叠一层同样大小的透明窗，把这层窗的四角画成
 * 「壁纸 + 挖掉一个圆角洞」，中间全透明。洞外露出的就是桌面原本铺在那儿的壁纸
 * （[com.cardesk.launcher.widget.BackgroundView.captureRegion] 与桌面**同源同帧**），
 * 视觉上等于地图被卡片的圆角裁过。
 *
 * ## 为什么用「壁纸切片」而不是填一个卡片色
 *
 * 卡片圆角之外露出来的是**壁纸**（卡片自己是圆角裁过的，方角区域本来什么都没有）。
 * 填玻璃色/卡片色会在四角压出一块与周围不同的补丁，比方角更难看。
 *
 * ## Z 序
 *
 * 和高德那口窗同为 2038，同类型的窗口**后 add 的在上**。高德每次 `showmap` 可能重建自己的窗
 * （矩形变化时我们就是 close→show），所以每次贴图后要 [show] 一次并 `refront = true`
 * （remove + add）把自己重新顶上去。
 */
class FloatCornerMaskView(context: Context) : View(context) {

    /** 与窗口同尺寸的壁纸切片（左上角对齐全屏的 `rect.left/rect.top`）。 */
    var slice: Bitmap? = null
        set(value) {
            field = value
            invalidate()
        }

    /** 圆角半径（屏幕像素）。 */
    var radius: Float = 0f
        set(value) {
            field = value
            invalidate()
        }

    private val slicePaint = Paint(Paint.FILTER_BITMAP_FLAG)

    /**
     * 挖洞笔：`DST_OUT` 把洞里的壁纸擦成透明，露出下面的地图。
     *
     * 1.2px 的模糊不是装饰 —— 圆角边缘不带一点过渡的话，在车机这种
     * 非整数缩放的屏上会看到 2~3 个台阶（和 `RoundClip` 同一个理由）。
     */
    private val holePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
        maskFilter = BlurMaskFilter(1.2f, BlurMaskFilter.Blur.NORMAL)
    }

    override fun onDraw(canvas: Canvas) {
        val bmp = slice
        if (bmp == null || bmp.isRecycled) return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val r = radius.coerceIn(0f, minOf(w, h) / 2f)
        if (r < 0.5f) return

        // 先整块铺壁纸，再在中间挖掉一个圆角矩形：留下的正好是四角的「方角余量」。
        val layer = canvas.saveLayer(0f, 0f, w, h, null)
        canvas.drawBitmap(bmp, 0f, 0f, slicePaint)
        canvas.drawRoundRect(0f, 0f, w, h, r, r, holePaint)
        canvas.restoreToCount(layer)
    }
}

/**
 * 把 [FloatCornerMaskView] 挂成系统悬浮窗（[FloatCornerMaskView] 的说明见上）。
 *
 * 生命周期跟着「悬浮窗现在有没有贴出来」走：
 * - 贴图成功 → [show]（矩形变了就 `updateViewLayout`，要压回最上层就重新 add）；
 * - 收起悬浮窗（离开导航页 / 被设置页、应用页、原车面板挡住）→ [hide]。
 */
class FloatCornerMaskWindow(private val context: Context) {

    private var view: FloatCornerMaskView? = null
    private var rect: Rect? = null

    private val windowManager: WindowManager?
        get() = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager

    val isShowing: Boolean get() = view != null

    /**
     * 显示 / 更新遮罩。
     *
     * @param refront true = remove + add 把自己顶到高德那口窗之上（对方刚 `showmap` 过）。
     * @param slice 由调用方给（[Bitmap] 所有权交给这里，换 / 收起时统一回收）。
     */
    fun show(rect: Rect, slice: Bitmap?, radiusPx: Float, refront: Boolean) {
        val wm = windowManager
        if (wm == null || slice == null || slice.isRecycled) {
            hide()
            return
        }
        if (rect.width() <= 0 || rect.height() <= 0) {
            hide()
            return
        }

        val current = view
        if (current == null) {
            val v = FloatCornerMaskView(context).apply {
                this.slice = slice
                this.radius = radiusPx
            }
            val lp = paramsFor(rect)
            val added = runCatching { wm.addView(v, lp) }
            if (added.isFailure) {
                Logx.w(
                    LogTags.NAV_UI,
                    "悬浮地图：圆角遮罩加不上（无悬浮窗权限？）",
                    added.exceptionOrNull() ?: Throwable("addView failed"),
                )
                return
            }
            view = v
            this.rect = Rect(rect)
            return
        }

        val old = current.slice
        if (old !== slice) {
            current.slice = slice
            if (old != null && !old.isRecycled) old.recycle()
        }
        current.radius = radiusPx
        val lp = paramsFor(rect)
        val same = this.rect == rect
        val applied = if (!same || refront) {
            if (refront) {
                // 重新 add 才能压到「刚被高德重建」的那口窗之上。
                runCatching { wm.removeView(current) }
                runCatching { wm.addView(current, lp) }
            } else {
                runCatching { wm.updateViewLayout(current, lp) }
            }
        } else {
            Result.success(Unit)
        }
        if (applied.isFailure) {
            Logx.w(
                LogTags.NAV_UI,
                "悬浮地图：圆角遮罩更新失败",
                applied.exceptionOrNull() ?: Throwable("update failed"),
            )
            hide()
            return
        }
        this.rect = Rect(rect)
        current.invalidate()
    }

    /** 收起遮罩（窗口摘掉、位图回收）。 */
    fun hide() {
        val v = view ?: return
        view = null
        rect = null
        runCatching { windowManager?.removeView(v) }
        val bmp = v.slice
        v.slice = null
        if (bmp != null && !bmp.isRecycled) bmp.recycle()
    }

    /**
     * 遮罩窗口参数：**不吃触摸、不抢焦点**（触摸要落到底下的地图上），
     * 位置就是地图卡的屏幕矩形。
     */
    private fun paramsFor(rect: Rect): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            rect.width(),
            rect.height(),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = rect.left
            y = rect.top
            @Suppress("DEPRECATION")
            setTitle("CarDesk 悬浮地图圆角")
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
}
