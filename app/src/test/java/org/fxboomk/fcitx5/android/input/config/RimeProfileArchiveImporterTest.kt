/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.config

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RimeProfileArchiveImporterTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun extractsFilesAndDirectoriesIntoTheProfile() {
        val destination = temporaryFolder.newFolder("profile")
        val archive = zip(
            "default.yaml" to "schema_list: []",
            "custom/user.yaml" to "patch: {}"
        )

        val count = RimeProfileArchiveImporter.extract(
            ByteArrayInputStream(archive),
            destination
        )

        assertEquals(2, count)
        assertEquals("schema_list: []", File(destination, "default.yaml").readText())
        assertEquals("patch: {}", File(destination, "custom/user.yaml").readText())
    }

    @Test
    fun rejectsArchivePathsThatCouldEscapeTheProfile() {
        listOf(
            "/outside.txt",
            "../outside.txt",
            "nested/../../outside.txt",
            "nested\\outside.txt",
            "C:/outside.txt",
            ".display-name",
            "./.display-name",
            ".profile-id",
            "./.profile-id"
        ).forEach { name ->
            val destination = temporaryFolder.newFolder(name.hashCode().toString())

            assertFails {
                RimeProfileArchiveImporter.extract(
                    ByteArrayInputStream(zip(name to "unsafe")),
                    destination
                )
            }
        }
    }

    @Test
    fun extractsASingleRimePackageDirectoryAtTheProfileRoot() {
        val destination = temporaryFolder.newFolder("wrapped-profile")
        val archive = zip(
            "Rime-data/" to "",
            "Rime-data/default.custom.yaml" to "patch: {}",
            "Rime-data/flyhe.schema.yaml" to "schema: {schema_id: flyhe}",
            "Rime-data/lua/helper.lua" to "return {}"
        )

        val count = RimeProfileArchiveImporter.extract(ByteArrayInputStream(archive), destination)

        assertEquals(3, count)
        assertEquals("patch: {}", File(destination, "default.custom.yaml").readText())
        assertEquals("schema: {schema_id: flyhe}", File(destination, "flyhe.schema.yaml").readText())
        assertEquals("return {}", File(destination, "lua/helper.lua").readText())
        assertTrue(!File(destination, "Rime-data").exists())
        assertTrue(destination.listFiles().orEmpty().none { it.name.startsWith(".rime-import-") })
    }

    @Test
    fun rejectsProfileMetadataInsideAWrapperDirectory() {
        listOf(".profile-id", "./.profile-id", ".display-name", "./.display-name")
            .forEachIndexed { index, name ->
                val destination = temporaryFolder.newFolder("wrapped-metadata-$index")
                val identity = File(destination, ".profile-id").apply { writeText("existing-id") }

                assertFails {
                    RimeProfileArchiveImporter.extract(
                        ByteArrayInputStream(zip(
                            "Rime-data/default.yaml" to "schema_list: []",
                            "Rime-data/$name" to "unsafe"
                        )),
                        destination
                    )
                }

                assertEquals("existing-id", identity.readText())
                assertTrue(destination.listFiles().orEmpty().none { it.name.startsWith(".rime-import-") })
            }
    }

    @Test
    fun preservesASingleDirectoryWithoutRootRimeConfiguration() {
        val destination = temporaryFolder.newFolder("lua-profile")

        val count = RimeProfileArchiveImporter.extract(
            ByteArrayInputStream(zip("lua/helper.lua" to "return {}")),
            destination
        )

        assertEquals(1, count)
        assertEquals("return {}", File(destination, "lua/helper.lua").readText())
        assertTrue(!File(destination, "helper.lua").exists())
    }

    @Test
    fun preservesPackagesWithMoreThanOneRootDirectory() {
        val destination = temporaryFolder.newFolder("multiple-root-profile")

        val count = RimeProfileArchiveImporter.extract(
            ByteArrayInputStream(zip(
                "Rime-data/default.yaml" to "schema_list: []",
                "other/readme.txt" to "other data"
            )),
            destination
        )

        assertEquals(2, count)
        assertEquals("schema_list: []", File(destination, "Rime-data/default.yaml").readText())
        assertEquals("other data", File(destination, "other/readme.txt").readText())
        assertTrue(!File(destination, "default.yaml").exists())
    }

    private fun zip(vararg entries: Pair<String, String>): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { output ->
            entries.forEach { (name, contents) ->
                output.putNextEntry(ZipEntry(name))
                if (!name.endsWith('/')) output.write(contents.toByteArray())
                output.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    private fun assertFails(block: () -> Unit) {
        try {
            block()
            throw AssertionError("Expected archive extraction to fail")
        } catch (_: IllegalArgumentException) {
            assertTrue(true)
        }
    }
}
