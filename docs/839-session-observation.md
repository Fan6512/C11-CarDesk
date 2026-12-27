# 839 驻车观测：乐盯开关不是进程开关

2026-12-27；适用于这一次 839、SDK 28、arm64 驻车样本。对照 #4 `c7ccbb65`，以及其上的本地隔离候选 `56a4d79`。不是实车放行单。

## 本次观察改变了什么

- 车主先前仅进出乐盯界面，不能据此判定补盲启停。此次在正常界面关/开补盲并恢复正常显示；开关前后的进程快照中原厂环影、代理和乐盯两个进程 PID 均未变化。
- 新的日志窗口内，乐盯子进程 20:11:31 的 `uhab` 引用数从 9 递减到 0，随后出现实际关闭描述符的日志。20:11:34 出现启动预检、窗口和权限就绪；20:11:35 子进程出现新一轮打开/关闭及引用数升到 10。20:11:36 主界面退到后台；20:11:41 视频视图记录 attach。它们支持“同一子进程存活期间，本地传输可释放并重新建立”。没有带同一请求号的开关操作时间戳，所以不给个别日志赋予确定因果关系。
- PID、描述符数字、引用数、预检 `owner-clear`、UI“正常”及 `camera=1` 都不是 OEM 持有/归还凭据。不能从原始挡位数字推断 P，也不能从界面挂载推断帧已到达、方向或帧率。历史按少数固定 tag 过滤得到零条是未观测，不是未发生。

## 原 APK 与 CarDesk 的对照

历史 `c88e9cc:app/src/main/assets/blind/leding.apk`，blob `ba4c46da240302fac48f935596154f1f578fad00`；本地静态样本字节一致（SHA-256 `ab3c6c28fce379601443e2df9a9c8387c8b9287579ef316483aefd2ec38a9d03`）。没有验证车上安装包与此样本逐字节一致。

1. 原 DEX 的 `LegacyAisCaptureService.stop` 对当前 Session 的 worker 请求停止；`finish` 移除该 Session 的超时回调。`LegacyAisCaptureClient.frame` 检查 stop/visibility；`LegacyAisWorker.releaseConfirmed` 查本地完成状态。`LegacyAisHandoff.workerReplaced` 只清失败标志；`valid` 虽比较 generation，随后所调 `canPrepare` 可达入口直接返回 true。复用按会话撤销的思想，不复制该授权判断，更不主动关闭原厂环影。
2. #4 的 `AisRemote` 为每次进入创建独立 reply Binder、消息队列和映射；`AisCaptureService` 按 reply Binder 过滤旧 STOP/ACK，按 Capture 对象保护延时停止；`AisSlotReceiver` 在 ACK 前后核对可见性。帧序号仅在该连接内有效，同一 PID 的下一次连接可以从 1 重新开始。
3. #4 上已有本地补充 `56a4d79`（未推送）：`AisWorkerSlot` 不让旧对象清除新对象，清理不明会阻止同进程另起会话；`AisParkedAccess.newLease` 每次显式开启都要重新申请，旧 lease 不会因状态恢复而重新有效。`AisRemote` 区分本地 RELEASE+FINISHED 与真实 OEM 归还确认，未知不清隔离标记。本次新回归故意让新旧帧使用相同掩码、slot 和 sequence，只允许新会话显示。该 JVM 回归不模拟 Android Binder 驱动或实车。
4. **仍缺**：同版本授权资源接口能原子保留实际取流资源、通报原厂先用/撤权、确认同一会话已交回。使用获授权的厂商接口文档或 SDK 核对，再准备独立审查；不要用反复开关、强制结束进程或两个相机同时运行来猜测合同。`libuhab` 匹配参考只能佐证传输层；实车 `libais_client` 指纹与参考不一致，不套用旧版语义。无须再次读取权限被拒的路径。

真实取流入口保持关闭；这次没有在车上安装/执行 CarDesk，也没有证明单 APK 已能安全接管摄像头。
