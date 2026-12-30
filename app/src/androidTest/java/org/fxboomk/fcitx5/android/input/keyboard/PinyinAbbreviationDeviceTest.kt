/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fxboomk.fcitx5.android.input.keyboard

import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.core.CapabilityFlag
import org.fxboomk.fcitx5.android.core.CapabilityFlags
import org.fxboomk.fcitx5.android.core.FcitxAPI
import org.fxboomk.fcitx5.android.core.KeyStates
import org.fxboomk.fcitx5.android.core.KeySym
import org.fxboomk.fcitx5.android.core.RawConfig
import org.fxboomk.fcitx5.android.daemon.FcitxDaemon
import org.fxboomk.fcitx5.android.data.prefs.AppPrefs
import org.fxboomk.fcitx5.android.ui.main.settings.addon.AddonConfigLayouts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Exercise the packaged native engine through JNI, restoring the saved configuration. */
class PinyinAbbreviationDeviceTest {
    @Test
    fun fullPinyinThresholdsAndSingleKeyException() = withIme("pinyin") {
        configureMatching("pinyin")
        for (minimum in 0..4) {
            setOptions("pinyin", "PartialSpLength" to minimum.toString())
            assertEquals(minimum.toString(), getImConfig("pinyin")["cfg"]["PartialSpLength"].value)
            assertCandidate("n", "你", true)
            assertCandidate("nihao", "你好", true)
            assertCandidate("nh", "你好", minimum in 1..2)
            assertCandidate("wsm", "为什么", minimum in 1..3)
            assertCandidate("nhao", "你好", minimum > 0)
        }
        setOptions("pinyin", "PartialSpLength" to "4")
        type("nh")
        assertFalse(candidates().contains("你好"))
        reset()
        type("n")
        assertTrue("A single encoded letter must remain matchable", candidates().contains("你"))
        setOptions("pinyin", "PartialSpLength" to "0")
        type("nihaon")
        val prefix = candidates().indexOf("你好")
        assertTrue(prefix >= 0)
        assertTrue(select(prefix))
        assertTrue("A remaining single key must still have candidates", candidates().contains("你"))
    }

    @Test
    fun shuangpinThresholdsAndSingleKeyException() = withIme(XIAOHE, fresh = true) {
        assertEquals("2", getImConfig(XIAOHE)["cfg"]["PartialSpLength"].value)
        configureMatching(XIAOHE)
        for (minimum in 0..4) {
            setOptions(XIAOHE, "PartialSpLength" to minimum.toString())
            assertCandidate("n", "你", true)
            assertCandidate("nihc", "你好", true)
            assertCandidate("nh", "你好", minimum in 1..2)
            assertCandidate("wum", "为什么", minimum in 1..3)
        }
    }

