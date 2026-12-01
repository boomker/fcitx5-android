/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.data.clipboard

import android.content.Context
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.fxboomk.fcitx5.android.data.clipboard.db.ClipboardDatabase
import org.fxboomk.fcitx5.android.data.prefs.ManagedPreference
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class ClipboardKeywordsDatabaseTest {
    @Test fun storesDeduplicatesDeletesAndRestoresKeywords() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, ClipboardDatabase::class.java).build()
        val name = "keyword-test-${UUID.randomUUID()}"
        val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        fun field(name: String) = ClipboardManager::class.java.getDeclaredField(name).apply { isAccessible = true }
        val mutex = field("mutex").get(ClipboardManager) as Mutex
        ClipboardManager.coroutineContext[Job]?.children?.toList()?.joinAll()
        val originals = mutex.withLock {
            listOf("clbDb", "clbDao", "localLimitPref", "remoteLimitPref", "itemCount", "lastEntry")
                .map(::field).associateWith { it.get(ClipboardManager) }.also {
                    field("clbDb").set(ClipboardManager, database)
                    field("clbDao").set(ClipboardManager, database.clipboardDao())
                    field("lastEntry").set(ClipboardManager, null)
                    field("localLimitPref").set(ClipboardManager, ManagedPreference.PInt(prefs, "local", 50))
                    field("remoteLimitPref").set(ClipboardManager, ManagedPreference.PInt(prefs, "remote", 50))
                }
        }
        try {
            val text = "联系 foo@example.com，电话 13812345678，网址 https://example.com"
            ClipboardManager.importRemoteEntry(text, timestamp = 1000)
            ClipboardManager.importRemoteEntry(text, timestamp = 2000)
            val dao = database.clipboardDao()
            val keywords = dao.searchTextEntriesBySource(ClipboardKeywords.SOURCE, "")
            assertEquals(setOf("foo@example.com", "13812345678", "https://example.com"), keywords.map { it.text }.toSet())
            assertTrue(keywords.all { it.timestamp == 2000L })
            assertEquals(4, dao.itemCount())
            assertEquals(3, ClipboardManager.search("", ClipboardSearchCategory.Keywords).entries.size)
            val ids = ClipboardManager.deleteAll(ClipboardCategory.Keywords)
            assertEquals(3, ids.size)
            assertEquals(1, dao.itemCount())
            ClipboardManager.undoDelete(*ids)
            assertEquals(4, dao.itemCount())
            ClipboardManager.importRemoteEntry("验证码 987654", sensitive = true)
            assertTrue(dao.find("987654", true, ClipboardKeywords.SOURCE)!!.sensitive)
            ClipboardManager.importRemoteEntry("content://example/12345", type = "image/png")
            assertNull(dao.find("12345", false, ClipboardKeywords.SOURCE))
            assertNull(ClipboardManager.lastEntry)
        } finally {
            ClipboardManager.coroutineContext[Job]?.children?.toList()?.joinAll()
            mutex.withLock { originals.forEach { (field, value) -> field.set(ClipboardManager, value) } }
            database.close()
            context.deleteSharedPreferences(name)
        }
    }
}
