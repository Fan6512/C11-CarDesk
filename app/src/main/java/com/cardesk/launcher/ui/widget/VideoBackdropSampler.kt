package com.cardesk.launcher.ui.widget

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.HandlerThread
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.TextureView
import com.cardesk.launcher.core.VideoWallpaper
import com.cardesk.launcher.core.WallpaperSampler
import java.io.File

/**
 * **视频壁纸**的亮度采样（第222轮；第231轮改成「先读文件再拷图层」）。
 *
 * ## 为什么视频要单独一套
 *
 * 视频画面在**独立的 SurfaceFlinger 图层**上（`SurfaceView` 后端），
 * 窗口 buffer 在那块区域是**透明的洞** ——
 * ⇒ 采窗口缓冲根本采不到视频（`ui/pip/PipFrameProbe` 里记着这条实测）。
 * 只能**直接拷视频自己的 Surface**（`PixelCopy`）。
 *
 * ## 第231轮：`PixelCopy` 不再是唯一一条路
 *
 * 用户反馈「视频壁纸下天气 / 状态栏 / 歌词颜色太近、看不清」——
 * 查下来是**亮度采样拿不到值**：拿不到就回落主题墨色，
 * 日间主题（深字）压在暗色视频上 = 深底深字，正好就是用户看到的样子。
 *
 * `PixelCopy` 有个**先天限制**：它读的是「这块 Surface 的当前缓冲」。
 * 真车（820A）上视频是**硬件解码直通 HWC 图层**的，
 * 这块 Surface 的缓冲对应用侧不可读（模拟器上走 GPU 合成所以能读、看不出来）
 * ⇒ 车机上这条**一直是失败的**，只有模拟器上「看起来能用」。
 *
 * 所以这一轮换成两条路，**先文件、后图层**：
 *
 * | 顺序 | 方式 | 为什么 |
 * |---|---|---|
 * | ① | [MediaMetadataRetriever.getScaledFrameAtTime] 直接**解视频文件**当前帧 | 跟合成方式无关，车机上照样能读；小尺寸解码几十毫秒 |
 * | ② | `PixelCopy` 拷视频 Surface / `TextureView.getBitmap()` | 文件读不到时（换源瞬间 / 极端情况）兜底 |
 *
 * 两条都失败才返回 null（这时上层保持上一次的值 / 跟着主题走）。
 *
 * ## 采什么
 *
 * 不再是「平均色」，而是 [WallpaperSampler.tone] 的**亮度分布**
 * （平均值 + 暗端 10% + 亮端 10%）—— 视频有局部高光，
 * 只按平均值选墨色会「平均值说够清楚、局部却发糊」（第231轮）。
 *
 * ## 线程
 *
 * 解文件那一趟在**独立后台线程**（[HandlerThread]）上跑，结果回到主线程
 * （`PixelCopy` 也要求一个带 Looper 的 handler）。
 */
