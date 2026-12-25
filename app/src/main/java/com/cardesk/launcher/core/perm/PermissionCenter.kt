package com.cardesk.launcher.core.perm

import android.app.AppOpsManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.Settings
import com.cardesk.launcher.core.Permissions
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.a11y.LeapA11y
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.core.media.NotificationAccess
import com.cardesk.launcher.vehicle.leap.LeapIo
import com.cardesk.launcher.vehicle.leap.LeapLink
import com.cardesk.launcher.vehicle.leap.LeapShell
import com.cardesk.launcher.vehicle.leap.PermGrant
import com.cardesk.launcher.vehicle.leap.PrivilegeBridge

/**
 * 统一权限探针与授予中心。
 *
 * ## 核心原则
 * 1. **两层都要看**：`permission grant`（`checkSelfPermission`）+ `AppOps mode`。
 *    上游 `Permissions.kt` 自己在注释里写了定位 `pm grant` 后 AppOps 仍 `MODE_IGNORED` 导致 19 分钟无 fix，
 *    但 `hasLocationPermission` 又只查了第一层；录音 `hasRecordAudioAppOp` 甚至写成了 OR。这里统一严格判定。
 * 2. **`MODE_ERRORED` 不等于没权限**：App 没有 `GET_APP_OPS_STATS` 时 `unsafeCheckOpNoThrow` 会返回
 *    `MODE_ERRORED(2)`（上游 `appOpsModeName` 注释已指出）。因此只有明确的 `MODE_IGNORED(1)` 才判「AppOps 拦截」，
 *    读不到（ERRORED / 异常 / null）时退回 permission grant 结果，避免制造永远授不掉的假阴性。
 * 3. [PermGrant.secureGranted] 只读检查可能假阴性，未确认项仅供手动复核。
 * 4. **本类绝不主动弹 USB 调试框**：`grantViaShellBlocking` 只借用**已经连上**的 `LeapLink` 或底座 `/api/exec`。
 *    无线 ADB 开启与有边界的一次性「允许 USB 调试」授权框由 [AutoAdbPermissioner] 统一编排（用户已确认允许该框按边界弹出）。
 *
 * 注意：[checkAll]、[tryPrivilegedSelfGrant]、[grantViaShellBlocking] 含跨进程 IPC / 文件写探针，**必须在后台线程调用**。
 */
object PermissionCenter {

    /** 启动时自动检查并在缺必需权限时弹面板的开关（默认开）。 */
    const val AUTO_CHECK_FLAG = "perm_auto_check_enabled"

    @Volatile
    var lastSnapshot: List<PermItemStatus> = emptyList()
        private set

    @Volatile
    var lastCheckedAtMs: Long = 0L
        private set

    /** 可注入的 shell 执行器，便于在 JVM 测试中替换掉真实 `LeapShell`。 */
    fun interface ShellExecutor {
        fun run(script: String, timeoutMs: Long): String
    }

    data class ShellGrantOutcome(
        /** 授权后重新实测的完整状态列表。 */
        val statuses: List<PermItemStatus>,
        /** 是否实际调用了 shell 脚本通道。 */
        val shellTried: Boolean,
        /** 给人看的一句话结果说明。 */
        val message: String,
    )

    fun isAutoCheckEnabled(context: Context): Boolean =
        runCatching { Prefs(context.applicationContext).flag(AUTO_CHECK_FLAG, true) }.getOrDefault(true)

    fun setAutoCheckEnabled(context: Context, enabled: Boolean) {
        runCatching { Prefs(context.applicationContext).setFlag(AUTO_CHECK_FLAG, enabled) }
    }

    // ------------------------------------------------------------------ 探针

    /** 全量自查（后台线程执行）。 */
    fun checkAll(context: Context, freshProbe: Boolean = false): List<PermItemStatus> {
        val app = context.applicationContext
        if (freshProbe) PermGrant.invalidateProbe()
        val out = PermCatalog.ALL.map { checkOne(app, it.id) }
        lastSnapshot = out
        lastCheckedAtMs = System.currentTimeMillis()
        Logx.i(
            LogTags.SETTING,
            "权限自查完成",
            "summary" to PermCatalog.summary(out),
            "missing" to PermCatalog.missingTitles(out).joinToString("/"),
        )
        return out
    }

    /** Strict read-only subset for the local diagnostics page. No grant, probe, logging or prompt.
     * Some firmware yields false-negative secure permission reads, so false remains unconfirmed. */
    fun localCapabilityStatus(context: Context, id: PermId): Boolean? = runCatching {
        val app = context.applicationContext
        when (id) {
            PermId.SECURE_SETTINGS -> PermGrant.secureGranted(app).takeIf { it }
            PermId.OVERLAY -> Settings.canDrawOverlays(app)
            PermId.ACCESSIBILITY -> LeapA11y.enabledReadOnlyStatus(app)
            else -> null
        }
    }.getOrNull()

