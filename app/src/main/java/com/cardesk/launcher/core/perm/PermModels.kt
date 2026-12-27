package com.cardesk.launcher.core.perm

/**
 * 权限自查与授予的**纯 Kotlin 模型与计划器**（不依赖任何 Android API，可直接跑 JVM 单测）。
 *
 * ## 为什么要统一收拢
 * 上游 CarDesk 的权限逻辑分散在四处且互不通信：
 * - `MainActivity.requestStorageOnce`：只查 `READ_EXTERNAL_STORAGE`，拒绝一次写 `storage_perm_asked` 永不再问；
 * - `MainActivity.locationCheck`：延后 3.5s 直接弹定位授权框，可能和存储弹窗/启动页抢焦点；
 * - `MainActivity.handleNotificationPermissionResult`：缺通知使用权直接跳系统设置页，把桌面顶掉；
 * - `PermGrant.grantAsync`：只授 `READ_LOGS` + `WRITE_SECURE_SETTINGS` 两项，且未连 ADB 时会主动拉起 USB 调试授权框。
 *
 * 现在统一为：**启动后台只读自查 → 按需提示 → 仅用户主动选择后进入授权或逐项引导**。
 */

/** 权限重要程度。 */
enum class PermTier(val label: String) {
    /** 核心车辆数据 / 车控 / 内嵌与悬浮地图直接不可用。 */
    REQUIRED("必需"),

    /** 媒体卡片、天气定位、亮度直写、自动化体验受损，但桌面本身仍可用。 */
    RECOMMENDED("推荐"),

    /** 仅特定可选功能（如氛围灯音乐频谱）使用，不应在开机弹窗打扰。 */
    OPTIONAL("可选"),
}

/** 需要自查的权限项标识（顺序即面板展示顺序）。 */
enum class PermId {
    SECURE_SETTINGS,
    READ_LOGS,
    STORAGE,
    OVERLAY,
    WRITE_SETTINGS,
    NOTIFICATION,
    LOCATION,
    ACCESSIBILITY,
    RECORD_AUDIO,
}

/** 跳系统设置页兜底的页面类型。 */
enum class SettingsKind {
    OVERLAY,
    WRITE_SETTINGS,
    NOTIFICATION,
    ACCESSIBILITY,
    APP_DETAILS,
}

/** 一项权限的静态说明与授予元数据。 */
data class PermSpec(
    val id: PermId,
    val title: String,
    val reason: String,
    val tier: PermTier,
    /** 可通过 `Activity.requestPermissions` 系统弹窗申请的权限（空 = 不支持系统运行时弹窗）。 */
    val runtimePermissions: List<String> = emptyList(),
    /** 特殊开关对应的系统设置页（null = 无对应设置页，只能 shell 或应用详情页手动开）。 */
    val settingsKind: SettingsKind? = null,
    /** 是否支持经用户已授权连接的 ADB 补授开发权限。 */
    val canShellGrant: Boolean = false,
)

/** 一项权限的一次实测状态。 */
data class PermItemStatus(
    val id: PermId,
    val granted: Boolean,
    /** 人类可读的实测依据（例如「权限与 AppOps 均已放行」或「AppOps 为 ignore」）。 */
    val detail: String = "",
    // Remains actionable in the manual panel, but must not be called a denial.
    val unconfirmed: Boolean = false,
) {
    val authorization: AuthorizationState get() = when {
        unconfirmed -> AuthorizationState.UNCONFIRMED
        granted -> AuthorizationState.CONFIRMED
        else -> AuthorizationState.DENIED
    }
}

/** 授权命令的结束标记只代表已尝试，不等于授予成功。 */
internal enum class ManualGrantReadback(val summary: String) {
    UNAVAILABLE("未执行补授权：需已连接 ADB"),
    NOT_CONFIRMED("补授权执行结果未确认，请查看诊断日志或权限自查"),
    PENDING("已尝试补授权，部分权限待确认；未做写入探针"),
    LOG_READ_UNVERIFIED("系统报告已授予；实际日志读取仍待复核"),
    CONFIRMED("系统授权与实际读日志均已回查");

    companion object {
        fun fromChecks(completed: Boolean, secure: Boolean, logs: Boolean, readable: Boolean = false): ManualGrantReadback = when {
            secure && logs && readable -> CONFIRMED
            secure && logs -> LOG_READ_UNVERIFIED
            completed -> PENDING
            else -> NOT_CONFIRMED
        }
    }
}

/** 一组需要**串行**发起的系统运行时权限申请。 */
data class RuntimeBatch(
    val requestCode: Int,
    val label: String,
    val permissions: List<String>,
)