class VideoBackdropSampler(
    private val host: android.view.View,
    private val backend: Int,
    private val handler: Handler,
    /** 视频文件的绝对路径提供者（null = 文件那条路不可用，只能拷图层）。 */
    private val videoFile: (() -> File?)? = null,
    /** 当前播放位置（毫秒）提供者；null 或拿不到时按 0 处理。 */
    private val positionMs: (() -> Int)? = null,
) {

    companion object {
        /** 解出来的小图宽度（比例坐标 ⇒ 小图就够，采一次几毫秒）。 */
        private const val DECODE_W = 256

        /** 解出来的小图高度。 */
        private const val DECODE_H = 144
    }

    /** Dedicated callback handler: the host may remove its own pending UI callbacks on detach. */
    private val completion = Handler(handler.looper)
    @Volatile private var closed = false
    private var ticket: Any? = null
    private var decodeThread: HandlerThread? = null
    private var decodeHandler: Handler? = null

    var lastSource: String? = null
        private set

    fun sample(onResult: (top: WallpaperSampler.Tone?, center: WallpaperSampler.Tone?) -> Unit) {
        if (closed || ticket != null) return
        if (host.width <= 0 || host.height <= 0) {
            onResult(null, null)
            return
        }
        val owned = VideoSamplingGate.flight.acquire() ?: return
        ticket = owned
        fun fallback() {
            if (closed) {
                finish(owned, onResult, null, null)
            } else if (backend == VideoWallpaper.BACKEND_TEXTURE_VIEW) {
                sampleTextureView(owned, onResult)
            } else {
                sampleSurfaceView(owned, onResult)
            }
        }
        val file = runCatching { videoFile?.invoke() }.getOrNull()
        val dh = if (file != null && file.isFile && file.length() > 0L) ensureDecodeHandler() else null
        if (dh == null || file == null) {
            fallback()
            return
        }
        val position = runCatching { positionMs?.invoke() ?: 0 }.getOrDefault(0).coerceAtLeast(0)
        val posted = dh.post {
            // File decoding may be blocking. Own the gate until its finally/actual return;
            // cancellation does not allow another instance to start a second decoder.
            val tones = if (closed) null else runCatching {
                val bmp = VideoFrameLuma.frame(file, position, DECODE_W, DECODE_H) ?: return@runCatching null
                try { tones(bmp) } finally { bmp.recycle() }
            }.getOrNull()
            if (!completion.post {
                if (closed) finish(owned, onResult, null, null)
                else if (tones == null || (tones.first == null && tones.second == null)) fallback()
                else {
                    lastSource = "file"
                    finish(owned, onResult, tones.first, tones.second)
                }
            }) VideoSamplingGate.flight.finish(owned)
        }
        if (!posted) fallback()
    }

    private fun ensureDecodeHandler(): Handler? {
        decodeHandler?.let { return it }
        return runCatching {
            val t = HandlerThread("video-backdrop")
            t.start()
            decodeThread = t
            Handler(t.looper).also { decodeHandler = it }
        }.getOrNull()
    }

    private fun tones(bmp: Bitmap) =
        WallpaperSampler.tone(bmp, WallpaperSampler.VIDEO_TOP_REGION, false) to
            WallpaperSampler.tone(bmp, WallpaperSampler.VIDEO_CENTER_REGION, false)

    private fun sampleTextureView(
        owned: Any,
        onResult: (WallpaperSampler.Tone?, WallpaperSampler.Tone?) -> Unit,
    ) {
        val result = runCatching {
            val (w, h) = videoSampleSize(host.width, host.height)
            val bmp = (host as? TextureView)?.getBitmap(w, h) ?: return@runCatching null
            try { tones(bmp) } finally { bmp.recycle() }
        }.getOrNull()
        if (result?.first != null || result?.second != null) lastSource = "texture"
        finish(owned, onResult, result?.first, result?.second)
    }

    private fun sampleSurfaceView(
        owned: Any,
        onResult: (WallpaperSampler.Tone?, WallpaperSampler.Tone?) -> Unit,
    ) {
        val w = host.width
        val h = host.height
        val surface = (host as? SurfaceView)?.holder?.surface
        if (surface == null || !surface.isValid || w <= 0 || h <= 0) {
            finish(owned, onResult, null, null)
            return
        }
        var bitmap: Bitmap? = null
        try {
            val (sw, sh) = videoSampleSize(w, h)
            val dest = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888)
            bitmap = dest
            // Keep this bitmap owned by the copy callback. A release while PixelCopy is in flight
            // must never recycle its destination early.
            PixelCopy.request(surface, Rect(0, 0, w, h), dest, { code ->
                val result = try {
                    if (!closed && code == PixelCopy.SUCCESS) runCatching { tones(dest) }.getOrNull() else null
                } finally { dest.recycle() }
                if (result?.first != null || result?.second != null) lastSource = "layer"
                finish(owned, onResult, result?.first, result?.second)
            }, completion)
        } catch (_: Exception) {
            bitmap?.recycle()
            finish(owned, onResult, null, null)
        }
    }

    private fun finish(
        owned: Any,
        onResult: (WallpaperSampler.Tone?, WallpaperSampler.Tone?) -> Unit,
        top: WallpaperSampler.Tone?,
        center: WallpaperSampler.Tone?,
    ) {
        if (ticket !== owned) return
        ticket = null
        VideoSamplingGate.flight.finish(owned)
        if (!closed) onResult(top, center)
    }

    fun release() {
        closed = true
        // A running decode/PixelCopy finishes its own cleanup; no new work on this sampler.
        runCatching { decodeThread?.quitSafely() }
        decodeThread = null
        decodeHandler = null
    }
}
