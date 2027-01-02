#include <jni.h>
#include <fcntl.h>
#include <string>
#include <unistd.h>

#include "container/namespace_manager.h"
#include "utils/vine_log.h"
#include "utils/vine_utils.h"

namespace {

std::string jstring_to_std(JNIEnv* env, jstring value) {
    if (!value) return {};
    const char* chars = env->GetStringUTFChars(value, nullptr);
    std::string result(chars ? chars : "");
    if (chars) env->ReleaseStringUTFChars(value, chars);
    return result;
}

} // namespace

// JNI entry points for the Shizuku UserService process. The container runtime lives there so all namespace/mount/loop calls execute with the shell/root UID Shizuku granted, never with VineOS's app UID.
extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_hexadecinull_vineos_shizuku_VineShizukuService_nativeInitRuntime(
        JNIEnv* env, jobject, jstring j_data_dir, jstring j_native_lib_dir) {
    const std::string data_dir = jstring_to_std(env, j_data_dir);
    const std::string lib_dir = jstring_to_std(env, j_native_lib_dir);
    bool ok = vine::NamespaceManager::instance().init(data_dir, lib_dir);
    VINE_LOGI("Shizuku runtime init → %s (data=%s)", ok ? "OK" : "FAILED", data_dir.c_str());
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jlong JNICALL
Java_com_hexadecinull_vineos_shizuku_VineShizukuService_nativeStartInstance(
        JNIEnv* env, jobject,
        jstring j_instance_id, jint rootfs_image_fd, jint ram_mb, jint cpu_cores,
        jboolean needs_qemu, jstring j_qemu_path, jboolean recovery_mode) {
    const std::string id = jstring_to_std(env, j_instance_id);
    const std::string qemu_path = jstring_to_std(env, j_qemu_path);
    auto& mgr = vine::NamespaceManager::instance();
    if (mgr.data_dir().empty()) {
        VINE_LOGE("Shizuku runtime not initialized");
        return 0;
    }

    const std::string instance_path = mgr.data_dir() + "/instances/" + id;
    vine::ContainerConfig cfg;
    cfg.instance_id = id;
    cfg.instance_path = instance_path;
    cfg.rootfs_image_path.clear();
    cfg.rootfs_image_fd = (int)rootfs_image_fd;
    cfg.rootfs_mount_path = instance_path + "/rootfs_mnt";
    cfg.ram_mb = (int)ram_mb;
    cfg.cpu_cores = (int)cpu_cores;
    cfg.needs_qemu_32bit = needs_qemu == JNI_TRUE && !qemu_path.empty();
    cfg.qemu_arm_path = qemu_path;
    cfg.recovery_mode = recovery_mode == JNI_TRUE;

    int64_t handle = mgr.start_container(cfg);
    VINE_LOGI("Shizuku startInstance(%s) → handle=%lld", id.c_str(), (long long)handle);
    return (jlong)handle;
}

JNIEXPORT void JNICALL
Java_com_hexadecinull_vineos_shizuku_VineShizukuService_nativeStopInstance(
        JNIEnv*, jobject, jlong handle) {
    vine::NamespaceManager::instance().stop_container((int64_t)handle);
}

JNIEXPORT void JNICALL
Java_com_hexadecinull_vineos_shizuku_VineShizukuService_nativeKillInstance(
        JNIEnv*, jobject, jlong handle) {
    vine::NamespaceManager::instance().kill_container((int64_t)handle);
}

JNIEXPORT jint JNICALL
Java_com_hexadecinull_vineos_shizuku_VineShizukuService_nativeGetInstanceStatus(
        JNIEnv*, jobject, jlong handle) {
    auto* container = vine::NamespaceManager::instance().get_container((int64_t)handle);
    return container ? (jint)container->status() : 0;
}

JNIEXPORT jstring JNICALL
Java_com_hexadecinull_vineos_shizuku_VineShizukuService_nativeGetInstanceDiagnostics(
        JNIEnv* env, jobject, jlong handle) {
    auto* container = vine::NamespaceManager::instance().get_container((int64_t)handle);
    const std::string diag = container ? container->diagnostics() : "Container not found";
    return env->NewStringUTF(diag.c_str());
}

JNIEXPORT jint JNICALL
Java_com_hexadecinull_vineos_shizuku_VineShizukuService_nativeOpenGuestDevice(
        JNIEnv* env, jobject, jlong handle, jstring j_relative_path, jboolean write_only) {
    auto* container = vine::NamespaceManager::instance().get_container((int64_t)handle);
    if (!container) {
        VINE_LOGE("openGuestDevice: unknown handle %lld", (long long)handle);
        return -1;
    }
    const std::string relative = jstring_to_std(env, j_relative_path);
    const std::string path = container->config().rootfs_mount_path + "/" + relative;
    const int flags = (write_only == JNI_TRUE ? O_WRONLY | O_NONBLOCK : O_RDWR) | O_CLOEXEC;
    int fd = open(path.c_str(), flags);
    if (fd < 0) {
        VINE_LOGE_ERRNO(("openGuestDevice(" + path + ")").c_str());
    }
    return (jint)fd;
}

JNIEXPORT void JNICALL
Java_com_hexadecinull_vineos_shizuku_VineShizukuService_nativePauseInstance(
        JNIEnv*, jobject, jlong handle) {
    vine::NamespaceManager::instance().pause_container((int64_t)handle);
}

JNIEXPORT void JNICALL
Java_com_hexadecinull_vineos_shizuku_VineShizukuService_nativeResumeInstance(
        JNIEnv*, jobject, jlong handle) {
    vine::NamespaceManager::instance().resume_container((int64_t)handle);
}

JNIEXPORT void JNICALL
Java_com_hexadecinull_vineos_shizuku_VineShizukuService_nativeShutdown(
        JNIEnv*, jobject) {
    vine::NamespaceManager::instance().shutdown();
}

} // extern "C"
