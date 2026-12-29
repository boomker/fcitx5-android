/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.ui.main.settings.im

import android.app.Dialog
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SearchView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.button.MaterialButton
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.tabs.TabLayout
import com.google.android.material.tabs.TabLayoutMediator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.core.BlockedWordLimits
import org.fxboomk.fcitx5.android.core.BlockedWordReplacement
import org.fxboomk.fcitx5.android.databinding.DialogAddBlockedWordBinding
import org.fxboomk.fcitx5.android.databinding.DialogReplaceBlockedWordsBinding
import org.fxboomk.fcitx5.android.ui.common.withLoadingDialog
import org.fxboomk.fcitx5.android.ui.main.MainViewModel
import org.fxboomk.fcitx5.android.ui.main.settings.SettingsRoute
import org.fxboomk.fcitx5.android.ui.main.settings.im.BlockedWordPages.Words
import org.fxboomk.fcitx5.android.utils.lazyRoute
import org.fxboomk.fcitx5.android.utils.toast

private fun CharSequence.hasBlockedWord() = any { it != ',' && !it.isWhitespace() && it != '\uFEFF' }

class BlockedWordsFragment : Fragment(R.layout.blocked_words_controls) {
    private val viewModel: MainViewModel by activityViewModels()
    private val args by lazyRoute<SettingsRoute.BlockedWords>()
    private val pages = BlockedWordPages(
        revision = { viewModel.fcitx.runOnReady { getBlockedWordRevision() } },
    ) { prediction ->
        val scheme = args.uniqueName
        viewModel.fcitx.runOnReady { getBlockedWordSnapshot(scheme, prediction) }
    }
    private val state get() = pages.state
    private var mediator: TabLayoutMediator? = null

    // Separate launchers keep the original tab even if the picker recreates the activity.
    private val exportRegular = exportLauncher(prediction = false)
    private val exportPredictions = exportLauncher(prediction = true)

