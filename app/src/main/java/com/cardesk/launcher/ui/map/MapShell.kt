package com.cardesk.launcher.ui.map

import android.content.Context
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.vehicle.leap.LeapIo
import com.cardesk.launcher.vehicle.leap.LeapLink
import com.cardesk.launcher.vehicle.leap.LeapShell
import java.util.concurrent.ConcurrentHashMap

/**
 * 内嵌地图的「搬屏」通道：优先借静默 ADB 直连（`127.0.0.1:5555`，每条命令毫秒级）；
 * 直连还没准备好时退回权限底座 `C11Privilege` 的命令泵（uid=0，一次 15~25 秒）。
 *
 * ## 为什么这件事普通应用自己做不了
 *
 * `createVirtualDisplay(OWN_CONTENT_ONLY)` 谁都能建，但**把别的应用搬到
 * 那块屏上**不行：
 *
 * - `ActivityOptions.setLaunchDisplayId` 在私有虚拟屏上会被固件打回主屏（高德根本不过去）；
 * - `am start --display N` / `am stack move-task` 走的是 AMS 的跨屏启动路径，只有 shell 身份能替
 *   别的包做这件事。
 *
 * 所以这里复用「零动桌面」验证过的那套命令顺序：**已经在某块屏上就搬任务**（高德是单实例，
 * 重起会把正在用的导航顶掉），搬不动才新起一个，最后**回查它到底落在哪块屏**——`am start`
 * 说成功不等于真过去了，有的固件直接忽略 `--display`。
 *
 * ## 第319轮：命令合并，减少命令泵占用
 *
 * 一次 `am stack list` 同时解析「任务表 + displayId→stackId 映射」（原来 `tasks()` 与
 * `stackForDisplay()` 各跑一次，等于每条判断都翻倍）。直连时这些开销无所谓；底座泵模式下
 * 少一次调用就少等 15~25 秒。
 */
object MapShell {

    /** 高德车机版。跑哒那套改造版包名相同，只多了一个触摸服务。 */
    const val AMAP = "com.autonavi.amapauto"

    private const val AMAP_MAIN = "com.autonavi.amapauto/com.autonavi.amapauto.MainMapActivity"

    private data class TaskRow(val id: Int, val pkg: String, val display: Int)

    private data class Snapshot(val tasks: List<TaskRow>, val stacks: Map<Int, Int>)

    /** 目标包 → 启动组件（CarLife 等需要查一次，查到就记住）。 */
    private val components = ConcurrentHashMap<String, String>()

    /** 这条链路现在能不能用（静默 ADB 直连，或权限底座命令泵在线）。 */
    fun ready(): Boolean = LeapShell.available()

    /** 初始化车控上下文并后台准备静默 ADB（不弹授权框、不阻塞调用方）。 */
    fun ensure(context: Context) {
        LeapIo.init(context)
        LeapLink.start(context.applicationContext)
    }

