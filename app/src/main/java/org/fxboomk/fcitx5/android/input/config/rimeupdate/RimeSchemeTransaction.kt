/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.config.rimeupdate

import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.fxboomk.fcitx5.android.input.config.rimeupdate.RimeSchemePayload.child

/** Keep the originals until the engine has finished deploying the complete batch. */
internal object RimeSchemeTransaction {
    private const val DIRECTORY = ".rime-custom-update"
    private const val OWNER = "fcitx5-android-rime-update-v1"
    private const val MAX_JOURNAL = 8 * 1024 * 1024

    @Serializable
    private data class Entry(val path: String, val existed: Boolean)

    fun write(file: File, text: String) {
        val tmp = File.createTempFile("pending", null, file.parentFile)
        try {
            tmp.outputStream().use {
                it.write(text.toByteArray())
                it.fd.sync()
            }
            check(tmp.renameTo(file))
        } finally {
            tmp.delete()
        }
    }

    private fun copy(source: File, target: File) {
        check(target.parentFile!!.isDirectory || target.parentFile!!.mkdirs())
        target.outputStream().use { out ->
            source.inputStream().use { it.copyTo(out) }
            out.fd.sync()
        }
    }

    // Remove the manifest first. A crash while cleaning up must never replay a committed batch.
    private fun discard(tx: File) {
        val journal = child(tx, "journal.json")
        if (journal.exists()) check(journal.delete())
        check(tx.deleteRecursively())
    }

    fun recover(root: File): Boolean {
        val tx = child(root, DIRECTORY)
        if (!tx.exists()) return false
        val owner = child(tx, "owner")
        require(owner.isFile && owner.length() == OWNER.length.toLong() && owner.readText() == OWNER)
        val journal = child(tx, "journal.json")
        if (!journal.exists()) {
            discard(tx)
            return false
        }
        require(journal.isFile && journal.length() in 1..MAX_JOURNAL.toLong())
        val entries = Json.decodeFromString<List<Entry>>(journal.readText())
        require(entries.size in 1..RimeSchemePayload.MAX_ENTRIES)
        entries.forEach { entry ->
            require(RimeSchemePayload.resource(entry.path))
            val file = child(root, entry.path)
            require(!file.exists() || file.isFile)
            if (entry.existed) require(child(tx, "old/${entry.path}").isFile)
        }
        entries.asReversed().forEach { entry ->
            val file = child(root, entry.path)
            if (entry.existed) {
                val pending = child(tx, "restore.pending")
                copy(child(tx, "old/${entry.path}"), pending)
                check(pending.renameTo(file))
            } else if (file.exists()) check(file.delete())
        }
        discard(tx)
        return true
    }

    suspend fun install(root: File, payload: File, deploy: suspend () -> Unit) {
        require(root.isDirectory && payload.isDirectory)
        recover(root)
        val entries = payload.walkTopDown().filter { it.isFile }.map { file ->
            val path = file.relativeTo(payload).invariantSeparatorsPath
            require(RimeSchemePayload.resource(path))
            val target = child(root, path)
            require(!target.exists() || target.isFile)
            var parent = target.parentFile!!
            while (parent != root) {
                require(!parent.exists() || parent.isDirectory)
                parent = parent.parentFile!!
            }
            Entry(path, target.exists())
        }.toList()
        require(entries.size in 1..RimeSchemePayload.MAX_ENTRIES)
        val manifest = Json.encodeToString(entries)
        require(manifest.toByteArray().size <= MAX_JOURNAL)
        val needed = entries.sumOf { File(payload, it.path).length() + File(root, it.path).length() }
        requireSpace(root, needed)
        val tx = child(root, DIRECTORY)
        check(tx.mkdir())
        try {
            write(child(tx, "owner"), OWNER)
            entries.forEach { entry ->
                if (entry.existed) copy(child(root, entry.path), child(tx, "old/${entry.path}"))
                copy(child(payload, entry.path), child(tx, "new/${entry.path}"))
            }
            val journal = child(tx, "journal.json")
            write(journal, manifest)
            entries.forEach { entry ->
                val target = child(root, entry.path)
                check(target.parentFile!!.isDirectory || target.parentFile!!.mkdirs())
                check(child(tx, "new/${entry.path}").renameTo(target))
            }
            deploy()
            check(journal.delete())
        } catch (error: Throwable) {
            runCatching { recover(root) }.onFailure { error.addSuppressed(it) }
            throw error
        }
        runCatching { discard(tx) }
    }
}
