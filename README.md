# C11EVDesk · 纯电零跑 C11 车机桌面

> **来源与许可声明（按 CarDesk 附加署名要求保留）**
>
> 本项目基于 **CarDesk**（https://github.com/Bigcaibird/cardesk ，版本 **v2.0.92**）二次开发。
> 原始作者：**roy.wang**（GitHub: `Bigcaibird`），Copyright (c) 2026 roy.wang。
> 本项目及衍生作品遵循仓库根目录 [`LICENSE`](./LICENSE)：**PolyForm Noncommercial License 1.0.0 + 附加署名要求**。
> 个人学习、研究与改装自己的车机可免费使用；**未经作者书面授权禁止商业用途**。分发衍生作品时不得删除或隐藏版权声明、`Required Notice:` 与本 LICENSE 文件。

## 项目目标

面向 **纯电版零跑 C11** 的定制车机桌面，基于 CarDesk v2.0.92 本体演进：

| 子系统 | 方案选型 |
| --- | --- |
| 桌面本体 | CarDesk v2.0.92（Kotlin 自绘 View，纯 framework API），包名默认 `com.cardesk.launcher` |
| 权限 / 车控底座 | 外部常驻 **C11Privilege**（`127.0.0.1:8092` HTTP + `/api/someip?native=1` + 按需 ActiveLink SSE），不重编替换车内底座 |
| 中控地图 | 一期沿用 CarDesk **悬浮**（`FloatMap` + `showmap`/`closemap` + `FloatCornerMask`）；二期按需评估 **VirtualDisplay 内嵌**（`MapShell` / `ActivityEmbed`） |
| 仪表导航地图 | 高德飞屏版 9.5（`InstrumentPannelLarge` 副屏插件 + 外部后台冷启动广播） |
| 自定义仪表 UI | 自研兼容 **`.cpdash.json` v1.16** 的渲染层（display context 2038 Overlay，`mirror` 区域透明并穿透触摸，配合 Kanzi 让位 `event=1004/1005`） |

## 目录结构

- `app/`、`embedtest/`、`gradlew*`、`build.gradle.kts`：CarDesk Android 工程本体（保持上游目录结构，便于后续合并官方更新）。
- `app/src/main/java/com/cardesk/launcher/vehicle/leap/`：零跑车控通道（日志、Settings、UDS BMS、SOME/IP、静默 ADB、`PrivilegeBridge` 底座客户端）。
- `app/src/main/java/com/cardesk/launcher/energy/`：零跑官方云接口客户端（`LmApi` / `EnergyCloud`，纯电续航 `3257/3260` 与高精电量 `100003` 补充源）。
- `app/src/main/java/com/cardesk/launcher/ui/map/`：中控高德悬浮地图（`FloatMap`、`MapShell`、`FloatCornerMask`）。
- `app/src/main/java/com/cardesk/launcher/cluster/`：现有副屏歌词投射与仪表遮罩；后续 `.cpdash` 渲染器规划放在其下的 `dash/` 子包。
- `docs/`：本项目架构决策、纯电裁剪清单、环境搭建指南与逆向分析报告（上游原始 README 存于 `docs/upstream/`）。
- `reference/`：开发参考用只读样例（飞屏默认 `MultipleScreen.json`、4 套内置 `.cpdash.json` 主题样例），不参与编译。
- `scripts/`：本机环境自检、构建与车机只读信息采集脚本。

## 快速开始

1. 阅读 [`docs/03-环境搭建与构建指南.md`](./docs/03-环境搭建与构建指南.md)（需 **JDK 17** 与 **Android SDK Platform 30**）。
2. 运行环境自检：`powershell -ExecutionPolicy Bypass -File scripts/check-env.ps1`
3. 编译 Debug 包：`powershell -ExecutionPolicy Bypass -File scripts/build-debug.ps1`
4. 连车机信息采集（只读）：`powershell -ExecutionPolicy Bypass -File scripts/device-survey.ps1`

## 上游基线与合并策略

- 提交 `upstream-v2.0.92`（tag）是 **未改一行的 CarDesk v2.0.92 原始导入基线**。
- 后续业务改动全部在后续提交中进行；需要跟进官方 CarDesk 新版本时，用 `git diff upstream-v2.0.92` 对比我们的改动面，或将官方新版导入为新的 `upstream-vX.Y.Z` tag 后做三方合并。
- 原始参考资料（`E:/零跑桌面/CarDesk-源码-v2.0.92`、`C11CarTool-main`、两个原始 APK 等）一律保持**只读**，不直接修改。

## 上游文档

原版 CarDesk README 完整保留于 [`docs/upstream/README-CarDesk-v2.0.92.md`](./docs/upstream/README-CarDesk-v2.0.92.md)。
