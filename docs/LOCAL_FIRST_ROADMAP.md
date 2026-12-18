# DSH Mobile：本机优先架构与实施路线

## 产品目标

DSH Mobile 从“连接电脑端 HTTPS 工作台的客户端”升级为“本机优先、远程可选的 Android AI 工作站”。

首次启动应允许用户选择：
- **本机模式**：在手机内安装并运行 DSH 引擎；不要求电脑在线或配置电脑 HTTPS。
- **远程模式**：连接用户自己的电脑或服务器。
- **混合模式**：本机与远程主机并列管理，可按工作区切换。

本机运行不等于完全离线：Agent 引擎和项目文件可以留在手机，但模型请求仍由用户配置的模型提供方处理，通常需要网络并可能产生费用。

## 目标架构

```text
Android UI
  ├─ Host Registry / Active Host
  │    ├─ LocalHost -> LocalRuntimeController -> PRoot Linux -> Node.js -> DSH
  │    └─ RemoteHost -> HTTPS / SSH / encrypted tunnel -> DSH
  └─ DshClient (typed RPC + multiplexed event stream)
       ├─ sessions / prompts / events
       ├─ files / workspaces / git
       ├─ tools / approvals / questions
       └─ plugins / skills / diagnostics
```

本机和远程必须复用同一套类型化 DSH 客户端协议。传输层不同，业务层不能分叉；不得通过猜测接口或静态假数据伪造会话、任务、审批或插件状态。

## Android 兼容策略

- Standard 维持 minSdk 24，继续支持 Android 7.0/7.1 远程工作台模式。
- 本机 Linux/DSH 运行时作为 API 26+ 能力单独启用；设备不满足条件时仍可使用远程模式。
- 运行时安装器必须先检查 ABI、可用存储、内存和系统版本；不支持的设备应给出原因，不能让主应用崩溃。
- 本机运行时的下载、校验、解压、升级与恢复必须独立于 APK 生命周期。

## 分阶段实施

### 阶段 0：架构与状态基础（本次开始）

- 定义运行时生命周期状态机和合法状态转换。
- 明确 APK、Linux rootfs、Node/DSH 引擎、用户数据四层的独立生命周期。
- 设计 API 24 远程兼容与 API 26+ 本机能力隔离。
- 建立单元测试，避免 UI 直接操纵进程或安装目录。

### 阶段 1：运行时安装与进程托管

- 选择可审计的 PRoot 启动方案和可复现的 rootfs/toolchain 构建方式。
- 为每个运行时发布带版本、ABI、文件长度和 SHA-256 的可信清单。
- 使用 staging 目录下载和解压；完整校验成功后原子切换，失败保留旧环境。
- 通过 Android 前台服务管理进程、日志、停止、崩溃检测和恢复；不承诺 Android 系统永不回收进程。
- 不在主线程执行下载、解压或进程 I/O。

### 阶段 2：本机 DSH 客户端

- 先读取并实现 DSH 官方类型化 RPC 与 multiplexed stream 契约。
- 建立 LocalHost 的 loopback 认证；本地端口只绑定 127.0.0.1，不监听局域网。
- 远程和本机共用会话、事件、文件与错误模型。
- 不把 WebView 当作唯一主界面。

### 阶段 3：移动工作站体验

- 原生会话列表、消息流、停止/继续/插话。
- 工具调用、审批与提问卡片；默认拒绝高风险操作，展示完整影响范围。
- 工作区文件浏览、编辑、Git 状态/diff/提交。
- Skills/MCP/插件目录、权限说明和按需启用。
- 后台任务通知、日志、诊断、数据导出和备份恢复。

### 阶段 4：远程与混合体验

- 保留 HTTPS 工作台，逐步补充 SSH/加密隧道。
- 主机切换不混淆会话、凭据和工作区归属。
- 本机任务和远程任务统一呈现，但明确标注执行主机。

## Agent 能力层（新增实现基础）

DSH Mobile 借鉴编程 Agent、通用任务 Agent、研究 Agent、工作流和多 Agent 协作产品的工程优势，但不把不同品牌的界面简单堆叠，也不绑定单一模型。

