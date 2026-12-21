package org.fossify.gallery.helpers

import android.content.res.Configuration
import android.graphics.Point
import android.view.View
import android.view.ViewGroup
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.alexvasilkov.gestures.GestureFrameLayout
import org.fossify.gallery.R
import org.fossify.gallery.activities.BaseViewerActivity
import org.fossify.gallery.extensions.config
import org.fossify.gallery.views.MediaCaptionView

internal object MediaCaptionPositionHelper {
    const val ZOOM_TOLERANCE = 1.02f
    private const val ANIM_DURATION_MS = 150L

    fun updateVerticalVideoAlignment(
        viewerActivity: BaseViewerActivity?,
        isFullscreen: Boolean,
        videoSize: Point,
        captionView: MediaCaptionView,
        viewportView: GestureFrameLayout,
        vararg mediaViews: View,
        animate: Boolean = false
    ) {
        updateVerticalMediaAlignment(
            viewerActivity = viewerActivity,
            isFullscreen = isFullscreen,
            mediaWidth = videoSize.x,
            mediaHeight = videoSize.y,
            isZoomedOut = viewportView.controller.state.zoom <= ZOOM_TOLERANCE,
            captionView = captionView,
            viewportView = viewportView,
            mediaViews = mediaViews,
            animate = animate
        )
    }

    @Suppress("LongParameterList")
    fun updateVerticalMediaAlignment(
        viewerActivity: BaseViewerActivity?,
        isFullscreen: Boolean,
        mediaWidth: Int,
        mediaHeight: Int,
        isZoomedOut: Boolean,
        captionView: MediaCaptionView,
        viewportView: View,
        vararg mediaViews: View,
        animate: Boolean = false
    ) {
        captionView.updateLayoutBounds(
            mediaWidth = mediaWidth,
            mediaHeight = mediaHeight,
            safeTopClearancePx = computeCaptionSafeTopClearancePx(viewerActivity, isFullscreen, viewportView),
            isFullscreen = isFullscreen
        )
        val targetTranslationY = computePortraitTranslationYPx(
            viewerActivity = viewerActivity,
            isFullscreen = isFullscreen,
            mediaWidth = mediaWidth,
            mediaHeight = mediaHeight,
            isZoomedOut = isZoomedOut,
            captionView = captionView,
            viewportView = viewportView
        )
        val targetTranslationX = computeLandscapeShiftXPx(
            isFullscreen = isFullscreen,
            mediaWidth = mediaWidth,
            mediaHeight = mediaHeight,
            isZoomedOut = isZoomedOut,
            captionView = captionView,
            viewportView = viewportView
        )
        mediaViews.forEach { target ->
            if (target.translationX != targetTranslationX || target.translationY != targetTranslationY) {
                if (animate) {
                    target.animate()
                        .translationX(targetTranslationX)
                        .translationY(targetTranslationY)
                        .setDuration(ANIM_DURATION_MS)
                        .start()
                } else {
                    target.animate().cancel()
                    target.translationX = targetTranslationX
                    target.translationY = targetTranslationY
                }
            }
        }
    }

    @Suppress("ReturnCount", "LongParameterList")
    private fun computePortraitTranslationYPx(
        viewerActivity: BaseViewerActivity?,
        isFullscreen: Boolean,
        mediaWidth: Int,
        mediaHeight: Int,
        isZoomedOut: Boolean,
        captionView: MediaCaptionView,
        viewportView: View
    ): Float {
        val context = viewportView.context
        val portraitMode = context.config.notePortraitMode
        val shiftUp = portraitMode == NOTE_PORTRAIT_BOTTOM_BAR_SHIFT_MEDIA
        val shiftDown = portraitMode == NOTE_PORTRAIT_TOP_BAR_SHIFT_MEDIA
        if (!shiftUp && !shiftDown) return 0f
        if (context.resources.configuration.orientation != Configuration.ORIENTATION_PORTRAIT) return 0f
        if (captionView.state != MediaCaptionView.DisplayState.EXPANDED) return 0f
        if (mediaWidth <= 1 || mediaHeight <= 1 || !isZoomedOut) return 0f
        if (shiftUp && mediaHeight < mediaWidth) return 0f

        val viewportWidth = viewportView.width
        val viewportHeight = viewportView.height
        if (viewportWidth <= 0 || viewportHeight <= 0) return 0f

        val displayedHeight = minOf(
            viewportHeight.toFloat(),
            viewportWidth.toFloat() * (mediaHeight.toFloat() / mediaWidth.toFloat())
        )
        val verticalSpace = (viewportHeight - displayedHeight) / 2f
        if (verticalSpace <= 0f) return 0f

        return if (shiftUp) {
            val safeTopPx = computeSafeTopPx(viewerActivity, isFullscreen, viewportView)
            -(verticalSpace - safeTopPx).coerceAtLeast(0f)
        } else {
            val safeBottomPx = computeSafeBottomPx(viewerActivity, isFullscreen, captionView, viewportView)
            (verticalSpace - safeBottomPx).coerceAtLeast(0f)
        }
    }

