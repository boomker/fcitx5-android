/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.utils

import android.net.Uri
import androidx.core.content.FileProvider
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipboardUriStoreDeletionTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun deletesOnlyTheClipboardSharedFileReferencedByItsFileProviderUri() {
        val file = File(
            context.cacheDir,
            "clipboard_shared/${UUID.randomUUID()}.bin"
        ).apply {
            parentFile?.mkdirs()
            writeText("clipboard cache test")
        }
        val uri = FileProvider.getUriForFile(
            context,
            context.packageName + ".fileprovider",
            file
        )

        try {
            assertTrue(file.exists())
            assertTrue(ClipboardUriStore.deleteClipboardCacheFile(context, uri.toString()))
            assertFalse(file.exists())
        } finally {
            file.delete()
        }
    }

    @Test
    fun refusesAFileOutsideTheClipboardCacheProvider() {
        val file = File(context.cacheDir, "${UUID.randomUUID()}.bin").apply {
            writeText("must remain")
        }

        try {
            assertFalse(ClipboardUriStore.deleteClipboardCacheFile(context, Uri.fromFile(file).toString()))
            assertTrue(file.exists())
        } finally {
            file.delete()
        }
    }
}