- **角色分工**：Planner、Researcher、Developer、Tester、Reviewer、General；角色由模型适配器实现，不在核心层写死厂商。
- **任务图**：步骤依赖、循环检测、状态转换、失败重试上限、取消和完成状态统一由 AgentTaskReducer 管理。
- **工具能力**：AgentToolBroker 只允许调用显式注册的工具；未知工具拒绝执行。
- **人工审批**：写文件、命令执行、网络和发布等风险操作默认要求逐次批准；批准绑定单次 invocation，五分钟过期且不可重放。
- **适配边界**：本次提交实现的是可测试的调度与安全内核，不包含模型 API、真实 MCP stdio 进程、浏览器自动化或 shell 执行器。未来通过受限 ToolHandler 接入本机/远程/MCP 工具，不能把接口存在等同于功能已上线。

### 本次新增的 Agent 内核验收点

- 依赖图必须无环；依赖步骤未成功时不得启动后续步骤。
- 单任务计划最多 64 个步骤；失败重试有上限。
- 工具未注册即拒绝；只读工具可按策略直接执行；有副作用的工具需逐次人工批准。
- 审批有过期时间、单次消费语义，不能用一次批准授权整个会话。

## 安全与可靠性不变量

1. 只执行应用管理目录内经校验的运行时文件；禁止从不可信路径执行二进制。
2. 清单校验失败、ABI 不匹配、空间不足或升级状态不明时 fail closed。
3. 安装/升级使用 staging + 原子切换；不得覆盖用户工作区。
4. 卸载/重置前必须明确说明会删除哪些会话、配置和项目文件，并提供导出途径。
5. 工具审批与沙箱是两个独立边界。PRoot 不是安全沙箱，不能把“容器内 root”宣传为 Android root 或强隔离。
6. 本机服务只监听 loopback；访问凭据使用随机高熵令牌并限制文件权限。
7. 前台服务和通知用于提升后台存活概率，不承诺绕过 Android 厂商省电策略。
8. 不自动重放结果未知的写操作、命令或模型工具调用。

## 上游参考与许可证

DSH Go 的公开实现可用于理解本机 PRoot/Ubuntu/Node 生命周期和本机/远程统一客户端的产品设计，但其仓库采用 AGPL-3.0。当前 DSH Mobile 不直接复制或改编其 Kotlin/Dart 源码、构建脚本或打包产物。若未来决定复用或移植 AGPL 组件，必须先评估整个分发组合的许可证义务并明确选择兼容的发布策略。

参考：
- https://github.com/ccch1mneyyy/dsh-Go
- https://github.com/ccch1mneyyy/dsh-Go/blob/main/docs/architecture.md
- https://github.com/ccch1mneyyy/dsh-Go/blob/main/docs/guide/zh/03-engine-hosts.md
- https://github.com/deepseek-ai/deepseek-harness

## 当前交付边界

本次提交建立状态机与架构契约，不代表本机 Linux/DSH 引擎已经安装或运行。只有阶段 1、阶段 2 的真实设备验收完成后，才可以把“本机模式”标记为可用。

### 当前代码进展（2026-12-18）

