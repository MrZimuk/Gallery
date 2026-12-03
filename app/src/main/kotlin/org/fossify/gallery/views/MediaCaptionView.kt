package org.fossify.gallery.views

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.util.AttributeSet
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.widget.FrameLayout
import androidx.core.widget.NestedScrollView
import org.fossify.commons.extensions.beGone
import org.fossify.commons.extensions.beVisible
import org.fossify.gallery.R
import org.fossify.gallery.databinding.LayoutMediaCaptionBinding
import org.fossify.gallery.extensions.config
import org.fossify.gallery.helpers.NOTE_CORNER_BOTTOM_RIGHT
import org.fossify.gallery.helpers.NOTE_LANDSCAPE_BOTTOM_BAR
import kotlin.math.min

class CaptionScrollView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : NestedScrollView(context, attrs, defStyleAttr) {

    companion object {
        const val DEFAULT_HEIGHT_RATIO = 0.32f
        private const val LANDSCAPE_HEIGHT_BOOST = 1.5f
        private const val MIN_LANDSCAPE_RATIO = 0.35f
        private const val MAX_LANDSCAPE_RATIO = 0.72f
    }

    var heightRatio: Float = DEFAULT_HEIGHT_RATIO
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    var useLandscapeSideBoost: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val minFloor = resources.getDimensionPixelSize(R.dimen.media_caption_min_height)
        val screenHeight = resources.displayMetrics.heightPixels
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val effectiveRatio = if (isLandscape && useLandscapeSideBoost) {
            (heightRatio * LANDSCAPE_HEIGHT_BOOST).coerceIn(MIN_LANDSCAPE_RATIO, MAX_LANDSCAPE_RATIO)
        } else {
            heightRatio
        }
        var screenMax = (screenHeight * effectiveRatio).toInt().coerceAtLeast(minFloor)
        if (isLandscape) {
            val topReserve = resources.getDimensionPixelSize(R.dimen.media_caption_landscape_top_reserve)
            screenMax = min(screenMax, (screenHeight - topReserve).coerceAtLeast(minFloor))
        }
        val mode = MeasureSpec.getMode(heightMeasureSpec)
        val size = MeasureSpec.getSize(heightMeasureSpec)
        val cappedSpec = when (mode) {
            MeasureSpec.AT_MOST, MeasureSpec.EXACTLY -> MeasureSpec.makeMeasureSpec(min(size, screenMax), mode)
            else -> MeasureSpec.makeMeasureSpec(screenMax, MeasureSpec.AT_MOST)
        }
        super.onMeasure(widthMeasureSpec, cappedSpec)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (canScrollVertically(-1) || canScrollVertically(1)) {
            parent?.requestDisallowInterceptTouchEvent(true)
        }
        return super.onInterceptTouchEvent(ev)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (canScrollVertically(-1) || canScrollVertically(1)) {
            parent?.requestDisallowInterceptTouchEvent(true)
        }
        return super.onTouchEvent(ev)
    }
}

