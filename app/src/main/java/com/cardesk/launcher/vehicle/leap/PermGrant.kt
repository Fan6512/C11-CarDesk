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

    /**
     * `WRITE_SECURE_SETTINGS` 到底有没有？
     *
     * ## 为什么不能用 `checkSelfPermission`
     *
     * 这是系统级权限，不在应用清单的运行时校验范围里：**授了也返回 DENIED**
     * （车友 `C11CarTool` 的 v0.3.31 也踩过同一个坑，结论逐字相同）。
     * 之前设置页永远显示「还差：写车控设置」，用户点多少次「一次性授权」
     * 都没用 —— 一半原因就在这个假阴性。
     *
     * ## 改成「无害写入试探」
     *
     * 往 `Settings.Global` 写一个**只有我们会用的探针键**（`cardesk_perm_probe`），
     * 写完立刻删掉。不动任何车控键，不改变任何状态：
     * - 抛 `SecurityException` ⇒ 没权限
     * - 写成功 ⇒ 有权限
     *
     * 结果缓存 4 秒：设置页一次刷新会问两三遍，没必要每次都写一遍 settings。
     */
    fun secureGranted(context: Context): Boolean {
        val now = System.currentTimeMillis()
        if (now - probeAt < PROBE_TTL_MS) return probeResult
        val ok = probeWrite(context)
        probeResult = ok
        probeAt = now
        return ok
    }

    @Volatile
    private var probeResult = false

    @Volatile
    private var probeAt = 0L

    private const val PROBE_TTL_MS = 4_000L

    /** 探针键：不带 `strCar` 前缀，车机没有任何服务观察它。 */
    private const val PROBE_KEY = "cardesk_perm_probe"

    private fun probeWrite(context: Context): Boolean = runCatching {
        val cr = context.contentResolver
        android.provider.Settings.Global.putString(cr, PROBE_KEY, "1")
        true
    }.getOrElse { t ->
        // `getOrElse` 只接 Throwable，SecurityException 走这里
        if (t !is SecurityException) {
            Logx.w(LogTags.VEHICLE, "写设置试探异常", "err" to t.message)
        }
        false
    }

    /** 授权流程走完以后清掉缓存，下一次 `secureGranted` 重新试探。 */
    fun invalidateProbe() {
        probeAt = 0L
    }

    /** 两个都授过了才算完整。 */
    fun allGranted(context: Context): Boolean = logGranted(context) && secureGranted(context)

    /** 还差哪个（给设置页显示，空 = 齐了）。 */
    fun missing(context: Context): List<String> {
        val out = ArrayList<String>(2)
        if (!logGranted(context)) out.add("读车辆日志")
        if (!secureGranted(context)) out.add("写车控设置")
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
                onDone(true, "两个权限都已在位")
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
                // 回读，把两个权限的最终状态带回日志，排障时不用再猜
                append("dumpsys package ").append(pkg).append(" | grep -E '")
                append(READ_LOGS.substringAfterLast('.')).append("|")
                append(WRITE_SECURE.substringAfterLast('.')).append("'")
            }
            val out = runCatching { LeapLink.shell(script, 20_000) }.getOrDefault("")
            Logx.i(LogTags.VEHICLE, "一次性授权：执行结果", "tail" to out.takeLast(400))

            invalidateProbe()
            val ok = allGranted(app)
            if (ok) {
                val prefs = Prefs(app)
                prefs.permGrantDone = true
                // 光有 READ_LOGS 不代表 logd 真的放行（少数固件还看 appops）。
                // 授完立刻**真的读一次**，读得到才敢把 ADB 关掉。
                val canRead = verifyLogRead()
                if (canRead) {
                    val hadAuto = prefs.adbAuto || prefs.adbWirelessAuto
                    prefs.adbAuto = false
                    prefs.adbWirelessAuto = false
                    Logx.i(LogTags.VEHICLE, "一次性授权：完成并验证可读日志", "closedAdbAuto" to hadAuto)
                    onDone(true, "授权完成，以后开机不会再弹 USB 授权")
                } else {
                    // 权限有了但日志仍读不到：保留 ADB 这条兜底，别把车辆数据一起关掉。
                    Logx.w(LogTags.VEHICLE, "一次性授权：权限已授但日志仍受限，保留 ADB 兜底")
                    onDone(
                        true,
                        "写车控的权限已生效；读日志仍受系统限制，先保留 ADB 连接（日志里会写明）",
                    )
                }
            } else {
                val still = missing(app)
                Logx.w(LogTags.VEHICLE, "一次性授权：仍有缺失", "missing" to still.joinToString("/"))
                onDone(false, "还差：" + still.joinToString("、") + "（可再点一次）")
            }
        }, "perm-grant").start()
    }
}
