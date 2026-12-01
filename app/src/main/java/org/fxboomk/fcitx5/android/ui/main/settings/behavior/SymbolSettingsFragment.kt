/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */

package org.fxboomk.fcitx5.android.ui.main.settings.behavior

import android.net.Uri
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import androidx.preference.PreferenceScreen
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.data.prefs.AppPrefs
import org.fxboomk.fcitx5.android.data.prefs.ManagedPreferenceFragment
import org.fxboomk.fcitx5.android.input.config.UserConfigFiles
import org.fxboomk.fcitx5.android.input.picker.SymbolCatalogType
import org.fxboomk.fcitx5.android.input.picker.SymbolCatalogs
import org.fxboomk.fcitx5.android.ui.common.withLoadingDialog
import org.fxboomk.fcitx5.android.utils.appContext
import org.fxboomk.fcitx5.android.utils.queryFileName
import org.fxboomk.fcitx5.android.utils.readBounded
import org.fxboomk.fcitx5.android.utils.toast
import timber.log.Timber
import java.io.File

/** Settings and JSON data sources for the symbol, emoji and kaomoji panels. */
class SymbolSettingsFragment : ManagedPreferenceFragment(AppPrefs.getInstance().symbols) {

    companion object {
        private const val JSON_MIME_TYPE = "application/json"
        private val importLock = Any()

        fun catalogPreferenceKey(type: SymbolCatalogType) = "symbol_catalog_${type.subDir}"
    }

    private val catalogPreferences = linkedMapOf<SymbolCatalogType, Preference>()