    /** 单查一项（供面板局部刷新或测试使用，后台线程调用）。 */
    fun checkOne(context: Context, id: PermId): PermItemStatus {
        val app = context.applicationContext
        return when (id) {
            PermId.SECURE_SETTINGS -> {
                val ok = PermGrant.secureGranted(app)
                PermItemStatus(
                    id, ok,
                    if (ok) "系统报告权限已授予（只读自查）" else "只读检查无法确认，请手动复核",
                    unconfirmed = !ok,
                )
            }
            PermId.READ_LOGS -> {
                val g = permGranted(app, "android.permission.READ_LOGS")
                val mode = opMode(app, "android:read_logs")
                val blocked = mode == AppOpsManager.MODE_IGNORED
                PermItemStatus(
                    id,
                    granted = g && !blocked,
                    detail = grantDetail("READ_LOGS", g, mode, blocked),
                )
            }
            PermId.STORAGE -> {
                val g = permGranted(app, "android.permission.READ_EXTERNAL_STORAGE")
                val mode = opMode(app, "android:read_external_storage")
                val blocked = mode == AppOpsManager.MODE_IGNORED
                PermItemStatus(
                    id,
                    granted = g && !blocked,
                    detail = grantDetail("存储权限", g, mode, blocked),
                )
            }
            PermId.OVERLAY -> {
                val ok = localCapabilityStatus(app, id) == true
                PermItemStatus(id, ok, if (ok) "系统悬浮窗开关已开启" else "系统悬浮窗开关未开启（内嵌地图本身不依赖悬浮窗，悬浮卡片/副屏浮层需要）")
            }
            PermId.WRITE_SETTINGS -> {
                val ok = runCatching { Settings.System.canWrite(app) }.getOrDefault(false)
                PermItemStatus(id, ok, if (ok) "修改系统设置已开启，亮度可直连写入" else "未开启（开启后亮度滑杆无需每次等 shell）")
            }
            PermId.NOTIFICATION -> {
                val ok = runCatching { NotificationAccess.isGranted(app) }.getOrDefault(false)
                val detail = when {
                    NotificationAccess.grantedByWhitelist(app).isNotEmpty() -> "系统白名单已包含桌面监听组件"
                    NotificationAccess.listenerConnected -> "通知监听服务已被系统绑定"
                    else -> "系统通知白名单中未找到本桌面"
                }
                PermItemStatus(id, ok, detail)
            }
            PermId.LOCATION -> checkLocation(app, id)
            PermId.ACCESSIBILITY -> {
                val ok = localCapabilityStatus(app, id) == true
                PermItemStatus(id, ok, if (ok) "无障碍服务已在系统启用列表中" else "无障碍服务未启用")
            }
            PermId.RECORD_AUDIO -> {
                val g = permGranted(app, "android.permission.RECORD_AUDIO")
                val mode = opMode(app, "android:record_audio")
                val ignored = mode == AppOpsManager.MODE_IGNORED
                PermItemStatus(
                    id,
                    granted = g && !ignored,
                    detail = grantDetail("录音权限", g, mode, ignored),
                )
            }
        }
    }

    private fun checkLocation(app: Context, id: PermId): PermItemStatus {
        val gFine = permGranted(app, "android.permission.ACCESS_FINE_LOCATION")
        val gCoarse = permGranted(app, "android.permission.ACCESS_COARSE_LOCATION")
        val mFine = opMode(app, "android:fine_location")
        val mCoarse = opMode(app, "android:coarse_location")
        val grantOk = gFine || gCoarse

        // 两层判定：
        // - 两个 AppOps 都读不到（ERRORED/null）→ 退回 grant 层；
        // - 只要已授予的权限对应 AppOps 是 MODE_ALLOWED 就放行；
        // - MODE_IGNORED 明确拒绝；MODE_FOREGROUND 在后台取不到 fix（作者实测），判未完全放行。
        val appOpsOk = when {
            mFine == null && mCoarse == null -> true
            mFine == AppOpsManager.MODE_ALLOWED -> true
            mCoarse == AppOpsManager.MODE_ALLOWED && mFine != AppOpsManager.MODE_IGNORED -> true
            else -> false
        }
        val masterEnabled = runCatching {
            val lm = app.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            lm?.isLocationEnabled ?: true
        }.getOrDefault(true)
        val opDesc = "fine=${modeText(mFine)} coarse=${modeText(mCoarse)}"
        val detail = when {
            !grantOk -> "系统定位权限未授予"
            !appOpsOk -> "checkSelfPermission 已授予，但 AppOps 未完全放行（$opDesc）"
            !masterEnabled -> "权限已放行；注意系统「定位总开关」当前关闭"
            else -> "权限与 AppOps 均已放行（$opDesc）"
        }
        return PermItemStatus(id, granted = grantOk && appOpsOk, detail = detail)
    }

