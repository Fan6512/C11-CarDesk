package com.cardesk.launcher.blind

/**
 * C11 取流协议候选判定，不是运行准备度或授权判定。
 * 839 物理直出使用 AIS 原始帧，与两种编码输入隔离；当前不接入 ADB、系统属性、OEM 私有进程或 VPN。
 * 各路径均没有经过审核的合法取流接口，不能直接启用，也不自动互相回退。
 */
object BlindSourcePlan {

    /** Android 9 旧款 C11 的指纹前缀（`ro.build.fingerprint`）。 */
    const val LEGACY_FINGERPRINT_PREFIX = "qti/msmnile_gvmq/msmnile_gvmq:9/"

    /** 允许环影只读缓冲的精确构建号段（指纹里 `:user` 之前最后一个路径段）。 */
    const val C11_RING_BUILD = "05190955"

    /** 左/右侧推流监听端口（`OemCaptureEndpoint.cameraForPort` 实证：8083→摄像头 1 左，8082→摄像头 3 右）。 */
    const val PORT_LEFT = 8083
    const val PORT_RIGHT = 8082

    /** 摄像头编号 → 侧别（`AssistantService.accept` 实证：1→左 side 0，3→右 side 1）。 */
    const val CAMERA_LEFT = 1
    const val CAMERA_RIGHT = 3

    /** 侧别编号：0=左，1=右。 */
    const val SIDE_LEFT = 0
    const val SIDE_RIGHT = 1

    /** 本机设备信息（取自 `Build`）。 */
    data class DeviceInfo(
        val sdkInt: Int,
        val fingerprint: String,
        val abis: List<String>,
        /** 由调用方独立核实车型身份；不能仅由通用平台指纹推断 C11。 */
        val confirmedC11: Boolean = false,
    ) {
        val arm64: Boolean get() = abis.any { it == "arm64-v8a" }
    }

    /** 取流后端。 */
    enum class Backend {
        /** 环影只读缓冲（仅 05190955 固件）。 */
        C11_READ_ONLY_RING,

        /** 839 自动/物理直出，原包 LegacyAisPipeline 交付原始帧。 */
        C11_AIS_PHYSICAL,

        /** 左右接流协议候选。 */
        LEGACY_PUSH_SIDES,

        /** 不在已移植范围。 */
        UNSUPPORTED,
    }

    /** 界面上的「视频来源」标签（沿用对方命名，方便对照）。 */
    enum class SourceKind(val label: String) {
        AUTO("自动"),
        C11_FOUR_IN_ONE("21、22款四合一"),
        PHYSICAL_SIDES("物理直出"),
        ORIGINAL_HD("原车高清"),
        FOUR_IN_ONE("四合一"),
    }

    /** 计划仅能指导协议选择；不包含属性写入、还原或任何授权命令。 */
    data class Plan(
        val backend: Backend,
        val kind: SourceKind,
        val label: String,
        val reason: String,
        val needsVpnReview: Boolean,
        val needsAuthorizedOemSource: Boolean,
    ) {
        val matched: Boolean get() = backend != Backend.UNSUPPORTED
        /** 当前没有已审查的合法源适配器，所有候选均不能启动。 */
        val ready: Boolean get() = false
    }

    // ------------------------------------------------------------ 端口 / 侧别映射

    /** 端口 → 摄像头编号；未知端口返回 `-1`。 */
    fun cameraForPort(port: Int): Int = when (port) {
        8080 -> 2
        8081 -> 0
        8082 -> 3
        8083 -> 1
        else -> -1
    }

    /** 摄像头编号 → 侧别（0 左 / 1 右）；不需要的摄像头返回 `null`（调用方排空即可）。 */
    fun sideForCamera(camera: Int): Int? = when (camera) {
        CAMERA_LEFT -> SIDE_LEFT
        CAMERA_RIGHT -> SIDE_RIGHT
        else -> null
    }

    /** 侧别 → 监听端口。 */
    fun portForSide(side: Int): Int? = when (side) {
        SIDE_LEFT -> PORT_LEFT
        SIDE_RIGHT -> PORT_RIGHT
        else -> null
    }

    /** 侧别 → 原厂推流里的摄像头编号。 */
    fun cameraForSide(side: Int): Int? = when (side) {
        SIDE_LEFT -> CAMERA_LEFT
        SIDE_RIGHT -> CAMERA_RIGHT
        else -> null
    }

    // ------------------------------------------------------------ 指纹判定

    // 车主驻车实证：2023 C11 纯电也使用 05190839，原乐盯物理直出可用。
    // 该构建号可能跨车型共用，不是车型或动力类型识别依据。
    private const val OBSERVED_839_BUILD = "05190839"
    private val eightDigitBuild = Regex("[0-9]{8}")
    private val fingerprintPattern =
        Regex("qti/msmnile_gvmq/msmnile_gvmq:9/[^\\s/:]+/([0-9]{8}):[^\\s/:]+/[^\\s/:]+")

    /** 必须经过独立车型核实、平台和完整版本一致；仅证明候选匹配，不授予取流能力。 */
    fun isLegacyCandidate(device: DeviceInfo): Boolean =
        device.confirmedC11 && device.sdkInt == 28 && device.arm64 &&
            device.fingerprint.length <= 256 && buildSegment(device.fingerprint) != null

    /** 缺失构建 ID、构建号、后缀、异常格式均返回未知。 */
    fun buildSegment(fingerprint: String): String? =
        fingerprintPattern.matchEntire(fingerprint)?.groupValues?.get(1)

