/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fxboomk.fcitx5.android.input.candidates

import android.content.Context
import android.content.ContextWrapper
import androidx.lifecycle.lifecycleScope
import androidx.test.platform.app.InstrumentationRegistry
import java.lang.reflect.Proxy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.fxboomk.fcitx5.android.core.CandidateViewportSnapshot
import org.fxboomk.fcitx5.android.core.FcitxAPI
import org.fxboomk.fcitx5.android.daemon.FcitxConnection
import org.fxboomk.fcitx5.android.data.prefs.AppPrefs
import org.fxboomk.fcitx5.android.data.theme.ThemePreset
import org.fxboomk.fcitx5.android.input.BaseInputView
import org.fxboomk.fcitx5.android.input.CandidatesView
import org.fxboomk.fcitx5.android.input.FcitxInputMethodService
import org.fxboomk.fcitx5.android.input.candidates.floating.FloatingCandidatesMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** Exercise the real view with immediate and explicitly suspended native replies. */
class FloatingViewportSchedulingTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun unchangedRevisionClearsAProbeThatCompletesBeforeLaunchReturns() = withView { view, connection ->
        connection.snapshot = CandidateViewportSnapshot.Empty.copy(revision = 17, foldingEnabled = true)
        field("viewportRevision").setLong(view, 17)
        request(view)
        assertEquals(1, connection.probes)
        assertNull("An immediately completed probe must release its job slot", field("viewportJob").get(view))
        assertFalse(field("viewportApplying").getBoolean(view))
        request(view)
        assertEquals(2, connection.probes)
    }

    @Test
    fun disabledFoldingClearsAProbeThatCompletesBeforeLaunchReturns() = withView { view, connection ->
        request(view)
        assertNull("A no-op probe must not leave a completed job installed", field("viewportJob").get(view))
        assertFalse(field("viewportApplying").getBoolean(view))
    }

    @Test
    fun suspendedProbeClearsItsJobAfterTheReply() {
        lateinit var gate: CompletableDeferred<Unit>
        withView { view, connection ->
            gate = CompletableDeferred()
            connection.gate = gate
            request(view)
            assertEquals(1, connection.probes)
            gate.complete(Unit)
            assertNull(field("viewportJob").get(view))
            assertFalse(field("viewportApplying").getBoolean(view))
        }
    }

    private fun field(name: String) = CandidatesView::class.java.getDeclaredField(name).apply { isAccessible = true }
    private fun request(view: CandidatesView) = CandidatesView::class.java.getDeclaredMethod("requestFloatingViewport")
        .apply { isAccessible = true }.invoke(view)

    private fun withView(block: (CandidatesView, ControlledConnection) -> Unit) {
        instrumentation.runOnMainSync {
            val mode = AppPrefs.getInstance().candidates.mode
            val original = mode.getValue()
            val connection = ControlledConnection()
            val service = FcitxInputMethodService().apply {
                ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java)
                    .apply { isAccessible = true }.invoke(this, instrumentation.targetContext)
                fcitx = connection
            }
            try {
                mode.setValue(FloatingCandidatesMode.Always)
                val view = CandidatesView(service, connection, ThemePreset.MaterialLight)
                // Keep the real event collector out of this controlled scheduling test.
                BaseInputView::class.java.getDeclaredField("handleEvents").apply { isAccessible = true }
                    .setBoolean(view, true)
                field("candidateViewportSupported").setBoolean(view, true)
                block(view, connection)
            } finally {
                service.lifecycleScope.cancel()
                connection.lifecycleScope.cancel()
                mode.setValue(original)
            }
        }
    }

    private class ControlledConnection : FcitxConnection {
        override val lifecycleScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var snapshot = CandidateViewportSnapshot.Empty
        var gate: CompletableDeferred<Unit>? = null
        var probes = 0
        private val api = Proxy.newProxyInstance(FcitxAPI::class.java.classLoader, arrayOf(FcitxAPI::class.java)) { _, method, _ ->
            when (method.name) {
                "getCandidateViewportSnapshot" -> { probes++; snapshot }
                else -> error("Unexpected API call ${method.name}")
            }
        } as FcitxAPI
        override fun <T> runImmediately(block: suspend FcitxAPI.() -> T): T = runBlocking { block(api) }
        override suspend fun <T> runOnReady(block: suspend FcitxAPI.() -> T): T {
            val result = block(api)
            gate?.await()
            return result
        }
        override fun runIfReady(block: suspend FcitxAPI.() -> Unit) = error("Unexpected background call")
    }
}