    private fun grantDetail(label: String, grant: Boolean, mode: Int?, ignored: Boolean): String {
        val modeStr = if (mode == null) "未知" else modeText(mode)
        return when {
            !grant && ignored -> "$label 未授权，AppOps 也是 ignore"
            !grant -> "$label 未授权（checkSelfPermission = denied）"
            ignored -> "权限已授予，但 AppOps 为 ignore（这是「显示有权限却用不了」的根因）"
            mode == AppOpsManager.MODE_ALLOWED -> "$label：grant 与 AppOps 两层均已放行"
            else -> "$label 已授予（AppOps=$modeStr）"
        }
    }

    private fun permGranted(context: Context, permission: String): Boolean =
        runCatching {
            context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)

    /** 读取 AppOps mode；读不到返回 null（不要把无 GET_APP_OPS_STATS 的 ERRORED 当未授权）。 */
    fun opMode(context: Context, op: String): Int? {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return null
        val uid = Process.myUid()
        val pkg = context.packageName
        if (Build.VERSION.SDK_INT >= 29) {
            val mode = runCatching { appOps.unsafeCheckOpNoThrow(op, uid, pkg) }.getOrNull() ?: return null
            return if (mode == AppOpsManager.MODE_ERRORED) null else mode
        }
        val method = runCatching {
            AppOpsManager::class.java.getMethod(
                "checkOpNoThrow",
                String::class.java,
                Int::class.javaPrimitiveType,
                String::class.java,
            )
        }.getOrNull() ?: return null
        val mode = runCatching { method.invoke(appOps, op, uid, pkg) as? Int }.getOrNull() ?: return null
        return if (mode == AppOpsManager.MODE_ERRORED) null else mode
    }

    private fun modeText(mode: Int?): String = when (mode) {
        null -> "unknown"
        AppOpsManager.MODE_ALLOWED -> "allow"
        AppOpsManager.MODE_IGNORED -> "ignore"
        AppOpsManager.MODE_ERRORED -> "errored"
        AppOpsManager.MODE_DEFAULT -> "default"
        AppOpsManager.MODE_FOREGROUND -> "foreground"
        else -> mode.toString()
    }

    // ------------------------------------------------------------------ 特权自授与 shell 批量授予

    /**
     * 系统特权自授（不弹窗、不需要 ADB）：若本包是平台签名的 system app 且拿到 `SET_APPOP`，
     * 反射 `AppOpsManager.setMode` 直接把定位/录音/悬浮窗/写设置 AppOps 打开；普通应用调用静默失败无副作用。
     */
    fun tryPrivilegedSelfGrant(context: Context) {
        val app = context.applicationContext
        runCatching { Permissions.tryGrantAppOps(app) }
        runCatching { Permissions.tryGrantRecordAudioAppOps(app) }
        val appOps = app.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return
        val m = runCatching {
            AppOpsManager::class.java.getMethod(
                "setMode",
                String::class.java,
                Int::class.javaPrimitiveType,
                String::class.java,
                Int::class.javaPrimitiveType,
            )
        }.getOrNull() ?: return
        val ops = listOf("android:system_alert_window", "android:write_settings", "android:read_logs")
        for (op in ops) {
            runCatching {
                m.invoke(appOps, op, Process.myUid(), app.packageName, AppOpsManager.MODE_ALLOWED)
            }
        }
    }

    /** 当前可用的静默 shell 通道名称（空串 = 无可用静默通道）。 */
    fun shellChannelLabel(): String = when {
        runCatching { LeapLink.connected() }.getOrDefault(false) -> "静默 ADB"
        PrivilegeBridge.online() -> "权限底座 /api/exec"
        else -> ""
    }