    @Test
    fun shuangpinInitialFuzzyIsOptionalAndPersistsAcrossReloads() = withIme(XIAOHE, fresh = true) {
        val initial = getImConfig(XIAOHE)
        val option = initial["desc"].findRecursively("ShuangpinInitialFuzzy")
        assertNotNull("The shuangpin initial-fuzzy switch must be visible", option)
        assertEquals("False", option!!["DefaultValue"].value)
        val fold = initial["desc"].findRecursively("FoldSymbolCandidates")
        assertNotNull("The symbol-folding switch must be visible", fold)
        assertEquals("False", fold!!["DefaultValue"].value)

        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val layout = requireNotNull(AddonConfigLayouts.getForInputMethod(context, XIAOHE))
        assertEquals(R.string.pinyin_config_shuangpin_initial_fuzzy,
            layout.titleOverrides["ShuangpinInitialFuzzy"])
        assertEquals(R.string.pinyin_config_shuangpin_initial_fuzzy_summary,
            layout.summaryOverrides["ShuangpinInitialFuzzy"])
        assertEquals(R.string.pinyin_config_fold_symbols,
            layout.titleOverrides["FoldSymbolCandidates"])
        assertEquals(R.string.pinyin_config_fold_symbols_summary,
            layout.summaryOverrides["FoldSymbolCandidates"])
        assertFalse(layout.sections.single { it.title == R.string.pinyin_config_section_input }
            .options.contains("ShuangpinInitialFuzzy"))
        assertTrue(layout.sections.single { it.title == R.string.pinyin_config_fuzzy }
            .options.contains("ShuangpinInitialFuzzy"))
        assertTrue(layout.sections.single { it.title == R.string.pinyin_config_section_candidates }
            .options.contains("FoldSymbolCandidates"))
        val quotaNames = listOf(
            "FirstPageSymbolQuota",
            "FirstPageMixedEnglishQuota",
            "FirstPageCorrectionQuota",
            "FirstPageAbbreviationQuota",
            "FirstPageTwoKeyWordQuota"
        )
        assertEquals(quotaNames, layout.firstPageQuotas)
        assertTrue(layout.sections.single { it.title == R.string.pinyin_config_section_candidates }
            .options.containsAll(quotaNames))
        for (name in quotaNames) {
            assertEquals("-1", initial["desc"].findRecursively(name)?.get("DefaultValue")?.value)
            assertEquals("-1", initial["cfg"][name].value)
        }

        configureMatching(XIAOHE)
        setOptions(XIAOHE, "PartialSpLength" to "2",
            "Fuzzy/C_CH" to "False", "Fuzzy/S_SH" to "False", "Fuzzy/Z_ZH" to "False")
        val words = listOf(
            Triple("vq", "zq", "正确"), Triple("iq", "cq", "出去"),
            Triple("uq", "sq", "社区"), Triple("zj", "vj", "自己"),
            Triple("ch", "ih", "才华"), Triple("sm", "um", "扫描")
        )
        for (enabled in listOf(false, true, false)) {
            val value = if (enabled) "True" else "False"
            setOptions(XIAOHE, "ShuangpinInitialFuzzy" to value)
            reloadConfig()
            assertEquals(value, getImConfig(XIAOHE)["cfg"]["ShuangpinInitialFuzzy"].value)
            for ((exact, alternate, word) in words) {
                assertCandidate(exact, word, true)
                assertCandidate(alternate, word, enabled)
            }
        }
        val quotaValues = mapOf(
            "FirstPageSymbolQuota" to "0",
            "FirstPageMixedEnglishQuota" to "1",
            "FirstPageAbbreviationQuota" to "2",
            "FirstPageCorrectionQuota" to "3",
            "FirstPageTwoKeyWordQuota" to "4"
        )
        setOptions(XIAOHE, *quotaValues.map { it.key to it.value }.toTypedArray())
        reloadConfig()
        for ((name, value) in quotaValues) {
            assertEquals(value, getImConfig(XIAOHE)["cfg"][name].value)
        }
    }

    @Test
    fun compactInitialFuzzyFollowsSavedOptionAfterReload() = withIme(XIAOHE, fresh = true) {
        configureMatching(XIAOHE)
        setOptions(XIAOHE, "PartialSpLength" to "2",
            "Fuzzy/C_CH" to "False", "Fuzzy/S_SH" to "False", "Fuzzy/Z_ZH" to "False")
        for (enabled in listOf(false, true, false)) {
            val value = if (enabled) "True" else "False"
            setOptions(XIAOHE, "ShuangpinInitialFuzzy" to value)
            reloadConfig()
            mode(true)
            assertEquals(value, getImConfig(XIAOHE)["cfg"]["ShuangpinInitialFuzzy"].value)
            for ((initial, expected) in listOf("v" to true, "z" to enabled)) {
                reset()
                for (group in listOf(initial, "q")) {
                    val action = Shuangpin18Keys.action(group)
                    sendKey(action.sym, action.states)
                    sendKey(action.sym, action.states, up = true)
                }
                val words = candidates()
                assertEquals("18-key ${initial}q with fuzzy=$value: ${words.take(12)}",
                    expected, "正确" in words)
            }
        }
    }

