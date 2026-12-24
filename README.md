# C11EVDesk · 零跑 C11 车机桌面（增程 / 纯电通用）

> **来源与许可声明（按 CarDesk 附加署名要求保留）**
>
> 本项目基于 **CarDesk**（https://github.com/Bigcaibird/cardesk ，版本 **v2.0.92**）二次开发。
> 原始作者：**roy.wang**（GitHub: `Bigcaibird`），Copyright (c) 2026 roy.wang。
> 本项目及衍生作品遵循仓库根目录 [`LICENSE`](./LICENSE)：**PolyForm Noncommercial License 1.0.0 + 附加署名要求**。
> 个人学习、研究与改装自己的车机可免费使用；**未经作者书面授权禁止商业用途**。分发衍生作品时不得删除或隐藏版权声明、`Required Notice:` 与本 LICENSE 文件。

## 核心设计原则（2026-12-24 确认）

1. **内嵌地图不限白名单、但只识别地图应用**：内嵌承载与触摸转发采用通用机制，**不依赖高德 `leapbridge` 私有触摸桥及其宿主包名白名单**；可识别与承载的目标限定为三家地图品牌——**高德地图、百度地图、腾讯地图**（各自兼容常见车机版/手机版包名，支持自动发现与手动指定已安装的对应品牌地图包名）。
2. **信号以基座本地采集为主，云端信号为辅**：以 **C11Privilege 底座**本地接口（`/api/state` 实时快照、`source=settings`、ActiveLink 推送、底座 `/api/someip`）为主要车辆数据来源，桌面本地日志/Settings/UDS 通道作本地补充；云端 `EnergyCloud`（零跑官方云接口）**只做辅助兜底、交叉校验与辅助判型**，不覆盖新鲜本地数据。
3. **一套代码兼容增程与纯电，首启识别动力类型**：不在编译期删死增程或纯电功能。首次启动时**采集基座/本地信号自动识别增程（REEV）或纯电（BEV）**；若无法可靠识别，**让用户手动选择**，或**根据云端信号辅助区分**（结果持久化，设置中可随时改/重检）。UI 卡片与后台任务按识别出的 `PowertrainType` **运行时动态门控**。
4. **启动先自查权限，缺权限主动提示并索要（已落地）**：启动后台统一检查 9 项权限（同时查 `permission grant` 与 AppOps 两层，`WRITE_SECURE_SETTINGS` 用写探针）；缺必需/推荐权限弹统一授权面板（静默 shell 批量授权 → 串行系统弹窗 → 对应系统设置页，返回自动复检），缺可选项不打扰。详见 `docs/05`。

## 子系统方案总览

| 子系统 | 方案选型 |
| --- | --- |
| 桌面本体 | CarDesk v2.0.92（Kotlin 自绘 View，纯 framework API），包名默认 `com.cardesk.launcher` |
| 权限 / 车控底座 | 外部常驻 **C11Privilege**（`127.0.0.1:8092`），不重编替换车内底座（避免签名不一致与 AGP 版本冲突） |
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
  - [`05-权限自查与授予设计.md`](./docs/05-权限自查与授予设计.md)：启动权限双层自查（grant + AppOps）、统一授权面板、静默 shell/系统弹窗/设置页三级授予通道。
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
