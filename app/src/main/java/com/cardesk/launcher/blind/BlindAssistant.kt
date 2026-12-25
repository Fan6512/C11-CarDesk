package com.cardesk.launcher.blind

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import com.cardesk.launcher.core.SystemOps
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.core.update.AppUpdate
import com.cardesk.launcher.vehicle.leap.LeapShell
import java.io.File

/**
 * 《乐盯补盲助手》的**直接复用**接入层（设置页「盲区补盲」与首启自动准备共用）。
 *
 * 车友公开分享、已在实车实测好用，所以桌面不再重写一份取流/解码/渲染，
 * 只做四件事：
 * 1. **随包附带 APK**（`assets/blind/leding.apk`，`0.84-MOD92`），首启自动静默安装/更新，
 *    **不弹系统安装器**（走 `PackageInstaller` 或 shell `pm install`，见 [installSilently]）；
 * 2. **代授权**：Android 不能跨包复用权限，桌面用静默 shell 通道替乐盯授予悬浮窗、
 *    写安全设置、无障碍、VPN、车控等权限（[grantPermissions]，脚本见 [BlindAssistantPolicy]）；
 * 3. **一键打开**对方主界面（`com.leaplay.blindassistant/.MainActivity`，对方只有
 *    launcher 入口，没有可供外部控制的批量 Intent）；
 * 4. **展示本机取流方案**（[BlindSourcePlan]）与安装/授权状态。
 *
 * 这里的 Android 调用全部包了 `runCatching`：设置页在 Robolectric / 无该应用的
 * 环境下构建时不能因为查不到包而崩页。
 */
object BlindAssistant {

    /** 乐盯补盲助手包名。 */
    const val PACKAGE = BlindAssistantPolicy.PACKAGE

    /** 唯一入口 Activity（Manifest 里只有 launcher，没有外部控制入口）。 */
    const val MAIN_ACTIVITY = BlindAssistantPolicy.MAIN_ACTIVITY

    /** 随桌面打包的 APK 路径（`app/src/main/assets/` 下）。 */
    const val ASSET_PATH = "blind/leding.apk"

    /** 解包到缓存目录后的文件名（系统安装器回退路径要求是 `.apk`）。 */
    const val CACHE_FILE = "leding-blind-assistant.apk"

    /** 内置 APK 的来源说明（设置页展示）。 */
    const val BUNDLED_LABEL = "0.84-MOD92（车友分享 12.08 版）"

    /** 自动准备（静默安装 / 代授权）只尝试一次/内置版本，记录用 SharedPreferences。 */
    private const val SP_NAME = "blind_assistant_provision"
    private const val KEY_INSTALL_TRIED = "auto_install_tried_version"
    private const val KEY_GRANT_DONE = "auto_grant_done_version"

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

    /** 代授权结果。 */
    data class GrantResult(val ok: Boolean, val message: String)

    /** 读取乐盯补盲助手的安装状态；未安装或查询失败都按「未安装」处理。 */
    @Suppress("DEPRECATION")
    fun status(context: Context): Status {
        val info = runCatching {
            context.packageManager.getPackageInfo(PACKAGE, 0)
        }.getOrNull() ?: return Status(false, "", 0L)
        val code = if (Build.VERSION.SDK_INT >= 28) {
            info.longVersionCode
        } else {
            info.versionCode.toLong()
        }
        return Status(true, info.versionName.orEmpty(), code)
    }

    /** 随包是否带了乐盯安装包。 */
    fun hasBundledApk(context: Context): Boolean =
        runCatching { context.assets.open(ASSET_PATH).use { true } }.getOrDefault(false)

    /**
     * 当前运行的是否是 **dex 融合包**（乐盯的类已作为 classesN.dex 打进本 APK）。
     *
     * 判定方式：本应用的 ClassLoader 能否找到乐盯入口类
     * （`com.leaplay.blindassistant.MainActivity`，融合脚本注入；普通包没有）。
     */
    fun isFused(context: Context): Boolean = runCatching {
        Class.forName(MAIN_ACTIVITY, false, BlindAssistant::class.java.classLoader) != null
    }.getOrDefault(false)