    // Register per type in a stable order so SAF results still target the right row after recreation.
    private val importLaunchers = SymbolCatalogType.entries.associateWith { type ->
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) importCatalog(type, uri)
        }
    }

    private val exportLaunchers = SymbolCatalogType.entries.associateWith { type ->
        registerForActivityResult(ActivityResultContracts.CreateDocument(JSON_MIME_TYPE)) { uri ->
            if (uri != null) exportCatalog(type, uri)
        }
    }

    override fun onPreferenceUiCreated(screen: PreferenceScreen) {
        val ctx = requireContext()
        SymbolCatalogType.entries.forEach { type ->
            val pref = Preference(ctx).apply {
                key = catalogPreferenceKey(type)
                setTitle(catalogTitleRes(type))
                setSummary(buildSummary(type))
                isSingleLineTitle = false
                isIconSpaceReserved = false
                setOnPreferenceClickListener {
                    showCatalogDialog(type)
                    true
                }
            }
            screen.addPreference(pref)
            catalogPreferences[type] = pref
        }
    }

    override fun onResume() {
        super.onResume()
        catalogPreferences.forEach { (type, pref) -> pref.summary = buildSummary(type) }
    }

    // ---- 选择 ----

    private fun showCatalogDialog(type: SymbolCatalogType) {
        val ctx = requireContext()
        val builtin = getString(R.string.symbol_catalog_builtin)
        val files = SymbolCatalogs.availableFiles(type)
        val current = SymbolCatalogs.selectedName(type)

        // 内置固定为第 0 项；若当前选中的文件已被删掉，也补进列表以便用户看到真实状态
        val options = mutableListOf(UserConfigFiles.SYMBOL_CATALOG_BUILTIN)
        options += files
        if (current != UserConfigFiles.SYMBOL_CATALOG_BUILTIN && current !in options) {
            options += current
        }
        val labels = options.map {
            if (it == UserConfigFiles.SYMBOL_CATALOG_BUILTIN) builtin else it
        }.toTypedArray()

        MaterialAlertDialogBuilder(ctx)
            .setTitle(catalogTitleRes(type))
            .setSingleChoiceItems(labels, options.indexOf(current).coerceAtLeast(0)) { dialog, which ->
                val selected = options.getOrNull(which) ?: return@setSingleChoiceItems
                applySelection(type, selected)
                dialog.dismiss()
            }
            .setNeutralButton(R.string.symbol_catalog_import) { _, _ ->
                // Some document providers report .json as an unknown type; validate the content.
                importLaunchers.getValue(type).launch(arrayOf("*/*"))
            }
            .setPositiveButton(R.string.symbol_catalog_export) { _, _ ->
                exportLaunchers.getValue(type).launch("fcitx5-${type.subDir}.json")
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun applySelection(type: SymbolCatalogType, selected: String) {
        AppPrefs.getInstance().symbols.catalogPreference(type).setValue(selected)
        // 换了数据源必须让缓存失效，否则面板还会读旧内容
        SymbolCatalogs.invalidate()
        catalogPreferences[type]?.summary = buildSummary(type)
    }

    // ---- 导入 ----

    private fun importCatalog(type: SymbolCatalogType, uri: Uri) {
        val ctx = requireContext()
        lifecycleScope.withLoadingDialog(ctx) {
            try {
                val name = withContext(Dispatchers.IO) {
                    val resolver = appContext.contentResolver
                    val text = resolver.openInputStream(uri)
                        ?.use { it.readBounded(SymbolCatalogs.MAX_IMPORT_BYTES) }
                        ?.decodeToString(throwOnInvalidSequence = true)
                        ?: error("Cannot open catalog file")
                    SymbolCatalogs.decodeUsableFile(text)
                    val displayName = runCatching { resolver.queryFileName(uri) }.getOrNull()
                    synchronized(importLock) {
                        val filename = resolveImportName(type, displayName)
                        val dest = UserConfigFiles.symbolCatalogFile(type.subDir, filename)
                            ?: error("Invalid catalog filename")
                        writeAtomically(dest, text)
                        filename
                    }
                }
                applySelection(type, name)
                ctx.toast(ctx.getString(R.string.symbol_catalog_import_ok, name))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "Failed to import symbol catalog")
                ctx.toast(R.string.symbol_catalog_import_failed)
            }
        }
    }

    private fun exportCatalog(type: SymbolCatalogType, uri: Uri) {
        val ctx = requireContext()
        lifecycleScope.withLoadingDialog(ctx) {
            try {
                withContext(Dispatchers.IO) {
                    val text = SymbolCatalogs.exportJson(type)
                    appContext.contentResolver.openOutputStream(uri, "wt")?.bufferedWriter()?.use {
                        it.write(text)
                    } ?: error("Cannot create catalog file")
                }
                ctx.toast(R.string.symbol_catalog_export_ok)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "Failed to export symbol catalog")
                ctx.toast(R.string.symbol_catalog_export_failed)
            }
        }
    }

    /** 用显示名做候选文件名，去掉非法字符后保证 `.json` 结尾。 */
    private fun resolveImportName(type: SymbolCatalogType, displayName: String?): String {
        val raw = displayName?.substringBeforeLast('.')?.trim().orEmpty()
        val safe = raw.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "").trim().trim('.').take(60)
        val base = safe.ifEmpty { "${type.subDir}_import" }
        // 重名时加序号，不覆盖已有文件
        val existing = SymbolCatalogs.availableFiles(type).toSet()
        var candidate = "$base.json"
        var i = 1
        while (candidate in existing) {
            candidate = "$base-$i.json"
            i++
        }
        return candidate
    }

    private fun writeAtomically(dest: File, text: String) {
        val dir = checkNotNull(dest.parentFile)
        check(dir.isDirectory || dir.mkdirs()) { "Cannot create catalog directory" }
        val tmp = File.createTempFile("catalog-", ".tmp", dir)
        try {
            tmp.writeText(text)
            check(tmp.renameTo(dest)) { "Cannot save catalog file" }
        } finally {
            tmp.delete()
        }
    }

    // ---- 摘要 ----

    private fun buildSummary(type: SymbolCatalogType): String {
        val current = SymbolCatalogs.selectedName(type)
        return if (current == UserConfigFiles.SYMBOL_CATALOG_BUILTIN) {
            getString(R.string.symbol_catalog_summary_builtin)
        } else {
            val exists = UserConfigFiles.symbolCatalogFile(type.subDir, current)?.exists() == true
            if (exists) {
                getString(R.string.symbol_catalog_summary_custom, current)
            } else {
                // 选中的文件已被删除：如实说明，加载时会回退内置
                getString(R.string.symbol_catalog_summary_missing, current)
            }
        }
    }

    private fun catalogTitleRes(type: SymbolCatalogType): Int = when (type) {
        SymbolCatalogType.Symbols -> R.string.symbol_catalog_symbols_title
        SymbolCatalogType.Emoji -> R.string.symbol_catalog_emoji_title
        SymbolCatalogType.Kaomoji -> R.string.symbol_catalog_kaomoji_title
    }
}