- 已加入 `LocalRuntimeManifest`：先用发布公钥验证 ECDSA-SHA256 detached signature，再解析并约束 ABI、版本、HTTPS 下载地址、ZIP 文件名、压缩/解压体积、SHA-256 和可执行文件白名单。仓库尚未配置正式发布公钥和签名发布流程，不能用测试密钥发布。
- 已加入 `LocalRuntimeInstaller`：在 IO dispatcher 下载，拒绝 HTTP/跨域重定向，限制下载长度；完成签名清单校验、归档 SHA-256 校验、解压和版本激活。支持阶段与下载进度回调。
- 已加入 `LocalRuntimeBundleVerifier`：按签名清单核对压缩包字节数与 SHA-256；`LocalRuntimePermissions` 只为签名清单明确列出的文件设置应用所有者可执行权限。
- 已加入 `SecureZipExtractor`：仅解压到全新 staging 目录，拒绝路径穿越、绝对路径、重复条目和覆盖，并限制条目数及累计解压字节数；失败清理 staging。不会信任 ZIP 权限位。
- 已加入 `LocalRuntimeActivation`：使用同一文件系统内的原子目录移动和原子版本指针，保留上一版本并支持回滚；只激活 staging 下经校验的目录。
- 当前仍没有可信、可复现并可合法分发的 arm64-v8a rootfs + PRoot + Node.js + DSH runtime bundle，也没有正式签名公钥；因此还不能真正安装或启动本机 DSH。
- `LocalRuntimeProcessHost` 继续负责签名清单白名单进程的安全启动；新增 `RuntimeLifecycleSupervisor` 管理存活探测、有限次数指数退避重启、显式停止和失败终态。
- 新增 API 26+ `LocalRuntimeService` 前台服务，以 Android 14 special-use FGS 类型显示运行通知并持有进程生命周期。它只接受应用内注册的进程工厂，不从 Intent 接收命令或可执行路径；尚未完成真机后台策略与 Play 政策验收。
- 新增 `LocalRuntimeAcpLauncher` 和 `AcpStdioClient`：仅允许签名清单白名单可执行文件，stdin/stdout 使用 NDJSON JSON-RPC，stderr 独立收集；支持 ACP v1 initialize、session/new/list/resume/close、session/prompt、session/cancel、配置选项、session/update 和一次性权限请求。ACP 请求帧限制为 1 MiB，进程异常退出会失败关闭并清理子进程。
- ACP 会话协议依据 DeepSeek Harness 上游 `@deepseek-ai/dsh-acp` 当前自动化协议实现。该协议不提供终端、客户端文件系统、Git diff、交互式审批 UI 或计划卡片；这些功能不能通过虚构 ACP 方法实现，必须由单独的本机工作区工具/MCP 层提供。
- 新增 `AcpModelAdapter`，从 DSH 的真实 `configOptions` 读取模型和 reasoning_effort 选项，并通过 `session/set_config_option` 更新；没有硬编码模型厂商、API 地址或模型 ID。
- 新增 `AcpAgentScheduler`：按依赖 DAG 调度多个独立 ACP 会话，传递已完成依赖的结果，支持有限重试和取消；步骤 ACP session ID 与任务状态保存在 SQLite，以便应用/进程重启后尝试恢复未完成步骤。恢复时仍需 DSH 进程和持久化会话可用。
- 新增原生工作台入口、ACP 聊天流和一次性权限确认弹窗。聊天只有在受验证的本机 DSH 进程和 ACP 会话可用时才可用；审批界面默认拒绝，批准仅对当前调用生效。
- 原生终端、工作区文件浏览/编辑和 Git 状态/diff/提交仍未完成。当前界面明确标记这些模块尚未接入，不展示模拟结果；它们需要单独的受限工具执行器、文件权限模型和 Git 工作区适配器。
- `LocalRuntimeAcpLauncher` 目前是经签名可执行文件校验的 stdio 启动接缝；真实 PRoot rootfs 映射、Node/DSH 启动参数、正式 bundle 和端到端健康检查仍未完成。不能把 ACP 客户端代码存在等同于本机 DSH 已可运行。
- 本轮新增代码尚未获得与最新 PR head SHA 对应的 CI 结果；先前 workflow run `50295864456` 的 Standard job 成功，但 Tailscale job 最终被取消，不能据此宣称本轮代码通过完整构建。- 已加入 `LocalRuntimeProcessHost` 的受限进程启动基础：只执行签名清单白名单中的可执行文件，使用参数数组而非 shell 字符串，设置独立 HOME/TMPDIR，收集 stdout/stderr，并等待指定 loopback TCP 端口可连接后报告启动成功；停止时先发出正常终止信号，再在宽限期后强制结束。该类目前没有接入真实 DSH 启动参数，也没有 Android 前台服务、崩溃恢复或持久化；端口探测不能证明子进程没有同时监听局域网地址，因此在上游服务端绑定策略得到确认前，不应将其暴露给不可信网络。\n- 尚未实现 Android 前台服务进程托管、PRoot/Node/DSH 的真实启动参数与端到端健康检查、真实 ACP/MCP subprocess transport 和 DSH session API。\n- Agent 内核目前没有接入真实模型规划器、MCP server、shell/browser/workspace 执行器或任务持久化；尚不能对用户承诺“自主开发 Agent”已可用。\n- 原生会话/终端/文件/Git/审批 UI 与本机/远程统一路由界面仍未完成。上述内容仍是后续阶段，不可标记为已完成。
