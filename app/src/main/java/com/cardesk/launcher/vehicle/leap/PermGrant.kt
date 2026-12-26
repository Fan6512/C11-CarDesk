package com.cardesk.launcher.vehicle.leap

import android.content.Context
import android.content.pm.PackageManager
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx

/**
 * 两个「调一次就永久生效」的权限：**授予一次，以后再也不需要 ADB**。
 *
 * ## 为什么需要它
 *
 * 车控与车辆参数在这台车机上只有两条路：
 *
 * | 要做的事 | 需要的权限 | 没有权限时 |
 * |---|---|---|
 * | 写 `settings put global strCar*`（温度 / 风量 / 座椅 / 内循环…） | `WRITE_SECURE_SETTINGS` | `SecurityException` |
 * | 读 `C11CarXml` / `C11SmartXml` 日志（电量 / 车速 / 胎压…） | `READ_LOGS` | 只看得见本进程 |
 *
 * 两条都是 `signature|privileged|**development**`。带 `development` 标记的权限
 * **可以用 `pm grant` 授给普通应用**（这正是「Logcat Reader」一类应用的常规做法）。
 *
 * 之前每次都要连 ADB shell 才能干活，代价就是每次开机弹一次「允许 USB 调试」——
 * 用户点了也没用，因为下一次开机 adbd 重启又要重新授权。
 * 现在改成：**用一次 ADB 把权限授掉，然后彻底不再连 ADB**。
 *
 * ## 成功后顺手做的一件事
 *
 * 把「开机自动 ADB」与「自动无线 ADB」两个开关关掉 —— 它们的存在意义就是
 * 「开机自己把 adbd 拉起来」，而弹窗的来源正是 adbd 重启后被客户端握手。
 * 权限已经有了，那两个开关留着只会继续惹弹窗。
 */
object PermGrant {

    const val READ_LOGS = "android.permission.READ_LOGS"
    const val WRITE_SECURE = "android.permission.WRITE_SECURE_SETTINGS"

    /** AppOps 名（READ_LOGS 在 logd 侧另外看 appops，保险起见一起放开）。 */
    private const val APPOP_READ_LOGS = "android:read_logs"

    fun logGranted(context: Context): Boolean = granted(context, READ_LOGS)

    /** 部分固件只读检测可能假阴性。未确认时不声明已授权，也不写探针。 */
    fun secureGranted(context: Context): Boolean = granted(context, WRITE_SECURE)

    /** 保留旧调用接口；只读检查不再缓存写入探针。 */
    fun invalidateProbe() = Unit

    /** 两个都授过了才算完整。 */
    fun allGranted(context: Context): Boolean = logGranted(context) && secureGranted(context)

    /** 还差哪个（给设置页显示，空 = 齐了）。 */
    fun missing(context: Context): List<String> {
        val out = ArrayList<String>(2)
        if (!logGranted(context)) out.add("读车辆日志")
        if (!secureGranted(context)) out.add("写车控设置（待确认）")
        return out
    }

    private fun granted(context: Context, permission: String): Boolean =
        runCatching {
            context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)

    private fun verifyLogRead(): Boolean = LeapIo.verifyDirectLogRead()

