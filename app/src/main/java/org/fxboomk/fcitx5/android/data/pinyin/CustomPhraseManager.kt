/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.data.pinyin

import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.fxboomk.fcitx5.android.FcitxApplication
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.core.reloadPinyinCustomPhrase
import org.fxboomk.fcitx5.android.daemon.FcitxDaemon
import org.fxboomk.fcitx5.android.data.pinyin.customphrase.PinyinCustomPhrase
import org.fxboomk.fcitx5.android.utils.appContext
import timber.log.Timber

object CustomPhraseManager {
    private val queue by lazy {
        CustomPhraseSaveQueue(
            FcitxApplication.getInstance().coroutineScope,
            ::loadNative,
            ::saveNative,
            reload = {
                val name = CustomPhraseManager::class.java.name
                val connection = FcitxDaemon.connect(name)
                try {
                    connection.runOnReady { reloadPinyinCustomPhrase() }
                } finally {
                    FcitxDaemon.disconnect(name)
                }
            },
            onFailure = { error ->
                Timber.e(error, "Failed to save or reload custom phrases")
                withContext(Dispatchers.Main) {
                    Toast.makeText(appContext, R.string.custom_phrase_save_failed, Toast.LENGTH_LONG).show()
                }
            },
        )
    }

    fun load(): Array<PinyinCustomPhrase>? = queue.load()

    fun save(items: Array<PinyinCustomPhrase>) = queue.save(items)

    fun hasPendingChanges(): Boolean = queue.hasPendingChanges()

    suspend fun awaitPendingSave() = queue.awaitPendingSave()

    @JvmStatic
    private external fun loadNative(): Array<PinyinCustomPhrase>?

    @JvmStatic
    private external fun saveNative(items: Array<PinyinCustomPhrase>): Boolean
}
