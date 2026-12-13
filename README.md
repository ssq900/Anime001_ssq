# DSH Mobile

DSH Mobile 是面向 Android 的 DSH（DeepSeek Harness）移动工作台客户端。它不是动漫播放器，也不包含动漫聚合、视频播放或番剧规则功能。

## 当前状态

当前版本提供安全的远程工作台 WebView 容器：
- 配置并记住 DSH Web 工作台 HTTPS 地址；
- WebView 导航限制在已配置的同源地址；
- 禁用文件访问、内容访问和混合内容；
- 不向远程网页注入 Android JavaScript 接口；
- GitHub Actions 自动构建 Android Debug APK。

> 重要：本仓库目前没有随包提供完整 DSH Harness / Node.js 运行时，也没有实现 DSH 专用会话、工具调用、插件或审批 RPC 协议。请先部署可访问的 DSH Web 工作台，再在应用中填写 HTTPS 地址。不会再把一个返回静态测试 HTML 的 Node HTTP 服务描述为完整 DSH 引擎。

## 构建

本项目使用 Android Gradle Plugin 8.2.2、Gradle 8.2 和 JDK 17。可在 Android Studio 中打开项目，或使用 CI 工作流构建：

```bash
gradle assembleDebug
```

APK 输出路径：`app/build/outputs/apk/debug/app-debug.apk`。

## 安全边界

- 远程连接必须使用 HTTPS。
- WebView 不启用 file/content URL 访问，也不允许混合内容。
- 页面导航限制在用户配置的同源站点。
- 当前版本不提供任意 Shell 执行能力。
- 请勿将未经信任的 DSH 服务端暴露到公网。
