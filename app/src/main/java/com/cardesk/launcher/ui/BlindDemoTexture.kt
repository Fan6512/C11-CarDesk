package com.cardesk.launcher.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.os.Handler
import android.os.Looper
import android.view.TextureView
import android.view.View
import com.cardesk.launcher.blind.BlindDemoPlayback
import com.cardesk.launcher.blind.BlindDemoProjection
import java.util.concurrent.atomic.AtomicBoolean

/** One dialog-local owned TextureView; only decoded fixed synthetic clip, never vehicle content. */
internal class BlindDemoTexture(context: Context, initial: BlindDemoPlayback.Settings,
    private val status: (String) -> Unit) : TextureView(context), TextureView.SurfaceTextureListener {
    private class Run { val cancelled = AtomicBoolean(false); var started = false }
    @Volatile private var settings = initial
    private val handler = Handler(Looper.getMainLooper())
    private var activeRun: Run? = null
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    init { surfaceTextureListener = this; isOpaque = false; alpha = 0f; contentDescription = "合成色条视频演示，非实时摄像头" }

    fun configure(value: BlindDemoPlayback.Settings) { settings = value }
    fun start() {
        stop(false)
        activeRun = Run(); alpha = 1f; status("正在准备合成视频 · 非实时")
        if (isAvailable) launch()
    }
    private fun launch() {
        val token = activeRun ?: return
        if (token.started || token.cancelled.get() || !isAttachedToWindow || windowVisibility != View.VISIBLE || !hasWindowFocus() || !isAvailable) return
        token.started = true
        Thread({
            val end = BlindDemoPlayback.play(resources,{ token.cancelled.get() },{ settings }) { frame ->
                handler.post { if (valid(token)) render(token,frame) }
            }
            handler.post {
                if (!valid(token)) return@post
                when(end) {
                    BlindDemoPlayback.End.Completed -> status("合成演示完成 · 非实时 / 静态末帧")
                    BlindDemoPlayback.End.Busy -> { alpha = 0f; status("上次合成演示仍在释放，稍后重试") }
                    BlindDemoPlayback.End.CleanupUnconfirmed -> { alpha = 0f; status("演示解码器释放待核实，需重新启动桌面") }
                    BlindDemoPlayback.End.Failed -> { alpha = 0f; status("本机合成演示未完成，真实补盲仍关闭") }
                    BlindDemoPlayback.End.Cancelled -> stop(true)
                }
            }
        },"blind-demo-preview").start()
    }
    private fun valid(token: Run) = activeRun === token && !token.cancelled.get() && isAttachedToWindow &&
        windowVisibility == View.VISIBLE && hasWindowFocus() && isAvailable

    private fun render(token: Run, frame: BlindDemoPlayback.Frame) {
        if (!valid(token)) return
        val bitmap = Bitmap.createBitmap(frame.pixels,BlindDemoProjection.WIDTH,BlindDemoProjection.HEIGHT,Bitmap.Config.ARGB_8888)
        try {
            val canvas = lockCanvas() ?: run { stop(true); return }
            try {
                canvas.drawColor(Color.BLACK)
                val factor = minOf(canvas.width.toFloat()/bitmap.width,canvas.height.toFloat()/bitmap.height)
                val w = bitmap.width*factor; val h = bitmap.height*factor
                val l = (canvas.width-w)/2f; val t = (canvas.height-h)/2f
                canvas.drawBitmap(bitmap,null,RectF(l,t,l+w,t+h),paint)
            } finally { unlockCanvasAndPost(canvas) }
            if (valid(token)) { alpha = 1f; status("正在播放合成色条 · 非实时") }
        } catch (_: Exception) { stop(false); status("合成演示绘制失败，真实补盲关闭") } finally { bitmap.recycle() }
    }

    fun stop(notify: Boolean = true) {
        activeRun?.cancelled?.set(true); activeRun = null; alpha = 0f
        if (notify) status("合成演示已结束 · 真实补盲关闭")
    }
    override fun onSurfaceTextureAvailable(surface: SurfaceTexture,width: Int,height: Int) { launch() }
    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture,width: Int,height: Int) = Unit
    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean { stop(); return true }
    override fun onDetachedFromWindow() { stop(); super.onDetachedFromWindow() }
    override fun onWindowVisibilityChanged(visibility: Int) { super.onWindowVisibilityChanged(visibility); if (visibility != View.VISIBLE) stop() }
    override fun onWindowFocusChanged(hasWindowFocus: Boolean) { super.onWindowFocusChanged(hasWindowFocus); if (!hasWindowFocus) stop() }
}
