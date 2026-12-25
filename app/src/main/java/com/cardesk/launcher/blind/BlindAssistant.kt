package com.cardesk.launcher.blind

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.os.Build
import com.cardesk.launcher.core.update.AppUpdate
import java.io.File

/**
 * 《乐盯补盲助手》的**直接复用**接入层（设置页「盲区补盲」用）。
 *
 * 车友公开分享、已在实车实测好用，所以桌面不再重写一份取流/解码/渲染，
 * 只做三件事：
 * 1. **随包附带 APK**（`assets/blind/leding.apk`，`0.84-MOD92`），没装时一键安装/更新；
 * 2. **一键打开**对方主界面（`com.leaplay.blindassistant/.MainActivity`，对方只有
 *    launcher 入口，没有可供外部控制的批量 Intent）；
 * 3. **展示本机取流方案**（[BlindSourcePlan]）与安装状态，方便排障时一眼看清
 *    当前车机走的是环影只读缓冲还是原厂推流旁路。
 *
 * 这里的 Android 调用全部包了 `runCatching`：设置页在 Robolectric / 无该应用的
 * 环境下构建时不能因为查不到包而崩页。
 */
object BlindAssistant {

    /** 乐盯补盲助手包名。 */
    const val PACKAGE = "com.leaplay.blindassistant"

    /** 唯一入口 Activity（Manifest 里只有 launcher，没有外部控制入口）。 */
    const val MAIN_ACTIVITY = "com.leaplay.blindassistant.MainActivity"

    /** 随桌面打包的 APK 路径（`app/src/main/assets/` 下）。 */
    const val ASSET_PATH = "blind/leding.apk"

    /** 解包到缓存目录后的文件名（系统安装器回退路径要求是 `.apk`）。 */
    const val CACHE_FILE = "leding-blind-assistant.apk"

    /** 内置 APK 的来源说明（设置页展示）。 */
    const val BUNDLED_LABEL = "0.84-MOD92（车友分享 12.08 版）"

    /** 安装状态。 */
    data class Status(
        val installed: Boolean,
        val versionName: String,
        val versionCode: Long,
    ) {
        /** 设置页「安装状态」一行的取值。 */
        val summary: String
            get() = when {
                !installed -> "未安装"
                versionName.isNotEmpty() -> "已安装 · $versionName"
                else -> "已安装"
            }
    }

    /** 读取乐盯补盲助手的安装状态；未安装或查询失败都按「未安装」处理。 */
    @Suppress("DEPRECATION")
    fun status(context: Context): Status {
        val info: PackageInfo? = runCatching {
            context.packageManager.getPackageInfo(PACKAGE, 0)
        }.getOrNull() ?: return Status(false, "", 0L)
        val code = runCatching {
            if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        }.getOrDefault(0L)
        return Status(true, info.versionName.orEmpty(), code)
    }

    /** 随包是否带了乐盯安装包。 */
    fun hasBundledApk(context: Context): Boolean =
        runCatching { context.assets.open(ASSET_PATH).use { true } }.getOrDefault(false)

    /**
     * 构造启动乐盯的 Intent。
     *
     * 优先用 `getLaunchIntentForPackage`（对方以后改入口名也能找到）；查不到时
     * 退到显式 `ComponentName(PACKAGE, MAIN_ACTIVITY)`。未安装时仍然返回显式
     * Intent（由调用方决定是否提示先安装）。
     */
    fun launchIntent(context: Context): Intent {
        val launch = runCatching {
            context.packageManager.getLaunchIntentForPackage(PACKAGE)
        }.getOrNull()
        val intent = launch ?: Intent().setComponent(ComponentName(PACKAGE, MAIN_ACTIVITY))
        return intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /** 打开乐盯补盲助手主界面。 */
    fun open(context: Context): Boolean =
        runCatching { context.startActivity(launchIntent(context)) }.isSuccess

    /** 把内置 APK 解到缓存目录（同名覆盖）；失败返回 `null`。 */
    fun extractBundledApk(context: Context): File? = runCatching {
        val out = File(context.cacheDir, CACHE_FILE)
        context.assets.open(ASSET_PATH).use { input ->
            out.outputStream().use { output -> input.copyTo(output) }
        }
        if (out.length() > 0L) out else null
    }.getOrNull()

    /**
     * 安装内置的乐盯 APK。
     *
     * 复用桌面现有安装链路 [AppUpdate.installExternal]：有 `INSTALL_PACKAGES`
     * 时静默装，没有时自动落到系统安装器。**阻塞调用**，设置页放在后台线程执行。
     */
    fun installBundled(context: Context): AppUpdate.InstallResult {
        val apk = extractBundledApk(context) ?: return AppUpdate.InstallResult.Fail("内置安装包缺失")
        return runCatching { AppUpdate.installExternal(context, apk) }
            .getOrElse { AppUpdate.InstallResult.Fail(it.message ?: "安装异常") }
    }

    /** 安装结果 → 设置页提示文案。 */
    fun describeInstallResult(result: AppUpdate.InstallResult): String = when (result) {
        is AppUpdate.InstallResult.Silent -> "已静默安装，返回后点「打开乐盯补盲助手」"
        is AppUpdate.InstallResult.Installer -> "已拉起系统安装器，请在弹窗里确认安装"
        is AppUpdate.InstallResult.Fail -> "安装失败：${result.reason}"
    }
}
