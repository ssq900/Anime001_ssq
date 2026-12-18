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
- **适配边界**：模型路由由 DSH 管理，移动端通过 ACP 公布的配置选项切换；本次新增 ACP 会话调度和本机工作区文件/受限命令/Git 基础服务，但没有直接模型 API、真实 MCP server/stdio 工具桥、浏览器自动化或 PRoot 内完整 Shell。不能把接口存在等同于功能已上线。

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
- `LocalRuntimeProcessHost` 继续负责签名清单白名单进程的安全启动；新增 `RuntimeLifecycleSupervisor` 管理存活探测、有限次数指数退避重启、显式停止和失败终态。进程输出按 UTF-8 收集。
- 新增 API 26+ `LocalRuntimeService` 前台服务，以 Android 14 special-use FGS 类型显示运行通知并持有进程生命周期。它只接受应用内注册的进程工厂，不从 Intent 接收命令或可执行路径；尚未完成真机后台策略与 Play 政策验收。
- 新增 `LocalRuntimeAcpLauncher` 和 `AcpStdioClient`：仅允许签名清单白名单可执行文件，stdin/stdout 使用 NDJSON JSON-RPC，stderr 独立收集；支持 ACP v1 initialize、session/new/list/resume/close、session/prompt、session/cancel、set_config_option、session/update 和一次性权限请求。ACP 请求帧限制为 1 MiB，异常退出会清理子进程。
- ACP 会话协议依据 DeepSeek Harness 上游 `@deepseek-ai/dsh-acp` 自动化协议实现。它不提供终端、客户端文件系统、Git diff 或面向人的 UI；这些功能由独立本机工作区服务实现，不虚构 ACP 方法。
- 新增 `AcpModelAdapter`，按 DSH 实际 `configOptions` 的 provider 分组和 `currentValue` 解析模型/推理选项，并通过 `session/set_config_option` 更新；没有硬编码模型厂商、API 地址或模型 ID。
- 新增 `AcpAgentScheduler`：按依赖 DAG 调度多个独立 ACP 会话，传递已完成依赖结果，支持有限重试和取消；步骤 ACP session ID 与任务状态保存在 SQLite，应用/进程重启后可尝试恢复。恢复依赖 DSH 进程和持久化会话仍然可用。
- 新增原生工作台入口、ACP 聊天流、模型配置选择、任务历史/步骤查看，以及一次性权限确认弹窗。审批默认拒绝，批准仅对当前调用生效。
- 新增 `WorkspaceFileService` 和原生文件页：工作区内目录浏览、文本读取、编辑/新建、1 MiB 限制、SHA-256 乐观并发检查、原子写入；拒绝路径穿越和符号链接。
- 新增 `WorkspaceCommandExecutor` 和原生受限终端页：只直接启动签名清单白名单可执行文件，不调用 Shell，拒绝管道/重定向/命令链，单次执行需确认并限制超时和输出大小。它目前不是 PRoot 内 Linux 交互式终端；guest rootfs 映射和命令桥仍待实现。
- 新增 `WorkspaceGitService` 和原生 Git 页：状态、diff、暂存和 commit；暂存/提交需单次确认。实际可用性依赖签名运行时清单提供设备可执行的 git 命令或后续 PRoot guest 命令适配，尚未在真实 runtime bundle 上验证。
- 原生工作台各页在运行时或工具缺失时明确显示不可用状态，不展示模拟结果。MCP server/工具桥、浏览器自动化、远程/本机统一路由和后台任务通知仍未完成。
- `LocalRuntimeAcpLauncher` 目前是经签名可执行文件校验的 stdio 启动接缝；真实 PRoot rootfs 映射、Node/DSH 启动参数、正式 bundle 和端到端健康检查仍未完成。不能把 ACP 客户端代码存在等同于本机 DSH 已可运行。
- 本轮新增代码尚未获得与最新 PR head SHA 对应的 CI 结果；先前 workflow run `50295864456` 的 Standard job 成功，但 Tailscale job 最终被取消，不能据此宣称本轮代码通过完整构建。

## 2026-12-18 后续改进：有界并行 Agent 调度

AcpAgentScheduler 已从单步骤串行调度升级为有界并行 DAG 调度：

