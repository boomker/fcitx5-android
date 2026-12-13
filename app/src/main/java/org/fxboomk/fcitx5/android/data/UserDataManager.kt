/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.data

import org.fxboomk.fcitx5.android.input.plugin.js.JsPluginStore
import org.fxboomk.fcitx5.android.input.plugin.lua.LuaPluginStore
import org.fxboomk.fcitx5.android.daemon.FcitxDaemon
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToStream
import org.fxboomk.fcitx5.android.BuildConfig
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.utils.Const
import org.fxboomk.fcitx5.android.utils.appContext
import org.fxboomk.fcitx5.android.utils.errorRuntime
import org.fxboomk.fcitx5.android.utils.extract
import org.fxboomk.fcitx5.android.utils.versionCodeCompat
import org.fxboomk.fcitx5.android.utils.withTempDir
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

object UserDataManager {

    private val json = Json { prettyPrint = true }

    @Serializable
    data class Metadata(
        val packageName: String,
        val versionCode: Long,
        val versionName: String,
        val exportTime: Long,
        val luaPlugins: Boolean = false,
    )

    // Allow importing user data from any build variant of Fcitx5 Android
    private const val allowedPackageNamePrefix = "org.fxboomk.fcitx5.android"

    private fun isAllowedPackageName(packageName: String): Boolean {
        return packageName == allowedPackageNamePrefix || packageName.startsWith("$allowedPackageNamePrefix.")
    }

    private fun writeFileTree(
        srcDir: File,
        destPrefix: String,
        dest: ZipOutputStream,
        skip: (File) -> Boolean = { false },
    ) {
        dest.putNextEntry(ZipEntry("$destPrefix/"))
        srcDir.walkTopDown().onEnter { it == srcDir || !skip(it) }.forEach { f ->
            val related = f.relativeTo(srcDir)
            if (related.path != "") {
                if (f.isDirectory) {
                    dest.putNextEntry(ZipEntry("$destPrefix/${related.path}/"))
                } else if (f.isFile && !skip(f)) {
                    dest.putNextEntry(ZipEntry("$destPrefix/${related.path}"))
                    f.inputStream().use { it.copyTo(dest) }
                }
            }
        }
    }

    private val sharedPrefsDir = File(appContext.applicationInfo.dataDir, "shared_prefs")
    private val dataBasesDir = File(appContext.applicationInfo.dataDir, "databases")
    private val externalDir = appContext.getExternalFilesDir(null)!!
    private val recentlyUsedDir = appContext.filesDir.resolve(RecentlyUsed.DIR_NAME)

    @OptIn(ExperimentalSerializationApi::class)
    fun export(dest: OutputStream, timestamp: Long = System.currentTimeMillis()) = runCatching {
        ZipOutputStream(dest.buffered()).use { zipStream ->
            // shared_prefs + imported JS plugins
            JsPluginStore.withSnapshot { scripts ->
                writeFileTree(sharedPrefsDir, "shared_prefs", zipStream)
                writeFileTree(scripts, "js-voice", zipStream) { it.isFile && !it.name.endsWith(".js") }
            }
            // databases
            writeFileTree(dataBasesDir, "databases", zipStream)
            // external
            writeFileTree(externalDir, "external", zipStream) {
                LuaPluginStore.isLuaPath(it.relativeTo(externalDir).invariantSeparatorsPath)
            }
            LuaPluginStore.appStore().backup(zipStream)
            // recently_used moved to SharedPreference and should not be exported
            // metadata
            zipStream.putNextEntry(ZipEntry("metadata.json"))
            val pkgInfo = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
            val metadata = Metadata(
                pkgInfo.packageName,
                pkgInfo.versionCodeCompat,
                Const.versionName,
                timestamp,
                luaPlugins = true,
            )
            json.encodeToStream(metadata, zipStream)
            zipStream.closeEntry()
        }
    }

    private fun copyDir(source: File, target: File) {
        val exists = source.exists()
        val isDir = source.isDirectory
        if (exists && isDir) {
            source.copyRecursively(target, overwrite = true)
        }
    }

    /**
     * Copy shared_prefs directory, renaming preference files to match current package name.
     * When importing between different build variants, we select the preferences file that
     * matches the exported package name and rename it to the current package name.
     */
    private fun copySharedPrefs(source: File, target: File, exportedPackageName: String) {
        if (!source.exists() || !source.isDirectory) {
            return
        }

        target.mkdirs()

        val currentPkgName = appContext.packageName
        val exportedPrefsFileName = "${exportedPackageName}_preferences.xml"
        val exportedPrefsFile = source.listFiles()?.find { it.name == exportedPrefsFileName }

        // Copy files, renaming the exported package-specific file to current package name
        source.listFiles()?.forEach { sourceFile ->
            when {
                sourceFile == exportedPrefsFile -> {
                    sourceFile.copyTo(File(target, "${currentPkgName}_preferences.xml"), overwrite = true)
                }
                sourceFile.name.endsWith("_preferences.xml") -> {
                    // Skip other package-specific files to avoid conflicts
                }
                else -> {
                    sourceFile.copyTo(File(target, sourceFile.name), overwrite = true)
                }
            }
        }
    }

    fun import(src: InputStream): Result<Metadata> = runCatching {
        ZipInputStream(src).use { zipStream ->
            withTempDir { tempDir ->
                zipStream.extract(tempDir)
                val importRoot = userDataImportRoot(tempDir)
                val metadataFile = File(importRoot, "metadata.json")
                if (!metadataFile.isFile) {
                    errorRuntime(R.string.exception_user_data_metadata)
                }
                val metadata = json.decodeFromString<Metadata>(metadataFile.readText())
                if (!isAllowedPackageName(metadata.packageName)) {
                    errorRuntime(R.string.exception_user_data_package_name_mismatch, metadata.packageName)
                }
                JsPluginStore.validateBackup(importRoot)
                LuaPluginStore.appStore().restore(
                    importRoot, FcitxDaemon::applyLuaPlugins, requireSnapshot = metadata.luaPlugins,
                ) {
                    // Resolve cross-plugin conflicts against the running engine first. Shut it
                    // down before copying any generic settings, as in the legacy restore path.
                    FcitxDaemon.stopFcitx()
                    // Copy shared_prefs with package name renaming
                    copySharedPrefs(File(importRoot, "shared_prefs"), sharedPrefsDir, metadata.packageName)
                    copyDir(File(importRoot, "js-voice"), File(appContext.filesDir, "js-voice"))
                    copyDir(File(importRoot, "databases"), dataBasesDir)
                    copyDir(File(importRoot, "external"), externalDir)
                    // keep importing recently_used for backwards compatibility
                    copyDir(File(importRoot, "recently_used"), recentlyUsedDir)
                }
                metadata
            }
        }
    }
}

/** Backups may be wrapped in a single directory when repackaged. */
internal fun userDataImportRoot(extractedDir: File): File {
    val topLevel = extractedDir.listFiles().orEmpty()
    return topLevel.singleOrNull()?.takeIf { it.isDirectory } ?: extractedDir
}
