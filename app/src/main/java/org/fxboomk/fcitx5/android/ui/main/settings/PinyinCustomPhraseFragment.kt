/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.ui.main.settings

import android.net.Uri
import android.os.Bundle
import android.text.TextUtils
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.MenuProvider
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.data.pinyin.CustomPhraseManager
import org.fxboomk.fcitx5.android.data.pinyin.customphrase.CustomPhraseFile
import org.fxboomk.fcitx5.android.data.pinyin.customphrase.PinyinCustomPhrase
import org.fxboomk.fcitx5.android.ui.common.BaseDynamicListUi
import org.fxboomk.fcitx5.android.ui.common.OnItemChangedListener
import org.fxboomk.fcitx5.android.ui.main.EditDeleteMenuProvider
import org.fxboomk.fcitx5.android.ui.main.MainViewModel
import org.fxboomk.fcitx5.android.ui.main.MainViewModel.ButtonMode
import org.fxboomk.fcitx5.android.utils.item
import splitties.dimensions.dp
import splitties.resources.styledColor
import kotlin.math.min

class PinyinCustomPhraseFragment : Fragment(), OnItemChangedListener<PinyinCustomPhrase> {

    private val viewModel: MainViewModel by activityViewModels()

    private lateinit var ui: BaseDynamicListUi<PinyinCustomPhrase>
    private var loadJob: Job? = null

    private var savedItems = emptyList<PinyinCustomPhrase>()
    private var queuedItems: List<PinyinCustomPhrase>? = null
    private var saveRevision = 0L

