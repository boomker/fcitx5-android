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
                val schemes = enabledIme().map { it.uniqueName }.filterNot { it == "rime" }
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
                val label = host.getString(R.string.manage_blocked_words)
                await {
                    val page = if (scheme == custom) {
                        current()?.childFragmentManager?.fragments
                            ?.filterIsInstance<CustomShuangpinPreferencesFragment>()?.firstOrNull()
                    } else current() as? InputMethodConfigFragment
                    val screen = page?.preferenceScreen ?: return@await false
                    val row = (0 until screen.preferenceCount).map(screen::getPreference)
                        .singleOrNull { it.title == label } ?: return@await false
                    row.performClick()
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
            fun editButton(index: Int) = requireNotNull(listPage(index)).requireView()
                .findViewById<MaterialButton>(R.id.edit_blocked_words)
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
                    val searchBar = requireNotNull(current()).requireView()
                        .findViewById<SearchView>(R.id.blocked_words_search)
                    val searchPosition = IntArray(2).also(searchBar::getLocationOnScreen)
                    val editPosition = IntArray(2).also(edit::getLocationOnScreen)
                    val listPosition = IntArray(2).also(recycler::getLocationOnScreen)
                    assertTrue(searchPosition[1] + searchBar.height <= editPosition[1])
                    assertTrue(editPosition[1] + edit.height <= listPosition[1])
                    for (i in 0 until recycler.childCount) {
                        val row = recycler.getChildAt(i)
                        assertTrue(row is TextView && row !is MaterialCheckBox && !row.isClickable)
                    }
                    true
                }
            }
            fun startEditing(index: Int) {
                checkBrowsing(index)
                onMain {
                    val edit = editButton(index)
                    assertTrue(edit.performClick())
                    assertTrue(!edit.isEnabled)
                    assertTrue(!addButton(index).isShown)
                    assertTrue(selectAll(index).isEnabled && invert(index).isEnabled && cancel(index).isEnabled)
                    assertTrue(!remove(index).isShown)
                }
            }
            fun checkSelection(index: Int, count: Int) {
                val button = remove(index)
                if (count == 0) {
                    assertTrue(!button.isShown)
                    assertEquals(cancel(index).isEnabled, selectAll(index).isEnabled)
                } else {
                    checkButton(button, host.getString(R.string.remove_selected_blocked_words, count))
                    assertEquals(count < titles(index).size, selectAll(index).isEnabled)
                    assertTrue(invert(index).isEnabled && cancel(index).isEnabled)
                }
            }
            fun toggle(index: Int, word: String, checked: Boolean) {
                await {
                    if (!selected(index)) return@await false
                    val recycler = list(index) ?: return@await false
                    if (recycler.hasPendingAdapterUpdates()) return@await false
                    val position = titles(index).indexOf(word)
                    if (position < 0) return@await false
                    val row = recycler.findViewHolderForAdapterPosition(position)?.itemView
                        as? MaterialCheckBox ?: return@await false
                    assertEquals(word, row.text.toString())
                    assertTrue(row.isShown && row.performClick())
                    assertEquals(checked, row.isChecked)
                    true
                }
            }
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
                fun pick() {
                    val monitor = object : Instrumentation.ActivityMonitor() {
                        override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult {
                            assertEquals(Intent.ACTION_OPEN_DOCUMENT, intent.action)
                            return Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(uri))
                        }
                    }
                    instrumentation.addMonitor(monitor)
                    try {
                        onMain {
                            val button = requireNotNull(fromFile.findViewById<View>(R.id.import_blocked_words))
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
            } finally {
                source.delete()
            }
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
            connection.runOnReady {
                reloadConfig()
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