    /**
     * 在**后台线程**执行批量静默授权：
     * 1. 先试系统特权 `setMode` 自授；
     * 2. 对仍缺失的项，若 `LeapShell.available()`（已连 ADB 或底座在线）则**拼成一条脚本**一次执行——
     *    走底座命令泵时只等一次泵周期（15~25s），而不是每项各等一次；
     * 3. 清权限缓存并回读实测，绝不只看脚本 echo。
     */
    fun grantViaShellBlocking(
        context: Context,
        ids: Collection<PermId>,
        executor: ShellExecutor? = null,
        onProgress: (String) -> Unit = {},
        channelName: String? = null,
    ): ShellGrantOutcome {
        val app = context.applicationContext
        onProgress("正在尝试系统特权开启 AppOps…")
        runCatching { tryPrivilegedSelfGrant(app) }

        val targets = ids.toSet()
        val afterSelf = checkAll(app, freshProbe = true).filter { it.id in targets }
        val remaining = afterSelf.filter { !it.granted }.map { it.id }
        if (remaining.isEmpty()) {
            val all = checkAll(app)
            return ShellGrantOutcome(all, shellTried = false, message = "所选权限均已具备")
        }

        val directShell = executor ?: if (LeapShell.available()) {
            ShellExecutor { script, timeout -> LeapShell.run(script, timeout) }
        } else null

        if (directShell == null) {
            return ShellGrantOutcome(
                statuses = checkAll(app),
                shellTried = false,
                message = "静默授权通道不可用（未连 ADB 且权限底座不在线）；可改走系统弹窗或设置页手动开启",
            )
        }

        val pkg = app.packageName
        val nl = NotificationAccess.candidateComponents(app)
        val a11yFlat = LeapA11y.component(app).flattenToString()
        val script = PermCatalog.buildShellScript(pkg, remaining, nl, a11yFlat)
        val channel = channelName ?: (if (executor == null) shellChannelLabel().ifEmpty { "shell" } else "shell")
        val slowHint = if (executor == null && channel != "静默 ADB") "（底座命令泵约需 15~25 秒）" else ""
        onProgress("正在通过 $channel 批量授予 ${remaining.size} 项权限$slowHint…")
        Logx.i(LogTags.SETTING, "开始静默批量授权", "ids" to remaining.joinToString(","), "channel" to channel)
        val out = runCatching { directShell.run(script, 30_000L) }.getOrDefault("")

        PermGrant.invalidateProbe()
        // 让车控 IO 把之前记下的「写设置/读日志被拦截」锁清掉，切回直连
        runCatching { LeapIo.refreshChannelLocks() }
        val fresh = checkAll(app, freshProbe = true)
        val pending = remaining.filter { id -> fresh.none { st -> st.id == id && st.granted } }
        val unconfirmed = fresh.filter { it.id in pending && it.unconfirmed }
        val msg = when {
            pending.isEmpty() -> "静默授权完成，所选 ${remaining.size} 项已全部生效"
            unconfirmed.isNotEmpty() -> {
                val titles = pending.map { PermCatalog.spec(it).title }.joinToString("、")
                "已尝试授权，待确认或未生效：$titles。部分系统只读检测无法确认权限。"
            }
            out.lineSequence().none { it.trim() == PermCatalog.SCRIPT_DONE_MARK } ->
                "静默授权执行结果未确认，请查看权限自查或在系统设置中手动授权"
            else -> "静默授权后部分权限未生效，请在权限面板查看各项结果"
        }
        return ShellGrantOutcome(fresh, shellTried = true, message = msg)
    }

    // ------------------------------------------------------------------ 手动兜底：系统弹窗与设置页

    /** 跳某项权限对应的系统设置页。返回是否成功跳出。 */
    fun openSettingsPage(context: Context, id: PermId): Boolean {
        val pkg = context.packageName
        val pkgUri = Uri.parse("package:$pkg")
        return when (PermCatalog.spec(id).settingsKind ?: SettingsKind.APP_DETAILS) {
            SettingsKind.OVERLAY -> startActivitySafe(
                context,
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkgUri),
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION),
            )
            SettingsKind.WRITE_SETTINGS -> startActivitySafe(
                context,
                Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, pkgUri),
                Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS),
            )
            SettingsKind.NOTIFICATION -> {
                val opened = NotificationAccess.openSettings(context)
                if (opened) true else startActivitySafe(
                    context,
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri),
                )
            }
            SettingsKind.ACCESSIBILITY -> startActivitySafe(
                context,
                Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS),
            )
            SettingsKind.APP_DETAILS -> startActivitySafe(
                context,
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri),
            )
        }
    }

    private fun startActivitySafe(context: Context, primary: Intent, fallback: Intent? = null): Boolean {
        val flag = if (context !is android.app.Activity) Intent.FLAG_ACTIVITY_NEW_TASK else 0
        for (candidate in listOf(primary, fallback)) {
            if (candidate == null) continue
            try {
                context.startActivity(Intent(candidate).addFlags(flag))
                return true
            } catch (e: ActivityNotFoundException) {
                Logx.w(LogTags.SETTING, "设置页不存在，尝试兜底页", "action" to candidate.action)
            } catch (t: Throwable) {
                Logx.w(LogTags.SETTING, "打开设置页失败", "err" to (t.message ?: t.javaClass.simpleName))
            }
        }
        return false
    }
}
