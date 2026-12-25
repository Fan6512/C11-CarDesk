# C11EVDesk · 零跑 C11 车机桌面（增程 / 纯电通用）

> **来源与许可声明（按 CarDesk 附加署名要求保留）**
>
> 本项目基于 **CarDesk**（https://github.com/Bigcaibird/cardesk ，版本 **v2.0.92**）二次开发。
> 原始作者：**roy.wang**（GitHub: `Bigcaibird`），Copyright (c) 2026 roy.wang。
> 本项目及衍生作品遵循仓库根目录 [`LICENSE`](./LICENSE)：**PolyForm Noncommercial License 1.0.0 + 附加署名要求**。
> 个人学习、研究与改装自己的车机可免费使用；**未经作者书面授权禁止商业用途**。分发衍生作品时不得删除或隐藏版权声明、`Required Notice:` 与本 LICENSE 文件。
>
> **第三方二进制说明**：`app/src/main/assets/adb_enabler/libdfroot.so` 原样提取自车友分享并已获授权随本桌面分发的《零跑无感adb.apk》（`lib/arm64-v8a/libdfroot.so`，SHA-256 `ae1a18e12bce6c2e4620c5f18efff0f014da775aa7dc6680d914017783e58a3c`）。该二进制版权归其原作者所有，不因放入本仓库而改变许可归属；仓库其余自研 Kotlin 代码仍按上述 PolyForm Noncommercial 1.0.0 许可。

## 核心设计原则（2026-12-24 确认）

1. **内嵌地图不限白名单、但只识别地图应用**：内嵌承载与触摸转发采用通用机制，**不依赖高德 `leapbridge` 私有触摸桥及其宿主包名白名单**；可识别与承载的目标限定为三家地图品牌——**高德地图、百度地图、腾讯地图**（各自兼容常见车机版/手机版包名，支持自动发现与手动指定已安装的对应品牌地图包名）。
2. **信号以基座本地采集为主，云端信号为辅**：以 **C11Privilege 底座**本地接口（`/api/state` 实时快照、`source=settings`、ActiveLink 推送、底座 `/api/someip`）为主要车辆数据来源，桌面本地日志/Settings/UDS 通道作本地补充；云端 `EnergyCloud`（零跑官方云接口）**只做辅助兜底、交叉校验与辅助判型**，不覆盖新鲜本地数据。
3. **一套代码兼容增程与纯电，首启识别动力类型**：不在编译期删死增程或纯电功能。首次启动时**采集基座/本地信号自动识别增程（REEV）或纯电（BEV）**；若无法可靠识别，**让用户手动选择**，或**根据云端信号辅助区分**（结果持久化，设置中可随时改/重检）。UI 卡片与后台任务按识别出的 `PowertrainType` **运行时动态门控**。
4. **启动权限只读自查**：缺权限仅提示，必须由用户主动在设置中进入合法授权流程。不自动自授、开启或连接 ADB；应用内 APK 安装入口目前停用，包括本地 APK、第三方应用仓和在线自更新；受信任内置 RRO 仍走原有独立路径。单 APK 融合是唯一后续交付目标，当前仅研发验证；不携带或代装独立乐盯 APK，不发布未融合版本。开机自动切换驾驶模式执行入口停用，不修改历史设置；手动驾驶模式须在确认面板二次操作。

## 已完成里程碑与工具（2026-12-24 更新）

### M1 · 动力类型判型与信号融合（已落地并远程构建通过）
- 代码位置：`vehicle/powertrain/`（`PowertrainDetector`、`PowertrainStore`、`PowertrainCapabilities`、`PowertrainService`）与 `vehicle/signal/`（`SignalFusionEngine`、`VehicleSignalHub`）。
- 首启流程：`MainActivity.startLaunchServices` 启动 `VehicleSignalHub` 融合循环；未判定时后台跑 **13s 本地判型窗口**（只看字段是否出现：`3161` 油量、`RE_AVERAGE_OIL_CONSUME` 油耗、`strCar1609/1621` 弱证据；`avgOil=0.0` 也算增程证据；基线 SOC/续航健康且零增程证据才判纯电）。窗口结束仍 `UNKNOWN` 且无其他模态弹窗时，在右上角弹出**无遮罩非模态确认卡**（云端辅助 / 手动纯电 / 手动增程 / 再采集 / 稍后再说）。
- 手动与设置入口：`设置 → 车控 → 动力类型` 可随时手动指定（`MANUAL` 优先级最高不被后台覆盖）、重新本地采集或云端辅助判型。
- 运行时门控：`LauncherView` 状态栏油量/燃油续航/能量模式文案与电量融合、`VehiclePage` 油量/平均油耗标签、`showEnergyMode`、`LeapActuator.energyMode/forceCharge` 写入门控、`IssAutoStart.apply/guard` 后台 ISS 任务门控。

