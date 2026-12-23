package org.fossify.gallery.dialogs

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.WindowManager
import androidx.core.content.res.ResourcesCompat
import androidx.core.widget.NestedScrollView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import org.fossify.commons.activities.BaseSimpleActivity
import org.fossify.commons.extensions.applyColorFilter
import org.fossify.commons.extensions.beGone
import org.fossify.commons.extensions.beVisible
import org.fossify.commons.extensions.beVisibleIf
import org.fossify.commons.extensions.getProperBackgroundColor
import org.fossify.commons.extensions.getProperPrimaryColor
import org.fossify.commons.extensions.getProperTextColor
import org.fossify.commons.extensions.hideKeyboard
import org.fossify.commons.extensions.showKeyboard
import org.fossify.commons.extensions.updateTextColors
import org.fossify.gallery.R
import org.fossify.gallery.databinding.DialogMediaNoteBottomSheetBinding
import kotlin.math.min

class NoteEditorScrollView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : NestedScrollView(context, attrs, defStyleAttr) {

    var maxHeightPx: Int = -1
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (maxHeightPx > 0) {
            val mode = MeasureSpec.getMode(heightMeasureSpec)
            val size = MeasureSpec.getSize(heightMeasureSpec)
            val cappedSize = if (mode == MeasureSpec.AT_MOST || mode == MeasureSpec.EXACTLY) {
                min(size, maxHeightPx)
            } else {
                maxHeightPx
            }
            val specMode = if (mode == MeasureSpec.EXACTLY) MeasureSpec.EXACTLY else MeasureSpec.AT_MOST
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(cappedSize, specMode))
        } else {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }
}

class MediaNoteBottomSheetDialog(
    private val activity: BaseSimpleActivity,
    initialNote: String? = null,
    private val bulkItemCount: Int = 1,
    private val skippedUnsupportedCount: Int = 0,
    private val onConfirm: (mode: BulkMode, text: String?) -> Unit
) {
    enum class BulkMode {
        REPLACE,
        APPEND,
        CLEAR
    }

    private val binding = DialogMediaNoteBottomSheetBinding.inflate(activity.layoutInflater)
    private val dialog = BottomSheetDialog(activity, R.style.CustomBottomSheetDialogTheme)

    init {
        val background = ResourcesCompat.getDrawable(
            activity.resources,
            org.fossify.commons.R.drawable.bottom_sheet_bg,
            activity.theme
        )
        (background as? LayerDrawable)
            ?.findDrawableByLayerId(org.fossify.commons.R.id.bottom_sheet_background)
            ?.applyColorFilter(activity.getProperBackgroundColor())

        val textColor = activity.getProperTextColor()
        val primaryColor = activity.getProperPrimaryColor()
        val isBulk = bulkItemCount > 1

        binding.apply {
            root.background = background
            activity.updateTextColors(mediaNoteSheetHolder)

            mediaNoteSheetTitle.text = if (isBulk) {
                activity.getString(R.string.edit_note_count, bulkItemCount)
            } else {
                activity.getString(R.string.edit_note)
            }

            if (skippedUnsupportedCount > 0) {
                mediaNoteSheetSubtitle.text = activity.resources.getQuantityString(
                    R.plurals.note_skipped_unsupported,
                    skippedUnsupportedCount,
                    skippedUnsupportedCount
                )
                mediaNoteSheetSubtitle.beVisible()
            } else {
                mediaNoteSheetSubtitle.beGone()
            }

            mediaNoteBulkModeGroup.beVisibleIf(isBulk)
            mediaNoteClearButton.beVisibleIf(!isBulk && !initialNote.isNullOrBlank())

            mediaNoteCancelButton.setTextColor(textColor)
            mediaNoteClearButton.setTextColor(textColor)
            mediaNoteSaveButton.setTextColor(primaryColor)

            val density = activity.resources.displayMetrics.density
            mediaNoteInputLayout.background = GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                cornerRadius = INPUT_BORDER_CORNER_DP * density
                setStroke((INPUT_BORDER_STROKE_DP * density).toInt().coerceAtLeast(1), primaryColor)
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                mediaNoteInput.isFallbackLineSpacing = false
            }

            if (!initialNote.isNullOrBlank()) {
                mediaNoteInput.setText(initialNote)
                mediaNoteInput.setSelection(initialNote.length)
            }

            val metrics = activity.resources.displayMetrics
            val isLandscape = activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            val heightRatio = if (isLandscape) LANDSCAPE_HEIGHT_RATIO else PORTRAIT_HEIGHT_RATIO
            mediaNoteInputScroll.maxHeightPx = (metrics.heightPixels * heightRatio).toInt()
            setupInputTouchScroll()

            mediaNoteBulkModeGroup.setOnCheckedChangeListener { _, checkedId ->
                val isClear = checkedId == R.id.media_note_mode_clear
                mediaNoteInputLayout.beVisibleIf(!isClear)
                if (isClear) {
                    activity.hideKeyboard()
                }
            }

            mediaNoteClearButton.setOnClickListener {
                dialog.dismiss()
                onConfirm(BulkMode.CLEAR, null)
            }

            mediaNoteCancelButton.setOnClickListener {
                dialog.dismiss()
            }

            mediaNoteSaveButton.setOnClickListener {
                val mode = if (!isBulk) {
                    BulkMode.REPLACE
                } else {
                    when (mediaNoteBulkModeGroup.checkedRadioButtonId) {
                        R.id.media_note_mode_append -> BulkMode.APPEND
                        R.id.media_note_mode_clear -> BulkMode.CLEAR
                        else -> BulkMode.REPLACE
                    }
                }
                val text = if (mode == BulkMode.CLEAR) {
                    null
                } else {
                    mediaNoteInput.text?.toString()?.trimEnd()?.takeIf { it.isNotBlank() }
                }
                dialog.dismiss()
                onConfirm(mode, text)
            }
        }

        dialog.setContentView(binding.root)
        @Suppress("DEPRECATION")
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true
        dialog.behavior.isDraggable = false
        dialog.setOnShowListener {
            if (binding.mediaNoteInputLayout.visibility == android.view.View.VISIBLE) {
                activity.showKeyboard(binding.mediaNoteInput)
                binding.mediaNoteInputScroll.post {
                    binding.mediaNoteInputScroll.fullScroll(android.view.View.FOCUS_DOWN)
                    binding.mediaNoteInput.requestFocus()
                }
            }
        }
        dialog.show()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupInputTouchScroll() {
        binding.mediaNoteInputScroll.setOnTouchListener { view, event ->
            val canScroll = view.canScrollVertically(-1) || view.canScrollVertically(1)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                    if (canScroll) view.parent?.requestDisallowInterceptTouchEvent(true)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                }
            }
            false
        }
    }

    companion object {
        private const val LANDSCAPE_HEIGHT_RATIO = 0.30f
        private const val PORTRAIT_HEIGHT_RATIO = 0.42f
        private const val INPUT_BORDER_CORNER_DP = 4f
        private const val INPUT_BORDER_STROKE_DP = 1.5f
    }
}
