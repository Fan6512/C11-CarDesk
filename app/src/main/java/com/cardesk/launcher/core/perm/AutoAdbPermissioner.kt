package com.cardesk.launcher.core.perm

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.vehicle.leap.LeapLink
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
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
 *   只把结果呈现在权限面板里由用户决定下一步（用户手动点按钮才允许接续弹窗/设置页）；
 *   用户关闭面板后通过 [shouldContinue] 停止尚未执行的原生补丁与 USB 弹框。
 */
object AutoAdbPermissioner {

    private const val PREFS_NAME = "auto_adb_provision"
    private const val KEY_LAST_AUTO_PROMPT_WALL = "last_auto_prompt_wall_ms"
    private const val KEY_LAST_AUTO_PROMPT_BOOT_ID = "last_auto_prompt_boot_id"

    /** 首次尝试静默直连 ADB 的等待时间（不弹窗）。 */
    private const val QUIET_ENSURE_MS = 6_000L

    /** 无线 ADB 刚开启后等静默直连的时间（覆盖 adbd 监听与后台重连轮询间隔）。 */
    private const val QUIET_AFTER_ENABLER_MS = 10_000L

    /** 另一个 ADB 授权流程正在等待用户确认时，本流程最多陪等多久。 */
    private const val EXTERNAL_AUTH_WAIT_MS = 130_000L

    /** `authorizeOnce` 内部 AUTH_WAIT_MS=120s，外层多留 30s 余量。 */
    private const val AUTH_LATCH_WAIT_MS = 150_000L

    private val flowLock = Any()

    @Volatile
    private var promptedInSession = false

    /** 当前流程是否正在后台执行（供 UI 展示或外部判断）。 */
    @Volatile
    var running: Boolean = false
        private set

    private data class AuthAttempt(
        val ok: Boolean,
        val message: String,
        /** 是否真的发出了公钥（即系统授权框确实被触发）。 */
        val prompted: Boolean,
        /** 是否因为已有另一个授权流程在跑而被立即拒绝。 */
        val inProgress: Boolean,
    )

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
        if (!manual) return PermissionCenter.ShellGrantOutcome(
            statuses = emptyList(), shellTried = false, message = "需要用户主动发起授权",
        )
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
        if (cancelled(manual, shouldContinue)) {
            return cancelledOutcome(app, first.shellTried, "已关闭权限面板，停止自动开通")
        }

        // 2. 尝试静默直连已有 ADB（connectQuiet 只签 token 不发公钥，绝不触发 USB 框）。
        if (tryQuietConnect(app, QUIET_ENSURE_MS)) {
            val granted = grantViaDirectAdb(app, targets, onProgress)
            if (missingAmong(granted.statuses, targets).isEmpty()) return granted
        }
        if (cancelled(manual, shouldContinue)) {
            return cancelledOutcome(app, first.shellTried, "已关闭权限面板，停止自动开通")
        }

        // 3. 5555 端口未监听 → 用已授权的 libdfroot.so 开无线 ADB；端口已在监听则直接复用（兼容车友已有 ADB）。
        var enablerNote = ""
        if (!WifiAdbEnabler.isLocalPortOpen()) {
            val en = WifiAdbEnabler.ensureWirelessAdbBlocking(app, manual, onProgress, shouldContinue)
            enablerNote = en.message
            Logx.i(LogTags.SETTING, "无线 ADB 开通步骤结束", "ok" to en.ok, "detail" to en.message)
            if (cancelled(manual, shouldContinue)) {
                return cancelledOutcome(app, first.shellTried || en.attemptedNative, "已关闭权限面板，停止自动开通")
            }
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
        if (cancelled(manual, shouldContinue)) {
            return cancelledOutcome(app, true, "已关闭权限面板，停止自动开通")
        }
        if (tryQuietConnect(app, QUIET_AFTER_ENABLER_MS)) {
            return grantViaDirectAdb(app, targets, onProgress)
        }
        if (!WifiAdbEnabler.isLocalPortOpen()) {
            // 开关已置 1 但 adbd 还没监听（启动较慢）：此时弹 USB 框也连不上，直接让用户稍后重试。
            return PermissionCenter.ShellGrantOutcome(
                statuses = PermissionCenter.checkAll(app, freshProbe = true),
                shellTried = true,
                message = "无线 ADB 开关已开，但 5555 端口尚未监听（adbd 可能还在启动），请稍后重试",
            )
        }

        // 5. 仍未连上（一般是首次未信任本机公钥）→ 按边界弹一次「允许 USB 调试」。
        if (cancelled(manual, shouldContinue)) {
            return cancelledOutcome(app, true, "已关闭权限面板，不再自动弹 USB 调试框（需要时点「一键授权」继续）")
        }
        val nowWall = System.currentTimeMillis()
        val bootWall = nowWall - SystemClock.elapsedRealtime()
        val currentBootId = readBootId(app)
        val allowPrompt = manual || AdbProvisionPolicy.shouldAutoPromptAdbDialog(
            lastPromptBootId = lastAutoPromptBootId(app),
            currentBootId = currentBootId,
            lastPromptWallMs = lastAutoPromptWall(app),
            bootWallMs = bootWall,
            promptedInSession = promptedInSession,
        )
        if (!allowPrompt) {
            val cur = PermissionCenter.checkAll(app, freshProbe = true)
            val why = if (promptedInSession) "本次运行已请求过授权" else "本次开机已弹出过一次授权框"
            return PermissionCenter.ShellGrantOutcome(
                statuses = cur,
                shellTried = true,
                message = "无线 ADB 已就绪，但本机公钥尚未被信任（$why）。点下方「一键授权」可再弹一次，勾选「始终允许」后永久免弹",
            )
        }

        onProgress("即将弹出一次「允许 USB 调试」：请勾选「始终允许」后点「允许」（授权后永久免弹）…")
        Logx.i(LogTags.SETTING, "发起一次性 ADB 公钥授权", "manual" to manual)
        val auth = authorizeOnceBlocking(app, onProgress)
        if (auth.prompted) {
            // 只有真正发出公钥、系统授权框确实被触发，才消耗「每次开机 / 每会话一次」额度。
            promptedInSession = true
            recordAutoPrompt(app, nowWall, currentBootId)
        }
        if (auth.ok && LeapLink.connected()) {
            return grantViaDirectAdb(app, targets, onProgress)
        }

        // 另一个授权流程正在跑（外部设置页等）：不消耗本次额度，陪等它完成；否则短等一次静默连接。
        val connected = if (auth.inProgress) {
            waitConnected(EXTERNAL_AUTH_WAIT_MS)
        } else {
            tryQuietConnect(app, 4_000L)
        }
        if (connected) {
            return grantViaDirectAdb(app, targets, onProgress)
        }
        val cur = PermissionCenter.checkAll(app, freshProbe = true)
        val reason = if (auth.inProgress) "另一个 ADB 授权流程未完成或已取消" else auth.message
        return PermissionCenter.ShellGrantOutcome(
            statuses = cur,
            shellTried = true,
            message = "ADB 公钥授权未完成（$reason）" +
                (if (enablerNote.isNotEmpty()) "；$enablerNote" else "") +
                "。可在车机点「允许」后重试，或逐行点「系统设置」手动开启",
        )
    }