    @Test
    fun shuangpinInitialFuzzyDoesNotEnableFullSyllableFuzziness() = withIme(XIAOHE) {
        configureMatching(XIAOHE)
        setOptions(XIAOHE, "PartialSpLength" to "0", "ShuangpinInitialFuzzy" to "False",
            "Fuzzy/C_CH" to "False", "Fuzzy/S_SH" to "False", "Fuzzy/Z_ZH" to "False")
        val exactCandidates = mutableMapOf<String, List<String>>()
        for (input in listOf("va", "za", "ia", "ca", "ua", "sa")) {
            reset()
            type(input)
            val words = candidates()
            assertTrue("The full syllable $input must have candidates", words.isNotEmpty())
            exactCandidates[input] = words
        }
        setOptions(XIAOHE, "ShuangpinInitialFuzzy" to "True")
        for ((input, words) in exactCandidates) {
            reset()
            type(input)
            assertEquals("Automatic initial matching must not change full syllable $input",
                words, candidates())
        }
        setOptions(XIAOHE, "ShuangpinInitialFuzzy" to "False",
            "Fuzzy/C_CH" to "True", "Fuzzy/S_SH" to "True", "Fuzzy/Z_ZH" to "True")
        for (input in listOf("za", "ca", "sa")) {
            reset()
            type(input)
            assertFalse("Explicit fuzzy options must still affect full syllable $input",
                exactCandidates.getValue(input) == candidates())
        }
    }

    @Test
    fun fullPinyinKeepsAutomaticInitialMatchingWithShuangpinOptionHidden() = withIme("pinyin") {
        assertEquals(null, getImConfig("pinyin")["desc"].findRecursively("ShuangpinInitialFuzzy"))
        val desc = getImConfig("pinyin")["desc"]
        for (name in AddonConfigLayouts.firstPageQuotaNames().take(2))
            assertNotNull(desc.findRecursively(name))
        for (name in AddonConfigLayouts.firstPageQuotaNames().drop(2))
            assertEquals(null, desc.findRecursively(name))
        configureMatching("pinyin")
        setOptions("pinyin", "PartialSpLength" to "3", "Fuzzy/S_SH" to "False")
        for (enabled in listOf("False", "True")) {
            setOptions("pinyin", "ShuangpinInitialFuzzy" to enabled)
            assertCandidate("wsm", "为什么", true)
        }
    }

    @Test
    fun terminalCompletionRemainsAvailableAcrossAbbreviationThresholds() = runBlocking {
        for (name in listOf("pinyin", XIAOHE)) {
            withIme(name) {
                configureMatching(name)
                for (minimum in 0..4) {
                    setOptions(name, "PartialSpLength" to minimum.toString())
                    assertCandidate("n", "你", true)
                    assertCandidate("nih", "你好", true)
                    // h becomes an interior initial, then a terminal completion again.
                    type("n")
                    assertEquals("$name/$minimum retained an interior abbreviation",
                        minimum > 0, candidates().contains("你好"))
                    press("BackSpace")
                    assertTrue("$name/$minimum lost terminal completion after deletion",
                        candidates().contains("你好"))
                }
                setOptions(name, "PartialSpLength" to "0")
                assertCandidate("n'h", "你好", false)
            }
        }
    }

    @Test
    fun selectedPrefixesKeepTheCompletionAndAbbreviationBoundary() = runBlocking {
        for (name in listOf("pinyin", XIAOHE)) {
            withIme(name) {
                configureMatching(name)
                setOptions(name, "PartialSpLength" to "0")
                type(if (name == XIAOHE) "nihcnihn" else "nihaonihn")
                val prefix = candidates().indexOf("你好")
                assertTrue("$name lost the selectable prefix", prefix >= 0)
                assertTrue(select(prefix))
                assertFalse("$name retained the remaining interior abbreviation",
                    candidates().contains("你好"))
                press("BackSpace")
                assertTrue("$name lost completion after the selected prefix",
                    candidates().contains("你好"))
            }
        }
    }

