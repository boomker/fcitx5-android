/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.plugin.js

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JsBundledVoicePluginContractTest {

    private fun bundledScript(fileName: String) = listOf(
        File("src/main/assets/bundled/js-voice/$fileName"),
        File("app/src/main/assets/bundled/js-voice/$fileName"),
    ).first(File::isFile).readText()

    @Test
    fun malformedDoubaoFinalFrameReportsAnErrorInsteadOfCommittingThePreview() = runBlocking {
        val js = JsRuntime.create()
        try {
            JsStubNatives.install(js, "zh-CN")
            JsRuntime.initialize(js, JsPrelude.SOURCE + "\n" + bundledScript("doubao-asr.js") + "\n" + """
                // Supply decoded bytes directly because android.util.Base64 is unavailable on the JVM.
                swan.binary = {
                  byteLength: b => b.byteLength,
                  readUInt8: (b, i) => b.getUint8(i),
                  readInt32BE: (b, i) => b.getInt32(i),
                  sliceBase64: (b, i, n) => new Uint8Array(b.buffer, i, n),
                  base64Utf8: bytes => String.fromCharCode(...bytes)
                };
                function malformedFrame(flags) {
                  const bytes = new Uint8Array([0x11, 0x90 | flags, 0x10, 0, 0, 0, 0, 1, 0x7b]);
                  return __invoke("onMessage", {binaryBase64: new DataView(bytes.buffer)});
                }
            """.trimIndent())
            assertTrue(js.evaluate<Boolean>("Object.keys(malformedFrame(0)).length === 0"))
            js.evaluate<Any?>("""__invoke("onMessage", {message: '{"text":"preview"}'}); void 0""")
            val stopped = JsInvoker.call({ js.evaluate<String>(it) }, "stop", "{}", 2_000)
            assertEquals(null, stopped.error)
            js.evaluate<Any?>("globalThis.reply = malformedFrame(2); void 0")
            assertTrue(js.evaluate<Boolean>("typeof reply.error === 'string' && reply.error.length > 0"))
            assertTrue(js.evaluate<Boolean>("!('final' in reply) && !('ended' in reply)"))
        } finally {
            js.close()
        }
    }

    @Test
    fun bundledAsrScriptsRegisterAndDescribeSettingsWithTheCurrentHost() = runBlocking {
        data class ExpectedPlugin(
            val fileName: String,
            val id: String,
            val version: String,
            val hosts: Set<String>,
        )

        val expectedPlugins = listOf(
            ExpectedPlugin("doubao-asr.js", "doubao-asr", "1.3.1", setOf("openspeech.bytedance.com")),
            ExpectedPlugin(
                "qwen-asr.js",
                "qwen-asr",
                "1.8.1",
                setOf("dashscope.aliyuncs.com", "maas.qianwenaiapi.com", "cn-beijing.maas.qianwenaiapi.com"),
            ),
            ExpectedPlugin("tencent-asr.js", "tencent-asr", "1.2.0", setOf("asr.cloud.tencent.com")),
        )

        expectedPlugins.forEach { expected ->
            val script = bundledScript(expected.fileName)
            assertFalse(script.contains("serviceSelect"))
            assertFalse(script.contains("services.list"))
            assertFalse(script.contains("services.call"))

            val result = JsPluginImporter.inspect(script, "zh-CN", builtInIds = emptySet())
            assertTrue("${expected.id} must register as a valid voice plugin", result is JsPluginImportResult.Success)
            val success = result as JsPluginImportResult.Success
            assertEquals(expected.id, success.meta.id)
            assertEquals(expected.version, success.meta.version)
            assertEquals(expected.hosts, success.meta.hosts.toSet())
            assertEquals(JsPluginMeta.FEATURE_VOICE_ASR, success.meta.voiceAsr?.type)
            assertEquals(16000, success.meta.sampleRate)
            assertTrue("${expected.id} must expose settings the host can render", success.fieldCount > 0)

            val fields = JsScript.describe(script, "zh-CN")
            assertTrue(fields.isNotEmpty())
            if (expected.id == "tencent-asr") {
                val numberConversion = fields.single { it.key == "convertNum" }
                assertEquals(listOf("1", "0", "3"), numberConversion.options.map(JsPluginFieldOption::value))
                assertEquals("1", numberConversion.defaultValue)
            }
            if (expected.id == "doubao-asr") {
                val resourceId = fields.single { it.key == "resourceId" }
                assertFalse(resourceId.allowCustom)
                assertEquals(
                    listOf("大模型 1.0 · 按小时", "大模型 1.0 · 并发版", "大模型 2.0 · 按小时", "大模型 2.0 · 并发版"),
                    resourceId.options.map(JsPluginFieldOption::label),
                )
                assertFalse(fields.single { it.key == "streamModel" }.allowCustom)
            }
            if (expected.id == "qwen-asr") {
                assertFalse(fields.single { it.key == "streamModel" }.allowCustom)
            }
        }
    }
}