### GitHub 远程构建（Actions）
- 工作流：`.github/workflows/android-build.yml`（`Android Build`）。融合研发阶段仅执行现有定向 JVM 测试（含应用编译）与源码隔离验证；可手动勾选 `run_broad_tests` 跑完整单元测试。APK 构建、安装和真实补盲均 **NOT RUN**。
- 环境：GitHub `ubuntu-latest` + Temurin JDK 17 + runner 预装 SDK（`sdkmanager` 安装 `platforms;android-30` 与 `build-tools;30.0.3`）。
- 仅上传 `unit-test-reports`（JUnit 结果与 HTML 报告，保留 14 天）。不生成或上传未融合 APK。既有 `assembleDebug` 等 Gradle 入口仅供内部回归，不能作为融合交付。唯一对外候选入口 `:app:assembleBlindFusionCandidate` 在融合来源/授权及安全审核完成前明确失败（HOLD）。

### 日志检测工具（方便车主不接电脑定位问题）
- 位置：`设置 → 诊断日志`。打开「调试」级别后，Logcat 和应用私有文件额外保留已知事件、来源、耗时、状态和异常代码位置。不会记录自定义正文、异常正文、令牌、语音、地址或原始 shell 回包；界面预览和分享诊断包仍只给精简证据。
  - 右栏「最近日志」上方新增筛选 chips：**全部 / 仅错误 / 警告+ / 异常 / 车控信号**（筛选作用于最近 1500 行脱敏日志；保留事件类型及必要数值/布尔状态，不保留原始正文）。
  - 左栏「日志检测」：
    - **一键健康自检**：后台扫描最近 4000 条记录，按 11 条预置异常规则 + 兜底错误聚合命中（崩溃、ANR、SecurityException 权限拒绝、ADB 断连、底座离线、车控写入失败、信号通道受阻、存储降级、云端 token 失效、动力未判定），同时采集**动力判型与信号新鲜度、ADB/5555/LeapLink/底座状态、权限实测快照**，在桌面内直接弹出中文报告与处理建议（可点报告内「导出完整诊断包」）。
    - **只看异常日志**：一键把右栏切到「异常」筛选。
- 导出 zip（`Download/CarDesk/cardesk-logs-<时间>.zip`）新增附件（原有 `summary.txt` 与 `logs/` 不变，附件失败也不影响基础导出）：
  - `health_report.txt`：健康自检完整报告（结论 + 分类统计 + 处理建议 + 样例 + 运行快照）。
  - `filtered_issues.log`：仅保留异常时间、级别、分类等脱敏证据，不导出原文或堆栈。
  - `signal_powertrain_snapshot.txt`：动力类型判型来源、证据摘要、信号来源/新鲜度、ADB/底座/权限实测快照。

## 子系统方案总览

| 子系统 | 方案选型 |
| --- | --- |
| 桌面本体 | CarDesk v2.0.92（Kotlin 自绘 View，纯 framework API），包名默认 `com.cardesk.launcher` |
| 权限 / 车控底座 | 启动只读自查。仅在用户点授权后，才按明确选择进入权限底座、系统界面或 ADB 授权流程；无法只读确认时显示待确认。车辆信号采集仍按原则 2 以底座本地接口为主 |
| 中控地图（三图通用） | **通用 VirtualDisplay 内嵌引擎**（自建虚拟屏 `TextureView` 承载 + 直连 ADB `am` 搬屏 + 无白名单三级触摸转发），目标限高德/百度/腾讯；悬浮 `FLOAT` 仅对支持 `floatapp` 的目标（如高德系）启用 |
| 仪表导航地图 | 高德飞屏版 9.5（`InstrumentPannelLarge` 副屏插件）。**默认已锁定方案 ①**：中控内嵌百度/腾讯时，高德在后台只给副屏飞屏供图、不拉起中控高德悬浮，`13022` 能耗广播照常发；方案 ② 纯仪表主题仅作设置中手动可选项（详见 `docs/04`） |
| 自定义仪表 UI | 自研兼容 **`.cpdash.json` v1.16** 渲染层（副屏 2038 Overlay，`mirror` 区域透明/可切不透明，全窗触摸穿透，配合 Kanzi 让位 `event=1004/1005` 与防黑屏看门狗） |