    @Test
    fun fullPinyinDefaultRangeAndReload() = withIme("pinyin", fresh = true) {
        val initial = getImConfig("pinyin")
        assertEquals("2", initial["cfg"]["PartialSpLength"].value)
        val length = initial["desc"].findRecursively("PartialSpLength")
        assertNotNull("The full-pinyin setting must be visible", length)
        assertEquals("0", length!!["IntMin"].value)
        assertEquals("4", length["IntMax"].value)
        assertEquals("2", length["DefaultValue"].value)
        assertEquals(null, initial["cfg"]["Fuzzy"].findByName("PartialSp"))
        configureMatching("pinyin")
        assertCandidate("nh", "你好", true)
        for (minimum in 0..4) {
            setOptions("pinyin", "PartialSpLength" to minimum.toString())
            reloadConfig()
            assertEquals(minimum.toString(), getImConfig("pinyin")["cfg"]["PartialSpLength"].value)
            assertCandidate("nh", "你好", minimum in 1..2)
            assertCandidate("n", "你", true)
        }
    }

    @Test
    fun legacyFullPinyinThresholdKeepsTheDefaultEnabled() = withIme("pinyin") {
        val file = File(configRoot(), "config/conf/pinyin/pinyin.conf")
        file.parentFile!!.mkdirs()
        file.writeText("PartialSpLength=4\n[Fuzzy]\nPartialSp=False\n")
        reloadConfig()
        assertEquals("2", getImConfig("pinyin")["cfg"]["PartialSpLength"].value)
        setOptions("pinyin", "PartialSpLength" to "0")
        reloadConfig()
        assertEquals("0", getImConfig("pinyin")["cfg"]["PartialSpLength"].value)
    }

    @Test
    fun legacyShuangpinSwitchMigratesAndThenYieldsToTheThreshold() = withIme(XIAOHE) {
        val file = File(configRoot(), "config/conf/pinyin/$XIAOHE.conf")
        file.parentFile!!.mkdirs()
        for (legacy in listOf("", "[Fuzzy]\nPartialSp=False\n", "[Fuzzy]\nPartialSp=True\n")) {
            file.writeText("PartialSpLength=3\n" + legacy)
            reloadConfig()
            assertEquals(if (legacy.endsWith("True\n")) "3" else "0",
                getImConfig(XIAOHE)["cfg"]["PartialSpLength"].value)
            setOptions(XIAOHE, "PartialSpLength" to "4")
            reloadConfig()
            assertEquals("4", getImConfig(XIAOHE)["cfg"]["PartialSpLength"].value)
        }
    }

    @Test
    fun uvMappingDoesNotNeedCommonTypos() = runBlocking {
        for (name in listOf("pinyin", XIAOHE)) {
            withIme(name) {
                configureMatching(name)
                setOptions(name, "PartialSpLength" to "0", "Fuzzy/LowerCaseMatchLetter" to "False")
                for ((alias, canonical, word) in listOf(Triple("yv", "yu", "鱼"), Triple("jv", "ju", "句"))) {
                    setOptions(name, "Fuzzy/V_U" to "False")
                    assertCandidate(alias, word, false)
                    setOptions(name, "Fuzzy/V_U" to "True")
                    assertEquals("False", getImConfig(name)["cfg"]["Fuzzy"]["NG_GN"].value)
                    assertCandidate(alias, word, true)
                    assertCandidate(canonical, word, true)
                    if (name == XIAOHE) {
                        mode(true)
                        reset()
                        for (key in alias) {
                            val group = Shuangpin18Keys.groups.indexOfFirst { key in it }
                            val sym = KeySym(0x0200E000 + group)
                            sendKey(sym, KeyStates.Virtual)
                            sendKey(sym, KeyStates.Virtual, up = true)
                        }
                        assertTrue("18-key $alias must match $word", candidates().contains(word))
                        reset()
                        mode(false)
                    }
                }
            }
        }
    }