class MediaCaptionView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    enum class DisplayState {
        HIDDEN,
        EXPANDED,
        COLLAPSED
    }

    private val binding = LayoutMediaCaptionBinding.inflate(LayoutInflater.from(context), this, true)

    var state: DisplayState = DisplayState.HIDDEN
        private set

    var onDisplayStateChanged: ((state: DisplayState, animate: Boolean) -> Unit)? = null

    private var currentText: String? = null

    init {
        beGone()
        applyPreferences()

        binding.mediaCaptionMinimizedButton.setOnClickListener {
            if (!currentText.isNullOrBlank()) {
                setState(DisplayState.EXPANDED, animate = true)
            }
        }

        binding.mediaCaptionExpandedText.setOnClickListener {
            if (!currentText.isNullOrBlank()) {
                setState(DisplayState.COLLAPSED, animate = true)
            }
        }

        binding.mediaCaptionExpandedCard.setOnClickListener {
            if (!currentText.isNullOrBlank()) {
                setState(DisplayState.COLLAPSED, animate = true)
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        applyPreferences()
    }

    fun setNote(note: String?, forceShow: Boolean = false) {
        val normalized = note?.trimEnd()?.takeIf { it.isNotBlank() }
        currentText = normalized
        if (normalized == null) {
            state = DisplayState.HIDDEN
            beGone()
            onDisplayStateChanged?.invoke(DisplayState.HIDDEN, false)
            return
        }

        binding.mediaCaptionExpandedText.text = normalized
        applyPreferences()

        if (forceShow || state == DisplayState.HIDDEN) {
            setState(DisplayState.EXPANDED, animate = false)
        } else {
            applyState()
            onDisplayStateChanged?.invoke(state, false)
        }
    }

    fun hasNote(): Boolean = !currentText.isNullOrBlank()

    fun currentNote(): String? = currentText

    fun applyCaptionTextColors() {
        val textColor = context.getColor(org.fossify.commons.R.color.theme_dark_text_color)
        binding.mediaCaptionExpandedText.setTextColor(textColor)
        binding.mediaCaptionMinimizedButton.setColorFilter(textColor)
        applyPreferences()
    }

    @SuppressLint("RtlHardcoded")
    fun applyPreferences() {
        val cfg = context.config
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val useSidePanel = isLandscape && cfg.noteLandscapeMode != NOTE_LANDSCAPE_BOTTOM_BAR
        val cornerGravity = if (cfg.noteCaptionCorner == NOTE_CORNER_BOTTOM_RIGHT) {
            Gravity.RIGHT
        } else {
            Gravity.LEFT
        }

        binding.mediaCaptionScroll.heightRatio = cfg.noteCaptionHeightPercent / PERCENT_DIVISOR
        binding.mediaCaptionScroll.useLandscapeSideBoost = useSidePanel

        val buttonParams = binding.mediaCaptionMinimizedButton.layoutParams as LayoutParams
        val targetButtonGravity = Gravity.BOTTOM or cornerGravity
        if (buttonParams.gravity != targetButtonGravity) {
            buttonParams.gravity = targetButtonGravity
            binding.mediaCaptionMinimizedButton.layoutParams = buttonParams
        }

        val cardParams = binding.mediaCaptionExpandedCard.layoutParams as LayoutParams
        val targetCardWidth = if (useSidePanel) {
            val minW = resources.getDimensionPixelSize(R.dimen.media_caption_landscape_min_width)
            val maxW = resources.getDimensionPixelSize(R.dimen.media_caption_landscape_max_width)
            (resources.displayMetrics.widthPixels * LANDSCAPE_PANEL_WIDTH_RATIO).toInt().coerceIn(minW, maxW)
        } else {
            LayoutParams.MATCH_PARENT
        }
        val targetCardGravity = if (useSidePanel) {
            Gravity.BOTTOM or cornerGravity
        } else {
            Gravity.BOTTOM
        }
        if (cardParams.width != targetCardWidth || cardParams.gravity != targetCardGravity) {
            cardParams.width = targetCardWidth
            cardParams.gravity = targetCardGravity
            binding.mediaCaptionExpandedCard.layoutParams = cardParams
        }
    }

    private fun setState(newState: DisplayState, animate: Boolean) {
        state = newState
        applyState()
        onDisplayStateChanged?.invoke(newState, animate)
    }

    private fun applyState() {
        when (state) {
            DisplayState.HIDDEN -> beGone()
            DisplayState.COLLAPSED -> {
                beVisible()
                binding.mediaCaptionMinimizedButton.beVisible()
                binding.mediaCaptionExpandedCard.beGone()
            }
            DisplayState.EXPANDED -> {
                beVisible()
                binding.mediaCaptionMinimizedButton.beGone()
                binding.mediaCaptionExpandedCard.beVisible()
                binding.mediaCaptionScroll.scrollTo(0, 0)
            }
        }
    }

    companion object {
        private const val PERCENT_DIVISOR = 100f
        private const val LANDSCAPE_PANEL_WIDTH_RATIO = 0.36f
    }
}
