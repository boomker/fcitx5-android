/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.ui.main.settings

import android.content.Intent
import android.content.res.Configuration
import android.os.SystemClock
import androidx.appcompat.widget.Toolbar
import androidx.core.view.allViews
import androidx.navigation.fragment.NavHostFragment
import androidx.navigation.toRoute
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.recyclerview.widget.RecyclerView
import androidx.test.platform.app.InstrumentationRegistry
import java.util.Locale
import java.util.concurrent.FutureTask
import kotlinx.coroutines.runBlocking
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.core.AddonInfo
import org.fxboomk.fcitx5.android.core.FcitxAPI
import org.fxboomk.fcitx5.android.daemon.FcitxDaemon
import org.fxboomk.fcitx5.android.ui.common.DynamicListAdapter
import org.fxboomk.fcitx5.android.ui.main.MainActivity
import org.fxboomk.fcitx5.android.ui.main.settings.addon.AddonConfigFragment
import org.fxboomk.fcitx5.android.ui.main.settings.addon.AddonConfigLayouts
import org.fxboomk.fcitx5.android.ui.main.settings.addon.AddonListFragment
import org.fxboomk.fcitx5.android.ui.main.settings.im.BlockedWordsFragment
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
            val schemes = connection.runOnReady {
                enabledIme().map { it.uniqueName }.filterNot { it == "rime" }
            }
            for (tag in listOf("en", "de", "es", "ja", "ko", "ru", "zh-CN", "zh-TW")) {
                val localized = context.createConfigurationContext(Configuration(context.resources.configuration)
                    .apply { setLocale(Locale.forLanguageTag(tag)) })
                val layout = requireNotNull(AddonConfigLayouts.getForInputMethod(localized, "pinyin"))
                for ((key, title) in titles) {
                    assertEquals("$tag: $key", localized.getString(title), layout.titleOverride(localized, key))
                }
                val results = connection.runOnReady { SettingsSearchIndex.fcitxItems(localized, this) }
                for (scheme in schemes) {
                    val blocked = results.single { it.route == SettingsRoute.BlockedWords(scheme) }
                    assertEquals(localized.getString(R.string.manage_blocked_words), blocked.title)
                    val lexicon = localized.getString(R.string.pinyin_config_section_lexicon)
                    assertEquals(AddonConfigLayouts.engineAddonForInputMethod(scheme) == "pinyin",
                        blocked.path.last() == lexicon)
                    assertTrue(blocked.matches(blocked.title))
                    assertTrue(blocked.matches(localized.getString(R.string.unblock_candidate)))
                }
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
            assertEquals("屏蔽词管理", chinese.getString(R.string.manage_blocked_words))
        } finally {
            FcitxDaemon.disconnect(client)
        }
    }

    @Test
    fun pinyinAddonIsSearchableWithoutTheInputMethodAndDoesNotDuplicateIt() = runBlocking {
        val client = javaClass.name + ".addonSearch"
        val connection = FcitxDaemon.connect(client)
        try {
            connection.runOnReady {
                val available = availableIme().associateBy { it.uniqueName }
                val pinyin = available.getValue("pinyin")
                val shuangpin = available.getValue("shuangpin-xiaohe")
                for (enabled in listOf(arrayOf(shuangpin), arrayOf(shuangpin, pinyin))) {
                    val api = object : FcitxAPI by this {
                        override suspend fun enabledIme() = enabled
                    }
                    val results = SettingsSearchIndex.fcitxItems(context, api)
                    assertEquals(1, results.count { it.route == SettingsRoute.BlockedWords(shuangpin.uniqueName) })
                    val blocked = results.single { it.route == SettingsRoute.BlockedWords("pinyin") }
                    assertEquals(context.getString(R.string.manage_blocked_words), blocked.title)
                    assertTrue(blocked.matches(context.getString(R.string.unblock_candidate)))
                    assertEquals(context.getString(R.string.pinyin_config_section_lexicon), blocked.path.last())
                    val parent = if (pinyin in enabled) pinyin.displayName else context.getString(R.string.addons)
                    assertEquals(parent, blocked.path.first())
                }
            }
        } finally {
            FcitxDaemon.disconnect(client)
        }
    }

    @Test
    fun blockedWordsOnlyAppearsAfterCustomPhraseAndLexiconEntriesOpenWithMatchingTitles() =
        checkLexiconNavigation(fromAddon = false)

    @Test
    fun pinyinAddonOpensBlockedWordsAfterCustomPhrase() = checkLexiconNavigation(fromAddon = true)

    private fun checkLexiconNavigation(fromAddon: Boolean) {
        val host = instrumentation.startActivitySync(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        try {
            val nav = onMain {
                host.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
            }
            fun current() = nav.childFragmentManager.primaryNavigationFragment
            val lexicon = host.getString(R.string.pinyin_config_section_lexicon)
            val blocked = host.getString(R.string.manage_blocked_words)
            if (fromAddon) {
                onMain { nav.navController.navigateWithAnim(SettingsRoute.AddonList) }
                await {
                    val page = current() as? AddonListFragment ?: return@await false
                    val list = page.view?.allViews?.filterIsInstance<RecyclerView>()?.singleOrNull()
                        ?: return@await false
                    val adapter = list.adapter as? DynamicListAdapter<*> ?: return@await false
                    val position = adapter.entries.indexOfFirst { (it as? AddonInfo)?.uniqueName == "pinyin" }
                    if (position < 0 || !page.isResumed) return@await false
                    val row = list.findViewHolderForAdapterPosition(position) as? DynamicListAdapter<*>.ViewHolder
                        ?: return@await false
                    row.settingsButton.isShown && row.settingsButton.performClick()
                }
            } else {
                onMain { nav.navController.navigateWithAnim(SettingsRoute.InputMethodConfig("Pinyin", "pinyin")) }
            }
            await {
                val page = if (fromAddon) current() as? AddonConfigFragment
                    else current() as? InputMethodConfigFragment
                val screen = page?.preferenceScreen ?: return@await false
                page.isResumed && (0 until screen.preferenceCount).any { screen.getPreference(it).title == lexicon }
            }
            onMain {
                val screen = (current() as FcitxPreferenceFragment).preferenceScreen
                val rows = (0 until screen.preferenceCount).map(screen::getPreference)
                assertTrue(rows.none { it.title == blocked })
                rows.single { it.title == lexicon }.performClick()
            }
            await {
                val page = current() as? ConfigSectionFragment ?: return@await false
                page.isResumed && page.preferenceScreen?.findPreference<Preference>("CustomPhrase") != null
            }
            onMain {
                val page = current() as ConfigSectionFragment
                val section = nav.navController.currentBackStackEntry!!.toRoute<SettingsRoute.ConfigSection>()
                assertEquals(fromAddon, section.isAddon)
                assertEquals("pinyin", section.uniqueName)
                assertEquals(lexicon, page.getPageTitle())
                val screen = page.preferenceScreen
                val rows = (0 until screen.preferenceCount).map(screen::getPreference)
                val entry = rows.single { it.title == blocked }
                val customPhrase = rows.single { it.key == "CustomPhrase" }
                assertEquals(rows.indexOf(customPhrase) + 1, rows.indexOf(entry))
                entry.performClick()
            }
            await {
                current() is BlockedWordsFragment && current()?.isResumed == true &&
                    host.findViewById<Toolbar>(R.id.toolbar).title == blocked
            }
            onMain {
                assertEquals(SettingsRoute.BlockedWords("pinyin"),
                    nav.navController.currentBackStackEntry!!.toRoute<SettingsRoute.BlockedWords>())
                assertTrue(nav.navController.popBackStack())
            }
            await { current() is ConfigSectionFragment && current()?.isResumed == true }
            if (fromAddon) return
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
