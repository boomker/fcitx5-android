/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.data.pinyin

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.fxboomk.fcitx5.android.daemon.FcitxDaemon
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.concurrent.thread

/** Runs real libime parsing and transactional installation through the app JNI. */
class PinyinDictionaryImportTest {
    @Test fun listingDuringAnotherScreensToggleSeesTheCommittedFile() = withImports { prefix, _ ->
        val name = "${prefix}toggle"
        val dictionary = PinyinDictManager.importFromInputStream(
            "词库 ci'ku 0\n".byteInputStream(), "$name.txt"
        ).getOrThrow()
        val started = CountDownLatch(1)
        val listing = FutureTask {
            started.countDown()
            PinyinDictManager.listDictionaries().single { it.name == name }
        }
        synchronized(PinyinDictionaryTransfer) {
            thread { listing.run() }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            assertThrows(TimeoutException::class.java) { listing.get(250, TimeUnit.MILLISECONDS) }
            dictionary.disable()
        }
        assertFalse(dictionary.isEnabled)
        assertEquals(dictionary.file, listing.get(5, TimeUnit.SECONDS).file)
    }

    @Test fun htmlDisguisedAsBinaryOrTextAndEmptyTextAreRejectedWithoutInstalling() = withImports { prefix, _ ->
        listOf(
            "html.dict" to "<html><body>server error</body></html>",
            "html.txt" to "<html><body>server error</body></html>",
            "empty.txt" to "\n\n",
            "invalid.txt" to "bad invalid_pinyin 0\n"
        ).forEach { (suffix, content) ->
            val name = "$prefix$suffix"
            val result = PinyinDictManager.importFromInputStream(content.byteInputStream(), name)
            assertTrue("$name must fail", result.isFailure)
            assertTrue(PinyinDictManager.listDictionaries().none { it.name == name.substringBeforeLast('.') })
        }
    }

    @Test fun validTextAndBinaryImportAppearImmediatelyAndDuplicatesKeepOriginalBytes() = withImports { prefix, directory ->
        val name = "${prefix}words"
        val result = PinyinDictManager.importFromInputStream("远程测试 yuan'cheng'ce'shi 0\n".byteInputStream(), "$name.txt").getOrThrow()
        val original = result.file.readBytes()
        assertTrue(original.isNotEmpty())
        assertTrue(PinyinDictManager.listDictionaries().any { it.name == name })

        val binaryName = "${prefix}binary"
        val binary = File(directory, "$binaryName.dict").apply { writeBytes(original) }
        val installedBinary = PinyinDictManager.importFromFile(binary).getOrThrow()
        assertArrayEquals(original, installedBinary.file.readBytes())
        assertTrue(PinyinDictManager.listDictionaries().any { it.name == binaryName })

        val duplicate = PinyinDictManager.importFromInputStream("不同 bu'tong 0\n".byteInputStream(), "$name.txt")
        assertTrue(duplicate.exceptionOrNull() is PinyinDictionaryTransfer.DuplicateDictionaryException)
        assertArrayEquals(original, result.file.readBytes())
        result.disable()
        val disabledDuplicate = PinyinDictManager.importFromInputStream("不同 bu'tong 0\n".byteInputStream(), "$name.txt")
        assertTrue(disabledDuplicate.exceptionOrNull() is PinyinDictionaryTransfer.DuplicateDictionaryException)
        assertArrayEquals(original, result.file.readBytes())
        assertFalse(result.isEnabled)
    }

    @Test fun localReplacementKeepsRecommendationAndAliasButInvalidatesOriginalHash() = withImports { prefix, _ ->
        val name = "${prefix}recommended"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = PinyinDictionaryMetadataStore(File(context.noBackupFilesDir, "pinyin-dictionary-metadata"))
        val source = PinyinDictionaryMetadata.Source.Recommendation("moegirl", 12, "a".repeat(64))
        val initial = PinyinDictManager.importFromInputStream(
            "旧词条 jiu'ci'tiao 0\n".byteInputStream(), "$name.txt"
        ).getOrThrow()
        try {
            store.write(name, PinyinDictionaryMetadata(source, "推荐别名"))
            val replaced = PinyinDictManager.importFromInputStream(
                "本地词条 ben'di'ci'tiao 0\n".byteInputStream(), "$name.txt", name
            ) {}.getOrThrow()
            val expected = PinyinDictionaryMetadata(source.copy(sha256 = ""), "推荐别名")
            assertEquals(expected, replaced.metadata)
            assertEquals(expected, store.read(name))
        } finally {
            PinyinDictManager.delete(initial)
        }
    }

    @Test fun importedDictionaryExportsTextAndReportsWriteFailures() = withImports { prefix, directory ->
        val installed = PinyinDictManager.importFromInputStream(
            "远程测试 yuan'cheng'ce'shi 0\n".byteInputStream(), "${prefix}roundtrip.txt"
        ).getOrThrow()
        val exported = File(directory, "export.txt")
        installed.toTextDictionary(exported)
        assertEquals("远程测试 yuan'cheng'ce'shi 0", exported.readLines().single())
        assertThrows(Exception::class.java) {
            PinyinDictManager.pinyinDictConv(installed.file.path, directory.path, PinyinDictManager.MODE_BIN_TO_TXT)
        }
    }

    @Test fun nativeConversionRejectsNoEntriesBeforeTouchingDestination() = withImports { _, directory ->
        val source = File(directory, "empty.txt").apply { writeText("not_a_dictionary\n") }
        val destination = File(directory, "kept.dict").apply { writeText("keep original") }
        assertThrows(Exception::class.java) {
            PinyinDictManager.pinyinDictConv(source.path, destination.path, PinyinDictManager.MODE_TXT_TO_BIN)
        }
        assertEquals("keep original", destination.readText())
    }

    private fun withImports(block: (String, File) -> Unit) {
        val connection = FcitxDaemon.connect(CLIENT)
        runBlocking { connection.runOnReady { } }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefix = "remote_import_regression_${System.nanoTime()}_"
        val directory = File(context.cacheDir, prefix).apply { mkdirs() }
        try { block(prefix, directory) }
        finally {
            PinyinDictManager.listDictionaries().filter { it.name.startsWith(prefix) }.forEach { it.file.delete() }
            directory.deleteRecursively()
            FcitxDaemon.disconnect(CLIENT)
        }
    }

    companion object { private const val CLIENT = "PinyinDictionaryImportTest" }
}
