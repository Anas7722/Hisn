package org.hisn.vision.shield.gender

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import org.hisn.vision.shield.ai.BlurRegion

/**
 * Renders non-blocking, non-touchable `TYPE_APPLICATION_OVERLAY` privacy masks over detected
 * target bounding boxes or full-screen (`API 26–35`). Uses `RenderEffect` blur on `API 31+`
 * combined with an opaque frosted Deep-Navy scrim so content is masked on all Android 8–15 devices.
 */
interface GenderOverlayRenderer {
    fun render(
        regions: List<BlurRegion>,
        fullScreen: Boolean,
        screenWidthPx: Int,
        screenHeightPx: Int,
    )

    fun clear()
}

class WindowGenderOverlayRenderer(
    private val context: Context,
    private val windowManager: WindowManager?,
) : GenderOverlayRenderer {

    private val activeOverlayViews = mutableListOf<View>()

    override fun render(
        regions: List<BlurRegion>,
        fullScreen: Boolean,
        screenWidthPx: Int,
        screenHeightPx: Int,
    ) {
        val wm = windowManager ?: return
        clear()
        if (regions.isEmpty() || screenWidthPx <= 0 || screenHeightPx <= 0) return

        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        if (fullScreen) {
            val view = buildOverlayView(density = density, roundedCorners = false)
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                OVERLAY_FLAGS,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
            }
            if (runCatching { wm.addView(view, params) }.isSuccess) {
                activeOverlayViews += view
            }
            return
        }

        val capped = regions.take(MAX_BLUR_OVERLAYS)
        for (region in capped) {
            val px = region.box.toPixelRect(screenWidthPx, screenHeightPx)
            val w = px.width()
            val h = px.height()
            if (w < MIN_OVERLAY_PX || h < MIN_OVERLAY_PX) continue

            val view = buildOverlayView(density = density, roundedCorners = true)
            val params = WindowManager.LayoutParams(
                w,
                h,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                OVERLAY_FLAGS,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = px.left
                y = px.top
            }
            if (runCatching { wm.addView(view, params) }.isSuccess) {
                activeOverlayViews += view
            }
        }
    }

    private fun buildOverlayView(density: Float, roundedCorners: Boolean): View {
        val container = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = if (roundedCorners) 14f * density else 0f
                setColor(Color.argb(244, 24, 34, 48))
                if (roundedCorners) {
                    setStroke((1.5f * density).toInt().coerceAtLeast(1), Color.argb(140, 198, 161, 91))
                }
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            container.setRenderEffect(
                RenderEffect.createBlurEffect(20f, 20f, Shader.TileMode.CLAMP),
            )
        }
        return container
    }

    override fun clear() {
        val wm = windowManager ?: return
        for (view in activeOverlayViews) {
            runCatching { wm.removeViewImmediate(view) }
        }
        activeOverlayViews.clear()
    }

    fun activeOverlayCountForTest(): Int = activeOverlayViews.size

    companion object {
        private const val MAX_BLUR_OVERLAYS = 12
        private const val MIN_OVERLAY_PX = 24
        private const val OVERLAY_FLAGS =
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_SECURE
    }
}
