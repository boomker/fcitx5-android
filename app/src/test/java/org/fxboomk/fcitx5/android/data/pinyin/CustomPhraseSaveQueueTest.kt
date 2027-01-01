/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.data.pinyin

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.fxboomk.fcitx5.android.data.pinyin.customphrase.PinyinCustomPhrase
import org.junit.Assert.*
import org.junit.Test

class CustomPhraseSaveQueueTest {
    private val phrase = PinyinCustomPhrase("HTTP", 1, "超文本传输协议")
    private val retained = PinyinCustomPhrase("other", -1, "保留禁用项")

    @Test
    fun blockedColdReadDoesNotBlockEditingOrPublishAnOlderSnapshot() = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val disk = AtomicReference(arrayOf(retained))
        val observed = CompletableDeferred<List<PinyinCustomPhrase>>()
        val queue = CustomPhraseSaveQueue(scope, {
            val old = disk.get()
            entered.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            old
        }, { disk.set(it); true }, {}, { throw AssertionError(it) })
        try {
            scope.launch { observed.complete(queue.load()!!.toList()) }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val saved = CompletableDeferred<Boolean>()
            scope.launch { saved.complete(queue.save(arrayOf(phrase)).await()) }
            assertTrue(withTimeout(2_000) { saved.await() })
            release.countDown()
            assertEquals(listOf(phrase), withTimeout(5_000) { observed.await() })
        } finally {
            release.countDown()
            scope.cancel()
        }
    }

    @Test
    fun blockedIoKeepsLatestSnapshotReadableAndSerializesDeleteAfterAdd() = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val events = mutableListOf<String>()
        var disk = arrayOf(retained)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val queue = CustomPhraseSaveQueue(scope, { disk }, { snapshot ->
            if (snapshot.contains(phrase)) {
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
            }
            disk = snapshot
            events.add("write:${snapshot.size}")
            true
        }, { events.add("reload:${disk.size}") }, { throw AssertionError(it) })
        try {
            val mutableInput = arrayOf(phrase, retained)
            val added = queue.save(mutableInput)
            mutableInput[0] = retained
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val deleted = queue.save(arrayOf(retained))
            // A newly-created page must see the deletion while disk still has the old data.
            assertEquals(listOf(retained), queue.load()!!.toList())
            assertFalse(deleted.isCompleted)
            release.countDown()
            withTimeout(5_000) { assertTrue(added.await()); assertTrue(deleted.await()) }
            assertEquals(listOf(retained), disk.toList())
            assertEquals(listOf("write:2", "reload:2", "write:1", "reload:1"), events)
        } finally {
            release.countDown()
            scope.cancel()
        }
    }

    @Test
    fun failedWritePreservesDiskAndPendingEditsForRetryWithoutReloading() = runBlocking {
        var disk = arrayOf(phrase, retained)
        var fail = true
        var reloads = 0
        var failures = 0
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val queue = CustomPhraseSaveQueue(scope, { disk }, {
            if (fail) false else { disk = it; true }
        }, { reloads++ }, { failures++ })
        try {
            assertFalse(withTimeout(5_000) { queue.save(arrayOf(retained)).await() })
            assertEquals(listOf(phrase, retained), disk.toList())
            assertEquals(listOf(retained), queue.load()!!.toList())
            assertEquals(0, reloads)
            assertEquals(1, failures)
            assertTrue(queue.hasPendingChanges())
            fail = false
            assertTrue(withTimeout(5_000) { queue.save(queue.load()!!).await() })
            assertEquals(listOf(retained), disk.toList())
            assertEquals(1, reloads)
            assertFalse(queue.hasPendingChanges())
        } finally { scope.cancel() }
    }

    @Test
    fun cancelingTheFragmentObserverCannotCancelSaveOrReload() = runBlocking {
        val reloadEntered = CompletableDeferred<Unit>()
        val releaseReload = CompletableDeferred<Unit>()
        val application = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val fragment = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var disk = emptyArray<PinyinCustomPhrase>()
        val queue = CustomPhraseSaveQueue(application, { disk }, { disk = it; true }, {
            reloadEntered.complete(Unit)
            releaseReload.await()
        }, { throw AssertionError(it) })
        try {
            val result = queue.save(arrayOf(phrase))
            val observer = fragment.launch { result.await() }
            withTimeout(5_000) { reloadEntered.await() }
            fragment.cancel()
            observer.join()
            assertFalse(result.isCancelled)
            releaseReload.complete(Unit)
            assertTrue(withTimeout(5_000) { result.await() })
            assertEquals(listOf(phrase), disk.toList())
        } finally { fragment.cancel(); application.cancel() }
    }

    @Test
    fun undoBatchAndFastEditsEndAtTheLastFullSnapshotOnIo() = runBlocking {
        val caller = Thread.currentThread()
        val writerThread = AtomicReference<Thread>()
        var disk = arrayOf(phrase, retained)
        var reloads = 0
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val queue = CustomPhraseSaveQueue(scope, { disk }, {
            writerThread.set(Thread.currentThread()); disk = it; true
        }, { reloads++ }, { throw AssertionError(it) })
        try {
            queue.save(emptyArray()) // batch deletion
            queue.save(arrayOf(phrase, retained)) // undo
            queue.save(arrayOf(phrase.copy(value = "新值"), retained))
            val last = queue.save(arrayOf(retained))
            assertTrue(withTimeout(5_000) { last.await() })
            assertNotSame(caller, writerThread.get())
            assertEquals(listOf(retained), disk.toList())
            assertEquals(4, reloads)
        } finally { scope.cancel() }
    }

    @Test
    fun earlierSameValueCompletionCannotClearTheLatestPendingRevision() = runBlocking {
        var disk = emptyArray<PinyinCustomPhrase>()
        var reloads = 0
        val firstEntered = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val secondEntered = CompletableDeferred<Unit>()
        val releaseSecond = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val queue = CustomPhraseSaveQueue(scope, { disk }, { disk = it; true }, {
            when (++reloads) {
                1 -> { firstEntered.complete(Unit); releaseFirst.await() }
                2 -> { secondEntered.complete(Unit); releaseSecond.await() }
            }
        }, { throw AssertionError(it) })
        try {
            val firstA = queue.save(arrayOf(phrase))
            withTimeout(5_000) { firstEntered.await() }
            queue.save(arrayOf(retained))
            val lastA = queue.save(arrayOf(phrase))
            releaseFirst.complete(Unit)
            withTimeout(5_000) { firstA.await(); secondEntered.await() }
            // Disk now contains B. A's older completion must not expose B to a new page.
            assertEquals(listOf(retained), disk.toList())
            assertTrue(queue.hasPendingChanges())
            assertEquals(listOf(phrase), queue.load()!!.toList())
            releaseSecond.complete(Unit)
            assertTrue(withTimeout(5_000) { lastA.await() })
            assertFalse(queue.hasPendingChanges())
            assertEquals(listOf(phrase), disk.toList())
        } finally { scope.cancel() }
    }
}
