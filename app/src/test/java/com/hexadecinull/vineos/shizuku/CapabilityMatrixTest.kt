package com.hexadecinull.vineos.shizuku

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CapabilityMatrixTest {
    private val readyWire = listOf(
        "uid=2000",
        "euid=2000",
        "gid=2000",
        "selinux=u:r:shell:s0",
        "kernel_arch=aarch64",
        "abilist=arm64-v8a,armeabi-v7a",
        "zygote=zygote64_32",
        "capeff=0000000000000000",
        "aarch32=1",
        "unshare_mount_ok=1",
        "unshare_mount_errno=0",
        "unshare_pid_ok=1",
        "unshare_pid_errno=0",
        "unshare_uts_ok=1",
        "unshare_uts_errno=0",
        "unshare_ipc_ok=1",
        "unshare_ipc_errno=0",
        "unshare_user_ok=0",
        "unshare_user_errno=1",
        "unshare_combined_ok=1",
        "unshare_combined_errno=0",
        "mount_private_ok=1",
        "mount_private_errno=0",
        "mount_tmpfs_ok=1",
        "mount_tmpfs_errno=0",
        "pivot_root_ok=1",
        "pivot_root_errno=0",
        "loop_ok=1",
        "loop_errno=0",
        "loop_number=3",
        "mknod_ok=1",
        "mknod_errno=0",
        "binder_ok=1",
        "binder_errno=0",
        "ashmem_ok=1",
        "ashmem_errno=0",
        "uinput_ok=1",
        "uinput_errno=0",
        "binfmt_ok=1",
        "binfmt_errno=0",
        "cgroup_write_ok=0",
        "cgroup_write_errno=13",
        "data_tmp_ok=1",
        "data_tmp_errno=0",
    ).joinToString(";")

    @Test
    fun `parses full capability wire format`() {
        val matrix = CapabilityMatrix.parse(readyWire)
        assertThat(matrix.uid).isEqualTo(2000)
        assertThat(matrix.selinuxContext).isEqualTo("u:r:shell:s0")
        assertThat(matrix.kernelArch).isEqualTo("aarch64")
        assertThat(matrix.hostSupportsAarch32).isTrue()
        assertThat(matrix.loopNumber).isEqualTo(3)
        assertThat(matrix.unshareCombined.ok).isTrue()
        assertThat(matrix.unshareUser.ok).isFalse()
        assertThat(matrix.unshareUser.state).isEqualTo(CapabilityState.PERMISSION_DENIED)
        assertThat(matrix.cgroupWrite.state).isEqualTo(CapabilityState.PERMISSION_DENIED)
    }

    @Test
    fun `containerReady requires namespace mount and loop capabilities`() {
        assertThat(CapabilityMatrix.parse(readyWire).containerReady).isTrue()
        val blocked = CapabilityMatrix.parse(
            readyWire.replace("mount_tmpfs_ok=1;mount_tmpfs_errno=0", "mount_tmpfs_ok=0;mount_tmpfs_errno=13"),
        )
        assertThat(blocked.containerReady).isFalse()
        assertThat(blocked.permissionBlockers).contains("mount tmpfs")
        assertThat(blocked.summary).contains("permission")
    }

    @Test
    fun `classifies kernel unsupported separately from permission errors`() {
        val matrix = CapabilityMatrix.parse(
            readyWire.replace("unshare_combined_ok=1;unshare_combined_errno=0", "unshare_combined_ok=0;unshare_combined_errno=38"),
        )
        assertThat(matrix.unshareCombined.state).isEqualTo(CapabilityState.KERNEL_UNSUPPORTED)
        assertThat(matrix.kernelBlockers).contains("unshare(combined)")
        assertThat(matrix.summary).contains("kernel support")
    }

    @Test
    fun `missing device nodes are reported as missing`() {
        val matrix = CapabilityMatrix.parse(
            readyWire.replace("ashmem_ok=1;ashmem_errno=0", "ashmem_ok=0;ashmem_errno=2"),
        )
        assertThat(matrix.ashmem.state).isEqualTo(CapabilityState.MISSING)
        assertThat(matrix.ashmem.label).contains("missing")
    }
}
