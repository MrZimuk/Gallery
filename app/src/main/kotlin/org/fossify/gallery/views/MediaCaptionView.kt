package org.fossify.gallery.views

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.AttributeSet
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.RelativeLayout
import androidx.core.view.ViewCompat
import androidx.core.widget.NestedScrollView
import org.fossify.commons.extensions.beGone
import org.fossify.commons.extensions.beVisible
import org.fossify.gallery.R
import org.fossify.gallery.databinding.LayoutMediaCaptionBinding
import org.fossify.gallery.extensions.config
import org.fossify.gallery.helpers.CaptionTextFormatter
import org.fossify.gallery.helpers.DEFAULT_NOTE_CAPTION_OPACITY_PERCENT
import org.fossify.gallery.helpers.NOTE_CORNER_BOTTOM_RIGHT
import org.fossify.gallery.helpers.NOTE_LANDSCAPE_BOTTOM_BAR
import org.fossify.gallery.helpers.NOTE_PORTRAIT_TOP_BAR
import org.fossify.gallery.helpers.NOTE_PORTRAIT_TOP_BAR_SHIFT_MEDIA
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

class CaptionScrollView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : NestedScrollView(context, attrs, defStyleAttr) {

    companion object {
        const val DEFAULT_HEIGHT_RATIO = 0.32f
    }

