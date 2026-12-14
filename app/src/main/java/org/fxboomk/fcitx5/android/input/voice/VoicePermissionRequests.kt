/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.voice

/** Main-thread, one-shot permission results. Only a toolbar tap may resume recording. */
internal class VoicePermissionRequests {
    private var lastId = 0L
    private var pending: ((Boolean) -> Unit)? = null
    val isPending get() = pending != null

    fun begin(onDenied: () -> Unit, retry: (() -> Unit)? = null): Long {
        pending = { granted -> if (granted) retry?.invoke() else onDenied() }
        return ++lastId
    }

    fun complete(id: Long, granted: Boolean) {
        if (id != lastId) return
        val callback = pending ?: return
        clear()
        callback(granted)
    }

    fun clear() {
        pending = null
    }
}
