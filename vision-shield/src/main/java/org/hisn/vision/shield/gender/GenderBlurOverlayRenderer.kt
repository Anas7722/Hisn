package org.hisn.vision.shield.gender

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import org.hisn.vision.shield.ai.BlurRegion
import org.hisn.vision.shield.ai.NormalizedRect

/**
 * Renders non-blocking, non-touchable `TYPE_APPLICATION_OVERLAY` privacy blurs over detected
 * target bounding boxes or full-screen (`API 26–35`). Displays real in-memory frosted Gaussian
 * (and optional grayscale) patches cropped from the current screen frame via [FastInMemoryBlurEngine],
 * with immediate bitmap recycling on frame updates or clear.
 */
interface GenderOverlayRenderer {
    fun render(
        regions: List<BlurRegion>,
        fullScreen: Boolean,
        screenWidthPx: Int,
        screenHeightPx: Int,
        sourceFrame: Bitmap? = null,
        blurAmountPx: Int = GenderVisionStore.DEFAULT_BLUR_AMOUNT_PX,
        grayscaleBlur: Boolean = GenderVisionStore.DEFAULT_GRAYSCALE_BLUR,
        preblurredBitmaps: List<Bitmap?> = emptyList(),
    )

    fun clear()
}

class WindowGenderOverlayRenderer(
    private val context: Context,
    private val windowManager: WindowManager?,
) : GenderOverlayRenderer {

    private val activeOverlayViews = mutableListOf<View>()
    private val activeBitmaps = mutableListOf<Bitmap>()

    override fun render(
        regions: List<BlurRegion>,
        fullScreen: Boolean,
        screenWidthPx: Int,
        screenHeightPx: Int,
        sourceFrame: Bitmap?,
        blurAmountPx: Int,
        grayscaleBlur: Boolean,
        preblurredBitmaps: List<Bitmap?>,
    ) {
        val wm = windowManager
        if (wm == null) {
            recycleUnusedPreblurred(preblurredBitmaps, emptySet())
            return
        }
        clear()
        if (regions.isEmpty() || screenWidthPx <= 0 || screenHeightPx <= 0) {
            recycleUnusedPreblurred(preblurredBitmaps, emptySet())
            return
        }

        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        val retainedBitmaps = HashSet<Bitmap>()

        if (fullScreen) {
            val patch = resolvePatchBitmap(
                preblurred = preblurredBitmaps.getOrNull(0),
                sourceFrame = sourceFrame,
                normalizedBox = FULL_SCREEN_RECT,
                blurAmountPx = blurAmountPx,
                grayscaleBlur = grayscaleBlur,
            )
            val view = buildOverlayView(
                density = density,
                roundedCorners = false,
                blurredPatch = patch,
            )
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
                if (patch != null && !patch.isRecycled) {
                    activeBitmaps += patch
                    retainedBitmaps += patch
                }
            } else if (patch != null && !patch.isRecycled) {
                patch.recycle()
            }
            recycleUnusedPreblurred(preblurredBitmaps, retainedBitmaps)
            return
        }

        val capped = regions.take(MAX_BLUR_OVERLAYS)
        for ((index, region) in capped.withIndex()) {
            val px = region.box.toPixelRect(screenWidthPx, screenHeightPx)
            val w = px.width()
            val h = px.height()
            if (w < MIN_OVERLAY_PX || h < MIN_OVERLAY_PX) continue

            val patch = resolvePatchBitmap(
                preblurred = preblurredBitmaps.getOrNull(index),
                sourceFrame = sourceFrame,
                normalizedBox = region.box,
                blurAmountPx = blurAmountPx,
                grayscaleBlur = grayscaleBlur,
            )
            val view = buildOverlayView(
                density = density,
                roundedCorners = true,
                blurredPatch = patch,
            )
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
                if (patch != null && !patch.isRecycled) {
                    activeBitmaps += patch
                    retainedBitmaps += patch
                }
            } else if (patch != null && !patch.isRecycled) {
                patch.recycle()
            }
        }
        recycleUnusedPreblurred(preblurredBitmaps, retainedBitmaps)
    }

    private fun resolvePatchBitmap(
        preblurred: Bitmap?,
        sourceFrame: Bitmap?,
        normalizedBox: NormalizedRect,
        blurAmountPx: Int,
        grayscaleBlur: Boolean,
    ): Bitmap? {
        if (preblurred != null && !preblurred.isRecycled) {
            return preblurred
        }
        val frame = sourceFrame?.takeIf { !it.isRecycled } ?: return null
        return FastInMemoryBlurEngine.blurRegion(
            source = frame,
            normalizedBox = normalizedBox,
            blurAmountPx = blurAmountPx,
            grayscale = grayscaleBlur,
        )
    }

    private fun buildOverlayView(
        density: Float,
        roundedCorners: Boolean,
        blurredPatch: Bitmap?,
    ): View {
        if (blurredPatch != null && !blurredPatch.isRecycled) {
            val radiusPx = 12f * density
            return ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_XY
                setImageBitmap(blurredPatch)
                if (roundedCorners) {
                    outlineProvider = object : ViewOutlineProvider() {
                        override fun getOutline(view: View, outline: Outline) {
                            outline.setRoundRect(0, 0, view.width, view.height, radiusPx)
                        }
                    }
                    clipToOutline = true
                }
            }
        }
        return FrameLayout(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = if (roundedCorners) 12f * density else 0f
                setColor(FALLBACK_FROSTED_SCRIM_COLOR)
            }
        }
    }

    private fun recycleUnusedPreblurred(
        preblurredBitmaps: List<Bitmap?>,
        retained: Set<Bitmap>,
    ) {
        for (bmp in preblurredBitmaps) {
            if (bmp != null && bmp !in retained && !bmp.isRecycled) {
                bmp.recycle()
            }
        }
    }

    override fun clear() {
        val wm = windowManager
        for (view in activeOverlayViews) {
            if (view is ImageView) {
                view.setImageDrawable(null)
            }
            if (wm != null) {
                runCatching { wm.removeViewImmediate(view) }
            }
        }
        activeOverlayViews.clear()
        for (bmp in activeBitmaps) {
            if (!bmp.isRecycled) {
                bmp.recycle()
            }
        }
        activeBitmaps.clear()
    }

    fun activeOverlayCountForTest(): Int = activeOverlayViews.size

    fun activeBitmapCountForTest(): Int = activeBitmaps.count { !it.isRecycled }

    companion object {
        internal const val MAX_BLUR_OVERLAYS = 12
        private const val MIN_OVERLAY_PX = 24
        private val FULL_SCREEN_RECT = NormalizedRect(0f, 0f, 1f, 1f)
        private val FALLBACK_FROSTED_SCRIM_COLOR = Color.argb(242, 42, 48, 56)
        private const val OVERLAY_FLAGS =
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
    }
}
