/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.core.data

import android.content.res.Configuration
import android.os.LocaleList
import androidx.test.platform.app.InstrumentationRegistry
import org.fxboomk.fcitx5.android.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class PluginDescriptionLanguageTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val descriptor = PluginDescriptor(
        packageName = context.packageName,
        apiVersion = PluginDescriptor.pluginAPI,
        domain = null,
        description = "@string/js_plugins",
        hasService = false,
        versionName = "1",
        nativeLibraryDir = "",
    )

    @Test
    fun oneLoadedDescriptorResolvesDescriptionsUsingTheCurrentHostLanguage() {
        val descriptions = listOf("zh-CN", "en", "zh-TW").map { tag ->
            val localized = context.createConfigurationContext(Configuration(context.resources.configuration).apply {
                setLocales(LocaleList.forLanguageTags(tag))
            })
            descriptor.localizedDescription(localized).also {
                assertEquals(localized.getString(R.string.js_plugins), it)
            }
        }
        assertNotEquals(descriptions[0], descriptions[1])
        assertEquals("@string/js_plugins", descriptor.description)
        assertEquals(descriptor.copy(), descriptor)
    }

    @Test
    fun literalMissingAndInvalidResourceDescriptionsRemainReadable() {
        for (description in listOf("Literal plugin description", "@string/missing_plugin_description", "@string/../invalid")) {
            assertEquals(description, descriptor.copy(description = description).localizedDescription(context))
        }
    }
}