object PermCatalog {

    const val REQ_CENTER_LOCATION = 0x6201
    const val REQ_CENTER_STORAGE = 0x6202
    const val REQ_CENTER_AUDIO = 0x6203

    /** 静默 shell 脚本执行完成的哨兵标记（只代表脚本跑完，最终判定仍以本地实测回读为准）。 */
    const val SCRIPT_DONE_MARK = "__PERM_SCRIPT_OK__"

    val ALL: List<PermSpec> = listOf(
        PermSpec(
            id = PermId.SECURE_SETTINGS,
            title = "写车控安全设置",
            reason = "写入温度、风量、座椅、内循环等 strCar* 全局车控键",
            tier = PermTier.REQUIRED,
            runtimePermissions = emptyList(),
            // WRITE_SECURE_SETTINGS 没有对应普通系统设置页（ACTION_MANAGE_WRITE_SETTINGS 管的是 WRITE_SETTINGS）
            settingsKind = SettingsKind.APP_DETAILS,
            canShellGrant = true,
        ),
        PermSpec(
            id = PermId.READ_LOGS,
            title = "读取车辆日志",
            reason = "通过 logcat 读取车辆续航、电量、车速、胎压等实时信号",
            tier = PermTier.REQUIRED,
            runtimePermissions = emptyList(),
            settingsKind = SettingsKind.APP_DETAILS,
            canShellGrant = true,
        ),
        PermSpec(
            id = PermId.STORAGE,
            title = "读取共享存储",
            reason = "读取 /sdcard/leap_logcat 车机日志文件（本地信号主链路与壁纸/视频导入）",
            tier = PermTier.REQUIRED,
            runtimePermissions = listOf("android.permission.READ_EXTERNAL_STORAGE"),
            settingsKind = SettingsKind.APP_DETAILS,
        ),
        PermSpec(
            id = PermId.OVERLAY,
            title = "悬浮窗权限",
            reason = "悬浮地图卡片、画中画、副屏自定义仪表 Overlay 与仪表遮罩",
            tier = PermTier.REQUIRED,
            runtimePermissions = emptyList(),
            settingsKind = SettingsKind.OVERLAY,
        ),
        PermSpec(
            id = PermId.WRITE_SETTINGS,
            title = "修改系统设置",
            reason = "快捷面板屏幕亮度直连写入（WRITE_SETTINGS 只能改 AppOps，pm grant 授不了）",
            tier = PermTier.RECOMMENDED,
            runtimePermissions = emptyList(),
            settingsKind = SettingsKind.WRITE_SETTINGS,
        ),
        PermSpec(
            id = PermId.NOTIFICATION,
            title = "通知使用权",
            reason = "读取媒体会话（歌名、封面、歌词与切歌控制）；没有它音乐卡片一直「暂无播放」",
            tier = PermTier.RECOMMENDED,
            runtimePermissions = emptyList(),
            settingsKind = SettingsKind.NOTIFICATION,
        ),
        PermSpec(
            id = PermId.LOCATION,
            title = "定位权限",
            reason = "天气定位与位置服务（需同时放行 permission grant 与 AppOps 两层）",
            tier = PermTier.RECOMMENDED,
            runtimePermissions = listOf(
                "android.permission.ACCESS_FINE_LOCATION",
                "android.permission.ACCESS_COARSE_LOCATION",
            ),
            settingsKind = SettingsKind.APP_DETAILS,
        ),
        PermSpec(
            id = PermId.ACCESSIBILITY,
            title = "无障碍服务",
            reason = "界面点歌、方控/按键拦截与自动任务辅助点击",
            tier = PermTier.RECOMMENDED,
            runtimePermissions = emptyList(),
            settingsKind = SettingsKind.ACCESSIBILITY,
        ),
        PermSpec(
            id = PermId.RECORD_AUDIO,
            title = "录音权限",
            reason = "氛围灯音乐频谱采集（仅开启频谱功能时需要，日常不影响桌面与车控）",
            tier = PermTier.OPTIONAL,
            runtimePermissions = listOf("android.permission.RECORD_AUDIO"),
            settingsKind = SettingsKind.APP_DETAILS,
        ),
    )

    private val BY_ID: Map<PermId, PermSpec> = ALL.associateBy { it.id }

    fun spec(id: PermId): PermSpec = BY_ID.getValue(id)