    var heightRatio: Float = DEFAULT_HEIGHT_RATIO
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    var safeTopClearancePx: Int = 0
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    var explicitMaxHeightPx: Int = -1
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var isHorizontalSwipe = false
    private var isVerticalScroll = false

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val minFloor = resources.getDimensionPixelSize(R.dimen.media_caption_min_height)
        val screenHeight = resources.displayMetrics.heightPixels
        val screenMax = (screenHeight * heightRatio).toInt().coerceAtLeast(minFloor)
        val mode = MeasureSpec.getMode(heightMeasureSpec)
        val size = MeasureSpec.getSize(heightMeasureSpec)
        val cappedSize = if (mode == MeasureSpec.AT_MOST || mode == MeasureSpec.EXACTLY) {
            val parentCap = if (explicitMaxHeightPx > 0) {
                explicitMaxHeightPx.coerceAtLeast(min(size, minFloor))
            } else {
                (size - safeTopClearancePx).coerceAtLeast(min(size, minFloor))
            }
            min(parentCap, screenMax)
        } else {
            screenMax
        }
        val specMode = if (mode == MeasureSpec.EXACTLY || mode == MeasureSpec.AT_MOST) {
            mode
        } else {
            MeasureSpec.AT_MOST
        }
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(cappedSize, specMode))
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        updateTouchDirection(ev)
        if (isHorizontalSwipe) {
            return false
        }
        return super.onInterceptTouchEvent(ev)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        updateTouchDirection(ev)
        if (isHorizontalSwipe) {
            return false
        }
        return super.onTouchEvent(ev)
    }

    private fun canScrollVertically(): Boolean = canScrollVertically(-1) || canScrollVertically(1)

    private fun updateTouchDirection(ev: MotionEvent) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                isHorizontalSwipe = false
                isVerticalScroll = false
                parent?.requestDisallowInterceptTouchEvent(false)
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = abs(ev.x - downX)
                val dy = abs(ev.y - downY)
                val isVerticalIntent = canScrollVertically() && dy > touchSlop && dy >= dx
                if (!isVerticalScroll && dx > touchSlop && dx > dy) {
                    isHorizontalSwipe = true
                    parent?.requestDisallowInterceptTouchEvent(false)
                } else if (!isHorizontalSwipe && isVerticalIntent) {
                    isVerticalScroll = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isHorizontalSwipe = false
                isVerticalScroll = false
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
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
    var onHoldTouchEvent: ((MotionEvent) -> Boolean)? = null

    private var currentText: String? = null
    private var isHorizontalMedia: Boolean = false
    private var isFullscreen: Boolean = false
    private var lastIgnoreCameraCutout: Boolean? = null
    internal var defaultBottomAnchorId: Int = View.NO_ID
        private set
    private var defaultBottomMargin: Int = -1
    private var safeTopClearancePx: Int = 0
    private var observedParent: View? = null
    private var isHoldGestureActive: Boolean = false
    private var childrenTouchCancelled: Boolean = false

    init {
        beGone()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            binding.mediaCaptionExpandedText.isFallbackLineSpacing = false
        }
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

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val lp = layoutParams as? RelativeLayout.LayoutParams
        if (lp != null) {
            if (defaultBottomAnchorId == View.NO_ID) {
                val aboveRule = lp.getRule(RelativeLayout.ABOVE)
                defaultBottomAnchorId = if (aboveRule != 0) aboveRule else 0
            }
            if (defaultBottomMargin < 0) {
                defaultBottomMargin = lp.bottomMargin
            }
        }
        val parentView = parent as? View
        if (parentView != null && observedParent !== parentView) {
            observedParent = parentView
            parentView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                post { applyPreferences() }
            }
        }
        ViewCompat.requestApplyInsets(this)
        applyPreferences()
    }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        applyPreferences()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val handler = onHoldTouchEvent
        if (handler == null || state != DisplayState.EXPANDED) {
            return super.dispatchTouchEvent(ev)
        }
        val action = ev.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            isHoldGestureActive = false
            childrenTouchCancelled = false
        }
        if (handler(ev)) {
            isHoldGestureActive = true
        }
        if (isHoldGestureActive) {
            if (!childrenTouchCancelled) {
                val cancelEvent = MotionEvent.obtain(ev).apply {
                    this.action = MotionEvent.ACTION_CANCEL
                }
                super.dispatchTouchEvent(cancelEvent)
                cancelEvent.recycle()
                childrenTouchCancelled = true
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                isHoldGestureActive = false
                childrenTouchCancelled = false
            }
            return true
        }
        return super.dispatchTouchEvent(ev)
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

        binding.mediaCaptionExpandedText.text = CaptionTextFormatter.joinSymbolsToWords(normalized)
        applyPreferences()

        if (forceShow || state == DisplayState.HIDDEN) {
            setState(DisplayState.EXPANDED, animate = false)
        } else {
            applyCaptionState(this, binding, state)
            onDisplayStateChanged?.invoke(state, false)
        }
    }

    fun hasNote(): Boolean = !currentText.isNullOrBlank()

    fun currentNote(): String? = currentText

    fun updateLayoutBounds(
        mediaWidth: Int,
        mediaHeight: Int,
        safeTopClearancePx: Int,
        isFullscreen: Boolean = false
    ) {
        val clearanceChanged = this.safeTopClearancePx != safeTopClearancePx
        val fullscreenChanged = this.isFullscreen != isFullscreen
        this.safeTopClearancePx = safeTopClearancePx
        this.isFullscreen = isFullscreen
        var orientationChanged = false
        if (mediaWidth > 0 && mediaHeight > 0) {
            val horizontal = mediaWidth > mediaHeight
            if (isHorizontalMedia != horizontal) {
                isHorizontalMedia = horizontal
                orientationChanged = true
            }
        }
        if (clearanceChanged || orientationChanged || fullscreenChanged) {
            applyPreferences()
        }
    }

    fun applyCaptionTextColors() {
        val textColor = context.getColor(org.fossify.commons.R.color.theme_dark_text_color)
        binding.mediaCaptionExpandedText.setTextColor(textColor)
        binding.mediaCaptionMinimizedButton.setColorFilter(textColor)
        applyPreferences()
    }

    @SuppressLint("RtlHardcoded")
    fun applyPreferences() {
        val cfg = context.config
        if (lastIgnoreCameraCutout != cfg.noteIgnoreCameraCutout) {
            lastIgnoreCameraCutout = cfg.noteIgnoreCameraCutout
            ViewCompat.requestApplyInsets(this)
        }
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val useSidePanel = isLandscape && cfg.noteLandscapeMode != NOTE_LANDSCAPE_BOTTOM_BAR
        val cornerGravity = if (cfg.noteCaptionCorner == NOTE_CORNER_BOTTOM_RIGHT) {
            Gravity.RIGHT
        } else {
            Gravity.LEFT
        }

        val heightPercent = if (isHorizontalMedia) {
            cfg.noteCaptionHeightHorizontalPercent
        } else {
            cfg.noteCaptionHeightVerticalPercent
        }
        binding.mediaCaptionScroll.heightRatio = heightPercent / PERCENT_DIVISOR
        applyCaptionBackground(binding, cfg.noteCaptionOpacityPercent)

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
            val widthRatio = cfg.noteCaptionLandscapeWidthPercent / PERCENT_DIVISOR
            (resources.displayMetrics.widthPixels * widthRatio).toInt().coerceIn(minW, maxW)
        } else {
            LayoutParams.MATCH_PARENT
        }
        val preferTop = if (isLandscape) {
            cfg.noteCaptionLandscapeTop
        } else {
            cfg.notePortraitMode == NOTE_PORTRAIT_TOP_BAR ||
                cfg.notePortraitMode == NOTE_PORTRAIT_TOP_BAR_SHIFT_MEDIA
        }
        val alignTop = preferTop && state == DisplayState.EXPANDED
        val verticalGravity = if (alignTop) Gravity.TOP else Gravity.BOTTOM
        val targetCardGravity = if (useSidePanel) {
            verticalGravity or cornerGravity
        } else {
            verticalGravity
        }
        if (cardParams.width != targetCardWidth || cardParams.gravity != targetCardGravity) {
            cardParams.width = targetCardWidth
            cardParams.gravity = targetCardGravity
            binding.mediaCaptionExpandedCard.layoutParams = cardParams
        }

        updateCaptionContainerPlacement(
            view = this,
            binding = binding,
            alignTop = alignTop,
            isFullscreen = isFullscreen,
            safeTopClearancePx = safeTopClearancePx,
            defaultBottomAnchorId = defaultBottomAnchorId,
            defaultBottomMargin = defaultBottomMargin.coerceAtLeast(0)
        )
    }

    private fun setState(newState: DisplayState, animate: Boolean) {
        state = newState
        applyCaptionState(this, binding, newState)
        applyPreferences()
        onDisplayStateChanged?.invoke(newState, animate)
    }

    companion object {
        private const val PERCENT_DIVISOR = 100f
    }
}

