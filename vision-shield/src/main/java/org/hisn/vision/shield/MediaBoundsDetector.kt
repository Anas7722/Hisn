package org.hisn.vision.shield

import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Lightweight, framework-independent snapshot of a UI node evaluated by [MediaBoundsDetector].
 */
data class MediaNodeInfo(
    val className: String?,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val isVisibleToUser: Boolean,
    val hasText: Boolean,
    val childCount: Int,
    val viewIdResourceName: String? = null,
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

data class MediaOverlayRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

/**
 * Pure detector identifying visual media elements (images, thumbnails, video surfaces/players)
 * inside any Android app hierarchy so [HisnVisionAccessibilityService] can place targeted
 * HaramBlur-style grayscale/frosted overlays strictly over media items without obscuring text,
 * menus, or navigation controls (ADR-004, FR-06).
 */
object MediaBoundsDetector {
    const val MIN_MEDIA_DP = 72
    const val MAX_OVERLAYS_PER_SCREEN = 24
    private const val MAX_TRAVERSAL_NODES = 300

    private val MEDIA_CLASS_TOKENS = listOf(
        "imageview",
        "surfaceview",
        "textureview",
        "videoview",
        "playerview",
        "styledplayerview",
        "draweeview",
        "mediaview",
    )

    private val MEDIA_ID_TOKENS = listOf(
        "thumbnail",
        "video",
        "player",
        "photo",
        "image",
        "media",
        "reel",
        "story",
    )

    fun isMediaNode(
        node: MediaNodeInfo,
        minSizePx: Int,
        screenWidthPx: Int,
        screenHeightPx: Int,
    ): Boolean {
        if (!node.isVisibleToUser) return false
        if (node.width < minSizePx || node.height < minSizePx) return false
        if (node.right <= 0 || node.bottom <= 0) return false
        if (screenWidthPx > 0 && node.left >= screenWidthPx) return false
        if (screenHeightPx > 0 && node.top >= screenHeightPx) return false

        val cls = node.className?.lowercase().orEmpty()
        val resId = node.viewIdResourceName?.lowercase().orEmpty()

        val matchesMediaClass = MEDIA_CLASS_TOKENS.any { token -> cls.contains(token) }
        val matchesMediaId = node.childCount == 0 &&
            !node.hasText &&
            MEDIA_ID_TOKENS.any { token -> resId.contains(token) }

        if (!matchesMediaClass && !matchesMediaId) return false

        // Skip full-screen background container views that wrap other UI elements with text.
        val coversAlmostEntireScreen = screenWidthPx > 0 &&
            screenHeightPx > 0 &&
            node.width >= (screenWidthPx * 0.95f).toInt() &&
            node.height >= (screenHeightPx * 0.95f).toInt()
        if (coversAlmostEntireScreen && (node.hasText || node.childCount > 2)) {
            return false
        }

        return true
    }

    fun detectMediaRects(
        nodes: List<MediaNodeInfo>,
        minSizePx: Int,
        screenWidthPx: Int,
        screenHeightPx: Int,
    ): List<MediaOverlayRect> {
        val candidates = ArrayList<MediaOverlayRect>()
        for (node in nodes) {
            if (!isMediaNode(node, minSizePx, screenWidthPx, screenHeightPx)) continue
            val clampedLeft = node.left.coerceAtLeast(0)
            val clampedTop = node.top.coerceAtLeast(0)
            val clampedRight = if (screenWidthPx > 0) node.right.coerceAtMost(screenWidthPx) else node.right
            val clampedBottom = if (screenHeightPx > 0) node.bottom.coerceAtMost(screenHeightPx) else node.bottom
            if (clampedRight - clampedLeft < minSizePx || clampedBottom - clampedTop < minSizePx) continue

            val rect = MediaOverlayRect(clampedLeft, clampedTop, clampedRight, clampedBottom)
            // Deduplicate identical or nested overlapping rects to avoid redundant overlay windows.
            val alreadyCovered = candidates.any { existing ->
                existing.left <= rect.left &&
                    existing.top <= rect.top &&
                    existing.right >= rect.right &&
                    existing.bottom >= rect.bottom
            }
            if (!alreadyCovered) {
                candidates += rect
                if (candidates.size >= MAX_OVERLAYS_PER_SCREEN) break
            }
        }
        return candidates
    }

    fun extractMediaRectsFromHierarchy(
        root: AccessibilityNodeInfo?,
        density: Float,
        screenWidthPx: Int,
        screenHeightPx: Int,
    ): List<MediaOverlayRect> {
        if (root == null) return emptyList()
        val minSizePx = (MIN_MEDIA_DP * density.coerceAtLeast(1f)).toInt()
        val collected = ArrayList<MediaNodeInfo>()
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Boolean>>()
        val bounds = Rect()
        queue.addLast(root to false)

        var visited = 0
        while (queue.isNotEmpty() && visited < MAX_TRAVERSAL_NODES) {
            val (node, shouldRecycle) = queue.removeFirst()
            visited++
            try {
                node.getBoundsInScreen(bounds)
                val hasText = !node.text.isNullOrBlank() || !node.contentDescription.isNullOrBlank()
                collected += MediaNodeInfo(
                    className = node.className?.toString(),
                    left = bounds.left,
                    top = bounds.top,
                    right = bounds.right,
                    bottom = bounds.bottom,
                    isVisibleToUser = node.isVisibleToUser,
                    hasText = hasText,
                    childCount = node.childCount,
                    viewIdResourceName = node.viewIdResourceName,
                )

                val count = node.childCount
                for (i in 0 until count) {
                    if (visited + queue.size >= MAX_TRAVERSAL_NODES) break
                    val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                    queue.addLast(child to true)
                }
            } finally {
                if (shouldRecycle && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                    @Suppress("DEPRECATION")
                    runCatching { node.recycle() }
                }
            }
        }

        // Clean up any queued unvisited child nodes on API < 33
        while (queue.isNotEmpty()) {
            val (remaining, shouldRecycle) = queue.removeFirst()
            if (shouldRecycle && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                @Suppress("DEPRECATION")
                runCatching { remaining.recycle() }
            }
        }

        return detectMediaRects(
            nodes = collected,
            minSizePx = minSizePx,
            screenWidthPx = screenWidthPx,
            screenHeightPx = screenHeightPx,
        )
    }
}
