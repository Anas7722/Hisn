package com.hisn.app

import android.hardware.HardwareBuffer

/**
 * Thin JNI bridge to the C++20 Hisn engine core.
 * No Bitmap, Canvas, or raw tensor data ever crosses this boundary.
 *
 * UI-readable stats are cached as @Volatile fields so the main thread never blocks
 * on native inference locks.
 */
class HisnNative(inputSize: Int = 320) : AutoCloseable {

    private val lock = Any()
    private var handle: Long = nativeCreate(inputSize)

    @Volatile private var cachedHits: Long = 0L
    @Volatile private var cachedMisses: Long = 0L
    @Volatile private var cachedSize: Int = 0
    @Volatile private var cachedLastDecisionMs: Float = 0f
    @Volatile private var cachedDetectorRuns: Long = 0L
    @Volatile private var cachedTrackedFrames: Long = 0L
    @Volatile private var cachedActiveTracks: Int = 0
    @Volatile private var cachedLevel0Skipped: Long = 0L
    @Volatile private var cachedLastTrackerMs: Float = 0f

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

    fun updateSettings(readingMode: Boolean, scoreThreshold: Float, enabledMask: Int) = synchronized(lock) {
        if (handle != 0L) {
            nativeUpdateSettings(handle, readingMode, scoreThreshold, enabledMask)
        }
    }

    /**
     * Evaluates raw encoded image bytes inside C++20 (AImageDecoder + dHash LRU cache + inference).
     * Returns one of STATUS_* constants. Always invoke on the same background executor that ran initialize().
     */
    fun evaluateImageBytes(encodedBytes: ByteArray): Int = synchronized(lock) {
        if (handle == 0L || encodedBytes.isEmpty()) return STATUS_UNVERIFIED_BLUR
        val status = nativeEvaluateImageBytes(handle, encodedBytes)
        cachedHits = nativeCacheHits(handle)
        cachedMisses = nativeCacheMisses(handle)
        cachedSize = nativeCacheSize(handle)
        cachedLastDecisionMs = nativeLastDecisionMs(handle)
        status
    }

    // Lock-free UI reads (never cause ANR even while GPU inference is running).
    fun cacheHits(): Long = cachedHits
    fun cacheMisses(): Long = cachedMisses
    fun cacheSize(): Int = cachedSize
    fun lastDecisionMs(): Float = cachedLastDecisionMs

    /**
     * Processes a MediaProjection AHardwareBuffer through the zero-copy native overlay pipeline.
     * Writes packed final boxes into caller pre-allocated [outBoxes] (7 floats per box:
     * `[x1, y1, x2, y2, score, classId, trackId]`). Returns the number of boxes written.
     */
    fun processOverlayHardwareBuffer(
        buffer: HardwareBuffer?,
        width: Int,
        height: Int,
        readingMode: Boolean,
        forceSceneCut: Boolean,
        outBoxes: FloatArray
    ): Int = synchronized(lock) {
        if (handle == 0L || buffer == null || width <= 0 || height <= 0) return 0
        val count = nativeProcessOverlayHardwareBuffer(
            handle,
            buffer,
            width,
            height,
            readingMode,
            forceSceneCut,
            outBoxes
        )
        cachedDetectorRuns = nativeOverlayDetectorRuns(handle)
        cachedTrackedFrames = nativeOverlayTrackedFrames(handle)
        cachedActiveTracks = nativeOverlayActiveTracks(handle)
        cachedLevel0Skipped = nativeOverlayLevel0Skipped(handle)
        cachedLastTrackerMs = nativeOverlayLastTrackerMs(handle)
        count
    }

