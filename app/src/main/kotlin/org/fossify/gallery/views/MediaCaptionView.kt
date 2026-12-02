package org.fossify.gallery.views

import android.annotation.SuppressLint
import android.content.Context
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
import org.fossify.gallery.helpers.NOTE_CAPTION_HEIGHT_COMPACT
import org.fossify.gallery.helpers.NOTE_CAPTION_HEIGHT_TALL
import org.fossify.gallery.helpers.NOTE_CAPTION_HEIGHT_VERY_TALL
import org.fossify.gallery.helpers.NOTE_CORNER_BOTTOM_RIGHT
import kotlin.math.min

class CaptionScrollView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : NestedScrollView(context, attrs, defStyleAttr) {

    companion object {
        const val DEFAULT_HEIGHT_RATIO = 0.40f
    }

    var heightRatio: Float = DEFAULT_HEIGHT_RATIO
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val minFloor = resources.getDimensionPixelSize(R.dimen.media_caption_min_height)
        val screenMax = (resources.displayMetrics.heightPixels * heightRatio).toInt().coerceAtLeast(minFloor)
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

    private var currentText: String? = null

    init {
        beGone()
        applyPreferences()

        binding.mediaCaptionMinimizedButton.setOnClickListener {
            if (!currentText.isNullOrBlank()) {
                setState(DisplayState.EXPANDED)
            }
        }

        binding.mediaCaptionExpandedText.setOnClickListener {
            if (!currentText.isNullOrBlank()) {
                setState(DisplayState.COLLAPSED)
            }
        }

        binding.mediaCaptionExpandedCard.setOnClickListener {
            if (!currentText.isNullOrBlank()) {
                setState(DisplayState.COLLAPSED)
            }
        }
    }

    fun setNote(note: String?, forceShow: Boolean = false) {
        val normalized = note?.trimEnd()?.takeIf { it.isNotBlank() }
        currentText = normalized
        if (normalized == null) {
            state = DisplayState.HIDDEN
            beGone()
            return
        }

        binding.mediaCaptionExpandedText.text = normalized
        applyPreferences()

        if (forceShow || state == DisplayState.HIDDEN) {
            setState(DisplayState.EXPANDED)
        } else {
            applyState()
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

    fun applyPreferences() {
        val cfg = context.config
        binding.mediaCaptionScroll.heightRatio = when (cfg.noteCaptionHeight) {
            NOTE_CAPTION_HEIGHT_COMPACT -> RATIO_COMPACT
            NOTE_CAPTION_HEIGHT_TALL -> RATIO_TALL
            NOTE_CAPTION_HEIGHT_VERY_TALL -> RATIO_VERY_TALL
            else -> CaptionScrollView.DEFAULT_HEIGHT_RATIO
        }

        val targetGravity = if (cfg.noteCaptionCorner == NOTE_CORNER_BOTTOM_RIGHT) {
            Gravity.BOTTOM or Gravity.END
        } else {
            Gravity.BOTTOM or Gravity.START
        }
        val params = binding.mediaCaptionMinimizedButton.layoutParams as LayoutParams
        if (params.gravity != targetGravity) {
            params.gravity = targetGravity
            binding.mediaCaptionMinimizedButton.layoutParams = params
        }
    }

    private fun setState(newState: DisplayState) {
        state = newState
        applyState()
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
        private const val RATIO_COMPACT = 0.25f
        private const val RATIO_TALL = 0.55f
        private const val RATIO_VERY_TALL = 0.70f
    }
}
