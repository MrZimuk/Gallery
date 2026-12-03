package org.fossify.gallery.helpers

import android.content.res.Configuration
import android.graphics.Point
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.alexvasilkov.gestures.GestureFrameLayout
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
        captionView.setMediaOrientation(mediaWidth, mediaHeight)
        val targetTranslationY = -computePortraitShiftUpPx(
            viewerActivity = viewerActivity,
            isFullscreen = isFullscreen,
            mediaWidth = mediaWidth,
            mediaHeight = mediaHeight,
            isZoomedOut = isZoomedOut,
            captionView = captionView,
            viewportView = viewportView
        )
        val targetTranslationX = computeLandscapeShiftXPx(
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
    private fun computePortraitShiftUpPx(
        viewerActivity: BaseViewerActivity?,
        isFullscreen: Boolean,
        mediaWidth: Int,
        mediaHeight: Int,
        isZoomedOut: Boolean,
        captionView: MediaCaptionView,
        viewportView: View
    ): Float {
        val context = viewportView.context
        if (!context.config.noteAlignVerticalMediaTop) return 0f
        if (context.resources.configuration.orientation != Configuration.ORIENTATION_PORTRAIT) return 0f
        if (captionView.state != MediaCaptionView.DisplayState.EXPANDED) return 0f
        if (mediaWidth <= 1 || mediaHeight < mediaWidth) return 0f
        if (!isZoomedOut) return 0f

        val viewportWidth = viewportView.width
        val viewportHeight = viewportView.height
        if (viewportWidth <= 0 || viewportHeight <= 0) return 0f

        val displayedHeight = minOf(
            viewportHeight.toFloat(),
            viewportWidth.toFloat() * (mediaHeight.toFloat() / mediaWidth.toFloat())
        )
        val topSpace = (viewportHeight - displayedHeight) / 2f
        if (topSpace <= 0f) return 0f

        val safeTopPx = computeSafeTopPx(viewerActivity, isFullscreen, viewportView)
        return (topSpace - safeTopPx).coerceAtLeast(0f)
    }

    @Suppress("ReturnCount")
    private fun computeLandscapeShiftXPx(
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
        val safeOppositePx = computeSafeHorizontalInsetPx(viewportView, checkLeft = panelOnRight)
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
        val showNotch = viewportView.context.config.showNotch
        val insetTypes = WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
        val topSystemInset = rootInsets.getInsetsIgnoringVisibility(insetTypes).top
        return if (showNotch) topSystemInset.toFloat() else 0f
    }

    private fun computeSafeHorizontalInsetPx(viewportView: View, checkLeft: Boolean): Float {
        val rootInsets = ViewCompat.getRootWindowInsets(viewportView) ?: return 0f
        if (!viewportView.context.config.showNotch) return 0f
        val insetTypes = WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
        val insets = rootInsets.getInsetsIgnoringVisibility(insetTypes)
        return (if (checkLeft) insets.left else insets.right).toFloat()
    }
}
