# Tailscale 隧道集成设计

## 目标

把当前“手动输入 HTTPS 地址”的连接壳升级为可选的应用内 Tailscale 隧道连接，同时保留不需要隧道的标准连接模式。隧道必须是应用专用路由，不得意外接管手机上其他应用的网络。

## 已核实的上游约束

- Tailscale 官方 Android 客户端的最低系统版本是 Android 8.0（API 26）；官方 `tailscale-android` 仓库通过 Go / gomobile 生成 Android AAR，Makefile 的绑定目标也指定 Android API 26。
- DSHgo 的现有实现使用 `libtailscale.Application` 和 LocalAPI（`/localapi/v0/`）驱动引擎状态、交互登录、登出及通知；VPN 由 Android `VpnService` 承载。
- DSHgo 的 VPN Builder 使用 `addAllowedApplication(getPackageName())` 限制应用路由范围。若无法设置应用白名单，应当失败关闭，不能退化成全设备 VPN。
- DSHgo 的手机端构建依赖外部生成的 `libtailscale.aar`，不是仅添加一个 Maven 依赖就能完成的集成。

参考：
- https://github.com/tailscale/tailscale-android
- https://github.com/tailscale/tailscale-android/blob/main/Makefile
- https://github.com/just-a-FA-for-name/DSHgo

## Android 版本策略

本项目当前标准客户端最低版本为 API 24，且需兼容 Android 7.1/API 25 设备。不能为了隧道功能直接提高整个应用的 minSdk。

采用独立 product flavor：
- `standard`：minSdk 24，继续支持手动 HTTPS 工作台连接，不声明或启动 VPN Service。
- `tailscale`：minSdk 26，包含 `libtailscale.aar`、隧道实现和 VPN Service。

两个 flavor 共享连接管理、WebView 安全策略、文件选择器和 UI。Tailscale 依赖与 API 26+ 的 VPN 生命周期代码只能放在隧道 flavor 的 source set 中，避免标准 APK 在 API 24/25 上加载不存在的类或原生库。

在官方 AAR 的构建链、许可证/NOTICE、ABI 覆盖和可复现性验证完成前，不把未验证的二进制提交进仓库，也不让标准 flavor 依赖它。

## 建议模块边界

```
app/
  src/main/                 # 连接配置、工作台 WebView、安全策略、文件能力
  src/standard/             # NoopTunnelController
  src/tailscale/            # TailscaleTunnelController、TailscaleVpnService、通知
  libs/tailscale/            # CI 生成或受校验的 libtailscale.aar（不提交密钥）
```

主代码只依赖窄接口，不直接引用 gomobile 生成类：

- `start()` / `stop()`
- `loginInteractive()`
- `logout()`
- `observeState()`
- `listPeers()`
- `diagnostics()`

标准 flavor 提供明确的“不启用隧道”实现；隧道 flavor 才绑定 libtailscale。UI 必须区分“未登录”“正在登录”“连接中”“已连接”“需要重新认证”“被系统撤销”和“引擎错误”，不能把状态查询失败显示为未登录。

## VPN 与网络安全要求

1. 登录、LocalAPI 调用和状态轮询全部在后台线程执行；UI 只消费不可变状态快照。
2. 交互登录 URL 必须验证为 HTTPS，并通过系统浏览器打开；不得把 URL 中的凭据写入日志。
3. VPN 仅允许本应用 UID；白名单设置失败时拒绝建立隧道。
4. 使用 Android `VpnService.prepare()` 请求用户授权；处理授权撤销、服务销毁、进程重建和前台服务通知。
5. 监听物理网络变化，正确更新底层网络与 DNS；Wi-Fi/蜂窝切换不得导致 VPN 死锁或无限重启。
6. LocalAPI/通知内容不得记录访问令牌、登录 URL、聊天内容或完整工作台地址。
7. 设备发现只查询 tailnet peers；不得扫描公网或局域网任意网段。
8. 发现结果需经过服务端身份/证书校验与端点策略校验后才能加载，不允许通过跳过 TLS 校验“解决”证书问题。

## 分阶段实施与验收

### A. 可复现的 AAR 构建
- 固定 Tailscale 上游 commit/tag、Go、gomobile、Android NDK 与 SDK 版本。
- CI 构建 AAR 并校验 SHA-256、ABI 列表和许可证文件。
- 验收：干净 CI 环境可重复构建；标准 flavor 不需要 Go 或 AAR。

### B. 隧道 flavor 最小闭环
- 添加独立 flavor 和 minSdk 26。
- 实现引擎启动、VPN 授权、交互登录、状态观察、登出与停止。
- 验收：API 26+ 真机可登录/断开；API 24/25 标准 APK 仍可安装；VPN 只代理本应用。

### C. MagicDNS 与 peer 发现
- 从 Tailscale status/peer 数据读取设备名称、在线状态和 tailnet IP。
- 通过受信任的 DSH PC 插件信息端点探测服务，不硬编码端口或猜测会话 API。
- 验收：多设备、离线设备、名称冲突、端点不可达和重新认证均有可解释状态。

### D. 工作台代理与 DSH 协议
- 对照配套 PC 插件源码，复用真实认证、桥接、WebSocket/SSE 与本地回环转发协议。
- 不自行发明 `/api/session` 等后端路径。
- 验收：真实会话、任务、流式消息及文件能力均通过端到端测试；没有 PC 插件时明确提示，不展示伪造数据。

## 当前状态

本文件是集成设计与验收约束，不代表 Tailscale 已经集成。当前可安装的标准 APK 仍保持 API 24；隧道 flavor、AAR 构建、VPN Service 和 peer discovery 尚未实现。
