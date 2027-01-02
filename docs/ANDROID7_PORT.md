# VineOS Android 7.1 (`android7-port`) 适配说明

本文件记录 Android 7.1.1（API 25）宿主适配的技术路线、改造范围、验证方式和验收标准。

## 1. 目标与边界

| 项目 | 约定 |
|---|---|
| 宿主系统 | Android 7.1.1，API 25 |
| 权限方案 | Shizuku UserService，以 ADB Shell（UID 2000）身份执行容器操作 |
| Root | 不作为必要条件；有 root 时同一通道同样可用 |
| CPU ABI | 运行时读取 `Build.SUPPORTED_ABIS` / `abilist`，不预设 32 位或 64 位 |
| 首个 Guest | Android 7.1.2，API 25 |
| 后续 Guest | Android 9、11、12 |
| 编译基线 | `minSdk = 25`，保留 `compileSdk = 37`、`targetSdk = 37` 与现有依赖版本 |

本轮不修改 QEMU 与 framebuffer 的核心渲染/模拟实现，只改造构建基线、权限通道、文件描述符传递和诊断能力。

## 2. 核心架构

```
VineOS App 进程（untrusted_app）
  Compose UI / Room / ROM 管理 / 实例数据库
  VineVMManager ── AIDL Binder + ParcelFileDescriptor ──┐
  VineRuntime（仅负责 Surface 渲染、触摸/按键事件）        │
                                                         ▼
Shizuku UserService（VineShizukuService，UID 2000 / Shell）
  NamespaceManager / Container
  Namespace / Mount / Loop / Binfmt / Guest init
                                                         │
                                                         ▼
Android 7.1.1 Linux Kernel（SELinux / Capabilities / Device Nodes）
```

关键点：

- `Container::start()` 只在 `VineShizukuService` 所在进程执行；App 进程不再直接调用本地 `Container::start()` 并把它误认为 Shizuku 权限。
- Shizuku 不可用或未授权时才回退到本地 App-UID runtime，并在实例诊断中明确标记 `Backend : local-app-uid`。
- 由于 Shell 进程不能遍历 App 私有目录，`rootfs.img` 与 `qemu-arm` 以 `ParcelFileDescriptor` 跨 Binder 传递；Shell 侧运行时目录为 `/data/local/tmp/vineos`。
- Guest 的 framebuffer 与 uinput 位于 Shell 创建的挂载树内，由 `openFramebuffer()` / `openUinput()` 把 FD 传回 App 进程，App 侧用独立的外部显示会话句柄（`1 << 40` 起始）驱动渲染和输入。
- Shizuku 服务断开时 `VineVMManager` 通过 `serviceLost` 把所有 Shizuku 实例置为 `ERROR`，`VineShizukuService.destroy()` 调用 native `shutdown()` 清理容器与 loop 设备。

## 3. 任务清单与状态

| 编号 | 任务 | 交付/落点 | 状态 |
|---|---|---|---|
| A7-001 | Android API 25 构建基线 | `app/build.gradle.kts`（minSdk 25、`ANDROID_PLATFORM=android-25`、legacy JNI 解包）、`CMakeLists.txt`（允许 API 25） | 已完成 |
| A7-002 | Android 7 Manifest 兼容 | 移除 API 31 的 `dataExtractionRules` 引用，保留 `fullBackupContent`，`extractNativeLibs=true`，补充 API 25 传统启动图标 | 已完成 |
| A7-003 | 依赖最低 API 审计 | 见下表，现有依赖全部支持 minSdk ≤ 25，无需降级 | 已完成 |
| A7-004 | ABI 自动诊断 | `AbiCompat.deviceDiagnostics()`：读取运行时 ABI/位数/内核架构/推荐 Guest ABI | 已完成 |
| A7-005 | Shizuku 服务生命周期 | 扩展 `IVineShizukuService.aidl`，`ShizukuManager` 持久绑定 runtime 服务并处理 binder death | 已完成 |
| A7-006 | Shell 文件访问通道 | `rootfs.img` / `qemu-arm` 用 `ParcelFileDescriptor` 传入 Shell；fb/uinput FD 回传 App | 已完成 |
| A7-007 | Shizuku Native Runtime | 新增 `shizuku_runtime.cpp` JNI；容器在 Shell 进程内启动、查询、停止；loop 分配加锁并清理 | 已完成 |
| A7-008 | 权限能力矩阵 | `probeCapabilities()` 探测 17 项能力并区分权限/SELinux 与内核不支持；设置页展示矩阵 | 已完成 |
| A7-009 | Android 7 安装测试 | APK 真机安装验证 | 待真机执行 |
| A7-010 | Guest 启动测试 | Android 7.1.2 Guest 真机启动报告 | 待真机执行 |

