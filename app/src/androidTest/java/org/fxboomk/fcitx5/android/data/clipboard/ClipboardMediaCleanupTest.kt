/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.data.clipboard

import android.content.Context
import androidx.core.content.FileProvider
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.fxboomk.fcitx5.android.data.clipboard.db.ClipboardDao
import org.fxboomk.fcitx5.android.data.clipboard.db.ClipboardDatabase
import org.fxboomk.fcitx5.android.data.clipboard.db.ClipboardEntry
import org.fxboomk.fcitx5.android.data.prefs.ManagedPreference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class ClipboardMediaCleanupTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val files = mutableListOf<File>()

    @Test
    fun trimDeletesOnlyExpiredCopiesAndKeepsManualDeletionUndoable() = withDatabase { dao ->
        val pending = cacheFile()
        val expired = cacheFile()
        val recent = cacheFile()
        val pendingId = dao.insert(pending.entry(1)).toInt()
        val expiredId = dao.insert(expired.entry(2))
        val recentId = dao.insert(recent.entry(3))
        ClipboardManager.delete(pendingId)

        ClipboardManager.importRemoteEntry("trigger trim")

        assertNull(dao.get(expiredId))
        assertFalse(expired.exists())
        assertNotNull(dao.get(recentId))
        assertTrue(recent.exists())
        assertTrue(pending.exists())
        ClipboardManager.undoDelete(pendingId)
        assertNotNull(dao.get(pendingId))
        assertTrue(pending.exists())
    }

    @Test
    fun loweringLimitToZeroCleansMultipleCopiesWithoutANewInsertion() = withDatabase { dao ->
        val first = cacheFile()
        val second = cacheFile()
        val pinned = cacheFile()
        dao.insert(first.entry(1))
        dao.insert(second.entry(2))
        dao.insert(pinned.entry(3).copy(pinned = true))
        val limit = field("mediaLimitPref").get(ClipboardManager) as ManagedPreference.PInt
        @Suppress("UNCHECKED_CAST")
        val listener = field("limitListener").get(ClipboardManager) as ManagedPreference.OnChangeListener<Int>

        limit.setValue(0)
        listener.onChange(limit.key, 0)
        ClipboardManager.coroutineContext[Job]?.children?.toList()?.joinAll()

        assertEquals(1, ClipboardManager.itemCount)
        assertFalse(first.exists())
        assertFalse(second.exists())
        assertTrue(pinned.exists())
    }

    @Test
    fun trimKeepsSharedCopyUntilLastActiveReferenceIsPermanentlyDeleted() = withDatabase { dao ->
        val shared = cacheFile()
        val expiredId = dao.insert(shared.entry(1))
        val retainedId = dao.insert(shared.entry(2).copy(pinned = true, source = ClipboardEntry.SOURCE_REMOTE)).toInt()
        val recentId = dao.insert(cacheFile().entry(3).copy(pinned = true)).toInt()

        ClipboardManager.unpin(recentId)

        assertNull(dao.get(expiredId))
        assertNotNull(dao.get(retainedId))
        assertTrue(shared.exists())
        ClipboardManager.delete(dao.insert(shared.entry(4)).toInt())
        ClipboardManager.realDelete()
        assertTrue(shared.exists())
        ClipboardManager.delete(retainedId)
        assertTrue(shared.exists())
        ClipboardManager.realDelete()
        assertFalse(shared.exists())
    }

    @Test
    fun trimKeepsCopySharedWithAnUndoableDeletion() = withDatabase { dao ->
        val shared = cacheFile()
        val pendingId = dao.insert(shared.entry(1)).toInt()
        val expiredId = dao.insert(shared.entry(2).copy(source = ClipboardEntry.SOURCE_REMOTE))
        dao.insert(cacheFile().entry(3))
        ClipboardManager.delete(pendingId)

        ClipboardManager.importRemoteEntry("trigger trim")

        assertNull(dao.get(expiredId))
        ClipboardManager.undoDelete(pendingId)
        assertNotNull(dao.get(pendingId))
        assertTrue(shared.exists())
    }

    @Test
    fun nukeRemovesActivePinnedAndSoftDeletedCopiesOnly() = withDatabase { dao ->
        val active = cacheFile()
        val pinned = cacheFile()
        val pending = cacheFile()
        val unrelated = cacheFile()
        dao.insert(active.entry(1))
        dao.insert(pinned.entry(2).copy(pinned = true))
        ClipboardManager.delete(dao.insert(pending.entry(3)).toInt())

        ClipboardManager.nukeTable()

        assertEquals(0, ClipboardManager.itemCount)
        assertEquals(0, dao.itemCount())
        assertTrue(dao.getDeletedMediaEntries().isEmpty())
        assertFalse(active.exists())
        assertFalse(pinned.exists())
        assertFalse(pending.exists())
        assertTrue(unrelated.exists())
    }

    private fun cacheFile() = File(context.cacheDir, "clipboard_shared/${UUID.randomUUID()}.png").apply {
        files.add(this)
        parentFile?.mkdirs()
        writeText("clipboard test")
    }

    private fun File.entry(timestamp: Long) = ClipboardEntry(
        text = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", this).toString(),
        timestamp = timestamp,
        type = "image/png"
    )

    private fun field(key: String) = ClipboardManager::class.java.getDeclaredField(key).apply { isAccessible = true }

    private fun withDatabase(block: suspend (ClipboardDao) -> Unit) = runBlocking {
        // Isolate nukeTable and the media limit from the user's clipboard and settings.
        val database = Room.inMemoryDatabaseBuilder(context, ClipboardDatabase::class.java).build()
        val name = "clipboard-media-test-${UUID.randomUUID()}"
        val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        val mutex = field("mutex").get(ClipboardManager) as Mutex
        ClipboardManager.coroutineContext[Job]?.children?.toList()?.joinAll()
        val originals = mutex.withLock {
            listOf("clbDb", "clbDao", "mediaLimitPref", "itemCount").map(::field)
                .associateWith { it.get(ClipboardManager) }
        }
        try {
            mutex.withLock {
                field("clbDb").set(ClipboardManager, database)
                field("clbDao").set(ClipboardManager, database.clipboardDao())
                field("mediaLimitPref").set(ClipboardManager, ManagedPreference.PInt(prefs, "media", 1))
            }
            block(database.clipboardDao())
        } finally {
            ClipboardManager.coroutineContext[Job]?.children?.toList()?.joinAll()
            mutex.withLock { originals.forEach { (field, value) -> field.set(ClipboardManager, value) } }
            database.close()
            context.deleteSharedPreferences(name)
            files.forEach { it.delete() }
        }
    }
}
