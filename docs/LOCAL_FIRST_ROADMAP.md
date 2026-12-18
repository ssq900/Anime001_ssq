# DSH Mobile：本机优先架构与实施路线

## 产品目标

DSH Mobile 是 Android 端本机优先、远程可选的 AI 工作站。首次使用可选择本机、远程或混合工作区。本机运行不代表完全离线：模型调用仍由用户配置的模型提供方处理，通常需要网络并可能产生费用。

## 当前架构边界

- Standard 维持 minSdk 24，继续支持 Android 7.0/7.1 远程工作台模式。
- 本机 Linux/DSH 运行时及 Tailscale flavor 采用 API 26+。
- 本机与远程应逐步复用统一 Session、Task、Agent、Approval 领域模型。
- ACP 是 DSH Agent 会话协议，不等同于终端、文件系统、Git 或 MCP 工具桥。
- 不把 PRoot 宣传为安全沙箱；本机服务仅绑定 loopback。

## 已完成的工程基础

- 签名 runtime manifest、SHA-256 校验、受限 ZIP 解压、staging 安装和原子版本激活。
- 本机进程托管、生命周期监督、ACP stdio JSON-RPC、模型配置适配。
- 持久化 Agent DAG、文件服务、受限命令执行、Git 操作和逐次审批。
- Standard API24+ 与 Tailscale API26+ 独立构建；Android 7.1.1/API25 保留 Standard 兼容。

## 本轮改进：有界并行 Agent 调度

AcpAgentScheduler 现在按 DAG 依赖关系选择就绪步骤，并将互不依赖的步骤放入同一执行批次：

- 默认最多并行 3 个步骤，可配置为 1..8。
- 每个步骤使用独立 ACP session；底层 stdio JSON-RPC 客户端负责请求多路复用。
- 只有所有依赖步骤成功后才会启动后续步骤。
- 任务状态更新与 SQLite 持久化串行化，避免并发回调覆盖彼此状态。
- 取消操作会向所有活动 ACP session 发送取消请求，而不是只取消最后一个 session。
- 失败重试仍受每步最大尝试次数限制；达到上限后停止后续调度并将未执行步骤标记为跳过。
- 新增 reducer 测试，验证同一任务可同时处于多个 RUNNING 步骤，并验证依赖门控。

并行度是有界的，不代表模型供应商一定会同时接受全部请求；具体并发能力取决于 DSH ACP runtime、模型限流和设备资源。

## 尚未完成，不得宣传为可用

1. 仍需真实、可复现、可合法分发的 rootfs + PRoot + Node.js + DSH bundle、正式签名公钥和发布流程。
2. ACP 尚未在正式 runtime bundle 上完成端到端验收。
3. 当前受限命令执行不是完整 PRoot Linux 交互式终端。
4. MCP server/stdio 工具桥、浏览器自动化、统一远程 RPC、完整后台任务通知仍待实现。
5. Android 前台服务、厂商后台策略及长时间运行需要真机验收。
6. SQLCipher/数据库静态加密尚未接入；当前 SQLite 任务库不能视为加密存储。

## 验收

- testStandardDebugUnitTest 与 assembleStandardDebug。
- testTailscaleDebugUnitTest 与 assembleTailscaleDebug。
- 真机验证 API25 Standard；API26+ 验证本机运行时和 Tailscale。
- 验证多 Agent 并行、依赖等待、单步失败重试、全局取消和进程退出恢复。
