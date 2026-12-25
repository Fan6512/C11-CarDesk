package com.cardesk.launcher.core.diagnostics

import com.cardesk.launcher.blind.BlindSourcePlan.FirmwareObservation

/** A sanitized, observational snapshot only. No vehicle identity or OEM/source grant can be derived. */
internal class LocalCapabilitySnapshot private constructor(
    val model: String?, val device: String?, val product: String?, val release: String?, val sdk: Int?,
    val build: String?, val abis: List<String>?, val systemUid: Boolean?, val platformSignature: Boolean?,
    val secureSettings: Boolean?, val overlay: Boolean?, val accessibility: Boolean?, val cameras: Int?,
    val blindFirmware: FirmwareObservation,
) {
    data class Raw(val model: String?, val device: String?, val product: String?, val release: String?, val sdk: Int?,
        val build: String?, val abis: List<String>?, val systemUid: Boolean?, val platformSignature: Boolean?,
        val secureSettings: Boolean?, val overlay: Boolean?, val accessibility: Boolean?, val cameras: Int?,
        val blindFirmware: FirmwareObservation = FirmwareObservation.UNKNOWN)

    fun summary(): String = listOf(
        "本机能力与诊断（手动只读结果，非原厂授权）",
        "目标车型 C11 · 本机待核实",
        "Android设备型号: ${model ?: UNKNOWN}","设备代号: ${device ?: UNKNOWN}","产品代号: ${product ?: UNKNOWN}",
        "Android/SDK: ${release ?: UNKNOWN} / ${sdk ?: UNKNOWN}","系统构建 ID: ${build ?: UNKNOWN}",
        "CPU/ABI: ${abis?.joinToString(" / ") ?: UNKNOWN}",
        "桌面应用身份（系统UID）: ${state(systemUid,"系统UID","非系统UID")}",
        "平台签名: ${state(platformSignature,"匹配","不匹配")}",
        "写安全设置: ${state(secureSettings)}", "悬浮窗: ${state(overlay)}", "无障碍: ${state(accessibility)}",
        "公开相机枚举数量: ${cameras?.toString() ?: UNKNOWN}（仅存在性，不代表共享授权）",
        "补盲自动匹配: ${blindFirmware.label}（仅固件候选）",
        "原厂环影共享接口: $UNKNOWN", "侧视推流共享接口: $UNKNOWN",
        "本机只读结果不代表地图、仪表或真实补盲已接通"
    ).joinToString("\n")

    companion object {
        const val UNKNOWN = "待核实"
        fun state(value: Boolean?, yes: String = "已确认开启", no: String = "未开启") = when(value) {
            true -> yes; false -> no; null -> UNKNOWN
        }
        private val publicToken = Regex("[A-Za-z0-9][A-Za-z0-9 ._+\\-]{0,47}")
        private val suspicious = Regex("(?i)(?:VIN|SERIAL|IMEI|IMSI|TOKEN|ANDROID[ _-]?ID|ACCOUNT|SECRET|PASSWORD|BEARER|BSSID|SSID|HTTP)")
        private val longHex = Regex("(?i)[0-9a-f]{16,}")
        private val vinLike = Regex("(?i)[A-HJ-NPR-Z0-9]{17}")
        private val digits = Regex("[0-9]{7,}")
        private val ipv4Like = Regex("[0-9]{1,3}(\\.[0-9]{1,3}){3}")
        private val macLike = Regex("(?i)(?:[0-9a-f]{2}[-.]){5}[0-9a-f]{2}")
        private val allowAbis = setOf("arm64-v8a","armeabi-v7a","armeabi","x86","x86_64","riscv64")
        private fun token(raw: String?, buildId: Boolean = false): String? {
            val s = raw ?: return null
            if (!publicToken.matches(s) || suspicious.containsMatchIn(s) || longHex.containsMatchIn(s) || vinLike.containsMatchIn(s) || ipv4Like.containsMatchIn(s) || macLike.containsMatchIn(s)) return null
            // Some legitimate C11 public build IDs are eight numeric digits. Other long pure
            // numeric components may be arbitrary OEM-inserted identifiers, so redact entirely.
            if ((digits.containsMatchIn(s) || s.count(Char::isDigit) >= 7 && s.all { it.isDigit() || it in " .+-" }) &&
                !(buildId && s.matches(Regex("[0-9]{8}")))) return null
            return s.takeUnless { it.equals("unknown",true) || it.equals("null",true) }
        }
        fun sanitize(raw: Raw): LocalCapabilitySnapshot = LocalCapabilitySnapshot(
            token(raw.model),token(raw.device),token(raw.product),
            raw.release?.takeIf { it.matches(Regex("[0-9]{1,3}(\\.[0-9]{1,3}){0,2}")) },raw.sdk?.takeIf { it in 1..100 },
            token(raw.build,true),raw.abis?.takeIf { it.size in 1..6 && it.all(allowAbis::contains) }?.distinct()?.let { java.util.Collections.unmodifiableList(it) },
            raw.systemUid,raw.platformSignature,raw.secureSettings?.takeIf { it },raw.overlay,raw.accessibility,
            raw.cameras?.takeIf { it in 0..64 }, raw.blindFirmware,
        )
    }
}

/** Single process-local owner. Page switch/focus loss invalidates old read tokens and data;
 * no persistence, implicit reads, or stale background result after a newer page. */
internal class LocalCapabilityOwner {
    class Page internal constructor()
    class Read internal constructor()
    private var page: Page? = null
    private var read: Read? = null
    private var snapshot: LocalCapabilitySnapshot? = null
    @Synchronized fun enter(): Page = Page().also { page = it; read = null; snapshot = null }
    @Synchronized fun begin(p: Page): Read? = if (page !== p) null else Read().also { read = it; snapshot = null }
    @Synchronized fun active(p: Page,r: Read): Boolean = page === p && read === r
    @Synchronized fun publish(p: Page,r: Read,result: LocalCapabilitySnapshot?): Boolean {
        if (page !== p || read !== r) return false
        read = null; snapshot = result; return true
    }
    @Synchronized fun invalidate(p: Page) { if (page === p) { read = null; snapshot = null } }
    @Synchronized fun leave(p: Page) { if (page === p) { page = null; read = null; snapshot = null } }
    @Synchronized fun current(p: Page): LocalCapabilitySnapshot? = if (page === p) snapshot else null
    /** Future consumers may view this single observational result; not readiness or source authorization. */
    @Synchronized fun current(): LocalCapabilitySnapshot? = snapshot
}
