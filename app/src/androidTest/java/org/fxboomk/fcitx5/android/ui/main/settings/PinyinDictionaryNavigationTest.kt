/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.ui.main.settings

import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.view.inspector.WindowInspector
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import androidx.core.view.allViews
import androidx.navigation.fragment.NavHostFragment
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.floatingactionbutton.FloatingActionButton
import kotlinx.coroutines.Job
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.data.pinyin.PinyinDictManager
import org.fxboomk.fcitx5.android.ui.main.MainActivity
import org.fxboomk.fcitx5.android.ui.main.settings.im.InputMethodConfigFragment
import org.fxboomk.fcitx5.android.utils.navigateWithAnim
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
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
            PinyinDictManager.listDictionaries().filter { it.name == name }.forEach { it.file.delete() }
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

    private fun submitUrl(fragment: PinyinDictionaryFragment, url: String) {
        fun dialog() = field(fragment, "importDialog") as? AlertDialog
        await {
            val fab = fragment.requireView().allViews.filterIsInstance<FloatingActionButton>().singleOrNull()
            if (fab?.isShown != true || !fab.isLaidOut || !fab.isEnabled) return@await false
            assertTrue(fab.performClick())
            true
        }
        await {
            val choices = dialog()?.listView ?: return@await false
            val item = choices.getChildAt(1) ?: return@await false
            if (!choices.hasWindowFocus() || !item.isShown || !item.isLaidOut) return@await false
            assertEquals(2, choices.adapter.count)
            assertEquals(fragment.getString(R.string.remote_dict_from_url), choices.adapter.getItem(1))
            assertTrue(choices.performItemClick(item, 1, choices.adapter.getItemId(1)))
            true
        }
        await {
            val current = dialog() ?: return@await false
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

    private fun withHttpResponse(status: Int, body: String, filename: String? = null, test: (String) -> Unit) {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val response = body.toByteArray(Charsets.UTF_8)
            val serve = FutureTask {
                server.accept().use { client ->
                    client.soTimeout = 5_000
                    val reader = client.getInputStream().bufferedReader()
                    while (reader.readLine()?.isNotEmpty() == true) { }
                    val attachment = filename?.let { "Content-Disposition: attachment;filename=\"$it\"\r\n" }.orEmpty()
                    val header = "HTTP/1.1 $status Response\r\n${attachment}Content-Length: ${response.size}\r\nConnection: close\r\n\r\n"
                    client.getOutputStream().apply {
                        write(header.toByteArray(Charsets.UTF_8))
                        write(response)
                        flush()
                    }
                }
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
