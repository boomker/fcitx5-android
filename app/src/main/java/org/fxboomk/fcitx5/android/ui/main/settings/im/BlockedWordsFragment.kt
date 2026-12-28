/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.ui.main.settings.im

import android.app.Dialog
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.RadioButton
import android.widget.TextView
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
import androidx.lifecycle.Lifecycle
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.ui.common.withLoadingDialog
import org.fxboomk.fcitx5.android.ui.main.MainViewModel
import org.fxboomk.fcitx5.android.ui.main.settings.SettingsRoute
import org.fxboomk.fcitx5.android.utils.lazyRoute
import org.fxboomk.fcitx5.android.utils.toast

class BlockedWordsFragment : Fragment(R.layout.blocked_words_controls) {
    private val viewModel: MainViewModel by activityViewModels()
    private val args by lazyRoute<SettingsRoute.BlockedWords>()
    private val state = MutableStateFlow(Words())
    private var mediator: TabLayoutMediator? = null

    private data class Words(
        val regular: List<String> = emptyList(),
        val predictions: List<String> = emptyList(),
        val query: String = ""
    ) {
        fun forType(prediction: Boolean) = if (prediction) predictions else regular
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
        viewLifecycleOwner.lifecycleScope.withLoadingDialog(requireContext()) { reload() }
    }

    override fun onDestroyView() {
        mediator?.detach()
        mediator = null
        requireView().findViewById<ViewPager2>(R.id.blocked_words_pager).adapter = null
        super.onDestroyView()
    }

    private suspend fun reload() {
        val scheme = args.uniqueName
        val (regular, predictions) = viewModel.fcitx.runOnReady {
            getBlockedCandidates(scheme, prediction = false) to
                getBlockedCandidates(scheme, prediction = true)
        }
        state.value = Words(regular, predictions, state.value.query)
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
                if (count > 0) remove.text = getString(R.string.remove_selected_blocked_words, count)
            }

            fun toggle(word: String) {
                if (!selected.add(word)) selected.remove(word)
            }

            val adapter = WordAdapter(selected, { editing }) { word ->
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
                            parent.reload()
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
                            if (parent.state.value != words) return@submitList
                            displayed = words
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
        private val toggle: (String) -> Unit
    ) : ListAdapter<String, WordAdapter.Holder>(object : DiffUtil.ItemCallback<String>() {
        override fun areItemsTheSame(oldItem: String, newItem: String) = oldItem == newItem
        override fun areContentsTheSame(oldItem: String, newItem: String) = oldItem == newItem
    }) {
        class Holder(val word: TextView) : RecyclerView.ViewHolder(word)

        // Browsing rows are plain text, including for accessibility services.
        override fun getItemViewType(position: Int) =
            if (editing()) R.layout.blocked_word_item else R.layout.blocked_word_text

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val inflater = LayoutInflater.from(parent.context)
            return Holder(inflater.inflate(viewType, parent, false) as TextView)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val word = getItem(position)
            holder.word.text = word
            val checkbox = holder.word as? MaterialCheckBox ?: return
            checkbox.isChecked = word in selected
            checkbox.setOnClickListener {
                if (holder.bindingAdapterPosition != RecyclerView.NO_POSITION) toggle(word)
                checkbox.isChecked = word in selected
            }
        }
    }

    class AddWordDialog : DialogFragment() {
        override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
            val page = requireParentFragment() as BlockedWordsFragment
            val content = layoutInflater.inflate(R.layout.dialog_add_blocked_word, null)
            val input = content.findViewById<EditText>(R.id.blocked_word_text)
            val prediction = content.findViewById<RadioButton>(R.id.block_prediction)
            if (requireArguments().getBoolean("prediction")) prediction.isChecked = true
            input.setText(requireArguments().getString("word"))
            input.setSelection(input.length())
            val dialog = AlertDialog.Builder(requireContext())
                .setTitle(R.string.add_blocked_word)
                .setView(content)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.add, null)
                .create()
            dialog.setOnShowListener {
                val add = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                add.isEnabled = input.text.isNotBlank()
                input.doAfterTextChanged {
                    input.error = null
                    add.isEnabled = !it.isNullOrBlank()
                }
                prediction.setOnCheckedChangeListener { _, _ -> input.error = null }
                add.setOnClickListener {
                    val word = input.text.toString().trim()
                    val isPrediction = prediction.isChecked
                    val words = page.state.value.forType(isPrediction)
                    if (word in words) {
                        input.error = getString(R.string.blocked_word_duplicate)
                        return@setOnClickListener
                    }
                    add.isEnabled = false
                    page.viewLifecycleOwner.lifecycleScope.withLoadingDialog(requireContext(), R.string.saving) {
                        val saved = page.viewModel.fcitx.runOnReady {
                            addBlockedCandidate(page.args.uniqueName, isPrediction, word)
                        }
                        if (saved) {
                            if (isAdded) dismiss()
                            page.reload()
                            val view = page.requireView()
                            view.findViewById<SearchView>(R.id.blocked_words_search).setQuery("", false)
                            view.findViewById<ViewPager2>(R.id.blocked_words_pager).currentItem =
                                if (isPrediction) TAB_PREDICTION else TAB_REGULAR
                        } else if (isAdded) {
                            input.error = getString(R.string.save_failed)
                            add.isEnabled = true
                        }
                    }
                }
            }
            return dialog
        }
    }

    private companion object {
        const val TAB_REGULAR = 0
        const val TAB_PREDICTION = 1
    }
}
