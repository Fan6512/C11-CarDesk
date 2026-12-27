package com.cardesk.launcher.blind

import android.content.Context
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.atomic.AtomicBoolean

/** Construct only on a fresh explicit click. An absent OEM authority leaves the action disabled. */
internal class AisParkedPanel(
    context: Context,
    private val access: AisParkedAccess,
    private val dismiss: () -> Unit,
) : LinearLayout(context), TextureView.SurfaceTextureListener {
    private val live = AtomicBoolean(true)
    private val main = Handler(Looper.getMainLooper())
    private val views = List(2) { TextureView(context) }
    private val expiresAt = SystemClock.elapsedRealtime() + AisWire.LIMIT
    private val deadline = Runnable { cancel() }
    private var started = false

    init {
        orientation = VERTICAL
        setBackgroundColor(Color.BLACK)
        val pair = LinearLayout(context)
        views.forEach { view ->
            view.surfaceTextureListener = this
            pair.addView(view, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        }
        addView(pair, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(TextView(context).apply {
            text = "驻车预览 · 方向待核实　　关闭"
            setTextColor(Color.WHITE)
            gravity = android.view.Gravity.CENTER
            setPadding(24, 24, 24, 24)
            setOnClickListener { cancel() }
        })
    }

    fun cancel() {
        if (!live.getAndSet(false)) return
        main.removeCallbacks(deadline)
        visibility = View.GONE
        dismiss()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        main.postDelayed(deadline, (expiresAt - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) cancel() else launch()
    }

    override fun onWindowVisibilityChanged(value: Int) {
        super.onWindowVisibilityChanged(value)
        if (value != View.VISIBLE) cancel()
    }

    override fun onDetachedFromWindow() {
        live.set(false)
        main.removeCallbacks(deadline)
        super.onDetachedFromWindow()
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, w: Int, h: Int) = launch()
    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, w: Int, h: Int) = Unit
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        if (live.get()) cancel()
        return true
    }

    private fun launch() {
        if (started || !live.get() || !isShown || !hasWindowFocus() || views.any { !it.isAvailable }) return
        started = true
        val left = Surface(views[0].surfaceTexture)
        val right = Surface(views[1].surfaceTexture)
        Thread({
            val result = try {
                AisParkedPreview.run(context, access.confirmedC11(), access.newLease(), left, right,
                    expiresAt, live::get) { main.post { cancel() } }
            } catch (_: Exception) {
                AisSession.End.UNCONFIRMED
            } finally {
                left.release()
                right.release()
            }
            main.post {
                cancel()
                val message = when (result) {
                    AisSession.End.BLOCKED -> "驻车条件或资源授权未确认"
                    AisSession.End.FAILED -> "取流失败"
                    AisSession.End.UNCONFIRMED -> "资源释放未确认，请勿重试"
                    AisSession.End.STOPPED -> null
                }
                if (message != null) android.widget.Toast.makeText(context.applicationContext,
                    message, android.widget.Toast.LENGTH_LONG).show()
            }
        }, "ais839-preview").start()
    }
}
