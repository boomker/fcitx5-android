/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.core.data

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipboardSyncCompatibilityTest {
    private val host = InstrumentationRegistry.getInstrumentation().targetContext
    private val pluginPackage = host.packageName.removeSuffix(".debug") +
        ".plugin.clipboard_sync" + if (host.packageName.endsWith(".debug")) ".debug" else ""
    private val plugin = host.createPackageContext(
        pluginPackage, Context.CONTEXT_INCLUDE_CODE or Context.CONTEXT_IGNORE_SECURITY
    )

    @Test
    fun ssidNormalizationPreservesNetworkIdentityAndRejectsUnknownNames() {
        val policy = plugin.classLoader.loadClass(
            "org.fxboomk.fcitx5.android.plugin.clipboard_sync.SyncNetworkPolicy"
        )
        val instance = policy.getField("INSTANCE").get(null)
        val method = policy.getMethod("normalizeSsid", String::class.java)
        for (input in listOf(null, "", "  ", "<unknown ssid>", "<UNKNOWN SSID>", " \"<unknown ssid>\" ")) {
            assertNull("Unknown SSID must stay rejected: $input", method.invoke(instance, input))
        }
        for ((input, expected) in listOf(
            " Wi-Fi " to "Wi-Fi",
            "\"Home Network\"" to "Home Network",
            "CaseSensitive" to "CaseSensitive",
            "中文网络" to "中文网络"
        )) {
            assertEquals(expected, method.invoke(instance, input))
        }
    }

    @Test
    fun englishQuantityLabelsHaveSingularAndPluralForms() {
        val context = localized("en")
        val selected = quantityId(context, "sync_network_selected_wifi_summary_count")
        assertEquals("1 Wi-Fi network selected", context.resources.getQuantityString(selected, 1, 1))
        assertEquals("2 Wi-Fi networks selected", context.resources.getQuantityString(selected, 2, 2))
        for (key in listOf("sync_filter_segment_text_range", "sync_filter_segment_text_min", "sync_filter_segment_text_max")) {
            val id = quantityId(context, key)
            assertTrue(context.resources.getQuantityString(id, 1, 1, 1).endsWith(" character"))
            assertTrue(context.resources.getQuantityString(id, 2, 2, 2).endsWith(" characters"))
        }
    }

    @Test
    fun networkAndFilterSummariesUseTheMatchingQuantity() {
        val context = localized("en")
        val preferenceName = "clipboard-sync-lint-regression"
        val preferences = host.getSharedPreferences(preferenceName, Context.MODE_PRIVATE)
        try {
            val policy = plugin.classLoader.loadClass(
                "org.fxboomk.fcitx5.android.plugin.clipboard_sync.SyncNetworkPolicy"
            )
            val selectedSummary = policy.getMethod(
                "buildSelectedWifiSummary", Context::class.java, android.content.SharedPreferences::class.java
            )
            val networkSummary = policy.getMethod(
                "buildSummary", Context::class.java, android.content.SharedPreferences::class.java
            )
            val networkInstance = policy.getField("INSTANCE").get(null)
            for (count in listOf(1, 2)) {
                preferences.edit().clear()
                    .putStringSet("sync_network_allowed_ssids", (1..count).map { "Wi-Fi $it" }.toSet())
                    .putBoolean("sync_network_allowed_wifi_only", true).commit()
                val expected = if (count == 1) "1 Wi-Fi network selected" else "2 Wi-Fi networks selected"
                assertEquals(expected, selectedSummary.invoke(networkInstance, context, preferences))
                val summary = networkSummary.invoke(networkInstance, context, preferences) as String
                assertTrue(summary.contains("$count selected"))
            }
            val filters = plugin.classLoader.loadClass(
                "org.fxboomk.fcitx5.android.plugin.clipboard_sync.SyncFilterPrefs"
            )
            val preview = filters.getMethod(
                "buildPreview", Context::class.java, android.content.SharedPreferences::class.java
            )
            val filterInstance = filters.getField("INSTANCE").get(null)
            for (count in listOf(1, 2)) {
                for (keys in listOf(
                    listOf("filter_min_text_chars"), listOf("filter_max_text_chars"),
                    listOf("filter_min_text_chars", "filter_max_text_chars")
                )) {
                    val editor = preferences.edit().clear()
                    keys.forEach { editor.putString(it, count.toString()) }
                    editor.commit()
                    val text = preview.invoke(filterInstance, context, preferences) as String
                    assertTrue(text, text.endsWith(if (count == 1) " character" else " characters"))
                }
            }
        } finally {
            host.deleteSharedPreferences(preferenceName)
        }
    }

    @Test
    fun quantitiesRemainFormattedInEveryMaintainedLanguage() {
        val keys = listOf(
            "sync_network_summary_allowed_count", "sync_network_selected_wifi_summary_count",
            "sync_filter_segment_text_range", "sync_filter_segment_text_min", "sync_filter_segment_text_max"
        )
        for (tag in listOf("en", "zh-CN", "zh-TW", "de", "es", "ja", "ko", "ru")) {
            val context = localized(tag)
            for (key in keys) {
                val id = quantityId(context, key)
                for (count in listOf(0, 1, 2, 5)) {
                    val text = context.resources.getQuantityString(id, count, count, count)
                    assertTrue("$tag/$key must retain its numeric value: $text", text.contains(count.toString()))
                    assertFalse("$tag/$key contains an unformatted placeholder", text.contains('%'))
                }
            }
        }
    }

    @Test
    fun ipcPermissionMatchesTheHostDeclaration() {
        val expected = host.packageName + ".permission.IPC"
        @Suppress("DEPRECATION")
        val permissions = host.packageManager.getPackageInfo(
            pluginPackage, android.content.pm.PackageManager.GET_PERMISSIONS
        ).requestedPermissions.orEmpty()
        assertTrue(expected in permissions)
        assertEquals(host.packageName, host.packageManager.getPermissionInfo(expected, 0).packageName)
    }

    private fun localized(tag: String): Context = plugin.createConfigurationContext(
        Configuration(plugin.resources.configuration).apply {
            setLocales(LocaleList.forLanguageTags(tag))
        }
    )

    private fun quantityId(context: Context, name: String): Int {
        val id = context.resources.getIdentifier(name, "plurals", pluginPackage)
        assertTrue("Missing quantity resource: $name", id != 0)
        return id
    }
}
