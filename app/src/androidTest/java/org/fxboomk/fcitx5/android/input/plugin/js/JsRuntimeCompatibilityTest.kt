/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.plugin.js

import com.dokar.quickjs.QuickJsInterruptedException
import com.dokar.quickjs.binding.asyncFunction
import com.dokar.quickjs.binding.function
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class JsRuntimeCompatibilityTest {
    @Test(timeout = 10_000)
    fun evaluatesPromisesThroughSynchronousAndAsynchronousHostBindings() = runBlocking {
        val js = JsRuntime.create()
        try {
            js.function("hostEcho") { args -> args.single().toString() }
            js.asyncFunction("hostSuffix") { args ->
                delay(10)
                args.single().toString() + "!"
            }

            JsRuntime.initialize(
                js,
                "globalThis.bindingResult = null; " +
                    "hostSuffix(hostEcho('中文')).then(value => { bindingResult = value; });"
            )
            assertEquals("中文!", js.evaluate<String>("bindingResult"))
        } finally {
            js.close()
        }
    }

    @Test(timeout = 10_000)
    fun engineTimeoutInterruptsCpuBoundEvaluation() = assertEvaluationTimesOut("while (true) {}")

    @Test(timeout = 10_000)
    fun engineTimeoutStopsRepeatedMicrotaskScheduling() = assertEvaluationTimesOut(
        """
        function spin() {
            Promise.resolve().then(spin);
            while (true) {}
        }
        spin();
        """.trimIndent()
    )

    @Test(timeout = 10_000)
    fun coroutineCancellationInterruptsNativeEvaluation() = runBlocking {
        val js = JsRuntime.create()
        try {
            js.evaluationTimeoutMillis = 5_000
            val started = CompletableDeferred<Unit>()
            js.function("evaluationStarted") { started.complete(Unit); Unit }
            val evaluation = launch(Dispatchers.Default) {
                js.evaluate<Unit>("evaluationStarted(); while (true) {}")
            }
            withTimeout(2_000) { started.await() }

            // Both cancellation and reuse must finish before the engine's own timeout.
            withTimeout(3_000) {
                evaluation.cancel()
                evaluation.join()
                assertTrue(evaluation.isCancelled)
                assertEquals(42, js.evaluate<Int>("6 * 7"))
            }
        } finally {
            js.close()
        }
    }

    @Test(timeout = 10_000)
    fun initializationTimeoutCancelsAnUnfinishedHostCall() = runBlocking {
        val js = JsRuntime.create()
        try {
            val hostCallCancelled = CompletableDeferred<Unit>()
            js.asyncFunction("pendingHostCall") { _ ->
                try {
                    awaitCancellation()
                } finally {
                    hostCallCancelled.complete(Unit)
                }
            }
            try {
                JsRuntime.initialize(js, "pendingHostCall()")
                fail("An unfinished host call must not block plugin initialization")
            } catch (_: TimeoutCancellationException) {
                // The initialization budget must also cancel pending host coroutines.
            }

            withTimeout(1_000) { hostCallCancelled.await() }
            assertEquals(42, js.evaluate<Int>("6 * 7"))
        } finally {
            js.close()
        }
    }

    private fun assertEvaluationTimesOut(source: String) = runBlocking {
        val js = JsRuntime.create()
        try {
            js.evaluationTimeoutMillis = 100
            try {
                js.evaluate<Unit>(source)
                fail("The engine must interrupt JavaScript after its evaluation budget expires")
            } catch (_: QuickJsInterruptedException) {
                // Interruption must leave the runtime usable and safe to close.
            }

            assertEquals(42, js.evaluate<Int>("6 * 7"))
        } finally {
            js.close()
        }
    }
}
