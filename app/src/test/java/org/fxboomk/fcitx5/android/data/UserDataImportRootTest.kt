/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fxboomk.fcitx5.android.data

import org.fxboomk.fcitx5.android.utils.extract
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class UserDataImportRootTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val payload = mapOf(
        "metadata.json" to "metadata",
        "shared_prefs/org.fxboomk.fcitx5.android.debug_preferences.xml" to "preferences",
        "shared_prefs/js_voice_plugins.xml" to "plugin metadata",
        "js-voice/plugin.digest.js" to "plugin body",
        "databases/clipboard.db" to "database",
        "external/fcitx5/conf/pinyin.conf" to "configuration",
        "recently_used/symbols" to "legacy data"
    )

    @Test
    fun originalBackupKeepsAllPayloadsAtRoot() {
        val dest = extract(payload)

        val root = userDataImportRoot(dest)

        assertEquals(dest, root)
        assertPayloads(root)
    }

    @Test
    fun singleWrapperUsesSameRootForMetadataPreferencesPluginsAndData() {
        val entries = mapOf("backup/" to "") + payload.mapKeys { "backup/${it.key}" }
        val dest = extract(entries)

        val root = userDataImportRoot(dest)

        assertEquals(File(dest, "backup"), root)
        assertPayloads(root)
    }

    @Test
    fun wrapperWithoutDirectoryEntriesIsSupported() {
        val dest = extract(payload.mapKeys { "backup/${it.key}" })

        val root = userDataImportRoot(dest)

        assertEquals(File(dest, "backup"), root)
        assertPayloads(root)
    }

    @Test
    fun unrelatedNestedMetadataDoesNotMakeAnInvalidBackupValid() {
        val dest = extract(mapOf("databases/metadata.json" to "{}", "external/file" to "data"))

        val root = userDataImportRoot(dest)

        assertEquals(dest, root)
        assertFalse(File(root, "metadata.json").isFile)
    }

    @Test
    fun multipleTopLevelDirectoriesAreNotTreatedAsOneWrapper() {
        val dest = extract(mapOf("first/metadata.json" to "{}", "second/file" to "data"))

        val root = userDataImportRoot(dest)

        assertEquals(dest, root)
        assertFalse(File(root, "metadata.json").isFile)
    }

    @Test
    fun onlyOneWrapperLevelIsAccepted() {
        val dest = extract(mapOf("first/second/metadata.json" to "{}"))

        val root = userDataImportRoot(dest)

        assertEquals(File(dest, "first"), root)
        assertFalse(File(root, "metadata.json").isFile)
    }

    @Test
    fun emptyArchiveKeepsExtractionRoot() {
        val dest = extract(emptyMap())

        assertEquals(dest, userDataImportRoot(dest))
        assertFalse(File(dest, "metadata.json").isFile)
    }

    private fun assertPayloads(root: File) {
        payload.forEach { (path, content) -> assertEquals(path, content, File(root, path).readText()) }
    }

    private fun extract(entries: Map<String, String>): File {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            entries.forEach { (name, content) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
        }
        val dest = temporaryFolder.newFolder()
        ZipInputStream(bytes.toByteArray().inputStream()).use { it.extract(dest) }
        return dest
    }
}