    /** dex 融合包里的乐盯入口 Intent：组件属于桌面自身包名，类名保持乐盯原类名。 */
    fun fusedLaunchIntent(context: Context): Intent =
        Intent().setClassName(context.packageName, MAIN_ACTIVITY)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /**
     * 构造启动乐盯的 Intent。
     *
     * 优先用 `getLaunchIntentForPackage`（对方以后改入口名也能找到）；查不到时
     * 退到显式 `ComponentName(PACKAGE, MAIN_ACTIVITY)`。未安装时仍然返回显式
     * Intent（由调用方决定是否提示先安装）。
     */
    fun launchIntent(context: Context): Intent {
        if (isFused(context)) return fusedLaunchIntent(context)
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
     * **只走静默安装**（不弹系统安装器）：成功返回 `null`，失败返回中文原因。
     *
     * 顺序：
     * 1. `PackageInstaller`（[SystemOps.installApk]）：仅 system 变体 / 平台签名持有
     *    `INSTALL_PACKAGES` 时可用，异步提交；
     * 2. shell 通道（[LeapShell]：已连 ADB 或车友权限底座 `/api/exec`）：
     *    `pm install -r <apk>`，先试应用私有缓存路径（底座 uid=0 可读），
     *    再退到外部文件目录（直连 ADB uid=2000 可读）。
     *
     * **阻塞调用**，必须在后台线程执行。
     */
    fun installSilently(context: Context): String? {
        val app = context.applicationContext
        val apk = extractBundledApk(app) ?: return "内置安装包缺失"
        // 1) PackageInstaller 静默提交
        if (runCatching { SystemOps.installApk(app, apk) }.getOrDefault(false)) {
            Logx.i(LogTags.CAM360, "盲区补盲：已提交静默安装（PackageInstaller）", "path" to apk.absolutePath)
            return null
        }
        // 2) shell pm install -r
        if (!shellAvailable()) {
            return "静默通道不可用（无 INSTALL_PACKAGES，且未连 ADB / 权限底座离线）"
        }
        val paths = ArrayList<String>()
        paths.add(apk.absolutePath)
        val extPath = runCatching {
            val dir = app.getExternalFilesDir(null) ?: return@runCatching null
            val f = File(dir, CACHE_FILE)
            apk.inputStream().use { input -> f.outputStream().use { output -> input.copyTo(output) } }
            if (f.length() > 0L) f.absolutePath else null
        }.getOrNull()
        if (extPath != null) paths.add(extPath)

        var lastOut = ""
        for (path in paths) {
            val out = runCatching { LeapShell.run("pm install -r '$path'", 60_000) }.getOrDefault("")
            lastOut = out
            if (out.contains("Success")) {
                Logx.i(LogTags.CAM360, "盲区补盲：shell 静默安装成功", "path" to path)
                return null
            }
            Logx.w(LogTags.CAM360, "盲区补盲：shell 静默安装失败", "path" to path, "out" to out.takeLast(120))
        }
        val tail = lastOut.replace('\n', ' ').trim().takeLast(80)
        return "静默安装失败" + if (tail.isNotEmpty()) "：$tail" else ""
    }

    /**
     * 安装内置的乐盯 APK（设置页手动「安装 / 更新」用）。
     *
     * 先静默（[installSilently]），静默全部失败才回退 [AppUpdate.installExternal]
     * 拉系统安装器。**阻塞调用**，设置页放在后台线程执行。
     */
    fun installBundled(context: Context): AppUpdate.InstallResult {
        val apk = extractBundledApk(context) ?: return AppUpdate.InstallResult.Fail("内置安装包缺失")
        val silentErr = installSilently(context)
        if (silentErr == null) return AppUpdate.InstallResult.Silent
        Logx.w(LogTags.CAM360, "盲区补盲：静默安装不可用，回退系统安装器", "reason" to silentErr)
        return runCatching { AppUpdate.installExternal(context, apk) }
            .getOrElse { AppUpdate.InstallResult.Fail(it.message ?: "安装异常") }
    }

    /**
     * **代授权**：用桌面静默 shell 通道替乐盯一次授齐所需权限（[BlindAssistantPolicy.buildGrantScript]）。
     *
     * 阻塞调用（走底座命令泵时可能要 15~25 秒），必须在后台线程执行。
     */
    fun grantPermissions(context: Context): GrantResult {
        val app = context.applicationContext
        if (!shellAvailable()) {
            return GrantResult(false, "静默通道不可用（未连 ADB 且权限底座离线），可在乐盯内按提示手动授权")
        }
        val fused = isFused(app)
        // dex 融合版：乐盯代码已在本 APK 内，权限直接授给桌面自身（组件也归桌面包名）
        val target = BlindAssistantPolicy.grantTarget(app.packageName, fused)
        val a11y = BlindAssistantPolicy.a11yComponent(target)
        val script = BlindAssistantPolicy.buildGrantScript(target, a11y)
        val out = runCatching { LeapShell.run(script, 30_000) }.getOrDefault("")
        val ok = BlindAssistantPolicy.isScriptDone(out)
        Logx.i(LogTags.CAM360, "盲区补盲：代授权乐盯", "ok" to ok, "fused" to fused, "target" to target, "out" to out.takeLast(120))
        val tail = out.replace('\n', ' ').trim().takeLast(80)
        return GrantResult(
            ok,
            if (ok) {
                if (fused) "已为本应用（内置乐盯模块）授予：悬浮窗 / 写安全设置 / 无障碍 / VPN / 车控"
                else "已代授：悬浮窗 / 写安全设置 / 无障碍 / VPN / 车控"
            } else {
                "授权脚本未跑完" + if (tail.isNotEmpty()) "：$tail" else ""
            },
        )
    }

    /**
     * 首启自动准备（后台线程调用）：没装或版本旧时**静默安装**，装好后**自动代授权**。
     *
     * 每个内置版本只自动尝试一次（SharedPreferences 记 `auto_install_tried_version` /
     * `auto_grant_done_version`）：用户若主动卸载乐盯，不会每次开机又给他装回来；
     * 想重装可在设置页「盲区补盲」手动点「安装 / 更新」。
     *
     * **时序约定（普通 debug 包）**：静默安装/代授权都依赖 shell 通道（权限底座或无线 ADB），
     * 而桌面自己的权限面板可能晚于本方法才把 ADB 打通。因此：
     * - 只有**真正成功**才记 `auto_install_tried_version` / `auto_grant_done_version`；
     * - 因「静默通道不可用」失败的**不记**，等权限面板完成或下次启动再补跑（见 [ensureProvisionedAsync]）。
     *
     * @return 一句话结果（空串 = 无需处理），供调用方写日志
     */
    fun ensureProvisioned(context: Context): String {
        val app = context.applicationContext
        val sp = runCatching { app.getSharedPreferences(SP_NAME, Context.MODE_PRIVATE) }.getOrNull()
        val notes = ArrayList<String>()
        // dex 融合包：不需要安装任何东西，只在有 shell 通道时给本应用补授一次权限
        if (isFused(app)) {
            val granted = sp?.getLong(KEY_GRANT_DONE, 0L) ?: 0L
            if (granted < BlindAssistantPolicy.BUNDLED_VERSION_CODE && shellAvailable()) {
                val r = grantPermissions(app)
                if (r.ok) {
                    sp?.edit()?.putLong(KEY_GRANT_DONE, BlindAssistantPolicy.BUNDLED_VERSION_CODE)?.apply()
                    notes.add("已自动授予内置乐盯模块所需权限")
                } else {
                    notes.add("自动授予内置乐盯模块权限未完成：${r.message}")
                }
            }
            return notes.joinToString("；")
        }
        val status = status(app)
        if (BlindAssistantPolicy.needsInstall(status.installed, status.versionCode)) {
            val tried = sp?.getLong(KEY_INSTALL_TRIED, 0L) ?: 0L
            if (tried < BlindAssistantPolicy.BUNDLED_VERSION_CODE && hasBundledApk(app)) {
                val err = installSilently(app)
                if (err == null) {
                    sp?.edit()?.putLong(KEY_INSTALL_TRIED, BlindAssistantPolicy.BUNDLED_VERSION_CODE)?.apply()
                    notes.add("已自动静默安装乐盯 ${BlindAssistantPolicy.BUNDLED_VERSION_NAME}")
                } else if (!err.contains("静默通道不可用")) {
                    // 明确失败（如 pm install Failure）才记已尝试，避免每次开机都等一轮命令泵
                    sp?.edit()?.putLong(KEY_INSTALL_TRIED, BlindAssistantPolicy.BUNDLED_VERSION_CODE)?.apply()
                    notes.add("自动静默安装未成功：$err")
                } else {
                    // 通道还没就绪：不记标记，等权限面板打通 ADB 后再补跑
                    notes.add("等待静默通道就绪后再自动安装")
                }
                Logx.i(
                    LogTags.CAM360,
                    "盲区补盲：首启自动安装",
                    "ok" to (err == null),
                    "detail" to (err ?: "ok"),
                )
            }
        }
        val after = status(app)
        if (after.installed) {
            val granted = sp?.getLong(KEY_GRANT_DONE, 0L) ?: 0L
            if (granted < BlindAssistantPolicy.BUNDLED_VERSION_CODE && shellAvailable()) {
                val r = grantPermissions(app)
                if (r.ok) {
                    sp?.edit()?.putLong(KEY_GRANT_DONE, BlindAssistantPolicy.BUNDLED_VERSION_CODE)?.apply()
                    notes.add("已自动代授乐盯所需权限")
                } else {
                    notes.add("自动代授权未完成：${r.message}")
                }
            }
        }
        return notes.joinToString("；")
    }

    @Volatile
    private var provisioning = false

    /**
     * 后台触发一次 [ensureProvisioned]（已有一个在跑时直接跳过，避免命令泵排队）。
     *
     * 调用点：启动权限自查末尾、桌面权限面板一键授权完成后、打开「盲区补盲」页时。
     */
    fun ensureProvisionedAsync(context: Context, reason: String) {
        if (provisioning) return
        provisioning = true
        val app = context.applicationContext
        Thread({
            try {
                val note = runCatching { ensureProvisioned(app) }.getOrElse { "异常：${it.message}" }
                if (note.isNotEmpty()) {
                    Logx.i(LogTags.CAM360, "盲区补盲自动准备完成", "reason" to reason, "detail" to note)
                }
            } finally {
                provisioning = false
            }
        }, "blind-provision").apply { isDaemon = true }.start()
    }

    /** shell 通道是否可用（全部包 runCatching：Robolectric / 异常环境不能把准备线程打崩）。 */
    private fun shellAvailable(): Boolean =
        runCatching { LeapShell.available() }.getOrDefault(false)

    /** 安装结果 → 设置页提示文案。 */
    fun describeInstallResult(result: AppUpdate.InstallResult): String = when (result) {
        is AppUpdate.InstallResult.Silent -> "已静默安装（无弹窗），稍候点「打开乐盯补盲助手」"
        is AppUpdate.InstallResult.Installer -> "静默安装不可用，已拉起系统安装器，请在弹窗里确认"
        is AppUpdate.InstallResult.Fail -> "安装失败：${result.reason}"
    }
}
