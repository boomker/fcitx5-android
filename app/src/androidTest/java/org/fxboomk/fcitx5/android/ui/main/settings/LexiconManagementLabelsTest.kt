/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.ui.main.settings

import android.content.Intent
import android.content.res.Configuration
import android.os.SystemClock
import androidx.appcompat.widget.Toolbar
import androidx.navigation.fragment.NavHostFragment
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.test.platform.app.InstrumentationRegistry
import java.util.Locale
import java.util.concurrent.FutureTask
import kotlinx.coroutines.runBlocking
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.daemon.FcitxDaemon
import org.fxboomk.fcitx5.android.ui.main.MainActivity
import org.fxboomk.fcitx5.android.ui.main.settings.addon.AddonConfigLayouts
import org.fxboomk.fcitx5.android.ui.main.settings.im.InputMethodConfigFragment
import org.fxboomk.fcitx5.android.utils.navigateWithAnim
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LexiconManagementLabelsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val titles = linkedMapOf(
        "DictManager" to R.string.pinyin_config_manage_dictionaries,
        "CustomPhrase" to R.string.pinyin_config_custom_phrases,
        "QuickPhrase" to R.string.pinyin_config_quickphrase,
        "QuickPhraseTriggerRegex" to R.string.pinyin_config_quickphrase_regex)

    @Test
    fun maintainedLocalesUseTheSameLexiconTitlesInSettingsAndSearch() = runBlocking {
        val client = javaClass.name + ".locales"
        val connection = FcitxDaemon.connect(client)
        try {
            for (tag in listOf("en", "de", "es", "ja", "ko", "ru", "zh-CN", "zh-TW")) {
                val localized = context.createConfigurationContext(Configuration(context.resources.configuration)
                    .apply { setLocale(Locale.forLanguageTag(tag)) })
                val layout = requireNotNull(AddonConfigLayouts.getForInputMethod(localized, "pinyin"))
                for ((key, title) in titles) {
                    assertEquals("$tag: $key", localized.getString(title), layout.titleOverride(localized, key))
                }
                val results = connection.runOnReady { SettingsSearchIndex.fcitxItems(localized, this) }
                for ((key, title) in titles) {
                    val entries = results.filter {
                        it.preferenceKey == key && (it.route as? SettingsRoute.ConfigSection)?.uniqueName == "pinyin"
                    }
                    assertTrue("Missing search entry $tag: $key", entries.isNotEmpty())
                    assertTrue(entries.all { it.title == localized.getString(title) && it.matches(it.title) })
                }
            }
            val chinese = context.createConfigurationContext(Configuration(context.resources.configuration)
                .apply { setLocale(Locale.SIMPLIFIED_CHINESE) })
            assertEquals(listOf("词库管理", "自造词管理", "快捷短语管理", "短语触发规则"),
                titles.values.map(chinese::getString))
            assertEquals("快捷短语", chinese.getString(R.string.quickphrase_mode))
        } finally {
            FcitxDaemon.disconnect(client)
        }
    }

    @Test
    fun blockedWordsMoveOneRowUpAndLexiconEntriesOpenWithMatchingTitles() {
        val host = instrumentation.startActivitySync(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        try {
            val nav = onMain {
                host.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
            }
            fun current() = nav.childFragmentManager.primaryNavigationFragment
            onMain { nav.navController.navigateWithAnim(SettingsRoute.InputMethodConfig("Pinyin", "pinyin")) }
            await {
                val page = current() as? InputMethodConfigFragment ?: return@await false
                val screen = page.preferenceScreen ?: return@await false
                (0 until screen.preferenceCount).any {
                    screen.getPreference(it).title == host.getString(R.string.manage_blocked_words)
                }
            }
            onMain {
                val screen = (current() as InputMethodConfigFragment).preferenceScreen
                val rows = (0 until screen.preferenceCount).map(screen::getPreference)
                assertEquals(rows.size - 2,
                    rows.indexOfFirst { it.title == host.getString(R.string.manage_blocked_words) })
                rows.single { it.title == host.getString(R.string.pinyin_config_section_lexicon) }.performClick()
            }
            for ((key, title) in titles) {
                await { (current() as? PreferenceFragmentCompat)?.findPreference<Preference>(key) != null }
                onMain {
                    val entry = requireNotNull((current() as PreferenceFragmentCompat).findPreference<Preference>(key))
                    assertEquals(host.getString(title), entry.title)
                    entry.performClick()
                }
                await {
                    current() !is FcitxPreferenceFragment && current()?.isResumed == true &&
                        host.findViewById<Toolbar>(R.id.toolbar).title == host.getString(title)
                }
                onMain { assertTrue(nav.navController.popBackStack()) }
            }
        } finally {
            onMain { host.finish() }
        }
    }

    private fun <T> onMain(block: () -> T): T {
        val task = FutureTask(block)
        instrumentation.runOnMainSync(task)
        return task.get()
    }

    private fun await(check: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (onMain(check)) return
            SystemClock.sleep(50)
        }
        assertTrue("Settings did not reach the expected state", onMain(check))
    }
}
