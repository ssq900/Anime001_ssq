# DSH Mobile

DSH Mobile 是 Android 端的 DeepSeek Harness 移动工作台客户端，不是动漫播放器。

## 当前已实现

- 多个 HTTPS 工作台连接配置，可快速切换与删除。
- 连接配置使用 Android Keystore AES-256-GCM 加密后保存在本机。
- 连接前使用 OkHttp 异步探测服务可达性，避免网络请求阻塞界面。
- WebView 同源导航约束、禁止明文 HTTP、文件/内容 URL 访问及混合内容。
- 禁止第三方 Cookie，TLS 证书错误直接拒绝，不提供忽略证书错误的选项。
- 主页面网络故障按 2 / 4 / 8 / 16 / 30 秒退避重试；暂停应用时取消网络请求和重试。
- WebView 进度与页面标题状态展示，销毁时清理 WebView 和请求。
- 网页文件选择器接入 Android 系统文档选择器，支持网页主动发起的单选/多选文件选择，不申请整盘存储权限；实际上传仍由工作台服务端能力决定。
- 支持工作台同源 HTTPS 文件下载，通过 Android「创建文档」选择保存位置，流式写入不把整个文件载入内存；请求 Cookie 仅发送到已配置的同源服务器，拒绝跨域重定向。
- 网页请求麦克风时才申请 Android 录音权限；只允许已配置同源 HTTPS 工作台请求音频采集，拒绝摄像头及其他来源的 Web 权限。\n- 新增 Tailscale LocalAPI 状态解析器：仅从在线 Peer 中提取格式正确的 `*.ts.net` MagicDNS 名称，生成 HTTPS 候选地址；不使用裸 IP 绕过 TLS 身份校验，不接受任意域名或不完整状态。该解析器目前尚未连接到真实 Tailscale 引擎。

## 重要的集成边界

当前实现是安全的 HTTPS 工作台客户端外壳与连接管理层。它**尚未**集成 DSHgo 的 Tailscale libtailscale、VPN Service、真实 peer 自动发现、PC 端插件桥接、会话/任务原生 RPC、文件断点续传或审批协议。MagicDNS 状态解析逻辑已实现并有单元测试，但尚未接入隧道引擎，也不会在当前版本中显示虚假的设备列表。

参考项目 [DSHgo](https://github.com/just-a-FA-for-name/DSHgo) 的实际架构可知，完整的自动发现与资源代理依赖手机端隧道、PC 端配套插件以及两端一致的桥接协议。单独复制 Android UI 或猜测 API 路径并不能构成可用集成。本仓库会先保持连接管理与安全边界清晰，再逐步实现可验证的协议适配；没有后端配套时不会展示虚假的会话、任务或插件数据。

## 下一阶段路线

1. **隧道与发现**：独立 Tailscale flavor，应用内登录、专用 VPN 生命周期、MagicDNS peer discovery 和端点身份校验。
2. **工作台桥接**：确定 PC 插件接口、认证 Cookie 生命周期、SSE/WebSocket 透传与本地回环代理的兼容协议。
3. **会话与任务**：以真实 DSH Web API/事件流为依据实现会话列表、消息流、子智能体与后台任务状态。
4. **文件传输**：用户选择器、多文件队列、分块上传、偏移确认、断点恢复及重复提交保护。
5. **工具审批与插件**：显示真实调用参数与权限范围，支持一次性/持久授权、拒绝和审计记录。
6. **质量**：协议契约测试、网络切换/弱网测试、真机兼容测试、Debug/Release 双构建与签名验证。\n\n当前新增的 `TailnetPeerParser` 单元测试覆盖在线状态、MagicDNS 域名校验、大小写/尾点归一化、恶意 URL 拒绝和异常状态数据；CI 会先运行 `testDebugUnitTest`，通过后才打包 Debug APK。

当前文件传输能力边界：文件选择和同源下载已接入 Android 系统选择器；大文件分块上传、断点续传、下载断点恢复仍未实现，需与 PC 插件及 DSH 端传输协议一起完成。

Tailscale 集成约束和验收标准见 [docs/TAILSCALE_INTEGRATION.md](docs/TAILSCALE_INTEGRATION.md)。该文档是设计方案，不代表隧道功能已经实现。

## 构建

项目使用 Android Gradle Plugin 8.2.2、Gradle 8.2 和 JDK 17：

```bash
gradle testDebugUnitTest assembleDebug
```

APK 输出：app/build/outputs/apk/debug/app-debug.apk。

最低 Android 版本：API 24。CI 对同一 PR 分支的 push 与 pull_request 事件使用同一并发组，避免重复构建；Gradle worker 限制为 2，降低依赖下载高峰时的资源竞争。

## 安全原则

- 只允许 HTTPS 远程工作台地址；连接地址不允许嵌入用户名、密码、查询参数或 Token。
- 本机连接配置通过 Android Keystore 加密。
- 不忽略 TLS 证书错误，不允许明文混合内容。
- WebView 不注入 Native JavaScript Bridge，不开放任意 Shell 执行。
- 外部站点只允许用户手势触发后交由系统浏览器打开。
- 不在客户端伪造服务端会话、任务、插件或审批状态。
