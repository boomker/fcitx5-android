/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.config.rimeupdate

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class RimeSchemeTransactionTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun deploySeesCompleteBatchAndFailureRestoresOriginals() {
        val root = temp.newFolder().canonicalFile
        val payload = temp.newFolder().canonicalFile
        val original = File(root, "old.yaml").apply { writeText("old") }
        val added = File(root, "nested/new.yaml")
        File(payload, "old.yaml").writeText("updated")
        File(payload, "nested").mkdir()
        File(payload, "nested/new.yaml").writeText("new")
        var attempts = 0
        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                RimeSchemeTransaction.install(root, payload) {
                    attempts++
                    assertEquals("updated", original.readText())
                    assertEquals("new", added.readText())
                    error("Deployment failed")
                }
            }
        }
        assertEquals(1, attempts)
        assertEquals("old", original.readText())
        assertFalse(added.exists())
        runBlocking { RimeSchemeTransaction.install(root, payload) { attempts++ } }
        assertEquals(2, attempts)
        assertEquals("updated", original.readText())
        assertEquals("new", added.readText())
        assertFalse(RimeSchemeTransaction.recover(root))
    }

    @Test fun recoveryIsRepeatableAndLeavesUnrelatedDataAlone() {
        val root = temp.newFolder().canonicalFile
        val tx = File(root, ".rime-custom-update").apply { mkdir() }
        File(tx, "owner").writeText("fcitx5-android-rime-update-v1")
        File(tx, "old").mkdir()
        File(tx, "old/base.yaml").writeText("original")
        File(tx, "journal.json").writeText(
            """[{"path":"base.yaml","existed":true},{"path":"new.yaml","existed":false}]"""
        )
        File(root, "base.yaml").writeText("replacement")
        File(root, "new.yaml").writeText("new")
        File(root, "user.yaml").writeText("private")
        assertTrue(RimeSchemeTransaction.recover(root))
        assertFalse(RimeSchemeTransaction.recover(root))
        assertEquals("original", File(root, "base.yaml").readText())
        assertFalse(File(root, "new.yaml").exists())
        assertEquals("private", File(root, "user.yaml").readText())
    }

    @Test fun refusesLinksAndPrivateMetadataBeforeInstalling() {
        val root = temp.newFolder().canonicalFile
        val outside = temp.newFolder().canonicalFile
        Files.createSymbolicLink(File(root, "lua").toPath(), outside.toPath())
        for (path in listOf("lua/script.lua", ".profile-id", "user.yaml", "sync/x", "default.userdb/db")) {
            val payload = temp.newFolder().canonicalFile
            File(payload, path).apply { parentFile!!.mkdirs(); writeText("update") }
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { RimeSchemeTransaction.install(root, payload) { fail() } }
            }
        }
        assertTrue(outside.list()!!.isEmpty())
    }
}