    private fun exportLauncher(prediction: Boolean) =
        registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
            if (uri == null) return@registerForActivityResult
            val ctx = requireContext()
            viewLifecycleOwner.lifecycleScope.withLoadingDialog(ctx, R.string.saving) {
                try {
                    pages.load(prediction)
                    val snapshot = state.value
                    val words = snapshot.forType(prediction)
                    require(words.isNotEmpty())
                    withContext(Dispatchers.IO) {
                        val output = requireNotNull(ctx.contentResolver.openOutputStream(uri, "wt"))
                        output.bufferedWriter(Charsets.UTF_8).use {
                            BlockedWordImport.write(it, words, snapshot.replacementsFor(prediction))
                        }
                    }
                    ctx.toast(ctx.getString(R.string.blocked_words_exported, words.size))
                } catch (e: CancellationException) {
                    throw e
                } catch (_: BlockedWordLimits.TooLarge) {
                    ctx.toast(R.string.blocked_words_too_large)
                } catch (_: Exception) {
                    ctx.toast(R.string.save_failed)
                }
            }
        }

    private fun updateExportButton() {
        val page = requireView()
        val prediction = page.findViewById<ViewPager2>(R.id.blocked_words_pager).currentItem == TAB_PREDICTION
        page.findViewById<View>(R.id.export_blocked_words).isEnabled = state.value.forType(prediction).isNotEmpty()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val tabs = view.findViewById<TabLayout>(R.id.blocked_words_tabs)
        val pager = view.findViewById<ViewPager2>(R.id.blocked_words_pager)
        pager.offscreenPageLimit = 1
        pager.adapter = object : FragmentStateAdapter(this) {
            override fun getItemCount() = 2

            override fun createFragment(position: Int) = WordListFragment().apply {
                arguments = Bundle().apply { putBoolean("prediction", position == TAB_PREDICTION) }
            }
        }
        mediator = TabLayoutMediator(tabs, pager) { tab, position ->
            tab.setText(
                if (position == TAB_PREDICTION) R.string.blocked_predictions
                else R.string.blocked_regular_candidates
            )
        }.also { it.attach() }

        val search = view.findViewById<SearchView>(R.id.blocked_words_search)
        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) = updateExportButton()
        })
        view.findViewById<View>(R.id.export_blocked_words).setOnClickListener {
            search.clearFocus()
            val prediction = pager.currentItem == TAB_PREDICTION
            val type = if (prediction) "predictions" else "candidates"
            val launcher = if (prediction) exportPredictions else exportRegular
            launcher.launch("blocked-${args.uniqueName}-$type.csv")
        }
        search.setQuery(state.value.query, false)
        search.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(text: String?): Boolean {
                search.clearFocus()
                return true
            }

            override fun onQueryTextChange(text: String?): Boolean {
                state.value = state.value.copy(query = text.orEmpty().trim())
                return true
            }
        })
    }

    private fun showAddDialog(prediction: Boolean) {
        requireView().findViewById<SearchView>(R.id.blocked_words_search).clearFocus()
        AddWordDialog().apply {
            arguments = Bundle().apply {
                putString("word", state.value.query)
                putBoolean("prediction", prediction)
            }
        }.show(childFragmentManager, "addWord")
    }

    override fun onStart() {
        super.onStart()
        viewModel.setToolbarTitle(getString(R.string.manage_blocked_words))
        updateExportButton()
    }

    override fun onDestroyView() {
        state.value = Words(query = state.value.query)
        mediator?.detach()
        mediator = null
        requireView().findViewById<ViewPager2>(R.id.blocked_words_pager).adapter = null
        super.onDestroyView()
    }

    private suspend fun reload(prediction: Boolean) {
        pages.load(prediction, refresh = true)
        updateExportButton()
    }

    class ReplacementDialog : DialogFragment() {
        // A selection can contain the entire imported list, too large for a Bundle.
        class Selection : ViewModel() {
            var words = emptyList<String>()
            var commonRule: BlockedWordReplacement? = null
            var hasRules = false
        }

        private val selection by viewModels<Selection>()
        private var initialWords = emptyList<String>()

        internal fun originalLabel() = selection.words.singleOrNull()?.blockedWordLabel().orEmpty()

        fun show(page: BlockedWordsFragment, prediction: Boolean, words: List<String>, editWord: Boolean = false) {
            initialWords = words
            arguments = Bundle().apply {
                putBoolean("prediction", prediction)
                putBoolean("editWord", editWord)
            }
            show(page.childFragmentManager, "replacement")
        }

        override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
            val page = requireParentFragment() as BlockedWordsFragment
            val prediction = requireArguments().getBoolean("prediction")
            if (initialWords.isNotEmpty()) {
                val rules = page.state.value.replacementsFor(prediction)
                selection.words = initialWords
                selection.commonRule = rules[initialWords.first()]?.takeIf { first ->
                    initialWords.all { rules[it] == first }
                }
                selection.hasRules = initialWords.any(rules::containsKey)
                initialWords = emptyList()
            }
            val words = selection.words
            val original = if (requireArguments().getBoolean("editWord")) words.singleOrNull() else null
            val binding = DialogReplaceBlockedWordsBinding.inflate(layoutInflater)
            val word = binding.blockedWordOriginal
            val input = binding.blockedWordReplacementInput
            val form = if (original != null) {
                binding.blockedWordOriginalLabel.isVisible = true
                binding.blockedWordReplacementLabel.isVisible = true
                word.isVisible = true
                word.setText(original)
                ScrollView(requireContext()).apply { addView(binding.root) }
            } else {
                binding.blockedWordReplacementLabel.labelFor = View.NO_ID
                input.setHint(R.string.blocked_word_replacement_hint)
                binding.root
            }
            val phrases = binding.blockedWordReplacementInPhrases
            input.setText(selection.commonRule?.text.orEmpty())
            input.setSelection(input.length())
            phrases.isChecked = selection.commonRule?.inPhrases == true
            val dialog = AlertDialog.Builder(requireContext())
                .apply {
                    if (original != null) {
                        setTitle(R.string.edit_blocked_word)
                        setNeutralButton(R.string.delete, null)
                    } else {
                        setTitle(R.string.replace_selected_blocked_words_title)
                        setMessage(getString(R.string.blocked_word_replacement_message, words.size))
                        if (selection.hasRules) setNeutralButton(R.string.clear_replacement, null)
                    }
                }
                .setView(form)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.save, null)
                .create()
            if (original != null) {
                // Let the form scroll within the space above the IME, keeping the actions visible.
                @Suppress("DEPRECATION")
                dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            }
            dialog.setOnShowListener {
                // Process death discards the selection. Never apply a restored draft to other rows.
                if (words.isEmpty()) {
                    dismiss()
                    return@setOnShowListener
                }
                val save = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                val neutral = dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
                var saving = false
                fun updateControls() {
                    val hasText = input.text.isNotBlank()
                    binding.blockedWordSeparatorHelp.isVisible = original != null && word.text.isEmpty()
                    word.isEnabled = !saving
                    input.isEnabled = !saving
                    phrases.isEnabled = !saving && hasText
                    save.isEnabled = !saving && if (original == null) hasText else
                        word.text.hasBlockedWord() || original.contentEquals(word.text)
                    neutral.isEnabled = !saving && (original != null || selection.hasRules)
                }
                fun applyRule(rule: BlockedWordReplacement?, delete: Boolean = false) {
                    if (saving) return
                    val draft = if (!delete && original != null) word.text.toString() else null
                    saving = true
                    updateControls()
                    page.viewLifecycleOwner.lifecycleScope.withLoadingDialog(requireContext(), R.string.saving) {
                        val existing = page.state.value.forType(prediction)
                        val targets = try {
                            withContext(Dispatchers.Default) {
                                // Quoted CSV words may contain literal separators. Parse only a changed field.
                                if (draft == null || draft == original) words else BlockedWordImport.parse(draft)
                            }
                        } catch (_: IllegalArgumentException) {
                            saving = false
                            updateControls()
                            word.error = page.getString(R.string.blocked_import_error)
                            return@withLoadingDialog
                        }
                        val problem = withContext(Dispatchers.Default) {
                            when {
                                targets.isEmpty() -> R.string.blocked_word_hint
                                draft != null && targets.any { it != original && existing.binarySearch(it) >= 0 } ->
                                    R.string.blocked_word_duplicate
                                (rule != null || targets != words) && !BlockedWordLimits.valid(targets, rule) ->
                                    R.string.blocked_words_too_large
                                else -> null
                            }
                        }
                        if (problem != null) {
                            saving = false
                            updateControls()
                            val field = if (problem == R.string.blocked_words_too_large) input else word
                            field.error = page.getString(problem)
                            return@withLoadingDialog
                        }
                        val saved = page.viewModel.fcitx.runOnReady {
                            val scheme = page.args.uniqueName
                            when {
                                original == null -> setBlockedWordReplacement(scheme, prediction, words, rule)
                                delete -> unblockCandidate(scheme, prediction, original)
                                else -> editBlockedWord(scheme, prediction, original, targets, rule)
                            }
                        }
                        if (saved) {
                            if (isAdded) dismiss()
                            page.reload(prediction)
                        } else if (isAdded) {
                            saving = false
                            updateControls()
                            requireContext().toast(R.string.save_failed)
                        }
                    }
                }
                updateControls()
                input.doAfterTextChanged { updateControls() }
                if (original != null) {
                    word.doAfterTextChanged {
                        word.error = null
                        updateControls()
                    }
                    childFragmentManager.setFragmentResultListener("delete", this) { _, _ ->
                        applyRule(null, delete = true)
                    }
                    neutral.setOnClickListener { ConfirmDeleteDialog().show(childFragmentManager, "delete") }
                } else {
                    neutral.setOnClickListener { if (selection.hasRules) applyRule(null) }
                }
                save.setOnClickListener {
                    val raw = input.text.toString()
                    val text = if (original != null) raw else raw.trim()
                    if (text.isNotEmpty()) applyRule(BlockedWordReplacement(text, phrases.isChecked))
                    else if (original != null) applyRule(null)
                }
            }
            return dialog
        }
    }

    class ConfirmDeleteDialog : DialogFragment() {
        override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
            val editor = requireParentFragment() as ReplacementDialog
            return AlertDialog.Builder(requireContext())
                .setMessage(getString(R.string.delete_blocked_word_confirm, editor.originalLabel()))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.delete) { _, _ ->
                    parentFragmentManager.setFragmentResult("delete", Bundle.EMPTY)
                }
                .create()
        }
    }

    class WordListFragment : Fragment(R.layout.blocked_words_list) {
        val prediction get() = requireArguments().getBoolean("prediction")

        override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
            super.onViewCreated(view, savedInstanceState)
            val parent = requireParentFragment() as BlockedWordsFragment
            val list = view.findViewById<RecyclerView>(R.id.blocked_words_list)
            val browsingPadding = list.paddingBottom
            val add = view.findViewById<View>(R.id.add_blocked_word)
            val empty = view.findViewById<TextView>(R.id.blocked_words_empty)
            val controls = view.findViewById<View>(R.id.blocked_words_selection)
            val edit = view.findViewById<MaterialButton>(R.id.edit_blocked_words)
            val all = view.findViewById<MaterialButton>(R.id.select_all_blocked_words)
            val invert = view.findViewById<MaterialButton>(R.id.invert_blocked_words)
            val cancel = view.findViewById<MaterialButton>(R.id.cancel_blocked_words)
            val remove = view.findViewById<MaterialButton>(R.id.remove_selected_blocked_words)
            val replace = view.findViewById<MaterialButton>(R.id.replace_selected_blocked_words)
            val selected = mutableSetOf<String>()
            var displayed: Words? = null
            var editing = false
            var saving = false

            // While a filter or a diff is pending, the old rows may still be visible.
            fun canEdit() = editing && isResumed && !saving && displayed == parent.state.value

            fun updateControls() {
                val count = selected.size
                val total = list.adapter?.itemCount ?: 0
                controls.isVisible = total > 0 || editing
                edit.isEnabled = !editing && !saving && total > 0
                all.isEnabled = editing && !saving && count < total
                invert.isEnabled = editing && !saving && total > 0
                cancel.isEnabled = editing && !saving
                remove.isVisible = count > 0
                remove.isEnabled = !saving && count > 0
                replace.isVisible = count > 0
                replace.isEnabled = !saving && count > 0
                if (count > 0) {
                    remove.text = getString(R.string.remove_selected_blocked_words, count)
                    replace.text = getString(R.string.replace_selected_blocked_words, count)
                }
            }

            fun toggle(word: String) {
                if (!selected.add(word)) selected.remove(word)
            }

            val adapter = WordAdapter(selected, { editing }, editWord = { word ->
                if (isResumed && !saving && !editing && displayed == parent.state.value) {
                    parent.requireView().findViewById<SearchView>(R.id.blocked_words_search).clearFocus()
                    ReplacementDialog().show(parent, prediction, listOf(word), editWord = true)
                }
            }, render = { word ->
                parent.state.value.replacementsFor(prediction)[word]?.let {
                    getString(R.string.blocked_word_replacement_display,
                        it.text.blockedWordLabel(), word.blockedWordLabel())
                } ?: word.blockedWordLabel()
            }) { word ->
                if (canEdit()) {
                    toggle(word)
                    updateControls()
                }
            }

            fun refreshSelection() {
                adapter.notifyItemRangeChanged(0, adapter.itemCount)
                updateControls()
            }

            fun setEditing(enabled: Boolean) {
                editing = enabled
                add.isVisible = !enabled
                list.updatePadding(bottom = if (enabled) 0 else browsingPadding)
                selected.clear()
                refreshSelection()
            }

            add.setOnClickListener {
                if (isResumed && !saving && !editing) parent.showAddDialog(prediction)
            }
            edit.setOnClickListener {
                if (isResumed && !saving && !editing) setEditing(true)
            }
            all.setOnClickListener {
                if (!canEdit()) return@setOnClickListener
                selected.addAll(adapter.currentList)
                refreshSelection()
            }
            invert.setOnClickListener {
                if (!canEdit()) return@setOnClickListener
                adapter.currentList.forEach(::toggle)
                refreshSelection()
            }
            cancel.setOnClickListener {
                if (isResumed && !saving) setEditing(false)
            }
            replace.setOnClickListener {
                if (canEdit() && selected.isNotEmpty()) {
                    ReplacementDialog().show(parent, prediction, selected.toList())
                }
            }
            remove.setOnClickListener {
                if (!canEdit() || selected.isEmpty()) return@setOnClickListener
                val words = selected.toList()
                saving = true
                updateControls()
                viewLifecycleOwner.lifecycleScope.withLoadingDialog(requireContext(), R.string.saving) {
                    try {
                        val saved = parent.viewModel.fcitx.runOnReady {
                            unblockCandidates(parent.args.uniqueName, prediction, words)
                        }
                        if (saved) {
                            setEditing(false)
                            parent.reload(prediction)
                        } else {
                            requireContext().toast(R.string.save_failed)
                        }
                    } finally {
                        saving = false
                        updateControls()
                    }
                }
            }
            ViewCompat.setOnApplyWindowInsetsListener(view) { page, insets ->
                page.updatePadding(bottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom)
                insets
            }
            list.itemAnimator = null
            list.adapter = adapter
            // ViewPager keeps the other tab STARTED. Only search the selected list.
            viewLifecycleOwner.lifecycleScope.launch {
                viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    parent.pages.load(prediction)
                    parent.updateExportButton()
                    parent.state.collectLatest { words ->
                        val source = words.forType(prediction)
                        val previous = displayed
                        if (selected.isNotEmpty() && (previous?.query != words.query ||
                                previous.forType(prediction) != source)) {
                            selected.clear()
                            refreshSelection()
                        }
                        val matches = if (words.query.isEmpty()) source else withContext(Dispatchers.Default) {
                            source.filter {
                                ensureActive()
                                it.contains(words.query, ignoreCase = true)
                            }
                        }
                        adapter.submitList(matches) {
                            if (view !== this@WordListFragment.view || parent.state.value != words) return@submitList
                            displayed = words
                            if (previous != null && previous.replacementsFor(prediction) !== words.replacementsFor(prediction)) {
                                adapter.notifyItemRangeChanged(0, adapter.itemCount)
                            }
                            updateControls()
                            empty.isVisible = matches.isEmpty()
                            if (matches.isEmpty()) {
                                empty.setText(
                                    if (words.query.isEmpty()) R.string.no_blocked_words
                                    else R.string.blocked_words_no_matches
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    private class WordAdapter(
        private val selected: Set<String>,
        private val editing: () -> Boolean,
        private val editWord: (String) -> Unit,
        private val render: (String) -> String,
        private val toggle: (String) -> Unit
    ) : ListAdapter<String, WordAdapter.Holder>(object : DiffUtil.ItemCallback<String>() {
        override fun areItemsTheSame(oldItem: String, newItem: String) = oldItem == newItem
        override fun areContentsTheSame(oldItem: String, newItem: String) = oldItem == newItem
    }) {
        class Holder(view: View) : RecyclerView.ViewHolder(view) {
            val word: TextView = view.findViewById(R.id.blocked_word)
            val edit: MaterialButton? = view.findViewById(R.id.edit_blocked_word)
        }

        // Batch mode keeps the checkbox as the only action in a row.
        override fun getItemViewType(position: Int) =
            if (editing()) R.layout.blocked_word_item else R.layout.blocked_word_text

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val inflater = LayoutInflater.from(parent.context)
            return Holder(inflater.inflate(viewType, parent, false))
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val word = getItem(position)
            holder.word.text = render(word)
            holder.edit?.setOnClickListener {
                if (holder.bindingAdapterPosition != RecyclerView.NO_POSITION) editWord(word)
            }
            val checkbox = holder.word as? MaterialCheckBox ?: return
            checkbox.isChecked = word in selected
            checkbox.setOnClickListener {
                if (holder.bindingAdapterPosition != RecyclerView.NO_POSITION) toggle(word)
                checkbox.isChecked = word in selected
            }
        }
    }

    class AddWordDialog : DialogFragment() {
        // Keep the parsed file across rotation without putting its contents in a Bundle.
        class SelectedFile : ViewModel() {
            internal var entries: BlockedWordImport.Entries? = null
        }

        private val file by viewModels<SelectedFile>()
        private lateinit var binding: DialogAddBlockedWordBinding
        private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@registerForActivityResult
            val ctx = requireContext()
            val dialog = requireDialog() as AlertDialog
            val csvPairs = binding.blockedCsvPairs.isChecked
            setBusy(dialog, true)
            lifecycleScope.withLoadingDialog(ctx) {
                try {
                    file.entries = withContext(Dispatchers.IO) {
                        requireNotNull(ctx.contentResolver.openInputStream(uri)).use {
                            BlockedWordImport.read(it, csvPairs)
                        }
                    }
                    renderSource()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: BlockedWordLimits.TooLarge) {
                    showError(R.string.blocked_words_too_large)
                } catch (_: Exception) {
                    showError(R.string.blocked_import_error)
                } finally {
                    if (isAdded) setBusy(dialog, false)
                }
            }
        }

        private fun canAdd() = with(binding) {
            (blockRegular.isChecked || blockPrediction.isChecked) &&
                (file.entries != null || blockedWordText.text.hasBlockedWord())
        }

        private fun setBusy(dialog: AlertDialog, busy: Boolean) {
            binding.importBlockedWords.isEnabled = !busy
            binding.blockedCsvPairs.isEnabled = !busy
            binding.blockedWordText.isEnabled = !busy
            binding.blockRegular.isEnabled = !busy
            binding.blockPrediction.isEnabled = !busy
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = !busy && canAdd()
        }

        private fun renderSource() = with(binding) {
            val entries = file.entries
            blockedWordText.isVisible = entries == null
            blockedCsvPairs.isVisible = entries == null
            blockedFileSummary.isVisible = entries != null
            if (entries != null) {
                blockedFileSummary.text = if (entries.replacements.isEmpty()) {
                    getString(R.string.blocked_file_summary, entries.words.size)
                } else {
                    getString(R.string.blocked_file_rules_summary, entries.words.size, entries.replacements.size)
                }
            }
            importBlockedWords.setText(if (entries == null) R.string.import_from_file else R.string.clear)
            importBlockedWords.setIconResource(
                if (entries == null) R.drawable.ic_baseline_file_download_24 else R.drawable.ic_baseline_close_24
            )
            clearError()
        }

        private fun clearError() {
            binding.blockedWordText.error = null
            binding.blockedImportError.isVisible = false
        }

        private fun showError(message: Int) {
            binding.blockedImportError.setText(message)
            binding.blockedImportError.isVisible = true
        }

        override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
            binding = DialogAddBlockedWordBinding.inflate(layoutInflater)
            val input = binding.blockedWordText
            val prediction = requireArguments().getBoolean("prediction")
            binding.blockRegular.isChecked = !prediction
            binding.blockPrediction.isChecked = prediction
            input.setText(requireArguments().getString("word"))
            input.setSelection(input.length())
            val dialog = AlertDialog.Builder(requireContext())
                .setTitle(R.string.add_blocked_word)
                .setView(binding.root)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.add, null)
                .create()
            dialog.setOnShowListener {
                renderSource()
                val add = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                fun refreshAdd() {
                    clearError()
                    add.isEnabled = canAdd()
                }
                refreshAdd()
                input.doAfterTextChanged { refreshAdd() }
                binding.blockRegular.addOnCheckedStateChangedListener { _, _ -> refreshAdd() }
                binding.blockPrediction.addOnCheckedStateChangedListener { _, _ -> refreshAdd() }
                binding.importBlockedWords.setOnClickListener {
                    if (file.entries != null) {
                        file.entries = null
                        renderSource()
                        add.isEnabled = canAdd()
                    } else {
                        picker.launch(arrayOf("text/plain", "text/csv", "text/tab-separated-values"))
                    }
                }
                add.setOnClickListener { save(dialog) }
            }
            return dialog
        }

        private fun save(dialog: AlertDialog) {
            val page = requireParentFragment() as BlockedWordsFragment
            val regular = binding.blockRegular.isChecked
            val prediction = binding.blockPrediction.isChecked
            val imported = file.entries
            val text = binding.blockedWordText.text.toString()
            clearError()
            setBusy(dialog, true)
            page.viewLifecycleOwner.lifecycleScope.withLoadingDialog(requireContext(), R.string.saving) {
                try {
                    // The other tab may never have been visited, including after rotation.
                    if (regular) page.pages.load(false)
                    if (prediction) page.pages.load(true)
                    val existing = page.state.value
                    val words = try {
                        withContext(Dispatchers.Default) {
                            val entries = imported?.words ?: BlockedWordImport.parse(text)
                            entries.filter { word ->
                                val rule = imported?.replacements?.get(word)
                                fun needsUpdate(prediction: Boolean) = if (rule != null) {
                                    existing.replacementsFor(prediction)[word] != rule
                                } else {
                                    existing.forType(prediction).binarySearch(word) < 0
                                }
                                (regular && needsUpdate(false)) || (prediction && needsUpdate(true))
                            }.also {
                                val types = if (regular && prediction) 2 else 1
                                if (!BlockedWordLimits.valid(it, imported?.replacements.orEmpty(), types)) {
                                    throw BlockedWordLimits.TooLarge()
                                }
                            }
                        }
                    } catch (_: BlockedWordLimits.TooLarge) {
                        showError(R.string.blocked_words_too_large)
                        return@withLoadingDialog
                    } catch (_: IllegalArgumentException) {
                        showError(R.string.blocked_import_error)
                        return@withLoadingDialog
                    }
                    if (words.isEmpty()) {
                        if (imported == null && text.none { it == ',' || it == '\n' || it == '\r' }) {
                            binding.blockedWordText.error = getString(R.string.blocked_word_duplicate)
                        } else {
                            showError(R.string.blocked_words_duplicate)
                        }
                        return@withLoadingDialog
                    }
                    val saved = page.viewModel.fcitx.runOnReady {
                        addBlockedCandidates(page.args.uniqueName, regular, prediction, words,
                            imported?.replacements.orEmpty())
                    }
                    if (!saved) {
                        showError(R.string.save_failed)
                        return@withLoadingDialog
                    }
                    // Finish resetting the filter before the user can start a new search.
                    if (regular) page.reload(false)
                    if (prediction) page.reload(true)
                    val view = page.requireView()
                    view.findViewById<SearchView>(R.id.blocked_words_search).setQuery("", false)
                    if (!regular || !prediction) {
                        view.findViewById<ViewPager2>(R.id.blocked_words_pager).currentItem =
                            if (prediction) TAB_PREDICTION else TAB_REGULAR
                    }
                    if (isAdded) dismiss()
                } finally {
                    if (isAdded) setBusy(dialog, false)
                }
            }
        }
    }

    private companion object {
        const val TAB_REGULAR = 0
        const val TAB_PREDICTION = 1
    }
}