private fun applyCaptionState(
    view: MediaCaptionView,
    binding: LayoutMediaCaptionBinding,
    state: MediaCaptionView.DisplayState
) {
    when (state) {
        MediaCaptionView.DisplayState.HIDDEN -> view.beGone()
        MediaCaptionView.DisplayState.COLLAPSED -> {
            view.beVisible()
            binding.mediaCaptionMinimizedButton.beVisible()
            binding.mediaCaptionExpandedCard.beGone()
        }
        MediaCaptionView.DisplayState.EXPANDED -> {
            view.beVisible()
            binding.mediaCaptionMinimizedButton.beGone()
            binding.mediaCaptionExpandedCard.beVisible()
            if (binding.mediaCaptionScroll.scrollY != 0) {
                binding.mediaCaptionScroll.scrollTo(0, 0)
            }
        }
    }
}

private const val BG_PERCENT_DIVISOR = 100f
private const val MAX_COLOR_CHANNEL = 255
private const val CAPTION_BG_CHANNEL = 0x12
private const val MAX_STROKE_ALPHA = 0x33

private fun applyCaptionBackground(binding: LayoutMediaCaptionBinding, opacityPercent: Int) {
    val fillAlpha = (MAX_COLOR_CHANNEL * opacityPercent / BG_PERCENT_DIVISOR)
        .roundToInt()
        .coerceIn(0, MAX_COLOR_CHANNEL)
    val fillColor = Color.argb(fillAlpha, CAPTION_BG_CHANNEL, CAPTION_BG_CHANNEL, CAPTION_BG_CHANNEL)
    val strokeAlpha = if (opacityPercent == 0) {
        0
    } else {
        (MAX_STROKE_ALPHA * opacityPercent / DEFAULT_NOTE_CAPTION_OPACITY_PERCENT)
            .coerceIn(1, MAX_STROKE_ALPHA)
    }
    val strokeColor = Color.argb(strokeAlpha, MAX_COLOR_CHANNEL, MAX_COLOR_CHANNEL, MAX_COLOR_CHANNEL)
    val strokeWidth = binding.root.resources.getDimensionPixelSize(R.dimen.media_caption_stroke_width)

    listOf(binding.mediaCaptionExpandedCard, binding.mediaCaptionMinimizedButton).forEach { view ->
        val drawable = view.background?.mutate() as? GradientDrawable ?: return@forEach
        drawable.setColor(fillColor)
        drawable.setStroke(strokeWidth, strokeColor)
    }
}

