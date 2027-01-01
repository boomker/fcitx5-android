/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.ui.main.settings

import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.view.inspector.WindowInspector
import android.widget.ListView
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import androidx.core.view.allViews
import androidx.navigation.fragment.NavHostFragment
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.recyclerview.widget.RecyclerView
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.floatingactionbutton.FloatingActionButton
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.data.pinyin.PinyinDictManager
import org.fxboomk.fcitx5.android.data.pinyin.PinyinDictionaryMetadata
import org.fxboomk.fcitx5.android.data.pinyin.PinyinDictionaryMetadataStore
import org.fxboomk.fcitx5.android.data.pinyin.RecommendedPinyinDictionary
import org.fxboomk.fcitx5.android.data.pinyin.dict.LibIMEDictionary
import org.fxboomk.fcitx5.android.ui.common.DynamicListAdapter
import org.fxboomk.fcitx5.android.ui.main.MainActivity
import org.fxboomk.fcitx5.android.ui.main.settings.im.InputMethodConfigFragment
import org.fxboomk.fcitx5.android.utils.navigateWithAnim
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** Exercises the real settings entry and route arguments, including shared content URIs. */
@SdkSuppress(minSdkVersion = 29)
class PinyinDictionaryNavigationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun normalSettingsEntryDoesNotAttemptAnImport() = withActivity { host, nav ->
        onMain { nav.navController.navigateWithAnim(SettingsRoute.InputMethodConfig("Pinyin", "pinyin")) }
        await {
            val page = nav.childFragmentManager.primaryNavigationFragment as? InputMethodConfigFragment
            page?.preferenceScreen?.let { screen ->
                (0 until screen.preferenceCount).any {
                    screen.getPreference(it).title == host.getString(R.string.pinyin_config_section_lexicon)
                }
            } == true
        }
        onMain {
            val page = nav.childFragmentManager.primaryNavigationFragment as InputMethodConfigFragment
            val screen = page.preferenceScreen
            (0 until screen.preferenceCount).map(screen::getPreference)
                .single { it.title == host.getString(R.string.pinyin_config_section_lexicon) }.performClick()
        }
        await {
            (nav.childFragmentManager.primaryNavigationFragment as? PreferenceFragmentCompat)
                ?.findPreference<Preference>("DictManager") != null
        }
        onMain {
            (nav.childFragmentManager.primaryNavigationFragment as PreferenceFragmentCompat)
                .findPreference<Preference>("DictManager")!!.performClick()
        }
        val fragment = awaitDictionary(nav)
        onMain { assertNoImport(fragment, host) }
    }

    @Test fun blankRoutesAndRecreatedViewDoNotImportOrReregisterPicker() = withActivity { host, nav ->
        assertNull(SettingsRoute.PinyinDict().uri)
        for (route in listOf(SettingsRoute.PinyinDict(), SettingsRoute.PinyinDict(""), SettingsRoute.PinyinDict(" \t\n"))) {
            onMain { nav.navController.navigateWithAnim(route) }
            val fragment = awaitDictionary(nav)
            onMain {
                assertNoImport(fragment, host)
                val launcher = requireNotNull(field(fragment, "launcher"))
                nav.childFragmentManager.beginTransaction().detach(fragment).commitNow()
                nav.childFragmentManager.beginTransaction().attach(fragment).commitNow()
                assertSame("The local picker must stay registered across view recreation", launcher, field(fragment, "launcher"))
                assertNoImport(fragment, host)
                assertTrue(nav.navController.popBackStack())
            }
            await { nav.childFragmentManager.primaryNavigationFragment !is PinyinDictionaryFragment }
        }
    }

    @Test fun nonBlankSharedUriStillImportsAndReportsInvalidDictionaries() = withActivity { host, nav ->
        val name = "shared_route_regression_${System.nanoTime()}"
        val directory = File(host.cacheDir, "clipboard_shared").apply { mkdirs() }
        val valid = File(directory, "$name.txt").apply { writeText("共享测试 gong'xiang'ce'shi 0\n") }
        val invalid = File(directory, "${name}_invalid.txt").apply { writeText("<html>server error</html>\n") }
        try {
            onMain {
                val uri = FileProvider.getUriForFile(host, "${host.packageName}.fileprovider", valid)
                nav.navController.navigateWithAnim(SettingsRoute.PinyinDict(uri))
            }
            val fragment = awaitDictionary(nav)
            await { (field(fragment, "importJob") as? Job)?.isCompleted == true }
            onMain {
                assertTrue(PinyinDictManager.listDictionaries().any { it.name == name })
                assertTrue(importErrorRoots(host).isEmpty())
                assertTrue(nav.navController.popBackStack())
            }
            await { nav.childFragmentManager.primaryNavigationFragment !is PinyinDictionaryFragment }
            onMain {
                val uri = FileProvider.getUriForFile(host, "${host.packageName}.fileprovider", invalid)
                nav.navController.navigateWithAnim(SettingsRoute.PinyinDict(uri))
            }
            awaitDictionary(nav)
            await { importErrorRoots(host).isNotEmpty() }
            onMain {
                assertTrue(PinyinDictManager.listDictionaries().none { it.name == "${name}_invalid" })
                importErrorRoots(host).forEach { root -> root.findViewById<View>(android.R.id.button1).performClick() }
            }
        } finally {
            PinyinDictManager.listDictionaries().filter { it.name == name || it.name == "${name}_invalid" }
                .forEach { it.file.delete() }
            valid.delete()
            invalid.delete()
        }
    }

    @Test fun remoteNetworkErrorsUseLocalizedMessagesAndHideTheUrl() =
        checkRemoteError(503, R.string.remote_dict_download_failed)

    @Test fun remoteContentErrorsUseLocalizedMessagesAndHideTheUrl() =
        checkRemoteError(200, R.string.remote_dict_invalid_content)

    @Test fun downloadUsesChineseAttachmentNameAndInstallsDictionary() = withActivity { host, nav ->
        onMain { nav.navController.navigateWithAnim(SettingsRoute.PinyinDict()) }
        val fragment = awaitDictionary(nav)
        val name = "网络流行新词【测试】_${System.nanoTime()}"
        assertTrue(PinyinDictManager.listDictionaries().none { it.name == name })
        try {
            withHttpResponse(200, "下载词库 xia'zai'ci'ku 0\n", "$name.txt") { base ->
                submitUrl(fragment, "$base/download_cell.php?id=4&name=$name&f=detail")
                await { (field(fragment, "importJob") as? Job)?.isCompleted == true }
                onMain {
                    assertTrue(importErrorRoots(host).isEmpty())
                    val installed = PinyinDictManager.listDictionaries().single { it.name == name }
                    assertEquals("$name.dict", installed.file.name)
                    assertTrue(installed.file.length() > 0)
                }
            }
        } finally {
            PinyinDictManager.listDictionaries().filterIsInstance<LibIMEDictionary>()
                .filter { it.name == name }.forEach(PinyinDictManager::delete)
        }
    }

    private fun dictionaryAction(
        fragment: PinyinDictionaryFragment, description: String, action: Int, expectedItems: Int
    ) {
        onMain {
            val list = fragment.requireView().allViews.filterIsInstance<RecyclerView>().single()
            val entries = (list.adapter as DynamicListAdapter<*>).entries
            val index = entries.indexOfFirst { it is LibIMEDictionary && it.displayName == description }
            assertTrue("Missing dictionary $description", index >= 0)
            list.scrollToPosition(index)
        }
        await {
            val button = fragment.requireView().allViews.singleOrNull {
                it.contentDescription == fragment.getString(R.string.remote_dict_actions, description)
            } ?: return@await false
            if (!button.isShown || !button.isLaidOut) return@await false
            assertTrue(button.performClick())
            true
        }
        await {
            val row = WindowInspector.getGlobalWindowViews().asSequence()
                .filter { it.hasWindowFocus() }.flatMap { it.allViews }.filterIsInstance<TextView>()
                .firstOrNull { it.text == fragment.getString(action) } ?: return@await false
            val list = generateSequence(row as View) { it.parent as? View }
                .filterIsInstance<ListView>().firstOrNull() ?: return@await false
            assertEquals(expectedItems, list.adapter.count)
            val position = list.getPositionForView(row)
            val item = list.getChildAt(position - list.firstVisiblePosition) ?: return@await false
            assertTrue(list.performItemClick(item, position, list.adapter.getItemId(position)))
            true
        }
    }

    private fun saveAlias(fragment: PinyinDictionaryFragment, alias: String) {
        await {
            val dialog = field(fragment, "importDialog") as? AlertDialog ?: return@await false
            val root = dialog.window?.decorView ?: return@await false
            if (!root.hasWindowFocus()) return@await false
            val input = root.allViews.filterIsInstance<EditText>().single()
            input.setText(alias)
            assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick())
            assertNull(input.error)
            true
        }
    }

    @Test fun newAndLegacyLocalDictionariesOfferOnlyAliasAndCanRevertToFilename() = withActivity { host, nav ->
        val name = "local_alias_${System.nanoTime()}"
        val directory = File(host.cacheDir, "clipboard_shared").apply { mkdirs() }
        val file = File(directory, "$name.txt").apply { writeText("本地词库 ben'di'ci'ku 0\n") }
        fun installed() = PinyinDictManager.listDictionaries().filterIsInstance<LibIMEDictionary>().single { it.name == name }
        try {
            val uri = FileProvider.getUriForFile(host, "${host.packageName}.fileprovider", file)
            onMain { nav.navController.navigateWithAnim(SettingsRoute.PinyinDict(uri)) }
            val fresh = awaitDictionary(nav)
            await { (field(fresh, "importJob") as? Job)?.isCompleted == true }
            val original = installed().file
            fun edit(fragment: PinyinDictionaryFragment, before: String, value: String, after: String) {
                dictionaryAction(fragment, before, R.string.remote_dict_alias, expectedItems = 1)
                saveAlias(fragment, value)
                val current = installed()
                assertEquals(original, current.file)
                assertEquals(after, current.displayName)
                assertNull(current.metadata?.source)
            }
            edit(fresh, name, "  本地别名  ", "本地别名")
            edit(fresh, "本地别名", "", name)
            assertNull(installed().metadata)
            onMain { assertTrue(nav.navController.popBackStack()) }
            await { nav.childFragmentManager.primaryNavigationFragment !is PinyinDictionaryFragment }
            // Reopen a pre-existing .dict with no metadata, as on an upgrade.
            onMain { nav.navController.navigateWithAnim(SettingsRoute.PinyinDict()) }
            val reopened = awaitDictionary(nav)
            edit(reopened, name, "已有词库", "已有词库")
            onMain { assertNoImport(reopened, host) }
        } finally {
            PinyinDictManager.listDictionaries().filterIsInstance<LibIMEDictionary>()
                .filter { it.name == name }.forEach(PinyinDictManager::delete)
            file.delete()
        }
    }

    @Test fun urlUpdateKeepsAliasDisabledIdentityAndLastGoodContent() = withActivity { host, nav ->
        onMain { nav.navController.navigateWithAnim(SettingsRoute.PinyinDict()) }
        val fragment = awaitDictionary(nav)
        val name = "url_update_${System.nanoTime()}"
        val alias = "测试别名"
        fun installed() = PinyinDictManager.listDictionaries().filterIsInstance<LibIMEDictionary>().single { it.name == name }
        try {
            val response = AtomicReference(Triple(200, "旧词条 jiu'ci'tiao 0\n", "$name.txt"))
            withHttpResponses(3, response::get) { base ->
                submitUrl(fragment, "$base/source?token=private")
                await { (field(fragment, "importJob") as? Job)?.isCompleted == true }
                dictionaryAction(fragment, name, R.string.remote_dict_alias, expectedItems = 2)
                saveAlias(fragment, alias)
                assertEquals(alias, installed().displayName)
                await {
                    val actions = fragment.requireView().allViews.singleOrNull {
                        it.contentDescription == host.getString(R.string.remote_dict_actions, alias)
                    } ?: return@await false
                    val row = actions.parent as View
                    val checkbox = row.allViews.filterIsInstance<CheckBox>()
                        .singleOrNull { it.isShown && it.isEnabled && it.isChecked } ?: return@await false
                    // CompoundButton toggles before dispatching an optional OnClickListener.
                    checkbox.performClick()
                    assertFalse("Clicking the dictionary checkbox must uncheck it", checkbox.isChecked)
                    true
                }
                assertFalse(installed().isEnabled)
                val target = installed().file
                fun update() {
                    dictionaryAction(fragment, alias, R.string.remote_dict_check_update, expectedItems = 2)
                    await {
                        val dialog = field(fragment, "importDialog") as? AlertDialog ?: return@await false
                        if (dialog.window?.decorView?.hasWindowFocus() != true) return@await false
                        assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick())
                        true
                    }
                    await { (field(fragment, "importJob") as? Job)?.isCompleted == true }
                }
                // A confirmed local overlay keeps the original URL available for a later explicit update.
                val source = requireNotNull(installed().metadata?.source)
                val overlay = PinyinDictManager.importFromInputStream(
                    "本地词条 ben'di'ci'tiao 0\n".byteInputStream(), "$name.txt", name
                ) {}.getOrThrow()
                assertEquals(target, overlay.file)
                assertFalse(overlay.isEnabled)
                assertEquals(alias, installed().displayName)
                assertEquals(source, installed().metadata?.source)
                val body = "更新词条 geng'xin'ci'tiao 0\n"
                val attachment = "${name}_version2.txt"
                response.set(Triple(200, body, attachment))
                update()
                val after = installed()
                assertEquals(alias, after.displayName)
                assertEquals(target, after.file)
                assertFalse(after.isEnabled)
                val export = File(host.cacheDir, "$name.txt")
                try {
                    after.toTextDictionary(export)
                    assertEquals(body.trim(), export.readText().trim())
                } finally {
                    export.delete()
                }
                val goodBytes = target.readBytes()
                response.set(Triple(200, "<html>not a dictionary</html>", attachment))
                update()
                await { importErrorRoots(host).isNotEmpty() }
                assertArrayEquals(goodBytes, target.readBytes())
                assertEquals(alias, installed().displayName)
                assertFalse(installed().isEnabled)
            }
        } finally {
            PinyinDictManager.listDictionaries().filterIsInstance<LibIMEDictionary>()
                .filter { it.name == name }.forEach(PinyinDictManager::delete)
        }
    }

    @Test fun localSharedDictionaryPromptsBeforeOverwritingAndPreservesEnabledState() = withActivity { host, nav ->
        val directory = File(host.cacheDir, "clipboard_shared").apply { mkdirs() }
        listOf(true, false).forEach { enabled ->
            val name = "local_overlay_${System.nanoTime()}"
            val source = File(directory, "$name.txt").apply { writeText("覆盖测试 fu'gai'ce'shi 0\n") }
            val initial = PinyinDictManager.importFromInputStream(
                "旧词条 jiu'ci'tiao 0\n".byteInputStream(), source.name
            ).getOrThrow()
            if (!enabled) initial.disable()
            val originalBytes = initial.file.readBytes()
            try {
                val alias = "覆盖别名"
                PinyinDictManager.rename(initial, alias)
                listOf(false, true).forEach { confirm ->
                    onMain {
                        val uri = FileProvider.getUriForFile(host, "${host.packageName}.fileprovider", source)
                        nav.navController.navigateWithAnim(SettingsRoute.PinyinDict(uri))
                    }
                    val fragment = awaitDictionary(nav)
                    await {
                        val dialog = field(fragment, "importDialog") as? AlertDialog ?: return@await false
                        if (dialog.window?.decorView?.hasWindowFocus() != true ||
                            (field(fragment, "importJob") as? Job)?.isCompleted != true) return@await false
                        assertEquals(fragment.getString(R.string.remote_dict_replace), dialog.getButton(AlertDialog.BUTTON_POSITIVE).text.toString())
                        assertArrayEquals(originalBytes, initial.file.readBytes())
                        assertTrue(dialog.getButton(if (confirm) AlertDialog.BUTTON_POSITIVE else AlertDialog.BUTTON_NEGATIVE).performClick())
                        true
                    }
                    await { (field(fragment, "importJob") as? Job)?.isCompleted == true &&
                        (field(fragment, "importDialog") as? AlertDialog)?.isShowing != true }
                    assertTrue(onMain { importErrorRoots(host).isEmpty() })
                    val installed = PinyinDictManager.listDictionaries().filterIsInstance<LibIMEDictionary>().single { it.name == name }
                    assertEquals(enabled, installed.isEnabled)
                    assertEquals(alias, installed.displayName)
                    assertNull(installed.metadata?.source)
                    assertEquals(initial.file, installed.file)
                    if (confirm) {
                        val export = File(host.cacheDir, "$name.txt")
                        try {
                            installed.toTextDictionary(export)
                            assertEquals(source.readText().trim(), export.readText().trim())
                        } finally {
                            export.delete()
                        }
                    } else assertArrayEquals(originalBytes, installed.file.readBytes())
                    onMain { assertTrue(nav.navController.popBackStack()) }
                    await { nav.childFragmentManager.primaryNavigationFragment !is PinyinDictionaryFragment }
                }
            } finally {
                PinyinDictManager.delete(initial)
                source.delete()
            }
        }
    }

    private fun recommendations(fragment: PinyinDictionaryFragment, check: (AlertDialog, List<CheckBox>) -> Unit) {
        chooseImportSource(fragment, 0)
        await {
            val dialog = field(fragment, "importDialog") as? AlertDialog ?: return@await false
            val root = dialog.window?.decorView ?: return@await false
            if (!root.hasWindowFocus()) return@await false
            val rows = root.allViews.filterIsInstance<CheckBox>().toList()
            assertEquals(listOf("moegirl", "wikipedia", "wikisource"), rows.map { it.text.toString() })
            assertTrue(rows.none { it.isChecked })
            assertFalse(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled)
            val description = fragment.getString(R.string.remote_dict_recommended_description, RecommendedPinyinDictionary.REPOSITORY)
            assertFalse(description.contains("APK"))
            assertTrue(root.allViews.filterIsInstance<TextView>().any { it.text.toString() == description })
            check(dialog, rows)
            true
        }
    }

    @Test fun openingAndCancellingRecommendationDoesNotStartAnImport() = withActivity { host, nav ->
        onMain { nav.navController.navigateWithAnim(SettingsRoute.PinyinDict()) }
        val fragment = awaitDictionary(nav)
        recommendations(fragment) { dialog, rows ->
            assertNoImport(fragment, host)
            val confirm = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            val available = rows.filter { it.isEnabled }
            available.firstOrNull()?.let {
                it.performClick()
                assertTrue(confirm.isEnabled)
                it.performClick()
                assertFalse(confirm.isEnabled)
            }
            available.take(2).forEach { it.performClick() }
            assertNoImport(fragment, host)
            assertTrue(dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick())
        }
        instrumentation.waitForIdleSync()
        onMain { assertNoImport(fragment, host) }
    }

    @Test fun selectedRecommendationsImportOnceAndStayDisabledUntilDeleted() = checkRecommendationBatch(false)

    @Test fun failedRecommendationIsReportedAndDoesNotBlockTheNextSelection() = checkRecommendationBatch(true)

    private fun checkRecommendationBatch(failFirst: Boolean) = withActivity { host, nav ->
        onMain { nav.navController.navigateWithAnim(SettingsRoute.PinyinDict()) }
        val fragment = awaitDictionary(nav)
        val directory = File(host.noBackupFilesDir, "pinyin-dictionary-metadata")
        val store = PinyinDictionaryMetadataStore(directory)
        val existing = PinyinDictManager.listDictionaries().map { it.name }
        val available = RecommendedPinyinDictionary.entries.filter {
            it.stableName !in existing && !File(directory, it.stableName).exists()
        }
        assumeTrue("Two unused recommendation slots are needed", available.size >= 2)
        val pair = listOf(available.first(), available.last())
        val requested = mutableListOf<RecommendedPinyinDictionary>()
        val created = mutableSetOf<String>()
        fun remove(name: String) = onMain<Unit> {
            val list = fragment.requireView().allViews.filterIsInstance<RecyclerView>().single()
            val adapter = list.adapter as DynamicListAdapter<*>
            val index = adapter.entries.indexOfFirst { it is LibIMEDictionary && it.name == name }
            if (index >= 0) adapter.removeItem(index)
        }
        try {
            // Replace only the network loader. Exercise the real conversion, metadata, list and deletion paths.
            onMain {
                fragment.recommendedDictionaryLoader = { recommendation, checkCancelled ->
                    requested += recommendation
                    checkCancelled()
                    check(recommendation in pair)
                    if (failFirst && recommendation == pair.first()) throw java.io.IOException("test failure")
                    val name = recommendation.stableName
                    val dictionary = PinyinDictManager.importFromInputStream(
                        "推荐词库 tui'jian'ci'ku 0\n".byteInputStream(), "$name.txt"
                    ).getOrThrow()
                    created += name
                    val source = PinyinDictionaryMetadata.Source.Recommendation(recommendation.alias, 1, "a".repeat(64))
                    store.write(name, PinyinDictionaryMetadata(source, recommendation.alias))
                    dictionary.metadata = store.read(name)
                    dictionary
                }
            }
            recommendations(fragment) { dialog, rows ->
                pair.forEach { recommendation ->
                    val row = rows.single { it.text == recommendation.alias }
                    assertTrue(row.isEnabled)
                    row.performClick()
                    assertTrue(row.isChecked)
                }
                assertNoImport(fragment, host)
                assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled)
                assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick())
            }
            await { (field(fragment, "importJob") as? Job)?.isCompleted == true }
            assertEquals(pair, requested)
            if (failFirst) {
                await {
                    val root = importErrorRoots(host).singleOrNull() ?: return@await false
                    if (!root.hasWindowFocus()) return@await false
                    val message = root.findViewById<TextView>(android.R.id.message).text.toString()
                    assertTrue(message.contains(pair.first().alias))
                    assertTrue(message.contains(host.getString(R.string.remote_dict_download_failed)))
                    assertFalse(message.contains(pair.last().alias))
                    assertTrue(root.findViewById<View>(android.R.id.button1).performClick())
                    true
                }
                await { importErrorRoots(host).isEmpty() }
            } else onMain { assertTrue(importErrorRoots(host).isEmpty()) }
            val installed = if (failFirst) pair.drop(1) else pair
            assertEquals(installed.map { it.stableName }.toSet(), created)
            recommendations(fragment) { dialog, rows ->
                available.forEach { entry ->
                    val row = rows.single { it.text == entry.alias }
                    assertEquals(entry !in installed, row.isEnabled)
                }
                assertTrue(dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick())
            }
            if (failFirst) return@withActivity
            val target = pair.last()
            val alias = "推荐别名_" + System.nanoTime()
            dictionaryAction(fragment, target.alias, R.string.remote_dict_alias, expectedItems = 2)
            saveAlias(fragment, alias)
            await {
                val actions = fragment.requireView().allViews.singleOrNull {
                    it.contentDescription == host.getString(R.string.remote_dict_actions, alias)
                } ?: return@await false
                val checkbox = (actions.parent as View).allViews.filterIsInstance<CheckBox>()
                    .singleOrNull { it.isShown && it.isEnabled && it.isChecked } ?: return@await false
                checkbox.performClick()
                assertFalse(checkbox.isChecked)
                true
            }
            val disabled = PinyinDictManager.listDictionaries().filterIsInstance<LibIMEDictionary>()
                .single { it.name == target.stableName }
            assertEquals(alias, disabled.displayName)
            assertFalse(disabled.isEnabled)
            recommendations(fragment) { dialog, rows ->
                assertFalse(rows.single { it.text == target.alias }.isEnabled)
                assertTrue(dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick())
            }
            dictionaryAction(fragment, alias, R.string.remote_dict_check_update, expectedItems = 2)
            await {
                val dialog = field(fragment, "importDialog") as? AlertDialog ?: return@await false
                if (dialog.window?.decorView?.hasWindowFocus() != true) return@await false
                assertEquals(host.getString(R.string.remote_dict_check_update), dialog.getButton(AlertDialog.BUTTON_POSITIVE).text.toString())
                assertTrue(dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick())
                true
            }
            remove(target.stableName)
            assertFalse(disabled.file.exists())
            assertNull(store.read(target.stableName))
            recommendations(fragment) { dialog, rows ->
                val row = rows.single { it.text == target.alias }
                assertTrue(row.isEnabled)
                row.performClick()
                assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled)
                assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick())
            }
            await { (field(fragment, "importJob") as? Job)?.isCompleted == true }
            assertEquals(pair + target, requested)
            assertTrue(PinyinDictManager.listDictionaries().any { it.name == target.stableName })
        } finally {
            val job = onMain { field(fragment, "importJob") as? Job }
            job?.cancel()
            runBlocking { job?.join() }
            created.forEach { remove(it) }
            PinyinDictManager.listDictionaries().filterIsInstance<LibIMEDictionary>()
                .filter { it.name in created }.forEach(PinyinDictManager::delete)
        }
    }

    private fun checkRemoteError(status: Int, expectedMessage: Int) = withActivity { host, nav ->
        onMain { nav.navController.navigateWithAnim(SettingsRoute.PinyinDict()) }
        val fragment = awaitDictionary(nav)
        val token = "private-regression-token"
        val name = "invalid_remote_${System.nanoTime()}"
        withHttpResponse(status, "<html>server error</html>") { base ->
            submitUrl(fragment, "$base/$name.dict?token=$token")
            await {
                val root = importErrorRoots(host).singleOrNull()
                root?.hasWindowFocus() == true && root.findViewById<View>(android.R.id.button1)?.isShown == true
            }
            onMain {
                val root = importErrorRoots(host).single()
                assertEquals(host.getString(expectedMessage), root.findViewById<TextView>(android.R.id.message).text.toString())
                assertTrue(root.allViews.filterIsInstance<TextView>().none {
                    it.text.contains(token) || it.text.contains(base) || it.text.contains("Invalid pinyin magic")
                })
                assertTrue(PinyinDictManager.listDictionaries().none { it.name == name })
                assertTrue(root.findViewById<View>(android.R.id.button1).performClick())
            }
            await { importErrorRoots(host).isEmpty() }
        }
    }

    private fun chooseImportSource(fragment: PinyinDictionaryFragment, index: Int) {
        fun dialog() = field(fragment, "importDialog") as? AlertDialog
        await {
            val fab = fragment.requireView().allViews.filterIsInstance<FloatingActionButton>().singleOrNull()
            if (fab?.isShown != true || !fab.isLaidOut || !fab.isEnabled) return@await false
            assertTrue(fab.performClick())
            true
        }
        await {
            val choices = dialog()?.listView ?: return@await false
            val item = choices.getChildAt(index) ?: return@await false
            if (!choices.hasWindowFocus() || !item.isShown || !item.isLaidOut) return@await false
            assertEquals(3, choices.adapter.count)
            assertEquals(fragment.getString(R.string.remote_dict_recommended), choices.adapter.getItem(0))
            assertEquals(fragment.getString(R.string.remote_dict_local_file), choices.adapter.getItem(1))
            assertEquals(fragment.getString(R.string.remote_dict_from_url), choices.adapter.getItem(2))
            assertTrue(choices.performItemClick(item, index, choices.adapter.getItemId(index)))
            true
        }
    }

    private fun submitUrl(fragment: PinyinDictionaryFragment, url: String) {
        chooseImportSource(fragment, 2)
        await {
            val current = field(fragment, "importDialog") as? AlertDialog ?: return@await false
            val root = current.window?.decorView ?: return@await false
            val input = root.allViews.filterIsInstance<EditText>().singleOrNull() ?: return@await false
            val button = current.getButton(AlertDialog.BUTTON_POSITIVE) ?: return@await false
            if (!root.hasWindowFocus() || !input.isShown || !button.isShown || !button.isEnabled) return@await false
            assertEquals(fragment.getString(R.string.remote_dict_download), button.text.toString())
            input.setText(url)
            assertTrue(button.performClick())
            assertNull(input.error)
            assertNotNull(field(fragment, "importJob"))
            true
        }
    }

    private fun withHttpResponse(status: Int, body: String, filename: String? = null, test: (String) -> Unit) =
        withHttpResponses(1, { Triple(status, body, filename) }, test)

    private fun withHttpResponses(count: Int, responseFor: () -> Triple<Int, String, String?>, test: (String) -> Unit) {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val serve = FutureTask {
                repeat(count) { server.accept().use { client ->
                    client.soTimeout = 5_000
                    val reader = client.getInputStream().bufferedReader()
                    while (reader.readLine()?.isNotEmpty() == true) { }
                    val (status, body, filename) = responseFor()
                    val response = body.toByteArray(Charsets.UTF_8)
                    val attachment = filename?.let { "Content-Disposition: attachment;filename=\"$it\"\r\n" }.orEmpty()
                    val header = "HTTP/1.1 $status Response\r\n${attachment}Content-Length: ${response.size}\r\nConnection: close\r\n\r\n"
                    client.getOutputStream().apply {
                        write(header.toByteArray(Charsets.UTF_8))
                        write(response)
                        flush()
                    }
                } }
            }
            thread(name = "dictionary-error-response", isDaemon = true) { serve.run() }
            test("http://127.0.0.1:${server.localPort}")
            // A connection failure must not accidentally satisfy the HTTP 503 case.
            serve.get(5, TimeUnit.SECONDS)
        }
    }

    private fun awaitDictionary(nav: NavHostFragment): PinyinDictionaryFragment {
        await { (nav.childFragmentManager.primaryNavigationFragment as? PinyinDictionaryFragment)?.isResumed == true }
        instrumentation.waitForIdleSync()
        return onMain { nav.childFragmentManager.primaryNavigationFragment as PinyinDictionaryFragment }
    }

    private fun assertNoImport(fragment: PinyinDictionaryFragment, host: MainActivity) {
        assertNull("Opening the manager must not start an import", field(fragment, "importJob"))
        assertTrue("Opening the manager must not show an import error", importErrorRoots(host).isEmpty())
    }

    private fun field(fragment: PinyinDictionaryFragment, name: String): Any? =
        PinyinDictionaryFragment::class.java.getDeclaredField(name).apply { isAccessible = true }.get(fragment)

    private fun importErrorRoots(host: MainActivity) = WindowInspector.getGlobalWindowViews().filter { root ->
        root.allViews.filterIsInstance<TextView>().any { it.text == host.getString(R.string.import_error) }
    }

    private fun withActivity(test: (MainActivity, NavHostFragment) -> Unit) {
        val context = instrumentation.targetContext
        val host = instrumentation.startActivitySync(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        try {
            val nav = onMain { host.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment }
            test(host, nav)
        } finally {
            onMain {
                importErrorRoots(host).forEach { root -> root.findViewById<View>(android.R.id.button1)?.performClick() }
                host.finish()
            }
        }
    }

    private fun <T> onMain(block: () -> T): T {
        val task = FutureTask(block)
        instrumentation.runOnMainSync(task)
        return task.get()
    }

    private fun await(timeoutMillis: Long = 10_000, check: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMillis
        while (SystemClock.uptimeMillis() < deadline) {
            if (onMain(check)) return
            SystemClock.sleep(50)
        }
        assertTrue("Dictionary navigation did not reach the expected state", onMain(check))
    }
}
