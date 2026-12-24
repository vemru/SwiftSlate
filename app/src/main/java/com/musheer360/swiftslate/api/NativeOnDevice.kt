package com.musheer360.swiftslate.api

/**
 * JNI entry into libswiftslate_ondevice (arm64-v8a). Step 2 ships a stub
 * proving the NDK/CMake pipeline; Step 3 wires llama.cpp behind
 * [OnDeviceEngine]. Loading is best-effort: on a JVM or an unsupported ABI
 * the library is absent and [available] is simply false.
 */
object NativeOnDevice {

    init {
        try {
            System.loadLibrary("swiftslate_ondevice")
        } catch (_: UnsatisfiedLinkError) {
            // No native lib on this build (host JVM tests, x86 emulator):
            // available() below reports false instead of crashing.
        }
    }

    @JvmStatic
    external fun isAvailable(): Boolean

    fun available(): Boolean = try {
        isAvailable()
    } catch (_: UnsatisfiedLinkError) {
        false
    }
}
