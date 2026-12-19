package ai.antigem.data.nativecore

/**
 * Loads `libkirino_core.so` once for every `Native*` bridge.
 *
 * The library is packaged for arm64-v8a and x86_64; on 32-bit phones, host JVM tests and any unexpected load
 * error [isAvailable] is false and each bridge falls back to its Kotlin implementation.
 */
object KirinoCoreLib {
    val isAvailable: Boolean = runCatching { System.loadLibrary("kirino_core") }.isSuccess
}
