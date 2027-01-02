package com.hexadecinull.vineos.shizuku;

import android.os.ParcelFileDescriptor;

interface IVineShizukuService {
    void destroy() = 16777114; // reserved id, Shizuku's own destroy hook
    void exit() = 1;
    String probeNamespaces() = 2;
    String probeCapabilities() = 3;

    // Container lifecycle executes in the shell/root process; rootfsImage and qemuArm are passed as open FDs because the shell UID cannot traverse app-private storage
    long startInstance(String instanceId, in ParcelFileDescriptor rootfsImage, int ramMb, int cpuCores, boolean needsQemu, in ParcelFileDescriptor qemuArm) = 4;
    void stopInstance(long handle) = 5;
    void killInstance(long handle) = 6;
    int getInstanceStatus(long handle) = 7;
    String getInstanceDiagnostics(long handle) = 8;

    // Device nodes live inside the shell-created mount tree, so the app receives FDs for its display/input bridges
    ParcelFileDescriptor openFramebuffer(long handle) = 9;
    ParcelFileDescriptor openUinput(long handle) = 10;

    void shutdown() = 11;
}
