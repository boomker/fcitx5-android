/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.ui.main.settings

import android.content.Context
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.core.FcitxAPI
import org.fxboomk.fcitx5.android.core.RawConfig
import org.fxboomk.fcitx5.android.ui.main.settings.addon.AddonConfigLayouts
import org.fxboomk.fcitx5.android.utils.lazyRoute

/** Displays a single group from an addon or input-method config. */
class ConfigSectionFragment : FcitxPreferenceFragment() {
    private val args by lazyRoute<SettingsRoute.ConfigSection>()
    override fun getPageTitle(): String = args.sectionTitle

    private var quotaSection: Int? = null
    private var candidateSection: Int? = null
    private var savedValues: Map<String, String> = emptyMap()

    override fun getConfigLayout(context: Context): ConfigLayout? {
        val layout = if (args.isAddon) {
            AddonConfigLayouts.get(context, args.uniqueName)
        } else {
            AddonConfigLayouts.getForInputMethod(context, args.uniqueName)
        }
        quotaSection = layout?.takeIf { it.firstPageQuotas.isNotEmpty() }?.quotaSectionIndex
        candidateSection = layout?.sections?.indexOfFirst { "PageSize" in it.options }
        return layout
    }

    override fun getPreeditStyleScope(): PreeditStyleScope? =
        if (args.isAddon) {
            PreeditStyleScope.addon(args.uniqueName)
        } else {
            AddonConfigLayouts.engineAddonForInputMethod(args.uniqueName)
                ?.let { PreeditStyleScope.forInputMethod(args.uniqueName, it) }
        }

    override fun getConfigSection(): Int = args.sectionIndex

    override fun getConfigSectionRoute(context: Context, sectionIndex: Int): SettingsRoute =
        args.copy(sectionIndex = sectionIndex, sectionTitle = context.getString(R.string.pinyin_config_first_page_quotas))

    private suspend fun readConfig(fcitx: FcitxAPI): RawConfig =
        if (args.isAddon) fcitx.getAddonConfig(args.uniqueName)
        else fcitx.getImConfig(args.uniqueName)

    override suspend fun obtainConfig(fcitx: FcitxAPI): RawConfig =
        readConfig(fcitx).also { raw ->
            savedValues = raw.findByName("cfg")?.subItems.orEmpty().associate { it.name to it.value }
        }

    override suspend fun saveConfig(fcitx: FcitxAPI, newConfig: RawConfig) {
        // Parent and child fragments retain separate snapshots on the back
        // stack. Preserve changes made on the other page when saving either.
        val config = quotaSection?.let { index ->
            val quotaPage = args.sectionIndex == index
            val names = AddonConfigLayouts.firstPageQuotaNames()
            val candidates = args.sectionIndex == candidateSection
            val changes = newConfig.subItems.orEmpty().filter {
                (it.name in names) == quotaPage &&
                    (!(quotaPage || candidates) || it.value != savedValues[it.name])
            }.map { it.copy() }.toMutableList()
            if (changes.isEmpty()) return
            if (candidates) {
                // The parent snapshot predates any edits made in the quota child.
                val pageSize = changes.firstOrNull { it.name == "PageSize" }?.value?.toIntOrNull()
                if (pageSize != null) {
                    val latest = readConfig(fcitx)["cfg"]
                    for (name in names) {
                        val value = latest.findByName(name)?.value?.toIntOrNull() ?: continue
                        if (value > pageSize) changes.add(RawConfig(name, pageSize.toString()))
                    }
                }
            }
            newConfig.copy(subItems = changes.toTypedArray())
        } ?: newConfig
        if (args.isAddon) fcitx.setAddonConfig(args.uniqueName, config)
        else fcitx.setImConfig(args.uniqueName, config)
        if (quotaSection != null) {
            savedValues = savedValues + config.subItems.orEmpty().associate { it.name to it.value }
        }
    }
}
