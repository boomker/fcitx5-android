/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.data.pinyin

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class RecommendedPinyinDictionaryTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun indexFindsNewestVersionForExactPackage() {
        assertEquals(listOf("moegirl", "wikipedia", "wikisource"), RecommendedPinyinDictionary.entries.map { it.alias })
        val dictionary = RecommendedPinyinDictionary.Wikipedia
        val hash = "a".repeat(64)
        fun release(version: Int) = """{
            "manifest":{"versionCode":$version},
            "file":{"name":"/${dictionary.packageName}-$version-release.apk","sha256":"$hash","size":35823874}
        }"""
        val index = """{"packages":{"${dictionary.packageName}":{"versions":{"new":${release(20261018)},"old":${release(20260416)}}}}}"""
        val result = dictionary.latestRelease(index)
        assertEquals(20261018L, result.version)
        assertEquals("${dictionary.packageName}-20261018-release.apk", result.apkName)
        assertEquals("fdroid-pinyin_zhwiki", dictionary.stableName)
        assertThrows(IOException::class.java) { dictionary.latestRelease(index.replace("/${dictionary.packageName}-", "/../")) }
    }

    @Test fun batchSharesAnIndexAndContinuesAfterAMissingPackage() {
        var requests = 0
        val selected = RecommendedPinyinDictionary.entries
        val index = RecommendedPinyinDictionary.BatchIndex {
            requests++
            val hash = "a".repeat(64)
            val packages = selected.drop(1).joinToString { dictionary ->
                val id = dictionary.packageName
                """"$id":{"versions":{"current":{"manifest":{"versionCode":7},
                    "file":{"name":"/$id-7.apk","sha256":"$hash","size":10}}}}"""
            }
            """{"packages":{$packages}}"""
        }
        assertEquals(0, requests)
        assertThrows(IOException::class.java) { index.release(selected.first()) }
        selected.drop(1).forEach { assertEquals(7L, index.release(it).version) }
        assertEquals(1, requests)
    }

    @Test fun extractionUsesExactAssetDirectoryAndRejectsWrongHashOrMultipleDictionaries() {
        val dictionary = RecommendedPinyinDictionary.Moegirl
        val apk = temporary.newFile("package.apk")
        val dest = File(temporary.root, "extracted.dict")
        val assets = RecommendedPinyinDictionary.ASSETS
        fun makeApk(vararg names: String): RecommendedPinyinDictionary.Release {
            ZipOutputStream(apk.outputStream()).use { zip ->
                names.forEach { name ->
                    zip.putNextEntry(ZipEntry(name))
                    zip.write("sample dictionary".toByteArray())
                    zip.closeEntry()
                }
            }
            val hash = MessageDigest.getInstance("SHA-256").digest(apk.readBytes()).joinToString("") { "%02x".format(it) }
            return RecommendedPinyinDictionary.Release(20261024, apk.name, apk.length(), hash)
        }
        val release = makeApk("${assets}20261024.dict", "${assets}../outside.dict", "assets/other.dict")
        dictionary.extractDictionary(apk, release, dest)
        assertEquals("sample dictionary", dest.readText())
        assertTrue(dest.delete())
        assertThrows(IOException::class.java) { dictionary.extractDictionary(apk, release.copy(sha256 = "0".repeat(64)), dest) }
        assertThrows(IOException::class.java) { dictionary.extractDictionary(apk, release.copy(size = apk.length() + 1), dest) }
        assertFalse(dest.exists())
        val missing = makeApk("${assets}sub/other.dict", "assets/other.dict")
        assertThrows(IOException::class.java) { dictionary.extractDictionary(apk, missing, dest) }
        assertFalse(dest.exists())
        val multiple = makeApk("${assets}20261024.dict", "${assets}20260101.dict")
        assertThrows(IOException::class.java) { dictionary.extractDictionary(apk, multiple, dest) }
        assertFalse(dest.exists())

        // Cancellation during the uniqueness scan must happen before opening the destination.
        val many = makeApk("${assets}20261024.dict", *Array(100) { "res/file$it" })
        var checks = 0
        assertThrows(CancellationException::class.java) {
            dictionary.extractDictionary(apk, many, dest) {
                if (++checks == 10) throw CancellationException("cancelled")
            }
        }
        assertFalse(dest.exists())
    }
}
