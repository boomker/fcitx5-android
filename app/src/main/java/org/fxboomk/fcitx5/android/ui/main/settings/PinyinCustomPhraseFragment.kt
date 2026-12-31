/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.ui.main.settings

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.data.pinyin.CustomPhraseManager
import org.fxboomk.fcitx5.android.data.pinyin.customphrase.PinyinCustomPhrase
import org.fxboomk.fcitx5.android.ui.common.BaseDynamicListUi
import org.fxboomk.fcitx5.android.ui.common.OnItemChangedListener
import org.fxboomk.fcitx5.android.ui.main.EditDeleteMenuProvider
import org.fxboomk.fcitx5.android.ui.main.MainViewModel
import org.fxboomk.fcitx5.android.ui.main.MainViewModel.ButtonMode
import kotlin.math.min

class PinyinCustomPhraseFragment : Fragment(), OnItemChangedListener<PinyinCustomPhrase> {

    private val viewModel: MainViewModel by activityViewModels()

    private lateinit var ui: BaseDynamicListUi<PinyinCustomPhrase>

    private var savedItems = emptyList<PinyinCustomPhrase>()
    private var queuedItems: List<PinyinCustomPhrase>? = null
    private var saveRevision = 0L


    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val initialEntries = CustomPhraseManager.load()?.toList().orEmpty()
        ui = object : BaseDynamicListUi<PinyinCustomPhrase>(
            requireContext(),
            Mode.FreeAdd("", converter = { PinyinCustomPhrase("", 1, "") }),
            initialEntries,
            enableOrder = true,
            initCheckBox = { entry ->
                isChecked = entry.enabled
                setOnCheckedChangeListener { _, checked ->
                    ui.updateItem(ui.indexItem(entry), entry.copyEnabled(checked))
                }
            }
        ) {
            override fun showEntry(x: PinyinCustomPhrase): String {
                val s = x.serialize()
                val firstLF = s.indexOf('\n')
                val endIndex = min(if (firstLF > 0) firstLF else s.length, 20)
                return if (endIndex == s.length) s else s.take(endIndex) + "…"
            }

            override fun showEditDialog(
                title: String,
                entry: PinyinCustomPhrase?,
                block: (PinyinCustomPhrase) -> Unit
            ) {
                showPhraseEditor(title, entry, editing = entry != null, onSave = block)
            }
        }
        ui.addOnItemChangedListener(this)
        ui.addTouchCallback()
        savedItems = initialEntries
        queuedItems = null
        ++saveRevision
        ui.setViewModel(viewModel)
        return ui.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        // Restored dialogs have no captured callback; match the original entry, not a stale index.
        childFragmentManager.setFragmentResultListener(PinyinCustomPhraseEditorDialog.RESULT, viewLifecycleOwner) { _, result ->
            val item = PinyinCustomPhraseEditorDialog.phrase(result)
            val original = result.getBundle("original")?.let(PinyinCustomPhraseEditorDialog::phrase)
            if (original == null) {
                ui.addItem(item = item)
            } else {
                val index = ui.indexItem(original)
                if (index >= 0 && original != item) ui.updateItem(index, item)
            }
        }
        if (savedInstanceState == null) {
            arguments?.getString("candidateText")?.takeIf { it.isNotEmpty() }?.let { candidate ->
                showPhraseEditor(getString(R.string.add), PinyinCustomPhrase("", 1, candidate), editing = false) {
                    ui.addItem(item = it)
                }
            }
        }
        viewModel.toolbarButton.value =
            if (ui.entries.isNotEmpty()) ButtonMode.EDIT else ButtonMode.NONE
        requireActivity().addMenuProvider(
            EditDeleteMenuProvider(
                buttonMode = viewModel.toolbarButton,
                editButtonAction = { ui.enterMultiSelect(requireActivity().onBackPressedDispatcher) },
                deleteButtonAction = { ui.deleteSelected(); ui.exitMultiSelect() },
                menuHost = requireActivity(),
                lifecycleOwner = viewLifecycleOwner,
            ),
            viewLifecycleOwner,
            Lifecycle.State.STARTED
        )
    }

    private fun showPhraseEditor(
        title: String,
        entry: PinyinCustomPhrase?,
        editing: Boolean,
        onSave: (PinyinCustomPhrase) -> Unit,
    ) {
        viewLifecycleOwner.lifecycleScope.launch {
            val labels = viewModel.fcitx.runOnReady {
                listOf(KEY, ORDER, PHRASE).map { translate(it, CHINESE_ADDONS_DOMAIN) }
            }
            if (childFragmentManager.isStateSaved) return@launch
            childFragmentManager.setFragmentResultListener(PinyinCustomPhraseEditorDialog.RESULT, viewLifecycleOwner) { _, result ->
                onSave(PinyinCustomPhraseEditorDialog.phrase(result))
            }
            PinyinCustomPhraseEditorDialog.newInstance(
                title, labels[0], labels[1], labels[2], entry, editing,
            ).show(childFragmentManager, PinyinCustomPhraseEditorDialog.RESULT)
        }
    }

    override fun onItemAdded(idx: Int, item: PinyinCustomPhrase) {
        saveConfig()
    }

    override fun onItemRemoved(idx: Int, item: PinyinCustomPhrase) {
        saveConfig()
    }

    override fun onItemRemovedBatch(indexed: List<Pair<Int, PinyinCustomPhrase>>) {
        saveConfig()
    }

    override fun onItemUpdated(idx: Int, old: PinyinCustomPhrase, new: PinyinCustomPhrase) {
        saveConfig()
    }

    private fun saveConfig() {
        // Capture on main; the manager keeps this snapshot readable while its
        // application-owned IO queue saves and reloads it after this page closes.
        val items = ui.entries.toList()
        if (items == queuedItems ||
            (queuedItems == null && items == savedItems && !CustomPhraseManager.hasPendingChanges())) return
        queuedItems = items
        val revision = ++saveRevision
        val saving = CustomPhraseManager.save(items.toTypedArray())
        viewLifecycleOwner.lifecycleScope.launch {
            val succeeded = saving.await()
            if (saveRevision == revision) {
                queuedItems = null
                if (succeeded) savedItems = items
            }
        }
    }

    override fun onStart() {
        super.onStart()
        viewModel.setToolbarTitle(getString(R.string.pinyin_config_custom_phrases))
    }

    override fun onStop() {
        saveConfig()
        ui.exitMultiSelect()
        super.onStop()
    }

    override fun onDestroyView() {
        ui.removeItemChangedListener()
        super.onDestroyView()
    }

    companion object {
        const val CHINESE_ADDONS_DOMAIN = "fcitx5-chinese-addons"
        const val KEY = "Key"
        const val ORDER = "Order"
        const val PHRASE = "Phrase"
    }
}