    @Suppress("ReturnCount", "LongParameterList")
    private fun computeLandscapeShiftXPx(
        isFullscreen: Boolean,
        mediaWidth: Int,
        mediaHeight: Int,
        isZoomedOut: Boolean,
        captionView: MediaCaptionView,
        viewportView: View
    ): Float {
        val context = viewportView.context
        val config = context.config
        if (config.noteLandscapeMode != NOTE_LANDSCAPE_SIDE_PANEL_SHIFT_MEDIA) return 0f
        if (context.resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE) return 0f
        if (captionView.state != MediaCaptionView.DisplayState.EXPANDED) return 0f
        if (mediaWidth <= 1 || mediaHeight <= 1 || !isZoomedOut) return 0f

        val viewportWidth = viewportView.width
        val viewportHeight = viewportView.height
        if (viewportWidth <= 0 || viewportHeight <= 0) return 0f

        val displayedWidth = minOf(
            viewportWidth.toFloat(),
            viewportHeight.toFloat() * (mediaWidth.toFloat() / mediaHeight.toFloat())
        )
        val sideSpace = (viewportWidth - displayedWidth) / 2f
        if (sideSpace <= 0f) return 0f

        val panelOnRight = config.noteCaptionCorner == NOTE_CORNER_BOTTOM_RIGHT
        val safeOppositePx = computeSafeHorizontalInsetPx(
            viewportView = viewportView,
            isFullscreen = isFullscreen,
            checkLeft = panelOnRight
        )
        val shift = (sideSpace - safeOppositePx).coerceAtLeast(0f)
        return if (panelOnRight) -shift else shift
    }

    private fun computeSafeTopPx(
        viewerActivity: BaseViewerActivity?,
        isFullscreen: Boolean,
        viewportView: View
    ): Float {
        if (!isFullscreen) {
            val appBarHeight = viewerActivity?.appBarLayout?.height ?: 0
            if (appBarHeight > 0) return appBarHeight.toFloat()
        }
        val rootInsets = ViewCompat.getRootWindowInsets(viewportView) ?: return 0f
        val cfg = viewportView.context.config
        if (!cfg.showNotch || cfg.noteIgnoreCameraCutout) return 0f
        val insetTypes = WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
        val topSystemInset = if (isFullscreen) {
            rootInsets.getInsets(insetTypes).top
        } else {
            rootInsets.getInsetsIgnoringVisibility(insetTypes).top
        }
        return topSystemInset.toFloat()
    }

    private fun computeSafeBottomPx(
        viewerActivity: BaseViewerActivity?,
        isFullscreen: Boolean,
        captionView: MediaCaptionView,
        viewportView: View
    ): Float {
        val rootInsets = ViewCompat.getRootWindowInsets(viewportView)
        val insetTypes = WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
        if (isFullscreen) {
            val cfg = viewportView.context.config
            return if (rootInsets != null && cfg.showNotch && !cfg.noteIgnoreCameraCutout) {
                rootInsets.getInsets(insetTypes).bottom.toFloat()
            } else {
                0f
            }
        }
        val anchorClearance = computeBottomAnchorClearancePx(captionView)
        val contentBottomPad = viewerActivity?.contentHolder?.paddingBottom ?: 0
        val systemBottom = rootInsets?.getInsetsIgnoringVisibility(insetTypes)?.bottom ?: 0
        val safeInsetBottom = (systemBottom - contentBottomPad).coerceAtLeast(0)
        return maxOf(anchorClearance, safeInsetBottom).toFloat()
    }

