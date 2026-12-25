package com.cardesk.launcher.blind

/**
 * 环影补盲的**取流方案判定**（纯逻辑，无 Android 依赖，可 JVM 单测）。
 *
 * 对应《乐盯补盲助手》的 `SourcePlan`：同一套 APK 兼容多代车机，靠
 * `Build.VERSION.SDK_INT + ro.build.fingerprint + ABIS` 决定走哪条取流后端。
 * 本项目只移植**本车 C11（Android 9 / `msmnile_gvmq`）**的两条路径，其它车型明确返回不支持：
 *
 * - [BlindBackend.LEGACY_PUSH_SIDES]：本机 VPN 别名（`192.168.1.243/32`）接收原厂
 *   `lp_cams_push` 主动连入的左右两路 H.264 推流（左 `8083`、右 `8082`），
 *   需要先用本机 ADB shell 写 `persist.sys.lp.camspush=1` 与 `lp_enc_avml/avmr=1`，退出必须还原；
 * - [BlindBackend.C11_READ_ONLY_RING]：仅固件构建号 `05190955` 可用——经 ADB `run-as`
 *   启动只读 helper 读取 `/mnt/mmap/around_head.txt` + 槽数据，输出 LPR1 帧；
 * - 其余一律 [BlindBackend.UNSUPPORTED] 并给出中文原因（设置页直接展示）。
 *
 * 所有常数与规则来自反编译实证，详见 `docs/06-乐盯补盲助手解析与车机桌面集成方案.md` §3。
 */
object BlindSourcePlan {

    /** Android 9 旧款 C11 的指纹前缀（`ro.build.fingerprint`）。 */
    const val LEGACY_FINGERPRINT_PREFIX = "qti/msmnile_gvmq/msmnile_gvmq:9/"

    /** 允许环影只读缓冲的精确构建号段（指纹里 `:user` 之前最后一个路径段）。 */
    const val C11_RING_BUILD = "05190955"

    /** 旧款推流旁路的本机 VPN 别名地址。 */
    const val LEGACY_ALIAS_ADDRESS = "192.168.1.243"

    /** 左/右侧推流监听端口（`OemCaptureEndpoint.cameraForPort` 实证：8083→摄像头 1 左，8082→摄像头 3 右）。 */
    const val PORT_LEFT = 8083
    const val PORT_RIGHT = 8082

    /** 原厂推流辅助端口：四合一合成流（本车 `sides` 计划不用，仅保留排空）。 */
    const val PORT_GRID_AUX = 8086

    /** 原厂推流监听端口范围（含排空端口，与对方一致取 8080~8086）。 */
    val LISTEN_PORTS: List<Int> = (8080..8086).toList()

    /** 推流总开关属性：置 1 时 `cams_push.rc` 启动 `lp_cams_push`，置 0 停止。 */
    const val PROP_CAMSPUSH = "persist.sys.lp.camspush"

    /** 左右编码器属性（`sides` 计划只开这两路）。 */
    const val PROP_ENCODER_LEFT = "lp_enc_avml"
    const val PROP_ENCODER_RIGHT = "lp_enc_avmr"

