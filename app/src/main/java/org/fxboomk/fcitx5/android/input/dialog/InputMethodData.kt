/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.dialog

import android.content.Context
import android.view.inputmethod.InputMethodSubtype
import androidx.annotation.StringRes
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.core.Action
import org.fxboomk.fcitx5.android.core.FcitxAPI
import org.fxboomk.fcitx5.android.core.InputMethodEntry
import org.fxboomk.fcitx5.android.data.pinyin.ShuangpinLayoutKeys
import org.fxboomk.fcitx5.android.input.keyboard.LangSwitchLongPressBehavior
import org.fxboomk.fcitx5.android.ui.main.settings.behavior.manager.RimeSchemaResolver
import org.fxboomk.fcitx5.android.utils.inputMethodManager

data class InputMethodData(
    val uniqueName: String,
    val name: String,
    val ime: Boolean,
    val secondaryName: String? = null,
    val imeId: String? = null,
    val subtype: InputMethodSubtype? = null,
    val rimeSchemaActionId: Int? = null,
    val isGroupHeader: Boolean = false,
    val isGroupChild: Boolean = rimeSchemaActionId != null,
    @StringRes val nameRes: Int? = null,
    val showRadioIndicator: Boolean = true
) {
    companion object {
        suspend fun resolve(
            fcitx: FcitxAPI,
            context: Context,
            behavior: LangSwitchLongPressBehavior = LangSwitchLongPressBehavior.Default
        ): List<InputMethodData> {
            val enabled = resolveInternal(fcitx, behavior).toMutableList()
            if (behavior != LangSwitchLongPressBehavior.Default) return enabled

            val imm = context.inputMethodManager
            enabled += imm.enabledInputMethodList
                .filter { it.packageName != context.packageName }
                .flatMap { imi ->
                    val imeLabel = imi.loadLabel(context.packageManager).toString()
                    val subtypes = imm.getEnabledInputMethodSubtypeList(imi, true)
                    if (subtypes.isEmpty()) {
                        listOf(InputMethodData(imi.id, imeLabel, true, imeId = imi.id))
                    } else {
                        subtypes.map { subtype ->
                            val subtypeLabel = subtype.getDisplayName(
                                context,
                                imi.packageName,
                                imi.serviceInfo.applicationInfo
                            ).toString().ifBlank { imeLabel }
                            InputMethodData(
                                uniqueName = "${imi.id}:${subtype.hashCode()}",
                                name = subtypeLabel,
                                ime = true,
                                secondaryName = imeLabel,
                                imeId = imi.id,
                                subtype = subtype
                            )
                        }
                    }
                }
            return enabled.toList()
        }

        internal suspend fun resolveInternal(
            fcitx: FcitxAPI,
            behavior: LangSwitchLongPressBehavior,
            loadEnabledRimeSchemaIds: suspend () -> List<String> = {
                val raw = fcitx.getAddonSubConfig("rime", "schema-selector")
                val config = raw.findByName("cfg") ?: raw
                RimeSchemaResolver.parseSelectorItems(config.findByName("Items")?.value.orEmpty())
            }
        ): List<InputMethodData> {
            val enabled = fcitx.enabledIme()
            val enabledRime = enabled.firstOrNull { it.addon == "rime" }
            val rime = if (behavior.includesRimeSchemas) {
                fcitx.availableIme().firstOrNull { it.addon == "rime" }
            } else null
            val enabledSchemaIds = if (rime != null || enabledRime != null) {
                loadEnabledRimeSchemaIds()
            } else emptyList()
            val schemas = if (rime != null && behavior.includesRimeSchemas && enabledSchemaIds.isNotEmpty()) {
                val actionNames = enabledSchemaIds.map { "fcitx-rime-schema-$it" }.toSet()
                fcitx.rimeSchemaActions().filter { it.name in actionNames }.toTypedArray()
            } else emptyArray()
            return internalEntries(
                enabled,
                schemas,
                behavior,
                rime,
                hasEnabledRimeSchemas = enabledSchemaIds.isNotEmpty()
            )
        }

        internal fun internalEntries(
            enabled: Array<InputMethodEntry>,
            schemas: Array<Action>,
            behavior: LangSwitchLongPressBehavior,
            rime: InputMethodEntry? = enabled.firstOrNull { it.addon == "rime" },
            hasEnabledRimeSchemas: Boolean = true
        ): List<InputMethodData> = buildList {
            val schemaEntries = if (behavior.includesRimeSchemas && rime != null && hasEnabledRimeSchemas) {
                schemas.map {
                    InputMethodData(
                        uniqueName = "rime-schema:${it.id}",
                        name = it.shortText,
                        ime = false,
                        rimeSchemaActionId = it.id
                    )
                }
            } else emptyList()
            val enabledRime = enabled.firstOrNull { it.addon == "rime" }
            if (behavior != LangSwitchLongPressBehavior.RimeOnly) {
                val shuangpin = enabled.filter {
                    it.uniqueName == ShuangpinLayoutKeys.BASE_LAYOUT_KEY ||
                        ShuangpinLayoutKeys.isSchemeUniqueName(it.uniqueName)
                }
                enabled.forEach {
                    when {
                        it == shuangpin.firstOrNull() -> {
                            // Keep the group at the first enabled Shuangpin's position,
                            // preserving the order and identities of all its schemes.
                            add(InputMethodData(
                                uniqueName = "group:shuangpin",
                                name = ShuangpinLayoutKeys.BASE_LAYOUT_KEY,
                                ime = false,
                                isGroupHeader = true,
                                nameRes = R.string.text_keyboard_layout_manage_shuangpin
                            ))
                            addAll(shuangpin.map { scheme ->
                                InputMethodData(scheme.uniqueName, scheme.displayName, false, isGroupChild = true)
                            })
                        }
                        it in shuangpin -> Unit
                        it == enabledRime && !hasEnabledRimeSchemas -> Unit
                        it == enabledRime && behavior.includesRimeSchemas -> {
                            if (schemaEntries.isNotEmpty()) {
                                add(InputMethodData("rime-schemas", it.displayName, false, isGroupHeader = true))
                                addAll(schemaEntries)
                            }
                        }
                        else -> add(InputMethodData(
                            uniqueName = it.uniqueName,
                            name = it.displayName,
                            ime = false,
                            showRadioIndicator = it != enabledRime || behavior.includesRimeSchemas
                        ))
                    }
                }
            }
            if (rime != null && schemaEntries.isNotEmpty() &&
                (behavior == LangSwitchLongPressBehavior.RimeOnly || enabledRime == null)) {
                // A grouping row is not an extra selectable engine in schema-only mode.
                add(InputMethodData("rime-schemas", rime.displayName, false, isGroupHeader = true))
                addAll(schemaEntries)
            }
        }
    }
}
