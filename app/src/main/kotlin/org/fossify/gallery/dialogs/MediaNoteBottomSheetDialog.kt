package org.fossify.gallery.dialogs

import android.graphics.drawable.LayerDrawable
import android.view.WindowManager
import androidx.core.content.res.ResourcesCompat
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

            if (!initialNote.isNullOrBlank()) {
                mediaNoteInput.setText(initialNote)
                mediaNoteInput.setSelection(initialNote.length)
            }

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
        dialog.setOnShowListener {
            if (binding.mediaNoteInputLayout.visibility == android.view.View.VISIBLE) {
                activity.showKeyboard(binding.mediaNoteInput)
            }
        }
        dialog.show()
    }
}
