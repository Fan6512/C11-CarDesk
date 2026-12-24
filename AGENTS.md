# AGENTS.md · C11EVDesk 开发与 Git 规范（开发者 / AI 协作者必读）

本仓库是零跑 C11 车机桌面项目，基于 CarDesk v2.0.92 二次开发（PolyForm Noncommercial 1.0.0 + 署名要求，禁止商用，分发保留版权声明与 `LICENSE`）。所有在本仓库工作的开发者与 AI 助手均须遵守以下规范。

## 1. Git 提交纪律（用户明确要求：每次大修改及时 Git，方便回滚和排查）

1. **及时提交、小步快跑**：
   - 每完成一个**大模块/里程碑、一个可独立验证的功能块、一次架构/设计原则调整**，或者一次**高风险重构开始前/完成后**，立即 `git add` + `git commit`。
   - 一次提交聚焦一件事，不要积攒多天的改动混成一笔；也不要一天结束时留一堆未提交的零散修改。会话结束前若本轮产生了有实质价值的改动，必须提交并在回复里告知 commit hash 与说明。
   - 如果环境暂时无法编译（如本机缺 JDK 17 或 SDK Platform 30），在提交说明或回复中如实写明「未实机编译验证」，绝不把未验证的代码标成已测试通过。
2. **提交信息格式**：`<type>: <中文摘要>`，正文用 `- ` 列清具体改动点、影响文件与注意事项。
   - 允许的 `<type>`：`feat`（新功能）、`fix`（修 bug）、`refactor`（重构不改外部行为）、`test`（测试）、`docs`（文档）、`chore`（构建/仓库配置/杂项）。
3. **保护回滚点**：
   - 上游纯净基线 tag `upstream-v2.0.92` **永不移动、永不删除**，方便随时 `git diff upstream-v2.0.92` 对比我们对上游的全部改动。
   - 做大重构、批量改文件、升级依赖或动高风险仪表逻辑前，先确认工作区干净（有未提交改动先提交），并打检查点 tag，命名如 `checkpoint-before-m2-embed` 或 `checkpoint-<简短说明>-YYYYMMDD`。
   - 每个完整通过的里程碑打里程碑 tag（如 `m1-powertrain-signalhub`），让回滚能精确定位到「上一可用状态」。
4. **安全回滚原则**：
   - **默认使用 `git revert <commit>`**（生成反向提交，历史可追溯、可二次回滚）。
   - **未经用户明确同意，绝不执行 `git reset --hard`、强制推送 (`git push --force`)、删除分支/tag 或 `--amend` 改写已提交历史**。
   - 绝不使用 `git commit --no-verify` 绕过仓库钩子。
5. **远端与推送网络注意（本机实测）**：
   - 远端 `origin` = `https://github.com/Fan6512/C11-CarDesk.git`（公开仓库，默认分支 `main`）。
   - 本机 Bash 默认环境变量带有 `http_proxy/https_proxy=http://127.0.0.1:52257`，它会导致 `git push` 连 `github.com` 报 `Empty reply from server`。推送时用直连方式绕过这几个环境变量：
     `env -u HTTP_PROXY -u HTTPS_PROXY -u http_proxy -u https_proxy GIT_TERMINAL_PROMPT=0 git push`
     （凭据由本机 Git Credential Manager 提供，无需在命令里写 token；若直连不通可显式加 `-c http.proxy=http://127.0.0.1:7890` 走本机系统代理。）
   - 每次推送前先确认本地改动已全部 commit，推完后 `git status` 应显示与 `origin/main` 同步。

## 2. 工程硬红线（改代码时不能破坏）

- **源目录只读**：`E:/零跑桌面` 根下的 `CarDesk-源码-v2.0.92/`、`C11CarTool-main/`、`StradaOS-main/` 和两个原始 APK 一律只读不改；所有改动只在 `E:/零跑桌面/C11EVDesk` 仓库内进行。
- **信号本地主、云端辅**：云端 `EnergyCloud` 只能兜底本地过期/缺失值与辅助判型，禁止用旧云端值覆盖新鲜本地值（防 SOC 回跳）；保留 30s 前台轮询、后台停轮询防 `refreshToken` 互踢。严禁用 `-1`/网络失败冒充 0% 或判纯电成功。
- **动力类型运行时门控**：`MANUAL` 手动选择优先级最高不被自动覆盖；`PowertrainCapabilities` 控制 UI 显隐和 `Iss*` 任务启停，不删增程/纯电解析代码。
- **内嵌与触摸不走慢泵**：不使用高德 `leapbridge` 白名单作为主内嵌前提；搬屏和触摸转发绝不走 15~25s 的 `/api/exec` pump 通道。`TextureView` 虚拟屏复用 `setSurface` 不拆屏；触摸转发保留完整多指与 `action` 索引位（修正上游 `PipMirrorHost.rescale` 压单指 bug）。
- **仪表防黑屏**：任何 `Kanzi` 让位（`event=1004/1005`）必须经过 `InstrumentModeCoordinator`，先落盘 `kanzi_yielded=true` 再发让位，启动自检发现异常残留必须自动恢复 `1004=0,1005=0`；`1004` 与 `1005` 不可并发乱序发送。
- **触摸安全**：`MapInputDaemon` 只监听 `127.0.0.1` 且带随机 token 认证；不把车控/注入端口暴露到局域网。
- **许可证合规**：保留 CarDesk `LICENSE` 和 `README` 顶部署名；不混入 GPL-3.0（StradaOS）代码；注意 C11CarTool 的 MITNC 条款，参考协议思想时自行实现并注明出处。

## 3. 本机环境与常用命令

- 要求 **JDK 17**（Gradle 8.9 支持 17~21；系统默认 JDK 8 与 Android Studio JBR OpenJDK 25 均不适用）与 **Android SDK Platform 30**。
- 自检：`powershell -ExecutionPolicy Bypass -File scripts/check-env.ps1 -JavaHome "<JDK17路径>"`
- 编译 Debug：`powershell -ExecutionPolicy Bypass -File scripts/build-debug.ps1 -JavaHome "<JDK17路径>"`
- 单测：`./gradlew :app:testDebugUnitTest --no-daemon`
- 写 PowerShell 脚本（`.ps1`）**只用纯 ASCII 字符**，避免 Windows PowerShell 5.1 编码损坏中文路径/内容。
