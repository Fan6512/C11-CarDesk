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

    /**
     * 真读一次 logcat，看能不能看见**别的进程**的日志。
     *
     * 判据不能用「有没有 C11CarXml 那几条」—— 车辆空闲时本来就不刷，
     * 会误判成失败。这里数的是**系统进程的常驻 tag**：
     * 这台车机上 `LPSysUI` / `audit` / `ActivityManager` 一直在刷，
     * 400 行里连 10 条都数不到，就说明 logd 只放行了我们自己的进程。
     */
    private fun verifyLogRead(): Boolean {
        return try {
            val p = ProcessBuilder("logcat", "-d", "-t", "400").redirectErrorStream(true).start()
            val sb = StringBuilder()
            java.io.BufferedReader(java.io.InputStreamReader(p.inputStream, "UTF-8")).use { r ->
                var n = 0
                while (n < 1_000) {
                    val line = r.readLine() ?: break
                    sb.append(line).append('\n')
                    n++
                }
            }
            runCatching { p.waitFor() }
            val hits = sb.lineSequence().count { line ->
                SYSTEM_TAGS.any { line.contains(it) }
            }
            Logx.i(LogTags.VEHICLE, "日志可读性验证", "hits" to hits)
            hits >= 10
        } catch (t: Throwable) {
            false
        }
    }

    /** 系统进程常驻 tag（用来判断「看得见别人吗」）。 */
    private val SYSTEM_TAGS = listOf(
        "LPSysUI", "audit:", "ActivityManager", "AndroidRuntime", "SurfaceFlinger", "zygote",
    )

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
            if (allGranted(app)) {
                LeapIo.requestLogReadRetry()
                val readable = verifyLogRead()
                onDone(readable, if (readable) "系统授权与实际读日志已确认" else "系统报告已授予，但实际读日志未确认；不会自动重连或重复授权")
                return@Thread
            }
            // 第320轮：先确保静默 ADB 直连（已授权过直接秒连；没授权过弹一次 USB 框，
            // 用户勾「始终允许」后永久记住）。之后不再需要 C11Privilege 底座。
            if (!LeapLink.connected()) {
                onProgress("静默 ADB 未连接：正在请求一次授权…")
                val latch = java.util.concurrent.CountDownLatch(1)
                var authOk = false
                var authMsg = ""
                LeapLink.authorizeOnce(
                    app,
                    onProgress = { msg -> onProgress(msg) },
                ) { ok, msg ->
                    authOk = ok
                    authMsg = msg
                    latch.countDown()
                }
                val finished = runCatching {
                    latch.await(130, java.util.concurrent.TimeUnit.SECONDS)
                }.getOrDefault(false)
                if (!finished || !authOk) {
                    val why = authMsg.ifEmpty { "静默 ADB 授权未完成" }
                    Logx.w(LogTags.VEHICLE, "一次性授权：ADB 不可用", "why" to why)
                    onDone(false, why)
                    return@Thread
                }
            }
            onProgress("正在通过 ADB shell 授予权限…")

            val pkg = app.packageName
            // 只有 developer 标记的权限 pm grant 才认；两个都在这个范围里。
            val script = buildString {
                append("pm grant ").append(pkg).append(' ').append(READ_LOGS).append("; ")
                append("appops set ").append(pkg).append(' ').append(APPOP_READ_LOGS).append(" allow; ")
                append("pm grant ").append(pkg).append(' ').append(WRITE_SECURE).append("; ")
                append("echo grant-done")
            }
            val out = runCatching { LeapLink.shell(script, 20_000) }.getOrDefault("")
            val completed = out.lineSequence().any { it.trim() == "grant-done" }
            Logx.i(LogTags.VEHICLE, "一次性授权：执行结果", "completed" to completed)

            LeapIo.requestLogReadRetry()
            invalidateProbe()
            val result = com.cardesk.launcher.core.perm.ManualGrantReadback.fromChecks(
                completed, secure = secureGranted(app), logs = logGranted(app),
            )
            if (result == com.cardesk.launcher.core.perm.ManualGrantReadback.CONFIRMED) {
                val prefs = Prefs(app)
                // 光有 READ_LOGS 不代表 logd 真的放行（少数固件还看 appops）。
                // 授完立刻**真的读一次**，读得到才敢把 ADB 关掉。
                val canRead = verifyLogRead()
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
                onDone(false, result.summary)
            }
        }, "perm-grant").start()
    }
}
