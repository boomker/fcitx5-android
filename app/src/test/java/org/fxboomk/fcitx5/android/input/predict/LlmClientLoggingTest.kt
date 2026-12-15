/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */

package org.fxboomk.fcitx5.android.input.predict

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import timber.log.Timber

class LlmClientLoggingTest {
    @Test
    fun remotePredictionKeepsPrivateDataOutOfSuccessAndFailureLogs() = runBlocking {
        val messages = mutableListOf<String>()
        val tree = object : Timber.Tree() {
            override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
                messages += "$tag $message"
            }
        }
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            exchange.requestBody.use { it.readBytes() }
            val denied = exchange.requestURI.path.startsWith("/denied")
            val body = if (denied) {
                """{"error":{"message":"private-reason"}}"""
            } else {
                "data: {\"choices\":[{\"delta\":{\"content\":\"private-result\"}}]}\n\n"
            }.toByteArray()
            exchange.sendResponseHeaders(if (denied) 401 else 200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        val root = "http://127.0.0.1:${server.address.port}"
        val config = LlmPrefs.Config(
            enabled = true,
            backend = LlmPrefs.Backend.ChatCompletions,
            baseUrl = "$root/private-endpoint",
            model = "private-model",
            apiKey = "private-key",
            debounceMs = 450,
            sampleCount = 1,
            maxContextChars = 64,
            preferLastCommit = true,
        )
        val request = LlmClient.PredictionRequest(
            config = config,
            beforeCursor = "private-input",
            taskMode = LlmTaskMode.Translate,
        )
        server.start()
        Timber.plant(tree)
        try {
            val client = LlmClient()
            val response = client.predict(request)
            assertEquals(listOf("private-result"), response.suggestions)
            assertEquals("private-result", response.rawContent)
            val failure = runCatching {
                client.predict(request.copy(config = config.copy(baseUrl = "$root/denied")))
            }.exceptionOrNull() as LlmPredictionFailure
            assertEquals(LlmPredictionFailure.Kind.AUTHENTICATION, failure.kind)
            assertTrue(messages.any { "code=200" in it })
            assertTrue(messages.any { "401" in it })
            assertFalse(messages.any { "private-" in it || "127.0.0.1" in it })
        } finally {
            Timber.uproot(tree)
            server.stop(0)
        }
    }
}