    /**
     * 走一次 ADB 把两个权限授掉。
     *
     * 全程在后台线程；[onProgress] 用来把「等你在车机上点允许」这类话术送到 UI，
     * [onDone] 回主线程口径的结果（调用方自己 post 回主线程即可）。
     *
     * 注意：ADB 不通时**不做任何重试风暴** —— 一次失败就把原因回给用户，
     * 免得又变成「一直弹授权框」。
     */
    fun grantAsync(
        context: Context,
        onProgress: (String) -> Unit = {},
        onDone: (Boolean, String) -> Unit,
    ) {
        val app = context.applicationContext
        Thread({
            if (allGranted(app) && com.cardesk.launcher.core.perm.PermissionCenter.opMode(app, APPOP_READ_LOGS) != android.app.AppOpsManager.MODE_IGNORED) {
                LeapIo.requestLogReadRetry()
                val readable = verifyLogRead()
                onDone(readable, if (readable) "系统授权与实际读日志已确认" else "系统报告已授予，但实际读日志未确认；不会自动重连或重复授权")
                return@Thread
            }
            // Capture the already authorized connection, or the exact generation returned by
            // this explicit Android authorization. Never reacquire a different connection.
            var connection = LeapLink.authorizedConnection()
            if (connection == null) {
                onProgress("ADB 未连接：正在请求系统授权…")
                val latch = java.util.concurrent.CountDownLatch(1)
                var authorized: LeapLink.AuthorizedConnection? = null
                var authMsg = ""
                LeapLink.authorizeOnce(app, onProgress) { captured, msg ->
                    authorized = captured
                    authMsg = msg
                    latch.countDown()
                }
                val finished = runCatching {
                    latch.await(130, java.util.concurrent.TimeUnit.SECONDS)
                }.getOrDefault(false)
                if (!finished || authorized == null) {
                    onDone(false, authMsg.ifEmpty { "系统授权未完成" })
                    return@Thread
                }
                connection = authorized
            }
            val captured = connection
            if (captured == null || !captured.isCurrent()) {
                onDone(false, "授权连接已断开或换代，请手动重试")
                return@Thread
            }
            onProgress("正在通过 ADB shell 授予权限…")

            val targets = mutableListOf<com.cardesk.launcher.core.perm.PermId>()
            if (!secureGranted(app)) targets.add(com.cardesk.launcher.core.perm.PermId.SECURE_SETTINGS)
            if (!logGranted(app) || com.cardesk.launcher.core.perm.PermissionCenter.opMode(app, APPOP_READ_LOGS) ==
                android.app.AppOpsManager.MODE_IGNORED) {
                targets.add(com.cardesk.launcher.core.perm.PermId.READ_LOGS)
            }
            if (targets.isEmpty()) {
                val readable = verifyLogRead()
                onDone(readable && captured.isCurrent(), if (!captured.isCurrent()) "授权连接已断开或换代" else
                    if (readable) "系统授权与实际读日志已确认" else "系统报告已授予，但实际读日志未确认")
                return@Thread
            }
            val script = com.cardesk.launcher.core.perm.PermCatalog.buildShellScript(app.packageName, targets, emptyList(), "")
            val out = runCatching { captured.shell(script, 20_000) }.getOrNull()
            if (out == null || !captured.isCurrent()) {
                onDone(false, "授权连接已断开、换代或超时；补授权结果未确认")
                return@Thread
            }
            val completed = out.lineSequence().any { it.trim() == com.cardesk.launcher.core.perm.PermCatalog.SCRIPT_DONE_MARK }
            Logx.i(LogTags.VEHICLE, "一次性授权：执行结果", "completed" to completed)

            if (com.cardesk.launcher.core.perm.PermId.READ_LOGS in targets) LeapIo.requestLogReadRetry()
            invalidateProbe()
            val secure = secureGranted(app)
            val logs = logGranted(app)
            if (secure && logs) {
                val prefs = Prefs(app)
                // 光有 READ_LOGS 不代表 logd 真的放行（少数固件还看 appops）。
                // 授完立刻**真的读一次**，读得到才敢把 ADB 关掉。
                val canRead = verifyLogRead()
                if (!captured.isCurrent()) {
                    onDone(false, "授权连接已断开或换代，实际结果请手动复核")
                    return@Thread
                }
                if (canRead) {
                    prefs.permGrantDone = true
                    val hadAuto = prefs.adbAuto || prefs.adbWirelessAuto
                    prefs.adbAuto = false
                    prefs.adbWirelessAuto = false
                    Logx.i(LogTags.VEHICLE, "一次性授权：完成并验证可读日志", "closedAdbAuto" to hadAuto)
                    onDone(true, "授权和当前日志直读已确认；其他功能如需 ADB，请手动连接")
                } else {
                    // 权限有了但日志仍读不到：保留 ADB 这条兜底，别把车辆数据一起关掉。
                    Logx.w(LogTags.VEHICLE, "一次性授权：权限已授但日志仍受限，保留 ADB 兜底")
                    onDone(
                        false,
                        "系统权限已回查，但读日志仍受限或未确认；现有 ADB 连接不变",
                    )
                }
            } else {
                // 某些 ROM 的只读检测会假阴性；不把「未确认」说成授权失败，也不引导盲目重复。
                Logx.w(LogTags.VEHICLE, "一次性授权：部分权限待确认", "completed" to completed)
                onDone(false, com.cardesk.launcher.core.perm.ManualGrantReadback.fromChecks(completed, secure, logs).summary)
            }
        }, "perm-grant").start()
    }
}
