/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2024 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.core.data

import android.annotation.SuppressLint
import android.content.Context
import org.fxboomk.fcitx5.android.BuildConfig
import org.fxboomk.fcitx5.android.core.data.PluginDescriptor.Companion.pluginPackagePrefixes
import org.fxboomk.fcitx5.android.utils.isJavaIdentifier

/**
 * Metadata of a plugin, at `res/xml/plugin.xml`
 */
data class PluginDescriptor(
    /**
     * Must have one of [pluginPackagePrefixes] and end with `.debug` if it's debug variant
     */
    val packageName: String,
    /**
     * For future incompatible updates
     */
    val apiVersion: String,
    /**
     * May provide gettext domain
     */
    val domain: String?,
    /**
     * Can use string resource, e.g. `@string/description`
     */
    val description: String,
    /**
     * Contains IPC service with action `${mainApplicationId}.plugin.SERVICE`. Default to `false`.
     */
    val hasService: Boolean,
    val versionName: String,
    val nativeLibraryDir: String
) {
    val name = normalizePackageName(packageName)

    /** Resolve presentation text at display time so language changes do not require a plugin reload. */
    @SuppressLint("DiscouragedApi")
    fun localizedDescription(context: Context): String {
        if (!description.startsWith("@string/")) return description
        val resourceName = description.removePrefix("@string/")
        if (!resourceName.isJavaIdentifier()) return description
        return runCatching {
            val resources = context.createPackageContext(packageName, 0)
                .createConfigurationContext(context.resources.configuration).resources
            val id = resources.getIdentifier(resourceName, "string", packageName)
            if (id == 0) description else resources.getString(id)
        }.getOrDefault(description)
    }

    companion object {
        const val pluginPackagePrefix = "org.fxboomk.fcitx5.android.plugin."
        const val officialPluginPackagePrefix = "org.fcitx.fcitx5.android.plugin."
        val pluginPackagePrefixes = listOf(pluginPackagePrefix, officialPluginPackagePrefix)
        const val pluginPackageSuffix = ".${BuildConfig.BUILD_TYPE}"
        const val pluginAPI = "0.1"

        fun normalizePackageName(packageName: String): String =
            pluginPackagePrefixes
                .fold(packageName) { name, prefix -> name.removePrefix(prefix) }
                .removeSuffix(pluginPackageSuffix)
                .replace('_', '-')
    }
}
