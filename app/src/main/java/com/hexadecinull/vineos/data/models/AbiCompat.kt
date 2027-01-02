package com.hexadecinull.vineos.data.models

import android.os.Build

data class DeviceAbiDiagnostics(
    val androidRelease: String,
    val sdkInt: Int,
    val supportedAbis: List<String>,
    val supported64BitAbis: List<String>,
    val supported32BitAbis: List<String>,
    val primaryAbi: String?,
    val is64BitHost: Boolean,
    val kernelArch: String,
    val recommendedGuestAbi: String?,
    val hostSupportsAarch32: Boolean?,
) {
    val summary: String
        get() = buildString {
            append("Android $androidRelease (API $sdkInt), kernel $kernelArch")
            append(", ABIs ").append(supportedAbis.joinToString(",").ifEmpty { "unknown" })
            append(", primary ").append(primaryAbi ?: "unknown")
            append(", ").append(if (is64BitHost) "64-bit" else "32-bit")
            append(", AArch32 ").append(
                when (hostSupportsAarch32) {
                    true -> "yes"
                    false -> "no (QEMU required for 32-bit ARM)"
                    null -> "unchecked"
                },
            )
        }
}

object AbiCompat {
    const val ARM64_V8A   = "arm64-v8a"
    const val ARMEABI_V7A = "armeabi-v7a"
    const val ARMEABI     = "armeabi"
    const val X86_64      = "x86_64"
    const val X86         = "x86"

    val ALL_EMULATED_ABIS = listOf(ARM64_V8A, ARMEABI_V7A, ARMEABI, X86_64, X86)
    private val ABIS_64 = setOf(ARM64_V8A, X86_64)

    enum class RunMode { NATIVE, QEMU, UNAVAILABLE }

    // Build.SUPPORTED_ABIS can be null or fail to resolve under the JVM unit test stub, so it's read through this guard instead of inline
    fun currentHostAbis(): List<String> = try {
        Build.SUPPORTED_ABIS?.toList().orEmpty()
    } catch (_: Throwable) {
        emptyList()
    }

    private fun current64BitAbis(): List<String> = try {
        Build.SUPPORTED_64_BIT_ABIS?.toList().orEmpty()
    } catch (_: Throwable) {
        emptyList()
    }

    private fun current32BitAbis(): List<String> = try {
        Build.SUPPORTED_32_BIT_ABIS?.toList().orEmpty()
    } catch (_: Throwable) {
        emptyList()
    }

    fun is64BitAbi(abi: String): Boolean = abi in ABIS_64

    // Runtime ABI diagnosis: reads what the device reports instead of assuming a 32-bit or 64-bit target, and maps the primary ABI to the best guest ABI to offer
    fun deviceDiagnostics(
        hostAbis: List<String> = currentHostAbis(),
        abis64: List<String> = current64BitAbis(),
        abis32: List<String> = current32BitAbis(),
        sdkInt: Int = runCatching { Build.VERSION.SDK_INT }.getOrDefault(0),
        androidRelease: String = runCatching { Build.VERSION.RELEASE }.getOrNull() ?: "unknown",
        kernelArch: String = System.getProperty("os.arch") ?: "unknown",
        aarch32: Boolean? = null,
    ): DeviceAbiDiagnostics {
        val primary = hostAbis.firstOrNull()
        return DeviceAbiDiagnostics(
            androidRelease = androidRelease,
            sdkInt = sdkInt,
            supportedAbis = hostAbis,
            supported64BitAbis = abis64,
            supported32BitAbis = abis32,
            primaryAbi = primary,
            is64BitHost = primary?.let(::is64BitAbi) ?: false,
            kernelArch = kernelArch,
            recommendedGuestAbi = when (primary) {
                ARM64_V8A -> ARM64_V8A
                ARMEABI_V7A -> ARMEABI_V7A
                X86_64 -> X86_64
                X86 -> X86
                else -> null
            },
            hostSupportsAarch32 = aarch32,
        )
    }

    fun hostCanRun(guestAbi: String, hostAbis: List<String> = currentHostAbis()): RunMode {
        val primary = hostAbis.firstOrNull() ?: return RunMode.UNAVAILABLE
        return when (primary) {
            X86_64 -> when (guestAbi) {
                X86_64      -> RunMode.NATIVE
                X86         -> RunMode.NATIVE   // 32-bit compat layer
                ARM64_V8A   -> RunMode.QEMU
                ARMEABI_V7A -> RunMode.QEMU
                ARMEABI     -> RunMode.QEMU
                else        -> RunMode.UNAVAILABLE
            }
            X86 -> when (guestAbi) {
                X86         -> RunMode.NATIVE
                X86_64      -> RunMode.UNAVAILABLE  // 32-bit host can't execute 64-bit guests
                ARM64_V8A   -> RunMode.QEMU
                ARMEABI_V7A -> RunMode.QEMU
                ARMEABI     -> RunMode.QEMU
                else        -> RunMode.UNAVAILABLE
            }
            ARM64_V8A -> when (guestAbi) {
                ARM64_V8A   -> RunMode.NATIVE
                ARMEABI_V7A -> RunMode.NATIVE   // native AArch32 or QEMU fallback, both supported
                ARMEABI     -> RunMode.NATIVE
                X86         -> RunMode.QEMU
                X86_64      -> RunMode.QEMU
                else        -> RunMode.UNAVAILABLE
            }
            ARMEABI_V7A -> when (guestAbi) {
                ARMEABI_V7A -> RunMode.NATIVE
                ARMEABI     -> RunMode.NATIVE
                ARM64_V8A   -> RunMode.UNAVAILABLE  // 32-bit host can't execute 64-bit guests
                X86_64      -> RunMode.UNAVAILABLE
                X86         -> RunMode.QEMU
                else        -> RunMode.UNAVAILABLE
            }
            ARMEABI -> when (guestAbi) {
                ARMEABI     -> RunMode.NATIVE
                else        -> RunMode.UNAVAILABLE
            }
            else -> RunMode.UNAVAILABLE
        }
    }

    fun romRunMode(rom: ROMImage, hostAbis: List<String> = currentHostAbis()): RunMode = rom.supportedAbis
        .map { hostCanRun(it, hostAbis) }
        .minByOrNull { it.ordinal }
        ?: RunMode.UNAVAILABLE
}