- 默认最多并行 3 个只读步骤，配置范围为 1..8；PLANNER、RESEARCHER、REVIEWER 可并行，DEVELOPER、TESTER、GENERAL 等可能修改工作区的步骤始终串行。
- 每个步骤使用独立 ACP session；底层 stdio JSON-RPC 客户端负责请求多路复用。
- 只有全部依赖步骤成功后才会启动后续步骤；已有只读步骤完成前不会启动写入步骤，避免同一工作区的读写竞争。
- 任务状态更新与 SQLite 持久化串行化，避免并发回调覆盖状态。
- 取消操作会向所有活动 ACP session 发送取消请求，而不是只取消最后一个 session。
- 每个步骤仍受最大尝试次数限制；达到上限后停止后续调度，并将未执行步骤标记为跳过。写入角色严格串行；只读角色的提示约束是行为策略，不替代 ACP 工具权限与人工审批。
- 新增 reducer 测试，验证同一任务可以同时有多个 RUNNING 步骤，以及依赖门控。

并行度是有界的，不代表模型供应商一定会同时接受全部请求；实际并发能力取决于 DSH ACP runtime、模型限流和设备资源。取消、进程退出恢复和真实并发吞吐仍需结合真实 DSH runtime 进行集成测试。

### 当前尚未完成的关键能力

- 尚未接入真实、可复现、可合法分发的 rootfs + PRoot + Node.js + DSH bundle，也未配置正式发布签名公钥。
- ACP 尚未在正式 runtime bundle 上完成端到端验收。
- 当前受限命令执行不是完整 PRoot Linux 交互式终端。
- MCP server/stdio 工具桥、浏览器自动化、统一远程 RPC 和完整后台任务通知仍待实现。
- Android 前台服务、厂商后台策略及长时间运行需要真机验收。
- 任务正文现通过 Android Keystore 管理的 AES-GCM 密钥加密后写入 SQLite，任务 ID 作为认证附加数据；任务 ID、状态和时间戳等索引元数据仍可见，尚未使用 SQLCipher 进行整库加密。


## 2026-12-18 后续安全改进：任务内容加密

- AgentTaskStore schema 升级到 v2；新任务正文使用 AES-GCM 加密后存入 payload_encrypted。
- AES 密钥由 Android Keystore 生成和保护，不以明文写入应用数据库。
- 每次加密使用新的随机 IV；任务 ID 作为 GCM AAD，防止密文在不同任务记录间调换。
- v1 数据库升级时先加密旧 payload，再清空原 goal/payload 明文列；迁移失败则由 SQLite 升级事务回滚。
- 任务 ID、状态、创建/更新时间仍保留为可查询元数据；这不是 SQLCipher 整库加密。
- AndroidManifest 已关闭应用自动备份，避免恢复数据库却缺少对应 Keystore 密钥。
- 新增单元测试覆盖加解密、随机 IV、篡改检测和任务 ID 绑定；SQLite 开启 secure_delete 以减少旧明文残留。


## 2026-12-18 后续可靠性加固：有界任务数据

- ACP 单步骤输出设置 64 KiB 字符上限；超过上限时保留前段内容并附加截断提示，避免长会话无限增长内存及 SQLite 任务正文。
- 任务 AES-GCM 编解码设置 1 MiB 明文上限和对应密文封套上限；超限输入在加密/解密入口直接拒绝。
- 这些限制是资源保护措施，不代表 ACP 对端或 Android 进程具有完整资源隔离；真实 runtime 仍需单独限制 CPU、磁盘、网络和子进程。
- 最新合并提交 `8c4b81558c97a1a3e9e2aad2db8e7ebd120a81b1` 的 Standard API 24+ 与 Tailscale API 26+ CI job 均已成功；Tailscale job 已从固定上游源码构建官方 AAR，并完成 Tailscale flavor APK 构建与产物上传。

## 2026-12-18 用户可配置资源上限与任务恢复

- Agent 单步骤输出默认 64 Ki 字符，可在原生工作台设置中调整至 4 Ki–1 Mi 字符。
- AES-GCM 任务正文默认 1 MiB，可在设置中调整为 1–16 MiB。新建存储实例按当前配置执行写入上限；读取仍允许历史任务（最大支持 16 MiB），避免降低限制后旧任务无法恢复。
- 任务记录增加加密保存的 workspace canonical path。仅当当前工作区与记录绑定路径一致且任务仍有可恢复步骤时显示恢复入口。
- 终端/Git 增加当前分支、最近提交、暂存 Diff 和取消暂存；写操作仍需逐次确认。