    /** Public firmware observation: candidate only, never a confirmed vehicle or ready source. */
    enum class FirmwareObservation(val label: String) {
        RING_CANDIDATE("环影读取候选（车型待核实）"),
        AIS_CANDIDATE("AIS 物理直出候选（车型待核实）"),
        SIDES_CANDIDATE("侧视推流候选（车型待核实）"),
        UNKNOWN("待核实"),
    }

    /** Match the original APK's legacy split, with stricter complete build agreement. Raw identity
     * is transient, not exported, and does not set DeviceInfo.confirmedC11 or permit source access. */
    fun observeFirmware(sdkInt: Int, fingerprint: String?, incremental: String?, abis: List<String>?): FirmwareObservation {
        if (sdkInt != 28 || abis?.contains("arm64-v8a") != true || fingerprint == null || fingerprint.length > 256) {
            return FirmwareObservation.UNKNOWN
        }
        val build = buildSegment(fingerprint) ?: return FirmwareObservation.UNKNOWN
        // 839 的实车增量值非八位数字或缺失，不能假定存在可比较的数值。
        // 仅对此已观察的完整指纹放行「协议候选」；有可比较而冲突的版本仍拒绝。
        val observed839WithoutComparableIncremental = build == OBSERVED_839_BUILD &&
            (incremental == null || !eightDigitBuild.matches(incremental))
        if (incremental != build && !observed839WithoutComparableIncremental) return FirmwareObservation.UNKNOWN
        return when (build) {
            OBSERVED_839_BUILD -> FirmwareObservation.AIS_CANDIDATE
            C11_RING_BUILD -> FirmwareObservation.RING_CANDIDATE
            else -> FirmwareObservation.SIDES_CANDIDATE
        }
    }

    /** 是否为允许环影只读缓冲的 `05190955` 构建。 */
    fun isRingFirmware(device: DeviceInfo): Boolean =
        isLegacyCandidate(device) && buildSegment(device.fingerprint) == C11_RING_BUILD

    // ------------------------------------------------------------ 方案解析

    /**
     * 解析取流方案。
     *
     * @param requested 用户手动指定的来源；[SourceKind.AUTO] 表示按固件自动选择
     * @param ringEnabled 环影只读协议候选开关；仅决定候选是否显示，不代表授予真实取流权限
     */
    fun resolve(
        device: DeviceInfo,
        requested: SourceKind = SourceKind.AUTO,
        ringEnabled: Boolean = true,
    ): Plan {
        if (!isLegacyCandidate(device)) {
            return unsupported(
                requested,
                "仅适配已独立确认的 C11（Android 9 / arm64 / 完整固件身份）；车型或版本未核实。",
            )
        }
        val ringFirmware = isRingFirmware(device)
        val effective: SourceKind = when (requested) {
            SourceKind.AUTO -> if (ringFirmware) SourceKind.C11_FOUR_IN_ONE else SourceKind.PHYSICAL_SIDES
            else -> requested
        }
        return when (effective) {
            SourceKind.C11_FOUR_IN_ONE -> when {
                !ringFirmware -> unsupported(
                    effective,
                    "此固件不支持环影只读缓冲（仅构建号 $C11_RING_BUILD 可用，当前为 ${buildSegment(device.fingerprint) ?: "未知"}）。",
                )
                !ringEnabled -> unsupported(
                    effective,
                    "环影只读缓冲（21、22款四合一）当前已在设置中关闭。",
                )
                else -> ringPlan()
            }

            SourceKind.PHYSICAL_SIDES -> if (ringFirmware) {
                unsupported(
                    effective,
                    "此车机版本的物理直出可能影响原车 360，暂不可用；请改用「21、22款四合一」。",
                )
            } else if (buildSegment(device.fingerprint) == OBSERVED_839_BUILD) {
                Plan(
                    backend = Backend.C11_AIS_PHYSICAL,
                    kind = effective,
                    label = "物理直出（AIS 原始帧候选）",
                    reason = "原厂依赖版本、相机互斥与退出释放待核实，当前不可启动。",
                    needsVpnReview = false,
                    needsAuthorizedOemSource = true,
                )
            } else {
                pushSidesPlan()
            }

            SourceKind.ORIGINAL_HD, SourceKind.FOUR_IN_ONE -> unsupported(
                effective,
                "该视频来源属于 C10 / D19 车型的取流后端，本项目暂未移植。",
            )

            SourceKind.AUTO -> error("effective 不应为 AUTO")
        }
    }

    private fun ringPlan(): Plan = Plan(
        backend = Backend.C11_READ_ONLY_RING,
        kind = SourceKind.C11_FOUR_IN_ONE,
        label = "21、22款四合一（环影缓冲协议候选）",
        reason = "适配协议候选；合法只读环影来源接口及固件兼容性待核实，当前不可启动。",
        needsVpnReview = false,
        needsAuthorizedOemSource = true,
    )

    private fun pushSidesPlan(): Plan = Plan(
        backend = Backend.LEGACY_PUSH_SIDES,
        kind = SourceKind.PHYSICAL_SIDES,
        label = "物理直出（左右接流协议候选）",
        reason = "适配协议候选；原厂视频共享接口、资源归属与特殊接流权限待审核，当前不可启动。",
        needsVpnReview = true,
        needsAuthorizedOemSource = true,
    )

    private fun unsupported(kind: SourceKind, reason: String): Plan = Plan(
        backend = Backend.UNSUPPORTED,
        kind = kind,
        label = kind.label,
        reason = reason,
        needsVpnReview = false,
        needsAuthorizedOemSource = false,
    )
}
