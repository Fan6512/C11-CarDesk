package com.cardesk.launcher.cluster

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import java.io.File

/**
 * 仪表遮罩的**外置 PNG** 存储（第329轮）。
 *
 * ## 为什么不再内置
 *
 * v2.0.85 把 16 张 720×720 PNG 打进 APK（包体从 4.5MB 涨到 8.4MB），
 * 车友拿到桌面后没法换自己的遮罩图。现在改成：**App 一张图都不带**，
 * 由用户在设置页分别指定日间 / 夜间 PNG（系统文件选择器或应用内图片列表），
 * 选中的图拷进 App 私有目录后永久生效。
 *
 * ## 为什么必须拷进私有目录
 *
 * `ACTION_OPEN_DOCUMENT` 返回的 `content://` URI 只是**一次性读授权**：
 * 拔钥匙断电 / 系统回收后就没了，直接存 URI 会导致「今天选的图，第二天不显示」。
 * 所以这里存的是私有文件，URI 只用来读一次。
 *
 * ## 落盘策略
 *
 * - 原始字节直接复制（不重压缩），保留 PNG 的透明通道和边缘渐变；
 * - 先写 `.tmp` 再 rename，写到一半断电也不会留下半张图；
 * - 复制过程中限 8MB，超过直接拒绝，避免车机上解大图 OOM；
 * - 加载时按 [MAX_EDGE] 采样解码（遮罩窗最大就 720×720）。
 */
class InstrumentMaskStore(context: Context) {

    sealed class SaveResult {
        data class Ok(val name: String) : SaveResult()
        data class TooBig(val bytes: Long) : SaveResult()
        data class Failed(val reason: String) : SaveResult()
    }

    private val app: Context = context.applicationContext

    private val dir: File get() = File(app.filesDir, DIR).also { if (!it.exists()) it.mkdirs() }

    /** 日间 / 夜间各自的文件（固定文件名，选新图覆盖旧的）。 */
    fun file(night: Boolean): File = File(dir, if (night) NIGHT_FILE else DAY_FILE)

    fun has(night: Boolean): Boolean = file(night).exists()

    fun clear(night: Boolean) {
        runCatching { file(night).delete() }
            .onFailure { Logx.w(LogTags.CLUSTER, "删除仪表遮罩 PNG 失败", it) }
    }

    fun clearAll() {
        clear(false)
        clear(true)
    }

    /**
     * 当前该用哪张图：优先本模式那张，没选就退回另一张
     * （只选了一张时，夜里也能有遮罩，不会突然消失）。
     */
    fun activeFile(night: Boolean): File? {
        val own = file(night)
        if (own.exists()) return own
        val other = file(!night)
        return other.takeIf { it.exists() }
    }

    /** 状态键：文件换了 / 被覆盖更新了，都要重新贴图。 */
    fun keyOf(f: File): String = "${f.name}:${f.lastModified()}:${f.length()}"

    /** 选中的那张图对应的状态键；两张都没选返回空串。 */
    fun key(night: Boolean): String = activeFile(night)?.let { keyOf(it) }.orEmpty()

    /** 从 URI 读显示名（用于设置页回显「已选：xxx.png」）。 */
    fun displayName(uri: Uri): String = runCatching {
        app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()?.takeIf { it.isNotBlank() }
        ?: uri.lastPathSegment?.takeIf { it.isNotBlank() }
        ?: file(false).name

    /**
     * 把用户选的 PNG 原样拷进私有目录。**在后台线程调用**。
     */
    fun save(uri: Uri, night: Boolean): SaveResult {
        val target = file(night)
        val tmp = File(dir, if (night) "$NIGHT_FILE.tmp" else "$DAY_FILE.tmp")
        val copied = runCatching {
            val resolver = app.contentResolver
            val input = resolver.openInputStream(uri)
                ?: return SaveResult.Failed("打不开这张 PNG")
            input.use { src ->
                tmp.outputStream().use { dst ->
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = src.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_BYTES) return SaveResult.TooBig(total)
                        dst.write(buf, 0, n)
                    }
                }
            }
            // 落盘前确认它真是一张图（车机文件管理器可能把任意文件当图片给出来）
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(tmp.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                return SaveResult.Failed("这张 PNG 解不出来")
            }
            if (target.exists() && !target.delete()) {
                return SaveResult.Failed("旧遮罩图删不掉")
            }
            if (!tmp.renameTo(target)) return SaveResult.Failed("写不进 App 存储")
            true
        }.getOrElse {
            Logx.w(LogTags.CLUSTER, "仪表遮罩 PNG 保存失败", it)
            runCatching { tmp.delete() }
            return SaveResult.Failed("写盘失败：${it.message ?: "未知错误"}")
        }
        if (!copied) return SaveResult.Failed("写盘失败")

        Logx.event(
            LogTags.CLUSTER, "已保存仪表遮罩 PNG",
            "night" to night, "size" to target.length(),
        )
        return SaveResult.Ok(target.name)
    }

    /** 解码成可贴的位图（按 720 采样，保留透明通道）。 */
    fun decode(f: File): Bitmap? {
        if (!f.exists()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth / sample, bounds.outHeight / sample) / 2 >= MAX_EDGE) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return runCatching { BitmapFactory.decodeFile(f.absolutePath, opts) }
            .onFailure { Logx.w(LogTags.CLUSTER, "仪表遮罩 PNG 解码失败", it) }
            .getOrNull()
    }

    companion object {
        private const val DIR = "instrument_mask"
        private const val DAY_FILE = "day.png"
        private const val NIGHT_FILE = "night.png"

        /** 单张 PNG 上限（原始字节）。 */
        const val MAX_BYTES = 8L * 1024 * 1024

        /** 解码长边上限，和遮罩窗口 720 对齐。 */
        private const val MAX_EDGE = 720
    }
}