    private val openFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importFile(uri)
    }
    private val createFile = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) exportFile(uri)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        queuedItems = null
        ++saveRevision
        return FrameLayout(requireContext())
    }

    private fun createList(initialEntries: List<PinyinCustomPhrase>): View {
        ui = object : BaseDynamicListUi<PinyinCustomPhrase>(
            requireContext(),
            Mode.FreeAdd("", converter = { PinyinCustomPhrase("", 1, "") }),
            initialEntries,
            enableOrder = true,
            initCheckBox = { entry ->
                setOnCheckedChangeListener(null)
                isChecked = entry.enabled
                setOnCheckedChangeListener { _, checked ->
                    ui.updateItem(ui.indexItem(entry), entry.copyEnabled(checked))
                }
            }
        ) {
            override fun showEntry(x: PinyinCustomPhrase): String {
                val autoLabel = if (x.autoFollow) ctx.getString(R.string.custom_phrase_auto_follow) else ""
                val s = x.serialize(autoLabel)
                val firstLF = s.indexOf('\n')
                val endIndex = min(if (firstLF > 0) firstLF else s.length, 20 + autoLabel.length)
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
        ui.setViewModel(viewModel)
        return LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply {
                setText(R.string.custom_phrase_auto_follow_hint)
                textSize = 14f
                setTextColor(context.styledColor(android.R.attr.textColorSecondary))
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(16), dp(12), dp(16), dp(12))
            }, LinearLayout.LayoutParams(-1, -2))
            addView(ui.root, LinearLayout.LayoutParams(-1, 0, 1f))
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        viewModel.toolbarButton.value = ButtonMode.NONE
        loadJob = viewLifecycleOwner.lifecycleScope.launch {
            savedItems = withContext(Dispatchers.IO) { CustomPhraseManager.load()?.toList().orEmpty() }
            (view as FrameLayout).addView(createList(savedItems))
            bindEditor(savedInstanceState == null)
        }
    }

    private fun bindEditor(firstCreation: Boolean) {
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
        if (firstCreation) {
            arguments?.getString("candidateText")?.takeIf { it.isNotEmpty() }?.let { candidate ->
                showPhraseEditor(getString(R.string.add), PinyinCustomPhrase("", 1, candidate), editing = false) {
                    ui.addItem(item = it)
                }
            }
        }
        viewModel.toolbarButton.value =
            if (ui.entries.isNotEmpty()) ButtonMode.EDIT else ButtonMode.NONE
        val editMenu = EditDeleteMenuProvider(
            buttonMode = viewModel.toolbarButton,
            editButtonAction = { ui.enterMultiSelect(requireActivity().onBackPressedDispatcher) },
            deleteButtonAction = { ui.deleteSelected(); ui.exitMultiSelect() },
            menuHost = requireActivity(),
            lifecycleOwner = viewLifecycleOwner,
        )
        requireActivity().addMenuProvider(object : MenuProvider by editMenu {
            override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
                editMenu.onCreateMenu(menu, menuInflater)
                if (ui.multiselect) return
                menu.item(R.string.import_from_file) {
                    MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.import_)
                        .setMessage(R.string.custom_phrase_file_hint)
                        .setPositiveButton(R.string.import_from_file) { _, _ ->
                            openFile.launch(arrayOf("*/*"))
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
                menu.item(R.string.export) { createFile.launch("customphrase.txt") }
                    .isEnabled = ui.entries.isNotEmpty()
            }
        }, viewLifecycleOwner, Lifecycle.State.STARTED)
    }

    internal fun importFile(uri: Uri) = viewLifecycleOwner.lifecycleScope.launch {
        loadJob?.join()
        val context = requireContext()
        val existing = ui.entries.toList()
        val (added, skipped) = try {
            withContext(Dispatchers.IO) {
                val input = checkNotNull(context.contentResolver.openInputStream(uri))
                val incoming = input.use(CustomPhraseFile::read)
                val added = CustomPhraseFile.additions(existing, incoming)
                added to (incoming.size - added.size)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val message = if (e is CustomPhraseFile.InvalidLine) {
                getString(R.string.custom_phrase_invalid_line, e.number)
            } else getString(R.string.custom_phrase_import_failed)
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            return@launch
        }
        if (existing != ui.entries) {
            Toast.makeText(context, R.string.custom_phrase_import_changed, Toast.LENGTH_LONG).show()
            return@launch
        }
        if (added.isNotEmpty()) {
            // Rebind once. Calling addItem for each row would save and show undo for every entry.
            ui.exitMultiSelect()
            ui.removeItemChangedListener()
            val container = requireView() as FrameLayout
            container.removeAllViews()
            container.addView(createList(existing + added))
            viewModel.toolbarButton.value = ButtonMode.EDIT
            saveConfig()
            CustomPhraseManager.awaitPendingSave()
            if (CustomPhraseManager.hasPendingChanges()) return@launch // Manager reports save failures.
        }
        val message = getString(R.string.custom_phrase_imported, added.size, skipped)
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    }

    internal fun exportFile(uri: Uri) = viewLifecycleOwner.lifecycleScope.launch {
        loadJob?.join()
        val context = requireContext()
        val snapshot = ui.entries.toList()
        val message = try {
            withContext(Dispatchers.IO) {
                val output = checkNotNull(context.contentResolver.openOutputStream(uri, "wt"))
                output.bufferedWriter(Charsets.UTF_8).use { CustomPhraseFile.write(it, snapshot) }
            }
            getString(R.string.custom_phrase_exported, snapshot.size)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            getString(R.string.custom_phrase_export_failed)
        }
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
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

    override fun onItemAddedBatch(indexed: List<Pair<Int, PinyinCustomPhrase>>) {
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
        if (loadJob?.isCompleted == true && this::ui.isInitialized) {
            saveConfig()
            ui.exitMultiSelect()
        }
        super.onStop()
    }

    override fun onDestroyView() {
        if (this::ui.isInitialized) ui.removeItemChangedListener()
        loadJob = null
        super.onDestroyView()
    }

    companion object {
        const val CHINESE_ADDONS_DOMAIN = "fcitx5-chinese-addons"
        const val KEY = "Key"
        const val ORDER = "Order"
        const val PHRASE = "Phrase"
    }
}