## 目录与文档索引

- 工程源码：`app/`、`embedtest/`（CarDesk 目录原样保留，便于合并上游更新）。
  - `vehicle/leap/`：零跑车控与通道（`PrivilegeBridge`、`LeapSignals`、`LeapLink`、`AdbLink` 等；`MapShell` 在 `ui/map/`）。
  - `energy/`：零跑官方云接口（`LmApi` / `EnergyCloud`，仅作辅助信号源）。
  - `ui/pip/`：已有画中画/虚拟屏承载资产（`PipMirrorHost` 自建 VirtualDisplay + `createInputForwarder` 触摸转发、`PipSurface`、`ActivityEmbed`）。
  - `cluster/`：现有副屏歌词投射与仪表遮罩；后续 `.cpdash` 渲染器放在其下 `dash/` 子包。
- 开发文档（`docs/`）：
  - [`01-架构与开发路线图.md`](./docs/01-架构与开发路线图.md)：总体拓扑、架构决策与 M0~M4 里程碑。
  - [`02-动力类型识别与信号源融合门控.md`](./docs/02-动力类型识别与信号源融合门控.md)：首启增程/纯电识别算法、本地主云端辅优先级、UI/任务运行时门控矩阵。
  - [`03-环境搭建与构建指南.md`](./docs/03-环境搭建与构建指南.md)：本机环境缺口（JDK 17、SDK Platform 30）、构建命令、签名与许可红线。
  - [`04-通用多地图内嵌与触摸方案.md`](./docs/04-通用多地图内嵌与触摸方案.md)：高德/百度/腾讯识别规则、VirtualDisplay 通用承载、无白名单三级触摸转发与焦点保护。
  - [`05-权限自查与授予设计.md`](./docs/05-权限自查与授予设计.md)：只读启动自查（grant + AppOps）及由用户发起的显式授权流程。
  - [`06-乐盯补盲助手解析与车机桌面集成方案.md`](./docs/06-乐盯补盲助手解析与车机桌面集成方案.md)：第三方「乐盯补盲助手 0.84-MOD92」反编译解析（环影缓冲只读 / 原厂推流旁路 / 鱼眼去畸变模型 / 打灯补盲联动）与桌面分阶段集成方案；M1 纯逻辑层已落地在 `blind/` 包（`BlindProtocol`、`BlindSourcePlan`、`BlindSpotPolicy`、`FisheyeProjection`）。
- 参考资料（`reference/`）：飞屏默认 `MultipleScreen.json`、4 套内置 `.cpdash.json` 主题样例、原始 APK 哈希与只读路径索引。
- 脚本（`scripts/`）：`check-env.ps1` 环境自检、`build-debug.ps1` 构建、`device-survey.ps1` 车机只读信息采集。
- 上游原始 README 完整保留于 [`docs/upstream/README-CarDesk-v2.0.92.md`](./docs/upstream/README-CarDesk-v2.0.92.md)。

## Git 提交与回滚约定（硬性规范）

详见 [`AGENTS.md`](./AGENTS.md)。核心要求：

- **每次大修改 / 一个可独立验证的小模块完成后立即 `git commit`**，禁止把多个不相关的大功能攒成一笔巨型提交，也不留未提交改动过夜。
- 提交前必须跑对应的验证（能编译则编译 + 相关单测；暂缺本机编译环境时说明原因并保证纯逻辑代码与文档自洽）。
- 提交信息用中文或中英结合写清「改了什么、为什么改、影响哪些模块」，前缀用 `feat:` / `fix:` / `refactor:` / `docs:` / `test:` / `chore:`。
- 大重构/高风险改动前先打检查点 tag（如 `checkpoint-before-m2-embed`）或建分支；**回滚优先用 `git revert` 生成反向提交保留历史**，未经用户明确同意绝不执行 `git reset --hard` 或强推。

## 上游基线

- Tag `upstream-v2.0.92` 对应提交 `5773de9` 是未改一行的 CarDesk v2.0.92 原始导入基线；后续所有修改通过 `git diff upstream-v2.0.92` 可清晰审计。