    /** 其它编码器属性：`sides` 计划必须为 0（只有 `all` 计划才开）。 */
    val OTHER_ENCODER_PROPS: List<String> = listOf("lp_enc_avmf", "lp_enc_avmb", "lp_enc_front_wide")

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
    ) {
        val arm64: Boolean get() = abis.any { it == "arm64-v8a" }
    }

    /** 取流后端。 */
    enum class Backend {
        /** 环影只读缓冲（仅 05190955 固件）。 */
        C11_READ_ONLY_RING,

        /** 原厂推流旁路（本机 VPN 别名 + 8080~8086 监听）。 */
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

    /**
     * 判定结果。
     *
     * @param supported 是否可用
     * @param requiresVpn 是否需要申请 VPN（`VpnService.prepare`）接流
     * @param requiresLocalAdb 是否需要本机 ADB（设属性 / `run-as`）
     * @param requiresFirmwareIdentity 是否需要在取流前校验 OEM 应用身份与固件（环影路径）
     * @param label 设置页展示的来源名
     * @param reason 不可用或注意事项（可空串）
     * @param listenPorts 需要在本机别名地址上监听的端口
     * @param encoderProps 启用时写入的属性（`属性名 to 值`）
     * @param restoreProps 退出时还原的属性（`属性名 to "0"`）
     */
    data class Plan(
        val backend: Backend,
        val kind: SourceKind,
        val supported: Boolean,
        val requiresVpn: Boolean,
        val requiresLocalAdb: Boolean,
        val requiresFirmwareIdentity: Boolean,
        val label: String,
        val reason: String,
        val listenPorts: List<Int>,
        val encoderProps: List<Pair<String, String>>,
        val restoreProps: List<Pair<String, String>>,
    ) {
        /** 左侧推流端口；仅推流旁路有值。 */
        val leftPort: Int? get() = if (backend == Backend.LEGACY_PUSH_SIDES) PORT_LEFT else null

        /** 右侧推流端口；仅推流旁路有值。 */
        val rightPort: Int? get() = if (backend == Backend.LEGACY_PUSH_SIDES) PORT_RIGHT else null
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

    /** 是否为 Android 9 旧款 C11（`sdk=28` + arm64 + 指纹前缀匹配）。 */
    fun isLegacyCandidate(device: DeviceInfo): Boolean =
        device.sdkInt == 28 &&
            device.arm64 &&
            device.fingerprint.startsWith(LEGACY_FINGERPRINT_PREFIX)

    /**
     * 从指纹里取「构建号段」：`:9/` 之后到下一个 `:` 之前、最后一个 `/` 之后的那一段。
     *
     * 例：`qti/msmnile_gvmq/msmnile_gvmq:9/PQ1A.190105.004/05190955:user/test-keys` → `05190955`。
     * 格式不符返回 `null`。
     */
    fun buildSegment(fingerprint: String): String? {
        val marker = ":9/"
        val markerAt = fingerprint.indexOf(marker)
        if (markerAt < 0) return null
        val start = markerAt + marker.length
        val colon = fingerprint.indexOf(':', start)
        if (colon <= start) return null
        val slash = fingerprint.lastIndexOf('/', colon)
        val from = if (slash < start) start else slash + 1
        if (from >= colon) return null
        return fingerprint.substring(from, colon)
    }

    /** 是否为允许环影只读缓冲的 `05190955` 构建。 */
    fun isRingFirmware(device: DeviceInfo): Boolean =
        isLegacyCandidate(device) && buildSegment(device.fingerprint) == C11_RING_BUILD

    // ------------------------------------------------------------ 方案解析

    /**
     * 解析取流方案。
     *
     * @param requested 用户手动指定的来源；[SourceKind.AUTO] 表示按固件自动选择
     * @param ringEnabled 环影只读缓冲（`21、22款四合一`）实验开关；关闭时 `05190955` 固件返回不支持
     */
    fun resolve(
        device: DeviceInfo,
        requested: SourceKind = SourceKind.AUTO,
        ringEnabled: Boolean = true,
    ): Plan {
        if (!isLegacyCandidate(device)) {
            return unsupported(
                requested,
                "当前车机（SDK ${device.sdkInt}，指纹前缀 ${fingerprintHead(device.fingerprint)}）不在已移植的取流后端内；" +
                    "本项目目前只支持 C11（Android 9 / msmnile_gvmq）。",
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
        supported = true,
        requiresVpn = false,
        requiresLocalAdb = true,
        requiresFirmwareIdentity = true,
        label = "21、22款四合一（环影缓冲只读）",
        reason = "",
        listenPorts = emptyList(),
        encoderProps = emptyList(),
        restoreProps = emptyList(),
    )

    private fun pushSidesPlan(): Plan {
        val enabled = buildList {
            add(PROP_CAMSPUSH to "1")
            add(PROP_ENCODER_LEFT to "1")
            add(PROP_ENCODER_RIGHT to "1")
            OTHER_ENCODER_PROPS.forEach { add(it to "0") }
        }
        return Plan(
            backend = Backend.LEGACY_PUSH_SIDES,
            kind = SourceKind.PHYSICAL_SIDES,
            supported = true,
            requiresVpn = true,
            requiresLocalAdb = true,
            requiresFirmwareIdentity = false,
            label = "物理直出（原厂推流旁路）",
            reason = "需要本机无线 ADB 写入推流属性并申请一次 VPN 授权；退出时会还原全部属性。",
            listenPorts = LISTEN_PORTS,
            encoderProps = enabled,
            restoreProps = enabled.map { it.first to "0" },
        )
    }

    private fun unsupported(kind: SourceKind, reason: String): Plan = Plan(
        backend = Backend.UNSUPPORTED,
        kind = kind,
        supported = false,
        requiresVpn = false,
        requiresLocalAdb = false,
        requiresFirmwareIdentity = false,
        label = kind.label,
        reason = reason,
        listenPorts = emptyList(),
        encoderProps = emptyList(),
        restoreProps = emptyList(),
    )

    private fun fingerprintHead(fingerprint: String): String {
        val cut = fingerprint.indexOf(':')
        val head = if (cut > 0) fingerprint.substring(0, cut) else fingerprint
        return if (head.length > 32) head.substring(0, 32) + "…" else head
    }
}
