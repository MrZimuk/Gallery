package org.fossify.gallery.views

import android.annotation.SuppressLint
import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.MotionEvent
import android.widget.FrameLayout
import androidx.core.widget.NestedScrollView
import org.fossify.commons.extensions.beGone
import org.fossify.commons.extensions.beVisible
import org.fossify.gallery.R
import org.fossify.gallery.databinding.LayoutMediaCaptionBinding
import kotlin.math.min

class CaptionScrollView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : NestedScrollView(context, attrs, defStyleAttr) {

    companion object {
        private const val MAX_HEIGHT_SCREEN_RATIO = 0.28f
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val maxDimen = resources.getDimensionPixelSize(R.dimen.media_caption_max_height)
        val screenMax = (resources.displayMetrics.heightPixels * MAX_HEIGHT_SCREEN_RATIO).toInt()
        val cappedMax = min(maxDimen, screenMax).coerceAtLeast(1)
        val mode = MeasureSpec.getMode(heightMeasureSpec)
        val size = MeasureSpec.getSize(heightMeasureSpec)
        val cappedSpec = when (mode) {
            MeasureSpec.AT_MOST, MeasureSpec.EXACTLY -> MeasureSpec.makeMeasureSpec(min(size, cappedMax), mode)
            else -> MeasureSpec.makeMeasureSpec(cappedMax, MeasureSpec.AT_MOST)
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
    private var hiddenByUser = false

    var onEditClicked: (() -> Unit)? = null
    var onVisibilityHiddenChanged: ((isHiddenByUser: Boolean) -> Unit)? = null

    init {
        beGone()

        binding.mediaCaptionCollapsedRow.setOnClickListener {
            if (!currentText.isNullOrBlank()) {
                setState(DisplayState.EXPANDED)
            }
        }

        binding.mediaCaptionExpandedText.setOnClickListener {
            if (!currentText.isNullOrBlank()) {
                setState(DisplayState.COLLAPSED)
            }
        }

        binding.mediaCaptionCollapseIcon.setOnClickListener {
            if (!currentText.isNullOrBlank()) {
                setState(DisplayState.COLLAPSED)
            }
        }

        binding.mediaCaptionEditButton.setOnClickListener {
            onEditClicked?.invoke()
        }

        binding.mediaCaptionCollapsedClose.setOnClickListener {
            hideForSession()
        }

        binding.mediaCaptionExpandedClose.setOnClickListener {
            hideForSession()
        }
    }

    fun setNote(note: String?, forceShow: Boolean = false) {
        val normalized = note?.trimEnd()?.takeIf { it.isNotBlank() }
        currentText = normalized
        if (normalized == null) {
            hiddenByUser = false
            state = DisplayState.HIDDEN
            beGone()
            onVisibilityHiddenChanged?.invoke(false)
            return
        }

        val singleLine = normalized.replace('\n', ' ')
        binding.mediaCaptionCollapsedText.text = singleLine
        binding.mediaCaptionExpandedText.text = normalized

        if (forceShow) {
            hiddenByUser = false
            setState(DisplayState.EXPANDED)
            onVisibilityHiddenChanged?.invoke(false)
        } else if (hiddenByUser) {
            state = DisplayState.HIDDEN
            beGone()
        } else if (state == DisplayState.HIDDEN) {
            setState(DisplayState.EXPANDED)
            onVisibilityHiddenChanged?.invoke(false)
        } else {
            applyState()
        }
    }

    fun hasNote(): Boolean = !currentText.isNullOrBlank()

    fun currentNote(): String? = currentText

    fun isHiddenByUser(): Boolean = hasNote() && hiddenByUser

    fun applyCaptionTextColors() {
        val textColor = context.getColor(org.fossify.commons.R.color.theme_dark_text_color)
        binding.mediaCaptionCollapsedText.setTextColor(textColor)
        binding.mediaCaptionExpandedText.setTextColor(textColor)
    }

    fun restoreVisible() {
        if (!currentText.isNullOrBlank()) {
            hiddenByUser = false
            setState(DisplayState.EXPANDED)
            onVisibilityHiddenChanged?.invoke(false)
        }
    }

    private fun hideForSession() {
        hiddenByUser = true
        state = DisplayState.HIDDEN
        beGone()
        onVisibilityHiddenChanged?.invoke(true)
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
                binding.mediaCaptionCollapsedRow.beVisible()
                binding.mediaCaptionExpandedRow.beGone()
            }
            DisplayState.EXPANDED -> {
                beVisible()
                binding.mediaCaptionCollapsedRow.beGone()
                binding.mediaCaptionExpandedRow.beVisible()
                binding.mediaCaptionScroll.scrollTo(0, 0)
            }
        }
    }
}
