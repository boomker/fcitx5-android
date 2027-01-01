/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.ui.main.settings

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SearchView
import androidx.core.content.FileProvider
import androidx.core.graphics.ColorUtils
import androidx.core.view.allViews
import androidx.fragment.app.DialogFragment
import androidx.navigation.fragment.NavHostFragment
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import androidx.test.platform.app.InstrumentationRegistry
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.button.MaterialButton
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.tabs.TabLayout
import java.io.File
import java.util.concurrent.FutureTask
import kotlinx.coroutines.runBlocking
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.core.BlockedWordReplacement
import org.fxboomk.fcitx5.android.daemon.FcitxDaemon
import org.fxboomk.fcitx5.android.data.pinyin.CustomShuangpinSchemeStore
import org.fxboomk.fcitx5.android.ui.main.MainActivity
import org.fxboomk.fcitx5.android.ui.main.settings.im.BlockedWordsFragment
import org.fxboomk.fcitx5.android.ui.main.settings.im.CustomShuangpinFragment
import org.fxboomk.fcitx5.android.ui.main.settings.im.CustomShuangpinPreferencesFragment
import org.fxboomk.fcitx5.android.ui.main.settings.im.InputMethodConfigFragment
import org.fxboomk.fcitx5.android.utils.navigateWithAnim
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BlockedWordsSettingsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun batchRemovalUsesOnlyCheckedWordsInTheCurrentSchemeAndTab() = runBlocking {
        val context = instrumentation.targetContext.createDeviceProtectedStorageContext()
        val root = context.getExternalFilesDir(null) ?: context.filesDir
        val file = File(root, "config/conf/blocked-candidates.conf")
        val original = file.takeIf { it.exists() }?.readBytes()
        val custom = CustomShuangpinSchemeStore.currentUniqueName()
        val connection = FcitxDaemon.connect(javaClass.name)
        var activity: MainActivity? = null
        try {
            connection.runOnReady {
                file.parentFile!!.mkdirs()
                file.writeText("""
                    [Candidate:pinyin]
                    0=好
                    1=你好
                    [Prediction:pinyin]
                    0=好
                    [Candidate:shuangpin-xiaohe]
                    0=好
                    [Prediction:$custom]
                    0=自定义
                """.trimIndent())
                file.appendText("\n[Prediction:shuangpin-xiaohe]\n" +
                    (1..1000).joinToString("\n") { "$it=测试$it" })
                reloadConfig()
                assertEquals(listOf("你好", "好"), getBlockedCandidates("pinyin", false))
                val results = SettingsSearchIndex.fcitxItems(context, this)
                    .filter { it.route is SettingsRoute.BlockedWords }
                val schemes = enabledIme().map { it.uniqueName }.filterNot { it == "rime" }.toMutableList()
                if ("pinyin" !in schemes && addons().any {
                        it.uniqueName == "pinyin" && it.enabled && it.isConfigurable
                    }) {
                    schemes.add("pinyin")
                }
                assertTrue(schemes.isNotEmpty())
                assertEquals(schemes.map { SettingsRoute.BlockedWords(it) }, results.map { it.route })
                assertTrue(results.all { it.matches(context.getString(R.string.unblock_candidate)) })
            }
            val host = instrumentation.startActivitySync(
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ) as MainActivity
            activity = host
            val nav = onMain {
                host.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
            }
            fun current() = nav.childFragmentManager.primaryNavigationFragment
            fun listPage(index: Int) = (current() as? BlockedWordsFragment)
                ?.childFragmentManager?.fragments
                ?.filterIsInstance<BlockedWordsFragment.WordListFragment>()
                ?.singleOrNull { it.prediction == (index == 1) && it.view != null }

            fun list(index: Int) = listPage(index)?.view?.findViewById<RecyclerView>(R.id.blocked_words_list)
            fun titles(index: Int): List<String> {
                val view = listPage(index)?.view ?: return emptyList()
                val empty = view.findViewById<TextView>(R.id.blocked_words_empty)
                if (empty.visibility == View.VISIBLE) return listOf(empty.text.toString())
                return (list(index)?.adapter as? ListAdapter<*, *>)?.currentList.orEmpty().map { it.toString() }
            }

            fun tabs() = requireNotNull(current()).requireView().findViewById<TabLayout>(R.id.blocked_words_tabs)
            fun selected(index: Int): Boolean {
                val pager = requireNotNull(current()).requireView().findViewById<ViewPager2>(R.id.blocked_words_pager)
                return tabs().selectedTabPosition == index && pager.currentItem == index &&
                    pager.scrollState == ViewPager2.SCROLL_STATE_IDLE && listPage(index)?.isResumed == true
            }

            fun select(index: Int) {
                onMain { requireNotNull(tabs().getTabAt(index)).select() }
                await { selected(index) }
            }

            fun checkButton(button: MaterialButton, label: String) {
                assertTrue(button.isShown && button.isEnabled && button.isClickable)
                assertEquals(label, button.text.toString())
                assertTrue(button.icon != null)
                val background = requireNotNull(button.backgroundTintList).defaultColor
                val contrast = ColorUtils.calculateContrast(button.currentTextColor, background)
                assertTrue("Low contrast for ${button.text}: $contrast", contrast >= 4.5)
            }

            fun open(scheme: String) {
                if (scheme == custom) {
                    onMain { nav.navController.navigateWithAnim(SettingsRoute.CustomShuangpin) }
                    await {
                        val pager = current()?.view?.findViewById<ViewPager2>(R.id.custom_shuangpin_pager)
                            ?: return@await false
                        pager.setCurrentItem(CustomShuangpinFragment.TAB_PREFERENCES, false)
                        true
                    }
                } else {
                    onMain { nav.navController.navigateWithAnim(SettingsRoute.InputMethodConfig(scheme, scheme)) }
                }
                val lexicon = host.getString(R.string.pinyin_config_section_lexicon)
                val label = host.getString(R.string.manage_blocked_words)
                await {
                    val page = if (scheme == custom) {
                        current()?.childFragmentManager?.fragments
                            ?.filterIsInstance<CustomShuangpinPreferencesFragment>()?.firstOrNull()
                    } else current() as? InputMethodConfigFragment
                    val screen = page?.preferenceScreen ?: return@await false
                    val rows = (0 until screen.preferenceCount).map(screen::getPreference)
                    val section = rows.singleOrNull { it.title == lexicon } ?: return@await false
                    assertTrue(rows.none { it.title == label })
                    section.performClick()
                    true
                }
                await {
                    val page = current() as? ConfigSectionFragment ?: return@await false
                    val screen = page.preferenceScreen ?: return@await false
                    if (!page.isResumed) return@await false
                    assertEquals(lexicon, page.getPageTitle())
                    val rows = (0 until screen.preferenceCount).map(screen::getPreference)
                    val customPhrase = rows.single { it.key == "CustomPhrase" }
                    val blocked = rows.single { it.title == label }
                    assertEquals(rows.indexOf(customPhrase) + 1, rows.indexOf(blocked))
                    blocked.performClick()
                    true
                }
                await {
                    current() is BlockedWordsFragment && current()?.isResumed == true &&
                        titles(0).isNotEmpty() && selected(0)
                }
            }
            open("pinyin")
            await { titles(0).size == 2 }
            onMain {
                assertEquals(2, tabs().tabCount)
                assertEquals(listOf("你好", "好"), titles(0))
                assertTrue(titles(1).isEmpty())
                assertEquals(host.getString(R.string.blocked_regular_candidates), tabs().getTabAt(0)?.text)
                assertEquals(host.getString(R.string.blocked_predictions), tabs().getTabAt(1)?.text)
            }
            val search = onMain {
                requireNotNull(current()).requireView().findViewById<SearchView>(R.id.blocked_words_search)
            }
            select(1)
            await { titles(1) == listOf("好") }
            select(0)
            onMain { search.setQuery("你", false) }
            await { titles(0) == listOf("你好") }
            // The hidden tab must not rebuild its list on each keystroke.
            onMain { assertEquals(listOf("好"), titles(1)) }
            select(1)
            await { titles(1) == listOf(host.getString(R.string.blocked_words_no_matches)) }
            onMain {
                assertEquals("你", search.query.toString())
                search.setQuery("", false)
            }
            await { titles(1) == listOf("好") }
            select(0)
            await { titles(0).size == 2 && titles(1) == listOf("好") }
            instrumentation.waitForIdleSync()
            fun selectAll(index: Int) = requireNotNull(listPage(index)).requireView()
                .findViewById<MaterialButton>(R.id.select_all_blocked_words)
            fun invert(index: Int) = requireNotNull(listPage(index)).requireView()
                .findViewById<MaterialButton>(R.id.invert_blocked_words)
            fun cancel(index: Int) = requireNotNull(listPage(index)).requireView()
                .findViewById<MaterialButton>(R.id.cancel_blocked_words)
            fun remove(index: Int) = requireNotNull(listPage(index)).requireView()
                .findViewById<MaterialButton>(R.id.remove_selected_blocked_words)
            fun replace(index: Int) = requireNotNull(listPage(index)).requireView()
                .findViewById<MaterialButton>(R.id.replace_selected_blocked_words)
            fun editButton(index: Int) = requireNotNull(listPage(index)).requireView()
                .findViewById<MaterialButton>(R.id.edit_blocked_words)
            fun exportButton() = requireNotNull(current()).requireView()
                .findViewById<MaterialButton>(R.id.export_blocked_words)
            fun addButton(index: Int) = requireNotNull(listPage(index)).requireView()
                .findViewById<FloatingActionButton>(R.id.add_blocked_word)
            fun checkBrowsing(index: Int) {
                await {
                    val recycler = list(index) ?: return@await false
                    if (recycler.hasPendingAdapterUpdates() || recycler.childCount == 0) return@await false
                    val fab = addButton(index)
                    if (!fab.isLaidOut || fab.isLayoutRequested) return@await false
                    assertTrue(fab.isShown && fab.isEnabled && fab.isClickable && fab.drawable != null)
                    assertEquals(host.getString(R.string.add_blocked_word), fab.contentDescription.toString())
                    assertEquals(fab.width, fab.height)
                    assertTrue(fab.left > recycler.width / 2 && fab.top > recycler.height / 2)
                    assertTrue(fab.right < recycler.width && fab.bottom < recycler.height)
                    assertTrue(recycler.height - recycler.paddingBottom <= fab.top)
                    val contrast = ColorUtils.calculateContrast(
                        requireNotNull(fab.imageTintList).defaultColor,
                        requireNotNull(fab.backgroundTintList).defaultColor
                    )
                    assertTrue("Low contrast for add icon: $contrast", contrast >= 4.5)
                    assertTrue(exportButton().isShown && exportButton().isEnabled && exportButton().icon != null)
                    val edit = editButton(index)
                    assertTrue(edit.isShown && edit.isEnabled)
                    assertEquals(host.getString(R.string.edit), edit.text.toString())
                    val actions = listOf(edit, selectAll(index), invert(index), cancel(index))
                    assertEquals(listOf(R.string.edit, R.string.tokenized_clipboard_select_all,
                        R.string.tokenized_clipboard_invert_selection, R.string.cancel).map { host.getString(it) },
                        actions.map { it.text.toString() })
                    assertTrue(actions.all { it.isShown && it.width > 0 && it.icon != null })
                    assertTrue(actions.drop(1).none { it.isEnabled })
                    assertTrue(actions.zipWithNext().all { (left, right) ->
                        left.right <= right.left && left.top < right.bottom && right.top < left.bottom
                    })
                    assertTrue(!remove(index).isShown)
                    assertTrue(!replace(index).isShown)
                    val searchBar = requireNotNull(current()).requireView()
                        .findViewById<SearchView>(R.id.blocked_words_search)
                    val searchPosition = IntArray(2).also(searchBar::getLocationOnScreen)
                    val editPosition = IntArray(2).also(edit::getLocationOnScreen)
                    val listPosition = IntArray(2).also(recycler::getLocationOnScreen)
                    assertTrue(searchPosition[1] + searchBar.height <= editPosition[1])
                    assertTrue(editPosition[1] + edit.height <= listPosition[1])
                    for (i in 0 until recycler.childCount) {
                        val item = recycler.getChildAt(i)
                        val row = item.findViewById<View>(R.id.blocked_word)
                        assertTrue(row is TextView && row !is MaterialCheckBox && !row.isClickable)
                        val button = item.allViews.filterIsInstance<MaterialButton>().single()
                        assertEquals(R.id.edit_blocked_word, button.id)
                        assertTrue(button.text.isEmpty() && button.icon != null)
                        assertEquals(host.getString(R.string.edit_blocked_word), button.contentDescription.toString())
                        val minTarget = (48 * button.resources.displayMetrics.density + 0.5f).toInt()
                        assertTrue(button.width >= minTarget && button.height >= minTarget)
                        assertEquals(0, button.iconPadding)
                        assertEquals(requireNotNull(edit.iconTint).defaultColor, requireNotNull(button.iconTint).defaultColor)
                        assertTrue(button.isShown && button.isEnabled && button.isClickable && button.left >= row.right)
                    }
                    true
                }
            }
            fun editWord(index: Int, word: String): AlertDialog {
                checkBrowsing(index)
                return onMain {
                    val row = requireNotNull(list(index)?.findViewHolderForAdapterPosition(titles(index).indexOf(word)))
                    assertTrue(row.itemView.allViews.filterIsInstance<MaterialButton>().single().performClick())
                    val manager = requireNotNull(current()).childFragmentManager
                    manager.executePendingTransactions()
                    manager.fragments.filterIsInstance<DialogFragment>().single().requireDialog() as AlertDialog
                }
            }
            fun AlertDialog.originalWord() = requireNotNull(findViewById<EditText>(R.id.blocked_word_original))
            fun AlertDialog.replacement() = requireNotNull(findViewById<EditText>(R.id.blocked_word_replacement_input))
            fun AlertDialog.phrases() = requireNotNull(findViewById<MaterialCheckBox>(R.id.blocked_word_replacement_in_phrases))
            onMain { search.setQuery("你好", false) }
            await { titles(0) == listOf("你好") }
            val single = editWord(0, "你好")
            onMain {
                assertEquals("你好", single.originalWord().text.toString())
                single.originalWord().setText("好")
                single.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            }
            await { single.isShowing && single.originalWord().error != null }
            onMain {
                single.originalWord().setText("你好啊")
                single.replacement().setText("替换")
                val phrases = single.phrases()
                assertTrue(phrases.isEnabled && !phrases.isChecked)
                phrases.performClick()
                assertTrue(phrases.isChecked)
                assertTrue(single.getButton(AlertDialog.BUTTON_POSITIVE).performClick())
            }
            await { !single.isShowing && titles(0) == listOf("你好啊") }
            val restoreWord = editWord(0, "你好啊")
            onMain {
                assertEquals("你好", search.query.toString())
                val originalLabel = requireNotNull(restoreWord.findViewById<TextView>(R.id.blocked_word_original_label))
                val replacementLabel = requireNotNull(restoreWord.findViewById<TextView>(R.id.blocked_word_replacement_label))
                assertTrue(originalLabel.isShown && replacementLabel.isShown)
                assertEquals(host.getString(R.string.blocked_word_original), originalLabel.text.toString())
                assertEquals(host.getString(R.string.blocked_word_replacement_hint), replacementLabel.text.toString())
                assertEquals(restoreWord.originalWord().id, originalLabel.labelFor)
                assertEquals(restoreWord.replacement().id, replacementLabel.labelFor)
                assertTrue(restoreWord.originalWord().hint.isNullOrEmpty() && restoreWord.replacement().hint.isNullOrEmpty())
                assertEquals("你好啊", restoreWord.originalWord().text.toString())
                assertEquals("替换", restoreWord.replacement().text.toString())
                assertTrue(restoreWord.phrases().isChecked)
                val help = requireNotNull(restoreWord.findViewById<TextView>(R.id.blocked_word_separator_help))
                restoreWord.originalWord().text.clear()
                assertTrue(originalLabel.isShown && help.isShown)
                assertEquals(host.getString(R.string.blocked_word_hint), help.text.toString())
                restoreWord.originalWord().setText("你好")
                assertTrue(!help.isShown)
                restoreWord.replacement().setText("")
                assertTrue(!restoreWord.phrases().isEnabled)
                assertTrue(restoreWord.getButton(AlertDialog.BUTTON_POSITIVE).performClick())
            }
            await { !restoreWord.isShowing && titles(0) == listOf("你好") }
            onMain { search.setQuery("", false) }
            await { titles(0) == listOf("你好", "好") }
            select(1)
            await { titles(1) == listOf("好") }
            val predictionEdit = editWord(1, "好")
            onMain {
                assertEquals("好", predictionEdit.originalWord().text.toString())
                predictionEdit.replacement().setText("预测")
                assertTrue(predictionEdit.getButton(AlertDialog.BUTTON_POSITIVE).performClick())
            }
            await {
                !predictionEdit.isShowing && list(1)?.findViewHolderForAdapterPosition(0)?.itemView
                    ?.findViewById<TextView>(R.id.blocked_word)?.text?.toString() ==
                    host.getString(R.string.blocked_word_replacement_display, "预测", "好")
            }
            connection.runOnReady {
                assertTrue(getBlockedWordReplacements("pinyin", false).isEmpty())
                assertEquals(mapOf("好" to BlockedWordReplacement("预测", false)),
                    getBlockedWordReplacements("pinyin", true))
                assertTrue(getBlockedWordReplacements("shuangpin-xiaohe", false).isEmpty())
            }
            val clearPrediction = editWord(1, "好")
            onMain {
                assertEquals("预测", clearPrediction.replacement().text.toString())
                clearPrediction.replacement().setText("")
                assertTrue(clearPrediction.getButton(AlertDialog.BUTTON_POSITIVE).performClick())
            }
            await { !clearPrediction.isShowing }
            connection.runOnReady { assertTrue(getBlockedWordReplacements("pinyin", true).isEmpty()) }
            select(0)
            fun startEditing(index: Int) {
                checkBrowsing(index)
                onMain {
                    val edit = editButton(index)
                    assertTrue(edit.performClick())
                    assertTrue(!edit.isEnabled)
                    assertTrue(!addButton(index).isShown)
                    assertTrue(selectAll(index).isEnabled && invert(index).isEnabled && cancel(index).isEnabled)
                    assertTrue(!remove(index).isShown)
                    assertTrue(!replace(index).isShown)
                }
            }
            fun checkSelection(index: Int, count: Int) {
                val button = remove(index)
                val replaceButton = replace(index)
                if (count == 0) {
                    assertTrue(!button.isShown)
                    assertTrue(!replaceButton.isShown)
                    assertEquals(cancel(index).isEnabled, selectAll(index).isEnabled)
                } else {
                    checkButton(button, host.getString(R.string.remove_selected_blocked_words, count))
                    checkButton(replaceButton, host.getString(R.string.replace_selected_blocked_words, count))
                    assertEquals(count < titles(index).size, selectAll(index).isEnabled)
                    assertTrue(invert(index).isEnabled && cancel(index).isEnabled)
                }
            }
            fun toggle(index: Int, word: String, checked: Boolean, label: String = word) {
                await {
                    if (!selected(index)) return@await false
                    val recycler = list(index) ?: return@await false
                    if (recycler.hasPendingAdapterUpdates()) return@await false
                    val position = titles(index).indexOf(word)
                    if (position < 0) return@await false
                    val row = recycler.findViewHolderForAdapterPosition(position)?.itemView
                        as? MaterialCheckBox ?: return@await false
                    assertEquals(label, row.text.toString())
                    assertTrue(row.isShown && row.performClick())
                    assertEquals(checked, row.isChecked)
                    true
                }
            }
            fun replacementDialog(): AlertDialog = onMain {
                val page = current() as BlockedWordsFragment
                assertTrue(replace(0).isEnabled && replace(0).performClick())
                page.childFragmentManager.executePendingTransactions()
                (page.childFragmentManager.findFragmentByTag("replacement") as BlockedWordsFragment.ReplacementDialog)
                    .requireDialog() as AlertDialog
            }
            fun rowText(position: Int) =
                list(0)?.findViewHolderForAdapterPosition(position)?.itemView
                    ?.findViewById<TextView>(R.id.blocked_word)?.text?.toString()
            startEditing(0)
            toggle(0, "好", true)
            val createRule = replacementDialog()
            onMain {
                val input = requireNotNull(createRule.findViewById<EditText>(R.id.blocked_word_replacement_input))
                val phrases = requireNotNull(createRule.findViewById<MaterialCheckBox>(
                    R.id.blocked_word_replacement_in_phrases
                ))
                assertTrue(createRule.findViewById<View>(R.id.blocked_word_original_label)?.isShown == false)
                assertTrue(createRule.findViewById<View>(R.id.blocked_word_replacement_label)?.isShown == false)
                assertEquals(View.NO_ID, createRule.findViewById<View>(R.id.blocked_word_replacement_label)?.labelFor)
                assertEquals(host.getString(R.string.blocked_word_replacement_hint), input.hint.toString())
                assertTrue(createRule.findViewById<View>(R.id.blocked_word_separator_help)?.isShown == false)
                val save = createRule.getButton(AlertDialog.BUTTON_POSITIVE)
                assertTrue(input.text.isEmpty() && !phrases.isChecked && !phrases.isEnabled && !save.isEnabled)
                input.setText("X")
                assertTrue(phrases.isEnabled && save.isEnabled)
                phrases.performClick()
                assertTrue(phrases.isChecked)
                assertTrue(save.performClick())
            }
            val display = host.getString(R.string.blocked_word_replacement_display, "X", "好")
            await { !createRule.isShowing && rowText(1) == display && rowText(0) == "你好" }
            onMain { assertTrue(selectAll(0).performClick()) }
            val mixed = replacementDialog()
            onMain {
                assertTrue(!mixed.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled)
                assertTrue(requireNotNull(mixed.findViewById<EditText>(R.id.blocked_word_replacement_input))
                    .text.isEmpty())
                mixed.cancel()
            }
            toggle(0, "你好", false)
            val reopenRule = replacementDialog()
            onMain {
                assertEquals("X", reopenRule.findViewById<EditText>(R.id.blocked_word_replacement_input)
                    ?.text.toString())
                assertTrue(requireNotNull(reopenRule.findViewById<MaterialCheckBox>(
                    R.id.blocked_word_replacement_in_phrases
                )).isChecked)
                assertTrue(reopenRule.getButton(AlertDialog.BUTTON_NEUTRAL).performClick())
            }
            await { !reopenRule.isShowing && rowText(1) == "好" }
            onMain { assertTrue(cancel(0).performClick()) }
            startEditing(0)
            toggle(0, "好", true)
            onMain {
                checkSelection(0, 1)
                assertTrue(cancel(0).performClick())
                assertEquals(listOf("你好", "好"), titles(0))
            }
            startEditing(0)
            onMain {
                checkSelection(0, 0)
                search.setQuery("不存在", false)
            }
            await { titles(0) == listOf(host.getString(R.string.blocked_words_no_matches)) }
            onMain {
                assertTrue(!selectAll(0).isEnabled && !invert(0).isEnabled)
                assertTrue(cancel(0).isShown && cancel(0).isEnabled && cancel(0).performClick())
                search.setQuery("", false)
            }
            await { titles(0).size == 2 }
            startEditing(0)
            toggle(0, "好", true)
            onMain {
                checkSelection(0, 1)
                assertEquals(listOf("你好", "好"), titles(0))
            }
            select(1)
            checkBrowsing(1)
            onMain { checkSelection(1, 0) }
            select(0)
            onMain {
                checkSelection(0, 1)
                assertTrue(selectAll(0).performClick())
                checkSelection(0, 2)
                assertTrue(invert(0).performClick())
                checkSelection(0, 0)
            }
            toggle(0, "好", true)
            onMain { assertTrue(remove(0).performClick()) }
            await { titles(0) == listOf("你好") && titles(1) == listOf("好") }
            onMain { checkSelection(0, 0) }
            checkBrowsing(0)
            select(1)
            startEditing(1)
            toggle(1, "好", true)
            onMain { assertTrue(remove(1).performClick()) }
            await { titles(1) == listOf(host.getString(R.string.no_blocked_words)) }
            onMain {
                assertTrue(!editButton(1).isShown && !selectAll(1).isShown && !remove(1).isShown)
                assertTrue(!exportButton().isEnabled)
            }
            fun addDialog(query: String): AlertDialog = onMain {
                search.setQuery(query, false)
                val page = current() as BlockedWordsFragment
                val button = addButton(tabs().selectedTabPosition)
                assertTrue(button.isShown && button.isEnabled && button.isClickable)
                assertTrue(button.performClick())
                page.childFragmentManager.executePendingTransactions()
                (page.childFragmentManager.findFragmentByTag("addWord") as BlockedWordsFragment.AddWordDialog)
                    .requireDialog() as AlertDialog
            }
            val predictionDialog = addDialog("")
            onMain {
                assertTrue(requireNotNull(predictionDialog.findViewById<MaterialCheckBox>(R.id.block_prediction)).isChecked)
                assertTrue(!requireNotNull(predictionDialog.findViewById<MaterialCheckBox>(R.id.block_regular)).isChecked)
                predictionDialog.cancel()
            }
            select(0)
            val dialog = addDialog("你好")
            onMain {
                val input = requireNotNull(dialog.findViewById<EditText>(R.id.blocked_word_text))
                val add = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                assertEquals("你好", input.text.toString())
                assertTrue(requireNotNull(dialog.findViewById<MaterialCheckBox>(R.id.block_regular)).isChecked)
                add.performClick()
            }
            await {
                dialog.findViewById<EditText>(R.id.blocked_word_text)?.error?.toString() ==
                    host.getString(R.string.blocked_word_duplicate)
            }
            onMain {
                val input = requireNotNull(dialog.findViewById<EditText>(R.id.blocked_word_text))
                val add = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                input.setText("   ")
                assertTrue(!add.isEnabled)
                input.setText(" 你好 ")
                requireNotNull(dialog.findViewById<MaterialCheckBox>(R.id.block_regular)).performClick()
                assertTrue(!add.isEnabled)
                requireNotNull(dialog.findViewById<MaterialCheckBox>(R.id.block_prediction)).performClick()
                assertTrue(add.isEnabled)
                assertTrue(add.performClick())
            }
            await { !dialog.isShowing && titles(1) == listOf("你好") && search.query.isEmpty() }
            await { selected(1) }
            select(0)
            val regularDialog = addDialog("测试AbC")
            onMain { regularDialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick() }
            await { !regularDialog.isShowing && titles(0) == listOf("你好", "测试AbC") }
            onMain { search.setQuery("abc", false) }
            await { titles(0) == listOf("测试AbC") }
            val multiple = addDialog("")
            onMain {
                val input = requireNotNull(multiple.findViewById<EditText>(R.id.blocked_word_text))
                val add = multiple.getButton(AlertDialog.BUTTON_POSITIVE)
                input.setText(", ,\n,")
                assertTrue(!add.isEnabled)
                input.setText(" 你好, 批量一, ,批量二, 批量一,")
                assertTrue(add.performClick())
            }
            val initialWords = listOf("你好", "测试AbC", "批量一", "批量二").sorted()
            await { !multiple.isShowing && titles(0) == initialWords }
            select(1)
            val both = addDialog("批量一,同时添加,你好")
            onMain {
                requireNotNull(both.findViewById<MaterialCheckBox>(R.id.block_regular)).performClick()
                assertTrue(requireNotNull(both.findViewById<MaterialCheckBox>(R.id.block_prediction)).isChecked)
                assertTrue(both.getButton(AlertDialog.BUTTON_POSITIVE).performClick())
            }
            val predicted = listOf("你好", "批量一", "同时添加").sorted()
            await { !both.isShowing && selected(1) && titles(1) == predicted }
            select(0)
            val manualWords = (initialWords + "同时添加").sorted()
            await { titles(0) == manualWords }
            val regularWords = (manualWords + listOf("导入一", "导入二")).sorted()
            val predictedWords = (predicted + listOf("导入一", "导入二")).sorted()

            // Deliver a real content URI through the system picker's result contract.
            val fromFile = addDialog("保留草稿")
            val cache = File(host.cacheDir, "clipboard_shared").apply { mkdirs() }
            val source = File.createTempFile("blocked-words-", ".txt", cache)
            try {
                val uri = FileProvider.getUriForFile(host, host.packageName + ".fileprovider", source)
                fun pick(dialog: AlertDialog = fromFile) {
                    val monitor = object : Instrumentation.ActivityMonitor() {
                        override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult {
                            assertEquals(Intent.ACTION_OPEN_DOCUMENT, intent.action)
                            return Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(uri))
                        }
                    }
                    instrumentation.addMonitor(monitor)
                    try {
                        onMain {
                            val button = requireNotNull(dialog.findViewById<View>(R.id.import_blocked_words))
                            assertTrue(button.isShown && button.isEnabled && button.performClick())
                        }
                    } finally {
                        instrumentation.removeMonitor(monitor)
                    }
                }
                source.writeBytes(byteArrayOf(65, 44, -1))
                pick()
                await { fromFile.findViewById<TextView>(R.id.blocked_import_error)?.isShown == true }
                source.writeText("\uFEFF你好,导入一\r\n导入二\n导入一\n")
                pick()
                await { fromFile.findViewById<TextView>(R.id.blocked_file_summary)?.isShown == true }
                onMain {
                    assertEquals(host.getString(R.string.blocked_file_summary, 3),
                        fromFile.findViewById<TextView>(R.id.blocked_file_summary)?.text.toString())
                    assertTrue(requireNotNull(fromFile.findViewById<View>(R.id.import_blocked_words)).performClick())
                    val input = requireNotNull(fromFile.findViewById<EditText>(R.id.blocked_word_text))
                    assertTrue(input.isShown)
                    assertEquals("保留草稿", input.text.toString())
                }
                pick()
                await { fromFile.findViewById<TextView>(R.id.blocked_file_summary)?.isShown == true }
                onMain {
                    val prediction = requireNotNull(fromFile.findViewById<MaterialCheckBox>(R.id.block_prediction))
                    assertTrue(prediction.isShown && prediction.isEnabled && !prediction.isChecked)
                    prediction.performClick()
                    assertTrue(prediction.isChecked)
                    assertTrue(requireNotNull(fromFile.findViewById<MaterialCheckBox>(R.id.block_regular)).isChecked)
                    assertTrue(fromFile.getButton(AlertDialog.BUTTON_POSITIVE).performClick())
                }
                await { !fromFile.isShowing && selected(0) && titles(0) == regularWords }
                select(1)
                await { titles(1) == predictedWords }

                // Apply rules to existing predictions without changing the regular list.
                val pairs = addDialog("")
                source.writeText("导入一,\"X,🙂\",1\n导入二,Y\n")
                onMain {
                    val csv = requireNotNull(pairs.findViewById<MaterialCheckBox>(R.id.blocked_csv_pairs))
                    assertTrue(csv.isShown && csv.isEnabled && !csv.isChecked)
                    csv.performClick()
                    assertTrue(csv.isChecked)
                }
                pick(pairs)
                await {
                    pairs.findViewById<TextView>(R.id.blocked_file_summary)?.text ==
                        host.getString(R.string.blocked_file_rules_summary, 2, 2)
                }
                onMain { assertTrue(pairs.getButton(AlertDialog.BUTTON_POSITIVE).performClick()) }
                await { !pairs.isShowing && selected(1) }
                val rules = mapOf("导入一" to BlockedWordReplacement("X,🙂", true),
                    "导入二" to BlockedWordReplacement("Y", false))
                connection.runOnReady {
                    assertEquals(rules, getBlockedWordReplacements("pinyin", true))
                    assertTrue(getBlockedWordReplacements("pinyin", false).isEmpty())
                }

                // Search narrows the view but the export must contain the complete current tab.
                onMain { search.setQuery("同时", false) }
                await { titles(1) == listOf("同时添加") }
                val export = object : Instrumentation.ActivityMonitor() {
                    override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult {
                        assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                        assertEquals("text/csv", intent.type)
                        assertEquals("blocked-pinyin-predictions.csv", intent.getStringExtra(Intent.EXTRA_TITLE))
                        return Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(uri))
                    }
                }
                instrumentation.addMonitor(export)
                try {
                    onMain { assertTrue(exportButton().performClick()) }
                } finally {
                    instrumentation.removeMonitor(export)
                }
                val expected = "word,replacement,in_phrases\n" + predictedWords.joinToString("") {
                    when (it) {
                        "导入一" -> "导入一,\"X,🙂\",1\n"
                        "导入二" -> "导入二,Y,0\n"
                        else -> "$it,,0\n"
                    }
                }
                await { source.readText() == expected }

                // Exported CSV needs no manual mode selection on re-import.
                select(0)
                val restore = addDialog("")
                pick(restore)
                await {
                    restore.findViewById<TextView>(R.id.blocked_file_summary)?.text ==
                        host.getString(R.string.blocked_file_rules_summary, predictedWords.size, rules.size)
                }
                onMain { assertTrue(restore.getButton(AlertDialog.BUTTON_POSITIVE).performClick()) }
                await { !restore.isShowing && titles(0) == regularWords }
                connection.runOnReady {
                    reloadConfig()
                    assertEquals(rules, getBlockedWordReplacements("pinyin", false))
                    assertEquals(rules, getBlockedWordReplacements("pinyin", true))
                    assertTrue(getBlockedWordReplacements("shuangpin-xiaohe", false).isEmpty())
                }
            } finally {
                source.delete()
            }
            onMain { assertTrue(nav.navController.popBackStack()) }
            await { current() is ConfigSectionFragment && current()?.isResumed == true }
            onMain { assertTrue(nav.navController.popBackStack()) }
            await { current() is InputMethodConfigFragment && current()?.isResumed == true }
            open("shuangpin-xiaohe")
            await { titles(0) == listOf("好") }
            select(1)
            await { titles(1).size == 1000 }
            val largeSearch = onMain {
                requireNotNull(current()).requireView().findViewById<SearchView>(R.id.blocked_words_search)
            }
            onMain {
                largeSearch.setQuery("测试9", false)
                largeSearch.setQuery("测试99", false)
                largeSearch.setQuery("不存在", false)
                largeSearch.setQuery("测试999", false)
            }
            await { titles(1) == listOf("测试999") }
            onMain { largeSearch.setQuery("", false) }
            await { titles(1).size == 1000 }
            instrumentation.waitForIdleSync()
            onMain { assertTrue(requireNotNull(list(1)).childCount in 1 until 1000) }
            startEditing(1)
            // A new query clears a previous selection, including recycled rows.
            onMain {
                assertTrue(selectAll(1).performClick())
                checkSelection(1, 1000)
                largeSearch.setQuery("测试99", false)
            }
            await { titles(1).size == 11 }
            onMain {
                checkSelection(1, 0)
                assertTrue(selectAll(1).performClick())
                checkSelection(1, 11)
            }
            toggle(1, "测试99", false)
            onMain {
                checkSelection(1, 10)
                assertTrue(invert(1).performClick())
                checkSelection(1, 1)
            }
            toggle(1, "测试99", false)
            onMain {
                checkSelection(1, 0)
                assertTrue(invert(1).performClick())
                checkSelection(1, 11)
            }
            toggle(1, "测试99", false)
            onMain {
                checkSelection(1, 10)
                assertTrue(remove(1).performClick())
            }
            await { titles(1) == listOf("测试99") }
            onMain {
                checkSelection(1, 0)
                largeSearch.setQuery("", false)
            }
            await { titles(1).size == 990 }
            checkBrowsing(1)
            onMain { requireNotNull(list(1)).scrollToPosition(989) }
            await {
                val recycler = requireNotNull(list(1))
                val last = recycler.findViewHolderForAdapterPosition(989)?.itemView ?: return@await false
                assertTrue(last.bottom <= addButton(1).top)
                true
            }
            open(custom)
            select(1)
            await { titles(1) == listOf("自定义") }
            onMain {
                assertEquals(listOf(host.getString(R.string.no_blocked_words)), titles(0))
                assertEquals(listOf("自定义"), titles(1))
            }
            val split = editWord(1, "自定义")
            onMain {
                val save = split.getButton(AlertDialog.BUTTON_POSITIVE)
                split.originalWord().setText(", ,\n,")
                assertTrue(!save.isEnabled)
                split.originalWord().setText(" 自定义, emoji,测🙂, ,emoji\r\n中文，逗号\n")
                split.replacement().setText(" X,🙂 ")
                split.phrases().performClick()
                assertTrue(split.phrases().isChecked && save.isEnabled && save.performClick())
            }
            val splitWords = listOf("自定义", "emoji", "测🙂", "中文，逗号").sorted()
            await { !split.isShowing && titles(1) == splitWords }
            val sharedRule = BlockedWordReplacement(" X,🙂 ", true)
            connection.runOnReady {
                reloadConfig()
                assertEquals(splitWords.associateWith { sharedRule }, getBlockedWordReplacements(custom, true))
                assertTrue(getBlockedCandidates(custom, false).isEmpty())
            }
            val multiEdit = editWord(1, "emoji")
            onMain {
                assertEquals(sharedRule.text, multiEdit.replacement().text.toString())
                assertTrue(multiEdit.phrases().isChecked)
                multiEdit.originalWord().setText("未保存,测🙂")
                assertTrue(multiEdit.getButton(AlertDialog.BUTTON_POSITIVE).performClick())
            }
            await { multiEdit.isShowing && multiEdit.originalWord().error != null }
            connection.runOnReady {
                assertEquals(splitWords.associateWith { sharedRule }, getBlockedWordReplacements(custom, true))
            }
            onMain {
                multiEdit.originalWord().setText(" 一, 二 ,一\n")
                multiEdit.replacement().setText("")
                assertTrue(multiEdit.getButton(AlertDialog.BUTTON_POSITIVE).performClick())
            }
            val afterSplit = (splitWords - "emoji" + listOf("一", "二")).sorted()
            await { !multiEdit.isShowing && titles(1) == afterSplit }
            connection.runOnReady {
                reloadConfig()
                assertEquals(afterSplit, getBlockedCandidates(custom, true))
                assertEquals((splitWords - "emoji").associateWith { sharedRule }, getBlockedWordReplacements(custom, true))
            }
            startEditing(1)
            onMain { assertTrue(selectAll(1).performClick()) }
            toggle(1, "自定义", false, host.getString(R.string.blocked_word_replacement_display, sharedRule.text, "自定义"))
            onMain { assertTrue(remove(1).performClick()) }
            await { titles(1) == listOf("自定义") }
            val deletion = editWord(1, "自定义")
            fun confirmDelete() = onMain {
                val editor = requireNotNull(current()).childFragmentManager.fragments
                    .filterIsInstance<BlockedWordsFragment.ReplacementDialog>().single()
                assertTrue(deletion.getButton(AlertDialog.BUTTON_NEUTRAL).performClick())
                editor.childFragmentManager.executePendingTransactions()
                editor.childFragmentManager.fragments.filterIsInstance<DialogFragment>().single()
                    .requireDialog() as AlertDialog
            }
            onMain { deletion.originalWord().setText("未保存") }
            val cancelled = confirmDelete()
            onMain {
                assertTrue(cancelled.findViewById<TextView>(android.R.id.message)?.text.toString().contains("自定义"))
                assertTrue(cancelled.getButton(AlertDialog.BUTTON_NEGATIVE).performClick())
            }
            await { !cancelled.isShowing && deletion.isShowing && titles(1) == listOf("自定义") }
            connection.runOnReady { assertEquals(listOf("自定义"), getBlockedCandidates(custom, true)) }
            val confirmed = confirmDelete()
            onMain { assertTrue(confirmed.getButton(AlertDialog.BUTTON_POSITIVE).performClick()) }
            await { !deletion.isShowing && titles(1) == listOf(host.getString(R.string.no_blocked_words)) }
            connection.runOnReady {
                reloadConfig()
                assertTrue(getBlockedCandidates(custom, true).isEmpty())
                assertEquals(regularWords, getBlockedCandidates("pinyin", false))
                assertEquals(predictedWords, getBlockedCandidates("pinyin", true))
                assertEquals(listOf("好"), getBlockedCandidates("shuangpin-xiaohe", false))
                assertEquals((1..989).map { "测试$it" }.plus("测试1000").sorted(),
                    getBlockedCandidates("shuangpin-xiaohe", true))
            }
        } finally {
            onMain { activity?.finish() }
            instrumentation.waitForIdleSync()
            try {
                if (original != null) file.writeBytes(original)
                else if (file.exists()) assertTrue(file.delete())
                connection.runOnReady { reloadConfig() }
            } finally {
                FcitxDaemon.disconnect(javaClass.name)
            }
        }
    }

    private fun <T> onMain(block: () -> T): T {
        val task = FutureTask { block() }
        instrumentation.runOnMainSync(task)
        return task.get()
    }

    private fun await(check: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (onMain(check)) return
            SystemClock.sleep(50)
        }
        error("Timed out waiting for the blocked words screen")
    }
}
