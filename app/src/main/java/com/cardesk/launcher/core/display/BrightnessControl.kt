package com.cardesk.launcher.core.display

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx

/**
 * 屏幕亮度控制（快捷面板「屏幕亮度」滑杆）。
 *
 * ## 2.0.79：回归最朴素的安卓亮度接口
 *
 * 读 `Settings.System.SCREEN_BRIGHTNESS`（0…255），写同一个键，写完当场回读校验。
 * 之前那套 appops 授权 / shell 兜底 / 自动亮度模式开关 / 4 秒静默窗全部撤掉 ——
 * 那些旁路把一次「拖亮度」变成了异步链路，滑块动不动被旧值拽回去，越修越不对。
 *
 * - 有 `WRITE_SETTINGS`（车机 system 版 / 用户授权后）：`putInt` 一次到位；
 * - 没有权限：`putInt` 抛 `SecurityException` → [writeFailed] = true，滑杆画只读 + `›`；
 *   用户点一下（或授权回来）[resetWriteFailed] 就能继续拖。
 */
class BrightnessControl(context: Context) {

    enum class Capability {
        /** 能读能写。 */
        OK,

        /** 读得到但没写权限：只读 + 跳系统设置。 */
        READONLY,

        /** 读都读不到。 */
        MISSING,
    }

    private val app: Context = context.applicationContext
    private val cr get() = app.contentResolver

    /** 上一次写入是否确实没生效（没权限 / 写完回读对不上）。 */
    @Volatile
    var writeFailed: Boolean = false
        private set

    /** 读失败的具体原因（诊断用）。 */
    @Volatile
    var readError: String? = null
        private set

    /** 读到亮度时它在哪个设置域（写回同一个域）。 */
    @Volatile
    private var lastSource: String = "system"

    /** 清掉「写失败」标记，让滑杆重新可拖。 */
    fun resetWriteFailed() {
        writeFailed = false
    }

    /** 当前亮度原始值（0…255）；读不到返回 null。 */
    fun raw(): Int? {
        for (scope in SCOPE_ORDER) {
            val v = readScope(scope) ?: continue
            lastSource = scope
            readError = null
            return v
        }
        readError = "system/secure/global 都没有 screen_brightness"
        return null
    }

    private fun readScope(scope: String): Int? {
        val text = runCatching {
            when (scope) {
                "secure" -> Settings.Secure.getString(cr, "screen_brightness")
                "global" -> Settings.Global.getString(cr, "screen_brightness")
                else -> Settings.System.getString(cr, Settings.System.SCREEN_BRIGHTNESS)
                    ?: Settings.System.getString(cr, "screen_brightness_float")
            }
        }.getOrNull() ?: return null
        val t = text.trim()
        val f = t.toFloatOrNull() ?: return null
        // 带小数点的才当 0…1 的比例（"1" 是原始单位 1，不是 100%）。
        return if (t.contains('.') && f <= 1f) {
            (f * RAW_MAX).toInt().coerceIn(0, RAW_MAX)
        } else {
            f.toInt().coerceIn(0, RAW_MAX)
        }
    }

    /** 当前亮度百分比（1…100）；读不到返回 null。 */
    fun percent(): Int? = raw()?.let { rawToPercent(it) }

    /** `WRITE_SETTINGS` 有没有真的给到本 App。 */
    fun canWriteDirect(): Boolean = runCatching { Settings.System.canWrite(app) }.getOrDefault(false)

    fun capability(): Capability = when {
        raw() == null -> Capability.MISSING
        canWriteDirect() && !writeFailed -> Capability.OK
        else -> Capability.READONLY
    }

    /**
     * 按百分比设置亮度（1…100）。写完立刻回读校验。
     *
     * @return 是否确实生效。false 时 [writeFailed] 置位，滑杆转只读。
     */
    fun setPercent(percent: Int): Boolean {
        val target = percentToRaw(percent)
        val before = raw()
        if (before == target) {
            writeFailed = false
            return true
        }
        val wrote = putRaw(target)
        val ok = wrote && matches(target)
        writeFailed = !ok
        if (ok) {
            Logx.event(LogTags.QUICK_PANEL, "亮度已写入", "target" to target, "before" to (before ?: -1))
        } else {
            Logx.w(
                LogTags.QUICK_PANEL, "亮度写入失败",
                "target" to target, "before" to (before ?: -1),
                "wrote" to wrote, "canWrite" to canWriteDirect(),
                "after" to (raw() ?: -1),
            )
        }
        return ok
    }

    private fun putRaw(target: Int): Boolean {
        val ok = runCatching {
            when (lastSource) {
                "secure" -> Settings.Secure.putInt(cr, "screen_brightness", target)
                "global" -> Settings.Global.putInt(cr, "screen_brightness", target)
                else -> Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, target)
            }
        }.onFailure {
            Logx.w(LogTags.QUICK_PANEL, "写屏幕亮度失败", it, "source" to lastSource)
        }.isSuccess
        if (ok || lastSource == "system") return ok
        // 读到的域写不进去就退回标准 system 域试一次。
        return runCatching {
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, target)
        }.isSuccess
    }

    private fun matches(target: Int): Boolean {
        val after = raw() ?: return false
        return kotlin.math.abs(after - target) <= 1
    }

    /** 打开系统的「修改系统设置」授权页。 */
    fun requestWritePermission(context: Context): Boolean = runCatching {
        context.startActivity(
            Intent(
                Settings.ACTION_MANAGE_WRITE_SETTINGS,
                Uri.parse("package:" + context.packageName),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        true
    }.getOrElse { e ->
        Logx.w(LogTags.QUICK_PANEL, "打开写设置授权页失败", e)
        false
    }

    /** 兼容旧调用：写入现在是同步直连，没有静默窗。 */
    fun inQuietWindow(now: Long = SystemClock.elapsedRealtime()): Boolean = false

    companion object {
        const val QUIET_MS = 0L

        /** 滑杆下限 1%：0 会让屏黑掉，用户找不到面板。 */
        const val MIN_PERCENT = 1
        const val MAX_PERCENT = 100

        /** 原始值范围。 */
        private const val RAW_MAX = 255

        /** 读亮度的设置域顺序。 */
        private val SCOPE_ORDER = arrayOf("system", "secure", "global")

        fun rawToPercent(raw: Int): Int {
            val clamped = raw.coerceIn(1, RAW_MAX)
            return ((clamped * 100 + RAW_MAX / 2) / RAW_MAX).coerceIn(MIN_PERCENT, MAX_PERCENT)
        }

        fun percentToRaw(percent: Int): Int {
            val p = percent.coerceIn(MIN_PERCENT, MAX_PERCENT)
            // 1% 至少给 3（部分车机 1…2 会被当成熄屏过渡档）。
            return ((p * RAW_MAX + 50) / 100).coerceAtLeast(3).coerceAtMost(RAW_MAX)
        }
    }
}
