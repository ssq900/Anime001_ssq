package com.hexadecinull.vineos.shizuku

enum class CapabilityState {
    OK,
    PERMISSION_DENIED,
    KERNEL_UNSUPPORTED,
    MISSING,
    BUSY,
    FAILED,
    UNKNOWN,
}

data class CapabilityEntry(val ok: Boolean, val errno: Int) {
    val state: CapabilityState
        get() = when {
            ok -> CapabilityState.OK
            errno == EPERM || errno == EACCES -> CapabilityState.PERMISSION_DENIED
            errno == ENOSYS || errno == EINVAL || errno == EOPNOTSUPP -> CapabilityState.KERNEL_UNSUPPORTED
            errno == ENOENT -> CapabilityState.MISSING
            errno == EBUSY -> CapabilityState.BUSY
            errno > 0 -> CapabilityState.FAILED
            else -> CapabilityState.UNKNOWN
        }

    val label: String
        get() = when (state) {
            CapabilityState.OK -> "正常"
            CapabilityState.PERMISSION_DENIED -> "权限不足（errno $errno）"
            CapabilityState.KERNEL_UNSUPPORTED -> "内核不支持（errno $errno）"
            CapabilityState.MISSING -> "不存在（errno $errno）"
            CapabilityState.BUSY -> "被占用（errno $errno）"
            CapabilityState.FAILED -> "失败（errno $errno）"
            CapabilityState.UNKNOWN -> "未知"
        }

    companion object {
        const val EPERM = 1
        const val ENOENT = 2
        const val EACCES = 13
        const val EBUSY = 16
        const val EINVAL = 22
        const val ENOSYS = 38
        const val EOPNOTSUPP = 95
    }
}

data class CapabilityMatrix(
    val uid: Int,
    val euid: Int,
    val gid: Int,
    val selinuxContext: String,
    val kernelArch: String,
    val abiList: String,
    val zygote: String,
    val capabilitiesHex: String,
    val hostSupportsAarch32: Boolean,
    val unshareMount: CapabilityEntry,
    val unsharePid: CapabilityEntry,
    val unshareUts: CapabilityEntry,
    val unshareIpc: CapabilityEntry,
    val unshareUser: CapabilityEntry,
    val unshareCombined: CapabilityEntry,
    val mountPrivate: CapabilityEntry,
    val mountTmpfs: CapabilityEntry,
    val pivotRoot: CapabilityEntry,
    val loopControl: CapabilityEntry,
    val loopNumber: Int,
    val mknod: CapabilityEntry,
    val binder: CapabilityEntry,
    val ashmem: CapabilityEntry,
    val uinput: CapabilityEntry,
    val binfmtMisc: CapabilityEntry,
    val cgroupWrite: CapabilityEntry,
    val dataTmp: CapabilityEntry,
) {
    val containerReady: Boolean
        get() = unshareCombined.ok && mountPrivate.ok && mountTmpfs.ok && loopControl.ok

    val entries: List<Pair<String, CapabilityEntry>>
        get() = listOf(
            "unshare（挂载命名空间）" to unshareMount,
            "unshare（PID 命名空间）" to unsharePid,
            "unshare（UTS 主机名）" to unshareUts,
            "unshare（IPC 命名空间）" to unshareIpc,
            "unshare（用户命名空间）" to unshareUser,
            "unshare（组合命名空间）" to unshareCombined,
            "挂载私有化" to mountPrivate,
            "挂载 tmpfs" to mountTmpfs,
            "pivot_root" to pivotRoot,
            "loop 控制设备" to loopControl,
            "创建设备节点" to mknod,
            "/dev/binder" to binder,
            "/dev/ashmem" to ashmem,
            "/dev/uinput" to uinput,
            "binfmt_misc" to binfmtMisc,
            "cgroup 写入" to cgroupWrite,
            "/data/local/tmp" to dataTmp,
        )

    val permissionBlockers: List<String>
        get() = entries.filter { it.second.state == CapabilityState.PERMISSION_DENIED }.map { it.first }

    val kernelBlockers: List<String>
        get() = entries.filter { it.second.state == CapabilityState.KERNEL_UNSUPPORTED }.map { it.first }

    val summary: String
        get() {
            if (containerReady) return "Shell 运行环境已具备命名空间、挂载和 loop 能力，可以启动容器"
            val reasons = buildList {
                if (permissionBlockers.isNotEmpty()) add("Shell 权限/SELinux 不足：${permissionBlockers.joinToString("、")}")
                if (kernelBlockers.isNotEmpty()) add("内核不支持：${kernelBlockers.joinToString("、")}")
            }
            if (reasons.isNotEmpty()) return "已阻止：" + reasons.joinToString("；")
            val missing = entries.filterNot { it.second.ok }.joinToString("、") { (name, entry) ->
                "$name（${entry.label}）"
            }
            return "缺少容器运行条件：$missing"
        }

    companion object {
        fun parse(raw: String): CapabilityMatrix {
            val fields = raw.split(';').mapNotNull { part ->
                val index = part.indexOf('=')
                if (index <= 0) null else part.substring(0, index) to part.substring(index + 1)
            }.toMap()
            fun entry(prefix: String) = CapabilityEntry(
                ok = fields["${prefix}_ok"] == "1",
                errno = fields["${prefix}_errno"]?.toIntOrNull() ?: 0,
            )
            return CapabilityMatrix(
                uid = fields["uid"]?.toIntOrNull() ?: -1,
                euid = fields["euid"]?.toIntOrNull() ?: -1,
                gid = fields["gid"]?.toIntOrNull() ?: -1,
                selinuxContext = fields["selinux"] ?: "未知",
                kernelArch = fields["kernel_arch"] ?: "未知",
                abiList = fields["abilist"] ?: "未知",
                zygote = fields["zygote"] ?: "未知",
                capabilitiesHex = fields["capeff"] ?: "未知",
                hostSupportsAarch32 = fields["aarch32"] == "1",
                unshareMount = entry("unshare_mount"),
                unsharePid = entry("unshare_pid"),
                unshareUts = entry("unshare_uts"),
                unshareIpc = entry("unshare_ipc"),
                unshareUser = entry("unshare_user"),
                unshareCombined = entry("unshare_combined"),
                mountPrivate = entry("mount_private"),
                mountTmpfs = entry("mount_tmpfs"),
                pivotRoot = entry("pivot_root"),
                loopControl = entry("loop"),
                loopNumber = fields["loop_number"]?.toIntOrNull() ?: -1,
                mknod = entry("mknod"),
                binder = entry("binder"),
                ashmem = entry("ashmem"),
                uinput = entry("uinput"),
                binfmtMisc = entry("binfmt"),
                cgroupWrite = entry("cgroup_write"),
                dataTmp = entry("data_tmp"),
            )
        }
    }
}
