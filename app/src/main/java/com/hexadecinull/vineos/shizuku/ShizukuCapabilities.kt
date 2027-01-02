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
            CapabilityState.OK -> "ok"
            CapabilityState.PERMISSION_DENIED -> "permission denied (errno $errno)"
            CapabilityState.KERNEL_UNSUPPORTED -> "kernel unsupported (errno $errno)"
            CapabilityState.MISSING -> "missing (errno $errno)"
            CapabilityState.BUSY -> "busy (errno $errno)"
            CapabilityState.FAILED -> "failed (errno $errno)"
            CapabilityState.UNKNOWN -> "unknown"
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
            "unshare(mount)" to unshareMount,
            "unshare(pid)" to unsharePid,
            "unshare(uts)" to unshareUts,
            "unshare(ipc)" to unshareIpc,
            "unshare(user)" to unshareUser,
            "unshare(combined)" to unshareCombined,
            "mount private" to mountPrivate,
            "mount tmpfs" to mountTmpfs,
            "pivot_root" to pivotRoot,
            "loop-control" to loopControl,
            "mknod" to mknod,
            "/dev/binder" to binder,
            "/dev/ashmem" to ashmem,
            "/dev/uinput" to uinput,
            "binfmt_misc" to binfmtMisc,
            "cgroup write" to cgroupWrite,
            "/data/local/tmp" to dataTmp,
        )

    val permissionBlockers: List<String>
        get() = entries.filter { it.second.state == CapabilityState.PERMISSION_DENIED }.map { it.first }

    val kernelBlockers: List<String>
        get() = entries.filter { it.second.state == CapabilityState.KERNEL_UNSUPPORTED }.map { it.first }

    val summary: String
        get() {
            if (containerReady) return "Shell runtime has the namespace, mount and loop capabilities required to start a container"
            val reasons = buildList {
                if (permissionBlockers.isNotEmpty()) add("shell permission/SELinux: ${permissionBlockers.joinToString(", ")}")
                if (kernelBlockers.isNotEmpty()) add("kernel support: ${kernelBlockers.joinToString(", ")}")
            }
            if (reasons.isNotEmpty()) return "Blocked by " + reasons.joinToString("; ")
            val missing = entries.filterNot { it.second.ok }.joinToString(", ") { (name, entry) ->
                "$name (${entry.label})"
            }
            return "Container prerequisites missing: $missing"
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
                selinuxContext = fields["selinux"] ?: "unknown",
                kernelArch = fields["kernel_arch"] ?: "unknown",
                abiList = fields["abilist"] ?: "unknown",
                zygote = fields["zygote"] ?: "unknown",
                capabilitiesHex = fields["capeff"] ?: "unknown",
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
