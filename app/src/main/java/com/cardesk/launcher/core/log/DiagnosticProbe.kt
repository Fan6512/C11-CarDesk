package com.cardesk.launcher.core.log

import android.content.Context
import com.cardesk.launcher.blind.BlindPreviewSettings
import com.cardesk.launcher.blind.BlindSourcePlan.FirmwareObservation
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.diagnostics.BlindFirmwareReader
import com.cardesk.launcher.core.AdbBridge
import com.cardesk.launcher.core.perm.PermCatalog
import com.cardesk.launcher.core.perm.PermissionCenter
import com.cardesk.launcher.core.perm.WifiAdbEnabler
import com.cardesk.launcher.energy.EnergyCloud
import com.cardesk.launcher.vehicle.leap.LeapIo
import com.cardesk.launcher.vehicle.leap.LeapLink
import com.cardesk.launcher.vehicle.leap.PrivilegeBridge
import com.cardesk.launcher.vehicle.powertrain.PowertrainService
import com.cardesk.launcher.vehicle.signal.VehicleSignalHub
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 诊断状态采集器（Android 胶水层，**只读**）。
 *
 * - 绝不调用任何 `enable*` / `restore*` / `selfTest` 等会改车机状态的函数；
 * - 所有段落独立 `runCatching`，某一段挂了只写一行错误，不影响其余段与日志导出；
 * - 必须在后台线程调用（`PrivilegeBridge.online()` 有一次最多 ~600ms 的本地 HTTP 探测）。
 */
object DiagnosticProbe {

    /** 复用现有健康报告与导出：动力类型、权限以及补盲候选。 */
    fun runtimeSections(context: Context, freshPermissions: Boolean = false): List<Pair<String, String>> {
        val app = context.applicationContext
        val pt = PowertrainService.current(app)
        val permissions = runCatching { PermissionCenter.checkAll(app, freshProbe = freshPermissions) }.getOrDefault(emptyList())
        return listOf(
            "动力类型" to "类型：${pt.type.label}；来源：${pt.source.label}",
            "权限状态" to permissions.joinToString("\n") { "${it.id.name}：${it.granted}" },
            "C11 补盲" to blindSection(BlindFirmwareReader.observe(), runCatching {
                BlindPreviewSettings.decode(Prefs(app).stringValue(BlindPreviewSettings.PREF_KEY, "")).source
            }.getOrNull()),
        )
    }

    /** Fixed vocabulary only. Current source-only candidate has no OEM runtime or live image.
     * Include the existing effective preview choice, never raw preference or raw device identity. */
    internal fun blindSection(observation: FirmwareObservation, source: BlindPreviewSettings.Source?): String =
        "固件自动匹配：${observation.label}\n" +
            "视频来源预览偏好：${source?.label ?: "待核实"}\n" +
            "真实取流：未接通\n原厂共享授权：待核实\n原厂资源归属：待核实"

    /** 完整健康自检（阻塞，后台线程调用）：最近落盘日志 + 规则扫描 + 运行快照。 */
    fun runHealthReport(context: Context, freshPermissions: Boolean = false): LogAnalyzer.HealthReport {
        val raw = runCatching { Logx.tail(HEALTH_TAIL_LINES) }.getOrDefault("")
        val records = LogAnalyzer.parseText(raw)
        val sections = runCatching { runtimeSections(context, freshPermissions) }.getOrDefault(emptyList())
        val report = LogAnalyzer.analyze(records, runtimeSections = sections)
        return report.copy(hits = report.hits.map { it.copy(samples = emptyList()) })
    }

