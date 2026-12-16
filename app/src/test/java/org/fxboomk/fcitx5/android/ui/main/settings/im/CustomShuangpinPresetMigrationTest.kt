/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fxboomk.fcitx5.android.ui.main.settings.im

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.fxboomk.fcitx5.android.core.FcitxAPI
import org.fxboomk.fcitx5.android.daemon.FcitxConnection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class CustomShuangpinPresetMigrationTest {
    @Test
    fun presetSaveAndInputMethodMigrationWaitUntilFcitxIsReady() = runBlocking {
        val connection = DeferredReadyConnection()
        val operations = mutableListOf<String>()
        val apply = async {
            connection.applyShuangpinPresetWhenReady(
                savePreset = {
                    operations += "save"
                    Result.success(Unit)
                },
                migrateInputMethod = { operations += "migrate" }
            )
        }

        connection.waitingForReady.await()
        assertTrue(operations.isEmpty())

        connection.markReady.complete(Unit)
        apply.await()

        assertEquals(listOf("save", "migrate"), operations)
    }

    private class DeferredReadyConnection : FcitxConnection {
        val waitingForReady = CompletableDeferred<Unit>()
        val markReady = CompletableDeferred<Unit>()

        override fun <T> runImmediately(block: suspend FcitxAPI.() -> T): T =
            error("runImmediately is not expected")

        override suspend fun <T> runOnReady(block: suspend FcitxAPI.() -> T): T {
            waitingForReady.complete(Unit)
            markReady.await()
            return block(unusedFcitxApi)
        }

        override fun runIfReady(block: suspend FcitxAPI.() -> Unit) {
            error("runIfReady must not be used for preset migration")
        }

        override val lifecycleScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    }

    private companion object {
        val unusedFcitxApi = Proxy.newProxyInstance(
            FcitxAPI::class.java.classLoader,
            arrayOf(FcitxAPI::class.java)
        ) { _, method, _ -> error("Unexpected Fcitx API call: ${method.name}") } as FcitxAPI
    }
}