## 4. 依赖最低 API 审计（A7-003）

| 依赖 | 版本 | AAR minSdk | 结论 |
|---|---|---|---|
| androidx.core:core / core-ktx | 1.19.0 | 23 | 兼容 API 25 |
| androidx.lifecycle:lifecycle-* | 2.11.0 | 23 | 兼容 |
| androidx.activity:activity(-compose) | 1.13.0 | 23 | 兼容 |
| androidx.compose BOM | 2026.08.00 | 21–23 | 兼容 |
| androidx.navigation:navigation-compose | 2.9.8 | 21 | 兼容 |
| com.google.dagger:hilt-android | 2.60.1 | 14 | 兼容 |
| androidx.hilt:hilt-*-compose | 1.4.0 | 23 | 兼容 |
| androidx.room:room-* | 2.8.4 | 23 | 兼容 |
| androidx.datastore:datastore-preferences | 1.2.1 | 23 | 兼容 |
| io.coil-kt:coil-compose | 2.7.0 | 21 | 兼容 |
| dev.rikka.shizuku:api | 13.1.5 | 24 | 兼容（UserService 在 API 24+ 可用） |
| dev.rikka.shizuku:provider | 13.1.5 | 23 | 兼容 |
| okhttp / coroutines / serialization | 5.5.0 / 1.11.0 / 1.11.0 | JVM jar | 兼容 |

## 5. 能力矩阵与错误分类

`VineShizukuService.probeCapabilities()` 在一次性 fork 子进程中探测以下项目，避免污染长生命周期服务进程：

- `unshare`：mount / pid / uts / ipc / user / combined
- `mount`：private remount、tmpfs
- `pivot_root`
- `/dev/loop-control`（只取空闲编号，不绑定镜像）
- `mknod`、`/dev/binder`、`/dev/ashmem`、`/dev/uinput`、`binfmt_misc`
- cgroup 写权限、`/data/local/tmp` 可写
- 运行身份：uid/euid/gid、SELinux context、kernel arch、`abilist`、`zygote`、`CapEff`、AArch32 支持

错误分类规则：

| errno | 分类 | 含义 |
|---|---|---|
| 0 | OK | 能力可用 |
| EPERM(1) / EACCES(13) | PERMISSION_DENIED | Shell 权限或 SELinux 拒绝 |
| ENOSYS(38) / EINVAL(22) / EOPNOTSUPP(95) | KERNEL_UNSUPPORTED | 内核不支持 |
| ENOENT(2) | MISSING | 设备节点或文件不存在 |
| EBUSY(16) | BUSY | 资源被占用 |

`containerReady` 仅当 `unshare(combined)`、`mount private`、`mount tmpfs`、`loop-control` 四项均成功时为 true；其余能力（binder、ashmem、uinput、binfmt_misc、cgroup）单独展示，不阻塞启动但会在诊断中标注。

## 6. 无 Root 启动的说明

- 非 root 调用者（Shell UID 2000）在 `launch_init()` 中优先创建 user namespace，并把 guest UID 0 映射到宿主 Shell UID，使 guest init 在容器内表现为 root。
- 如果内核关闭 unprivileged userns，或 Shell 缺少 `CAP_SYS_ADMIN` 导致 `mount_rootfs()` / loop 挂载失败，能力矩阵会明确显示 `permission denied`，而不是伪装成 Shizuku 启动成功。
- 当前 `rootfs.img` 需位于实例目录（`<instance.storagePath>/rootfs.img`）；`.vrom` zip 自动解包与多分区 rootfs 组装不在本轮范围，缺失时会给出明确错误。
- `loop` 分配与挂载在 Shell 进程内串行化，失败或停止时通过 `LOOP_CLR_FD` + `MNT_DETACH` 清理，避免多实例争抢同一 loop 设备。

## 7. 验收标准

1. `./gradlew :app:assembleDebug` 通过，APK 的 `minSdkVersion=25`，可在 Android 7.1.1 真机安装。
2. 设置页显示设备 ABI 诊断（API、ABI 列表、主 ABI、64/32 位、内核架构、AArch32、推荐 Guest ABI）。
3. 连接 Shizuku 后运行能力探测，显示完整能力矩阵；权限不足与内核不支持能区分展示。
4. 实例启动时诊断显示 `Backend : shizuku-shell`；未连接 Shizuku 时明确回退为 `local-app-uid` 并给出原因。
5. Shizuku 断开后，运行中的 Shizuku 实例状态变为 `ERROR` 并释放显示会话。
6. A7-009/A7-010 需在 Android 7.1.1 真机完成；CI 只验证编译、lint 与单测，不宣称真机 Guest 已启动成功。