    @Test
    fun compactDefaultsApplyFromSettingsAndRespectUserChoice() = withIme(XIAOHE) {
        val layouts = AppPrefs.getInstance().internal.compactShuangpinInputMethods
        setOptions(XIAOHE, "CompactTypoDefaultApplied" to "False", "Fuzzy/NG_GN" to "True")
        layouts.setValue(layouts.getValue() + XIAOHE)
        assertEquals("False", getImConfig(XIAOHE)["cfg"]["Fuzzy"]["NG_GN"].value)
        setOptions(XIAOHE, "Fuzzy/NG_GN" to "True")
        mode(true)
        assertEquals("True", getImConfig(XIAOHE)["cfg"]["Fuzzy"]["NG_GN"].value)
        mode(false)
        mode(true)
        reloadConfig()
        assertEquals("True", getImConfig(XIAOHE)["cfg"]["Fuzzy"]["NG_GN"].value)
    }

    @Test
    fun compactDefaultsAlsoApplyBeforeTyping() = withIme(XIAOHE) {
        setOptions(XIAOHE, "CompactTypoDefaultApplied" to "False", "Fuzzy/NG_GN" to "True")
        mode(true)
        val config = getImConfig(XIAOHE)["cfg"]
        assertEquals("False", config["Fuzzy"]["NG_GN"].value)
        assertEquals("True", config["CompactTypoDefaultApplied"].value)
    }

