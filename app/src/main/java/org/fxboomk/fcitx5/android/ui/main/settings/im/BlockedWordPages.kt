/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.ui.main.settings.im

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.fxboomk.fcitx5.android.core.BlockedWordSnapshot

/** Cache only visited tabs. An empty result is loaded too, unlike a missing snapshot. */
internal class BlockedWordPages(
    private val revision: suspend () -> Long = { 0L },
    private val read: suspend (Boolean) -> BlockedWordSnapshot,
) {
    data class Words(
        val regular: BlockedWordSnapshot? = null,
        val predictions: BlockedWordSnapshot? = null,
        val query: String = "",
    ) {
        fun snapshot(prediction: Boolean) = if (prediction) predictions else regular
        fun forType(prediction: Boolean) = snapshot(prediction)?.words.orEmpty()
        fun replacementsFor(prediction: Boolean) = snapshot(prediction)?.replacements.orEmpty()
    }

    val state = MutableStateFlow(Words())
    private val loading = Mutex()
    private val revisions = LongArray(2)

    // A picker result or a second tab selection may arrive while the first read is in flight.
    suspend fun load(prediction: Boolean, refresh: Boolean = false) = loading.withLock {
        // Sample before reading. A concurrent publication can only cause
        // another read next time, never mark an old snapshot as current.
        val index = if (prediction) 1 else 0
        val version = revision()
        if (!refresh && revisions[index] == version && state.value.snapshot(prediction) != null) {
            return@withLock
        }
        val snapshot = read(prediction)
        revisions[index] = version
        val current = state.value
        state.value = if (prediction) current.copy(predictions = snapshot)
            else current.copy(regular = snapshot)
    }
}

/** Bound only the row label. Searches, selection and exports retain the original string. */
internal fun String.blockedWordLabel(): String {
    if (length <= 256) return this
    val end = if (this[255].isHighSurrogate()) 255 else 256
    return substring(0, end) + "…"
}
