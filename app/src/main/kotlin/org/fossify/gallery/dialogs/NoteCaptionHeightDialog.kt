package org.fossify.gallery.dialogs

import android.text.InputFilter
import androidx.core.widget.doAfterTextChanged
import org.fossify.commons.activities.BaseSimpleActivity
import org.fossify.commons.extensions.getAlertDialogBuilder
import org.fossify.commons.extensions.getProperPrimaryColor
import org.fossify.commons.extensions.getProperTextColor
import org.fossify.commons.extensions.onSeekBarChangeListener
import org.fossify.commons.extensions.setupDialogStuff
import org.fossify.commons.extensions.showKeyboard
import org.fossify.commons.extensions.updateTextColors
import org.fossify.gallery.R
import org.fossify.gallery.databinding.DialogNoteCaptionHeightBinding
import org.fossify.gallery.extensions.config
import org.fossify.gallery.helpers.DEFAULT_NOTE_CAPTION_HEIGHT_PERCENT
import org.fossify.gallery.helpers.DEFAULT_NOTE_CAPTION_LANDSCAPE_WIDTH_PERCENT
import org.fossify.gallery.helpers.DEFAULT_NOTE_CAPTION_OPACITY_PERCENT
import org.fossify.gallery.helpers.MAX_NOTE_CAPTION_HEIGHT_PERCENT
import org.fossify.gallery.helpers.MAX_NOTE_CAPTION_LANDSCAPE_WIDTH_PERCENT
import org.fossify.gallery.helpers.MAX_NOTE_CAPTION_OPACITY_PERCENT
import org.fossify.gallery.helpers.MIN_NOTE_CAPTION_HEIGHT_PERCENT
import org.fossify.gallery.helpers.MIN_NOTE_CAPTION_LANDSCAPE_WIDTH_PERCENT
import org.fossify.gallery.helpers.MIN_NOTE_CAPTION_OPACITY_PERCENT

class NoteCaptionHeightDialog(
    val activity: BaseSimpleActivity,
    private val mode: Mode,
    val callback: () -> Unit
) {
    enum class Mode {
        VERTICAL_HEIGHT,
        HORIZONTAL_HEIGHT,
        LANDSCAPE_WIDTH,
        OPACITY
    }

    private val binding = DialogNoteCaptionHeightBinding.inflate(activity.layoutInflater)
    private var isSyncing = false

    private val minValue = when (mode) {
        Mode.OPACITY -> MIN_NOTE_CAPTION_OPACITY_PERCENT
        Mode.LANDSCAPE_WIDTH -> MIN_NOTE_CAPTION_LANDSCAPE_WIDTH_PERCENT
        Mode.VERTICAL_HEIGHT, Mode.HORIZONTAL_HEIGHT -> MIN_NOTE_CAPTION_HEIGHT_PERCENT
    }
    private val maxValue = when (mode) {
        Mode.OPACITY -> MAX_NOTE_CAPTION_OPACITY_PERCENT
        Mode.LANDSCAPE_WIDTH -> MAX_NOTE_CAPTION_LANDSCAPE_WIDTH_PERCENT
        Mode.VERTICAL_HEIGHT, Mode.HORIZONTAL_HEIGHT -> MAX_NOTE_CAPTION_HEIGHT_PERCENT
    }
    private val defaultValue = when (mode) {
        Mode.OPACITY -> DEFAULT_NOTE_CAPTION_OPACITY_PERCENT
        Mode.LANDSCAPE_WIDTH -> DEFAULT_NOTE_CAPTION_LANDSCAPE_WIDTH_PERCENT
        Mode.VERTICAL_HEIGHT, Mode.HORIZONTAL_HEIGHT -> DEFAULT_NOTE_CAPTION_HEIGHT_PERCENT
    }
    private val titleRes = when (mode) {
        Mode.VERTICAL_HEIGHT -> R.string.note_caption_height_vertical_label
        Mode.HORIZONTAL_HEIGHT -> R.string.note_caption_height_horizontal_label
        Mode.LANDSCAPE_WIDTH -> R.string.note_caption_width_label
        Mode.OPACITY -> R.string.note_caption_opacity_label
    }
    private val hintRes = when (mode) {
        Mode.OPACITY -> R.string.note_caption_opacity_hint
        Mode.LANDSCAPE_WIDTH -> R.string.note_caption_width_hint
        Mode.VERTICAL_HEIGHT, Mode.HORIZONTAL_HEIGHT -> R.string.note_caption_height_hint
    }

    init {
        val current = when (mode) {
            Mode.VERTICAL_HEIGHT -> activity.config.noteCaptionHeightVerticalPercent
            Mode.HORIZONTAL_HEIGHT -> activity.config.noteCaptionHeightHorizontalPercent
            Mode.LANDSCAPE_WIDTH -> activity.config.noteCaptionLandscapeWidthPercent
            Mode.OPACITY -> activity.config.noteCaptionOpacityPercent
        }
        val primaryColor = activity.getProperPrimaryColor()
        val textColor = activity.getProperTextColor()

        binding.apply {
            activity.updateTextColors(noteCaptionHeightHolder)
            noteCaptionHeightInputLayout.hint = activity.getString(hintRes)
            noteCaptionHeightInput.filters = arrayOf(InputFilter.LengthFilter(maxValue.toString().length))
            noteCaptionHeightSeekbar.setColors(textColor, primaryColor, primaryColor)
            noteCaptionHeightSeekbar.max = maxValue - minValue
            noteCaptionHeightSeekbar.progress = (current - minValue).coerceIn(0, noteCaptionHeightSeekbar.max)

            noteCaptionHeightInput.setText(current.toString())
            noteCaptionHeightInput.setSelection(noteCaptionHeightInput.text?.length ?: 0)

            noteCaptionHeightSeekbar.onSeekBarChangeListener { progress ->
                if (!isSyncing) {
                    isSyncing = true
                    val value = (minValue + progress).toString()
                    noteCaptionHeightInput.setText(value)
                    noteCaptionHeightInput.setSelection(value.length)
                    isSyncing = false
                }
            }

            noteCaptionHeightInput.doAfterTextChanged { editable ->
                if (!isSyncing) {
                    val parsed = editable?.toString()?.toIntOrNull()
                    if (parsed != null) {
                        isSyncing = true
                        val clamped = parsed.coerceIn(minValue, maxValue)
                        noteCaptionHeightSeekbar.progress = clamped - minValue
                        isSyncing = false
                    }
                }
            }
        }

        activity.getAlertDialogBuilder()
            .setPositiveButton(org.fossify.commons.R.string.ok) { _, _ -> saveSelection() }
            .setNegativeButton(org.fossify.commons.R.string.cancel, null)
            .apply {
                activity.setupDialogStuff(binding.root, this, titleRes) { alertDialog ->
                    alertDialog.showKeyboard(binding.noteCaptionHeightInput)
                }
            }
    }

    private fun saveSelection() {
        val typed = binding.noteCaptionHeightInput.text?.toString()?.toIntOrNull() ?: defaultValue
        val clamped = typed.coerceIn(minValue, maxValue)
        when (mode) {
            Mode.VERTICAL_HEIGHT -> activity.config.noteCaptionHeightVerticalPercent = clamped
            Mode.HORIZONTAL_HEIGHT -> activity.config.noteCaptionHeightHorizontalPercent = clamped
            Mode.LANDSCAPE_WIDTH -> activity.config.noteCaptionLandscapeWidthPercent = clamped
            Mode.OPACITY -> activity.config.noteCaptionOpacityPercent = clamped
        }
        callback()
    }
}