    private fun powertrainSection(app: Context): String {
        PowertrainService.attach(app)
        val pt = PowertrainService.current(app)
        val cap = PowertrainService.capabilities(app)
        val now = System.currentTimeMillis()
        val timeStr = if (pt.decidedAtMs > 0L) {
            SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA).format(Date(pt.decidedAtMs))
        } else {
            "未判定"
        }
        return buildString {
            append("判定结果：").append(pt.type.label).append("（来源=").append(pt.source.label)
                .append("，时间=").append(timeStr).append("）\n")
            append("证据摘要：").append(pt.evidenceSummary.ifEmpty { "-" }).append('\n')
            append("最近判型说明：").append(PowertrainService.lastReasonSummary()).append('\n')
            append("本地采集：采样中=").append(PowertrainService.isLocalSampling())
                .append(" 剩余=").append(PowertrainService.localSamplingRemainingSec(now)).append("s")
                .append(" 云端请求中=").append(PowertrainService.isCloudSampling())
                .append(" 确认卡本进程已忽略=").append(PowertrainService.cardDismissedThisProcess).append('\n')
            append("门控：油量显隐=").append(cap.showFuelPercent)
                .append(" 燃油续航=").append(cap.showFuelRange)
                .append(" 综合续航=").append(cap.showCombinedRange)
                .append(" 平均油耗=").append(cap.showAvgOil)
                .append(" 能量模式显示=").append(cap.showEnergyMode)
                .append(" 强制保电显示=").append(cap.showForceCharge)
                .append(" 能量模式可写=").append(cap.allowEnergyModeWrite)
                .append(" 保电可写=").append(cap.allowForceChargeWrite)
                .append(" ISS显示=").append(cap.showIss)
                .append(" ISS后台允许=").append(cap.issBackgroundAllowed)
                .append(" 驾驶模式可写=").append(cap.allowDriveModeWrite)
                .append(" 强制保电可开(需燃油优先)=")
                .append(cap.canEnableForceCharge(VehicleSignalHub.powerModeSettingRaw())).append('\n')
            append(VehicleSignalHub.describe(now)).append('\n')

            // 云端判型证据：原始 key 与 Snap 状态直接写进快照，实车验证无需再 grep 日志。
            val raw = runCatching { EnergyCloud.rawSignalMap() }.getOrDefault(emptyMap())
            val rawAt = runCatching { EnergyCloud.rawSignalMapAtMs() }.getOrDefault(0L)
            append("云端原始 signalMap：")
            if (raw.isEmpty()) {
                append("无（尚未成功拉取或已退出登录）")
            } else {
                append("age=").append(if (rawAt > 0L) "${now - rawAt}ms" else "unknown")
                    .append(" 项数=").append(raw.size)
                    .append(" keys=").append(raw.keys.sorted().joinToString(","))
            }
            append('\n')
            append("云端判型关键 key：")
            for (k in listOf("3235", "3256", "3259", "3257", "3260", "1204", "100003", "3261", "3258")) {
                val v = raw[k]?.toString()?.takeIf { it.length <= 32 } ?: "无"
                append(k).append('=').append(v).append(' ')
            }
            append('\n')
            val snap = runCatching { EnergyCloud.last() }.getOrNull()
            if (snap != null) {
                append("云端 Snap：loggedIn=").append(snap.loggedIn)
                    .append(" stale=").append(snap.stale)
                    .append(" hasData=").append(snap.hasData)
                    .append(" age=").append(if (snap.ts > 0L) "${now - snap.ts}ms" else "无")
                    .append(" soc=").append(snap.soc)
                    .append(" socPrecise=").append(snap.socPrecise)
                    .append(" fuel=").append(snap.fuel)
                    .append(" fuelKm=").append(snap.fuelKm)
                    .append(" rangeEv=").append(snap.rangeEv)
                    .append(" rangeTotal=").append(snap.rangeTotal)
                    .append(" charging=").append(snap.charging)
                    .append(" note=").append(snap.note.ifEmpty { "-" }).append('\n')
            }
        }
    }

    private fun adbSection(app: Context): String {
        return buildString {
            val adb = runCatching { AdbBridge.AdbRuntime.state(app) }.getOrNull()
            if (adb != null) {
                append("系统 ADB：uid=").append(adb.uid)
                    .append(" 平台签名=").append(adb.platformSigned)
                    .append(" adb_enabled=").append(adb.adbSetting)
                    .append(" dev_enabled=").append(adb.devSetting).append('\n')
                append("无线端口：service=").append(adb.servicePort)
                    .append(" persist=").append(adb.persistPort)
                    .append(" 5555可连接=").append(adb.portOpen)
                    .append(" 本机IP=").append(adb.localIp).append('\n')
                append("USB functions=").append(adb.usbFunctions)
                    .append(" adbd=").append(adb.adbdService)
                    .append(" 恢复快照：").append(adb.restoreSummary).append('\n')
            } else {
                append("系统 ADB：读取失败\n")
            }
            append("LeapLink：state=").append(LeapLink.state)
                .append(" connected=").append(LeapLink.connected())
                .append(" lastQuietError=").append(LeapLink.lastQuietError.ifEmpty { "无" }).append('\n')
            append("WifiAdbEnabler：").append(WifiAdbEnabler.lastDetail).append('\n')
            append("LeapIo：").append(runCatching { LeapIo.statusLine() }.getOrDefault("读取失败"))
                .append(" shellReady=").append(runCatching { LeapIo.shellReady() }.getOrDefault(false)).append('\n')
            // 只输出在线状态与错误原因，不把 loopback token 打印进可分享的报告里。
            val online = runCatching { PrivilegeBridge.online() }.getOrDefault(false)
            append("PrivilegeBridge 底座：online=").append(online)
                .append(" lastError=").append(if (online) "无" else PrivilegeBridge.lastError.ifEmpty { "无" }).append('\n')
        }
    }

    private fun permissionSection(app: Context, freshPermissions: Boolean): String {
        val list = if (freshPermissions) {
            PermissionCenter.checkAll(app, freshProbe = false)
        } else {
            PermissionCenter.lastSnapshot.ifEmpty { runCatching { PermissionCenter.checkAll(app, freshProbe = false) }.getOrDefault(emptyList()) }
        }
        if (list.isEmpty()) return "权限快照为空（读取失败或尚未完成检查）"
        val sb = StringBuilder()
        sb.append("汇总：").append(PermCatalog.summary(list))
        val missing = PermCatalog.missingTitles(list)
        if (missing.isNotEmpty()) sb.append("\n未授予项：").append(missing.joinToString("、"))
        sb.append('\n')
        for (spec in PermCatalog.ALL) {
            val st = list.firstOrNull { it.id == spec.id }
            sb.append("- ").append(spec.title).append("：")
                .append(if (st?.granted == true) "已授予" else "未授予")
            if (!st?.detail.isNullOrEmpty()) sb.append("（").append(st?.detail).append("）")
            sb.append('\n')
        }
        return sb.toString()
    }

    private fun safe(block: () -> String): String =
        runCatching { block() }.getOrElse { "读取异常：${it.javaClass.simpleName}: ${it.message}" }

    private const val HEALTH_TAIL_LINES = 4_000
}