    /** 等静默 ADB 直连就绪，最多 [ms]。搬屏本来就在后台线程，这里可以老实等。 */
    fun await(ms: Long): Boolean {
        val deadline = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < deadline) {
            if (LeapLink.connected()) return true
            runCatching { Thread.sleep(300) }
        }
        return LeapLink.connected()
    }

    /**
     * 把 [pkg] 搬到 [displayId]。
     *
     * @return `ok <taskId> <displayId>`（第二个数 = 任务最后真正落在的屏）；
     *         失败是 `error ...`，`error shell` 表示直连和底座都不可用。
     */
    fun pane(displayId: Int, pkg: String): String {
        if (displayId < 0) return "error display"
        if (pkg.isEmpty()) return "error package"
        if (!LeapShell.available()) return "error shell"

        // 1) 第一次快照：现有任务 + 每块屏对应的 stack。
        var snap = snapshot()
        val mine = snap.tasks.filter { it.pkg == pkg }
        mine.firstOrNull { it.display == displayId }?.let { return "ok ${it.id} $displayId" }

        if (mine.isNotEmpty()) {
            val stack = snap.stacks[displayId] ?: -1
            if (stack > 0) {
                for (task in mine) {
                    val moveOut = sh("am stack move-task ${task.id} $stack true", 8_000)
                    Logx.i(
                        LogTags.NAV_UI,
                        "地图搬屏：搬已有任务",
                        "pkg" to pkg,
                        "task" to task.id,
                        "from" to task.display,
                        "stack" to stack,
                        "out" to moveOut.take(120),
                    )
                }
                snap = snapshot()
                snap.tasks.firstOrNull { it.pkg == pkg && it.display == displayId }?.let {
                    return "ok ${it.id} $displayId"
                }
            } else {
                Logx.w(
                    LogTags.NAV_UI,
                    "地图搬屏：没找到虚拟屏对应的 stack",
                    "pkg" to pkg,
                    "display" to displayId,
                )
            }

            // 旧任务赖在别的屏（多半是主屏 0）搬不走：删掉旧任务并停进程，再走「冷启到卡片屏」。
            // Android 9 没有 `am task remove`；`am force-stop` 会把任务一起收掉。
            Logx.w(
                LogTags.NAV_UI,
                "地图搬屏：旧任务搬不动，清理后重起",
                "pkg" to pkg,
                "tasks" to mine.joinToString(",") { "${it.id}@${it.display}" },
            )
            sh("am force-stop $pkg", 8_000)
        }

        // 2) 新起一个，指定落在哪块屏。
        val component = componentOf(pkg) ?: return "error no-launcher"
        val started = sh(
            "am start -W --display $displayId -f 0x18000000 -n $component",
            18_000,
        )
        if (started.contains("Error") || started.contains("Exception")) {
            val line = started.lineSequence()
                .firstOrNull { it.contains("Error") || it.contains("Exception") }
                .orEmpty().trim()
            Logx.w(LogTags.NAV_UI, "地图搬屏：am start 报错", "pkg" to pkg, "line" to line.take(160))
            return "error " + line.take(120)
        }

        // 3) 回查：真的落在这块屏才算数。
        snap = snapshot()
        val found = snap.tasks.filter { it.pkg == pkg }.maxByOrNull { it.id }
            ?: return "error no-task"
        if (found.display == displayId) return "ok ${found.id} $displayId"

        // 4) 落错屏（固件忽略 --display）：找到这块屏的 stack 再搬一次。
        val stack = snap.stacks[displayId] ?: -1
        if (stack > 0) {
            sh("am stack move-task ${found.id} $stack true", 8_000)
            val moved = snapshot().tasks.firstOrNull { it.id == found.id }
            if (moved != null && moved.display == displayId) return "ok ${found.id} $displayId"
        } else {
            Logx.w(
                LogTags.NAV_UI,
                "地图搬屏：落错屏且找不到 stack",
                "pkg" to pkg,
                "task" to found.id,
                "display" to found.display,
                "want" to displayId,
            )
        }
        return "ok ${found.id} ${found.display}"
    }

    /**
     * 关掉搬上去的任务（卡片消失 / 换模式 / 换目标时）。
     *
     * 只在**静默 ADB 直连**在线时做：切目标时旧视图的 `detach()` 会发这条清理命令，
     * 若走底座命令泵（一次 15~25 秒且全局串行），会把紧接着的新目标搬屏堵在泵队列后面
     * —— 用户看到的就是「切换高德 / CarLife 没反应」。没直连时宁可留旧任务，也不占泵。
     */
    fun close(taskId: Int, pkg: String) {
        if (taskId <= 0 || pkg.isEmpty() || !LeapLink.connected()) return
        sh("am force-stop $pkg", 5_000)
        Logx.i(LogTags.NAV_UI, "内嵌地图：关闭任务", "pkg" to pkg, "task" to taskId)
    }

    private fun sh(command: String, timeoutMs: Long = 8_000): String =
        LeapShell.run(command, timeoutMs)

    private fun componentOf(pkg: String): String? {
        if (pkg == AMAP) return AMAP_MAIN
        components[pkg]?.let { return it }
        val out = sh("cmd package resolve-activity --brief $pkg", 6_000)
        val found = out.lineSequence()
            .map { it.trim() }
            .lastOrNull { it.contains('/') && !it.contains(' ') }
            ?: return null
        components[pkg] = found
        return found
    }

    /**
     * 一次 `am stack list` 同时解析任务表与 stack 映射。
     *
     * 输出形如：
     * ```
     * Stack id=1 bounds=[0,0][1080,1920] displayId=0
     *   taskId=12: com.pkg/.Main
     * ```
     * 不同版本行格式略有差异（AOSP 10+ 一行一条 `* Task{...#12 A=com.pkg ...}`），两套正则都试；
     * 解析不到就返回空表，调用方会直接走 `am start`。
     */
    private fun snapshot(): Snapshot {
        val out = sh("am stack list", 8_000)
        if (out.isBlank()) return Snapshot(emptyList(), emptyMap())
        val rows = mutableListOf<TaskRow>()
        val stacks = HashMap<Int, Int>()
        var display = -1
        for (line in out.lineSequence()) {
            Regex("Stack id=(\\d+).*?displayId=(-?\\d+)").find(line)?.let {
                val stackId = it.groupValues[1].toIntOrNull() ?: return@let
                val displayId = it.groupValues[2].toIntOrNull() ?: return@let
                display = displayId
                stacks[displayId] = stackId
                return@let
            }
            Regex("taskId=(\\d+):\\s*([^/\\s]+)").find(line)?.let {
                val id = it.groupValues[1].toIntOrNull() ?: return@let
                val own = Regex("displayId=(-?\\d+)").find(line)?.groupValues?.get(1)?.toIntOrNull()
                rows.add(TaskRow(id, it.groupValues[2], own ?: display))
                return@let
            }
            Regex("\\* Task\\{[^#]*#(\\d+)\\s+A=([^\\s}]+)").find(line)?.let {
                val id = it.groupValues[1].toIntOrNull() ?: return@let
                val own = Regex("displayId=(-?\\d+)").find(line)?.groupValues?.get(1)?.toIntOrNull()
                rows.add(TaskRow(id, it.groupValues[2], own ?: display))
            }
        }
        Logx.d(LogTags.NAV_UI, "地图搬屏：快照", "tasks" to rows.size, "stacks" to stacks.size)
        return Snapshot(rows, stacks)
    }
}
