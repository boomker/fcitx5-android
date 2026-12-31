/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fxboomk.fcitx5.android.ui.main.settings

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.PixelCopy
import android.view.View
import android.widget.TextView
import androidx.appcompat.widget.SearchView
import androidx.core.view.allViews
import androidx.fragment.app.DialogFragment
import androidx.navigation.fragment.NavHostFragment
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceManager
import androidx.preference.SwitchPreference
import androidx.recyclerview.widget.RecyclerView
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.core.RawConfig
import org.fxboomk.fcitx5.android.daemon.FcitxDaemon
import org.fxboomk.fcitx5.android.data.pinyin.CustomShuangpinSchemeStore
import org.fxboomk.fcitx5.android.data.prefs.AppPrefs
import org.fxboomk.fcitx5.android.input.config.UserConfigFiles
import org.fxboomk.fcitx5.android.ui.main.MainActivity
import org.fxboomk.fcitx5.android.ui.main.settings.addon.AddonConfigLayouts
import org.fxboomk.fcitx5.android.ui.main.settings.addon.FuzzyConfigFragment
import org.fxboomk.fcitx5.android.ui.main.settings.addon.FuzzyConfigTabFragment
import org.fxboomk.fcitx5.android.ui.main.settings.im.CustomShuangpinFragment
import org.fxboomk.fcitx5.android.ui.main.settings.im.CustomShuangpinMappingFragment
import org.fxboomk.fcitx5.android.utils.CollapsiblePreferenceCategory
import org.fxboomk.fcitx5.android.utils.navigateWithAnim
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import splitties.resources.styledColor
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * On device verification of the three settings navigation fixes:
 *
 * 1. the settings search must be able to find the entries of the custom shuangpin page,
 * 2. jumping to an entry of a collapsed group must expand that group,
 * 3. the highlight must really be painted on the target row.
 */
class SettingsSearchNavigationTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val fcitxConnection by lazy { FcitxDaemon.connect(CLIENT_NAME) }

    @After
    fun tearDown() {
        FcitxDaemon.disconnect(CLIENT_NAME)
    }

    // -------------------------------------------------------------------------------------
    // Bug 1: the custom shuangpin entries must show up in the settings search
    // -------------------------------------------------------------------------------------

    @Test
    fun searchIndexContainsTheCustomShuangpinEntries() = runBlocking {
        withCustomShuangpinEnabled {
            val items = fcitxConnection.runOnReady {
                SettingsSearchIndex.fcitxItems(context, this)
            }

            val mapping = items.filter { it.tab == CustomShuangpinFragment.TAB_MAPPING }
            assertTrue(
                "no initials group entry in the search index",
                mapping.any {
                    it.preferenceKey == CustomShuangpinMappingFragment.KEY_INITIALS_GROUP
                }
            )
            assertTrue(
                "no finals group entry in the search index",
                mapping.any {
                    it.preferenceKey == CustomShuangpinMappingFragment.KEY_FINALS_GROUP
                }
            )
            assertTrue(
                "no syllables entry in the search index",
                mapping.any { it.preferenceKey == CustomShuangpinMappingFragment.KEY_SYLLABLES }
            )
            assertTrue(
                "no per initial entry in the search index",
                mapping.any {
                    it.preferenceKey == CustomShuangpinMappingFragment.KEY_INITIAL_PREFIX + "b"
                }
            )
            assertTrue(
                "no per final entry in the search index",
                mapping.any {
                    it.preferenceKey == CustomShuangpinMappingFragment.KEY_FINAL_PREFIX + "ai"
                }
            )
            assertTrue(
                "custom shuangpin entries are not searchable",
                mapping.first {
                    it.preferenceKey == CustomShuangpinMappingFragment.KEY_INITIALS_GROUP
                }.matches(context.getString(R.string.custom_shuangpin_initials))
            )
            assertTrue(
                "custom shuangpin entries are not searchable by their own key",
                mapping.first {
                    it.preferenceKey == CustomShuangpinMappingFragment.KEY_INITIAL_PREFIX + "b"
                }.matches("custom_shuangpin_initial_b")
            )
            assertTrue(
                "custom shuangpin entries must all target the custom shuangpin page",
                items.filter {
                    it.route == SettingsRoute.CustomShuangpin && it.preferenceKey != null
                }.all {
                    it.tab == CustomShuangpinFragment.TAB_MAPPING ||
                        it.tab == CustomShuangpinFragment.TAB_PREFERENCES
                }
            )

            // The preferences tab of the custom shuangpin page shows the configuration of
            // the pinyin addon, it is only indexed when that addon provides a description.
            // Scheme input methods use the sectioned pinyin layout (sectionNavigation, with an
            // "Other" fallback), so the preferences tab is a list of sections and every option
            // is indexed under the section page it opens, exactly as
            // CustomShuangpinPreferencesFragment.getConfigSectionRoute navigates. No option keeps
            // the bare CustomShuangpin route any more.
            val customName = CustomShuangpinSchemeStore.currentUniqueName()
            val hasDescription = fcitxConnection.runOnReady {
                getImConfig(customName).findByName("desc") != null
            }
            if (hasDescription) {
                assertTrue(
                    "no entry for the custom shuangpin preferences tab",
                    items.any {
                        when (val route = it.route) {
                            is SettingsRoute.ConfigSection -> route.uniqueName == customName && !route.isAddon
                            is SettingsRoute.FuzzyConfig -> route.uniqueName == customName && !route.isAddon
                            else -> false
                        }
                    }
                )
            }
        }
    }

    @Test
    fun searchingForACustomShuangpinEntryShowsItInTheResults() = runBlocking {
        withCustomShuangpinEnabled {
            withActivity { activity ->
                val mainFragment = mainFragment(activity)
                val query = context.getString(R.string.custom_shuangpin_initials)
                val displayName = CustomShuangpinSchemeStore.displayName(activity)

                onMain {
                    val placeholder = mainFragment.listView
                        .findViewById<View>(R.id.settings_search_placeholder)
                    assertNotNull("the search placeholder is not bound", placeholder)
                    placeholder!!.performClick()
                    val searchView = mainFragment.listView
                        .findViewById<SearchView>(R.id.settings_search_view)
                    assertNotNull("the search view was not created", searchView)
                    searchView!!.setQuery(query, true)
                }

                val found = waitUntil(timeoutMs = 20_000) {
                    onMain {
                        searchResultTitles(mainFragment).any {
                            it.first == query && it.second.contains(displayName)
                        }
                    }
                }
                assertTrue(
                    "the custom shuangpin entry is missing from the search results",
                    found
                )
            }
        }
    }

    // -------------------------------------------------------------------------------------
    // Bug 2: jumping to an entry of a collapsed group must expand the group
    // -------------------------------------------------------------------------------------

    @Test
    fun jumpingToAnEntryOfACollapsedGroupExpandsIt() {
        withCollapsedInitialsGroup {
            withActivity { activity ->
                activity.viewModel.requestPreferenceScroll(
                    CustomShuangpinMappingFragment.KEY_INITIAL_PREFIX + "b",
                    CustomShuangpinFragment.TAB_MAPPING
                )
                navigateToCustomShuangpin(activity)

                val opened = waitUntil(timeoutMs = 20_000) {
                    onMain { mappingFragment(activity) != null }
                }
                assertTrue("the custom shuangpin mapping page was not opened", opened)
                val mapping = onMain { mappingFragment(activity)!! }

                val expanded = waitUntil(timeoutMs = 10_000) {
                    onMain {
                        val group = mapping.findPreference<CollapsiblePreferenceCategory>(
                            CustomShuangpinMappingFragment.KEY_INITIALS_GROUP
                        )
                        group != null && !group.isCollapsed
                    }
                }
                assertTrue("the collapsed group was not expanded", expanded)

                val visible = waitUntil(timeoutMs = 10_000) {
                    onMain {
                        val target = mapping.findPreference<Preference>(
                            CustomShuangpinMappingFragment.KEY_INITIAL_PREFIX + "b"
                        )
                        target != null && target.isVisible
                    }
                }
                assertTrue("the target entry is still invisible", visible)

                onMain {
                    val target = mapping.findPreference<Preference>(
                        CustomShuangpinMappingFragment.KEY_INITIAL_PREFIX + "b"
                    )
                    assertNotNull(target)
                    assertTrue(target!!.isVisible)
                    assertEquals(
                        CustomShuangpinMappingFragment.KEY_INITIALS_GROUP,
                        target.parent?.key
                    )
                }
            }
        }
    }

    // -------------------------------------------------------------------------------------
    // Bug 3: the highlight must be painted after the jump
    // -------------------------------------------------------------------------------------

    @Test
    fun jumpingToAnEntryPaintsTheHighlight() {
        withCollapsedInitialsGroup {
            withActivity { activity ->
                activity.viewModel.requestPreferenceScroll(
                    CustomShuangpinMappingFragment.KEY_INITIAL_PREFIX + "b",
                    CustomShuangpinFragment.TAB_MAPPING
                )
                navigateToCustomShuangpin(activity)

                val opened = waitUntil(timeoutMs = 20_000) {
                    onMain { mappingFragment(activity) != null }
                }
                assertTrue("the custom shuangpin mapping page was not opened", opened)
                val mapping = onMain { mappingFragment(activity)!! }

                val consumed = waitUntil(timeoutMs = 5_000) {
                    onMain { activity.viewModel.peekPendingPreferenceScrollKey() == null }
                }
                assertTrue("the scroll request was not consumed", consumed)

                val highlighted = requireNotNull(waitForRowCapture(activity, mapping) {
                    hasAccentOutline(it.bitmap, it.accent)
                }) { "the highlight was never painted on the target row" }
                try {
                    // Give the pulse time to finish before looking for the unhighlighted row.
                    Thread.sleep(2_000)
                    val normal = requireNotNull(waitForRowCapture(activity, mapping) {
                        !hasAccentOutline(it.bitmap, it.accent)
                    }) { "the target row could not be captured after highlighting" }
                    try {
                        assertEquals("the two captures must cover the same row bounds", highlighted.bounds, normal.bounds)
                        assertEquals(
                            "the highlight covers the entry with a scrim",
                            0,
                            countDarkenedPixels(highlighted.bitmap, normal.bitmap)
                        )
                    } finally {
                        normal.bitmap.recycle()
                    }
                } finally {
                    highlighted.bitmap.recycle()
                }
            }
        }
    }

    @Test
    fun pinyinCompletionLimitsHaveIndependentNumericPreferences() = withActivity { activity ->
        val ime = "shuangpin-xiaohe"
        val chineseKey = "LongWordCandidateLimit"
        val englishKey = "EnglishLongWordCandidateLimit"
        val raw = fcitxConnection.runImmediately { getImConfig(ime) }
        val descriptors = raw["desc"]["PinyinEngineConfig"]
        assertEquals("7", descriptors[chineseKey]["DefaultValue"].value)
        assertEquals("3", descriptors[englishKey]["DefaultValue"].value)
        val candidatesTitle = R.string.pinyin_config_section_candidates
        val layout = requireNotNull(AddonConfigLayouts.getForInputMethod(activity, ime))
        val section = layout.sections.indexOfFirst { it.title == candidatesTitle }
        onMain {
            val screen = PreferenceScreenFactory.create(
                PreferenceManager(activity), activity.supportFragmentManager, raw,
                save = {}, layout = layout, sectionIndex = section,
            )
            val chinese = requireNotNull(screen.findPreference<EditTextIntPreference>(chineseKey))
            val english = requireNotNull(screen.findPreference<EditTextIntPreference>(englishKey))
            assertEquals(activity.getString(R.string.pinyin_config_long_word_hint_max_count), chinese.title)
            assertEquals(activity.getString(R.string.pinyin_config_english_long_word_hint_max_count), english.title)
            assertEquals(0, chinese.min)
            assertEquals(0, english.min)
            val currentChinese = raw["cfg"][chineseKey].value
            assertTrue(english.callChangeListener("0"))
            english.text = "0"
            assertEquals("0", raw["cfg"][englishKey].value)
            assertEquals(currentChinese, raw["cfg"][chineseKey].value)
        }

        onMain {
            requireNotNull(navHost(activity)).navController.navigateWithAnim(
                SettingsRoute.ConfigSection("Xiaohe", ime, false, section, activity.getString(candidatesTitle))
            )
        }
        fun configuration() = navHost(activity)?.childFragmentManager
            ?.primaryNavigationFragment as? ConfigSectionFragment
        assertTrue(waitUntil { onMain { configuration()?.findPreference<Preference>(englishKey) != null } })
        val fragment = onMain { requireNotNull(configuration()) }
        fun dialog() = fragment.parentFragmentManager.findFragmentByTag(fragment.javaClass.name) as? DialogFragment
        for ((key, summary) in listOf(
            chineseKey to R.string.pinyin_config_long_word_hint_max_count_summary,
            englishKey to R.string.pinyin_config_english_long_word_hint_max_count_summary,
        )) {
            val expected = activity.getString(summary)
            onMain {
                val preference = requireNotNull(fragment.findPreference<EditTextIntPreference>(key))
                assertEquals(expected, preference.dialogMessage?.toString())
                fragment.onDisplayPreferenceDialog(preference)
            }
            assertTrue(waitUntil { onMain { dialog()?.dialog?.isShowing == true } })
            onMain {
                val preferenceDialog = requireNotNull(dialog())
                try {
                    val window = requireNotNull(preferenceDialog.requireDialog().window)
                    val messages = window.decorView.allViews.filterIsInstance<TextView>()
                        .filter { it.id == android.R.id.message && it.isShown }
                        .map { it.text.toString() }.toList()
                    assertEquals(listOf(expected), messages)
                } finally {
                    preferenceDialog.dismissNow()
                }
            }
        }
    }

    @Test
    fun quotaSubpageRestoresUnlimitedAndPersistsAfterReturningToCandidates() {
        val ime = "shuangpin-xiaohe"
        val storage = context.createDeviceProtectedStorageContext()
        val file = File(storage.getExternalFilesDir(null) ?: storage.filesDir, "config/conf/pinyin/$ime.conf")
        val original = file.takeIf { it.exists() }?.readBytes()
        val layout = requireNotNull(AddonConfigLayouts.getForInputMethod(context, ime))
        val names = layout.firstPageQuotas
        val section = layout.sections.indexOfFirst { "FoldSymbolCandidates" in it.options }
        try {
            fcitxConnection.runImmediately {
                val config = getImConfig(ime)["cfg"]
                names.forEachIndexed { i, name -> config[name].value = i.toString() }
                setImConfig(ime, config)
                reloadConfig()
            }
            withActivity { activity ->
                fun page() = navHost(activity)?.childFragmentManager?.primaryNavigationFragment as? ConfigSectionFragment
                fun row(key: String) = page()?.findPreference<Preference>(key)
                onMain {
                    requireNotNull(navHost(activity)).navController.navigateWithAnim(
                        SettingsRoute.ConfigSection("Xiaohe", ime, false, section,
                            activity.getString(R.string.pinyin_config_section_candidates)))
                }
                assertTrue(waitUntil { onMain { row("first_page_quotas") != null } })
                onMain {
                    assertEquals(null, row(names.first()))
                    requireNotNull(row("first_page_quotas")).performClick()
                }
                assertTrue(waitUntil { onMain { row("restore_first_page_quotas") != null } })
                onMain {
                    assertEquals(null, row("FoldSymbolCandidates"))
                    assertEquals("0", row(names.first())?.summary)
                    requireNotNull(row("restore_first_page_quotas")).performClick()
                    names.forEach { assertEquals(context.getString(R.string.pinyin_config_quota_unlimited), row(it)?.summary) }
                }
                instrumentation.waitForIdleSync()
                onMain { activity.onBackPressedDispatcher.onBackPressed() }
                assertTrue(waitUntil { onMain { row("first_page_quotas") != null } })
                onMain { requireNotNull(row("FoldSymbolCandidates")).performClick() }
                instrumentation.waitForIdleSync()
                onMain { activity.onBackPressedDispatcher.onBackPressed() }
                assertTrue(waitUntil { onMain { page() == null } })
            }
            fcitxConnection.runImmediately {
                reloadConfig()
                val values = getImConfig(ime)["cfg"]
                names.forEach { assertEquals(it, "-1", values[it].value) }
            }
        } finally {
            if (original != null) file.writeBytes(original) else if (file.exists()) assertTrue(file.delete())
            fcitxConnection.runImmediately { reloadConfig() }
        }
    }

    private val quotaNames = listOf("FirstPageSymbolQuota", "FirstPageMixedEnglishQuota",
        "FirstPageCorrectionQuota", "FirstPageAbbreviationQuota", "FirstPageTwoKeyWordQuota")
    private val quotaIme = "shuangpin-xiaohe"
    private val otherIme = "shuangpin-ms"

    @Test
    fun parentAndChildUseFreshBoundsAndPreserveIndependentChanges() = withQuotaConfigs {
        fcitxConnection.runImmediately {
            setImConfig(quotaIme, RawConfig().apply {
                getOrCreate("PageSize").value = "9"
                getOrCreate("EnglishLongWordCandidateLimit").value = "13"
                quotaNames.zip(listOf(-1, 0, 9, 8, 7)).forEach { (name, value) ->
                    getOrCreate(name).value = value.toString()
                }
            })
        }
        withActivity { activity ->
            val layout = requireNotNull(AddonConfigLayouts.getForInputMethod(context, quotaIme))
            fun page() = requireNotNull(navHost(activity)).childFragmentManager.primaryNavigationFragment as? ConfigSectionFragment
            fun row(key: String) = page()?.findPreference<Preference>(key)
            fun control(key: String) = requireNotNull(row(key) as? DialogSeekBarPreference)
            fun awaitRow(key: String) = assertTrue(waitUntil { onMain { row(key) != null } })
            fun backTo(key: String) {
                onMain { activity.onBackPressedDispatcher.onBackPressed() }
                awaitRow(key)
            }
            onMain {
                requireNotNull(navHost(activity)).navController.navigateWithAnim(SettingsRoute.ConfigSection(
                    "Xiaohe", quotaIme, false,
                    layout.sections.indexOfFirst { "PageSize" in it.options },
                    activity.getString(R.string.pinyin_config_section_candidates)))
            }
            awaitRow("PageSize")
            onMain {
                control("PageSize").setValue(5)
                requireNotNull(row("first_page_quotas")).performClick()
                requireNotNull(row("first_page_quotas")).performClick()
            }
            awaitRow("restore_first_page_quotas")
            onMain {
                quotaNames.forEach { assertEquals(it, 5, control(it).max) }
                assertEquals(listOf(-1, 0, 5, 5, 5), quotaNames.map { control(it).value })
                control(quotaNames[0]).setValue(3)
                control(quotaNames[1]).setValue(0)
                control(quotaNames[2]).setValue(-1)
                // Back in the same main-thread turn, before posted save callbacks run.
                activity.onBackPressedDispatcher.onBackPressed()
            }
            awaitRow("first_page_quotas")
            fcitxConnection.runImmediately {
                val saved = getImConfig(quotaIme)["cfg"]
                assertEquals("5", saved["PageSize"].value)
                assertEquals(listOf("3", "0", "-1", "5", "5"), quotaNames.map { saved[it].value })
            }
            fcitxConnection.runImmediately {
                setImConfig(quotaIme, RawConfig().apply {
                    getOrCreate("EnglishLongWordCandidateLimit").value = "17"
                })
            }
            onMain {
                requireNotNull(row("FoldSymbolCandidates")).performClick()
                control("PageSize").setValue(3)
                requireNotNull(row("first_page_quotas")).performClick()
            }
            awaitRow("restore_first_page_quotas")
            onMain {
                quotaNames.forEach { assertEquals(it, 3, control(it).max) }
                assertEquals(listOf(3, 0, -1, 3, 3), quotaNames.map { control(it).value })
            }
            fcitxConnection.runImmediately {
                reloadConfig()
                val cfg = getImConfig(quotaIme)["cfg"]
                assertEquals("17", cfg["EnglishLongWordCandidateLimit"].value)
                assertEquals("3", cfg["PageSize"].value)
                assertEquals(listOf("3", "0", "-1", "3", "3"), quotaNames.map { cfg[it].value })
            }
            backTo("first_page_quotas")
            onMain {
                control("PageSize").setValue(7)
                requireNotNull(row("first_page_quotas")).performClick()
            }
            awaitRow("restore_first_page_quotas")
            onMain {
                quotaNames.forEach { assertEquals(it, 7, control(it).max) }
                assertEquals(listOf(3, 0, -1, 3, 3), quotaNames.map { control(it).value })
            }
            onMain {
                requireNotNull(row("restore_first_page_quotas")).performClick()
                activity.onBackPressedDispatcher.onBackPressed()
            }
            awaitRow("first_page_quotas")
            onMain { requireNotNull(row("first_page_quotas")).performClick() }
            awaitRow("restore_first_page_quotas")
            onMain { quotaNames.forEach { assertEquals(-1, control(it).value) } }
            backTo("first_page_quotas")
            onMain {
                requireNotNull(row("first_page_quotas")).performClick()
                activity.onBackPressedDispatcher.onBackPressed()
            }
            assertTrue(waitUntil { onMain { page() == null } })
        }
        fcitxConnection.runImmediately {
            reloadConfig()
            val cfg = getImConfig(quotaIme)["cfg"]
            quotaNames.forEach { assertEquals(it, "-1", cfg[it].value) }
            assertEquals("17", cfg["EnglishLongWordCandidateLimit"].value)
            assertEquals("7", cfg["PageSize"].value)
        }
    }

    @Test
    fun candidatePageSavesLatestPageSizeOnImmediateBack() = withQuotaConfigs {
        fcitxConnection.runImmediately {
            setImConfig(quotaIme, RawConfig().apply {
                getOrCreate("PageSize").value = "9"
                quotaNames.forEach { getOrCreate(it).value = "9" }
            })
        }
        withActivity { activity ->
            val layout = requireNotNull(AddonConfigLayouts.getForInputMethod(context, quotaIme))
            fun page() = navHost(activity)?.childFragmentManager?.primaryNavigationFragment as? ConfigSectionFragment
            onMain {
                requireNotNull(navHost(activity)).navController.navigateWithAnim(SettingsRoute.ConfigSection(
                    "Xiaohe", quotaIme, false, layout.sections.indexOfFirst { "PageSize" in it.options },
                    activity.getString(R.string.pinyin_config_section_candidates)))
            }
            assertTrue(waitUntil { onMain { page()?.findPreference<Preference>("PageSize") != null } })
            onMain {
                val size = requireNotNull(page()?.findPreference<DialogSeekBarPreference>("PageSize"))
                assertEquals(9, size.value)
                size.setValue(6)
                size.setValue(5)
                activity.onBackPressedDispatcher.onBackPressed()
            }
            assertTrue(waitUntil { onMain { page() == null } })
        }
        fcitxConnection.runImmediately {
            reloadConfig()
            val cfg = getImConfig(quotaIme)["cfg"]
            assertEquals("5", cfg["PageSize"].value)
            quotaNames.forEach { assertEquals(it, "5", cfg[it].value) }
        }
    }

    @Test
    fun boundsBelongToConfiguredSchemeAndSearchUsesTheSameNames() = withQuotaConfigs {
        fcitxConnection.runImmediately {
            setEnabledIme((enabledIme().map { it.uniqueName } + listOf(quotaIme, otherIme, "pinyin")).distinct().toTypedArray())
            for ((scheme, size) in listOf(quotaIme to 3, otherIme to 9, "pinyin" to 5)) {
                setImConfig(scheme, RawConfig().apply {
                    getOrCreate("PageSize").value = size.toString()
                    quotaNames.forEach { getOrCreate(it).value = "99" }
                })
            }
            activateIme(otherIme)
        }
        val chinese = context.createConfigurationContext(Configuration(context.resources.configuration).apply {
            setLocale(Locale.SIMPLIFIED_CHINESE)
        })
        val results = fcitxConnection.runImmediately { SettingsSearchIndex.fcitxItems(chinese, this) }
        val labels = listOf("表情候选", "英文候选", "纠错候选", "简拼候选", "两键简拼候选")
        withActivity { activity ->
            for ((scheme, size, visible) in listOf(Triple(quotaIme, 3, quotaNames), Triple(otherIme, 9, quotaNames),
                Triple("pinyin", 5, quotaNames.take(2)))) {
                val entries = results.filter {
                    val route = it.route as? SettingsRoute.ConfigSection
                    route?.uniqueName == scheme && !route.isAddon && it.preferenceKey in quotaNames
                }
                assertEquals(visible, entries.sortedForSettingsSearch("首页各类型候选配额").map { it.preferenceKey })
                visible.forEach { name ->
                    val result = entries.single { it.preferenceKey == name }
                    assertEquals(labels[quotaNames.indexOf(name)], result.title)
                    assertEquals("首页各类型候选配额", result.path.last())
                    assertEquals("首页各类型候选配额", (result.route as SettingsRoute.ConfigSection).sectionTitle)
                    assertTrue(result.matches("首页各类型候选配额"))
                }
                for ((index, parentKey) in listOf("SymbolsEnabled", "SpellEnabled").withIndex()) {
                    val parent = results.single {
                        val route = it.route as? SettingsRoute.ConfigSection
                        route?.uniqueName == scheme && !route.isAddon && it.preferenceKey == parentKey
                    }
                    val child = entries.single { it.preferenceKey == quotaNames[index] }
                    assertEquals(parent.title, child.title)
                    assertFalse(parent.route == child.route)
                }
                val destination = entries.first().route as SettingsRoute.ConfigSection
                onMain { requireNotNull(navHost(activity)).navController.navigateWithAnim(destination) }
                assertTrue(waitUntil { onMain {
                    (requireNotNull(navHost(activity)).childFragmentManager.primaryNavigationFragment as? ConfigSectionFragment)
                        ?.findPreference<Preference>("restore_first_page_quotas") != null
                } })
                onMain {
                    val fragment = requireNotNull(navHost(activity)).childFragmentManager.primaryNavigationFragment as ConfigSectionFragment
                    assertEquals(visible, (0 until fragment.preferenceScreen.preferenceCount)
                        .mapNotNull { fragment.preferenceScreen.getPreference(it).key }.filter { it in quotaNames })
                    visible.forEach {
                        val control = requireNotNull(fragment.findPreference<DialogSeekBarPreference>(it))
                        assertEquals(it, size, control.max)
                        assertEquals(it, size, control.value)
                    }
                }
                onMain { activity.onBackPressedDispatcher.onBackPressed() }
                assertTrue(waitUntil { onMain {
                    navHost(activity)?.childFragmentManager?.primaryNavigationFragment !is ConfigSectionFragment
                } })
                fcitxConnection.runImmediately {
                    reloadConfig()
                    val cfg = getImConfig(scheme)["cfg"]
                    visible.forEach { assertEquals(it, size.toString(), cfg[it].value) }
                }
            }
        }
    }

    private fun withQuotaConfigs(block: () -> Unit) {
        val storage = context.createDeviceProtectedStorageContext()
        val root = File(storage.getExternalFilesDir(null) ?: storage.filesDir, "config")
        val files = listOf("conf/pinyin.conf", "conf/pinyin/$quotaIme.conf", "conf/pinyin/$otherIme.conf", "conf/pinyin/pinyin.conf", "profile")
            .map { File(root, it) }.associateWith { it.takeIf(File::exists)?.readBytes() }
        val active = fcitxConnection.runImmediately { currentIme().uniqueName }
        val enabled = fcitxConnection.runImmediately { enabledIme().map { it.uniqueName }.toTypedArray() }
        try {
            block()
        } finally {
            fcitxConnection.runImmediately {
                setEnabledIme(enabled)
                if (active in enabled) activateIme(active)
            }
            files.forEach { (file, original) ->
                if (original == null) { if (file.exists()) assertTrue(file.delete()) }
                else { file.parentFile?.mkdirs(); file.writeBytes(original) }
            }
            fcitxConnection.runImmediately { reloadConfig() }
        }
    }

    @Test
    fun shuangpinInitialFuzzyRowStaysEditableForItsOwnCompactLayout() {
        val inputMethod = "shuangpin-xiaohe"
        val otherInputMethod = "shuangpin-ms"
        val layouts = AppPrefs.getInstance().internal.compactShuangpinInputMethods
        val original = layouts.getValue()
        val hadSavedLayouts = layouts.sharedPreferences.contains(layouts.key)
        val originalConfig = runBlocking {
            fcitxConnection.runOnReady { getImConfig(inputMethod)["cfg"] }
        }
        val option = "ShuangpinInitialFuzzy"
        val (enabled, otherValue) = runBlocking {
            fcitxConnection.runOnReady {
                enabledIme().map { it.uniqueName } to getImConfig(otherInputMethod)["cfg"][option].value
            }
        }
        try {
            val result = runBlocking {
                fcitxConnection.runOnReady {
                    if (inputMethod !in enabled) setEnabledIme((enabled + inputMethod).toTypedArray())
                    SettingsSearchIndex.fcitxItems(context, this).single {
                        val route = it.route as? SettingsRoute.FuzzyConfig
                        it.preferenceKey == option && route?.uniqueName == inputMethod && !route.isAddon
                    }
                }
            }
            assertEquals(0, result.tab)
            assertEquals(context.getString(R.string.pinyin_config_shuangpin_initial_fuzzy_summary),
                result.summary)
            val fullLayout = original - inputMethod + otherInputMethod
            onMain { layouts.setValue(fullLayout) }
            withActivity { activity ->
                val layout = requireNotNull(AddonConfigLayouts.getForInputMethod(context, inputMethod))
                assertTrue(layout.sections.single { it.title == R.string.pinyin_config_fuzzy }
                    .options.contains(option))
                onMain {
                    activity.viewModel.requestPreferenceScroll(option, result.tab)
                    requireNotNull(navHost(activity)).navController.navigateWithAnim(requireNotNull(result.route))
                }
                fun fragment() = (navHost(activity)?.childFragmentManager
                    ?.primaryNavigationFragment as? FuzzyConfigFragment)
                    ?.childFragmentManager?.fragments?.filterIsInstance<FuzzyConfigTabFragment>()
                    ?.firstOrNull { it.view != null && it.findPreference<Preference>(option) != null }
                fun rowView(): View? {
                    val list = fragment()?.listView ?: return null
                    val position = (list.adapter as? PreferenceGroup.PreferencePositionCallback)
                        ?.getPreferenceAdapterPosition(option) ?: return null
                    return list.findViewHolderForAdapterPosition(position)?.itemView
                }
                fun rowTitle(): View? = rowView()?.findViewById(android.R.id.title)
                assertTrue("A different scheme's 18-key layout must leave the row enabled", waitUntil {
                    onMain {
                        rowTitle()?.isEnabled == true && activity.viewModel.peekPendingPreferenceScrollKey() == null
                    }
                })
                val checked = onMain { requireNotNull(fragment()?.findPreference<SwitchPreference>(option)).isChecked }
                onMain {
                    assertEquals(context.getString(R.string.pinyin_config_shuangpin_initial_fuzzy_summary),
                        fragment()?.findPreference<Preference>(option)?.summary?.toString())
                }

                onMain { layouts.setValue(fullLayout + inputMethod) }
                assertTrue("The 18-key layout must keep the visible row enabled", waitUntil {
                    onMain {
                        fragment()?.findPreference<SwitchPreference>(option)?.isEnabled == true &&
                            rowTitle()?.isEnabled == true
                    }
                })
                onMain {
                    assertEquals(checked, fragment()?.findPreference<SwitchPreference>(option)?.isChecked)
                    assertTrue(requireNotNull(rowView()).performClick())
                }
                assertTrue("Changing the switch on 18 keys must persist to the engine", waitUntil {
                    runBlocking {
                        fcitxConnection.runOnReady {
                            getImConfig(inputMethod)["cfg"][option].value == if (checked) "False" else "True"
                        }
                    }
                })
                onMain { layouts.setValue(fullLayout) }
                assertTrue("The 26-key layout must keep the row enabled", waitUntil {
                    onMain { rowTitle()?.isEnabled == true }
                })
                onMain { assertEquals(!checked, fragment()?.findPreference<SwitchPreference>(option)?.isChecked) }
                onMain { activity.onBackPressedDispatcher.onBackPressed() }
                assertTrue("Back must leave the fuzzy page", waitUntil {
                    onMain { navHost(activity)?.childFragmentManager?.primaryNavigationFragment !is FuzzyConfigFragment }
                })
                runBlocking {
                    fcitxConnection.runOnReady {
                        reloadConfig()
                        assertEquals(if (checked) "False" else "True", getImConfig(inputMethod)["cfg"][option].value)
                        assertEquals(otherValue, getImConfig(otherInputMethod)["cfg"][option].value)
                    }
                }
            }
        } finally {
            runBlocking {
                fcitxConnection.runOnReady {
                    setImConfig(inputMethod, originalConfig)
                    if (inputMethod !in enabled) setEnabledIme(enabled.toTypedArray())
                }
            }
            onMain {
                if (hadSavedLayouts) layouts.setValue(original)
                else layouts.sharedPreferences.edit().remove(layouts.key).apply()
            }
        }
    }

    @Test
    fun failedSchemeImportKeepsSavedMappingsAndPreferences() {
        withMappingFragment { mapping ->
            val schemeField = CustomShuangpinMappingFragment::class.java
                .getDeclaredField("scheme").apply { isAccessible = true }
            val dirtyField = CustomShuangpinMappingFragment::class.java
                .getDeclaredField("dirty").apply { isAccessible = true }
            val originalScheme = onMain { schemeField.get(mapping) }
            val originalPreference = onMain {
                mapping.findPreference<Preference>(CustomShuangpinMappingFragment.KEY_ZERO_INITIAL)
            }
            assertNotNull(originalPreference)
            onMain { assertFalse(dirtyField.getBoolean(mapping)) }

            val jsonFile = UserConfigFiles.customShuangpinSchemeJson()
            val spDatFile = UserConfigFiles.customShuangpinSpDat()
            val originalJson = jsonFile.takeIf(File::isFile)?.readBytes()
            val originalSpDat = spDatFile.takeIf(File::isFile)?.readBytes()
            val importFile = File.createTempFile("shuangpin-import-", ".ini", context.cacheDir)
            try {
                importFile.writeText("[声母]\nzh=v\n[韵母]\nai=l\n")
                withBlockedSchemeSave {
                    val importJob = onMain {
                        CustomShuangpinMappingFragment::class.java
                            .getDeclaredMethod("importSchemeFrom", Uri::class.java)
                            .apply { isAccessible = true }
                            .invoke(mapping, Uri.fromFile(importFile)) as Job
                    }
                    runBlocking {
                        try {
                            withTimeout(10_000) { importJob.join() }
                        } finally {
                            importJob.cancelAndJoin()
                        }
                    }
                    instrumentation.waitForIdleSync()

                    onMain {
                        assertEquals(originalScheme, schemeField.get(mapping))
                        assertFalse(dirtyField.getBoolean(mapping))
                        assertSame(
                            "a failed import must not rebuild the preferences",
                            originalPreference,
                            mapping.findPreference<Preference>(
                                CustomShuangpinMappingFragment.KEY_ZERO_INITIAL
                            )
                        )
                    }
                    assertArrayEquals(originalJson, jsonFile.takeIf(File::isFile)?.readBytes())
                    assertArrayEquals(originalSpDat, spDatFile.takeIf(File::isFile)?.readBytes())
                }
            } finally {
                importFile.delete()
            }
        }
    }

    @Test
    fun failedMappingEditsRejectNewPreferenceValues() {
        withMappingFragment { mapping ->
            withBlockedSchemeSave {
                onMain {
                    val schemeField = CustomShuangpinMappingFragment::class.java
                        .getDeclaredField("scheme").apply { isAccessible = true }
                    val dirtyField = CustomShuangpinMappingFragment::class.java
                        .getDeclaredField("dirty").apply { isAccessible = true }
                    val originalScheme = schemeField.get(mapping)
                    val zeroInitial = mapping.findPreference<EditTextPreference>(
                        CustomShuangpinMappingFragment.KEY_ZERO_INITIAL
                    )!!
                    val initial = mapping.findPreference<ListPreference>(
                        CustomShuangpinMappingFragment.KEY_INITIAL_PREFIX + "zh"
                    )!!

                    assertFalse(zeroInitial.callChangeListener("o"))
                    assertFalse(initial.callChangeListener("a"))
                    assertEquals(originalScheme, schemeField.get(mapping))
                    assertFalse(dirtyField.getBoolean(mapping))
                }
            }
        }
    }

    // -------------------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------------------

    private fun withMappingFragment(block: (CustomShuangpinMappingFragment) -> Unit) {
        withActivity { activity ->
            onMain {
                activity.viewModel.requestPreferenceScroll(
                    CustomShuangpinMappingFragment.KEY_IMPORT,
                    CustomShuangpinFragment.TAB_MAPPING
                )
            }
            navigateToCustomShuangpin(activity)
            assertTrue(
                "the custom shuangpin mapping page was not opened",
                waitUntil(timeoutMs = 20_000) { onMain { mappingFragment(activity) != null } }
            )
            block(onMain { mappingFragment(activity)!! })
        }
    }

    private fun withBlockedSchemeSave(block: () -> Unit) {
        val jsonFile = UserConfigFiles.customShuangpinSchemeJson()
        val tempFile = File(jsonFile.parentFile, "${jsonFile.name}.tmp")
        assertFalse("a pending scheme write already exists", tempFile.exists())
        jsonFile.parentFile!!.mkdirs()
        assertTrue("could not block the scheme write", tempFile.mkdir())
        try {
            block()
        } finally {
            assertTrue("could not remove the scheme write blocker", tempFile.delete())
        }
    }

    /**
     * Run [block] with the custom shuangpin input method enabled, and restore the original
     * list of enabled input methods afterwards.
     */
    private suspend fun withCustomShuangpinEnabled(block: suspend () -> Unit) {
        val customName = CustomShuangpinSchemeStore.currentUniqueName()
        val original = withTimeoutOrNull(FCITX_TIMEOUT_MS) {
            fcitxConnection.runOnReady { enabledIme().map { it.uniqueName } }
        } ?: emptyList()
        try {
            if (customName !in original) {
                withTimeoutOrNull(FCITX_TIMEOUT_MS) {
                    fcitxConnection.runOnReady {
                        setEnabledIme((original + customName).toTypedArray())
                    }
                }
            }
            block()
        } finally {
            withTimeoutOrNull(FCITX_TIMEOUT_MS) {
                runCatching {
                    fcitxConnection.runOnReady { setEnabledIme(original.toTypedArray()) }
                }
            }
        }
    }

    /**
     * Force the initials group of the custom shuangpin page to be collapsed, and restore the
     * previous state afterwards.
     */
    private fun withCollapsedInitialsGroup(block: () -> Unit) {
        val prefs = context.getSharedPreferences(COLLAPSIBLE_PREFS, Context.MODE_PRIVATE)
        val previous = prefs.getBoolean(COLLAPSED_INITIALS, false)
        prefs.edit().putBoolean(COLLAPSED_INITIALS, true).commit()
        try {
            block()
        } finally {
            prefs.edit().putBoolean(COLLAPSED_INITIALS, previous).commit()
        }
    }

    private fun withActivity(block: (MainActivity) -> Unit) {
        val intent = Intent(instrumentation.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = instrumentation.startActivitySync(intent) as MainActivity
        try {
            block(activity)
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
            instrumentation.waitForIdleSync()
        }
    }

    private fun navigateToCustomShuangpin(activity: MainActivity) {
        onMain {
            val navHost = navHost(activity)
            assertNotNull("the nav host is missing", navHost)
            navHost!!.navController.navigateWithAnim(SettingsRoute.CustomShuangpin)
        }
        instrumentation.waitForIdleSync()
    }

    private fun navHost(activity: MainActivity): NavHostFragment? =
        activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as? NavHostFragment

    private fun mainFragment(activity: MainActivity): PreferenceFragmentCompat {
        val navHost = navHost(activity)
        assertNotNull("the nav host is missing", navHost)
        val fragment = navHost!!.childFragmentManager.fragments
            .filterIsInstance<PreferenceFragmentCompat>()
            .firstOrNull { it.findPreference<Preference>(SettingsSearchPreference.KEY) != null }
        assertNotNull("the main settings fragment is missing", fragment)
        return fragment!!
    }

    private fun customShuangpinFragment(activity: MainActivity): CustomShuangpinFragment? =
        navHost(activity)?.childFragmentManager?.fragments
            ?.filterIsInstance<CustomShuangpinFragment>()
            ?.firstOrNull()

    private fun mappingFragment(activity: MainActivity): CustomShuangpinMappingFragment? =
        customShuangpinFragment(activity)?.childFragmentManager?.fragments
            ?.filterIsInstance<CustomShuangpinMappingFragment>()
            ?.firstOrNull()

    /**
     * Titles and summaries of the preferences currently shown by the main fragment.
     */
    private fun searchResultTitles(fragment: PreferenceFragmentCompat): List<Pair<String, String>> {
        val screen = fragment.preferenceScreen ?: return emptyList()
        val results = mutableListOf<Pair<String, String>>()
        fun collect(group: PreferenceGroup) {
            for (i in 0 until group.preferenceCount) {
                val preference = group.getPreference(i)
                if (preference is PreferenceGroup) {
                    collect(preference)
                } else {
                    results.add(
                        preference.title?.toString().orEmpty() to
                            preference.summary?.toString().orEmpty()
                    )
                }
            }
        }
        collect(screen)
        return results
    }

    private data class RowCapture(val bounds: Rect, val bitmap: Bitmap, val accent: Int)

    private fun waitForRowCapture(
        activity: MainActivity,
        mapping: CustomShuangpinMappingFragment,
        matches: (RowCapture) -> Boolean
    ): RowCapture? {
        var result: RowCapture? = null
        var lastCapture: RowCapture? = null
        try {
            waitUntil(timeoutMs = 15_000) {
                val capture = captureRow(activity, mapping) ?: return@waitUntil false
                if (matches(capture)) {
                    result = capture
                    true
                } else {
                    lastCapture?.bitmap?.recycle()
                    lastCapture = capture
                    false
                }
            }
            if (result == null) {
                val image = File(context.cacheDir, "settings-search-highlight-last.png")
                lastCapture?.let { capture ->
                    image.outputStream().use { capture.bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                }
                val scale = Settings.Global.getFloat(
                    context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f
                )
                Log.e("SettingsSearchCapture", "No matching row frame. animatorScale=$scale " +
                    "bounds=${lastCapture?.bounds} accent=${lastCapture?.accent?.toUInt()?.toString(16)} " +
                    "lastFrame=${image.absolutePath}")
            }
            return result
        } finally {
            lastCapture?.bitmap?.recycle()
        }
    }

    private fun captureRow(
        activity: MainActivity,
        mapping: CustomShuangpinMappingFragment
    ): RowCapture? {
        val latch = CountDownLatch(1)
        var status = PixelCopy.ERROR_UNKNOWN
        val capture = onMain {
            val listView = mapping.listView
            // A newly bound row can still be transparent while the previous row is on screen.
            if (listView.isAnimating || listView.hasPendingAdapterUpdates() ||
                listView.scrollState != RecyclerView.SCROLL_STATE_IDLE
            ) return@onMain null
            val position = (listView.adapter as? PreferenceGroup.PreferencePositionCallback)
                ?.getPreferenceAdapterPosition(
                    CustomShuangpinMappingFragment.KEY_INITIAL_PREFIX + "b"
                ) ?: return@onMain null
            if (position == RecyclerView.NO_POSITION) return@onMain null
            val row = listView.findViewHolderForAdapterPosition(position)?.itemView ?: return@onMain null
            if (!row.isShown || row.alpha != 1f || !row.isLaidOut) return@onMain null
            val visible = Rect()
            if (!row.getLocalVisibleRect(visible) || visible != Rect(0, 0, row.width, row.height)) {
                return@onMain null
            }
            val location = IntArray(2).also(row::getLocationInWindow)
            val rect = Rect(location[0], location[1], location[0] + row.width, location[1] + row.height)
            val decor = activity.window.decorView
            if (!Rect(0, 0, decor.width, decor.height).contains(rect)) return@onMain null

            // Read the row geometry and request its window pixels in one main thread call.
            val bitmap = Bitmap.createBitmap(rect.width(), rect.height(), Bitmap.Config.ARGB_8888)
            PixelCopy.request(activity.window, Rect(rect), bitmap, {
                status = it
                latch.countDown()
            }, mainHandler)
            RowCapture(rect, bitmap, row.context.styledColor(android.R.attr.colorAccent))
        } ?: return null
        if (!latch.await(3, TimeUnit.SECONDS)) return null
        if (status != PixelCopy.SUCCESS) {
            capture.bitmap.recycle()
            return null
        }
        return capture
    }

    private fun hasAccentOutline(bitmap: Bitmap, accent: Int): Boolean {
        // The outline spans the middle of the row near both edges. An accent-colored
        // group title left over from the previous frame cannot satisfy this shape.
        val edgeDepth = (8 * context.resources.displayMetrics.density).toInt()
            .coerceIn(1, bitmap.height / 2)
        val center = bitmap.width / 4 until bitmap.width * 3 / 4
        val accentRgb = accent and 0xFFFFFF
        fun hasHorizontalStroke(y: Int): Boolean = center.all { x ->
            (bitmap.getPixel(x, y) and 0xFFFFFF) == accentRgb
        }
        return (0 until edgeDepth).any(::hasHorizontalStroke) &&
            (bitmap.height - edgeDepth until bitmap.height).any(::hasHorizontalStroke)
    }

    /**
     * Count the pixels of the interior of the row that are darker while the entry is
     * highlighted than they are once the highlight is over. A translucent scrim painted over
     * the entry would darken all of them.
     */
    private fun countDarkenedPixels(highlighted: Bitmap, normal: Bitmap): Int {
        val density = context.resources.displayMetrics.density
        // Keep away from the outline, it is painted on purpose.
        val marginX = (20 * density).toInt()
        val marginY = (12 * density).toInt()
        var count = 0
        for (y in marginY until highlighted.height - marginY) {
            for (x in marginX until highlighted.width - marginX) {
                if (luminance(highlighted.getPixel(x, y)) < luminance(normal.getPixel(x, y)) - 2) {
                    count++
                }
            }
        }
        return count
    }

    private fun luminance(color: Int): Int =
        (Color.red(color) * 299 + Color.green(color) * 587 + Color.blue(color) * 114) / 1000

    private fun <T> onMain(block: () -> T): T {
        val holder = arrayOfNulls<Any?>(1)
        instrumentation.runOnMainSync { holder[0] = block() }
        @Suppress("UNCHECKED_CAST")
        return holder[0] as T
    }

    private fun waitUntil(timeoutMs: Long = 5_000, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            instrumentation.waitForIdleSync()
            Thread.sleep(50)
        }
        return condition()
    }

    companion object {
        private const val CLIENT_NAME = "settings-search-navigation-test"
        private const val COLLAPSIBLE_PREFS = "collapsible_preference_state"
        private const val COLLAPSED_INITIALS = "custom_shuangpin_state_initials"
        private const val FCITX_TIMEOUT_MS = 120_000L
    }
}
