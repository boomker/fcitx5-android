/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.plugin.js

import android.content.Intent
import android.content.res.Configuration
import android.os.LocaleList
import android.os.SystemClock
import androidx.fragment.app.Fragment
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.ActivityTestRule
import org.fxboomk.fcitx5.android.FcitxApplication
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.daemon.FcitxDaemon
import org.fxboomk.fcitx5.android.input.voice.VoiceInputProviderRegistry
import org.fxboomk.fcitx5.android.input.voice.js.JsVoiceProviders
import org.fxboomk.fcitx5.android.ui.main.MainActivity
import org.fxboomk.fcitx5.android.ui.main.PluginFragment
import org.fxboomk.fcitx5.android.ui.main.settings.SettingsRoute
import org.fxboomk.fcitx5.android.utils.AppLanguage
import org.fxboomk.fcitx5.android.utils.appContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class JsPluginLanguageTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @get:Rule
    val activityRule = ActivityTestRule(MainActivity::class.java)

    @Test
    fun pluginPageRefreshesAfterTheEngineRestarts() {
        instrumentation.targetContext.startActivity(
            Intent(instrumentation.targetContext, MainActivity::class.java).apply {
                action = Intent.ACTION_RUN
                putExtra(MainActivity.EXTRA_SETTINGS_ROUTE, SettingsRoute.Plugin)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
        val staleTitle = "stale plugin row before engine restart"
        awaitPluginScreen { fragment ->
            fragment.preferenceScreen.getPreference(0).title = staleTitle
            true
        }

        FcitxDaemon.restartFcitx()

        awaitPluginScreen { fragment ->
            fragment.preferenceScreen.getPreference(0).title != staleTitle &&
                (0 until fragment.preferenceScreen.preferenceCount).none {
                    fragment.preferenceScreen.getPreference(it).title == fragment.getString(R.string.plugin_needs_reload)
                }
        }
    }

    @Test
    fun switchingLanguageRefreshesCachedNamesWithoutManualReload() {
        val original = AppLanguage.selectedTag(appContext)
        try {
            for (tag in listOf("zh-CN", "en", AppLanguage.FOLLOW_SYSTEM)) {
                instrumentation.runOnMainSync { AppLanguage.select(appContext, tag) }
                instrumentation.waitForIdleSync()
                assertNamesMatchCurrentResources()
                if (tag == "en") assertEquals("Qwen ASR", JsPluginCatalog.specOf(JsPluginCatalog.QWEN_ASR_ID)?.label)
                if (tag == "zh-CN") assertEquals("通义千问语音", JsPluginCatalog.specOf(JsPluginCatalog.QWEN_ASR_ID)?.label)
                val revision = JsPluginCatalog.revision
                instrumentation.runOnMainSync {
                    FcitxApplication.getInstance().refreshAppLocaleContext(appContext.resources.configuration)
                }
                assertEquals("An unchanged language must keep the catalog", revision, JsPluginCatalog.revision)
            }
        } finally {
            instrumentation.runOnMainSync { AppLanguage.select(appContext, original) }
        }
    }

    @Test
    fun systemConfigurationChangesInvalidateCachedNamesWhenFollowingSystem() {
        val original = AppLanguage.selectedTag(appContext)
        try {
            instrumentation.runOnMainSync { AppLanguage.select(appContext, AppLanguage.FOLLOW_SYSTEM) }
            for (tag in listOf("zh-CN", "en", "en-US,zh-CN")) {
                instrumentation.runOnMainSync {
                    val configuration = Configuration(appContext.resources.configuration).apply {
                        setLocales(LocaleList.forLanguageTags(tag))
                    }
                    FcitxApplication.getInstance().refreshAppLocaleContext(configuration)
                    JsVoiceProviders.install()
                }
                assertNamesMatchCurrentResources()
                if (tag.startsWith("en")) {
                    assertEquals("Qwen ASR", JsPluginCatalog.specOf(JsPluginCatalog.QWEN_ASR_ID)?.label)
                }
            }
        } finally {
            instrumentation.runOnMainSync { AppLanguage.select(appContext, original) }
        }
    }

    private fun assertNamesMatchCurrentResources() {
        val labels = mapOf(
            JsPluginCatalog.QWEN_ASR_ID to R.string.js_voice_provider_qwen_asr,
            JsPluginCatalog.DOUBAO_ASR_ID to R.string.js_voice_provider_doubao_asr,
            JsPluginCatalog.TENCENT_ASR_ID to R.string.js_voice_provider_tencent_asr,
            JsPluginCatalog.TENCENT_TRANSLATE_ID to R.string.js_voice_provider_tencent_translate,
            JsPluginCatalog.LLM_ASSISTANT_ID to R.string.ai_assistant,
        )
        val bundled = JsPluginCatalog.all().filter { it.builtIn && it.id in labels }
        assertTrue("No bundled plugins available for the language regression test", bundled.isNotEmpty())
        bundled.forEach { spec ->
            assertEquals(appContext.getString(labels.getValue(spec.id)), spec.label)
            if (spec.hasVoice) {
                assertEquals(spec.label, requireNotNull(VoiceInputProviderRegistry.get(spec.id)).label)
            }
        }
    }

    private fun awaitPluginScreen(predicate: (PluginFragment) -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 15_000
        while (SystemClock.uptimeMillis() < deadline) {
            var matched = false
            instrumentation.runOnMainSync {
                val fragment = findPluginFragment(activityRule.activity.supportFragmentManager.fragments)
                if (fragment?.isResumed == true && (fragment.preferenceScreen?.preferenceCount ?: 0) > 0) {
                    matched = predicate(fragment)
                }
            }
            if (matched) return
            SystemClock.sleep(25)
        }
        throw AssertionError("Plugin page did not refresh automatically after the engine became ready")
    }

    private fun findPluginFragment(fragments: List<Fragment>): PluginFragment? {
        fragments.forEach { fragment ->
            if (fragment is PluginFragment) return fragment
            findPluginFragment(fragment.childFragmentManager.fragments)?.let { return it }
        }
        return null
    }
}