    /**
     * 启动时是否需要弹出权限面板索要权限：**必需**或**推荐**项有缺失即弹（一次启动只弹一次，可点「稍后」关掉）；
     * 仅 `OPTIONAL`（如氛围灯录音）缺失时不弹面板，避免用户没开频谱却被弹窗挡视线。
     */
    fun shouldPromptStartupDialog(statuses: List<PermItemStatus>): Boolean =
        statuses.any { it.authorization == AuthorizationState.DENIED && spec(it.id).tier != PermTier.OPTIONAL }

    /** 缺失的权限 ID（可指定只看某个档位）。 */
    fun missingIds(statuses: List<PermItemStatus>, tier: PermTier? = null): List<PermId> =
        ALL.map { it.id }.filter { id ->
            spec(id).let { s -> tier == null || s.tier == tier } &&
                statuses.any { st -> st.id == id && st.authorization != AuthorizationState.CONFIRMED }
        }

    /** A system grant/AppOps response alone does not assert working log access. */
    fun readLogsStatus(declared: Boolean, allowed: Boolean, blocked: Boolean, readable: Boolean, detail: String): PermItemStatus {
        val confirmed = declared && allowed && !blocked && readable
        return PermItemStatus(PermId.READ_LOGS, confirmed, detail, unconfirmed = declared && !blocked && !confirmed)
    }

    /** A confirmed denial is eligible for batch actions; UNKNOWN is not silently retried. */
    fun deniedIds(statuses: List<PermItemStatus>, tier: PermTier? = null): List<PermId> =
        missingIds(statuses.filter { it.authorization == AuthorizationState.DENIED }, tier)

    fun unconfirmedIds(statuses: List<PermItemStatus>): List<PermId> =
        ALL.map { it.id }.filter { id -> statuses.any { it.id == id && it.authorization == AuthorizationState.UNCONFIRMED } }

    fun allConfirmed(statuses: List<PermItemStatus>): Boolean =
        ALL.all { spec -> statuses.any { it.id == spec.id && it.authorization == AuthorizationState.CONFIRMED } }

    /** Only existing Android development permissions use the already-authorized ADB channel. */
    fun adbGrantIds(ids: Collection<PermId>): List<PermId> =
        ALL.filter { it.canShellGrant && it.id in ids }.map { it.id }

    fun missingTitles(statuses: List<PermItemStatus>): List<String> =
        missingIds(statuses).map { spec(it).title }

    /** 面板顶部一行汇总，如「必需 4/4 · 推荐 3/4 · 可选 1/1」。 */
    fun summary(statuses: List<PermItemStatus>): String {
        val parts = PermTier.values().map { tier ->
            val ids = ALL.filter { it.tier == tier }.map { it.id }
            val ok = ids.count { id -> statuses.any { st -> st.id == id && st.authorization == AuthorizationState.CONFIRMED } }
            "${tier.label} $ok/${ids.size}"
        }
        val unknown = unconfirmedIds(statuses).size
        return parts.joinToString(" · ") + if (unknown > 0) " · 待确认 $unknown" else ""
    }

    /**
     * 把缺失项转换为**串行**系统弹窗批次。
     *
     * 为什么必须串行：Android 同一时刻只能展示一个 `requestPermissions` 弹窗，
     * 连续对同一个 Activity 调多次，前一次会被后一次覆盖或直接吞掉结果。
     * 为什么定位排第一：作者真车实测只有系统授权弹窗会**同时**写 permission grant 和 AppOps。
     */
    fun runtimeBatches(missing: Collection<PermId>): List<RuntimeBatch> {
        val set = missing.toSet()
        val batches = ArrayList<RuntimeBatch>(3)
        if (PermId.LOCATION in set) {
            batches.add(
                RuntimeBatch(
                    REQ_CENTER_LOCATION,
                    "定位权限",
                    spec(PermId.LOCATION).runtimePermissions,
                ),
            )
        }
        if (PermId.STORAGE in set) {
            batches.add(
                RuntimeBatch(
                    REQ_CENTER_STORAGE,
                    "读取共享存储",
                    spec(PermId.STORAGE).runtimePermissions,
                ),
            )
        }
        if (PermId.RECORD_AUDIO in set) {
            batches.add(
                RuntimeBatch(
                    REQ_CENTER_AUDIO,
                    "录音权限",
                    spec(PermId.RECORD_AUDIO).runtimePermissions,
                ),
            )
        }
        return batches
    }