    private fun cancelled(manual: Boolean, shouldContinue: () -> Boolean): Boolean =
        !manual && !runCatching { shouldContinue() }.getOrDefault(true)

    private fun cancelledOutcome(
        app: Context,
        shellTried: Boolean,
        message: String,
    ): PermissionCenter.ShellGrantOutcome = PermissionCenter.ShellGrantOutcome(
        statuses = PermissionCenter.checkAll(app, freshProbe = true),
        shellTried = shellTried,
        message = message,
    )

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
        return runCatching { LeapLink.ensureForManualRequest(app, timeoutMs) }.getOrDefault(false)
    }

    private fun waitConnected(timeoutMs: Long): Boolean {
        if (LeapLink.connected()) return true
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (!LeapLink.connected() && SystemClock.elapsedRealtime() < deadline) {
            runCatching { Thread.sleep(300L) }
        }
        return LeapLink.connected()
    }

    private fun authorizeOnceBlocking(
        app: Context,
        onProgress: (String) -> Unit,
    ): AuthAttempt {
        val latch = CountDownLatch(1)
        val result = AtomicReference<Pair<Boolean, String>?>(null)
        val prompted = AtomicBoolean(false)
        LeapLink.authorizeOnce(
            context = app,
            onProgress = { msg ->
                if (msg.contains("已请求授权")) prompted.set(true)
                onProgress(msg)
            },
            onDone = { ok, msg ->
                result.set(ok to msg)
                latch.countDown()
            },
        )
        val completed = runCatching { latch.await(AUTH_LATCH_WAIT_MS, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        val pair = if (completed) result.get() else (false to "等待车机确认超时")
        val ok = pair?.first ?: false
        val msg = pair?.second ?: "授权无返回"
        return AuthAttempt(
            ok = ok,
            message = msg,
            prompted = prompted.get(),
            inProgress = msg.contains("正在授权中"),
        )
    }

    private fun readBootId(app: Context): String {
        // 内核 boot_id 每次开机唯一，不受 NTP 校时跳变影响。
        val fromProc = runCatching { File("/proc/sys/kernel/random/boot_id").readText().trim() }.getOrDefault("")
        if (fromProc.isNotEmpty()) return fromProc
        // 兜底：系统 boot_count（重启递增，不受墙上时钟影响）。
        return runCatching {
            val n = Settings.Global.getInt(app.contentResolver, "boot_count", -1)
            if (n >= 0) "boot_count:$n" else ""
        }.getOrDefault("")
    }

    private fun missingAmong(statuses: List<PermItemStatus>, targets: Set<PermId>): List<PermId> =
        targets.filter { id -> statuses.any { st -> st.id == id && !st.granted } }

    private fun lastAutoPromptWall(context: Context): Long = runCatching {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getLong(KEY_LAST_AUTO_PROMPT_WALL, 0L)
    }.getOrDefault(0L)

    private fun lastAutoPromptBootId(context: Context): String = runCatching {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_LAST_AUTO_PROMPT_BOOT_ID, "").orEmpty()
    }.getOrDefault("")

    private fun recordAutoPrompt(context: Context, wallMs: Long, bootId: String) {
        runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putLong(KEY_LAST_AUTO_PROMPT_WALL, wallMs)
                .putString(KEY_LAST_AUTO_PROMPT_BOOT_ID, bootId)
                .apply()
        }
    }
}