    private fun computeSafeHorizontalInsetPx(
        viewportView: View,
        isFullscreen: Boolean,
        checkLeft: Boolean
    ): Float {
        val rootInsets = ViewCompat.getRootWindowInsets(viewportView) ?: return 0f
        val cfg = viewportView.context.config
        if (!cfg.showNotch && !cfg.noteIgnoreCameraCutout) return 0f
        val insets = when {
            cfg.noteIgnoreCameraCutout -> computeCutoutFreeNavInsets(rootInsets)
            isFullscreen -> rootInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            else -> rootInsets.getInsetsIgnoringVisibility(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
        }
        return (if (checkLeft) insets.left else insets.right).toFloat()
    }

    fun computeCutoutFreeNavInsets(insets: WindowInsetsCompat): Insets {
        if (!insets.isVisible(WindowInsetsCompat.Type.navigationBars())) {
            return Insets.NONE
        }
        val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
        val cutout = insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.displayCutout())
        return Insets.of(
            (nav.left - cutout.left).coerceAtLeast(0),
            (nav.top - cutout.top).coerceAtLeast(0),
            (nav.right - cutout.right).coerceAtLeast(0),
            (nav.bottom - cutout.bottom).coerceAtLeast(0)
        )
    }

    private fun computeCaptionSafeTopClearancePx(
        viewerActivity: BaseViewerActivity?,
        isFullscreen: Boolean,
        viewportView: View
    ): Int {
        val margin = viewportView.resources.getDimensionPixelSize(org.fossify.commons.R.dimen.medium_margin)
        if (!isFullscreen) {
            val appBarHeight = viewerActivity?.appBarLayout?.height ?: 0
            val contentTopPad = viewerActivity?.contentHolder?.paddingTop ?: 0
            if (appBarHeight > 0) {
                return (appBarHeight - contentTopPad).coerceAtLeast(0) + margin
            }
            val insetTypes = WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            val fallbackInset = ViewCompat.getRootWindowInsets(viewportView)
                ?.getInsetsIgnoringVisibility(insetTypes)?.top ?: 0
            val typedArray = viewportView.context.obtainStyledAttributes(intArrayOf(android.R.attr.actionBarSize))
            val actionBarHeight = typedArray.getDimensionPixelSize(0, 0)
            typedArray.recycle()
            return (fallbackInset + actionBarHeight - contentTopPad).coerceAtLeast(0) + margin
        }
        val cfg = viewportView.context.config
        val cutoutTop = if (cfg.showNotch && !cfg.noteIgnoreCameraCutout) {
            ViewCompat.getRootWindowInsets(viewportView)
                ?.getInsets(WindowInsetsCompat.Type.displayCutout())?.top ?: 0
        } else {
            0
        }
        return cutoutTop + margin
    }
}

private fun computeBottomAnchorClearancePx(captionView: MediaCaptionView): Int {
    val anchorId = captionView.defaultBottomAnchorId
    val parentGroup = captionView.parent as? ViewGroup
    val bottomAnchor = if (parentGroup != null && anchorId > 0) parentGroup.findViewById<View>(anchorId) else null
    if (parentGroup == null || bottomAnchor == null) return 0
    if (anchorId == R.id.bottom_actions_dummy && !captionView.context.config.bottomActions) return 0

    val measuredClearance = if (bottomAnchor.visibility == View.VISIBLE && bottomAnchor.top > 0) {
        (parentGroup.height - bottomAnchor.top).coerceAtLeast(0)
    } else {
        0
    }
    if (measuredClearance > 0) return measuredClearance

    val fallbackHeight = viewExpectedHeight(bottomAnchor)
    val extraDummyHeight = if (anchorId == R.id.bottom_video_time_holder && captionView.context.config.bottomActions) {
        parentGroup.findViewById<View>(R.id.bottom_actions_dummy)?.let(::viewExpectedHeight) ?: 0
    } else {
        0
    }
    return fallbackHeight + extraDummyHeight
}

private fun viewExpectedHeight(view: View): Int {
    val lpHeight = view.layoutParams?.height?.takeIf { it > 0 } ?: 0
    return maxOf(view.height, lpHeight)
}
