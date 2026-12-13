/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2024-2026 Fcitx5 for Android Contributors
 */

package org.fxboomk.fcitx5.android.utils

import java.io.File
import java.io.InputStream
import java.nio.charset.Charset
import java.util.zip.ZipInputStream

/**
 * @return all extracted files in zip file (including subdirectories)
 */
fun ZipInputStream.extract(destDir: File): List<File> {
    var entry = nextEntry
    val canonicalDest = destDir.canonicalPath
    while (entry != null) {
        val dest = File(destDir, entry.name).canonicalFile
        if (dest.path != canonicalDest && !dest.path.startsWith(canonicalDest + File.separator)) {
            throw SecurityException("ZIP entry escapes destination: ${entry.name}")
        }
        if (entry.isDirectory) {
            dest.mkdirs()
        } else {
            dest.parentFile?.mkdirs()
            require(!dest.exists()) { "Duplicate ZIP entry: ${entry.name}" }
            dest.outputStream().use {
                if (dest.parentFile?.name == "lua-plugins") copyBoundedTo(it, 256 * 1024L)
                else copyTo(it)
            }
        }
        entry = nextEntry
    }
    // Return all files recursively (not just top-level)
    return destDir.walkTopDown().filter { it.isFile }.toList()
}

fun zipInputStream(src: InputStream, charset: Charset? = null): ZipInputStream {
    return if (charset != null) ZipInputStream(src, charset) else ZipInputStream(src)
}
