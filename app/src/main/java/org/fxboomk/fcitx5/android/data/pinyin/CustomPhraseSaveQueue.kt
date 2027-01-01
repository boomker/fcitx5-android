/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.data.pinyin

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import org.fxboomk.fcitx5.android.data.pinyin.customphrase.PinyinCustomPhrase

/** Keeps settings reads consistent while ordered file writes and engine reloads finish on IO. */
internal class CustomPhraseSaveQueue(
    private val scope: CoroutineScope,
    private val read: () -> Array<PinyinCustomPhrase>?,
    private val write: (Array<PinyinCustomPhrase>) -> Boolean,
    private val reload: suspend () -> Unit,
    private val onFailure: suspend (Exception) -> Unit,
) {
    private val lock = Any()
    private var pending: Array<PinyinCustomPhrase>? = null
    private var revision = 0L
    private var tail: Deferred<Boolean>? = null

    fun load(): Array<PinyinCustomPhrase>? {
        while (true) {
            val version = synchronized(lock) {
                pending?.let { return it.copyOf() }
                revision
            }
            val loaded = read()
            // A save can start and finish during the native read. Retry even if pending is clear.
            synchronized(lock) { if (revision == version) return loaded }
        }
    }

    fun hasPendingChanges(): Boolean = synchronized(lock) { pending != null }

    fun save(items: Array<PinyinCustomPhrase>): Deferred<Boolean> = synchronized(lock) {
        tail?.takeIf { it.isActive && pending?.contentEquals(items) == true }?.let { return it }
        val snapshot = items.copyOf()
        pending = snapshot
        val version = ++revision
        val previous = tail
        scope.async(Dispatchers.IO) {
            previous?.join()
            try {
                check(write(snapshot)) { "Failed to save pinyin/customphrase" }
                reload()
                synchronized(lock) {
                    if (version == revision) pending = null
                }
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Keep the latest editor snapshot available for re-entry and retry.
                onFailure(e)
                false
            }
        }.also { tail = it }
    }

    suspend fun awaitPendingSave() {
        val job = synchronized(lock) { tail }
        job?.join()
    }
}