    @Test
    fun compactInitialFuzzyReportsPhysicalDeviceKeyLatency() = withIme(XIAOHE, fresh = true) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        val rounds = args.getString("latencyRounds")?.toInt() ?: 1
        val order = args.getString("latencyOrder") ?: "0110"
        val codes = listOf("xw", "bihx", "szxs", "sxsx", "zsbj")
        val actions = codes.associateWith { code ->
            code.map { letter -> Shuangpin18Keys.action(Shuangpin18Keys.groups.single { letter in it }) }
        }
        fun report(line: String) {
            instrumentation.sendStatus(2, Bundle().apply { putString("stream", "\n$line\n") })
        }
        report("READY")
        configureMatching(XIAOHE)
        setOptions(XIAOHE, "PartialSpLength" to "2",
            "Fuzzy/C_CH" to "False", "Fuzzy/S_SH" to "False", "Fuzzy/Z_ZH" to "False")
        for ((block, flag) in order.withIndex()) {
            val value = if (flag == '1') "True" else "False"
            setOptions(XIAOHE, "ShuangpinInitialFuzzy" to value)
            reloadConfig()
            mode(true)
            val config = getImConfig(XIAOHE)["cfg"]
            assertEquals(XIAOHE, currentIme().uniqueName)
            assertEquals(value, config["ShuangpinInitialFuzzy"].value)
            assertEquals("2", config["PartialSpLength"].value)
            for (mapping in listOf("Z_ZH", "C_CH", "S_SH")) {
                assertEquals("False", config["Fuzzy"][mapping].value)
            }
            report("CONFIG $block $flag")
            for (round in -1 until rounds) {
                for (index in codes.indices) {
                    val code = codes[(index + round + 1) % codes.size]
                    val keys = actions.getValue(code)
                    reset()
                    val elapsed = LongArray(keys.size)
                    keys.forEachIndexed { pos, key ->
                        val start = SystemClock.elapsedRealtimeNanos()
                        sendKey(key.sym, key.states)
                        sendKey(key.sym, key.states, up = true)
                        elapsed[pos] = SystemClock.elapsedRealtimeNanos() - start
                    }
                    val snapshot = getCandidateViewportSnapshot(16)
                    assertTrue("$code with fuzzy=$value has no candidates", snapshot.candidates.isNotEmpty())
                    if (code == "xw") {
                        assertEquals("xw did not reflect the saved switch", flag == '1',
                            getCandidates(0, 256).any { it.text == "成为" })
                    }
                    report("KEY_NS $block $flag $round $code ${snapshot.total} ${elapsed.joinToString(",")}")
                }
            }
        }
    }

    private suspend fun FcitxAPI.configureMatching(name: String) {
        setOptions(name, "Fuzzy/Correction" to "None", "Fuzzy/NG_GN" to "False",
            "SpellEnabled" to "False", "CloudPinyinEnabled" to "False", "Learning" to "False",
            "Prediction" to "False", "WordCandidateLimit" to "0", "LongWordLengthLimit" to "0")
    }

    private suspend fun FcitxAPI.setOptions(name: String, vararg options: Pair<String, String>) {
        reset()
        val config = RawConfig()
        options.forEach { (path, value) ->
            path.split('/').fold(config) { node, key -> node.getOrCreate(key) }.value = value
        }
        setImConfig(name, config)
    }

    private suspend fun FcitxAPI.assertCandidate(input: String, word: String, expected: Boolean) {
        reset()
        type(input)
        val words = candidates()
        assertEquals("$input -> $word; first candidates: "+words.take(12), expected, word in words)
    }

    private suspend fun FcitxAPI.candidates() = getCandidates(0, 512).map { it.text }
    private suspend fun FcitxAPI.type(input: String) { for (key in input) press(key.toString()) }
    private suspend fun FcitxAPI.press(key: String) {
        sendKey(key, states = KeyStates.Virtual.states)
        sendKey(key, states = KeyStates.Virtual.states, up = true)
    }
    private suspend fun FcitxAPI.mode(compact: Boolean) {
        val sym = KeySym(if (compact) 0x0200E101 else 0x0200E100)
        sendKey(sym, KeyStates.Virtual)
        sendKey(sym, KeyStates.Virtual, up = true)
    }

    private fun withIme(name: String, fresh: Boolean = false, body: suspend FcitxAPI.() -> Unit) = runBlocking {
        val client = "PinyinAbbreviationDeviceTest-$name"
        val connection = FcitxDaemon.connect(client)
        try {
            withTimeout(60_000) {
                connection.runOnReady {
                    val root = configRoot()
                    val originalFiles = listOf(File(root, "config/profile"), File(root, "config/conf/pinyin.conf"),
                        File(root, "config/conf/pinyin/$name.conf")).associateWith { it.takeIf(File::exists)?.readBytes() }
                    val layouts = AppPrefs.getInstance().internal.compactShuangpinInputMethods
                    val originalLayouts = layouts.getValue()
                    val enabled = enabledIme().map { it.uniqueName }
                    val originalIme = currentIme().uniqueName
                    try {
                        layouts.setValue(originalLayouts - name)
                        if (fresh) {
                            // Per-IM configs are seeded from the global pinyin.conf (see
                            // PinyinEngine::ensurePerImConfig), so deleting only the per-IM file
                            // still inherits the device's global settings. Both files are backed
                            // up in originalFiles and restored in the finally block.
                            listOf(File(root, "config/conf/pinyin.conf"), File(root, "config/conf/pinyin/$name.conf"))
                                .forEach { if (it.exists()) assertTrue(it.delete()) }
                            reloadConfig()
                        }
                        setEnabledIme((listOf("keyboard-us") + enabled + name).distinct().toTypedArray())
                        activate(TEST_CONTEXT, "pinyin-abbreviation-test")
                        setCapFlags(CapabilityFlags(CapabilityFlag.Preedit, CapabilityFlag.Sensitive))
                        focus()
                        activateIme(name)
                        reset()
                        body()
                    } finally {
                        withContext(NonCancellable) {
                            reset()
                            setEnabledIme(enabled.toTypedArray())
                            if (originalIme in enabled) activateIme(originalIme)
                            focus(false)
                            deactivate(TEST_CONTEXT)
                            layouts.setValue(originalLayouts)
                            originalFiles.forEach { (file, bytes) ->
                                if (bytes != null) file.writeBytes(bytes)
                                else if (file.exists()) assertTrue(file.delete())
                            }
                            reloadConfig()
                        }
                    }
                }
            }
        } finally { FcitxDaemon.disconnect(client) }
    }

    private fun RawConfig.findRecursively(key: String): RawConfig? =
        if (name == key) this else subItems.orEmpty().firstNotNullOfOrNull { it.findRecursively(key) }

    private fun configRoot(): File {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.createDeviceProtectedStorageContext()
        return app.getExternalFilesDir(null) ?: app.filesDir
    }

    private companion object {
        const val XIAOHE = "shuangpin-xiaohe"
        const val TEST_CONTEXT = -181118
    }
}