@Suppress("LongParameterList")
private fun updateCaptionContainerPlacement(
    view: MediaCaptionView,
    binding: LayoutMediaCaptionBinding,
    alignTop: Boolean,
    isFullscreen: Boolean,
    safeTopClearancePx: Int,
    defaultBottomAnchorId: Int,
    defaultBottomMargin: Int
) {
    val lp = view.layoutParams as? RelativeLayout.LayoutParams ?: return
    var lpChanged = false

    if (alignTop) {
        if (lp.getRule(RelativeLayout.ALIGN_PARENT_TOP) != RelativeLayout.TRUE) {
            lp.removeRule(RelativeLayout.ABOVE)
            lp.addRule(RelativeLayout.ALIGN_PARENT_TOP)
            lpChanged = true
        }
        if (lp.topMargin != safeTopClearancePx || lp.bottomMargin != 0) {
            lp.topMargin = safeTopClearancePx
            lp.bottomMargin = 0
            lpChanged = true
        }
        val maxContentHeight = computeTopAlignedMaxContentHeight(
            view = view,
            binding = binding,
            isFullscreen = isFullscreen,
            safeTopClearancePx = safeTopClearancePx,
            defaultBottomAnchorId = defaultBottomAnchorId,
            defaultBottomMargin = defaultBottomMargin
        )
        binding.mediaCaptionScroll.safeTopClearancePx = 0
        binding.mediaCaptionScroll.explicitMaxHeightPx = maxContentHeight
    } else {
        if (lp.getRule(RelativeLayout.ALIGN_PARENT_TOP) != 0) {
            lp.removeRule(RelativeLayout.ALIGN_PARENT_TOP)
            lpChanged = true
        }
        if (defaultBottomAnchorId > 0 && lp.getRule(RelativeLayout.ABOVE) != defaultBottomAnchorId) {
            lp.addRule(RelativeLayout.ABOVE, defaultBottomAnchorId)
            lpChanged = true
        }
        if (lp.topMargin != 0 || lp.bottomMargin != defaultBottomMargin) {
            lp.topMargin = 0
            lp.bottomMargin = defaultBottomMargin
            lpChanged = true
        }
        binding.mediaCaptionScroll.safeTopClearancePx = safeTopClearancePx
        binding.mediaCaptionScroll.explicitMaxHeightPx = -1
    }

    if (lpChanged) {
        view.layoutParams = lp
    }
}

@Suppress("LongParameterList")
private fun computeTopAlignedMaxContentHeight(
    view: MediaCaptionView,
    binding: LayoutMediaCaptionBinding,
    isFullscreen: Boolean,
    safeTopClearancePx: Int,
    defaultBottomAnchorId: Int,
    defaultBottomMargin: Int
): Int {
    val parentGroup = view.parent as? ViewGroup ?: return -1
    val bottomAnchor = if (defaultBottomAnchorId > 0) {
        parentGroup.findViewById<View>(defaultBottomAnchorId)
    } else {
        null
    }
    val visibleAnchorTop = if (!isFullscreen) {
        bottomAnchor?.takeIf { it.visibility == View.VISIBLE && it.top > 0 }?.top
    } else {
        null
    }
    val bottomLimit = visibleAnchorTop ?: parentGroup.height
    if (bottomLimit <= 0) return -1
    val cardPad = binding.mediaCaptionExpandedCard.paddingTop + binding.mediaCaptionExpandedCard.paddingBottom
    return (bottomLimit - defaultBottomMargin - safeTopClearancePx - cardPad).coerceAtLeast(0)
}
