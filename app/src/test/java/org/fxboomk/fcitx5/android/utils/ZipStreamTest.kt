/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fxboomk.fcitx5.android.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class ZipStreamTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun createsMissingParentDirectoriesAndReturnsAllFiles() {
        val dest = temporaryFolder.newFolder("backup")

        val extracted = extract(dest, "external/nested/data.txt" to "data", "metadata.json" to "{}")

        assertEquals("data", File(dest, "external/nested/data.txt").readText())
        assertEquals(
            setOf("external/nested/data.txt", "metadata.json"),
            extracted.map { it.relativeTo(dest).invariantSeparatorsPath }.toSet()
        )
    }

    @Test
    fun acceptsNestedDirectoryEntriesBeforeTheirParents() {
        val dest = temporaryFolder.newFolder("backup")

        extract(dest, "external/nested/" to "", "external/" to "", "external/nested/data.txt" to "data")

        assertEquals("data", File(dest, "external/nested/data.txt").readText())
    }

    @Test
    fun rejectsFileTraversalIntoSiblingWithMatchingPrefix() {
        val dest = temporaryFolder.newFolder("backup")
        val sibling = temporaryFolder.newFolder("backup-other")

        assertThrows(SecurityException::class.java) {
            extract(dest, "../backup-other/data.txt" to "outside")
        }

        assertFalse(File(sibling, "data.txt").exists())
    }

    @Test
    fun rejectsDirectoryTraversalBeforeCreatingDirectories() {
        val dest = temporaryFolder.newFolder("backup")

        assertThrows(SecurityException::class.java) {
            extract(dest, "../outside/nested/" to "")
        }

        assertFalse(File(temporaryFolder.root, "outside").exists())
    }

    @Test
    fun acceptsNormalizedPathsThatStayInsideDestination() {
        val dest = temporaryFolder.newFolder("backup")

        extract(dest, "./" to "", "external/../metadata.json" to "{}")

        assertEquals("{}", File(dest, "metadata.json").readText())
    }

    private fun extract(dest: File, vararg entries: Pair<String, String>): List<File> {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            entries.forEach { (name, content) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
        }
        return ZipInputStream(bytes.toByteArray().inputStream()).use { it.extract(dest) }
    }
}
