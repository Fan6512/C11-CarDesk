package com.cardesk.launcher.core.perm

import android.content.Context
import android.os.SystemClock
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.vehicle.leap.LeapLink
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * 单 APK「开通无线 ADB → 一次授权框 → shell 批量补权限」总编排（**只能在后台线程调用**）。
 *
 * ## 用户确认的边界
 * - 只做一个桌面 APK，不依赖外部无感 APK 已安装；车友已有 ADB 与没有 ADB 两种车都兼容。
 * - 「允许 USB 调试」框允许弹出：自动模式下**每次开机最多 1 次、每个进程会话最多 1 次**；
 *   用户勾选「始终允许」后公钥落 `adb_keys`，此后每次开机走 `connectQuiet` 零弹窗连接。
 * - 车机少 root：原生补丁只负责把 `persist.sys.leap.wifiadb` 置 1，**不跑常驻 root 脚本、不杀原车服务**；
 *   后续 `pm grant` / `appops set` / `settings put secure` 全部走普通 ADB shell（uid=2000）。
 * - 不影响行车安全：开通期间不阻塞主线程；自动模式补齐失败也**不自动连环弹运行时框或跳设置页**，
 *   只把结果呈现在权限面板里由用户决定下一步（用户手动点按钮才允许接续弹窗/设置页）。
 */
object AutoAdbPermissioner {

    private const val PREFS_NAME = "auto_adb_provision"
    private const val KEY_LAST_AUTO_PROMPT_WALL = "last_auto_prompt_wall_ms"

    /** 首次尝试静默直连 ADB 的等待时间（不弹窗）。 */
    private const val QUIET_ENSURE_MS = 6_000L

    /** 无线 ADB 刚开启后等静默直连的时间（覆盖 adbd 监听与后台重连轮询间隔）。 */
    private const val QUIET_AFTER_ENABLER_MS = 10_000L

    /** `authorizeOnce` 内部 AUTH_WAIT_MS=120s，外层多留 30s 余量。 */
    private const val AUTH_LATCH_WAIT_MS = 150_000L

    private val flowLock = Any()

    @Volatile
    private var promptedInSession = false

    /** 当前流程是否正在后台执行（供 UI 展示或外部判断）。 */
    @Volatile
    var running: Boolean = false
        private set

    /**
     * 串行执行完整开通流程。返回的 [PermissionCenter.ShellGrantOutcome.statuses] 为最新实测权限快照。
     */
    fun provisionBlocking(
        context: Context,
        ids: Collection<PermId>,
        manual: Boolean,
        onProgress: (String) -> Unit = {},
        shouldContinue: () -> Boolean = { true },
    ): PermissionCenter.ShellGrantOutcome {
        val targets = ids.toSet()
        if (targets.isEmpty()) {
            val cur = PermissionCenter.checkAll(context.applicationContext)
            return PermissionCenter.ShellGrantOutcome(cur, shellTried = false, message = "所选权限均已具备")
        }
        synchronized(flowLock) {
            running = true
            try {
                return doProvision(context.applicationContext, targets, manual, onProgress, shouldContinue)
            } finally {
                running = false
            }
        }
    }