    fun processOverlayHardwareBufferWithMosaic(
        buffer: HardwareBuffer?,
        width: Int,
        height: Int,
        readingMode: Boolean,
        forceSceneCut: Boolean,
        outBoxes: FloatArray,
        outMosaicArgb: IntArray
    ): Int = synchronized(lock) {
        if (handle == 0L || buffer == null || width <= 0 || height <= 0) return 0
        val count = nativeProcessOverlayHardwareBufferWithMosaic(
            handle,
            buffer,
            width,
            height,
            readingMode,
            forceSceneCut,
            outBoxes,
            outMosaicArgb
        )
        cachedDetectorRuns = nativeOverlayDetectorRuns(handle)
        cachedTrackedFrames = nativeOverlayTrackedFrames(handle)
        cachedActiveTracks = nativeOverlayActiveTracks(handle)
        cachedLevel0Skipped = nativeOverlayLevel0Skipped(handle)
        cachedLastTrackerMs = nativeOverlayLastTrackerMs(handle)
        count
    }

    fun overlayDetectorRuns(): Long = cachedDetectorRuns
    fun overlayTrackedFrames(): Long = cachedTrackedFrames
    fun overlayActiveTracks(): Int = cachedActiveTracks
    fun overlayLevel0Skipped(): Long = cachedLevel0Skipped
    fun overlayLastTrackerMs(): Float = cachedLastTrackerMs

    fun resetTracker() = synchronized(lock) {
        if (handle != 0L) {
            nativeResetTracker(handle)
            cachedActiveTracks = 0
        }
    }

    fun clearCache() = synchronized(lock) {
        if (handle != 0L) {
            nativeClearCache(handle)
            cachedHits = 0L
            cachedMisses = 0L
            cachedSize = 0
            cachedLastDecisionMs = 0f
        }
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
    private external fun nativeUpdateSettings(
        handle: Long,
        readingMode: Boolean,
        scoreThreshold: Float,
        enabledMask: Int
    )
    private external fun nativeEvaluateImageBytes(handle: Long, encodedBytes: ByteArray): Int
    private external fun nativeCacheHits(handle: Long): Long
    private external fun nativeCacheMisses(handle: Long): Long
    private external fun nativeCacheSize(handle: Long): Int
    private external fun nativeClearCache(handle: Long)
    private external fun nativeLastDecisionMs(handle: Long): Float
    private external fun nativeProcessOverlayHardwareBuffer(
        handle: Long,
        buffer: HardwareBuffer,
        width: Int,
        height: Int,
        readingMode: Boolean,
        forceSceneCut: Boolean,
        outBoxes: FloatArray
    ): Int
    private external fun nativeProcessOverlayHardwareBufferWithMosaic(
        handle: Long,
        buffer: HardwareBuffer,
        width: Int,
        height: Int,
        readingMode: Boolean,
        forceSceneCut: Boolean,
        outBoxes: FloatArray,
        outMosaicArgb: IntArray
    ): Int
    private external fun nativeOverlayDetectorRuns(handle: Long): Long
    private external fun nativeOverlayTrackedFrames(handle: Long): Long
    private external fun nativeOverlayActiveTracks(handle: Long): Int
    private external fun nativeOverlayLevel0Skipped(handle: Long): Long
    private external fun nativeOverlayLastTrackerMs(handle: Long): Float
    private external fun nativeResetTracker(handle: Long)

    companion object {
        const val OVERLAY_BOX_STRIDE = 7 // [x1, y1, x2, y2, score, classId, trackId]
        const val MAX_OVERLAY_BOXES = 64
        const val MOSAIC_GRID = 8
        const val MOSAIC_CELLS = MOSAIC_GRID * MOSAIC_GRID

        const val STATUS_SAFE_MISS = 0
        const val STATUS_SAFE_CACHE_HIT = 1
        const val STATUS_UNSAFE_MISS = 2
        const val STATUS_UNSAFE_CACHE_HIT = 3
        const val STATUS_UNVERIFIED_BLUR = 4
        const val STATUS_READING_MODE_BLUR = 5

        init {
            System.loadLibrary("hisn_engine")
        }
    }
}
