/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.core

import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.ActivityTestRule
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.fxboomk.fcitx5.android.daemon.FcitxDaemon
import org.fxboomk.fcitx5.android.ui.main.MainActivity
import org.fxboomk.fcitx5.android.utils.AppLanguage
import org.fxboomk.fcitx5.android.utils.appContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class OpenCCProfileLanguageTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @get:Rule
    val activityRule = ActivityTestRule(MainActivity::class.java)

    @Test
    fun allBundledProfilesFollowTheAppLanguageInBothConversionDirections() = runBlocking {
        val original = AppLanguage.selectedTag(appContext)
        val client = "OpenCCProfileLanguageTest"
        val connection = FcitxDaemon.connect(client)
        val assets = instrumentation.targetContext.assets
        val profiles = requireNotNull(assets.list("usr/share/opencc"))
            .filter { it.endsWith(".json") }
            .associateWith { file ->
                assets.open("usr/share/opencc/$file").bufferedReader().use {
                    JSONObject(it.readText()).getString("name")
                }
            }
        assertTrue("The shipped OpenCC profiles must be available", profiles.size >= 16)
        try {
            for (tag in listOf("zh-CN", "zh-TW", "en")) {
                instrumentation.runOnMainSync { AppLanguage.select(appContext, tag) }
                instrumentation.waitForIdleSync()
                FcitxDaemon.restartFcitx()
                withTimeout(30_000) {
                    connection.runOnReady {
                        val description = getAddonConfig("chttrans")["desc"]
                        for (key in listOf("OpenCCS2TProfile", "OpenCCT2SProfile")) {
                            val option = requireNotNull(description.findRecursively(key))
                            val entries = requireNotNull(option["Enum"].subItems).map { it.value }
                            val labels = requireNotNull(option["EnumI18n"].subItems).map { it.value }
                            assertEquals(entries.size, labels.size)
                            assertEquals(profiles.keys + "default", entries.toSet())
                            val labelsByProfile = entries.zip(labels).toMap()
                            profiles.forEach { (file, english) ->
                                val label = labelsByProfile.getValue(file)
                                assertTrue("$key must retain the profile identifier: $label",
                                    label.startsWith(file.removeSuffix(".json") + ": "))
                                if (tag == "en") {
                                    assertTrue("$key/$file must use English: $label", label.endsWith(english))
                                } else {
                                    assertTrue("$tag $key/$file is untranslated: $label",
                                        label.substringAfter(": ").any { it in '㐀'..'鿿' })
                                }
                            }
                        }
                    }
                }
            }
        } finally {
            instrumentation.runOnMainSync { AppLanguage.select(appContext, original) }
            FcitxDaemon.disconnect(client)
        }
    }

    private fun RawConfig.findRecursively(key: String): RawConfig? =
        if (name == key) this else subItems.orEmpty().firstNotNullOfOrNull { it.findRecursively(key) }
}