    private fun doProvision(
        app: Context,
        targets: Set<PermId>,
        manual: Boolean,
        onProgress: (String) -> Unit,
        shouldContinue: () -> Boolean,
    ): PermissionCenter.ShellGrantOutcome {
        // 1. 已有静默通道（已连 LeapLink / C11Privilege 底座）或特权自授直接办掉。
        val first = PermissionCenter.grantViaShellBlocking(app, targets, onProgress = onProgress)
        if (missingAmong(first.statuses, targets).isEmpty()) return first

        // 2. 尝试静默直连已有 ADB（connectQuiet 只签 token 不发公钥，绝不触发 USB 框）。
        if (tryQuietConnect(app, QUIET_ENSURE_MS)) {
            val granted = grantViaDirectAdb(app, targets, onProgress)
            if (missingAmong(granted.statuses, targets).isEmpty()) return granted
        }

        // 3. 5555 端口未监听 → 用已授权的 libdfroot.so 开无线 ADB；端口已在监听则直接复用（兼容车友已有 ADB）。
        //    自动模式下若用户已主动关掉权限面板，不在后台继续打补丁或弹框，避免干扰驾驶。
        var enablerNote = ""
        if (!manual && !runCatching { shouldContinue() }.getOrDefault(true)) {
            return PermissionCenter.ShellGrantOutcome(
                statuses = PermissionCenter.checkAll(app, freshProbe = true),
                shellTried = first.shellTried,
                message = "已关闭权限面板，停止自动开通",
            )
        }
        if (!WifiAdbEnabler.isLocalPortOpen()) {
            val en = WifiAdbEnabler.ensureWirelessAdbBlocking(app, manual, onProgress)
            enablerNote = en.message
            Logx.i(LogTags.SETTING, "无线 ADB 开通步骤结束", "ok" to en.ok, "detail" to en.message)
            if (!WifiAdbEnabler.isLocalPortOpen() && !en.wifiAdbOn) {
                val cur = PermissionCenter.checkAll(app, freshProbe = true)
                return PermissionCenter.ShellGrantOutcome(
                    statuses = cur,
                    shellTried = first.shellTried || en.attemptedNative,
                    message = "无线 ADB 暂未开启：${en.message}。可点「去授权」走系统弹窗/设置页，或稍后重试",
                )
            }
        }

        // 4. 端口已监听：再等一轮静默直连（已授权过的机器到这里直接连上，零弹窗）。
        if (tryQuietConnect(app, QUIET_AFTER_ENABLER_MS)) {
            return grantViaDirectAdb(app, targets, onProgress)
        }

        // 5. 仍未连上（一般是首次未信任本机公钥）→ 按边界弹一次「允许 USB 调试」。
        if (!manual && !runCatching { shouldContinue() }.getOrDefault(true)) {
            return PermissionCenter.ShellGrantOutcome(
                statuses = PermissionCenter.checkAll(app, freshProbe = true),
                shellTried = true,
                message = "已关闭权限面板，不再自动弹 USB 调试框（需要时点「一键授权」继续）",
            )
        }
        val nowWall = System.currentTimeMillis()
        val bootWall = nowWall - SystemClock.elapsedRealtime()
        val lastPrompt = lastAutoPromptWall(app)
        val allowPrompt = manual || AdbProvisionPolicy.shouldAutoPromptAdbDialog(
            lastPromptWallMs = lastPrompt,
            bootWallMs = bootWall,
            promptedInSession = promptedInSession,
        )
        if (!allowPrompt) {
            val cur = PermissionCenter.checkAll(app, freshProbe = true)
            val why = if (!manual && promptedInSession) "本次运行已请求过授权" else "本次开机已弹出过一次授权框"
            return PermissionCenter.ShellGrantOutcome(
                statuses = cur,
                shellTried = true,
                message = "无线 ADB 已就绪，但本机公钥尚未被信任（$why）。点下方「一键授权」可再弹一次，勾选「始终允许」后永久免弹",
            )
        }

        promptedInSession = true
        recordAutoPromptWall(app, nowWall)
        onProgress("即将弹出一次「允许 USB 调试」：请勾选「始终允许」后点「允许」（授权后永久免弹）…")
        Logx.i(LogTags.SETTING, "发起一次性 ADB 公钥授权", "manual" to manual)
        val auth = authorizeOnceBlocking(app, onProgress)
        if (!auth.first || !LeapLink.connected()) {
            // 若外部已有授权任务正在跑，等它一会儿；否则再试一次短静默以防状态竞争。
            if (tryQuietConnect(app, 4_000L)) {
                return grantViaDirectAdb(app, targets, onProgress)
            }
            val cur = PermissionCenter.checkAll(app, freshProbe = true)
            return PermissionCenter.ShellGrantOutcome(
                statuses = cur,
                shellTried = true,
                message = "ADB 公钥授权未完成（${auth.second}）" +
                    (if (enablerNote.isNotEmpty()) "；$enablerNote" else "") +
                    "。可在车机点「允许」后重试，或逐行点「系统设置」手动开启",
            )
        }

        return grantViaDirectAdb(app, targets, onProgress)
    }

    private fun grantViaDirectAdb(
        app: Context,
        ids: Collection<PermId>,
        onProgress: (String) -> Unit,
    ): PermissionCenter.ShellGrantOutcome {
        val executor = PermissionCenter.ShellExecutor { script, timeoutMs ->
            LeapLink.shell(script, timeoutMs)
        }
        return PermissionCenter.grantViaShellBlocking(
            context = app,
            ids = ids,
            executor = executor,
            onProgress = onProgress,
            channelName = "直连 ADB（毫秒级）",
        )
    }

    private fun tryQuietConnect(app: Context, timeoutMs: Long): Boolean {
        if (LeapLink.connected()) return true
        return runCatching { LeapLink.ensure(app, timeoutMs) }.getOrDefault(false)
    }

    private fun authorizeOnceBlocking(
        app: Context,
        onProgress: (String) -> Unit,
    ): Pair<Boolean, String> {
        val latch = CountDownLatch(1)
        val result = AtomicReference<Pair<Boolean, String>>(null)
        LeapLink.authorizeOnce(
            context = app,
            onProgress = onProgress,
            onDone = { ok, msg ->
                result.set(ok to msg)
                latch.countDown()
            },
        )
        val completed = runCatching { latch.await(AUTH_LATCH_WAIT_MS, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        if (!completed) return false to "等待车机确认超时"
        return result.get() ?: (false to "授权无返回")
    }

    private fun missingAmong(statuses: List<PermItemStatus>, targets: Set<PermId>): List<PermId> =
        targets.filter { id -> statuses.any { st -> st.id == id && !st.granted } }

    private fun lastAutoPromptWall(context: Context): Long = runCatching {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getLong(KEY_LAST_AUTO_PROMPT_WALL, 0L)
    }.getOrDefault(0L)

    private fun recordAutoPromptWall(context: Context, wallMs: Long) {
        runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putLong(KEY_LAST_AUTO_PROMPT_WALL, wallMs).apply()
        }
    }
}
