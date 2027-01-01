/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.ui.main.settings

import android.app.AlertDialog
import android.app.Dialog
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.CheckBox
import android.widget.EditText
import androidx.fragment.app.DialogFragment
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.data.pinyin.customphrase.PinyinCustomPhrase
import org.fxboomk.fcitx5.android.utils.materialTextInput
import org.fxboomk.fcitx5.android.utils.onPositiveButtonClick
import org.fxboomk.fcitx5.android.utils.str
import splitties.views.dsl.core.add
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.verticalLayout
import splitties.views.setPaddingDp
import kotlin.math.absoluteValue

/** Shared by the management page and the candidate menu; no data is changed until OK. */
class PinyinCustomPhraseEditorDialog : DialogFragment() {
    private lateinit var keyField: EditText
    private lateinit var orderField: EditText
    private lateinit var autoFollow: CheckBox
    private lateinit var phraseField: EditText

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val args = requireArguments()
        val context = requireContext()
        val keyLabel = args.getString("keyLabel")!!
        val phraseLabel = args.getString("phraseLabel")!!
        val (keyLayout, keyInput) = context.materialTextInput { hint = keyLabel }
        keyField = keyInput.apply {
            id = R.id.pinyin_custom_phrase_key_field
            isSingleLine = true
            filters = arrayOf(InputFilter { source, start, end, _, _, _ ->
                source.subSequence(start, end).filter { it in 'A'..'Z' || it in 'a'..'z' }
            })
            imeOptions = EditorInfo.IME_ACTION_NEXT
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_NORMAL or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        val (orderLayout, orderInput) = context.materialTextInput { hint = args.getString("orderLabel") }
        orderField = orderInput.apply {
            id = R.id.pinyin_custom_phrase_order_field
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_NORMAL or
                InputType.TYPE_NUMBER_FLAG_SIGNED
            imeOptions = EditorInfo.IME_ACTION_NEXT
        }
        val (phraseLayout, phraseInput) = context.materialTextInput { hint = phraseLabel }
        phraseField = phraseInput.apply {
            id = R.id.pinyin_custom_phrase_value_field
            isSingleLine = false
            maxLines = 8
        }
        val entry = args.getBundle("entry")
        keyField.setText(savedInstanceState?.getString("key") ?: entry?.getString("key").orEmpty())
        orderField.setText(savedInstanceState?.getString("order") ?: entry?.getInt("order")?.absoluteValue?.toString() ?: "1")
        phraseField.setText(savedInstanceState?.getString("value") ?: entry?.getString("value").orEmpty())
        autoFollow = CheckBox(context).apply {
            id = R.id.pinyin_custom_phrase_auto_follow
            setText(R.string.custom_phrase_auto_follow)
            isChecked = savedInstanceState?.getBoolean("autoFollow") ?: (entry?.getBoolean("autoFollow") == true)
            orderLayout.isEnabled = !isChecked
            setOnCheckedChangeListener { _, checked ->
                orderLayout.isEnabled = !checked
                if (checked) orderField.error = null
            }
        }
        val layout = context.verticalLayout {
            setPaddingDp(20, 10, 20, 0)
            add(keyLayout, lParams(matchParent))
            add(orderLayout, lParams(matchParent))
            add(autoFollow, lParams(matchParent))
            add(phraseLayout, lParams(matchParent))
        }
        return AlertDialog.Builder(context)
            .setTitle(args.getString("title"))
            .setView(layout)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create().apply { setCanceledOnTouchOutside(false) }
    }

    override fun onStart() {
        super.onStart()
        (requireDialog() as AlertDialog).onPositiveButtonClick onClick@{
            val key = keyField.str
            if (key.isBlank()) {
                keyField.error = getString(R.string._cannot_be_empty, requireArguments().getString("keyLabel"))
                keyField.requestFocus()
                return@onClick false
            }
            keyField.error = null
            val order = if (autoFollow.isChecked) 1 else orderField.str.ifBlank { "1" }.toIntOrNull()
            if (order == null || order < 1) {
                orderField.error = getString(R.string.invalid_value)
                orderField.requestFocus()
                return@onClick false
            }
            orderField.error = null
            val phrase = phraseField.str
            if (phrase.isEmpty()) {
                phraseField.error = getString(R.string._cannot_be_empty, requireArguments().getString("phraseLabel"))
                phraseField.requestFocus()
                return@onClick false
            }
            phraseField.error = null
            val original = requireArguments().getBundle("entry")?.takeIf {
                requireArguments().getBoolean("editing")
            }
            parentFragmentManager.setFragmentResult(RESULT, Bundle().apply {
                putString("key", key)
                // Editing a disabled phrase keeps its enabled state.
                putInt("order", if ((original?.getInt("order") ?: 1) < 0) -order else order)
                putBoolean("autoFollow", autoFollow.isChecked)
                putString("value", phrase)
                putBundle("original", original)
            })
            true
        }
        keyField.requestFocus()
        requireDialog().window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("key", keyField.str)
        outState.putString("order", orderField.str)
        outState.putBoolean("autoFollow", autoFollow.isChecked)
        outState.putString("value", phraseField.str)
        super.onSaveInstanceState(outState)
    }

    companion object {
        const val RESULT = "pinyin-custom-phrase-editor"

        fun phrase(bundle: Bundle) = PinyinCustomPhrase(
            bundle.getString("key")!!, bundle.getInt("order"), bundle.getString("value")!!,
            autoFollow = bundle.getBoolean("autoFollow"),
        )

        fun newInstance(
            title: String,
            keyLabel: String,
            orderLabel: String,
            phraseLabel: String,
            entry: PinyinCustomPhrase?,
            editing: Boolean,
        ) = PinyinCustomPhraseEditorDialog().apply {
            arguments = Bundle().apply {
                putString("title", title)
                putString("keyLabel", keyLabel)
                putString("orderLabel", orderLabel)
                putString("phraseLabel", phraseLabel)
                putBoolean("editing", editing)
                putBundle("entry", entry?.let {
                    Bundle().apply {
                        putString("key", it.key)
                        putInt("order", it.order)
                        putBoolean("autoFollow", it.autoFollow)
                        putString("value", it.value)
                    }
                })
            }
        }
    }
}
