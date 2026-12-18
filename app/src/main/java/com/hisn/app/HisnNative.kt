package com.hisn.app

/**
 * Thin JNI bridge to the C++20 Hisn engine core.
 * No Bitmap, Canvas, or raw tensor data ever crosses this boundary.
 */
class HisnNative(inputSize: Int = 320) : AutoCloseable {

    private var handle: Long = nativeCreate(inputSize)

    fun initialize(modelPath: String): Boolean {
        if (handle == 0L) return false
        return nativeInit(handle, modelPath)
    }

    fun activeBackend(): String {
        if (handle == 0L) return "Destroyed"
        return nativeActiveBackend(handle)
    }

    fun isVulkanReady(): Boolean = handle != 0L && nativeIsVulkanReady(handle)

    fun isModelLoaded(): Boolean = handle != 0L && nativeIsModelLoaded(handle)

    override fun close() {
        if (handle != 0L) {
            nativeDestroy(handle)
            handle = 0L
        }
    }

    private external fun nativeCreate(inputSize: Int): Long
    private external fun nativeDestroy(handle: Long)
    private external fun nativeInit(handle: Long, modelPath: String): Boolean
    private external fun nativeActiveBackend(handle: Long): String
    private external fun nativeIsVulkanReady(handle: Long): Boolean
    private external fun nativeIsModelLoaded(handle: Long): Boolean

    companion object {
        init {
            System.loadLibrary("hisn_engine")
        }
    }
}
