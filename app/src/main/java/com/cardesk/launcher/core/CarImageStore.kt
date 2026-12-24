package com.cardesk.launcher.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import java.io.File

/**
 * 用户自定义车模图（快捷面板车模卡「长按更换」）。
 *
 * ## 为什么必须拷进私有目录
 *
 * 文件选择器（`ACTION_OPEN_DOCUMENT`）返回的是 `content://` URI，它的读权限是
 * **授权给当次会话**的。车机上的现实是：拔钥匙断电、系统回收、下次开机 ——
 * 授权就没了，直接存 URI 的结果就是「今天换的车图，第二天变回默认剪影」。
 *
 * 所以这里的原则是：**URI 只用来读一次，落盘之后再不提它**。
 * 存的是文件名（`vehicle.png`），不是 URI。
 *
 * ## 落盘前的三道处理
 *
 * 1. **限大小**：超过 [MAX_BYTES] 直接拒绝（8MB 的图在 2GB 内存的车机上解码会 OOM），
 *    提示用户换一张，而不是偷偷压缩到糊。
 * 2. **采样解码**：先 `inJustDecodeBounds` 量尺寸，再按 [MAX_EDGE] 算 `inSampleSize`，
 *    长边不超过 2048 —— 车模卡最大也就 900×340，2048 已经够 2 倍屏。
 * 3. **EXIF 方向**：手机拍的竖图带 `ORIENTATION_ROTATE_90`，不转正会躺倒。
 *
 * ## 原子替换
 *
 * 先写 `vehicle.png.tmp` 再 rename 覆盖。写到一半断电时，旧图还在，
 * 不会出现「车模卡空白 + 下次要重新选图」。
 */
class CarImageStore(context: Context) {

    sealed class SaveResult {
        /** 成功，[name] 是要存进 [QuickPanelStore.vehicleFile] 的文件名。 */
        data class Ok(val name: String) : SaveResult()

        /** 图片太大。 */
        data class TooBig(val bytes: Long) : SaveResult()

        /** 其它失败（打不开、解码失败、写盘失败）。 */
        data class Failed(val reason: String) : SaveResult()
    }

    private val app: Context = context.applicationContext

    private val dir: File get() = File(app.filesDir, DIR).also { if (!it.exists()) it.mkdirs() }

    /** 读当前自定义车图；没有 / 读不出来返回 null（面板回落到默认剪影）。 */
    fun load(name: String): Bitmap? {
        if (name.isBlank()) return null
        val f = currentFile(name) ?: return null
        if (!f.exists()) return null
        return runCatching { BitmapFactory.decodeFile(f.absolutePath) }
            .onFailure { Logx.w(LogTags.QUICK_PANEL, "自定义车图解码失败，回落默认", it) }
            .getOrNull()
    }

    /**
     * 把用户选的图拷进私有目录。
     *
     * **在后台线程调用**（解码 + 写盘，最大几百毫秒）。
     */
    fun save(uri: Uri): SaveResult {
        val resolver = app.contentResolver
        // ① 先看大小，超限不读整个文件
        val declared = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getLong(0) else null
            }
        }.getOrNull()
        if (declared != null && declared > MAX_BYTES) return SaveResult.TooBig(declared)

        // ② 量尺寸
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching {
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        }.getOrElse {
            Logx.w(LogTags.QUICK_PANEL, "打开所选图片失败", it)
            return SaveResult.Failed("打不开这张图片")
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return SaveResult.Failed("这张图片解不出来")

        // ③ 采样解码
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSizeFor(bounds.outWidth, bounds.outHeight, MAX_EDGE)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = runCatching {
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        }.getOrNull() ?: return SaveResult.Failed("这张图片解不出来")

        // ④ EXIF 转正
        val upright = runCatching { upright(decoded, exifRotation(uri)) }
            .getOrElse { decoded }

        // ⑤ 原子落盘
        val tmp = File(dir, TMP_NAME)
        val target = File(dir, FILE_NAME)
        val written = runCatching {
            tmp.outputStream().use { out -> upright.compress(Bitmap.CompressFormat.PNG, 100, out) }
            if (target.exists()) target.delete()
            tmp.renameTo(target)
        }.getOrElse {
            Logx.w(LogTags.QUICK_PANEL, "自定义车图写盘失败", it)
            false
        }
        if (upright !== decoded) decoded.recycle()
        upright.recycle()
        if (!written) return SaveResult.Failed("写不进 App 存储")
        Logx.event(
            LogTags.QUICK_PANEL, "已保存自定义车图",
            "edge" to "$MAX_EDGE", "size" to target.length(),
        )
        return SaveResult.Ok(FILE_NAME)
    }

    /** 删掉自定义车图（「恢复默认车模」）。 */
    fun clear() {
        runCatching {
            File(dir, FILE_NAME).takeIf { it.exists() }?.delete()
            File(dir, TMP_NAME).takeIf { it.exists() }?.delete()
        }.onFailure { Logx.w(LogTags.QUICK_PANEL, "删除自定义车图失败", it) }
    }

    /**
     * 文件名 → 文件。
     *
     * 只允许纯文件名：用户车图是我们自己命的 `vehicle.png`，但 [name] 是从 Prefs 读出来的，
     * 万一被改成 `../../xxx` 也不能让它逃出私有目录。
     */
    private fun currentFile(name: String): File? {
        val clean = name.substringAfterLast('/').substringAfterLast('\\')
        if (clean.isBlank() || clean == "." || clean == "..") return null
        return File(dir, clean)
    }

    private fun exifRotation(uri: Uri): Int = runCatching {
        app.contentResolver.openInputStream(uri)?.use { input ->
            when (ExifInterface(input).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90
                ExifInterface.ORIENTATION_ROTATE_180 -> 180
                ExifInterface.ORIENTATION_ROTATE_270 -> 270
                else -> 0
            }
        } ?: 0
    }.getOrDefault(0)

    private fun upright(src: Bitmap, degrees: Int): Bitmap {
        if (degrees == 0) return src
        val m = Matrix().apply { postRotate(degrees.toFloat()) }
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
    }

    companion object {
        /** 私有目录下的子目录。 */
        const val DIR = "quick_panel"

        /** 落盘文件名（扩展名统一 png，保留透明背景）。 */
        const val FILE_NAME = "vehicle.png"

        private const val TMP_NAME = "vehicle.png.tmp"

        /** 上限 8MB。 */
        const val MAX_BYTES = 8L * 1024 * 1024

        /** 长边上限。 */
        const val MAX_EDGE = 2048

        /** 采样倍数：2 的幂，保证解码后长边 ≤ maxEdge（3000px → sample 2 → 1500）。 */
        fun sampleSizeFor(w: Int, h: Int, maxEdge: Int = MAX_EDGE): Int {
            var sample = 1
            var longest = maxOf(w, h)
            while (longest > maxEdge) {
                longest /= 2
                sample *= 2
            }
            return sample.coerceAtLeast(1)
        }
    }
}
