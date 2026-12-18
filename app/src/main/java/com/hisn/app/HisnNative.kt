package com.hisn.app

/**
 * Thin JNI bridge to the C++20 Hisn engine core.
 * No Bitmap, Canvas, or raw tensor data ever crosses this boundary.
 */
class HisnNative(inputSize: Int = 320) : AutoCloseable {

    private val lock = Any()
    private var handle: Long = nativeCreate(inputSize)

    fun initialize(modelPath: String): Boolean = synchronized(lock) {
        if (handle == 0L) return false
        nativeInit(handle, modelPath)
    }

    fun activeBackend(): String = synchronized(lock) {
        if (handle == 0L) return "Destroyed"
        nativeActiveBackend(handle)
    }

    fun isVulkanReady(): Boolean = synchronized(lock) {
        handle != 0L && nativeIsVulkanReady(handle)
    }

    fun isModelLoaded(): Boolean = synchronized(lock) {
        handle != 0L && nativeIsModelLoaded(handle)
    }

    override fun close() = synchronized(lock) {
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
