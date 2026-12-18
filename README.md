# DSH Mobile

DSH Mobile 是 Android 端的 DeepSeek Harness 移动工作台客户端，不是动漫播放器。

## 使用指南

首次使用时，在顶部输入电脑端 DSH 工作台提供的 **HTTPS 地址**，点击“连接工作台”，随后按工作台页面提示完成登录。连接成功后，工作台页面会显示在主区域；底部导航提供后退、前进、刷新、首页和诊断。

- **保存地址**：输入地址后点击“保存”，可为连接设置易识别的名称；连接配置由 Android Keystore 加密保存在本机。
- **切换工作台**：点击顶部“连接列表”，选择已保存的服务器即可切换；长按/删除操作不会影响远程服务器。
- **连接诊断**：显示 HTTP 响应、往返延迟、TLS 版本和密码套件。401/403 通常表示服务器可达，但仍需登录或授权。
- **Tailscale 连接**：仅 Tailscale 版本提供隧道入口。先完成 VPN 授权并等待设备在线，再连接 MagicDNS 工作台地址。
- **文件上传/下载**：上传由网页调用系统文件选择器；下载时选择本机保存位置。出于凭据保护，下载只允许当前工作台同源 HTTPS 地址。
- **语音输入**：只有当前工作台明确请求麦克风时才会申请录音权限；拒绝权限不会影响普通文字操作。

如果连接失败，依次检查：电脑端工作台是否运行、HTTPS 地址是否正确、手机网络/VPN 是否可达、证书是否有效。不要关闭 TLS 验证，也不要将密码或 Token 拼进 URL。更完整的排查说明见 [docs/USER_GUIDE.md](docs/USER_GUIDE.md)。

## Android 构建变体

| 变体 | 最低 Android 版本 | 连接方式 |
|---|---:|---|
| Standard | API 24（Android 7.0） | 用户配置的 HTTPS 工作台地址 |
| Tailscale | API 26（Android 8.0） | 官方 libtailscale 内核、应用专用 VPN、MagicDNS 自动发现 |

API 24+ 的 Standard 版本不依赖 libtailscale，继续兼容 Android 7.1.1/API 25 设备。Tailscale 版本使用独立 flavor，不能安装到 API 25 设备。

## 已实现

- 多个 HTTPS 工作台连接配置，可快速切换与删除。
- 连接配置使用 Android Keystore AES-GCM 加密保存在本机。
- 连接前异步探测服务可达性；主页面网络故障按 2/4/8/16/30 秒退避重试。
- WebView 同源导航约束、禁止明文 HTTP、文件/内容 URL 访问及混合内容。
- 禁止第三方 Cookie；TLS 证书错误直接拒绝。
- 网页文件选择器接入 Android 系统文档选择器，支持单选/多选，不申请整盘存储权限。
- 工作台同源 HTTPS 文件下载，流式写入用户选择的文件；Cookie 仅发送到配置的同源服务器，拒绝跨域重定向。
- 网页请求麦克风时才申请录音权限；只允许已配置同源 HTTPS 工作台请求音频采集。
- Tailscale flavor 接入官方 LocalAPI、Android Keystore 加密状态存储、VPN 授权与前台服务生命周期。
- Tailscale flavor 的状态页支持登录/重新认证、连接、断开、退出账号及运行状态展示。
- MagicDNS 发现只接受明确在线且符合 `*.ts.net` 的 Peer；只探测 HTTPS/443，保留系统 TLS 证书链和主机名验证，不跟随重定向，不使用裸 IP 回退。
- 发现到 DSHgo 工作台后，将地址交给现有同源 HTTPS WebView。会话、实时连接、文件操作等仍由 PC 端配套插件的真实工作台桥接负责，不伪造 REST API。

## PC 端配套

Tailscale 自动发现要求桌面端安装并运行 DSHgo PC 插件。该插件通过 Tailscale Serve 发布工作台，并提供 DSH 认证 Cookie 和实际页面/实时连接桥接。DSH Mobile 不在手机端安装或执行桌面插件代码。

安装和更新桌面插件请遵循上游说明：
https://github.com/just-a-FA-for-name/DSHgo/tree/main/pc-plugin

## 构建与 CI

Standard 版本可在本地使用 JDK 17、Android SDK 34 和 Gradle 8.2 构建：

```bash
gradle testStandardDebugUnitTest assembleStandardDebug
```

Tailscale flavor 依赖官方 `libtailscale.aar`。CI 固定使用 `tailscale/tailscale-android` 提交 `9f5a8e8434b3ecdf99b248d7de67f6b66da47d22`，执行上游 `make androidsdk` 与 `make libtailscale` 生成 AAR，再运行：

```bash
gradle testTailscaleDebugUnitTest assembleTailscaleDebug
```

生成的 AAR 只在 CI 工作区使用，不提交到仓库。CI 分别上传 Standard API24+ 与 Tailscale API26+ APK。

## 仍需真机验收的范围

CI 编译成功不等于真实 tailnet 连接已在所有手机/网络上验证。以下项目仍需实体设备和配套 PC 插件进行端到端验收：

- Tailscale 交互登录、VPN 授权撤销及账号状态恢复。
- Wi-Fi/蜂窝网络切换后的隧道恢复与 MagicDNS 可达性。
- 不同桌面端 Tailscale Serve 配置下的工作台身份探测。
- DSHgo 认证 Cookie、WebSocket、语音和文件上传的完整交互。
- Android 14+ 前台服务策略和各厂商后台限制。

分块上传、断点续传、原生会话/任务 RPC、工具审批 UI 和原生插件管理尚未实现，不会把它们描述成已完成。

详细架构、权限边界和验收条件见 [docs/TAILSCALE_INTEGRATION.md](docs/TAILSCALE_INTEGRATION.md)。


## 移动端效率体验

- 最近使用的工作台优先显示，减少重复查找。
- WebView 下方提供后退、前进、刷新、返回工作台等单手操作。
- 连接诊断显示 HTTP 状态、往返延迟、TLS 协议和密码套件；不展示凭据或响应正文。
- 产品体验借鉴 Claude Code 的权限边界/会话连续性、Codex 的多任务/审查队列、Qwen Code 的计划模式/工具确认/MCP 扩展。具体可落地能力与依赖边界见 [docs/PRODUCT_EXPERIENCE.md](docs/PRODUCT_EXPERIENCE.md)。

注意：原生会话收件箱、后台任务推送、工具审批队列、diff/检查点、Skills/MCP/插件管理需要 DSHgo PC 插件先提供真实的类型化桥接协议；在协议具备前，客户端不会伪造这些状态或执行任意 Shell。

## 安全原则

- Standard 只允许 HTTPS 工作台地址；连接地址不允许嵌入用户名、密码、查询参数或 Token。
- Tailscale 发现只在引擎提供的在线 MagicDNS Peer 中进行；不接受任意域名或裸 IP TLS 降级。
- 不忽略 TLS 证书错误，不允许明文混合内容。
- VPN 路由只包含 DSH Mobile 应用，不接管其他应用的网络。
- 不开放任意 Shell 执行，不在客户端伪造会话、任务、插件或审批状态。
