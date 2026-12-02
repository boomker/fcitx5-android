/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.config

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

/** Extracts a Rime package without allowing archive paths to leave the target profile. */
object RimeProfileArchiveImporter {
    private const val MAX_ENTRIES = 4096
    private const val MAX_ENTRY_BYTES = 256L * 1024 * 1024
    private const val MAX_TOTAL_BYTES = 512L * 1024 * 1024

    /** Returns the number of file entries extracted. The input stream is closed. */
    fun extract(input: InputStream, destination: File): Int {
        require(destination.isDirectory) { "Rime profile directory does not exist" }
        val canonicalDestination = destination.canonicalFile
        val staging = File(canonicalDestination, ".rime-import-${UUID.randomUUID()}")
        if (!staging.mkdir()) throw IOException("Could not create ZIP staging directory")
        try {
            val fileCount = extractEntries(input, staging)
            val wrapper = staging.listFiles().orEmpty().singleOrNull()?.takeIf { directory ->
                directory.isDirectory && directory.listFiles().orEmpty().any {
                    it.isFile && (it.name == "default.yaml" ||
                        it.name == "default.custom.yaml" || it.name.endsWith(".schema.yaml"))
                }
            }
            val sourceRoot = wrapper ?: staging
            // Validate every final path before merging, including metadata exposed by unwrapping.
            val entries = sourceRoot.walkTopDown().drop(1).map { source ->
                val name = source.relativeTo(sourceRoot).invariantSeparatorsPath
                val target = resolveTarget(canonicalDestination, ZipEntry(name))
                require(target != staging && !target.path.startsWith(staging.path + File.separator)) {
                    "ZIP entry conflicts with staging directory"
                }
                if (target.exists() && target.isDirectory != source.isDirectory) {
                    throw IOException("ZIP entry conflicts with an existing file or directory")
                }
                source to target
            }.toList()
            entries.forEach { (source, target) ->
                if (source.isDirectory) {
                    if (!target.isDirectory && !target.mkdirs() && !target.isDirectory) {
                        throw IOException("Could not create ZIP directory")
                    }
                } else {
                    source.copyTo(target, overwrite = true)
                }
            }
            return fileCount
        } finally {
            staging.deleteRecursively()
        }
    }

    private fun extractEntries(input: InputStream, destination: File): Int {
        var entryCount = 0
        var fileCount = 0
        var totalBytes = 0L
        ZipInputStream(input).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (++entryCount > MAX_ENTRIES) {
                    throw IOException("ZIP archive contains too many entries")
                }
                val target = resolveTarget(destination, entry)
                if (entry.isDirectory) {
                    if (target.exists() && !target.isDirectory) {
                        throw IOException("ZIP directory conflicts with a file")
                    }
                    if (!target.isDirectory && !target.mkdirs() && !target.isDirectory) {
                        throw IOException("Could not create ZIP directory")
                    }
                } else {
                    val declaredSize = entry.size
                    if (declaredSize > MAX_ENTRY_BYTES) {
                        throw IOException("ZIP entry is too large")
                    }
                    val parent = target.parentFile
                        ?: throw IOException("ZIP entry has no parent directory")
                    if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) {
                        throw IOException("Could not create ZIP entry directory")
                    }
                    if (target.exists() && target.isDirectory) {
                        throw IOException("ZIP file conflicts with a directory")
                    }
                    target.outputStream().use { output ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        var entryBytes = 0L
                        while (true) {
                            val read = zip.read(buffer)
                            if (read < 0) break
                            entryBytes += read
                            totalBytes += read
                            if (entryBytes > MAX_ENTRY_BYTES || totalBytes > MAX_TOTAL_BYTES) {
                                throw IOException("ZIP archive is too large")
                            }
                            output.write(buffer, 0, read)
                        }
                    }
                    fileCount++
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
        return fileCount
    }

    private fun resolveTarget(destination: File, entry: ZipEntry): File {
        val name = entry.name
        require(name.isNotEmpty() && name != ".") { "ZIP entry has an invalid name" }
        require(!name.startsWith('/') && !name.startsWith('\\')) {
            "ZIP entry is absolute"
        }
        require(!name.contains('\\') && !name.contains('\u0000')) {
            "ZIP entry has an invalid separator"
        }
        require(!DRIVE_PREFIX.matches(name)) { "ZIP entry has a drive prefix" }
        require(name.split('/').none { it == ".." }) { "ZIP entry escapes destination" }
        val target = File(destination, name).canonicalFile
        require(target.path == destination.path ||
            target.path.startsWith(destination.path + File.separator)) {
            "ZIP entry escapes destination"
        }
        require(target != File(destination, ".display-name") &&
            target != File(destination, ".profile-id")) {
            "ZIP entry would overwrite profile metadata"
        }
        return target
    }

    private val DRIVE_PREFIX = Regex("^[A-Za-z]:($|/).*")
}
