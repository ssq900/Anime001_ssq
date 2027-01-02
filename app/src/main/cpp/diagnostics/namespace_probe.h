#pragma once
#include <string>

namespace vine::diagnostics {

struct ProbeEntry {
    bool ok = false;
    int errno_value = 0;
};

struct NamespaceProbeResult {
    bool unshare_ok = false;
    int unshare_errno = 0;
    bool mount_ok = false;
    int mount_errno = 0;
    int caller_uid = -1;
};

// Full capability matrix probed from the process that will host the container runtime (Shizuku shell/root user service)
struct CapabilityProbeResult {
    int uid = -1;
    int euid = -1;
    int gid = -1;
    std::string selinux_context;
    std::string kernel_arch;
    std::string abi_list;
    std::string zygote;
    std::string capabilities_hex;
    bool host_supports_aarch32 = false;

    ProbeEntry unshare_mount;
    ProbeEntry unshare_pid;
    ProbeEntry unshare_uts;
    ProbeEntry unshare_ipc;
    ProbeEntry unshare_user;
    ProbeEntry unshare_combined;
    ProbeEntry mount_private;
    ProbeEntry mount_tmpfs;
    ProbeEntry pivot_root;
    ProbeEntry loop_control;
    int loop_number = -1;
    ProbeEntry mknod;
    ProbeEntry binder;
    ProbeEntry ashmem;
    ProbeEntry uinput;
    ProbeEntry binfmt_misc;
    ProbeEntry cgroup_write;
    ProbeEntry data_tmp;
};

// Attempts unshare(CLONE_NEWNS|CLONE_NEWPID|CLONE_NEWUTS|CLONE_NEWIPC) and a private-mount remount, both from a disposable forked child, to check whether the calling process's privilege level (root, shell/ADB, or plain app) can do what the container engine needs
NamespaceProbeResult probe_namespace_support();

// Probes every kernel operation the container path depends on (namespaces, mount, pivot_root, loop, mknod, binder, ashmem, uinput, binfmt_misc, cgroup writes, shell-accessible data dir)
CapabilityProbeResult probe_capabilities();

std::string format_namespace_probe(const NamespaceProbeResult& result);
std::string format_capabilities(const CapabilityProbeResult& result);

} // namespace vine::diagnostics