    /** 冒号分隔的安全合并（与系统 `enabled_accessibility_services` 格式一致，绝不丢已有服务、不重复）。 */
    fun mergeColonList(current: String?, item: String): String {
        val parts = current.orEmpty()
            .split(':')
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != "null" }
        val list = parts.toMutableList()
        if (item !in list) list.add(item)
        return list.joinToString(":")
    }

    /**
     * 生成一次性 shell 授权脚本：分号连接，任何一项 `pm grant` 失败（例如权限在该固件未声明
     * 或保护级别不允许）都不会中断后续项，最后统一输出 [SCRIPT_DONE_MARK]。
     *
     * 注意：`SYSTEM_ALERT_WINDOW` 与 `WRITE_SETTINGS` 属于特殊 AppOps，`pm grant` 无效，
     * 必须走 `appops set ... allow`（与底座 `/api/grant` 的 `overlay` 和 `LeapIo` 的做法一致）。
     */
    fun buildShellScript(
        pkg: String,
        ids: Collection<PermId>,
        nlComponents: List<String>,
        a11yFlat: String,
    ): String {
        require(pkg.matches(Regex("[A-Za-z0-9._]+"))) { "非法包名: $pkg" }
        val wanted = ids.toSet()
        val sb = StringBuilder()
        fun appendCmd(cmd: String) {
            sb.append(cmd).append("; ")
        }
        for (id in ALL.map { it.id }) {
            if (id !in wanted) continue
            when (id) {
                PermId.SECURE_SETTINGS -> {
                    appendCmd("pm grant $pkg android.permission.WRITE_SECURE_SETTINGS")
                }
                PermId.READ_LOGS -> {
                    appendCmd("pm grant $pkg android.permission.READ_LOGS")
                    appendCmd("appops set $pkg android:read_logs allow")
                }
                PermId.STORAGE -> {
                    appendCmd("pm grant $pkg android.permission.READ_EXTERNAL_STORAGE")
                    // API 29+ 上 WRITE 声明了 maxSdk=28，pm grant 报错无害，分号跳过
                    appendCmd("pm grant $pkg android.permission.WRITE_EXTERNAL_STORAGE")
                    appendCmd("appops set $pkg android:read_external_storage allow")
                    appendCmd("appops set $pkg android:write_external_storage allow")
                }
                PermId.OVERLAY -> {
                    appendCmd("appops set $pkg SYSTEM_ALERT_WINDOW allow")
                    appendCmd("appops set $pkg android:system_alert_window allow")
                }
                PermId.WRITE_SETTINGS -> {
                    appendCmd("appops set $pkg WRITE_SETTINGS allow")
                    appendCmd("appops set $pkg android:write_settings allow")
                }
                PermId.NOTIFICATION -> {
                    for (flat in nlComponents.distinct()) {
                        if (flat.matches(Regex("[A-Za-z0-9._]+/[A-Za-z0-9._$]+"))) {
                            appendCmd("cmd notification allow_listener $flat")
                        }
                    }
                }
                PermId.LOCATION -> {
                    appendCmd("pm grant $pkg android.permission.ACCESS_FINE_LOCATION")
                    appendCmd("pm grant $pkg android.permission.ACCESS_COARSE_LOCATION")
                    appendCmd("appops set $pkg android:fine_location allow")
                    appendCmd("appops set $pkg android:coarse_location allow")
                }
                PermId.ACCESSIBILITY -> {
                    val flat = a11yFlat.takeIf { it.matches(Regex("[A-Za-z0-9._]+/[A-Za-z0-9._$]+")) }
                    if (flat != null) {
                        // 命令里 flat 被嵌在双引号 shell 串中；类名允许 $（内部类分隔符），必须转义成 \$ 防变量展开。
                        val flatSh = flat.replace("$", "\\$")
                        // 先读当前白名单，再判断合并，绝不整体覆盖掉原车已有的无障碍服务
                        appendCmd("cur=\$(settings get secure enabled_accessibility_services)")
                        appendCmd(
                            "if [ -z \"\$cur\" ] || [ \"\$cur\" = \"null\" ]; then " +
                                "settings put secure enabled_accessibility_services \"$flatSh\"; " +
                                "elif echo \"\$cur\" | grep -q \"$flatSh\"; then :; " +
                                "else settings put secure enabled_accessibility_services \"\$cur:$flatSh\"; fi",
                        )
                        appendCmd("settings put secure accessibility_enabled 1")
                    }
                }
                PermId.RECORD_AUDIO -> {
                    appendCmd("pm grant $pkg android.permission.RECORD_AUDIO")
                    appendCmd("appops set $pkg android:record_audio allow")
                }
            }
        }
        sb.append("echo ").append(SCRIPT_DONE_MARK)
        return sb.toString()
    }
}
