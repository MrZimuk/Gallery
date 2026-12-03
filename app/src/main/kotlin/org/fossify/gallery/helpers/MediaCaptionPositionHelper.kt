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
        val targetShift = computeShiftUpPx(
            viewerActivity = viewerActivity,
            isFullscreen = isFullscreen,
            mediaWidth = mediaWidth,
            mediaHeight = mediaHeight,
            isZoomedOut = isZoomedOut,
            captionView = captionView,
            viewportView = viewportView
        )
        val targetTranslationY = -targetShift
        mediaViews.forEach { target ->
            if (target.translationY != targetTranslationY) {
                if (animate) {
                    target.animate().translationY(targetTranslationY).setDuration(ANIM_DURATION_MS).start()
                } else {
                    target.animate().cancel()
                    target.translationY = targetTranslationY
                }
            }
        }
    }

    @Suppress("ReturnCount", "LongParameterList")
    private fun computeShiftUpPx(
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
}
