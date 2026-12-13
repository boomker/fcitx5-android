/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.plugin.lua

import org.fxboomk.fcitx5.android.utils.extract
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class LuaPluginStoreTest {
    @get:Rule val temp = TemporaryFolder()
    private val config get() = temp.root.resolve("config")
    private val dir get() = temp.root.resolve("private/lua-plugins")
    private val manifest get() = dir.resolve("active.tsv")
    private val validated = mutableListOf<String>()
    private val store get() = LuaPluginStore(config, dir) { id, bytes ->
        validated += id
        if ("invalid" in bytes.decodeToString()) "registration failed" else ""
    }
    private val date = LuaPlugin.Date.id
    private val displayIds = listOf("pinyin.date", "pinyin.time", "pinyin.timestamp", "pinyin.symbol")
    private fun source(id: String, version: String = "1", body: String = "return 1") = LuaSource.read(
        "-- @id $id\n-- @name 调试\n-- @api 1\n-- @version $version\n-- @author A\n-- @description B\n$body".byteInputStream()
    )
    private fun asset(path: String) = source(path.substringAfterLast('/').removeSuffix(".lua"), "apk").bytes.inputStream()
    private fun entry(id: String) = store.entries(::asset).single { it.id == id }
    private fun readback(expected: String): Boolean {
        val bits = LuaPlugin.entries.joinToString("") {
            if (config.resolve("lua/disabled/${it.id}.disabled").exists()) "0" else "1"
        }
        if (!manifest.exists()) return expected == bits
        val lines = manifest.readLines()
        assertTrue(lines.first().matches(Regex("[a-f0-9]{32}")))
        assertEquals(lines.drop(1).sorted(), lines.drop(1))
        for (row in lines.drop(1)) {
            val (id, digest) = row.split('\t')
            assertTrue(dir.resolve("$id.$digest.lua").isFile)
            assertFalse(config.resolve("lua/disabled/$id.disabled").exists())
        }
        return expected == "$bits:${lines.first()}"
    }

    @Test
    fun strictUtf8HeaderAndSize() {
        val valid = source("A.b_C-9").bytes.decodeToString()
        val metadata = LuaSource.read(valid.byteInputStream()).metadata
        assertEquals(LuaMetadata("A.b_C-9", "调试", "1", "A", "B"), metadata)
        for (bad in listOf("", ".bad", "a/b", "a\\b", "你", "a".repeat(65))) {
            assertThrows(Exception::class.java) { source(bad) }
        }
        for (bad in listOf(
            valid.replace("@api 1", "@api 2"), valid.replace("@name 调试", "@name  "),
            valid.replace("-- @version 1", ""), "-- @id abc\n$valid", "return 1\n$valid", "$valid\u0000",
        )) assertThrows(Exception::class.java) { LuaSource.read(bad.byteInputStream()) }
        assertThrows(IOException::class.java) { LuaSource.read((valid.toByteArray() + 0xff.toByte()).inputStream()) }
        val exact = valid.toByteArray() + ByteArray(LuaSource.MAX_BYTES - valid.toByteArray().size) { 32 }
        assertEquals(LuaSource.MAX_BYTES, LuaSource.read(exact.inputStream()).bytes.size)
        assertThrows(IOException::class.java) { LuaSource.read((exact + 32.toByte()).inputStream()) }
    }

    @Test
    fun builtInRequiresTargetRetainsStateAndExportsEffectiveVersionUntilRestored() {
        val custom = source(date)
        assertThrows(IllegalArgumentException::class.java) { store.install(custom, null, ::readback) }
        assertThrows(IllegalArgumentException::class.java) { store.install(custom, "pinyin.time", ::readback) }
        store.setEnabled(date, false, ::readback)
        store.install(custom, date, ::readback)
        assertFalse(entry(date).enabled)
        assertEquals(1, manifest.readLines().size)
        val token = manifest.readLines().first()
        val sameVersion = source(date, body = "return 2")
        store.install(sameVersion, date, ::readback)
        assertNotEquals(token, manifest.readLines().first())
        assertFalse(dir.resolve(custom.fileName).exists())
        assertArrayEquals(sameVersion.bytes, store.export(date) { error("must not open a newer APK asset") })
        store.setEnabled(date, true, ::readback)
        assertEquals("$date\t${sameVersion.digest}", manifest.readLines().last())
        store.setEnabled(date, false, ::readback)
        assertThrows(IllegalArgumentException::class.java) { store.uninstall(date, ::readback) }
        store.restoreBuiltin(date, ::readback)
        assertFalse(entry(date).enabled)
        assertFalse(entry(date).imported)
        assertArrayEquals(source(date, "apk").bytes, store.export(date, ::asset))
        assertFalse(dir.resolve(sameVersion.fileName).exists())
    }

    @Test
    fun thirdPartyRequiresExplicitReplacementAndPreservesIndependentSwitches() {
        val a = source("alpha")
        val b = source("Beta")
        store.install(a, null, ::readback)
        store.install(b, null, ::readback)
        assertEquals(displayIds + listOf("Beta", "alpha"), store.entries(::asset).map { it.id })
        assertThrows(IllegalArgumentException::class.java) { store.install(a, null, ::readback) }
        assertThrows(IllegalArgumentException::class.java) { store.install(a, b.id, ::readback) }
        assertThrows(IllegalArgumentException::class.java) { store.install(a, "Alpha", ::readback) }
        assertThrows(IllegalArgumentException::class.java) { store.restoreBuiltin(a.id, ::readback) }
        store.setEnabled(a.id, false, ::readback)
        val upgrade = source(a.id, "2")
        store.install(upgrade, a.id, ::readback)
        assertFalse(entry(a.id).enabled)
        assertEquals("2", entry(a.id).metadata?.version)
        assertTrue(entry(b.id).enabled)
        assertEquals(listOf("Beta\t${b.digest}"), manifest.readLines().drop(1))
        store.uninstall(a.id, ::readback)
        assertFalse(config.resolve("lua/disabled/alpha.disabled").exists())
        assertFalse(dir.resolve(upgrade.fileName).exists())
        assertTrue(store.entries(::asset).none { it.id == a.id })
        store.install(a, null, ::readback)
        assertTrue(entry(a.id).enabled)
        store.uninstall(a.id, ::readback)
        store.uninstall(b.id, ::readback)
        assertEquals(1, manifest.readLines().size)
        assertEquals(displayIds, store.entries(::asset).map { it.id })
    }

    @Test
    fun damagedOverrideRemainsManageableWithoutFallingBackToTheAsset() {
        val custom = source(date)
        val healthy = source("healthy")
        store.install(custom, date, ::readback)
        store.install(healthy, null, ::readback)
        val before = manifest.readText()
        dir.resolve(custom.fileName).writeBytes(source(date, "forged").bytes)

        val entries = store.entries { path ->
            check(path != LuaPlugin.Date.assetPath)
            asset(path)
        }
        val broken = entries.single { it.id == date }
        assertTrue(broken.imported && broken.enabled)
        assertEquals(LuaPlugin.Date, broken.builtin)
        assertNull(broken.metadata)
        assertEquals(healthy.metadata, entries.single { it.id == healthy.id }.metadata)
        assertEquals("apk", entries.single { it.id == LuaPlugin.Time.id }.metadata?.version)
        assertThrows(IllegalArgumentException::class.java) { store.export(date, ::asset) }
        assertThrows(IllegalArgumentException::class.java) { snapshot() }
        assertEquals(before, manifest.readText())

        store.restoreBuiltin(date, ::readback)
        assertFalse(entry(date).imported)
        assertArrayEquals(source(date, "apk").bytes, store.export(date, ::asset))
        assertArrayEquals(healthy.bytes, store.export(healthy.id, ::asset))
    }

    @Test
    fun missingThirdPartySourceRequiresConfirmedReplacementAndCanBeUninstalled() {
        val original = source("extra")
        store.install(original, null, ::readback)
        assertTrue(dir.resolve(original.fileName).delete())
        val broken = entry(original.id)
        assertTrue(broken.imported && broken.enabled)
        assertNull(broken.builtin)
        assertNull(broken.metadata)
        assertTrue(store.contains(original.id))
        assertEquals("apk", entry(date).metadata?.version)
        assertThrows(IOException::class.java) { store.export(original.id, ::asset) }
        assertThrows(IOException::class.java) { snapshot() }

        val replacement = source(original.id, "2")
        assertThrows(IllegalArgumentException::class.java) { store.install(replacement, null, ::readback) }
        assertThrows(IllegalArgumentException::class.java) { store.install(replacement, date, ::readback) }
        assertThrows(IllegalArgumentException::class.java) {
            store.install(source(original.id, body = "invalid"), original.id, ::readback)
        }
        store.install(replacement, original.id, ::readback)
        assertEquals(replacement.metadata, entry(original.id).metadata)
        assertArrayEquals(replacement.bytes, store.export(original.id, ::asset))
        assertTrue(dir.resolve(replacement.fileName).delete())
        store.uninstall(original.id, ::readback)
        assertFalse(store.contains(original.id))
        assertEquals(1, manifest.readLines().size)
    }

    @Test
    fun damagedDisabledScriptCannotBeEnabledAndOnlyLocalScriptFailuresAreIsolated() {
        val extra = source("extra")
        store.install(extra, null, ::readback)
        store.setEnabled(extra.id, false, ::readback)
        dir.resolve(extra.fileName).writeText("-- @id extra\n-- @api 1\n")
        val broken = entry(extra.id)
        assertFalse(broken.enabled)
        assertNull(broken.metadata)
        assertThrows(NoSuchElementException::class.java) {
            store.setEnabled(extra.id, true) { error("Unexpected reload") }
        }
        assertEquals(1, manifest.readLines().size)
        assertThrows(IOException::class.java) { store.entries { throw IOException() } }
        store.uninstall(extra.id, ::readback)
        assertFalse(store.contains(extra.id))
        dir.resolve("installed.tsv").writeText("invalid index")
        assertThrows(IllegalArgumentException::class.java) { store.entries(::asset) }
    }

    @Test
    fun validationFailureNeverPublishesAndRejectedOrThrowingReloadRestoresPreviousTokenAndBytes() {
        val custom = source(date)
        assertThrows(IllegalArgumentException::class.java) {
            store.install(source(date, body = "invalid"), date) { error("Unexpected reload") }
        }
        assertFalse(dir.exists())
        val states = mutableListOf<String>()
        assertThrows(IllegalStateException::class.java) {
            store.install(custom, date) { states += it; it == "1111" }
        }
        assertEquals("1111", states.last())
        assertFalse(manifest.exists())
        assertFalse(dir.resolve(custom.fileName).exists())
        store.install(custom, date, ::readback)
        val original = manifest.readText()
        val oldToken = "1111:" + original.substringBefore('\n')
        val upgrade = source(date, "2")
        assertThrows(IllegalStateException::class.java) {
            store.install(upgrade, date) { states += it; it == oldToken }
        }
        assertNotEquals(oldToken, states[states.lastIndex - 1])
        assertEquals(oldToken, states.last())
        assertThrows(IOException::class.java) {
            store.setEnabled(date, false) { if (it == oldToken) readback(it) else throw IOException() }
        }
        assertEquals(original, manifest.readText())
        assertTrue(entry(date).enabled)
        assertArrayEquals(custom.bytes, store.export(date, ::asset))
        assertFalse(dir.resolve(upgrade.fileName).exists())
    }

    private fun snapshot(): File {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use(store::backup)
        val root = temp.newFolder()
        ZipInputStream(bytes.toByteArray().inputStream()).use { it.extract(root) }
        return root
    }

    @Test
    fun backupRestoresDisabledSourcesAndReplacesBothStateAndCatalogUnderFreshToken() {
        val extra = source("extra")
        store.install(source(date), date, ::readback)
        store.install(extra, null, ::readback)
        store.setEnabled(extra.id, false, ::readback)
        store.setEnabled("pinyin.time", false, ::readback)
        val original = manifest.readText()
        val root = snapshot()
        assertFalse(root.resolve("lua-plugins/active.tsv").exists())
        store.uninstall(extra.id, ::readback)
        store.restoreBuiltin(date, ::readback)
        store.setEnabled("pinyin.time", true, ::readback)
        store.setEnabled("pinyin.symbol", false, ::readback)
        store.install(source("other"), null, ::readback)
        validated.clear()
        store.restore(root, ::readback) {}
        assertEquals(setOf(date, extra.id), validated.toSet())
        assertNotEquals(original, manifest.readText())
        assertEquals(original.substringAfter('\n'), manifest.readText().substringAfter('\n'))
        assertArrayEquals(extra.bytes, store.export(extra.id, ::asset))
        assertFalse(entry(extra.id).enabled)
        assertTrue(entry(date).imported)
        assertTrue(entry("pinyin.symbol").enabled)
        assertFalse(entry("pinyin.time").enabled)
        assertTrue(store.entries(::asset).none { it.id == "other" })
    }

    @Test
    fun corruptAndUnvalidatedBackupsNeverReachLiveData() {
        val extra = source("extra")
        store.install(extra, null, ::readback)
        store.setEnabled(extra.id, false, ::readback)
        val original = manifest.readText()
        for (bad in listOf("active.tsv", "../external/data/lua/imeapi/extensions/evil.lua", "../external/Data/LUA/x.so",
            "../external/config/lua/a.lua", extra.fileName, "unreferenced.lua", "installed.tsv")) {
            val root = snapshot()
            val path = root.resolve("lua-plugins/$bad").canonicalFile
            path.parentFile!!.mkdirs()
            path.writeText("tampered")
            assertThrows(Exception::class.java) {
                store.restore(root, { error("Unexpected reload") }) { error("Unexpected live copy") }
            }
            assertEquals(original, manifest.readText())
        }
        val reject = LuaPluginStore(config, dir) { _, _ -> "not safe" }
        assertThrows(IllegalArgumentException::class.java) {
            reject.restore(snapshot(), { error("Unexpected reload") }) { error("Unexpected live copy") }
        }
        assertEquals(original, manifest.readText())
    }

    @Test
    fun failedRestoreOrCopyReinstatesOldSwitchesAndSources() {
        store.install(source(date), date, ::readback)
        val root = snapshot()
        store.restoreBuiltin(date, ::readback)
        store.setEnabled(date, false, ::readback)
        val before = manifest.readText()
        val states = mutableListOf<String>()
        assertThrows(IllegalStateException::class.java) {
            store.restore(root, { states += it; it.startsWith("0111:") }) { error("Unexpected live copy") }
        }
        assertEquals(2, states.size)
        assertEquals("0111:" + before.substringBefore('\n'), states.last())
        assertThrows(IOException::class.java) { store.restore(root, ::readback) { throw IOException() } }
        assertEquals(before, manifest.readText())
        assertFalse(entry(date).enabled)
        assertFalse(entry(date).imported)
    }

    @Test
    fun missingSnapshotFailsClosedAndLegacyBackupWithoutLuaLeavesExistingSettingsAlone() {
        val empty = temp.newFolder()
        store.setEnabled(date, false, ::readback)
        assertThrows(IllegalArgumentException::class.java) {
            store.restore(empty, ::readback, requireSnapshot = true) { error("Unexpected live copy") }
        }
        store.restore(empty, ::readback) {}
        assertFalse(entry(date).enabled)
    }

    @Test
    fun legacyMarkersAreRestoredWithoutCopyingTheRawLuaDirectory() {
        val root = temp.newFolder()
        val disabled = root.resolve("external/config/lua/disabled")
        disabled.mkdirs()
        disabled.resolve("$date.disabled").createNewFile()
        store.restore(root, ::readback) { assertFalse(root.resolve("external/config/lua").exists()) }
        assertFalse(entry(date).enabled)
        assertFalse(manifest.exists())
    }

    @Test
    fun oldThreeBuiltinCatalogAndBackupKeepSwitchesAndOverrides() {
        val custom = source(date)
        store.install(custom, date, ::readback)
        store.setEnabled(date, false, ::readback)
        val index = dir.resolve("installed.tsv")
        val legacy = index.readText().replace("pinyin.timestamp\t-\t1\n", "")
        index.writeText(legacy)
        assertTrue(entry(date).imported)
        assertFalse(entry(date).enabled)
        assertTrue(entry("pinyin.timestamp").enabled)
        val root = snapshot()
        root.resolve("lua-plugins/installed.tsv").writeText(legacy)
        root.resolve("lua-plugins/datetime.tsv").delete()
        store.restoreBuiltin(date, ::readback)
        store.restore(root, ::readback) {}
        assertArrayEquals(custom.bytes, store.export(date, ::asset))
        assertFalse(entry(date).enabled)
        assertTrue(index.readText().contains("pinyin.timestamp\t-\t1\n"))
        index.writeText(legacy.replace("pinyin.time\t-\t1\n", ""))
        assertThrows(IllegalArgumentException::class.java) { store.entries(::asset) }
    }

    @Test
    fun dateTimeChangesReloadUnderFreshTokenAndRollbackEvenWithoutScripts() {
        val file = dir.resolve("datetime.tsv")
        val defaults = LuaDateTime()
        val custom = defaults.copy(dateCode = "", timeCode = "abc", timePrefix = true)
        assertEquals(defaults, store.dateTime())
        assertThrows(IllegalStateException::class.java) {
            store.setDateTime(custom) { it == "1111" }
        }
        assertFalse(file.exists())
        assertFalse(manifest.exists())
        assertFalse(dir.resolve("installed.tsv").exists())
        store.setDateTime(custom) {
            assertEquals(custom, store.dateTime())
            assertTrue(it.startsWith("1111:"))
            readback(it)
        }
        val before = manifest.readText()
        store.setDateTime(custom) { error("Unchanged settings") }
        assertThrows(IOException::class.java) {
            store.setDateTime(defaults) {
                if (manifest.readText() != before) throw IOException()
                readback(it)
            }
        }
        assertEquals(custom, store.dateTime())
        assertEquals(before, manifest.readText())
        store.setDateTime(defaults, ::readback)
        assertNotEquals(before, manifest.readText())
        assertFalse(file.exists())
    }

    @Test
    fun orderOnlyChangesReloadAndRejectedOrderRestoresPreviousTokenAndDisk() {
        store.setEnabled(LuaPlugin.Symbol, false, ::readback)
        val ordered = LuaDateTime(dateOrder = "b0123456789a")
        store.setDateTime(ordered) {
            assertTrue(it.startsWith("1101:"))
            assertEquals(ordered, store.dateTime())
            readback(it)
        }
        val before = manifest.readText()
        val next = ordered.copy(timeOrder = "801234567")
        val seen = mutableListOf<LuaDateTime>()
        assertThrows(IllegalStateException::class.java) {
            store.setDateTime(next) {
                seen += store.dateTime()
                readback(it) && manifest.readText() == before
            }
        }
        assertEquals(listOf(next, ordered), seen)
        assertEquals(before, manifest.readText())
        assertEquals(ordered, store.dateTime())
        store.setDateTime(ordered) { error("Unchanged order") }
    }

    @Test
    fun dateTimeBackupRestoresSettingsAndRollsBackOnInvalidDataOrCopyFailure() {
        val custom = LuaDateTime(
            timestampCode = "", dateMask = "000000000001", timeMask = "001000000",
            dateOrder = "b0123456789a", timeOrder = "801234567",
        )
        store.setDateTime(custom, ::readback)
        val root = snapshot()
        val file = root.resolve("lua-plugins/datetime.tsv")
        assertEquals(custom.encode(), file.readText())
        store.setDateTime(LuaDateTime(), ::readback)
        val before = manifest.readText()
        assertThrows(IOException::class.java) { store.restore(root, ::readback) { throw IOException() } }
        assertEquals(before, manifest.readText())
        assertEquals(LuaDateTime(), store.dateTime())
        store.restore(root, ::readback) {}
        assertEquals(custom, store.dateTime())
        file.writeText(custom.encode().replace("801234567", "001234567"))
        assertThrows(IllegalArgumentException::class.java) {
            store.restore(root, { error("Unexpected reload") }) { error("Unexpected copy") }
        }
        assertEquals(custom, store.dateTime())
    }

    @Test
    fun corruptedDateTimeKeepsCatalogAvailableUntilExplicitReset() {
        val settings = dir.resolve("datetime.tsv")
        settings.parentFile!!.mkdirs()
        val corrupt = "date\torq\t111000000000\ntime\tosj\tbad\t0\ntimestamp\tots\n"
            .toByteArray()
        settings.writeBytes(corrupt)

        val entries = store.entries(::asset)
        assertEquals(displayIds, entries.map { it.id })
        assertTrue(entries.none { it.dateTimeValid || it.shortcut != null })
        assertThrows(IllegalArgumentException::class.java) { store.dateTime() }
        assertThrows(IllegalArgumentException::class.java) {
            ZipOutputStream(ByteArrayOutputStream()).use(store::backup)
        }

        val calls = mutableListOf<String>()
        assertThrows(IllegalStateException::class.java) {
            store.resetDateTime { calls += it; false }
        }
        assertEquals(corrupt.toList(), settings.readBytes().toList())
        assertTrue(entries.none { it.dateTimeValid })

        store.resetDateTime(::readback)
        assertFalse(settings.exists())
        assertTrue(store.entries(::asset).all { it.dateTimeValid })
        assertEquals(LuaDateTime(), store.dateTime())
    }

    @Test
    fun corruptDateTimeBackupIsRejectedBeforeLiveConfigurationChanges() {
        val snapshot = temp.newFolder()
        val directory = snapshot.resolve("lua-plugins")
        directory.mkdirs()
        directory.resolve("installed.tsv").writeText(
            "pinyin.date\t-\t1\npinyin.symbol\t-\t1\npinyin.time\t-\t1\npinyin.timestamp\t-\t1\n"
        )
        directory.resolve("datetime.tsv").writeText("invalid\n")
        assertThrows(IllegalArgumentException::class.java) {
            store.restore(snapshot, { error("Invalid backup reached reload") }) {
                error("Invalid backup reached live copy")
            }
        }
        assertFalse(manifest.exists())
        assertFalse(dir.resolve("installed.tsv").exists())
    }
}
