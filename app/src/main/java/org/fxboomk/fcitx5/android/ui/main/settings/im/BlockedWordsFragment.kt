/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.ui.main.settings.im

import android.app.Dialog
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.RadioButton
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SearchView
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.tabs.TabLayout
import com.google.android.material.tabs.TabLayoutMediator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.ui.common.PaddingPreferenceFragment
import org.fxboomk.fcitx5.android.ui.common.withLoadingDialog
import org.fxboomk.fcitx5.android.ui.main.MainViewModel
import org.fxboomk.fcitx5.android.ui.main.settings.SettingsRoute
import org.fxboomk.fcitx5.android.utils.lazyRoute
import org.fxboomk.fcitx5.android.utils.setup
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
        view.findViewById<View>(R.id.add_blocked_word).setOnClickListener {
            search.clearFocus()
            AddWordDialog().apply {
                arguments = Bundle().apply {
                    putString("word", state.value.query)
                    putBoolean("prediction", pager.currentItem == TAB_PREDICTION)
                }
            }.show(childFragmentManager, "addWord")
        }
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

    private fun unblock(row: Preference, prediction: Boolean, word: String) {
        row.isEnabled = false
        viewLifecycleOwner.lifecycleScope.withLoadingDialog(requireContext(), R.string.saving) {
            val saved = viewModel.fcitx.runOnReady {
                unblockCandidate(args.uniqueName, prediction, word)
            }
            if (saved) reload() else {
                row.isEnabled = true
                row.context.toast(R.string.save_failed)
            }
        }
    }

    class WordListFragment : PaddingPreferenceFragment() {
        val prediction get() = requireArguments().getBoolean("prediction")

        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            preferenceScreen = preferenceManager.createPreferenceScreen(requireContext())
        }

        override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
            super.onViewCreated(view, savedInstanceState)
            // Do not leave stale, clickable copies of rows around during search.
            listView.itemAnimator = null
            val parent = requireParentFragment() as BlockedWordsFragment
            viewLifecycleOwner.lifecycleScope.launch {
                parent.state.collect { words ->
                    render(parent, words.forType(prediction), words.query)
                }
            }
        }

        private fun render(parent: BlockedWordsFragment, words: List<String>, query: String) {
            preferenceScreen.removeAll()
            for (word in words) {
                if (!word.contains(query, ignoreCase = true)) continue
                val row = object : Preference(requireContext()) {
                    override fun onBindViewHolder(holder: PreferenceViewHolder) {
                        super.onBindViewHolder(holder)
                        holder.findViewById(R.id.unblock_candidate).setOnClickListener {
                            holder.itemView.performClick()
                        }
                    }
                }
                row.widgetLayoutResource = R.layout.preference_unblock_candidate
                row.setup(word) { parent.unblock(row, prediction, word) }
                preferenceScreen.addPreference(row)
            }
            if (preferenceScreen.preferenceCount == 0) {
                preferenceScreen.addPreference(Preference(requireContext()).apply {
                    val message = if (query.isEmpty()) R.string.no_blocked_words
                        else R.string.blocked_words_no_matches
                    setup(context.getString(message))
                    isSelectable = false
                })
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
