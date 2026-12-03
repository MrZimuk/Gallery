package org.fossify.gallery.activities

import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsCompat.Type
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.appbar.AppBarLayout
import kotlinx.coroutines.launch
import org.fossify.commons.extensions.updateMarginWithBase
import org.fossify.commons.extensions.updatePaddingWithBase
import org.fossify.commons.helpers.isPiePlus
import org.fossify.gallery.extensions.config
import org.fossify.gallery.helpers.MediaCaptionPositionHelper

abstract class BaseViewerActivity : SimpleActivity() {
    override val padCutout: Boolean = false
    abstract val contentHolder: View
    abstract val appBarLayout: AppBarLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val contentRoot = findViewById<View>(android.R.id.content)
        ViewCompat.setOnApplyWindowInsetsListener(contentRoot) { _, insets ->
            setupEdgeToEdge(insets)
            insets
        }
        registerShowNotchCollector(contentRoot)
        ensureDisplayCutoutMode()
    }

    override fun onResume() {
        super.onResume()
        ensureDisplayCutoutMode()
        ViewCompat.requestApplyInsets(findViewById(android.R.id.content))
    }

    private fun ensureDisplayCutoutMode() {
        if (!isPiePlus()) return
        if (config.showNotch || config.noteIgnoreCameraCutout) {
            val targetMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            val lp = window.attributes
            if (lp.layoutInDisplayCutoutMode != targetMode) {
                lp.layoutInDisplayCutoutMode = targetMode
                window.attributes = lp
            }
        }
    }

    private fun registerShowNotchCollector(view: View) {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                config.showNotchFlow.collect {
                    view.requestApplyInsets()
                }
            }
        }
    }

    private fun setupEdgeToEdge(insets: WindowInsetsCompat) {
        if (config.showNotch) {
            val systemAndCutout =
                insets.getInsetsIgnoringVisibility(Type.systemBars() or Type.displayCutout())
            appBarLayout.updatePaddingWithBase(
                top = systemAndCutout.top,
                left = systemAndCutout.left,
                right = systemAndCutout.right
            )

            contentHolder.updatePaddingWithBase(left = 0, top = 0, right = 0, bottom = 0)
        } else {
            val system = insets.getInsetsIgnoringVisibility(Type.systemBars())
            val cutout = insets.getInsetsIgnoringVisibility(Type.displayCutout())
            appBarLayout.updatePaddingWithBase(
                top = if (cutout.top > 0) 0 else system.top,
                left = if (cutout.left > 0) 0 else system.left,
                right = if (cutout.right > 0) 0 else system.right
            )

            if (config.noteIgnoreCameraCutout) {
                contentHolder.updatePaddingWithBase(left = 0, top = 0, right = 0, bottom = 0)
            } else {
                contentHolder.updatePaddingWithBase(
                    left = cutout.left,
                    top = cutout.top,
                    right = cutout.right,
                    bottom = cutout.bottom
                )
            }
        }
    }

    fun applyProperHorizontalInsets(view: View, useNoteCutoutPreference: Boolean = false) {
        ViewCompat.setOnApplyWindowInsetsListener(view) { _, insets ->
            val skipCutout = useNoteCutoutPreference && config.noteIgnoreCameraCutout
            when {
                skipCutout -> {
                    val navInsets = MediaCaptionPositionHelper.computeCutoutFreeNavInsets(insets)
                    view.updateMarginWithBase(
                        left = navInsets.left,
                        right = navInsets.right
                    )
                }
                config.showNotch -> {
                    val systemAndCutout =
                        insets.getInsetsIgnoringVisibility(Type.systemBars() or Type.displayCutout())
                    view.updateMarginWithBase(
                        left = systemAndCutout.left,
                        right = systemAndCutout.right
                    )
                }
                else -> {
                    val system = insets.getInsetsIgnoringVisibility(Type.systemBars())
                    val cutout = insets.getInsetsIgnoringVisibility(Type.displayCutout())
                    view.updateMarginWithBase(
                        left = if (cutout.left > 0) 0 else system.left,
                        right = if (cutout.right > 0) 0 else system.right
                    )
                }
            }
            insets
        }
    }
}
