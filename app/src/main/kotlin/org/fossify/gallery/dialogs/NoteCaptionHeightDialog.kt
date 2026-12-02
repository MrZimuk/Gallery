package org.fossify.gallery.dialogs

import android.text.TextWatcher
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
import org.fossify.gallery.helpers.MAX_NOTE_CAPTION_HEIGHT_PERCENT
import org.fossify.gallery.helpers.MIN_NOTE_CAPTION_HEIGHT_PERCENT

class NoteCaptionHeightDialog(val activity: BaseSimpleActivity, val callback: () -> Unit) {
    private val binding = DialogNoteCaptionHeightBinding.inflate(activity.layoutInflater)
    private var isSyncing = false

    init {
        val current = activity.config.noteCaptionHeightPercent
        val primaryColor = activity.getProperPrimaryColor()
        val textColor = activity.getProperTextColor()

        binding.apply {
            activity.updateTextColors(noteCaptionHeightHolder)
            noteCaptionHeightSeekbar.setColors(textColor, primaryColor, primaryColor)
            noteCaptionHeightSeekbar.max = MAX_NOTE_CAPTION_HEIGHT_PERCENT - MIN_NOTE_CAPTION_HEIGHT_PERCENT
            noteCaptionHeightSeekbar.progress = current - MIN_NOTE_CAPTION_HEIGHT_PERCENT

            noteCaptionHeightInput.setText(current.toString())
            noteCaptionHeightInput.setSelection(noteCaptionHeightInput.text?.length ?: 0)

            noteCaptionHeightSeekbar.onSeekBarChangeListener { progress ->
                if (!isSyncing) {
                    isSyncing = true
                    val value = (MIN_NOTE_CAPTION_HEIGHT_PERCENT + progress).toString()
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
                        val clamped = parsed.coerceIn(MIN_NOTE_CAPTION_HEIGHT_PERCENT, MAX_NOTE_CAPTION_HEIGHT_PERCENT)
                        noteCaptionHeightSeekbar.progress = clamped - MIN_NOTE_CAPTION_HEIGHT_PERCENT
                        isSyncing = false
                    }
                }
            }
        }

        activity.getAlertDialogBuilder()
            .setPositiveButton(org.fossify.commons.R.string.ok) { _, _ -> saveSelection() }
            .setNegativeButton(org.fossify.commons.R.string.cancel, null)
            .apply {
                activity.setupDialogStuff(binding.root, this, R.string.note_caption_height_label) { alertDialog ->
                    alertDialog.showKeyboard(binding.noteCaptionHeightInput)
                }
            }
    }

    private fun saveSelection() {
        val typed = binding.noteCaptionHeightInput.text?.toString()?.toIntOrNull()
            ?: DEFAULT_NOTE_CAPTION_HEIGHT_PERCENT
        val clamped = typed.coerceIn(MIN_NOTE_CAPTION_HEIGHT_PERCENT, MAX_NOTE_CAPTION_HEIGHT_PERCENT)
        activity.config.noteCaptionHeightPercent = clamped
        callback()
    }
}
