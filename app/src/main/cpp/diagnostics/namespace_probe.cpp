#include "namespace_probe.h"
#include "../utils/vine_log.h"
#include "../utils/vine_utils.h"

#include <cerrno>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fcntl.h>
#include <jni.h>
#include <linux/loop.h>
#include <sched.h>
#include <string>
#include <sys/mount.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/system_properties.h>
#include <sys/sysmacros.h>
#include <sys/utsname.h>
#include <sys/wait.h>
#include <unistd.h>

namespace vine::diagnostics {

namespace {

struct ProbeWireResult { int unshare_ok; int unshare_errno; int mount_ok; int mount_errno; };

constexpr int kCombinedNamespaceFlags = CLONE_NEWNS | CLONE_NEWPID | CLONE_NEWUTS | CLONE_NEWIPC;

// Runs fn() in a disposable child so a failed or half-completed unshare/mount can never leak into the long-lived user service process; returns 0 on success or the child's errno
template <typename Fn>
int run_in_child(Fn&& fn) {
    int pipefd[2];
    if (pipe(pipefd) != 0) return -1;
    pid_t pid = fork();
    if (pid < 0) {
        close(pipefd[0]);
        close(pipefd[1]);
        return -1;
    }
    if (pid == 0) {
        close(pipefd[0]);
        int err = fn();
        ssize_t written = write(pipefd[1], &err, sizeof(err));
        (void)written;
        close(pipefd[1]);
        _exit(0);
    }
    close(pipefd[1]);
    int err = -1;
    ssize_t n = read(pipefd[0], &err, sizeof(err));
    close(pipefd[0]);
    waitpid(pid, nullptr, 0);
    return n == (ssize_t)sizeof(err) ? err : -1;
}

ProbeEntry entry_from_errno(int err) {
    ProbeEntry e;
    e.ok = err == 0;
    e.errno_value = err;
    return e;
}

ProbeEntry probe_unshare_flag(int flag) {
    return entry_from_errno(run_in_child([flag]() -> int {
        if (unshare(flag) != 0) return errno;
        return 0;
    }));
}

ProbeEntry probe_unshare_combined() {
    return entry_from_errno(run_in_child([]() -> int {
        if (unshare(kCombinedNamespaceFlags) != 0) return errno;
        return 0;
    }));
}

ProbeEntry probe_mount_private() {
    return entry_from_errno(run_in_child([]() -> int {
        if (unshare(CLONE_NEWNS) != 0) return errno;
        if (mount("none", "/", nullptr, MS_REC | MS_PRIVATE, nullptr) != 0) return errno;
        return 0;
    }));
}

std::string make_temp_dir(const char* prefix) {
    char tmpl[128];
    snprintf(tmpl, sizeof(tmpl), "/data/local/tmp/%sXXXXXX", prefix);
    if (mkdtemp(tmpl) == nullptr) return {};
    return std::string(tmpl);
}

ProbeEntry probe_mount_tmpfs() {
    std::string dir = make_temp_dir("vineos-probe-tmpfs-");
    if (dir.empty()) return entry_from_errno(errno);
    int err = run_in_child([dir]() -> int {
        if (unshare(CLONE_NEWNS) != 0) return errno;
        if (mount("tmpfs", dir.c_str(), "tmpfs", MS_NOSUID | MS_NODEV, "size=4096k") != 0) return errno;
        umount2(dir.c_str(), MNT_DETACH);
        return 0;
    });
    rmdir(dir.c_str());
    return entry_from_errno(err);
}

ProbeEntry probe_pivot_root() {
    std::string base = make_temp_dir("vineos-probe-pivot-");
    if (base.empty()) return entry_from_errno(errno);
    std::string new_root = base + "/newroot";
    std::string put_old = new_root + "/old";
    int err = -1;
    if (mkdir(new_root.c_str(), 0755) == 0 && mkdir(put_old.c_str(), 0755) == 0) {
        err = run_in_child([new_root, put_old]() -> int {
            if (unshare(CLONE_NEWNS) != 0) return errno;
            if (mount("tmpfs", new_root.c_str(), "tmpfs", MS_NOSUID | MS_NODEV, "size=4096k") != 0) return errno;
            if (syscall(SYS_pivot_root, new_root.c_str(), put_old.c_str()) != 0) return errno;
            umount2("/", MNT_DETACH);
            return 0;
        });
    } else {
        err = errno;
    }
    rmdir(put_old.c_str());
    rmdir(new_root.c_str());
    rmdir(base.c_str());
    return entry_from_errno(err);
}

ProbeEntry probe_mknod() {
    std::string dir = make_temp_dir("vineos-probe-mknod-");
    if (dir.empty()) return entry_from_errno(errno);
    std::string path = dir + "/null";
    int err = 0;
    if (mknod(path.c_str(), S_IFCHR | 0600, makedev(1, 3)) != 0) {
        err = errno;
    } else {
        unlink(path.c_str());
    }
    rmdir(dir.c_str());
    return entry_from_errno(err);
}

ProbeEntry probe_loop_control(int* loop_number) {
    int fd = open("/dev/loop-control", O_RDWR | O_CLOEXEC);
    if (fd < 0) return entry_from_errno(errno);
    int num = ioctl(fd, LOOP_CTL_GET_FREE);
    int err = num < 0 ? errno : 0;
    close(fd);
    if (err == 0 && loop_number) *loop_number = num;
    return entry_from_errno(err);
}

ProbeEntry probe_open_device(const char* path, int flags) {
    int fd = open(path, flags | O_CLOEXEC);
    if (fd < 0) return entry_from_errno(errno);
    close(fd);
    return entry_from_errno(0);
}

ProbeEntry probe_binfmt_misc() {
    const char* register_path = "/proc/sys/fs/binfmt_misc/register";
    if (access(register_path, W_OK) == 0) return entry_from_errno(0);
    int err = errno;
    if (err == ENOENT) return entry_from_errno(ENOENT);
    return entry_from_errno(err);
}

ProbeEntry probe_cgroup_write() {
    const char* candidates[] = {
        "/sys/fs/cgroup/cgroup.procs",
        "/sys/fs/cgroup/memory/memory.limit_in_bytes",
        "/sys/fs/cgroup/cpu/cpu.cfs_quota_us",
    };
    int first_err = ENOENT;
    for (const char* path : candidates) {
        if (access(path, F_OK) != 0) {
            if (first_err == ENOENT) first_err = errno;
            continue;
        }
        if (access(path, W_OK) == 0) return entry_from_errno(0);
        first_err = errno;
    }
    return entry_from_errno(first_err);
}

ProbeEntry probe_data_tmp() {
    char tmpl[] = "/data/local/tmp/vineos-probe-data-XXXXXX";
    int fd = mkstemp(tmpl);
    if (fd < 0) return entry_from_errno(errno);
    close(fd);
    unlink(tmpl);
    return entry_from_errno(0);
}

std::string read_trimmed(const char* path) {
    auto content = read_file(path);
    if (!content.has_value()) return {};
    std::string value = *content;
    while (!value.empty() && (value.back() == '\n' || value.back() == '\r' || value.back() == '\0')) {
        value.pop_back();
    }
    return value;
}

std::string read_cap_eff() {
    auto status = read_file("/proc/self/status");
    if (!status.has_value()) return {};
    const std::string& text = *status;
    size_t pos = text.find("CapEff:");
    if (pos == std::string::npos) return {};
    size_t end = text.find('\n', pos);
    std::string line = text.substr(pos + 7, end == std::string::npos ? std::string::npos : end - pos - 7);
    size_t first = line.find_first_not_of(" \t");
    return first == std::string::npos ? std::string{} : line.substr(first);
}

std::string get_property(const char* name) {
    char buf[PROP_VALUE_MAX] = {};
    __system_property_get(name, buf);
    return std::string(buf);
}

void append_field(std::string& out, const char* key, const std::string& value) {
    if (!out.empty()) out += ';';
    out += key;
    out += '=';
    out += value;
}

void append_entry(std::string& out, const char* prefix, const ProbeEntry& entry) {
    append_field(out, (std::string(prefix) + "_ok").c_str(), entry.ok ? "1" : "0");
    append_field(out, (std::string(prefix) + "_errno").c_str(), std::to_string(entry.errno_value));
}

} // namespace

NamespaceProbeResult probe_namespace_support() {
    NamespaceProbeResult result;
    result.caller_uid = (int)getuid();

    int pipefd[2];
    if (pipe(pipefd) != 0) { VINE_LOGE_ERRNO("pipe"); return result; }

    pid_t pid = fork();
    if (pid < 0) {
        VINE_LOGE_ERRNO("fork");
        close(pipefd[0]);
        close(pipefd[1]);
        return result;
    }

    if (pid == 0) {
        close(pipefd[0]);
        ProbeWireResult wire{};
        if (unshare(kCombinedNamespaceFlags) == 0) {
            wire.unshare_ok = 1;
            if (mount("none", "/", nullptr, MS_REC | MS_PRIVATE, nullptr) == 0) {
                wire.mount_ok = 1;
            } else {
                wire.mount_errno = errno;
            }
        } else {
            wire.unshare_errno = errno;
        }
        ssize_t written = write(pipefd[1], &wire, sizeof(wire));
        (void)written;
        close(pipefd[1]);
        _exit(0);
    }

    close(pipefd[1]);
    ProbeWireResult wire{};
    ssize_t n = read(pipefd[0], &wire, sizeof(wire));
    close(pipefd[0]);
    waitpid(pid, nullptr, 0);

    if (n == (ssize_t)sizeof(wire)) {
        result.unshare_ok = wire.unshare_ok != 0;
        result.unshare_errno = wire.unshare_errno;
        result.mount_ok = wire.mount_ok != 0;
        result.mount_errno = wire.mount_errno;
    }
    return result;
}

CapabilityProbeResult probe_capabilities() {
    CapabilityProbeResult r;
    r.uid = (int)getuid();
    r.euid = (int)geteuid();
    r.gid = (int)getgid();
    r.selinux_context = read_trimmed("/proc/self/attr/current");
    r.capabilities_hex = read_cap_eff();
    r.abi_list = get_property("ro.product.cpu.abilist");
    r.zygote = get_property("ro.zygote");
    struct utsname uts{};
    if (uname(&uts) == 0) r.kernel_arch = uts.machine;
    r.host_supports_aarch32 = vine::host_supports_aarch32();

    r.unshare_mount = probe_unshare_flag(CLONE_NEWNS);
    r.unshare_pid = probe_unshare_flag(CLONE_NEWPID);
    r.unshare_uts = probe_unshare_flag(CLONE_NEWUTS);
    r.unshare_ipc = probe_unshare_flag(CLONE_NEWIPC);
    r.unshare_user = probe_unshare_flag(CLONE_NEWUSER);
    r.unshare_combined = probe_unshare_combined();
    r.mount_private = probe_mount_private();
    r.mount_tmpfs = probe_mount_tmpfs();
    r.pivot_root = probe_pivot_root();
    r.loop_control = probe_loop_control(&r.loop_number);
    r.mknod = probe_mknod();
    r.binder = probe_open_device("/dev/binder", O_RDWR);
    r.ashmem = probe_open_device("/dev/ashmem", O_RDWR);
    r.uinput = probe_open_device("/dev/uinput", O_WRONLY | O_NONBLOCK);
    r.binfmt_misc = probe_binfmt_misc();
    r.cgroup_write = probe_cgroup_write();
    r.data_tmp = probe_data_tmp();
    return r;
}

std::string format_namespace_probe(const NamespaceProbeResult& r) {
    char buf[256];
    snprintf(buf, sizeof(buf), "unshare_ok=%d;unshare_errno=%d;mount_ok=%d;mount_errno=%d;uid=%d",
             r.unshare_ok ? 1 : 0, r.unshare_errno, r.mount_ok ? 1 : 0, r.mount_errno, r.caller_uid);
    return std::string(buf);
}

std::string format_capabilities(const CapabilityProbeResult& r) {
    std::string out;
    append_field(out, "uid", std::to_string(r.uid));
    append_field(out, "euid", std::to_string(r.euid));
    append_field(out, "gid", std::to_string(r.gid));
    append_field(out, "selinux", r.selinux_context.empty() ? "unknown" : r.selinux_context);
    append_field(out, "kernel_arch", r.kernel_arch.empty() ? "unknown" : r.kernel_arch);
    append_field(out, "abilist", r.abi_list.empty() ? "unknown" : r.abi_list);
    append_field(out, "zygote", r.zygote.empty() ? "unknown" : r.zygote);
    append_field(out, "capeff", r.capabilities_hex.empty() ? "unknown" : r.capabilities_hex);
    append_field(out, "aarch32", r.host_supports_aarch32 ? "1" : "0");
    append_entry(out, "unshare_mount", r.unshare_mount);
    append_entry(out, "unshare_pid", r.unshare_pid);
    append_entry(out, "unshare_uts", r.unshare_uts);
    append_entry(out, "unshare_ipc", r.unshare_ipc);
    append_entry(out, "unshare_user", r.unshare_user);
    append_entry(out, "unshare_combined", r.unshare_combined);
    append_entry(out, "mount_private", r.mount_private);
    append_entry(out, "mount_tmpfs", r.mount_tmpfs);
    append_entry(out, "pivot_root", r.pivot_root);
    append_entry(out, "loop", r.loop_control);
    append_field(out, "loop_number", std::to_string(r.loop_number));
    append_entry(out, "mknod", r.mknod);
    append_entry(out, "binder", r.binder);
    append_entry(out, "ashmem", r.ashmem);
    append_entry(out, "uinput", r.uinput);
    append_entry(out, "binfmt", r.binfmt_misc);
    append_entry(out, "cgroup_write", r.cgroup_write);
    append_entry(out, "data_tmp", r.data_tmp);
    return out;
}

} // namespace vine::diagnostics

extern "C" JNIEXPORT jstring JNICALL
Java_com_hexadecinull_vineos_shizuku_VineShizukuService_nativeProbeNamespaces(JNIEnv* env, jobject) {
    auto r = vine::diagnostics::probe_namespace_support();
    return env->NewStringUTF(vine::diagnostics::format_namespace_probe(r).c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_hexadecinull_vineos_shizuku_VineShizukuService_nativeProbeCapabilities(JNIEnv* env, jobject) {
    auto r = vine::diagnostics::probe_capabilities();
    return env->NewStringUTF(vine::diagnostics::format_capabilities(r).c_str());
}
