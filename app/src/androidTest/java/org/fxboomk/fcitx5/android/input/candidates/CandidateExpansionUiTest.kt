/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fxboomk.fcitx5.android.input.candidates

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.SystemClock
import android.text.InputType
import android.text.TextPaint
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.allViews
import androidx.core.view.children
import androidx.recyclerview.widget.RecyclerView
import androidx.fragment.app.DialogFragment
import androidx.navigation.fragment.NavHostFragment
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.flexbox.AlignItems
import com.google.android.flexbox.FlexboxLayoutManager
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.core.CandidateAction
import org.fxboomk.fcitx5.android.core.CandidateWord
import org.fxboomk.fcitx5.android.core.CapabilityFlag
import org.fxboomk.fcitx5.android.core.CapabilityFlags
import org.fxboomk.fcitx5.android.core.FcitxAPI
import org.fxboomk.fcitx5.android.core.FcitxEvent
import org.fxboomk.fcitx5.android.core.KeyStates
import org.fxboomk.fcitx5.android.core.KeySym
import org.fxboomk.fcitx5.android.core.RawConfig
import org.fxboomk.fcitx5.android.core.reloadPinyinCustomPhrase
import org.fxboomk.fcitx5.android.daemon.FcitxConnection
import org.fxboomk.fcitx5.android.daemon.FcitxDaemon
import org.fxboomk.fcitx5.android.data.prefs.AppPrefs
import org.fxboomk.fcitx5.android.data.prefs.CandidateBarHeightSettings
import org.fxboomk.fcitx5.android.data.theme.ThemeManager
import org.fxboomk.fcitx5.android.input.AutoScaleTextView
import org.fxboomk.fcitx5.android.input.BaseInputView
import org.fxboomk.fcitx5.android.input.CandidatesView
import org.fxboomk.fcitx5.android.input.FcitxInputMethodService
import org.fxboomk.fcitx5.android.input.InputView
import org.fxboomk.fcitx5.android.input.bar.KawaiiBarComponent
import org.fxboomk.fcitx5.android.input.bar.ui.IdleUi
import org.fxboomk.fcitx5.android.input.bar.ui.ToolButton
import org.fxboomk.fcitx5.android.input.candidates.expanded.window.BaseExpandedCandidateWindow
import org.fxboomk.fcitx5.android.input.candidates.expanded.ExpandedCandidateStyle
import org.fxboomk.fcitx5.android.input.candidates.floating.FloatingCandidatesMode
import org.fxboomk.fcitx5.android.input.candidates.floating.LabeledCandidateItemUi
import org.fxboomk.fcitx5.android.input.candidates.floating.PagedCandidatesUi
import org.fxboomk.fcitx5.android.input.candidates.floating.PaginationUi
import org.fxboomk.fcitx5.android.input.candidates.horizontal.HorizontalCandidateViewAdapter
import org.fxboomk.fcitx5.android.input.candidates.horizontal.HorizontalCandidateComponent
import org.fxboomk.fcitx5.android.input.editing.GestureEditingTestActivity
import org.fxboomk.fcitx5.android.input.font.FontProviderApi
import org.fxboomk.fcitx5.android.input.font.FontProviders
import org.fxboomk.fcitx5.android.input.keyboard.CapsKeyBehavior
import org.fxboomk.fcitx5.android.input.keyboard.KeyAction
import org.fxboomk.fcitx5.android.input.keyboard.KeyActionListener
import org.fxboomk.fcitx5.android.input.keyboard.KeyView
import org.fxboomk.fcitx5.android.input.keyboard.KeyboardWindow
import org.fxboomk.fcitx5.android.input.keyboard.NumLockState
import org.fxboomk.fcitx5.android.input.keyboard.NumberKeyboard
import org.fxboomk.fcitx5.android.input.keyboard.NumberSymbolColumnView
import org.fxboomk.fcitx5.android.input.keyboard.Shuangpin18Keys
import org.fxboomk.fcitx5.android.input.keyboard.ShuangpinKeyboardLayout
import org.fxboomk.fcitx5.android.input.keyboard.ShuangpinKeyboardLayouts
import org.fxboomk.fcitx5.android.input.keyboard.TextKeyView
import org.fxboomk.fcitx5.android.input.keyboard.TextKeyboard
import org.fxboomk.fcitx5.android.input.popup.PopupComponent
import org.fxboomk.fcitx5.android.input.wm.InputWindowManager
import org.fxboomk.fcitx5.android.testing.RequireDefaultImeRule
import org.fxboomk.fcitx5.android.testing.isImeVisibleForEditor
import org.fxboomk.fcitx5.android.ui.main.MainActivity
import org.fxboomk.fcitx5.android.ui.main.settings.PinyinCustomPhraseFragment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.ClassRule
import org.junit.Test
import splitties.dimensions.dp

/** Exercises the actual candidate row, expanded adapter and click binding. */
class CandidateExpansionUiTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun candidateMeasurementsTrackAnnotationsMinimumWidthInlineModeAndFontChanges() {
        val originalProvider = FontProviders.provider
        val fonts = object : FontProviderApi by originalProvider {
            override fun clearCache() = Unit
            override val fontSizeMap = originalProvider.fontSizeMap.toMutableMap().apply {
                put("cand_font_size", 20f)
            }
        }
        try {
            onMain { FontProviders.provider = fonts }
            withEditor { session ->
                session.type("ni")
                val component = InputView::class.java.getDeclaredField("horizontalCandidate").apply {
                    isAccessible = true
                }.get(session.inputView) as HorizontalCandidateComponent
                val measure = HorizontalCandidateComponent::class.java.getDeclaredMethod(
                    "measuredCandidateWidth", CandidateWord::class.java, Int::class.javaPrimitiveType,
                ).apply { isAccessible = true }
                onMain {
                    fun width(word: CandidateWord, minimum: Int = 0): Int =
                        measure.invoke(component, word, minimum) as Int
                    val word = CandidateWord("", "候选宽度缓存验证", "")
                    val plain = width(word)
                    repeat(8) { assertEquals(plain, width(word.copy())) }
                    assertTrue(width(word, plain + 100) >= plain + 100)
                    assertEquals(plain, width(word))

                    val annotated = word.copy(comment = "hou xuan kuan du huan cun yan zheng")
                    assertTrue("Right annotations contribute to width", width(annotated) > plain)
                    val top = annotated.copy(isPinyinAnnotationOnTop = true)
                    val topWidth = width(top)
                    assertEquals(topWidth, width(top.copy()))
                    assertEquals(plain, width(annotated.copy(displayComment = "")))

                    component.setInlineMode(true)
                    assertTrue("Inline text uses its smaller configured scale", width(word) < plain)
                    component.setInlineMode(false)
                    assertEquals(plain, width(word))

                    FontProviders.provider = object : FontProviderApi by originalProvider {
                        override fun clearCache() = Unit
                        override val fontSizeMap = originalProvider.fontSizeMap.toMutableMap().apply {
                            put("cand_font_size", 60f)
                        }
                    }
                    assertTrue("A font change invalidates measured widths", width(word) > plain)
                    FontProviders.provider = fonts
                    assertEquals(plain, width(word))
                }
            }
        } finally {
            onMain { FontProviders.provider = originalProvider }
        }
    }

    @Test
    fun rimeSkipsViewportProbesAndKeepsHorizontalAndFloatingSelection() = withEditor { session ->
        val rime = session.connection.runImmediately { availableIme().firstOrNull { it.addon == "rime" } }
        org.junit.Assume.assumeNotNull(rime)
        val mode = AppPrefs.getInstance().candidates.mode
        val preferences = mode.sharedPreferences
        val originalPresent = preferences.contains(mode.key)
        val originalRawValue = preferences.getString(mode.key, null)
        fun component(): HorizontalCandidateComponent =
            InputView::class.java.getDeclaredField("horizontalCandidate").apply { isAccessible = true }
                .get(requireNotNull(runningService()?.inputView)) as HorizontalCandidateComponent
        fun currentRow(): RecyclerView = requireNotNull(runningService()?.inputView).allViews
            .filterIsInstance<RecyclerView>().first { it.adapter is HorizontalCandidateViewAdapter }
        fun assertSkipped(target: Any, request: String, version: String) {
            val type = target.javaClass
            val supported = type.getDeclaredField("candidateViewportSupported").apply { isAccessible = true }
            assertFalse(supported.getBoolean(target))
            val counter = type.getDeclaredField(version).apply { isAccessible = true }
            val probe = if (target is HorizontalCandidateComponent) {
                type.getDeclaredMethod(request, Boolean::class.javaPrimitiveType)
            } else {
                type.getDeclaredMethod(request)
            }.apply { isAccessible = true }
            val before = counter.getLong(target)
            repeat(8) {
                if (target is HorizontalCandidateComponent) probe.invoke(target, true) else probe.invoke(target)
            }
            assertEquals("Rime must not enqueue viewport probes", before, counter.getLong(target))
            Log.i("CandidatePerf", "CANDIDATE_VIEWPORT_RIME ${type.simpleName} before=$before after=${counter.getLong(target)}")
        }
        try {
            session.connection.runImmediately {
                val enabled = enabledIme().map { it.uniqueName }
                setEnabledIme((enabled + requireNotNull(rime).uniqueName).distinct().toTypedArray())
                activateIme(rime.uniqueName)
            }
            await("Rime activation") { session.connection.runImmediately { inputMethodEntryCached.addon } == "rime" }
            for (floatingMode in listOf(false, true)) {
                onMain { mode.setValue(if (floatingMode) FloatingCandidatesMode.Always else FloatingCandidatesMode.InputDevice) }
                instrumentation.waitForIdleSync()
                session.clearEditor("Rime ni")
                // First activation may still be deploying schemas. Keys sent
                // before the schema menu is populated pass through literally.
                await("Rime schema menu after activation") {
                    session.connection.runImmediately {
                        statusArea().any { action ->
                            action.menu.orEmpty().any { it.name.startsWith("fcitx-rime-schema-") }
                        }
                    }
                }
                await("cleared Rime editor/native preedit") {
                    session.editor.text.isEmpty() && session.connection.runImmediately {
                        inputPanelCached.preedit.isEmpty() && clientPreeditCached.isEmpty()
                    }
                }
                session.runServiceJob {
                    "ni".forEach {
                        sendKey(it.toString(), states = KeyStates.Virtual.states)
                        Log.i("CandidatePerf", "RIME_KEY key=$it ime=${inputMethodEntryCached.uniqueName} " +
                            "preedit=${inputPanelCached.preedit} candidates=${getCandidates(0, 3).map { it.text }}")
                    }
                }
                await("Rime candidates in ${if (floatingMode) "floating" else "horizontal"} mode", diagnostics = {
                    val native = session.connection.runImmediately {
                        "ime=${inputMethodEntryCached.uniqueName}, preedit=${inputPanelCached.preedit}, " +
                            "client=${clientPreeditCached}, candidates=${getCandidates(0, 3).map { it.text }}, " +
                            "actions=${statusArea().map { it.toString() }}"
                    }
                    val row = currentRow()
                    val floating = session.floatingView()
                    "$native; row shown=${row.isShown}, size=${row.width}x${row.height}, children=${row.childCount}; " +
                        "floating shown=${floating.isShown}, handles=${floating.handleEvents}, " +
                        "page=${session.floatingPage(floating).candidates.map { it.text }}; editor=${session.editor.text}; " +
                        "input shown=${runningService()?.isInputViewShown}, view=${runningService()?.inputView?.isShown}"
                }) {
                    if (floatingMode) {
                        val floating = session.floatingView()
                        floating.handleEvents && floating.isShown && session.floatingPage(floating).candidates.isNotEmpty()
                    } else {
                        val row = currentRow()
                        row.isShown && row.childCount > 0 && row.getChildViewHolder(row.getChildAt(0)) is CandidateViewHolder
                    }
                }
                instrumentation.waitForIdleSync()
                lateinit var choice: View
                lateinit var expected: String
                onMain {
                    if (floatingMode) {
                        val floating = session.floatingView()
                        assertSkipped(floating, "requestFloatingViewport", "viewportRequestVersion")
                        expected = session.floatingPage(floating).candidates.first().text
                        choice = session.floatingUi(floating).root.getChildAt(0)
                    } else {
                        assertSkipped(component(), "requestCandidateViewportProbe", "viewportProbeVersion")
                        val row = currentRow()
                        val holder = row.getChildViewHolder(row.getChildAt(0)) as CandidateViewHolder
                        expected = holder.candidate.text
                        choice = holder.itemView
                    }
                }
                session.expectCommit(expected, choice)
            }
            session.connection.runImmediately { activateIme("pinyin") }
            await("Pinyin viewport support after switching back") {
                val field = HorizontalCandidateComponent::class.java.getDeclaredField("candidateViewportSupported")
                    .apply { isAccessible = true }
                session.connection.runImmediately { inputMethodEntryCached.addon } == "pinyin" && field.getBoolean(component())
            }
        } finally {
            onMain {
                preferences.edit().apply {
                    if (originalPresent) putString(mode.key, originalRawValue) else remove(mode.key)
                }.apply()
            }
        }
    }

    /** The same reflection-only workload can also run against the unmodified APK. */
    @Test
    fun repeatedCandidateWidthMeasurementWorkload() = withEditor { session ->
        session.type("ni")
        val component = InputView::class.java.getDeclaredField("horizontalCandidate").apply {
            isAccessible = true
        }.get(session.inputView) as HorizontalCandidateComponent
        val measure = HorizontalCandidateComponent::class.java.getDeclaredMethod(
            "measuredCandidateWidth", CandidateWord::class.java, Int::class.javaPrimitiveType,
        ).apply { isAccessible = true }
        val words = arrayOf(
            CandidateWord("", "你", ""), CandidateWord("", "输入法候选", ""),
            CandidateWord("", "你好", "ni hao"), CandidateWord("", "候选", "hou xuan"),
            CandidateWord("", "你好", "ni hao", isPinyinAnnotationOnTop = true),
            CandidateWord("", "候选", "hou xuan", isPinyinAnnotationOnTop = true),
        )
        onMain {
            val expected = words.map { measure.invoke(component, it, 0) as Int }
            repeat(20) { words.forEach { measure.invoke(component, it, 0) } }
            repeat(5) { round ->
                val samples = LongArray(80) {
                    val started = System.nanoTime()
                    words.forEach { measure.invoke(component, it, 0) }
                    System.nanoTime() - started
                }.sorted()
                assertEquals(expected, words.map { measure.invoke(component, it, 0) as Int })
                Log.i("CandidatePerf", "CANDIDATE_WIDTH_PERF round=$round items=${words.size} " +
                    "medianNs=${samples[samples.size / 2]} p95Ns=${samples[samples.size * 95 / 100]} " +
                    "widths=$expected")
            }
        }
    }

    @Test
    fun candidateHeightUpdatesReuseUnchangedFontMetricsDuringTyping() {
        val prefs = AppPrefs.getInstance()
        val dynamicHeight = prefs.keyboard.toolbarDynamicHeight
        val height = ThemeManager.prefs.toolbarHeight
        val profiles = prefs.internal.candidateBarHeightProfiles
        val originals = listOf(dynamicHeight, height, profiles)
            .associateWith { it.sharedPreferences.all[it.key] }
        try {
            withEditor { session ->
                session.type("ni")
                val component = InputView::class.java.getDeclaredField("horizontalCandidate").apply {
                    isAccessible = true
                }.get(session.inputView) as HorizontalCandidateComponent
                val updateHeight = HorizontalCandidateComponent::class.java.getDeclaredMethod(
                    "syncDynamicBarHeight",
                ).apply { isAccessible = true }
                for (dynamic in listOf(false, true)) {
                    onMain { dynamicHeight.setValue(dynamic) }
                    instrumentation.waitForIdleSync()
                    repeat(3) { sample ->
                        val samples = LongArray(16)
                        onMain {
                            repeat(4) { updateHeight.invoke(component) }
                            samples.indices.forEach { index ->
                                val started = System.nanoTime()
                                updateHeight.invoke(component)
                                samples[index] = System.nanoTime() - started
                            }
                        }
                        samples.sort()
                        Log.i("CandidatePerf", "CANDIDATE_HEIGHT_PERF dynamic=$dynamic sample=$sample " +
                            "medianUs=${samples[samples.size / 2] / 1000} " +
                            "p95Us=${samples[samples.size * 95 / 100] / 1000}")
                    }
                }
            }
        } finally {
            onMain {
                originals.forEach { (preference, original) ->
                    val editor = preference.sharedPreferences.edit()
                    when (original) {
                        null -> editor.remove(preference.key)
                        is Int -> editor.putInt(preference.key, original)
                        is Boolean -> editor.putBoolean(preference.key, original)
                        is String -> editor.putString(preference.key, original)
                        else -> error("Unexpected stored preference $original")
                    }
                    assertTrue(editor.commit())
                }
            }
        }
    }

    @Test
    fun largeBodyWithCappedRightPinyinExpandsTheActualDynamicCandidateBarWithoutClipping() {
        val prefs = AppPrefs.getInstance()
        val height = ThemeManager.prefs.toolbarHeight
        val dynamicHeight = prefs.keyboard.toolbarDynamicHeight
        val mode = prefs.candidates.mode
        val profiles = prefs.internal.candidateBarHeightProfiles
        val originals = listOf(height, dynamicHeight, mode, profiles)
            .associateWith { it.sharedPreferences.all[it.key] }
        val originalFontProvider = FontProviders.provider
        try {
            onMain {
                mode.setValue(FloatingCandidatesMode.Disabled)
                FontProviders.provider = object : FontProviderApi by originalFontProvider {
                    override fun clearCache() = Unit
                    override val fontSizeMap = originalFontProvider.fontSizeMap.toMutableMap().apply {
                        put("cand_font_size", 72f)
                        put("cand_comment_font_size", 72f)
                    }
                }
                // Assigning the provider already invalidates caches and bumps the generation.
                // Consume any refresh queued by an earlier run so onStartInputView() does not
                // replace the InputView while this test holds a reference to its row.
                FontProviders.checkAndClearRefreshFlag()
            }
            instrumentation.waitForIdleSync()
            // Changing toolbarHeight is a theme preference change, which makes the service
            // post an InputView replacement. Use a fresh editor session per height so the
            // row inspected below belongs to the InputView that is actually attached.
            for (toolbarHeight in listOf(24, 40)) {
                onMain { height.setValue(toolbarHeight) }
                instrumentation.waitForIdleSync()
                withEditor(prepare = { connection ->
                    connection.runImmediately {
                        setImConfig("pinyin", RawConfig().apply {
                            getOrCreate("PinyinAnnotation").value = "Always show"
                            getOrCreate("PinyinAnnotationPlacement").value = "Right"
                        })
                        CandidateBarHeightSettings.refresh(this)
                    }
                    onMain {
                        height.setValue(toolbarHeight)
                        dynamicHeight.setValue(true)
                    }
                    instrumentation.waitForIdleSync()
                }) { session ->
                    session.type("ni")
                    await("dynamic height for 72sp body with capped right pinyin at ${toolbarHeight}dp", diagnostics = {
                        "height=${session.row.height}, ${session.rowDiagnostics()}"
                    }) {
                        session.visibleHolders().any { it.hasRightAnnotation() } &&
                            session.row.height > toolbarHeight * context.resources.displayMetrics.density + 1f &&
                            !session.row.isLayoutRequested
                    }
                    onMain {
                        val holder = session.visibleHolders().first { it.hasRightAnnotation() }
                        assertEquals("The candidate must retain right-side pinyin", holder.candidate.textWithComment(),
                            holder.ui.text.text.toString())
                        assertEquals(View.GONE, holder.ui.pinyinText.visibility)
                        val annotationPaint = TextPaint().apply {
                            textSize = holder.ui.text.textSize
                            typeface = holder.ui.text.typeface
                        }
                        CandidateAnnotationStyle.span(context, holder.ui.text.textSize)
                            .updateMeasureState(annotationPaint)
                        assertTrue("Annotation size must not exceed half the body size",
                            annotationPaint.textSize <= holder.ui.text.textSize / 2f + 0.01f)
                        assertEquals("Dynamic height must preserve full-size candidate drawing",
                            AutoScaleTextView.Mode.None, holder.ui.text.scaleMode)
                        assertEquals("The large annotation must fit without shrinking",
                            1f, holder.ui.text.textScaleX, 0.01f)
                        val origin = Rect()
                        holder.ui.root.offsetDescendantRectToMyCoords(holder.ui.text, origin)
                        val ink = holder.ui.text.renderedGlyphBounds()
                        assertTrue("Right-side pinyin must fit vertically in its actual candidate: $ink, origin=$origin",
                            origin.top + ink.top >= -1f &&
                                origin.top + ink.bottom <= holder.itemView.height + 1f)
                        assertTrue("Right-side pinyin must fit horizontally in its actual candidate: $ink, origin=$origin",
                            origin.left + ink.left >= -1f &&
                                origin.left + ink.right <= holder.itemView.width + 1f)
                    }
                }
            }
        } finally {
            onMain {
                FontProviders.provider = originalFontProvider
                FontProviders.markNeedsRefresh()
                originals.forEach { (preference, original) ->
                    val editor = preference.sharedPreferences.edit()
                    when (original) {
                        null -> editor.remove(preference.key)
                        is Int -> editor.putInt(preference.key, original)
                        is Boolean -> editor.putBoolean(preference.key, original)
                        is String -> editor.putString(preference.key, original)
                        else -> error("Unexpected preference type for ${preference.key}")
                    }
                    assertTrue("Restore ${preference.key}", editor.commit())
                }
            }
        }
    }

    @Test
    fun topAdaptiveHeightStaysStableAcrossIdleCandidatesPagingCommitAndReset() {
        val prefs = AppPrefs.getInstance()
        val dynamicHeight = prefs.keyboard.toolbarDynamicHeight
        val height = ThemeManager.prefs.toolbarHeight
        val mode = prefs.candidates.mode
        val profiles = prefs.internal.candidateBarHeightProfiles
        // Restore JSON last: restoring the proxy preferences can capture a profile.
        val originals = listOf(dynamicHeight, height, mode, profiles)
            .associateWith { it.sharedPreferences.all[it.key] }
        try {
            onMain { mode.setValue(FloatingCandidatesMode.Disabled) }
            withEditor { session ->
                fun configureAnnotation(value: String) {
                    session.connection.runImmediately {
                        setImConfig("pinyin", RawConfig().apply {
                            getOrCreate("PinyinAnnotation").value = value
                            getOrCreate("PinyinAnnotationPlacement").value = "Top"
                        })
                        CandidateBarHeightSettings.refresh(this)
                    }
                    onMain { dynamicHeight.setValue(true) }
                    instrumentation.waitForIdleSync()
                }
                configureAnnotation("Only rare characters")
                val bar = InputView::class.java.getDeclaredField("kawaiiBar").apply {
                    isAccessible = true
                }.get(session.inputView) as KawaiiBarComponent
                val idleUi = KawaiiBarComponent::class.java.getDeclaredField("_idleUi").apply {
                    isAccessible = true
                }.get(bar) as IdleUi
                var toolbarGeometryChecks = 0
                val adapter = session.row.adapter as HorizontalCandidateViewAdapter
                fun awaitIdle() {
                    await("empty actual candidate bar", diagnostics = { session.rowDiagnostics() }) {
                        adapter.candidates.isEmpty() && session.connection.runImmediately {
                            inputPanelCached.preedit.isEmpty() && clientPreeditCached.isEmpty()
                        } && bar.view.isShown && bar.view.height > 0 && !bar.view.isLayoutRequested &&
                            idleUi.root.isShown && idleUi.currentState == IdleUi.State.Toolbar &&
                            !idleUi.root.isLayoutRequested
                    }
                }
                session.connection.runImmediately { reset() }
                awaitIdle()
                var expectedHeight = 0
                onMain {
                    assertTrue("Top placement must reserve its annotation line while idle",
                        CandidateBarHeightSettings.annotationOnTop)
                    expectedHeight = bar.view.height
                }
                fun assertStableHeight(state: String) {
                    instrumentation.waitForIdleSync()
                    await("settled top bar after $state", diagnostics = {
                        "bar=" + bar.view.height + ", expected=$expectedHeight, " + session.rowDiagnostics()
                    }) {
                        !bar.view.isLayoutRequested &&
                            (!session.row.isShown || !session.row.isLayoutRequested)
                    }
                    onMain {
                        assertTrue("The same actual InputView must remain attached after $state",
                            session.inputView === session.inputView.service.inputView)
                        assertEquals("Top adaptive bar height must stay stable after $state",
                            expectedHeight, bar.view.height)
                        if (idleUi.root.isShown && idleUi.currentState == IdleUi.State.Toolbar) {
                            val rowHeight = idleUi.root.height
                            val edgeWidth = context.dp(40)
                            val iconSize = context.dp(20)
                            assertEquals(edgeWidth, idleUi.menuButton.width)
                            assertEquals(edgeWidth, idleUi.hideKeyboardButton.width)
                            assertEquals(0, idleUi.menuButton.left)
                            assertEquals((idleUi.hideKeyboardButton.parent as View).width,
                                idleUi.hideKeyboardButton.right)
                            val buttons = listOf(idleUi.menuButton, idleUi.hideKeyboardButton) +
                                idleUi.buttonsUi.root.children.filterIsInstance<ToolButton>().toList()
                            buttons.forEach { button ->
                                assertEquals(rowHeight, button.height)
                                assertEquals(iconSize, button.image.width)
                                assertEquals(iconSize, button.image.height)
                                assertEquals(button.width / 2f,
                                    button.image.left + button.image.width / 2f, 1f)
                                assertEquals(rowHeight / 2f,
                                    button.image.top + button.image.height / 2f, 1f)
                            }
                            toolbarGeometryChecks++
                        }
                    }
                }
                assertStableHeight("idle")
                session.type("ni")
                await("ordinary candidate without annotation", diagnostics = { session.rowDiagnostics() }) {
                    session.visibleHolders().any { it.text == "你" && it.candidate.topPinyinAnnotation == null }
                }
                assertStableHeight("ordinary candidates")

                configureAnnotation("Always show")
                session.type("ni")
                await("actual annotated candidate", diagnostics = { session.rowDiagnostics() }) {
                    session.visibleHolders().any { it.candidate.topPinyinAnnotation != null }
                }
                assertStableHeight("annotated candidates with the same Top structure")
                var beforePage = emptyList<Int>()
                onMain { beforePage = session.visibleHolders().map { it.candidate.nativeIndex } }
                session.connection.runImmediately { offsetCandidatePage(1) }
                await("actual second candidate page", diagnostics = { session.rowDiagnostics() }) {
                    val indices = session.visibleHolders().map { it.candidate.nativeIndex }
                    indices.isNotEmpty() && indices != beforePage
                }
                assertStableHeight("paging")
                val component = InputView::class.java.getDeclaredField("horizontalCandidate").apply {
                    isAccessible = true
                }.get(session.inputView) as HorizontalCandidateComponent
                val applyingViewport = HorizontalCandidateComponent::class.java.getDeclaredField("viewportApplying").apply {
                    isAccessible = true
                }
                await("candidate ready for actual commit", diagnostics = { session.rowDiagnostics() }) {
                    !applyingViewport.getBoolean(component) && !session.row.hasPendingAdapterUpdates() &&
                        !session.row.isLayoutRequested && !session.row.isComputingLayout &&
                        session.visibleHolders().any {
                            it.bindingAdapterPosition in adapter.candidates.indices &&
                                it.candidate == adapter.candidates[it.bindingAdapterPosition] && it.idx >= 0
                        }
                }
                lateinit var candidate: CandidateViewHolder
                onMain {
                    candidate = session.visibleHolders().first {
                        it.bindingAdapterPosition in adapter.candidates.indices &&
                            it.candidate == adapter.candidates[it.bindingAdapterPosition] && it.idx >= 0
                    }
                }
                session.connection.runImmediately {
                    assertFalse("The paged candidate must still belong to an active composition", isEmpty())
                }
                session.expectCommit(candidate.text, candidate.itemView)
                awaitIdle()
                assertStableHeight("commit and cleared candidates")
                session.type("xing")
                assertStableHeight("another composition")
                session.connection.runImmediately { reset() }
                awaitIdle()
                assertStableHeight("reset and cleared candidates")
                assertTrue("Verify visible toolbar geometry at idle, after commit and after reset",
                    toolbarGeometryChecks >= 3)
            }
        } finally {
            onMain {
                originals.forEach { (preference, original) ->
                    val editor = preference.sharedPreferences.edit()
                    when (original) {
                        null -> editor.remove(preference.key)
                        is Int -> editor.putInt(preference.key, original)
                        is Boolean -> editor.putBoolean(preference.key, original)
                        is String -> editor.putString(preference.key, original)
                        else -> error("Unexpected stored preference $original")
                    }
                    assertTrue(editor.commit())
                }
            }
        }
    }

    @Test
    fun topPinyinAlignsActualHorizontalAndFlexboxRowsWithDynamicHeightDisabled() {
        val prefs = AppPrefs.getInstance()
        val height = ThemeManager.prefs.toolbarHeight
        val dynamicHeight = prefs.keyboard.toolbarDynamicHeight
        val mode = prefs.candidates.mode
        val expandedStyle = prefs.keyboard.expandedCandidateStyle
        val profiles = prefs.internal.candidateBarHeightProfiles
        val originals = listOf(height, dynamicHeight, mode, expandedStyle, profiles)
            .associateWith { it.sharedPreferences.all[it.key] }
        val manualHeight = KawaiiBarComponent.MAX_TOOLBAR_HEIGHT
        try {
            onMain {
                // Reserve enough manual space for both lines while adaptation remains off.
                height.setValue(manualHeight)
                dynamicHeight.setValue(false)
                mode.setValue(FloatingCandidatesMode.Disabled)
                expandedStyle.setValue(ExpandedCandidateStyle.Flexbox)
                profiles.setValue("")
            }
            instrumentation.waitForIdleSync()
            withEditor { session ->
                session.connection.runImmediately {
                    setImConfig("pinyin", RawConfig().apply {
                        getOrCreate("PinyinAnnotation").value = "Automatic"
                        getOrCreate("PinyinAnnotationPlacement").value = "Top"
                    })
                    CandidateBarHeightSettings.refresh(this)
                }
                onMain { dynamicHeight.setValue(false) }
                session.type("xing")
                await("actual mixed candidate row with top pinyin", diagnostics = { session.rowDiagnostics() }) {
                    val holders = session.visibleHolders()
                    holders.any { it.candidate.topPinyinAnnotation != null } &&
                        holders.any { it.candidate.topPinyinAnnotation == null } &&
                        kotlin.math.abs(session.row.height - manualHeight * context.resources.displayMetrics.density) <= 1f
                }
                onMain {
                    val holders = session.visibleHolders()
                    assertFalse("Top placement must respect disabled adaptive height", dynamicHeight.getValue())
                    assertCandidateBodiesAligned(session.row, holders)
                    holders.filter { it.candidate.topPinyinAnnotation != null }.forEach { holder ->
                        assertEquals(holder.candidate.topPinyinAnnotation, holder.ui.pinyinText.text.toString())
                        assertTrue(holder.ui.pinyinText.renderedGlyphBounds().top >= -1f)
                    }
                    captureCandidateView(session.row, "pinyin-aligned-horizontal-row.png")
                }

                val expanded = session.expand()
                lateinit var recycler: RecyclerView
                onMain {
                    recycler = session.inputView.allViews.filterIsInstance<RecyclerView>()
                        .first { it.adapter === expanded.adapter }
                }
                fun mixedRow(): List<CandidateViewHolder> {
                    val holders = (0 until recycler.childCount).mapNotNull {
                        recycler.getChildViewHolder(recycler.getChildAt(it)) as? CandidateViewHolder
                    }
                    return holders.filter { it.candidate.topPinyinAnnotation != null }.firstNotNullOfOrNull { top ->
                        holders.filter {
                            it.itemView.top < top.itemView.bottom && it.itemView.bottom > top.itemView.top
                        }.takeIf { row -> row.any { it.candidate.topPinyinAnnotation == null } }
                    }.orEmpty()
                }
                await("actual mixed expanded Flexbox row") {
                    (recycler.layoutManager as? FlexboxLayoutManager)?.alignItems == AlignItems.STRETCH &&
                        !recycler.isLayoutRequested &&
                        mixedRow().size >= 2
                }
                onMain {
                    captureCandidateView(recycler, "pinyin-aligned-expanded-flexbox.png")
                    assertCandidateBodiesAligned(recycler, mixedRow())
                    for (index in 0 until recycler.childCount) {
                        val holder = recycler.getChildViewHolder(recycler.getChildAt(index)) as? CandidateViewHolder
                        holder?.ui?.setFontScale(2f)
                    }
                }
                instrumentation.waitForIdleSync()
                await("large-font mixed expanded Flexbox row") {
                    !recycler.isLayoutRequested && mixedRow().size >= 2
                }
                onMain {
                    assertCandidateBodiesAligned(recycler, mixedRow())
                    session.wm.attachWindow(KeyboardWindow)
                }
                session.connection.runImmediately {
                    setImConfig("pinyin", RawConfig().apply { getOrCreate("PinyinAnnotationPlacement").value = "Right" })
                    CandidateBarHeightSettings.refresh(this)
                }
                onMain { dynamicHeight.setValue(false) }
                session.type("xing")
                await("restored fixed row height after leaving top placement", diagnostics = { session.rowDiagnostics() }) {
                    session.visibleHolders().none { it.candidate.topPinyinAnnotation != null } &&
                        kotlin.math.abs(session.row.height - manualHeight * context.resources.displayMetrics.density) <= 1f
                }
            }
        } finally {
            onMain {
                originals.forEach { (preference, original) ->
                    val editor = preference.sharedPreferences.edit()
                    when (original) {
                        null -> editor.remove(preference.key)
                        is Int -> editor.putInt(preference.key, original)
                        is Boolean -> editor.putBoolean(preference.key, original)
                        is String -> editor.putString(preference.key, original)
                        else -> error("Unexpected preference type for ${preference.key}")
                    }
                    assertTrue("Restore ${preference.key}", editor.commit())
                }
            }
        }
    }

    private fun assertCandidateBodiesAligned(root: ViewGroup, holders: List<CandidateViewHolder>) {
        assertTrue("The test needs a mixed row", holders.size >= 2)
        fun baseline(text: AutoScaleTextView): Int {
            val origin = Rect()
            root.offsetDescendantRectToMyCoords(text, origin)
            return origin.top + text.measuredBaseline()
        }
        val expectedSize = holders.first().ui.text.textSize
        val expectedBaseline = baseline(holders.first().ui.text)
        val expectedHeight = holders.first().itemView.height
        val expectedTop = holders.first().itemView.top
        holders.forEach {
            assertEquals("${it.text} must share the row height", expectedHeight.toFloat(),
                it.itemView.height.toFloat(), 1f)
            assertEquals("${it.text} must start in the same row", expectedTop.toFloat(),
                it.itemView.top.toFloat(), 1f)
            assertEquals("${it.text} must keep the row font size", expectedSize, it.ui.text.textSize, 0.01f)
            assertEquals("${it.text} must keep the row body baseline", expectedBaseline.toFloat(),
                baseline(it.ui.text).toFloat(), 1f)
            assertEquals("${it.text} must not shrink its body", 1f, it.ui.text.textScaleX, 0.01f)
            val origin = Rect()
            it.ui.root.offsetDescendantRectToMyCoords(it.ui.text, origin)
            val ink = it.ui.text.renderedGlyphBounds()
            assertTrue("${it.text} body must fit vertically inside its candidate: $ink, origin=$origin",
                origin.top + ink.top >= -1f && origin.top + ink.bottom <= it.itemView.height + 1f)
        }
    }

    private fun captureCandidateView(view: View, filename: String) {
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        File(context.cacheDir, filename).outputStream().use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        bitmap.recycle()
    }

    @Test
    fun higherScoringReadingPrecedesRareCharactersAndCommitsFromTheRow() = withEditor { session ->
        session.type("cen")
        await("cen row with 参 after the ordinary characters", diagnostics = { session.rowDiagnostics() }) {
            session.isLuaRowReady() && session.visibleTexts().take(4) == listOf("岑", "涔", "梣", "参")
        }
        lateinit var choice: View
        onMain {
            val holder = session.visibleHolders().single { it.text == "参" }
            assertFalse(holder.candidate.isDeferredFallback)
            assertTrue(holder.candidate.nativeIndex >= 0)
            choice = holder.itemView
        }
        session.expectCommit("参", choice)
    }

    @Test
    fun horizontalSaveAsCustomPhraseOpensAnEditorThatAcceptsRealImeInput() = checkCandidatePhraseEditor(expanded = false)

    @Test
    fun expandedSaveAsCustomPhraseOpensAnEditorThatAcceptsRealImeInput() = checkCandidatePhraseEditor(expanded = true)

    private fun checkCandidatePhraseEditor(expanded: Boolean) {
        val prefs = AppPrefs.getInstance()
        val originalMode = prefs.candidates.mode.getValue()
        val originalStyle = prefs.keyboard.expandedCandidateStyle.getValue()
        try {
            onMain {
                prefs.candidates.mode.setValue(FloatingCandidatesMode.Disabled)
                prefs.keyboard.expandedCandidateStyle.setValue(ExpandedCandidateStyle.Grid)
            }
            withEditor { session ->
                session.type("shi")
                await("settled candidate row", diagnostics = { session.rowDiagnostics() }) { session.isPinRowReady() }
                val window = if (expanded) session.expand() else null
                lateinit var target: CandidateViewHolder
                var previousTarget: CandidateViewHolder? = null
                val point = IntArray(2)
                await("visible candidate for phrase editor") {
                    target = if (window == null) {
                        session.visibleHolders().getOrNull(1)
                    } else {
                        val list = session.inputView.allViews.filterIsInstance<RecyclerView>()
                            .firstOrNull { it.adapter === window.adapter }
                        val panel = session.wm.view.getChildAt(0)
                        if (list == null || panel == null || panel.translationY != 0f ||
                            list.isLayoutRequested || list.isAnimating || list.hasPendingAdapterUpdates()) return@await false
                        list.findViewHolderForAdapterPosition(1) as? CandidateViewHolder
                    } ?: return@await false
                    val bounds = Rect()
                    val view = target.itemView
                    if (!view.isShown || !view.isLongClickable || !view.getLocalVisibleRect(bounds) ||
                        bounds != Rect(0, 0, view.width, view.height)) return@await false
                    val location = IntArray(2).also(view::getLocationOnScreen)
                    val stable = target === previousTarget && location.contentEquals(point)
                    previousTarget = target
                    location.copyInto(point)
                    stable
                }
                val expected = target.candidate.commitText
                val sourceText = target.text
                session.connection.runImmediately {
                    assertNotNull("The displayed candidate must be valid in its own list",
                        getCandidateActionsIfCurrent(target.idx, sourceText, allowOffPage = expanded))
                }
                val before = session.editor.text.toString()
                val commits = CopyOnWriteArrayList<String>()
                val observer = session.connection.lifecycleScope.launch(start = CoroutineStart.UNDISPATCHED) {
                    session.connection.runOnReady { eventFlow }.filterIsInstance<FcitxEvent.CommitStringEvent>()
                        .collect { commits.add(it.data.text) }
                }
                var host: MainActivity? = null
                val monitor = instrumentation.addMonitor(MainActivity::class.java.name, null, false)
                try {
                    point[0] += target.itemView.width / 2
                    point[1] += target.itemView.height / 2
                    val down = SystemClock.uptimeMillis()
                    touch(down, MotionEvent.ACTION_DOWN, point[0], point[1])
                    try { SystemClock.sleep(prefs.keyboard.longPressDelay.getValue().toLong() + 350) }
                    finally { touch(down, MotionEvent.ACTION_UP, point[0], point[1]) }
                    val label = context.getString(R.string.save_as_custom_phrase)
                    await("custom phrase menu action for $sourceText") {
                        val menu = session.ordinaryMenu()?.menu ?: return@await false
                        menu.getItem(0).title.toString() == sourceText &&
                            menu.findItem(R.string.save_as_custom_phrase) != null
                    }
                    tapMenuAction(label)
                    host = instrumentation.waitForMonitorWithTimeout(monitor, 10_000) as? MainActivity
                    val activity = requireNotNull(host) { "Candidate action did not open settings" }
                    var dialog: AlertDialog? = null
                    lateinit var key: EditText
                    await("editable phrase dialog and active real IME") {
                        val navHost = activity.supportFragmentManager.fragments.filterIsInstance<NavHostFragment>().firstOrNull()
                        val fragment = navHost?.childFragmentManager?.primaryNavigationFragment as? PinyinCustomPhraseFragment
                        dialog = fragment?.childFragmentManager?.fragments?.filterIsInstance<DialogFragment>()
                            ?.firstOrNull()?.dialog as? AlertDialog
                        val shown = dialog ?: return@await false
                        key = shown.findViewById(R.id.pinyin_custom_phrase_key_field)
                        isImeVisibleForEditor(runningService(), key)
                    }
                    onMain {
                        assertEquals(expected, requireNotNull(dialog).findViewById<EditText>(R.id.pinyin_custom_phrase_value_field).text.toString())
                        assertEquals(before, session.editor.text.toString())
                        assertEquals("", key.text.toString())
                        assertTrue("Opening the editor must not commit a candidate: $commits", commits.isEmpty())
                    }
                    // Queue behind the IME's pending editor transition, like the language switch key.
                    lateinit var switch: Job
                    onMain {
                        switch = requireNotNull(runningService()).postFcitxJob {
                            val enabled = enabledIme().map { it.uniqueName }
                            if ("keyboard-us" !in enabled) setEnabledIme((enabled + "keyboard-us").toTypedArray())
                            activateIme("keyboard-us")
                        }
                    }
                    await("English IME starts with an empty editor field", diagnostics = {
                        "code=${key.text}, commits=$commits"
                    }) {
                        switch.isCompleted && !switch.isCancelled && key.hasFocus() && key.text.isEmpty() &&
                            session.connection.runImmediately {
                                inputMethodEntryCached.uniqueName == "keyboard-us" &&
                                    inputPanelCached.preedit.isEmpty() && clientPreeditCached.isEmpty()
                            }
                    }
                    await("English key on the real IME") {
                        val service = runningService() ?: return@await false
                        if (!key.hasWindowFocus() || !key.hasFocus() || !service.isInputViewShown ||
                            service.currentInputEditorInfo?.fieldId != key.id ||
                            session.connection.runImmediately { inputMethodEntryCached.uniqueName } != "keyboard-us") return@await false
                        val letter = service.inputView?.allViews?.filterIsInstance<TextKeyView>()?.firstOrNull {
                            it.isShown && it.isLaidOut && it.isEnabled && it.mainText.text.toString().equals("a", ignoreCase = true)
                        } ?: return@await false
                        assertTrue("Changing IMEs must not commit previous input: $commits", commits.isEmpty())
                        assertTrue(letter.performClick())
                        true
                    }
                    await("real IME text reaches the code field", diagnostics = {
                        "key=${key.text} field=${runningService()?.currentInputEditorInfo?.fieldId}/${key.id} commits=$commits " +
                            session.connection.runImmediately { "ime=${currentIme().uniqueName} preedit=${inputPanelCached.preedit} client=$clientPreeditCached" }
                    }) { key.text.toString().equals("a", ignoreCase = true) }
                    onMain { assertTrue(requireNotNull(dialog).getButton(AlertDialog.BUTTON_NEGATIVE).performClick()) }
                    await("cancelled custom phrase editor") { dialog?.isShowing == false }
                    onMain {
                        assertEquals(before, session.editor.text.toString())
                        assertFalse("Cancelling must not commit the source candidate: $commits", expected in commits)
                    }
                } finally {
                    observer.cancel()
                    instrumentation.removeMonitor(monitor)
                    onMain { host?.finish() }
                }
            }
        } finally {
            onMain {
                prefs.candidates.mode.setValue(originalMode)
                prefs.keyboard.expandedCandidateStyle.setValue(originalStyle)
            }
        }
    }

    @Test
    fun expandedLongPressKeepsMenuAndHighlightInGrid() = checkExpandedLongPress(ExpandedCandidateStyle.Grid)

    @Test
    fun expandedLongPressKeepsMenuAndHighlightInFlexbox() = checkExpandedLongPress(ExpandedCandidateStyle.Flexbox)

    private fun touch(down: Long, action: Int, x: Int, y: Int) {
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x.toFloat(), y.toFloat(), 0)
        try {
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true))
        } finally {
            event.recycle()
        }
    }

    private fun tapMenuAction(details: String) {
        val automation = instrumentation.uiAutomation
        // The editor can remain the active accessibility window while the IME menu is visible.
        val bounds = Rect()
        val settings = requireNotNull(automation.serviceInfo)
        val flags = settings.flags
        try {
            settings.flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            automation.serviceInfo = settings
            val deadline = SystemClock.uptimeMillis() + 5000
            while (bounds.isEmpty && SystemClock.uptimeMillis() < deadline) {
                sequenceOf(automation.rootInActiveWindow)
                    .plus(automation.windows.asSequence().map { it.root })
                    .filterNotNull()
                    .flatMap { it.findAccessibilityNodeInfosByText(details).asSequence() }
                    .firstOrNull { it.isVisibleToUser && it.text?.toString() == details }
                    ?.getBoundsInScreen(bounds)
                if (bounds.isEmpty) SystemClock.sleep(50)
            }
        } finally {
            settings.flags = flags
            automation.serviceInfo = settings
        }
        assertFalse("Missing menu action $details", bounds.isEmpty)
        val tap = SystemClock.uptimeMillis()
        touch(tap, MotionEvent.ACTION_DOWN, bounds.centerX(), bounds.centerY())
        touch(tap, MotionEvent.ACTION_UP, bounds.centerX(), bounds.centerY())
    }

    @Test
    fun compactBnTapOffersCustomPhraseButPopupLettersStayLiteral() = checkCustomPhraseGestures(compact = true)

    @Test
    fun fullPinyinUppercaseTapOffersCustomPhraseButPopupLetterStaysLiteral() = checkCustomPhraseGestures(compact = false)

    @Test
    fun compactHorizontalSwipesMatchOnlyExactCustomPhraseLetters() =
        checkCustomPhraseGestures(compact = true, swipes = true)

    private fun checkCustomPhraseGestures(compact: Boolean, swipes: Boolean = false) {
        val ime = if (compact) "shuangpin-xiaohe" else "pinyin"
        val prefs = AppPrefs.getInstance()
        val layout = ShuangpinKeyboardLayouts.read(ime)
        val mode = prefs.candidates.mode.getValue()
        val uppercase = prefs.keyboard.keepLettersUppercase.getValue()
        val caps = prefs.keyboard.capsKeyBehavior.getValue()
        try {
            onMain {
                prefs.candidates.mode.setValue(FloatingCandidatesMode.Disabled)
                prefs.keyboard.keepLettersUppercase.setValue(false)
                prefs.keyboard.capsKeyBehavior.setValue(CapsKeyBehavior.Default)
                if (compact) ShuangpinKeyboardLayouts.write(ime, ShuangpinKeyboardLayout.Compact18)
            }
            withEditor(extraConfigFile = "config/conf/pinyin/$ime.conf", prepare = { connection ->
                connection.runImmediately {
                    val enabled = enabledIme().map { it.uniqueName }
                    if (ime !in enabled) setEnabledIme((enabled + ime).toTypedArray())
                    activateIme(ime)
                    setImConfig(ime, RawConfig().apply {
                        getOrCreate("PreeditMode").value = "Composing pinyin"
                        getOrCreate("Prediction").value = "False"
                    })
                }
                await("active $ime") { connection.runImmediately { inputMethodEntryCached.uniqueName } == ime }
            }) { session ->
                val storage = context.createDeviceProtectedStorageContext()
                val phrases = File(storage.getExternalFilesDir(null) ?: storage.filesDir, "data/pinyin/customphrase")
                val original = phrases.takeIf(File::isFile)?.readBytes()
                val lower = "小写测试词"
                val upper = "大写测试词"
                val longer = "长码测试词"
                val right = "右滑测试词"
                val reverse = "反向测试词"
                val mixed = "混合测试词"
                val values = setOf(lower, upper, longer, right, reverse, mixed)
                val label = if (compact) "bn" else "b"
                fun diagnostics() = "editor=${session.editor.text}, ${session.rowDiagnostics()}, " +
                    session.connection.runImmediately {
                        "ime=${currentIme().uniqueName}, client=$clientPreeditCached, panel=${inputPanelCached.preedit}, " +
                            "candidates=${getCandidates(0, 12).map { it.text }}"
                    }
                try {
                    phrases.parentFile!!.mkdirs()
                    phrases.writeText("b,1=$lower\nB,1=$upper\nbn,1=$longer\nn,2=$right\nnb,1=$reverse\nbB,1=$mixed\n")
                    session.connection.runImmediately { reloadPinyinCustomPhrase() }
                    fun clearInput() {
                        session.connection.runImmediately { reset() }
                        await("cleared preedit") {
                            session.editor.text.isEmpty() && session.connection.runImmediately {
                                clientPreeditCached.isEmpty() && getCandidates(0, 1).isEmpty()
                            }
                        }
                    }
                    fun expectPhrases(vararg expected: String) {
                        await("$label candidates " + expected.toList(), diagnostics = ::diagnostics) {
                            session.isPinRowReady() && expected.first() in session.visibleTexts() &&
                                session.editor.text.isNotEmpty() && session.editor.text.toString() ==
                                session.connection.runImmediately { clientPreeditCached.toString() }
                        }
                        val words = session.connection.runImmediately { getCandidates(0, 256).map { it.text } }
                        assertEquals(expected.toList(), words.filter { it in values })
                    }
                    val popupLetters = when {
                        swipes -> emptyList()
                        compact -> listOf("B", "b")
                        else -> listOf("B")
                    }
                    for (letter in popupLetters) {
                        session.pressLetterKey(label, popupLetter = letter)
                        // A literal-only candidate list need not show a horizontal row.
                        await("literal $letter from $label popup", diagnostics = ::diagnostics) {
                            session.editor.text.toString() == letter && session.connection.runImmediately {
                                clientPreeditCached.toString() == letter && getCandidates(0, 1).isNotEmpty()
                            }
                        }
                        val words = session.connection.runImmediately { getCandidates(0, 256).map { it.text } }
                        assertTrue("Missing literal $letter in $words", letter in words)
                        assertFalse("Popup $letter matched a custom phrase in $words", words.any { it in values })
                        onMain { assertFalse(session.visibleTexts().any { it in values }) }
                        if (compact && letter == "b") {
                            session.pressLetterKey(label, swipe = 1)
                            await("popup b followed by a right swipe", diagnostics = ::diagnostics) {
                                session.editor.text.toString() == "bn" && session.connection.runImmediately {
                                    clientPreeditCached.toString() == "bn" && getCandidates(0, 1).isNotEmpty()
                                }
                            }
                            val mixed = session.connection.runImmediately { getCandidates(0, 256).map { it.text } }
                            assertFalse("Mixed popup matched a custom phrase in $mixed", mixed.any { it in values })
                        }
                        clearInput()
                    }
                    val expected = when {
                        swipes -> {
                            session.pressLetterKey(label, swipe = -1)
                            expectPhrases(lower)
                            session.pressLetterKey(label, popupLetter = "B")
                            await("left swipe followed by uppercase popup", diagnostics = ::diagnostics) {
                                session.editor.text.toString() == "bB" && session.connection.runImmediately {
                                    clientPreeditCached.toString() == "bB" && getCandidates(0, 1).isNotEmpty()
                                }
                            }
                            val afterPopup = session.connection.runImmediately { getCandidates(0, 256).map { it.text } }
                            assertFalse("Popup matched a custom phrase in $afterPopup", afterPopup.any { it in values })
                            session.pressLetterKey("Backspace")
                            expectPhrases(lower)
                            session.pressLetterKey(label, swipe = 1)
                            expectPhrases(longer)
                            clearInput()
                            session.pressLetterKey(label, swipe = 1)
                            expectPhrases(right)
                            session.pressLetterKey(label, swipe = -1)
                            expectPhrases(reverse)
                            clearInput()
                            session.pressLetterKey(label)
                            session.pressLetterKey(label, swipe = 1)
                            expectPhrases(longer)
                            clearInput()
                            session.pressLetterKey(label, swipe = -1)
                            session.pressLetterKey(label, swipe = 1)
                            expectPhrases(longer)
                            session.pressLetterKey(label, popupLetter = "B")
                            await("uppercase popup on a complete code", diagnostics = ::diagnostics) {
                                session.connection.runImmediately { clientPreeditCached.toString() == "bnB" }
                            }
                            session.pressLetterKey("Backspace")
                            expectPhrases(longer)
                            longer
                        }
                        compact -> {
                            session.pressLetterKey(label)
                            expectPhrases(lower, right)
                            lower
                        }
                        else -> {
                            session.pressLetterKey("Caps")
                            session.pressLetterKey("B")
                            expectPhrases(upper)
                            upper
                        }
                    }
                    session.expectCommit(expected) {
                        if (!session.isPinRowReady()) return@expectCommit null
                        session.visibleHolders().firstOrNull { it.text == expected }?.itemView
                    }
                } finally {
                    if (original != null) phrases.writeBytes(original)
                    else if (phrases.exists()) assertTrue(phrases.delete())
                    session.connection.runImmediately { reloadPinyinCustomPhrase() }
                }
            }
        } finally {
            onMain {
                if (compact) ShuangpinKeyboardLayouts.write(ime, layout)
                prefs.keyboard.capsKeyBehavior.setValue(caps)
                prefs.keyboard.keepLettersUppercase.setValue(uppercase)
                prefs.candidates.mode.setValue(mode)
            }
        }
    }

    private fun UiSession.pressLetterKey(label: String, popupLetter: String? = null, swipe: Int = 0) {
        var deltaX = 0
        val point = IntArray(2)
        fun center(view: View): Boolean {
            if (!view.isShown || view.width == 0 || view.height == 0) return false
            view.getLocationOnScreen(point)
            point[0] += view.width / 2
            point[1] += view.height / 2
            return true
        }
        await("visible $label key") {
            val key = inputView.allViews.filterIsInstance<KeyView>().firstOrNull {
                it.isShown && when (label) {
                    "Caps" -> it.def.viewId == R.id.button_caps
                    "Backspace" -> it.def.viewId == R.id.button_backspace
                    else -> it is TextKeyView && matchesLetterLabel(it, label)
                }
            }
            if (key == null || !center(key)) return@await false
            deltaX = (swipe * key.swipeThresholdX * 1.5f).toInt()
            true
        }
        val down = SystemClock.uptimeMillis()
        touch(down, MotionEvent.ACTION_DOWN, point[0], point[1])
        try {
            if (swipe != 0) {
                point[0] += deltaX
                touch(down, MotionEvent.ACTION_MOVE, point[0], point[1])
            } else if (popupLetter != null) {
                val defaultChoice = label == "bn" && popupLetter == "B"
                val popup = InputView::class.java.getDeclaredField("popup").apply { isAccessible = true }
                    .get(inputView) as PopupComponent
                await("$popupLetter in $label popup") {
                    val choice = popup.root.allViews.filterIsInstance<AutoScaleTextView>()
                        .firstOrNull { it.isShown && it.text.toString() == popupLetter }
                    val cell = choice?.parent as? View ?: return@await false
                    if (defaultChoice) return@await cell.width > 0
                    if (!center(cell)) return@await false
                    // PopupKeyboardFocusResolver reserves the upper part for the row above.
                    point[1] += cell.height * 2 / 5
                    true
                }
                if (!defaultChoice) touch(down, MotionEvent.ACTION_MOVE, point[0], point[1])
            }
        } finally {
            touch(down, MotionEvent.ACTION_UP, point[0], point[1])
        }
    }

    private fun matchesLetterLabel(key: TextKeyView, label: String): Boolean =
        key.mainText.text.toString().let { it == label || (label == "l;" && it == "l") }

    @Test
    fun compactLongPressPinsAndDeletesCandidateAfterRelease() = checkCandidatePin(compact = true)

    @Test
    fun ordinaryLongPressPinsAndUnpinsWithoutEditingCustomPhrases() = checkCandidatePin(compact = false)

    private fun checkCandidatePin(compact: Boolean) {
        val ime = "shuangpin-xiaohe"
        val prefs = AppPrefs.getInstance()
        val mode = prefs.candidates.mode
        val previousMode = mode.getValue()
        val storage = context.createDeviceProtectedStorageContext()
        val root = File(storage.getExternalFilesDir(null) ?: storage.filesDir, "data/pinyin")
        val pins = File(root, if (compact) "compact-pins" else "candidate-pins")
        val phrases = File(root, "customphrase")
        val originals = (if (compact) listOf(pins) else listOf(pins, phrases))
            .associateWith { it.takeIf(File::isFile)?.readBytes() }
        val fixture = "ma,1=马\nma,3=保留词组\nma,-1=禁用词组\n"
        try {
            onMain { mode.setValue(FloatingCandidatesMode.Disabled) }
            withEditor(extraConfigFile = "config/conf/pinyin/$ime.conf", prepare = { connection ->
                connection.runImmediately {
                    val enabled = enabledIme().map { it.uniqueName }
                    if (ime !in enabled) setEnabledIme((enabled + ime).toTypedArray())
                    activateIme(ime)
                    setImConfig(ime, RawConfig().apply {
                        getOrCreate("Prediction").value = "False"
                        getOrCreate("SpellEnabled").value = "False"
                        getOrCreate("SymbolsEnabled").value = "False"
                    })
                }
                await("Xiaohe input method") {
                    connection.runImmediately { inputMethodEntryCached.uniqueName } == ime
                }
            }) { session ->
                fun typeCode(code: String = "ni") {
                    session.type(code) { text ->
                        val layout = Shuangpin18Keys.modeAction(compact)
                        sendKey(layout.sym, layout.states)
                        sendKey(layout.sym, layout.states, up = true)
                        if (!compact) {
                            text.forEach { sendKey(it.toString(), states = KeyStates.Virtual.states) }
                            return@type
                        }
                        val groups = Shuangpin18Keys.groups
                        val actions = Shuangpin18Keys.configurationActions(groups) +
                            text.map { letter -> Shuangpin18Keys.action(groups.single { letter in it }) }
                        actions.forEach { action ->
                            sendKey(action.sym, action.states)
                            sendKey(action.sym, action.states, up = true)
                        }
                    }
                    await("settled row for $code (compact=$compact)", diagnostics = { session.rowDiagnostics() }) {
                        session.isPinRowReady() && session.visibleHolders().size >= 2
                    }
                }
                fun pressAndTap(word: String, label: String) {
                    val point = IntArray(2)
                    await("visible candidate $word", diagnostics = { session.rowDiagnostics() }) {
                        if (!session.isPinRowReady()) return@await false
                        val view = session.visibleHolders().firstOrNull { it.text == word }?.itemView
                            ?: return@await false
                        view.getLocationOnScreen(point)
                        point[0] += view.width / 2
                        point[1] += view.height / 2
                        view.isLongClickable && view.isShown
                    }
                    val down = SystemClock.uptimeMillis()
                    touch(down, MotionEvent.ACTION_DOWN, point[0], point[1])
                    try {
                        SystemClock.sleep(prefs.keyboard.longPressDelay.getValue().toLong() + 350)
                    } finally {
                        touch(down, MotionEvent.ACTION_UP, point[0], point[1])
                    }
                    await("released menu for $word with $label") {
                        val menu = session.ordinaryMenu()?.menu ?: return@await false
                        val labels = (0 until menu.size()).map { menu.getItem(it).title.toString() }
                        labels.first() == word && label in labels &&
                            labels.any { it.isCandidateFrequencyResetActionText() } &&
                            session.inputView.context.getString(R.string.block_candidate) in labels
                    }
                    // The popup can expose its final accessibility bounds
                    // before its animated list reaches the touch position.
                    instrumentation.uiAutomation.waitForIdle(300, 3_000)
                    tapMenuAction(label)
                    await("closed $label menu") { session.ordinaryMenu() == null }
                }
                try {
                    if (pins.exists()) assertTrue(pins.delete())
                    if (!compact) {
                        root.mkdirs()
                        phrases.writeText(fixture)
                    }
                    session.connection.runImmediately { reloadPinyinCustomPhrase() }
                    typeCode()
                    lateinit var first: String
                    lateinit var word: String
                    onMain {
                        val visible = session.visibleHolders()
                        first = visible.first().text
                        word = visible.drop(1).first { holder ->
                            session.connection.runImmediately {
                                getCandidateActionsIfCurrent(holder.idx, holder.text)?.any { it.id == 1 } == true
                            }
                        }.text
                    }
                    pressAndTap(word, session.inputView.context.getString(R.string.pin_candidate))
                    await("pinned $word and persisted selection") {
                        session.isLuaRowReady() && session.visibleTexts().first() == word &&
                            pins.isFile && pins.length() > 0
                    }
                    session.connection.runImmediately { reloadPinyinCustomPhrase() }
                    typeCode()
                    onMain {
                        assertEquals(word, session.visibleHolders().first().text)
                    }
                    val unpin = session.inputView.context.getString(R.string.unpin_candidate)
                    pressAndTap(word, unpin)
                    await("restored original order after unpinning $word", diagnostics = {
                        "first=$first, pins=${pins.length()}, ${session.luaDiagnostics()}"
                    }) {
                        session.isLuaRowReady() && session.visibleTexts().first() == first && pins.length() == 0L
                    }
                    session.connection.runImmediately { reloadPinyinCustomPhrase() }
                    typeCode()
                    // The viewport can rebind the row while the commit observer
                    // starts. Resolve and click the current holder in one turn.
                    session.expectCommit(word) {
                        if (!session.isPinRowReady()) return@expectCommit null
                        val visible = session.visibleHolders()
                        assertEquals(first, visible.first().text)
                        val target = visible.firstOrNull { it.text == word } ?: return@expectCommit null
                        val adapter = session.row.adapter as HorizontalCandidateViewAdapter
                        val position = target.bindingAdapterPosition
                        val candidate = adapter.candidates.getOrNull(position) ?: return@expectCommit null
                        val nativeIndex = candidate.nativeIndex.takeIf { it >= 0 } ?: (position + adapter.indexOffset)
                        target.itemView.takeIf {
                            it.isAttachedToWindow && it.isShown && it.isEnabled && it.isClickable &&
                                target.idx >= 0 && target.idx == nativeIndex && target.candidate == candidate &&
                                session.row.findViewHolderForAdapterPosition(position) === target
                        }
                    }
                    if (!compact) {
                        assertEquals(fixture, phrases.readText())
                        fun currentMa(first: Boolean): Pair<Int, Array<CandidateAction>> {
                            typeCode("ma")
                            var details = ""
                            lateinit var result: Pair<Int, Array<CandidateAction>>
                            await("current 马 actions (first=$first)", diagnostics = {
                                "${session.rowDiagnostics()}, $details"
                            }) {
                                if (!session.isPinRowReady()) return@await false
                                val visible = session.visibleHolders()
                                details = "visible=${visible.map { it.idx to it.text }}"
                                val holder = visible.firstOrNull { it.text == "马" } ?: return@await false
                                if (first && holder !== visible.first()) return@await false
                                assertEquals(holder.candidate.nativeIndex, holder.idx)
                                val index = holder.idx
                                val text = holder.text
                                val actions = session.connection.runImmediately {
                                    getCandidateActionsIfCurrent(index, text)
                                } ?: return@await false
                                result = index to actions
                                true
                            }
                            if (first) onMain { assertEquals("马", session.visibleTexts().first()) }
                            return result
                        }
                        val (original, originalActions) = currentMa(first = true)
                        val held = originalActions.single { it.id == 2 && it.icon == "unpin-candidate" }
                        // Same text, index and action, but a new composition.
                        val (retyped, freshActions) = currentMa(first = true)
                        assertEquals(original, retyped)
                        assertTrue(freshActions.any { it.id == held.id && it.icon == held.icon })
                        assertFalse(session.connection.runImmediately {
                            triggerCandidateActionIfCurrent(original, "马", held.id, held.text, held.icon)
                        })
                        pressAndTap("马", unpin)
                        await("saved custom phrase override") {
                            session.isLuaRowReady() && pins.isFile && pins.readText().contains(",-1=@马")
                        }
                        session.connection.runImmediately { reloadPinyinCustomPhrase() }
                        val (natural, actions) = currentMa(first = false)
                        assertTrue("马 index=$natural actions=${actions.toList()}",
                            actions.any { it.id == 1 && it.icon == "pin-candidate" } && actions.none { it.id == 2 })
                        assertEquals(fixture, phrases.readText())
                    }
                } finally {
                    session.connection.runImmediately {
                        reset()
                        val layout = Shuangpin18Keys.modeAction(false)
                        sendKey(layout.sym, layout.states)
                        sendKey(layout.sym, layout.states, up = true)
                        originals.forEach { (file, bytes) ->
                            if (bytes != null) file.writeBytes(bytes)
                            else if (file.exists()) assertTrue(file.delete())
                        }
                        reloadPinyinCustomPhrase()
                    }
                }
            }
        } finally {
            onMain { mode.setValue(previousMode) }
        }
    }

    private fun checkExpandedLongPress(style: ExpandedCandidateStyle) {
        val prefs = AppPrefs.getInstance()
        val layout = prefs.keyboard.expandedCandidateStyle
        val mode = prefs.candidates.mode
        val previousLayout = layout.getValue()
        val previousMode = mode.getValue()
        try {
            onMain {
                layout.setValue(style)
                mode.setValue(FloatingCandidatesMode.Disabled)
            }
            withEditor { session ->
                session.type("shi")
                await("settled shi row", diagnostics = { session.rowDiagnostics() }) { session.isLuaRowReady() }
                val window = session.expand()
                assertEquals(style.name + "ExpandedCandidateWindow", window.javaClass.simpleName)
                lateinit var target: CandidateViewHolder
                var previous: CandidateViewHolder? = null
                val point = IntArray(2)
                await("stationary, fully visible $style candidate") {
                    val list = session.inputView.allViews.filterIsInstance<RecyclerView>()
                        .firstOrNull { it.adapter === window.adapter } ?: return@await false
                    // A bound row can still be sliding in from above the keyboard.
                    val panel = session.wm.view.getChildAt(0) ?: return@await false
                    if (panel.translationY != 0f || list.isLayoutRequested || list.isAnimating ||
                        list.hasPendingAdapterUpdates()) return@await false
                    target = list.findViewHolderForAdapterPosition(1) as? CandidateViewHolder ?: return@await false
                    val view = target.itemView
                    val bounds = Rect()
                    if (!view.isLongClickable || !view.isShown || !view.getLocalVisibleRect(bounds) ||
                        bounds != Rect(0, 0, view.width, view.height)) return@await false
                    val location = IntArray(2).also(view::getLocationOnScreen)
                    val stable = previous === target && location.contentEquals(point)
                    previous = target
                    location.copyInto(point)
                    stable
                }
                point[0] += target.itemView.width / 2
                point[1] += target.itemView.height / 2
                val highlight = CandidateItemUi::class.java.getDeclaredField("menuHighlight").apply { isAccessible = true }
                val automation = instrumentation.uiAutomation
                val word = target.text
                fun checkHighlight() {
                    assertTrue("$style lost the pressed item $word", target.itemView.isAttachedToWindow)
                    assertEquals(word, target.text)
                    assertEquals(true, highlight.get(target.ui))
                    assertTrue(session.visibleHolders().all { highlight.get(it.ui) == false })
                    assertEquals(word, session.ordinaryMenu()?.menu?.getItem(0)?.title?.toString())
                }
                val down = SystemClock.uptimeMillis()
                touch(down, MotionEvent.ACTION_DOWN, point[0], point[1])
                try {
                    SystemClock.sleep(prefs.keyboard.longPressDelay.getValue().toLong() + 350)
                    instrumentation.waitForIdleSync()
                    onMain { checkHighlight() }
                } finally {
                    touch(down, MotionEvent.ACTION_UP, point[0], point[1])
                }
                automation.waitForIdle(300, 3000)
                lateinit var details: String
                onMain {
                    checkHighlight()
                    details = session.inputView.context.getString(R.string.candidate_card_details)
                    assertEquals(details, session.ordinaryMenu()?.menu?.getItem(1)?.title?.toString())
                }
                tapMenuAction(details)
                val info = BaseInputView::class.java.getDeclaredField("candidateInfoPopup").apply { isAccessible = true }
                await("opened $style details and restored highlight") {
                    session.ordinaryMenu() == null && highlight.get(target.ui) == null &&
                        (info.get(session.inputView) as? CandidateInfoPopup)?.isShowing == true
                }
                onMain { (info.get(session.inputView) as CandidateInfoPopup).dismiss() }
            }
        } finally {
            onMain {
                layout.setValue(previousLayout)
                mode.setValue(previousMode)
            }
        }
    }

    @Test
    fun narrowRowKeepsTheHigherScoringReadingSelectableInExpansion() = withEditor { session ->
        session.type("cen")
        session.constrainRow((120 * context.resources.displayMetrics.density).toInt())
        session.type("cen")
        await("settled narrow cen row", diagnostics = { session.rowDiagnostics() }) {
            session.isLuaRowReady() && session.visibleTexts().firstOrNull() == "岑"
        }
        onMain { assertFalse("参 should not displace ordinary candidates", "参" in session.visibleTexts()) }
        val expanded = session.expand()
        val rare = session.expandedHolder(expanded, "参")
        onMain { assertFalse(rare.candidate.isDeferredFallback) }
        session.expectCommit("参", rare.itemView)
    }

    @Test
    fun allDeferredEnglishCandidatesCanExpandAndCommit() = withEditor(
        extraConfigFile = "config/conf/blocked-candidates.conf",
        prepare = { connection ->
            connection.runImmediately {
                setImConfig("pinyin", RawConfig().apply {
                    getOrCreate("SpellEnabled").value = "True"
                    getOrCreate("SymbolsEnabled").value = "False"
                    getOrCreate("FirstPageMixedEnglishQuota").value = "0"
                    getOrCreate("PartialSpLength").value = "0"
                })
            }
        },
    ) { session ->
        session.type("orange")
        // Isolate the deferred English choices from ordinary Chinese readings.
        val snapshot = session.connection.runImmediately {
            val before = getCandidateViewportSnapshot(256)
            assertTrue(before.candidates.any { it.text == "orange" && it.isDeferredFallback })
            val ordinary = before.candidates.filterNot { it.isDeferredFallback }.map { it.text }.distinct()
            ordinary.forEach { assertTrue(addBlockedCandidate("pinyin", false, it)) }
            getCandidateViewportSnapshot(256)
        }
        assertTrue("Expected only deferred choices: ${snapshot.candidates.take(8)}",
            snapshot.total > 0 && snapshot.candidates.all { it.isDeferredFallback })
        await("expand button for empty first page", diagnostics = { session.rowDiagnostics() }) {
            session.visibleHolders().isEmpty() &&
                session.inputView.findViewById<View>(R.id.expand_candidate_btn)?.isShown == true
        }
        val expanded = session.expand()
        session.expectCommit("orange", session.expandedHolder(expanded, "orange").itemView)
    }

    @Test
    fun horizontalDigitCommitsTheVisibleWordAcrossDeferredSymbols() = withEditor(prepare = { connection ->
        connection.runImmediately {
            setImConfig("pinyin", RawConfig().apply {
                getOrCreate("FoldSymbolCandidates").value = "False"
                getOrCreate("FirstPageSymbolQuota").value = "0"
            })
        }
    }) { session ->
        session.type("kaishi")
        await("settled sparse horizontal row", diagnostics = { session.luaDiagnostics() }) {
            session.isLuaRowReady() && session.visibleHolders().getOrNull(1)?.idx == 3
        }
        val bulk = session.connection.runImmediately { getCandidates(0, 4) }
        assertEquals(listOf("开始", "▶️", "🔛"), bulk.take(3).map { it.text })
        val expected = bulk[3].text
        onMain {
            assertEquals(expected, session.visibleHolders()[1].text)
            val keyboard = session.inputView.allViews.filterIsInstance<TextKeyboard>().first { it.isShown }
            TextKeyboard::class.java.getDeclaredMethod(
                "onAction", KeyAction::class.java, KeyActionListener.Source::class.java
            ).apply { isAccessible = true }.invoke(
                keyboard, KeyAction.CommitAction("2"), KeyActionListener.Source.Keyboard,
            )
        }
        await("digit 2 commits $expected", diagnostics = { session.editor.text.toString() }) {
            session.editor.text.toString() == expected && BaseInputConnection.getComposingSpanStart(session.editor.text) == -1 &&
                session.connection.runImmediately { isEmpty() }
        }
    }

    @Test
    fun hiddenSourceEmojisRenderTogetherAndTapTheMappedChoice() = withEditor { session ->
        session.type("cha")
        session.constrainRow((96 * context.resources.displayMetrics.density).toInt())
        session.type("cha")
        onMain {
            assertFalse("叉 must be outside the actual horizontal row", session.visibleTexts().contains("叉"))
        }
        val expanded = session.expand()
        assertChaGroups(session, expanded, sourceMustBeExpanded = true)
        val alternative = session.expandedHolder(expanded, "❎")
        onMain {
            assertEquals("❎", alternative.ui.text.text.toString())
            assertEquals(alternative.candidate.nativeIndex, alternative.idx)
        }
        session.capture("emoji-expansion-ui.png")
        // Screenshot capture can yield while Paging replaces a bound holder.
        session.expectCommit("❎", session.expandedHolder(expanded, "❎").itemView)
    }

    @Test
    fun naturalWidthKeepsOneEmojiAndDeferredChaGroupsContiguous() = withEditor(prepare = { connection ->
        connection.runImmediately {
            setImConfig("pinyin", RawConfig().apply { getOrCreate("FirstPageSymbolQuota").value = "1" })
        }
    }) { session ->
        session.type("cha")
        onMain {
            assertTrue("The actual first page must have at most one emoji",
                session.visibleTexts().count { it in CHA_SYMBOLS } <= 1)
        }
        val expanded = session.expand()
        assertChaGroups(session, expanded, sourceMustBeExpanded = false)
        val alternative = session.expandedHolder(expanded, "❎")
        onMain {
            assertEquals(alternative.candidate.textWithComment(), alternative.ui.text.text.toString())
        }
        session.capture("emoji-expansion-natural-ui.png")
        session.expectCommit("❎", session.expandedHolder(expanded, "❎").itemView)
    }

    @Test
    fun visibleSourceBeyondPageUnfoldsButFirstPageHeadKeepsItsPopup() = withEditor { session ->
        session.type("kaishi")
        await("normal first-page folded head") {
            session.visibleHolders().any { it.text == "▶️" }
        }
        var sourceWidth = 0
        onMain {
            val source = session.visibleHolders().first { it.text == "开始" }
            sourceWidth = source.itemView.width + session.row.paddingLeft + session.row.paddingRight + 1
        }
        session.constrainRow(sourceWidth)
        session.type("kaishi")
        await("source visible and head outside actual first page", diagnostics = { session.rowDiagnostics() }) {
            val values = session.visibleTexts()
            "开始" in values && "▶️" !in values
        }
        val expanded = session.expand()
        await("expanded unfolded start group") {
            val values = expanded.adapter.snapshot().items.map { it.text }
            val head = values.indexOf("▶️")
            head >= 0 && values.getOrNull(head + 1) == "🔛"
        }
        val head = session.expandedHolder(expanded, "▶️")
        onMain {
            assertEquals("▶️(开始)", head.candidate.textWithComment())
            assertEquals("▶️(开始)", head.ui.text.text.toString())
            head.ui.root.performLongClick()
        }
        SystemClock.sleep(250)
        instrumentation.waitForIdleSync()
        onMain {
            assertFalse("An unfolded expanded head must not open a folded-choice popup",
                session.popup()?.isShowing == true)
            session.dismissOrdinaryMenu()
        }
        session.capture("emoji-expansion-source-visible-ui.png")

        onMain {
            session.wm.attachWindow(KeyboardWindow)
            session.restoreRow()
        }
        session.type("kaishi")
        await("restored normal first-page head and gestures") {
            session.visibleHolders().any { it.text == "▶️" && it.ui.root.isLongClickable }
        }
        onMain {
            val foldedHead = session.visibleHolders().first { it.text == "▶️" }
            assertEquals("…", foldedHead.candidate.comment)
            assertEquals("▶️…", foldedHead.ui.text.text.toString())
        }
        await("restored first-page long press", diagnostics = { session.rowDiagnostics() }) {
            session.visibleHolders().firstOrNull { it.text == "▶️" }?.ui?.root?.performLongClick() == true
        }
        await("real first-page folded popup") {
            session.popup()?.isShowing == true && session.popupLabels().any {
                it.text.toString() == "🔛" && it.isShown && it.width > 0 && it.height > 0
            }
        }
        lateinit var option: TextView
        onMain {
            option = session.popupLabels().first { it.text.toString() == "🔛" }
            assertNotNull(option)
        }
        SystemClock.sleep(200)
        instrumentation.waitForIdleSync()
        onMain {
            assertTrue("The folded popup must remain visible after rendering", session.popup()?.isShowing == true)
            assertTrue("The folded alternative must be visible", option.isShown && option.width > 0 && option.height > 0)
        }
        session.capture("emoji-first-page-folded-popup-ui.png")
        session.expectCommit("🔛", option)
    }

    @Test
    fun floatingUsesFixedPagesAndKeepsDeferredChaChoicesContiguous() = withEditor { session ->
        val mode = AppPrefs.getInstance().candidates.mode
        val preferences = mode.sharedPreferences
        val originalPresent = preferences.contains(mode.key)
        val originalRawValue = preferences.getString(mode.key, null)
        try {
            onMain { mode.setValue(FloatingCandidatesMode.InputDevice) }
            instrumentation.waitForIdleSync()
            session.connection.runImmediately {
                setImConfig("pinyin", RawConfig().apply {
                    getOrCreate("PageSize").value = "3"
                    getOrCreate("FirstPageSymbolQuota").value = "1"
                })
                assertEquals("3", getImConfig("pinyin")["cfg"]["PageSize"].value)
            }
            session.type("cha")
            val initialFloating = session.floatingView()
            await("horizontal viewport owner") {
                session.inputView.handleEvents && !initialFloating.handleEvents && session.row.isShown
            }
            onMain { mode.setValue(FloatingCandidatesMode.Always) }
            session.type("cha")
            val floating = session.floatingView()
            await("floating viewport owner", diagnostics = {
                "mode=${mode.getValue()}, floatingEvents=${floating.handleEvents}, " +
                    "floatingShown=${floating.isShown}, ${session.rowDiagnostics()}"
            }) {
                mode.getValue() == FloatingCandidatesMode.Always && floating.handleEvents &&
                    floating.isShown && !session.row.isShown
            }
            var automaticAccepted = false
            await("configured native floating first page", diagnostics = { session.floatingPage(floating).toString() }) {
                if (!automaticAccepted) {
                    automaticAccepted = session.connection.runImmediately {
                        val snapshot = getCandidateViewportSnapshot(128)
                        snapshot.foldingEnabled &&
                            setCandidateViewportIfCurrent(snapshot.revision, 0, intArrayOf(), -2)
                    }
                }
                val snapshot = session.connection.runImmediately { getCandidateViewportSnapshot(128) }
                val page = session.floatingPage(floating)
                automaticAccepted && snapshot.foldingEnabled && !page.hasPrev &&
                    page.candidates.isNotEmpty() && page.candidates.size <= 3 &&
                    page.candidates.map { it.nativeIndex } == snapshot.candidates.filterNot { it.isDeferredFallback }.take(3).map { it.nativeIndex }
            }
            val snapshot = session.connection.runImmediately { getCandidateViewportSnapshot(128) }
            val firstPage = assertFloatingPage(session, floating)
            onMain {
                val symbols = snapshot.candidates.filter { it.symbolSourceId >= 0 }.map { it.nativeIndex }.toSet()
                assertTrue("The fixed first page must contain at most one native symbol",
                    firstPage.candidates.count { it.nativeIndex in symbols } <= 1)
            }
            session.capture("emoji-floating-first-page-ui.png")

            val deferredNative = snapshot.candidates.filterNot { item ->
                firstPage.candidates.any { it.nativeIndex == item.nativeIndex }
            }
            val red = deferredNative.indexOfFirst { it.text == "❌" }
            val green = deferredNative.indexOfFirst { it.text == "❎" }
            assertTrue("Tea must remain available in the fixed-page native sequence",
                snapshot.candidates.any { it.text == "🍵" })
            assertTrue("The fixture must defer the 叉 group after the fixed first page", red >= 0)
            assertEquals("Native deferred 叉 choices must be contiguous", red + 1, green)
            val nativeChoices = listOf(deferredNative[red], deferredNative[green])
            assertEquals("The deferred choices must retain distinct native IDs", 2,
                nativeChoices.map { it.nativeIndex }.toSet().size)
            session.connection.runImmediately {
                nativeChoices.forEach { candidate ->
                    assertEquals(-1, candidate.selectionActionId)
                    assertNull(candidate.actionSourceText)
                    assertFalse(candidate.comment.contains("…"))
                    assertTrue(getCandidateActions(candidate.nativeIndex).none { it.icon == "folded-symbol" })
                }
            }

            val deferredPages = mutableListOf<CandidateWord>()
            var page = firstPage
            var pageNumber = 1
            while (deferredPages.none { it.text == "❎" }) {
                assertTrue("The fixed pages must retain the deferred 叉 group", page.hasNext)
                session.nextFloatingPage(floating)
                page = assertFloatingPage(session, floating)
                pageNumber++
                assertTrue("Every later page must be marked as a continuation", page.hasPrev)
                page.candidates.forEach { candidate ->
                    assertFalse("Only first-page symbols may retain fold markers", candidate.comment.contains("…"))
                }
                deferredPages.addAll(page.candidates)
                assertEquals("Floating pagination must preserve the native deferred sequence",
                    deferredNative.take(deferredPages.size).map { it.nativeIndex },
                    deferredPages.map { it.nativeIndex })
                if (pageNumber == 2) session.capture("emoji-floating-second-page-ui.png")
            }
            val displayedRed = deferredPages.indexOfFirst { it.text == "❌" }
            val displayedGreen = deferredPages.indexOfFirst { it.text == "❎" }
            assertTrue("The displayed suffix must include ❌", displayedRed >= 0)
            assertEquals("A page boundary must not split the source order", displayedRed + 1, displayedGreen)
            val alternativePosition = page.candidates.indexOfFirst { it.text == "❎" }
            lateinit var alternative: View
            onMain { alternative = session.floatingUi(floating).root.getChildAt(alternativePosition) }
            session.capture("emoji-floating-deferred-choices-ui.png")
            session.expectCommit("❎", alternative)

            onMain { mode.setValue(FloatingCandidatesMode.InputDevice) }
            instrumentation.waitForIdleSync()
            session.type("cha")
            val restoredFloating = session.floatingView()
            await("returned horizontal viewport owner") {
                session.inputView.handleEvents && !restoredFloating.handleEvents && session.row.isShown
            }
        } finally {
            onMain {
                preferences.edit().apply {
                    if (originalPresent) putString(mode.key, originalRawValue) else remove(mode.key)
                }.apply()
            }
            instrumentation.waitForIdleSync()
            assertEquals("Restore exact floating preference presence", originalPresent, preferences.contains(mode.key))
            assertEquals("Restore the exact floating preference value", originalRawValue,
                preferences.getString(mode.key, null))
        }
    }

    @Test
    fun incompleteShuangpinKeepsLuaCandidatesTogetherAcrossExpansion() = checkLuaExpansion(-1)

    @Test
    fun zeroSymbolQuotaKeepsLuaCandidatesTogetherAcrossExpansion() = checkLuaExpansion(0)

    private fun checkLuaExpansion(symbolQuota: Int) {
        val ime = "shuangpin-xiaohe"
        withEditor(extraConfigFile = "config/conf/pinyin/$ime.conf", prepare = { connection ->
            connection.runImmediately {
                val enabled = enabledIme().map { it.uniqueName }
                if (ime !in enabled) setEnabledIme((enabled + ime).toTypedArray())
                activateIme(ime)
                assertEquals(ime, currentIme().uniqueName)
                setImConfig(ime, getImConfig(ime)["cfg"].apply {
                    getOrCreate("Prediction").value = "False"
                    getOrCreate("SymbolsEnabled").value = "True"
                    getOrCreate("FoldSymbolCandidates").value = "True"
                    getOrCreate("PartialSpLength").value = "2"
                    getOrCreate("FirstPageSymbolQuota").value = symbolQuota.toString()
                    getOrCreate("PinyinAnnotation").value = "Do not show"
                })
            }
            await("Xiaohe input method") {
                connection.runImmediately { inputMethodEntryCached.uniqueName } == ime
            }
        }) { session ->
            val mode = AppPrefs.getInstance().candidates.mode
            val oldMode = mode.sharedPreferences.getString(mode.key, null)
            try {
                onMain { mode.setValue(FloatingCandidatesMode.Disabled) }
                for (keys in listOf("uij", "riq")) {
                    for (width in listOf(220, 280, null)) {
                        session.type(keys) { text ->
                            val layout = Shuangpin18Keys.modeAction(false)
                            sendKey(layout.sym, layout.states)
                            sendKey(layout.sym, layout.states, up = true)
                            text.forEach { sendKey(it.toString(), states = KeyStates.Virtual.states) }
                        }
                        if (width == null) {
                            onMain { session.restoreRow() }
                        } else {
                            session.constrainRow(context.dp(width))
                        }
                        val label = "$keys width=$width"
                        val firstRow = session.awaitLuaRow(label)
                        val (revision, native) = session.connection.runImmediately {
                            getCandidateViewportSnapshot(1).revision to getCandidates(0, 128)
                        }
                        val lua = native.filter { it.isLuaCandidate }
                        assertEquals("Lua metadata must reach the real JNI bridge for $keys", 3, lua.size)
                        val expanded = session.expand()
                        await("expanded Lua alternatives for $label", diagnostics = {
                            session.luaDiagnostics(expanded)
                        }) {
                            session.isLuaRowReady() && expanded.adapter.snapshot().items.isNotEmpty()
                        }
                        onMain {
                            val visible = session.visibleHolders().map { it.candidate }
                            val page = expanded.adapter.snapshot().items
                            val diagnostics = "$label revision=$revision ${session.luaDiagnostics(expanded)}"
                            assertEquals(diagnostics, revision, session.connection.runImmediately {
                                getCandidateViewportSnapshot(1).revision
                            })
                            assertEquals(diagnostics, firstRow.visibleIndices, visible.map { it.nativeIndex })
                            assertEquals(diagnostics, firstRow.offset, expanded.adapter.offset)
                            val combined = visible + page
                            if (keys == "uij") {
                                val time = native.indexOfFirst { it.text == "时间" }
                                val abbreviation = native.indexOfFirst { it.text == "杀虫剂" }
                                assertTrue(time >= 0 && abbreviation >= 0)
                                assertEquals("Preserve native ranking of 时间 and 杀虫剂",
                                    time < abbreviation,
                                    combined.indexOfFirst { it.text == "时间" } <
                                        combined.indexOfFirst { it.text == "杀虫剂" })
                            }
                            println("LUA_UI_ORDER $diagnostics")
                            val first = combined.indexOfFirst { it.isLuaCandidate }
                            assertTrue("Missing Lua candidates for $keys", first >= 0)
                            assertEquals("Lua run split for $diagnostics: ${combined.map { it.text }}",
                                lua.map { it.text }, combined.drop(first).take(3).map { it.text })
                            assertEquals(diagnostics, combined.size, combined.map { it.nativeIndex }.distinct().size)
                        }
                        val lastLua = lua.last()
                        val lastOnRow = onMainValue { session.visibleHolders().any {
                            it.candidate.nativeIndex == lastLua.nativeIndex && it.text == lastLua.text
                        } }
                        if (!lastOnRow) session.expandedHolder(expanded, lastLua.text)
                        session.capture("lua-$keys-$width.png")
                        if (lastOnRow) {
                            session.expectCommit(lastLua.text) {
                                if (!session.isPinRowReady()) null else session.visibleHolders().firstOrNull {
                                    it.candidate.nativeIndex == lastLua.nativeIndex && it.text == lastLua.text
                                }?.itemView
                            }
                        } else session.expectCommit(lastLua.text, session.expandedHolder(expanded, lastLua.text).itemView)
                    }
                }
            } finally {
                onMain {
                    mode.sharedPreferences.edit().apply {
                        if (oldMode == null) remove(mode.key) else putString(mode.key, oldMode)
                    }.apply()
                }
            }
        }
    }

    @Test
    fun englishKeyboardWildcardSwipeReachesNativeEngine() {
        val ime = "keyboard-us"
        withEditor(extraConfigFile = "config/conf/androidkeyboard.conf", prepare = { connection ->
            connection.runImmediately {
                val enabled = enabledIme().map { it.uniqueName }
                if (ime !in enabled) setEnabledIme((enabled + ime).toTypedArray())
                activateIme(ime)
                setImConfig(ime, getImConfig(ime)["cfg"].apply {
                    getOrCreate("EnableWordHint").value = "True"
                    getOrCreate("InsertSpace").value = "False"
                    getOrCreate("EnglishWildcardEnabled").value = "True"
                })
            }
        }) { session ->
            val mode = AppPrefs.getInstance().candidates.mode
            val originalMode = mode.sharedPreferences.getString(mode.key, null)
            fun send(key: String) = session.connection.runImmediately {
                sendKey(key, states = KeyStates.Virtual.states)
            }
            fun swipeStar() = onMain {
                val keyboard = session.inputView.allViews.filterIsInstance<TextKeyboard>().first { it.isShown }
                TextKeyboard::class.java.getDeclaredMethod(
                    "onAction", KeyAction::class.java, KeyActionListener.Source::class.java
                ).apply { isAccessible = true }.invoke(
                    keyboard,
                    KeyAction.CommitAction("*", swipeSymbol = true),
                    KeyActionListener.Source.Keyboard
                )
            }
            fun tapCaps() = onMain {
                val caps = session.inputView.allViews.filterIsInstance<KeyView>().single {
                    it.def.viewId == R.id.button_caps
                }
                assertTrue(caps.performClick())
            }
            fun expectFinished(text: String) {
                await("committed $text without a composing span") {
                    session.editor.text.toString() == text &&
                        BaseInputConnection.getComposingSpanStart(session.editor.text) == -1 &&
                        session.connection.runImmediately { isEmpty() }
                }
            }
            try {
                onMain { mode.setValue(FloatingCandidatesMode.Disabled) }
                send("*")
                expectFinished("*")
                session.type("cu")
                swipeStar()
                await("prefix completions") {
                    session.connection.runImmediately {
                        clientPreeditCached.toString() == "cu*" &&
                            getCandidates(0, 256).any { it.text.startsWith("cu") && it.text.length > 2 }
                    }
                }
                send("BackSpace")
                await("ordinary hints after removing the star") {
                    session.connection.runImmediately {
                        clientPreeditCached.toString() == "cu" && getCandidates(0, 1).firstOrNull()?.text == "cu"
                    }
                }
                session.connection.runImmediately { sendKey(KeySym(0xffaa), NumLockState) }
                send("m")
                await("cu*m and a visible custom candidate", diagnostics = { session.rowDiagnostics() }) {
                    session.editor.text.toString() == "cu*m" && "custom" in session.visibleTexts()
                }
                assertFalse(session.connection.runImmediately { getCandidates(0, 256).any { it.text == "customer" } })
                session.expectCommit("custom") {
                    session.visibleHolders().firstOrNull { it.text == "custom" }?.itemView
                }

                // Exercise the real TextKeyboard.onAction Caps transformation.
                session.type("cu")
                tapCaps()
                swipeStar()
                await("Caps wildcard preedit") {
                    session.connection.runImmediately { clientPreeditCached.toString() == "cu*" }
                }
                send("BackSpace")
                tapCaps()

                session.connection.runImmediately {
                    setImConfig(ime, getImConfig(ime)["cfg"].apply {
                        getOrCreate("EnglishWildcardEnabled").value = "True"
                    })
                }
                session.type("internationalizatio")
                send("*")
                await("19-letter prefix plus wildcard") {
                    session.connection.runImmediately {
                        clientPreeditCached.toString() == "internationalizatio*" &&
                            getCandidates(0, 256).any { it.text == "internationalization" }
                    }
                }

                session.connection.runImmediately {
                    setImConfig(ime, getImConfig(ime)["cfg"].apply {
                        getOrCreate("EnglishWildcardEnabled").value = "False"
                    })
                }
                session.type("cu")
                swipeStar()
                expectFinished("cu*")
                session.type("cu")
                send("*")
                expectFinished("cu*")
            } finally {
                onMain { mode.sharedPreferences.edit().putString(mode.key, originalMode).apply() }
            }
        }
    }

    @Test
    fun englishKeyboardDoesNotDuplicatePrependedRawCandidates() {
        val ime = "keyboard-us"
        withEditor(extraConfigFile = "config/conf/androidkeyboard.conf", prepare = { connection ->
            connection.runImmediately {
                val enabled = enabledIme().map { it.uniqueName }
                if (ime !in enabled) setEnabledIme((enabled + ime).toTypedArray())
                activateIme(ime)
                setImConfig(ime, getImConfig(ime)["cfg"].apply {
                    getOrCreate("EnableWordHint").value = "True"
                    getOrCreate("InsertSpace").value = "False"
                    getOrCreate("EnglishWildcardEnabled").value = "True"
                })
            }
        }) { session ->
            val mode = AppPrefs.getInstance().candidates.mode
            val originalMode = mode.sharedPreferences.getString(mode.key, null)
            try {
                onMain { mode.setValue(FloatingCandidatesMode.Disabled) }

                session.type("an")
                await("an candidates") {
                    session.connection.runImmediately {
                        val candidates = getCandidates(0, 256).map { it.text }
                        candidates.contains("and") && candidates.count { it == "an" } == 1
                    }
                }
                session.connection.runImmediately {
                    val candidates = getCandidates(0, 256).map { it.text }
                    assertEquals(1, candidates.count { it == "an" })
                    assertTrue("Spell result must retain and", candidates.contains("and"))
                }

                session.type("cant")
                await("cant candidates") {
                    session.connection.runImmediately {
                        val candidates = getCandidates(0, 256).map { it.text }
                        candidates.contains("can't") && candidates.count { it == "cant" } == 1
                    }
                }
                session.connection.runImmediately {
                    val candidates = getCandidates(0, 256).map { it.text }
                    assertEquals(1, candidates.count { it == "cant" })
                    assertTrue("Spell result must retain can't", candidates.contains("can't"))
                }
                session.expectCommit("can't", session.visibleHolders().first { it.text == "can't" }.itemView)
            } finally {
                onMain { mode.sharedPreferences.edit().putString(mode.key, originalMode).apply() }
            }
        }
    }

    @Test
    fun xiaohe26HorizontalRowShowsContractionAndBugEmojiWithoutOverlongCompletions() =
        checkXiaoheEnglishCandidates(ShuangpinKeyboardLayout.Full)

    @Test
    fun xiaohe18HorizontalRowShowsContractionAndBugEmojiWithoutOverlongCompletions() =
        checkXiaoheEnglishCandidates(ShuangpinKeyboardLayout.Compact18)

    private fun checkXiaoheEnglishCandidates(layout: ShuangpinKeyboardLayout) {
        val ime = "shuangpin-xiaohe"
        // Only opt into writing learning history on a disposable emulator.
        val learn = InstrumentationRegistry.getArguments().getString("xiaoheLearning") == "true"
        val prefs = AppPrefs.getInstance()
        val originalLayout = ShuangpinKeyboardLayouts.read(ime)
        val mode = prefs.candidates.mode.getValue()
        val uppercase = prefs.keyboard.keepLettersUppercase.getValue()
        try {
            onMain {
                prefs.candidates.mode.setValue(FloatingCandidatesMode.Disabled)
                prefs.keyboard.keepLettersUppercase.setValue(false)
                ShuangpinKeyboardLayouts.write(ime, layout)
            }
            withEditor(extraConfigFile = "config/conf/pinyin/$ime.conf", allowLearning = learn, prepare = { connection ->
                connection.runImmediately {
                    val enabled = enabledIme().map { it.uniqueName }
                    if (ime !in enabled) setEnabledIme((enabled + ime).toTypedArray())
                    activateIme(ime)
                    val settings = mapOf(
                        "PreeditMode" to "Composing pinyin",
                        "PinyinInPreedit" to "False",
                        "SpellEnabled" to "True",
                        "Prediction" to "False",
                        "SymbolsEnabled" to "True",
                        "FoldSymbolCandidates" to "True",
                        "PageSize" to "6",
                        "WordCandidateLimit" to "33",
                        "Number of sentence" to "2",
                        "LongWordLengthLimit" to "3",
                        "LongWordCandidateLimit" to "5",
                        "EnglishLongWordCandidateLimit" to "3",
                        "FirstPageSymbolQuota" to "1",
                        "FirstPageMixedEnglishQuota" to "1",
                        "FirstPageCorrectionQuota" to "1",
                        "FirstPageAbbreviationQuota" to "-1",
                        "FirstPageTwoKeyWordQuota" to "1",
                        "Learning" to "True",
                        "EnglishWildcardEnabled" to "True",
                    )
                    setImConfig(ime, RawConfig().apply {
                        settings.forEach { (key, value) -> getOrCreate(key).value = value }
                    })
                    val actual = getImConfig(ime)["cfg"]
                    settings.forEach { (key, value) -> assertEquals(key, value, actual[key].value) }
                }
                await("active $ime") { connection.runImmediately { inputMethodEntryCached.uniqueName } == ime }
            }) { session ->
                fun tapRow(keys: String): List<String> {
                    session.runServiceJob { reset() }
                    instrumentation.waitForIdleSync()
                    onMain { session.editor.setText("") }
                    await("cleared composition before $keys") {
                        session.editor.text.isEmpty() && session.connection.runImmediately {
                            clientPreeditCached.isEmpty() && inputPanelCached.preedit.isEmpty()
                        }
                    }
                    for (letter in keys) {
                        val label = if (layout == ShuangpinKeyboardLayout.Compact18) {
                            Shuangpin18Keys.groups.single { letter in it }
                        } else letter.toString()
                        session.pressLetterKey(label)
                    }
                    lateinit var words: List<String>
                    await("$layout $keys horizontal row", diagnostics = {
                        "editor=${session.editor.text}, ${session.rowDiagnostics()}"
                    }) {
                        if (session.editor.text.count { it != ' ' } != keys.length || !session.isPinRowReady()) {
                            return@await false
                        }
                        words = session.visibleTexts()
                        true
                    }
                    return words
                }

                val cant = tapRow("cant")
                assertEquals("$layout cant row $cant", listOf("can't"), cant.filter { word ->
                    word.all { it.code < 128 } && word.any { it.isLetter() }
                })
                session.expectCommit("can't") {
                    if (!session.isPinRowReady()) return@expectCommit null
                    session.visibleHolders().singleOrNull { it.text == "can't" }?.itemView
                }

                // On the compact layout both bug and buf tap bn, u, fg.
                val compact = layout == ShuangpinKeyboardLayout.Compact18
                val bugKeys = if (compact) "buf" else "bug"
                fun checkBug(): List<String> {
                    val bug = tapRow(bugKeys)
                    val index = bug.indexOf("bug")
                    assertTrue("$layout bug row $bug", index >= 0 && bug.getOrNull(index + 1) == "🐛")
                    return bug
                }
                checkBug()
                if (learn) {
                    for ((i, word) in listOf("不管", "不过", "不光").withIndex()) {
                        repeat(i + 1) {
                            session.connection.runImmediately {
                                val candidate = getCandidates(0, 256).first { it.text == word }
                                assertTrue(select(candidate.nativeIndex))
                            }
                            await("committed $word") { session.editor.text.toString() == word }
                            val row = checkBug()
                            if (it == i) assertEquals("$layout learned $word row $row", word, row.first())
                        }
                    }
                }
                session.expectCommit("🐛") {
                    if (!session.isPinRowReady()) return@expectCommit null
                    session.visibleHolders().singleOrNull { it.text == "🐛" }?.itemView
                }
                val buf = tapRow("buf")
                assertFalse("$layout buf row $buf", "buffalo" in buf)
                session.assertNoExpandedCompletion("buf", "buffalo")
                session.type("Buf")
                // Literal English has just the input and three completions.
                // All four fit in the row without an expanded adapter.
                val literal = session.connection.runImmediately {
                    val total = getCandidateViewportSnapshot(1).total
                    getCandidates(0, total).map { it.text }.also { assertEquals(total, it.size) }
                }
                assertEquals(4, literal.size)
                assertTrue("$layout Buf list $literal", literal.containsAll(listOf("Buf", "Buffet", "Buffer")))
                assertFalse("$layout Buf list $literal", literal.any { it.equals("buffalo", ignoreCase = true) })
                await("literal completions", diagnostics = { session.rowDiagnostics() }) {
                    session.isPinRowReady() && session.visibleTexts() == literal
                }
                session.type("get*")
                session.connection.runImmediately {
                    assertTrue("wildcard must keep getting", getCandidates(0, 256).any { it.text == "getting" })
                }
            }
        } finally {
            onMain {
                ShuangpinKeyboardLayouts.write(ime, originalLayout)
                prefs.keyboard.keepLettersUppercase.setValue(uppercase)
                prefs.candidates.mode.setValue(mode)
            }
        }
    }

    private fun UiSession.assertNoExpandedCompletion(keys: String, word: String) {
        val first = awaitLuaRow(keys)
        val expanded = expand()
        await("expanded $keys candidates", diagnostics = { luaDiagnostics(expanded) }) {
            expanded.adapter.offset == first.offset && expanded.adapter.snapshot().items.isNotEmpty()
        }
        onMain {
            assertFalse(
                "$keys expanded panel",
                expanded.adapter.snapshot().items.any { it.text.equals(word, ignoreCase = true) },
            )
        }
        connection.runImmediately {
            val total = getCandidateViewportSnapshot(1).total
            assertTrue("Expected more than the horizontal $keys row", total > first.visibleIndices.size)
            val all = getCandidates(0, total)
            assertEquals(total, all.size)
            assertFalse("$word in full $keys list", all.any { it.text.equals(word, ignoreCase = true) })
            // Paging can include folded symbols beyond the bulk count.
            var offset = first.offset
            do {
                val page = getExpandedCandidates(offset, total, first.offset,
                    first.excludedIndices.toIntArray(), first.visibleIndices.toIntArray())
                assertFalse("$word in $keys expansion at $offset", page.any { it.text.equals(word, ignoreCase = true) })
                offset += page.size
            } while (page.size == total)
        }
    }

    @Test
    fun shuangpinFirstPagesHonorCandidateQuotas() {
        val ime = "shuangpin-xiaohe"
        val pageSize = 7
        withEditor(extraConfigFile = "config/conf/pinyin/$ime.conf", prepare = { connection ->
            connection.runImmediately {
                val enabled = enabledIme().map { it.uniqueName }
                if (ime !in enabled) setEnabledIme((enabled + ime).toTypedArray())
                activateIme(ime)
                assertEquals(ime, currentIme().uniqueName)
                setImConfig(ime, RawConfig().apply {
                    getOrCreate("PageSize").value = pageSize.toString()
                    getOrCreate("SpellEnabled").value = "True"
                    getOrCreate("Prediction").value = "False"
                    getOrCreate("SymbolsEnabled").value = "True"
                    getOrCreate("FoldSymbolCandidates").value = "False"
                    getOrCreate("EnglishLongWordCandidateLimit").value = "128"
                    getOrCreate("FirstPageMixedEnglishQuota").value = "1"
                })
                val config = getImConfig(ime)["cfg"]
                assertEquals(pageSize.toString(), config["PageSize"].value)
                assertEquals("False", config["FoldSymbolCandidates"].value)
            }
            await("Xiaohe input method") {
                connection.runImmediately { inputMethodEntryCached.uniqueName } == ime
            }
        }) { session ->
            val mode = AppPrefs.getInstance().candidates.mode
            val originalMode = mode.sharedPreferences.getString(mode.key, null)
            try {
                fun typeKeys(keys: String, compact: Boolean) {
                    session.type(keys) { text ->
                        val layout = Shuangpin18Keys.modeAction(compact)
                        sendKey(layout.sym, layout.states)
                        sendKey(layout.sym, layout.states, up = true)
                        if (compact) {
                            val groups = Shuangpin18Keys.groups
                            val actions = Shuangpin18Keys.configurationActions(groups) +
                                text.map { letter -> Shuangpin18Keys.action(groups.single { letter in it }) }
                            actions.forEach { action ->
                                sendKey(action.sym, action.states)
                                sendKey(action.sym, action.states, up = true)
                            }
                        } else {
                            text.forEach { sendKey(it.toString(), states = KeyStates.Virtual.states) }
                        }
                    }
                    instrumentation.waitForIdleSync()
                }

                fun typeFirstPage(keys: String, compact: Boolean, capacity: Int = pageSize): List<String> {
                    typeKeys(keys, compact)
                    val floating = session.floatingView()
                    val page = assertFloatingPage(session, floating, capacity = capacity)
                    onMain {
                        assertTrue(floating.handleEvents && floating.isShown)
                        assertFalse(session.row.isShown)
                        assertFalse("Expected a first page for $keys (compact=$compact)", page.hasPrev)
                    }
                    return page.candidates.map { it.text }
                }

                fun allCandidates(): List<String> = session.connection.runImmediately {
                    val total = getCandidateViewportSnapshot(1).total
                    assertTrue("Expected a nonempty native candidate list", total > 0)
                    getCandidates(0, total).map { it.text }.also { assertEquals(total, it.size) }
                }

                fun english(words: List<String>) = words.filter { word ->
                    word.all { it.code < 128 } && word.any { it in 'a'..'z' || it in 'A'..'Z' }
                }

                onMain { mode.setValue(FloatingCandidatesMode.Disabled) }
                for ((keys, word) in listOf("l" to "了", "s" to "的")) {
                    typeKeys(keys, compact = true)
                    val row = session.awaitLuaRow(keys)
                    val expanded = session.expand()
                    await("expanded grouped candidates for $keys", diagnostics = {
                        session.luaDiagnostics(expanded)
                    }) {
                        session.isLuaRowReady() && expanded.adapter.snapshot().items.isNotEmpty()
                    }
                    onMain {
                        val visible = session.visibleHolders().map { it.candidate }
                        val combined = visible + expanded.adapter.snapshot().items
                        val diagnostics = "$keys ${session.luaDiagnostics(expanded)}"
                        assertEquals(diagnostics, row.visibleIndices, visible.map { it.nativeIndex })
                        assertEquals(diagnostics, row.offset, expanded.adapter.offset)
                        assertEquals(diagnostics, combined.size, combined.map { it.nativeIndex }.distinct().size)
                        assertEquals(diagnostics, 1, combined.count { it.text == word })
                    }
                    val choice = session.visibleHolders().firstOrNull { it.text == word }
                        ?: session.expandedHolder(expanded, word)
                    session.expectCommit(word, choice.itemView)
                }

                // Xiaohe can parse all three pairs in ba-na-na as Chinese.
                for (word in listOf("orange", "banana")) {
                    typeKeys(word, compact = false)
                    assertEquals("Exact 26-key candidate for $word", 1, allCandidates().count { it == word })
                    // Clicks are suspended while the measured viewport is applied.
                    var visible: CandidateViewHolder? = null
                    await("bound candidate row for $word", diagnostics = { session.rowDiagnostics() }) {
                        if (!session.isLuaRowReady()) return@await false
                        visible = session.visibleHolders().firstOrNull { it.text == word }
                        true
                    }
                    val choice = visible ?: session.expandedHolder(session.expand(), word)
                    session.expectCommit(word, choice.itemView)
                }

                for (compact in listOf(false, true)) {
                    typeKeys("dak", compact)
                    await("measured horizontal row for dak (compact=$compact)") {
                        !session.row.isLayoutRequested && !session.row.hasPendingAdapterUpdates() &&
                            session.visibleTexts().isNotEmpty()
                    }
                    val row = session.visibleTexts()
                    assertFalse("An uncommon English completion took a horizontal slot (compact=$compact): $row",
                        "dakota" in row)
                }
                val dakota = session.expandedHolder(session.expand(), "dakota")
                session.expectCommit("dakota", dakota.itemView)

                typeKeys("onl", compact = true)
                await("only English candidate in the measured horizontal row", diagnostics = {
                    session.rowDiagnostics()
                }) { english(session.visibleTexts()) == listOf("only") }

                onMain { mode.setValue(FloatingCandidatesMode.Always) }
                for (compact in listOf(false, true)) {
                    val page = typeFirstPage("dak", compact)
                    assertFalse("An uncommon English completion took a floating slot (compact=$compact): $page",
                        "dakota" in page)
                    if (compact) {
                        val dakFloating = session.floatingView()
                        var current = session.floatingPage(dakFloating)
                        while (current.hasNext && current.candidates.none { it.text == "dakota" }) {
                            session.nextFloatingPage(dakFloating)
                            current = session.floatingPage(dakFloating)
                        }
                        assertTrue("dakota must be available on a later floating page",
                            current.hasPrev && current.candidates.any { it.text == "dakota" })
                    }
                }
                val firstPage = typeFirstPage("onl", compact = true)
                assertEquals("English quota on the actual onl first page $firstPage",
                    listOf("only"), english(firstPage))
                assertTrue("The full onl list should retain online", "online" in allCandidates())
                val floating = session.floatingView()
                session.nextFloatingPage(floating)
                assertTrue("online must be visible on the next floating page",
                    session.floatingPage(floating).candidates.any { it.text == "online" })

                val keyFirstPage = typeFirstPage("key", compact = true)
                assertFalse("keyboard must be withheld from the first floating page: $keyFirstPage",
                    "keyboard" in keyFirstPage)
                assertFalse("keyboard exceeds twice the length of key", "keyboard" in allCandidates())

                // bh spells one complete Xiaohe syllable. Keep its exact
                // characters ahead of spare abbreviation words, and defer the
                // symbol group when those characters fill the five-slot page.
                session.connection.runImmediately {
                    val config = getImConfig(ime)["cfg"].apply {
                        getOrCreate("PageSize").value = "5"
                        getOrCreate("FirstPageSymbolQuota").value = "0"
                        getOrCreate("FirstPageTwoKeyWordQuota").value = "1"
                    }
                    setImConfig(ime, config)
                }
                typeFirstPage("bh", compact = true, capacity = 5)
                val bhPage = session.floatingPage(floating).candidates.toList()
                assertEquals("bh should fill the configured five-slot first page", 5, bhPage.size)
                val bhCandidates = session.connection.runImmediately {
                    val total = getCandidateViewportSnapshot(1).total
                    getCandidateViewportSnapshot(total).candidates.toList()
                }
                val exactSingles = bhCandidates.filter { candidate ->
                    candidate.text.codePointCount(0, candidate.text.length) == 1 &&
                        !candidate.isAbbreviation && !candidate.isFallback &&
                        !candidate.isDeferredFallback && candidate.symbolSourceId < 0
                }
                assertTrue("bh should expose enough exact syllable characters: $bhCandidates",
                    exactSingles.size >= 4)
                assertTrue("bh should keep at least four exact characters on page one: $bhPage",
                    bhPage.count { candidate -> exactSingles.any { it.nativeIndex == candidate.nativeIndex } } >= 4)
                val bhSymbolIds = bhCandidates.filter { it.symbolSourceId >= 0 }
                    .map { it.nativeIndex }.toSet()
                assertTrue("bh fixture should include a symbol choice: $bhCandidates", bhSymbolIds.isNotEmpty())
                assertTrue("A symbol must wait while exact syllable characters fill the page: $bhPage",
                    bhPage.none { it.nativeIndex in bhSymbolIds })
                assertTrue("At most one Chinese word may use the configured quota: $bhPage",
                    bhPage.count { it.text.codePoints().allMatch { point -> Character.UnicodeScript.of(point) == Character.UnicodeScript.HAN } &&
                        it.text.codePointCount(0, it.text.length) > 1 } <= 1)

                onMain { mode.setValue(FloatingCandidatesMode.Disabled) }
                for (compact in listOf(false, true)) {
                    typeKeys("bh", compact)
                    await("bh exact characters and deferred symbols in the measured row", diagnostics = {
                        session.rowDiagnostics()
                    }) {
                        val visible = session.visibleHolders().map { it.candidate }
                        visible.size >= 4 && visible.none { it.symbolSourceId >= 0 } &&
                            visible.count { it.text.codePointCount(0, it.text.length) == 1 &&
                                !it.isFallback && !it.isDeferredFallback } >= visible.size - 1
                    }
                    val snapshot = session.connection.runImmediately {
                        val total = getCandidateViewportSnapshot(1).total
                        getCandidateViewportSnapshot(total)
                    }
                    val symbol = snapshot.candidates.first { it.symbolSourceId >= 0 && it.isDeferredFallback }
                    val expanded = session.expand()
                    session.expectCommit(symbol.text, session.expandedHolder(expanded, symbol.text).itemView)
                }
                onMain { mode.setValue(FloatingCandidatesMode.Always) }
                session.connection.runImmediately {
                    val config = getImConfig(ime)["cfg"].apply {
                        getOrCreate("FirstPageSymbolQuota").value = "1"
                        getOrCreate("PageSize").value = pageSize.toString()
                    }
                    setImConfig(ime, config)
                }

                // Xiaohe encodes cha as ia. Both layouts use the existing 茶/叉/差 fixture.
                for (compact in listOf(false, true)) {
                    val page = typeFirstPage("ia", compact)
                    val symbols = CHA_SYMBOLS + "👎🏻"
                    assertTrue("Expected a cha emoji in the full list (compact=$compact)",
                        allCandidates().any { it in symbols })
                    assertTrue("Emoji quota with folding off (compact=$compact): $page",
                        page.count { it in symbols } <= 1)
                }

                onMain { mode.setValue(FloatingCandidatesMode.Disabled) }
                typeKeys("key", compact = true)
                await("key in the measured horizontal first row", diagnostics = { session.rowDiagnostics() }) {
                    !session.row.isLayoutRequested && !session.row.hasPendingAdapterUpdates() &&
                        "key" in session.visibleTexts()
                }
                onMain {
                    val visible = session.visibleTexts()
                    assertFalse("keyboard must be withheld from the horizontal first row: $visible",
                        "keyboard" in visible)
                }
                session.assertNoExpandedCompletion("key", "keyboard")
                session.expectCommit("key") {
                    if (!session.isPinRowReady()) return@expectCommit null
                    session.visibleHolders().firstOrNull { it.text == "key" }?.itemView
                }

                session.connection.runImmediately {
                    val limited = getImConfig(ime)["cfg"].apply {
                        getOrCreate("EnglishLongWordCandidateLimit").value = "0"
                    }
                    setImConfig(ime, limited)
                }
                for ((compact, useFloating) in listOf(false to false, true to false, false to true, true to true)) {
                    onMain {
                        mode.setValue(if (useFloating) FloatingCandidatesMode.Always else FloatingCandidatesMode.Disabled)
                    }
                    fun firstPageTexts(): List<String> = if (useFloating) {
                        session.floatingPage(session.floatingView()).candidates.map { it.text }
                    } else {
                        session.visibleTexts()
                    }
                    for (word in listOf("like", "well")) {
                        typeKeys(word, compact)
                        await("$word as the only English candidate on the first page", diagnostics = {
                            "compact=$compact, floating=$useFloating, page=${firstPageTexts()}"
                        }) {
                            (useFloating || session.isLuaRowReady()) && english(firstPageTexts()) == listOf(word)
                        }
                    }
                    typeKeys("get", compact)
                    val keyboardWindow = session.wm.currentWindowOrNull() as KeyboardWindow
                    onMain { keyboardWindow.switchLayout(NumberKeyboard.Name, remember = false) }
                    try {
                        lateinit var star: TextKeyView
                        await("visible number keyboard asterisk") {
                            val key = session.inputView.allViews.filterIsInstance<NumberSymbolColumnView>()
                                .flatMap { it.allViews.filterIsInstance<TextKeyView>() }
                                .firstOrNull { it.isShown && it.mainText.text.toString() == "*" }
                            key?.let { star = it } != null
                        }
                        onMain { assertTrue(star.performClick()) }
                        await("multiple get* completions on the first page", diagnostics = {
                            "compact=$compact, floating=$useFloating, page=${firstPageTexts()}"
                        }) {
                            if (!useFloating && !session.isLuaRowReady()) return@await false
                            val first = firstPageTexts()
                            first.firstOrNull() == "gets" &&
                                first.count { it.startsWith("get") && it.length > 3 } >= 2 &&
                                first.all { it.length <= 6 }
                        }
                        assertTrue("getting must remain in the full list", "getting" in allCandidates())
                        // The floating view ignores clicks while applying a new
                        // viewport. Wait for the final binding before tapping it.
                        if (useFloating) {
                            val applying = CandidatesView::class.java.getDeclaredField("viewportApplying")
                                .apply { isAccessible = true }
                            val job = CandidatesView::class.java.getDeclaredField("viewportJob")
                                .apply { isAccessible = true }
                            session.expectCommit("gets") {
                                val floating = session.floatingView()
                                if (applying.getBoolean(floating) || job.get(floating) != null ||
                                    firstPageTexts().firstOrNull() != "gets") null
                                else session.floatingUi(floating).root.getChildAt(0)?.takeIf { it.isShown }
                            }
                        } else {
                            session.expectCommit("gets") {
                                if (!session.isPinRowReady()) null
                                else session.visibleHolders().firstOrNull { it.text == "gets" }?.itemView
                            }
                        }
                    } finally {
                        onMain { keyboardWindow.switchLayout(TextKeyboard.Name, remember = false) }
                    }
                }

                session.connection.runImmediately {
                    reset()
                    val layout = Shuangpin18Keys.modeAction(false)
                    sendKey(layout.sym, layout.states)
                    "gqt".forEach { sendKey(it.toString(), states = KeyStates.Virtual.states) }
                    assertFalse(getCandidates(0, 256).any { it.text == "get" })
                }
            } finally {
                onMain { mode.sharedPreferences.edit().putString(mode.key, originalMode).apply() }
                instrumentation.waitForIdleSync()
            }
        }
    }

    private fun assertFloatingPage(
        session: UiSession,
        floating: CandidatesView,
        capacity: Int = 3,
        requireNativeIndices: Boolean = true,
    ): FcitxEvent.PagedCandidateEvent.Data {
        lateinit var page: FcitxEvent.PagedCandidateEvent.Data
        onMain {
            // Capture the model and its bound views in one main-thread turn.
            page = session.floatingPage(floating)
            assertTrue("Every actual floating page must have one to $capacity candidates",
                page.candidates.size in 1..capacity)
            val root = session.floatingUi(floating).root
            assertEquals(page.candidates.size,
                (0 until root.childCount).count { root.getChildAt(it).tag is LabeledCandidateItemUi })
            page.candidates.forEachIndexed { position, candidate ->
                val item = root.getChildAt(position) as ViewGroup
                assertTrue("The floating candidate must be visible", item.isShown)
                if (requireNativeIndices) {
                    assertTrue("The floating candidate must retain a real native ID", candidate.nativeIndex >= 0)
                }
                val candidateUi = item.tag as LabeledCandidateItemUi
                val label = item.allViews.filterIsInstance<TextView>()
                    .single { it !== candidateUi.pinyinText }
                val topPinyin = candidate.topPinyinAnnotation
                val body = if (topPinyin == null) candidate.textWithComment() else candidate.text
                assertEquals(candidate.label + body, label.text.toString())
                assertEquals(if (topPinyin == null) View.GONE else View.VISIBLE, candidateUi.pinyinText.visibility)
                assertEquals(topPinyin.orEmpty(), candidateUi.pinyinText.text.toString())
            }
        }
        return page
    }

    private fun assertChaGroups(
        session: UiSession,
        expanded: BaseExpandedCandidateWindow<*>,
        sourceMustBeExpanded: Boolean,
    ) {
        await("contiguous expanded 叉 choices") {
            val values = expanded.adapter.snapshot().items.map { it.text }
            val red = values.indexOf("❌")
            red >= 0 && values.getOrNull(red + 1) == "❎"
        }
        onMain {
            val items = expanded.adapter.snapshot().items
            val fork = items.indexOfFirst { it.text == "叉" }
            val red = items.indexOfFirst { it.text == "❌" }
            val green = items.indexOfFirst { it.text == "❎" }
            assertEquals("The two deferred 叉 choices must remain contiguous", red + 1, green)
            if (sourceMustBeExpanded || fork >= 0) {
                assertTrue("叉 must remain present outside the first page", fork >= 0)
                assertEquals("Hidden 叉 must immediately precede its group", fork + 1, red)
            } else {
                assertTrue("A source absent from expansion must be on the actual first page",
                    session.visibleTexts().contains("叉"))
            }
            val tea = items.indexOfFirst { it.text == "🍵" }
            assertTrue("Tea must remain available on one of the actual pages",
                tea >= 0 || session.visibleTexts().contains("🍵"))
            assertFalse("Tea cannot split the two 叉 choices", tea in (red + 1) until green)
            val expectedComment = if (fork >= 0) "" else "(叉)"
            assertEquals(expectedComment, items[red].displayComment ?: items[red].comment)
            assertEquals(expectedComment, items[green].displayComment ?: items[green].comment)
            assertEquals("❌$expectedComment", items[red].textWithComment())
            assertEquals("❎$expectedComment", items[green].textWithComment())
        }
    }


    @Test
    fun observingQueuedServiceWorkDoesNotStartItAheadOfEarlierKeys() = runBlocking {
        // The service alone may start the lazy job when it reaches the
        // head of the queue. Start the observer synchronously so that a
        // premature start is observable before the dispatcher runs the job.
        val queued = launch(start = CoroutineStart.LAZY) { }
        val observer = launch(start = CoroutineStart.UNDISPATCHED) { awaitServiceJob(queued) }
        try {
            assertFalse("Waiting bypassed the service queue", queued.isActive)
            assertFalse(observer.isCompleted)
            queued.start()
            observer.join()
            assertTrue(queued.isCompleted && !queued.isCancelled)
        } finally {
            queued.cancel()
        }
    }

    private suspend fun awaitServiceJob(job: Job) {
        // join() would start a LAZY job ahead of the service queue consumer.
        val done = CompletableDeferred<Unit>()
        job.invokeOnCompletion { cause ->
            if (cause == null) done.complete(Unit) else done.completeExceptionally(cause)
        }
        withTimeout(10_000) { done.await() }
    }

    @Test
    fun candidateFixtureTracksTheAttachedViewAfterAnEditorRefresh() = withEditor { session ->
        val previous = session.inputView
        onMain {
            FcitxInputMethodService::class.java.getDeclaredMethod("refreshViewsForFontChange")
                .apply { isAccessible = true }.invoke(previous.service)
        }
        await("replacement input view") { previous.service.inputView !== previous }
        onMain {
            assertTrue("The fixture must resolve the attached input view",
                session.inputView === previous.service.inputView)
            assertTrue("The fixture must resolve the replacement candidate row",
                session.row.isAttachedToWindow)
        }
        session.type("ni")
        // The first layout can still contain the row for "n". Pin both the
        // text and native index from the completed "ni" viewport.
        session.awaitLuaRow("ni after editor refresh")
        val first = onMainValue { session.visibleHolders().first().candidate }
        session.expectCommit(first.text) {
            if (!session.isPinRowReady()) null
            else session.visibleHolders().firstOrNull {
                it.text == first.text && it.candidate.nativeIndex == first.nativeIndex
            }?.itemView
        }
    }

    @Test
    fun rapidInputResetAndEditorChangesKeepSingleCandidateCommits() = withEditor { first ->
        val host = first.editor.context as GestureEditingTestActivity
        val secondEditor = onMainValue {
            EditText(host).apply {
                id = View.generateViewId()
                inputType = InputType.TYPE_CLASS_TEXT
                imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            }
        }
        for (round in 0 until 8) {
            val editor = if (round % 2 == 0) first.editor else secondEditor
            onMain {
                host.setContentView(editor)
                editor.requestFocus()
                host.getSystemService(InputMethodManager::class.java).showSoftInput(editor, 0)
            }
            await("active editor $round") {
                runningService()?.currentInputEditorInfo?.fieldId == editor.id && editor.hasWindowFocus()
            }
            val current = UiSession(first.connection, editor, requireNotNull(runningService()))
            current.type(if (round % 2 == 0) "ni" else "hao")
            current.awaitLuaRow("editor $round")
            val word = onMainValue { current.visibleTexts().first() }
            current.expectCommit(word) {
                if (!current.isPinRowReady()) null
                else current.visibleHolders().firstOrNull { it.text == word }?.itemView
            }
            assertTrue(current.connection.runImmediately { clientPreeditCached.isEmpty() })
        }
    }

    @Test
    fun ziguangDefaultSymbolQuotaKeepsLearnedCompletionExpandable() {
        val ime = "shuangpin-ziguang"
        val mode = AppPrefs.getInstance().candidates.mode
        val previousMode = mode.getValue()
        val previousLayout = ShuangpinKeyboardLayouts.read(ime)
        try {
            onMain {
                mode.setValue(FloatingCandidatesMode.Disabled)
                ShuangpinKeyboardLayouts.write(ime, ShuangpinKeyboardLayout.Full)
            }
            withEditor(extraConfigFile = "config/conf/pinyin/$ime.conf", allowLearning = true, prepare = { connection ->
                connection.runImmediately {
                    val enabled = enabledIme().map { it.uniqueName }
                    if (ime !in enabled) setEnabledIme((enabled + ime).toTypedArray())
                    activateIme(ime)
                    setImConfig(ime, getImConfig(ime)["cfg"].apply {
                        getOrCreate("FirstPageSymbolQuota").value = "-1"
                        getOrCreate("EnglishLongWordCandidateLimit").value = "3"
                        getOrCreate("SpellEnabled").value = "True"
                        getOrCreate("Learning").value = "True"
                        getOrCreate("Prediction").value = "False"
                    })
                }
            }) { session ->
                fun chooseBuffer() {
                    if (onMainValue { session.visibleHolders().any { it.text == "buffer" } }) {
                        session.expectCommit("buffer") {
                            if (!session.isPinRowReady()) null
                            else session.visibleHolders().firstOrNull { it.text == "buffer" }?.itemView
                        }
                    } else {
                        val expanded = session.expand()
                        session.expectCommit("buffer", session.expandedHolder(expanded, "buffer").itemView)
                    }
                }
                repeat(10) {
                    session.type("buffer")
                    session.awaitLuaRow("Ziguang buffer learning $it")
                    chooseBuffer()
                }
                session.type("buff")
                session.awaitLuaRow("Ziguang default quota")
                val all = session.connection.runImmediately {
                    getCandidates(0, getCandidateViewportSnapshot(1).total).toList()
                }
                assertEquals(1, all.count { it.text == "buffer" })
                chooseBuffer()
                assertEquals("-1", session.connection.runImmediately {
                    getImConfig(ime)["cfg"]["FirstPageSymbolQuota"].value
                })
            }
        } finally {
            onMain { mode.setValue(previousMode); ShuangpinKeyboardLayouts.write(ime, previousLayout) }
        }
    }

    /** Host runs train/reload in separate processes on an isolated, backed-up device. */
    @Test
    fun learnedEnglishPrefixesSurviveRealSelectionAndProcessRestart() {
        val args = InstrumentationRegistry.getArguments()
        org.junit.Assume.assumeTrue("Requires isolated history and host process restart",
            args.getString("englishPrefixIsolated") == "true")
        val ime = args.getString("englishPrefixIme") ?: "pinyin"
        val phase = args.getString("englishPrefixPhase") ?: "train"
        val compact = args.getString("englishPrefixLayout") == "18"
        val physical = args.getString("englishPrefixTouch") == "true"
        val prefs = AppPrefs.getInstance()
        val originalLayout = ShuangpinKeyboardLayouts.read(ime)
        val originalMode = prefs.candidates.mode.getValue()
        val originalUppercase = prefs.keyboard.keepLettersUppercase.getValue()
        val originalCustom = org.fxboomk.fcitx5.android.data.pinyin.CustomShuangpinSchemeStore.load()
        val custom = ime == "shuangpin-custom"
        try {
            if (custom) {
                val text = instrumentation.context.assets.open("learned-english/shoudao.ini").bufferedReader().use { it.readText() }
                org.fxboomk.fcitx5.android.data.pinyin.CustomShuangpinSchemeStore.save(
                    org.fxboomk.fcitx5.android.data.pinyin.CustomShuangpinSchemeCodec.parseSpDat(text).copy(id = "custom")
                ).getOrThrow()
            }
            onMain {
                prefs.candidates.mode.setValue(FloatingCandidatesMode.Disabled)
                prefs.keyboard.keepLettersUppercase.setValue(false)
                ShuangpinKeyboardLayouts.write(ime, if (compact) ShuangpinKeyboardLayout.Compact18 else ShuangpinKeyboardLayout.Full)
            }
            withEditor(extraConfigFile = "config/conf/pinyin/$ime.conf", allowLearning = true, prepare = { connection ->
                connection.runImmediately {
                    val available = availableIme().map { it.uniqueName }
                    println("ENGLISH_PREFIX_AVAILABLE=$available")
                    assertTrue("Product has no $ime entry: $available", ime in available)
                    val enabled = enabledIme().map { it.uniqueName }
                    if (ime !in enabled) setEnabledIme((enabled + ime).toTypedArray())
                    activateIme(ime)
                    setImConfig(ime, getImConfig(ime)["cfg"].apply {
                        mapOf("Learning" to "True", "SpellEnabled" to "True", "Prediction" to "False",
                            "PageSize" to "7", "EnglishLongWordCandidateLimit" to "3",
                            "FirstPageSymbolQuota" to "0",
                            "PreeditMode" to "Composing pinyin", "PinyinInPreedit" to "False",
                            "PartialSpLength" to "0").forEach { (key, value) -> getOrCreate(key).value = value }
                    })
                    setGlobalConfig(RawConfig().apply {
                        getOrCreate("Behavior").getOrCreate("AllowInputMethodForPassword").value = "True"
                    })
                    assertEquals(ime, currentIme().uniqueName)
                    assertEquals("0", getImConfig(ime)["cfg"]["FirstPageSymbolQuota"].value)
                }
            }) { session ->
                if (phase == "inventory") return@withEditor
                try {
                val baseline = File(context.cacheDir, "english-prefix-private-$ime-$compact.txt")
                val prefixes = listOf("b", "bu", "buf", "buff", "buffe", "buffer")
                fun setting(key: String, value: String) = session.runServiceJob {
                    reset()
                    setImConfig(ime, getImConfig(ime)["cfg"].apply { getOrCreate(key).value = value })
                }
                fun compose(keys: String, touchKeys: Boolean = physical): List<CandidateWord> {
                    onMain { session.wm.attachWindow(KeyboardWindow) }
                    // The native-key branch calls type(), which prepares the editor itself.
                    if (touchKeys) session.clearEditor(keys)
                    if (touchKeys) keys.forEach { letter ->
                        onMain {
                            val label = if (compact) Shuangpin18Keys.groups.single { letter in it } else letter.toString()
                            val key = session.inputView.allViews.filterIsInstance<TextKeyView>().single {
                                it.isShown && matchesLetterLabel(it, label)
                            }
                            val bounds = Rect()
                            assertTrue(key.getLocalVisibleRect(bounds))
                            val location = IntArray(2).also(key::getLocationOnScreen)
                            bounds.set(location[0], location[1], location[0] + key.width, location[1] + key.height)
                            println("ENGLISH_PREFIX_KEY label=$label bounds=$bounds")
                        }
                        val start = SystemClock.elapsedRealtimeNanos()
                        session.pressLetterKey(if (compact) Shuangpin18Keys.groups.single { letter in it } else letter.toString())
                        println("ENGLISH_PREFIX_INJECT_NS " + (SystemClock.elapsedRealtimeNanos() - start))
                    } else session.type(keys) {
                        val mode = Shuangpin18Keys.modeAction(compact)
                        if (ime != "pinyin") { sendKey(mode.sym, mode.states); sendKey(mode.sym, mode.states, up = true) }
                        keys.forEach { letter ->
                            if (compact) {
                                val group = Shuangpin18Keys.groups.indexOfFirst { letter in it }
                                sendKey(0x0200E000 + group, KeyStates.Virtual.states)
                                sendKey(0x0200E000 + group, KeyStates.Virtual.states, up = true)
                            } else { sendKey(letter.toString(), states = KeyStates.Virtual.states) }
                        }
                    }
                    session.runServiceJob { }
                    println("ENGLISH_PREFIX_BEFORE_ROW code=" + keys + " touch=" + touchKeys + " state=" + session.connection.runImmediately { currentIme().uniqueName + ":" + clientPreeditCached + ":" + getCandidateViewportSnapshot(1) })
                    try {
                        session.awaitLuaRow(keys)
                    } catch (failure: Throwable) {
                        session.capture("english-prefix-failure.png")
                        println("ENGLISH_PREFIX_FAILURE " + session.luaDiagnostics())
                        throw failure
                    }
                    await("editor mirrors complete native preedit for $keys", { session.editor.text.toString() + " " + session.luaDiagnostics() }) {
                        val preedit = session.connection.runImmediately { clientPreeditCached.toString() }
                        session.editor.text.toString() == preedit &&
                            (!touchKeys || preedit.count { it != ' ' } == keys.length)
                    }
                    return session.connection.runImmediately {
                        val snapshot = getCandidateViewportSnapshot(1)
                        getCandidates(0, snapshot.total).toList().also {
                            println("ENGLISH_PREFIX phase=$phase ime=$ime compact=$compact code=$keys " +
                                "preedit=$clientPreeditCached viewport=$snapshot candidates=${it.map { c -> c.nativeIndex to c.text }}")
                        }
                    }
                }
                fun english(words: List<CandidateWord>) = words.filter { it.text.isNotEmpty() && it.text.all { c -> c in 'a'..'z' } }
                fun record(stage: String) {
                    for (keys in prefixes) {
                        val words = english(compose(keys))
                        assertTrue("duplicate buffer", words.count { it.text == "buffer" } <= 1)
                        assertTrue("completion quota $keys", words.count { it.text.length > keys.length } <= 3)
                        if (keys.length < 3) assertTrue(words.none { it.text == "buffer" })
                        else if (stage != "cold") {
                            assertEquals("learned prefix $keys $words", "buffer", words.first().text)
                            assertTrue("buffer must be visible on first row", onMainValue { "buffer" in session.visibleTexts() })
                        }
                        if (physical && keys in listOf("buf", "buffe", "buffer")) {
                            session.capture("english-prefix-$ime-$compact-$stage-$keys-row.png")
                            val expanded = session.expand()
                            println("ENGLISH_PREFIX_EXPANDED $stage $keys ${session.luaDiagnostics(expanded)}")
                            session.capture("english-prefix-$ime-$compact-$stage-$keys-expanded.png")
                        }
                    }
                }
                fun select(code: String, word: String, count: Int = 1, touchSelection: Boolean = physical) {
                    repeat(count) { iteration ->
                        val list = compose(code, touchSelection)
                        val target = list.singleOrNull { it.text == word }
                        assertNotNull("$code must offer $word: $list", target)
                        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
                        val commits = CopyOnWriteArrayList<String>()
                        try {
                            val flow = session.connection.runImmediately { eventFlow }
                            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                                flow.filterIsInstance<FcitxEvent.CommitStringEvent>().collect { commits.add(it.data.text) }
                            }
                            if (touchSelection) {
                                var click: View? = null
                                await("bound $word candidate", { session.luaDiagnostics() }) {
                                    if (!session.isPinRowReady()) return@await false
                                    click = session.visibleHolders().singleOrNull {
                                        it.text == word && it.candidate.nativeIndex == target!!.nativeIndex
                                    }?.itemView
                                    click != null || session.isPinRowReady()
                                }
                                if (click == null) {
                                    val expanded = session.expand()
                                    click = session.expandedHolder(expanded, word).itemView
                                }
                                val bounds = Rect()
                                var previousBounds: Rect? = null
                                await("stable screen bounds for $word", { session.luaDiagnostics() }) {
                                    val view = requireNotNull(click)
                                    if (!view.isShown || view.isLayoutRequested || !view.getLocalVisibleRect(bounds) ||
                                        bounds != Rect(0, 0, view.width, view.height)) return@await false
                                    val location = IntArray(2).also(view::getLocationOnScreen)
                                    bounds.set(location[0], location[1], location[0] + view.width, location[1] + view.height)
                                    val stable = previousBounds == bounds
                                    previousBounds = Rect(bounds)
                                    stable
                                }
                                println("ENGLISH_PREFIX_TOUCH candidate=$word native=${target!!.nativeIndex} bounds=$bounds")
                                val down = SystemClock.uptimeMillis()
                                touch(down, MotionEvent.ACTION_DOWN, bounds.centerX(), bounds.centerY())
                                touch(down, MotionEvent.ACTION_UP, bounds.centerX(), bounds.centerY())
                            } else session.runServiceJob { assertTrue(select(target!!.nativeIndex)) }
                            await("single finished $word commit", { "editor=${session.editor.text} commits=$commits ${session.luaDiagnostics()}" }) {
                                session.editor.text.toString() == word && commits.toList() == listOf(word) &&
                                    BaseInputConnection.getComposingSpanStart(session.editor.text) == -1 &&
                                    BaseInputConnection.getComposingSpanEnd(session.editor.text) == -1 &&
                                    session.connection.runImmediately { clientPreeditCached.isEmpty() }
                            }
                            println("ENGLISH_PREFIX_SELECTED $ime $code $word $iteration commits=$commits composition=empty")
                        } finally { scope.cancel() }
                    }
                }
                // Validate actual decoded readings, not only the requested scheme name.
                if (ime != "pinyin" && !compact) {
                    setting("PinyinInPreedit", "True")
                    val profile = if (ime == "shuangpin") "ziranma" else ime.removePrefix("shuangpin-")
                    val mappings = instrumentation.context.assets.open("learned-english/profiles.tsv")
                        .bufferedReader().use { it.readLines() }.map { it.split('\t') }.filter { it[0] == profile }
                    assertTrue(mappings.isNotEmpty())
                    for ((_, code, expected) in mappings) {
                        compose(code, false)
                        assertEquals("loaded mapping $ime $code", expected, session.connection.runImmediately { clientPreeditCached.toString() })
                        println("ENGLISH_PREFIX_MAPPING $ime $code=$expected")
                    }
                    setting("PinyinInPreedit", "False")
                }
                fun privateWords(flag: CapabilityFlag): String {
                    val inputType = onMainValue { session.editor.inputType }
                    val options = onMainValue { session.editor.imeOptions }
                    fun editorPrivacy(type: Int, imeOptions: Int, expected: CapabilityFlag?) {
                        onMain {
                            session.editor.setRawInputType(type)
                            session.editor.imeOptions = imeOptions
                            context.getSystemService(InputMethodManager::class.java).restartInput(session.editor)
                        }
                        instrumentation.waitForIdleSync()
                        await("actual editor privacy $expected", { runningService()?.currentInputEditorInfo.toString() }) {
                            val info = runningService()?.currentInputEditorInfo ?: return@await false
                            info.inputType == type && ((info.imeOptions xor imeOptions) and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) == 0
                        }
                        session.runServiceJob {
                            val flags = CapabilityFlags.fromEditorInfo(requireNotNull(runningService()?.currentInputEditorInfo))
                            if (expected != null) assertTrue(flags.has(expected))
                            setCapFlags(CapabilityFlags(flags.flags or CapabilityFlag.ClientSideInputPanel.flag))
                            activateIme(ime)
                        }
                    }
                    println("ENGLISH_PREFIX_PRIVATE " + flag)
                    editorPrivacy(
                        if (flag == CapabilityFlag.Password) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD else inputType,
                        if (flag == CapabilityFlag.Sensitive) options or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING else options,
                        flag,
                    )
                    return try {
                        prefixes.joinToString("\n") { code -> english(compose(code, false)).map { it.text }.toString() }.also {
                            select("buffer", "buffer", touchSelection = false)
                        }
                    } finally { editorPrivacy(inputType, options, null) }
                }
                if (phase == "train") {
                    record("cold")
                    baseline.writeText(listOf(CapabilityFlag.Sensitive, CapabilityFlag.Password).joinToString("\n---\n") { privateWords(it) })
                    select("buffer", "buffer", 10)
                    record("learned")
                    for (code in listOf("buf", "buff", "buffe")) select(code, "buffer")
                    select("class", "class", 20)
                    select("classic", "classic", 10)
                } else record("reload")
                setting("EnglishLongWordCandidateLimit", "1")
                val classWords = english(compose("class"))
                assertEquals(1, classWords.count { it.text == "class" })
                assertEquals(1, classWords.count { it.text == "classic" })
                assertEquals(1, classWords.count { it.text.length > 5 })
                assertTrue(classWords.none { it.text == "classes" })
                if (phase == "train") select("class", "classic")
                setting("EnglishLongWordCandidateLimit", "0")
                for (code in prefixes) assertTrue(english(compose(code, false)).none { it.text.length > code.length })
                setting("EnglishLongWordCandidateLimit", "3")
                val private = listOf(CapabilityFlag.Sensitive, CapabilityFlag.Password).joinToString("\n---\n") { privateWords(it) }
                assertEquals("Sensitive/Password must not expose learned history", baseline.readText(), private)
                setting("SpellEnabled", "False")
                for (code in prefixes) assertTrue(compose(code, false).none { it.text in listOf("buffer", "buffet", "bug") })
                session.connection.runImmediately { reset(); save() }
                println("ENGLISH_PREFIX_PHASE_OK $phase $ime $compact touch=$physical")
                } catch (failure: Throwable) {
                    session.capture("english-prefix-failure.png")
                    println("ENGLISH_PREFIX_FAILURE " + session.luaDiagnostics())
                    throw failure
                }
            }
        } finally {
            onMain {
                ShuangpinKeyboardLayouts.write(ime, originalLayout)
                prefs.candidates.mode.setValue(originalMode)
                prefs.keyboard.keepLettersUppercase.setValue(originalUppercase)
            }
            if (custom) org.fxboomk.fcitx5.android.data.pinyin.CustomShuangpinSchemeStore.save(originalCustom).getOrThrow()
        }
    }

    private fun <T> onMainValue(block: () -> T): T {
        var value: T? = null
        onMain { value = block() }
        @Suppress("UNCHECKED_CAST")
        return value as T
    }

    private fun withEditor(
        extraConfigFile: String? = null,
        allowLearning: Boolean = false,
        prepare: (FcitxConnection) -> Unit = {},
        body: (UiSession) -> Unit,
    ) {
        val connectionName = "CandidateExpansionUiTest"
        val connection = FcitxDaemon.connect(connectionName)
        val storage = context.createDeviceProtectedStorageContext()
        val root = storage.getExternalFilesDir(null) ?: storage.filesDir
        val originalFiles = (listOf(
            File(root, "config/profile"),
            File(root, "config/conf/pinyin.conf"),
            File(root, "config/conf/pinyin/pinyin.conf"),
        ) + listOfNotNull(extraConfigFile?.let { File(root, it) }))
            .associateWith { it.takeIf(File::exists)?.readBytes() }
        var activity: GestureEditingTestActivity? = null
        var service: FcitxInputMethodService? = null
        var session: UiSession? = null
        var originalIme: String? = null
        var originalEnabled: Array<String>? = null
        var configured = false
        try {
            activity = instrumentation.startActivitySync(
                Intent(context, GestureEditingTestActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ) as GestureEditingTestActivity
            val host = requireNotNull(activity)
            lateinit var editor: EditText
            onMain {
                editor = EditText(host).apply {
                    id = View.generateViewId()
                    inputType = InputType.TYPE_CLASS_TEXT
                    if (!allowLearning) imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                    hint = "Candidate expansion validation"
                }
                host.setContentView(editor)
                editor.requestFocus()
            }
            await("editor focus") { editor.isShown && editor.hasWindowFocus() }
            onMain {
                host.getSystemService(InputMethodManager::class.java)
                    .showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT)
            }
            await("input method view") {
                runningService()?.let { it.isInputViewShown && it.currentInputEditorInfo?.fieldId == editor.id } == true
            }
            instrumentation.waitForIdleSync()
            val activeService = requireNotNull(runningService()).also { service = it }
            originalIme = connection.runImmediately { currentIme().uniqueName }
            originalEnabled = connection.runImmediately { enabledIme().map { it.uniqueName }.toTypedArray() }
            connection.runImmediately {
                configured = true
                val enabled = requireNotNull(originalEnabled)
                if ("pinyin" !in enabled) setEnabledIme(enabled + "pinyin")
                activateIme("pinyin")
                // Preserve the real editor's focus-out handling when a menu opens another editor.
                val editorFlags = CapabilityFlags.fromEditorInfo(requireNotNull(activeService.currentInputEditorInfo))
                setCapFlags(CapabilityFlags(editorFlags.flags or CapabilityFlag.ClientSideInputPanel.flag))
                setImConfig("pinyin", RawConfig().apply {
                    getOrCreate("SymbolsEnabled").value = "True"
                    getOrCreate("FoldSymbolCandidates").value = "True"
                    getOrCreate("Prediction").value = "False"
                })
                reset()
            }
            await("full pinyin") { connection.runImmediately { inputMethodEntryCached.uniqueName } == "pinyin" }
            prepare(connection)
            // Scheme activation and preparation can change toolbarHeight, which posts
            // a theme-driven InputView replacement. Capture the final attached view.
            instrumentation.waitForIdleSync()
            session = UiSession(connection, editor, activeService)
            requireNotNull(session).runServiceJob { }
            onMain {
                requireNotNull(session).wm.attachWindow(KeyboardWindow)
            }
            body(requireNotNull(session))
        } finally {
            try {
                if (configured) connection.runImmediately {
                    reset()
                    originalEnabled?.let { setEnabledIme(it) }
                    originalIme?.takeIf { it in originalEnabled.orEmpty() }?.let { activateIme(it) }
                }
            } finally {
                try {
                    onMain {
                        session?.restoreRow()
                        session?.dismissOrdinaryMenu()
                        session?.popup()?.dismiss()
                        service?.let { windowManager(it).attachWindow(KeyboardWindow) }
                        activity?.finish()
                    }
                    instrumentation.waitForIdleSync()
                } finally {
                    try {
                        originalFiles.forEach { (file, bytes) ->
                            if (bytes != null) {
                                file.parentFile?.mkdirs()
                                file.writeBytes(bytes)
                            } else if (file.exists()) {
                                assertTrue("Could not restore absent configuration ${file.name}", file.delete())
                            }
                        }
                        connection.runImmediately { reloadConfig() }
                    } finally {
                        FcitxDaemon.disconnect(connectionName)
                    }
                }
            }
        }
    }

    private inner class UiSession(
        val connection: FcitxConnection,
        val editor: EditText,
        private val service: FcitxInputMethodService,
    ) {
        // Editor restarts and queued theme/font updates may replace these views.
        // Resolve the current surface together with the holder on main.
        val inputView: InputView get() = requireNotNull(service.inputView)
        val row: RecyclerView get() = inputView.allViews.filterIsInstance<RecyclerView>()
            .first { it.adapter is HorizontalCandidateViewAdapter }
        val wm: InputWindowManager get() = windowManager(service)
        private var originalRowParams: LinearLayout.LayoutParams? = null
        private var constrainedRow: RecyclerView? = null

        fun runServiceJob(block: suspend FcitxAPI.() -> Unit) {
            lateinit var job: Job
            onMain { job = service.postFcitxJob(block) }
            runBlocking { awaitServiceJob(job) }
        }

        fun clearEditor(keys: String) {
            runServiceJob { reset() }
            instrumentation.waitForIdleSync()
            // setText() implicitly restarts input. Make the restart explicit
            // and wait for its new connection before queuing the next keys.
            val previous = onMainValue {
                val old = service.currentInputConnection
                editor.text.clear()
                editor.setSelection(0)
                editor.context.getSystemService(InputMethodManager::class.java).restartInput(editor)
                old
            }
            await("new input connection before $keys", { editorDiagnostics() }) {
                service.currentInputEditorInfo?.fieldId == editor.id &&
                    service.currentInputConnection?.let { it !== previous } == true
            }
            // onStartInput schedules focus(false/true) on the service queue.
            // The main looper can go idle while these jobs are still pending.
            runServiceJob { reset() }
            instrumentation.waitForIdleSync()
            await("cleared editor/native preedit before $keys", diagnostics = { editorDiagnostics() }) {
                editor.text.isEmpty() && connection.runImmediately {
                    inputPanelCached.preedit.isEmpty() && clientPreeditCached.isEmpty()
                }
            }
        }

        fun type(keys: String, sendKeys: suspend FcitxAPI.(String) -> Unit = { text ->
            text.forEach { sendKey(it.toString(), states = KeyStates.Virtual.states) }
        }) {
            clearEditor(keys)
            runServiceJob { sendKeys(keys) }
            await("visible candidate presentation", diagnostics = { rowDiagnostics() }) {
                if (AppPrefs.getInstance().candidates.mode.getValue() == FloatingCandidatesMode.Always) {
                    val floating = floatingView()
                    floating.handleEvents && floating.isShown && floatingPage(floating).candidates.isNotEmpty()
                } else {
                    row.isShown && row.width > 0 && row.childCount > 0
                }
            }
        }

        fun floatingView(): CandidatesView =
            FcitxInputMethodService::class.java.getDeclaredField("candidatesView").apply { isAccessible = true }
                .get(inputView.service) as CandidatesView

        fun floatingPage(view: CandidatesView): FcitxEvent.PagedCandidateEvent.Data =
            CandidatesView::class.java.getDeclaredField("paged").apply { isAccessible = true }
                .get(view) as FcitxEvent.PagedCandidateEvent.Data

        fun floatingUi(view: CandidatesView): PagedCandidatesUi =
            CandidatesView::class.java.getDeclaredField("candidatesUi").apply { isAccessible = true }
                .get(view) as PagedCandidatesUi

        fun nextFloatingPage(view: CandidatesView) {
            val before = floatingPage(view)
            onMain {
                val pagination = floatingUi(view).root.getChildAt(before.candidates.size).tag as PaginationUi
                assertTrue(pagination.nextIcon.isShown)
                assertTrue(pagination.nextIcon.performClick())
            }
            await("next actual floating page") {
                val next = floatingPage(view)
                next.hasPrev && next.candidates.map { it.nativeIndex } != before.candidates.map { it.nativeIndex }
            }
        }

        fun constrainRow(width: Int) {
            onMain {
                val params = row.layoutParams as LinearLayout.LayoutParams
                if (originalRowParams == null) { originalRowParams = params; constrainedRow = row }
                row.layoutParams = LinearLayout.LayoutParams(params).apply { this.width = width; weight = 0f }
                row.requestLayout()
            }
            await("constrained candidate row", diagnostics = { rowDiagnostics() }) {
                row.isShown && row.width == width && !row.isLayoutRequested
            }
        }

        fun restoreRow() {
            originalRowParams?.let { params -> constrainedRow?.let { it.layoutParams = params; it.requestLayout() } }
        }

        fun visibleHolders(): List<CandidateViewHolder> {
            val bounds = Rect()
            return (0 until row.childCount).mapNotNull { index ->
                val child = row.getChildAt(index)
                val holder = row.getChildViewHolder(child) as? CandidateViewHolder ?: return@mapNotNull null
                if (child.getLocalVisibleRect(bounds) && bounds.left <= 0 && bounds.top <= 0 &&
                    bounds.right >= child.width && bounds.bottom >= child.height) holder else null
            }
        }

        fun visibleTexts() = visibleHolders().map { it.text }

        fun expand(): BaseExpandedCandidateWindow<*> {
            onMain {
                val button = requireNotNull(inputView.findViewById<View>(R.id.expand_candidate_btn))
                assertTrue("The expand button must be shown", button.isShown)
                assertTrue(button.performClick())
            }
            await("expanded window") { wm.currentWindowOrNull() is BaseExpandedCandidateWindow<*> }
            return wm.currentWindowOrNull() as BaseExpandedCandidateWindow<*>
        }

        fun expandedHolder(window: BaseExpandedCandidateWindow<*>, text: String): CandidateViewHolder {
            lateinit var recycler: RecyclerView
            onMain {
                recycler = inputView.allViews.filterIsInstance<RecyclerView>().first { it.adapter === window.adapter }
                recycler.scrollToPosition(0)
            }
            var scrollTarget = -1
            lateinit var bound: CandidateViewHolder
            await("bound expanded $text holder") {
                // Paging may replace the snapshot and recycle its holders between
                // frames. Resolve and capture the current item in one main-thread turn.
                val items = window.adapter.snapshot().items
                val position = items.indexOfFirst { it.text == text }
                if (position < 0 || recycler.isComputingLayout || recycler.isLayoutRequested ||
                    recycler.hasPendingAdapterUpdates()) return@await false
                val holder = recycler.findViewHolderForAdapterPosition(position) as? CandidateViewHolder
                if (holder == null) {
                    if (scrollTarget != position) {
                        recycler.scrollToPosition((position - 2).coerceAtLeast(0))
                        scrollTarget = position
                    }
                    return@await false
                }
                if (holder.candidate != items[position]) return@await false
                val bounds = Rect()
                if (!holder.itemView.isShown || !holder.itemView.getLocalVisibleRect(bounds) ||
                    bounds.left > 0 || bounds.top > 0 ||
                    bounds.right < holder.itemView.width || bounds.bottom < holder.itemView.height
                ) {
                    recycler.scrollToPosition((position - 2).coerceAtLeast(0))
                    scrollTarget = position
                    return@await false
                }
                bound = holder
                true
            }
            return bound
        }

        fun popup(): CandidateCharacterPopup? =
            BaseInputView::class.java.getDeclaredField("candidateCharacterPopup").apply { isAccessible = true }
                .get(inputView) as CandidateCharacterPopup?

        fun popupLabels(): List<TextView> {
            val popup = popup() ?: return emptyList()
            val content = CandidateCharacterPopup::class.java.getDeclaredField("content").apply { isAccessible = true }
                .get(popup) as ViewGroup
            return (0 until content.childCount).map { content.getChildAt(it) }.filterIsInstance<TextView>()
                .filter { it.text.isNotEmpty() }
        }

        fun ordinaryMenu() = BaseInputView::class.java.getDeclaredField("candidateActionMenu")
            .apply { isAccessible = true }.get(inputView) as PopupMenu?

        fun dismissOrdinaryMenu() {
            ordinaryMenu()?.dismiss()
        }

        fun capture(filename: String) {
            instrumentation.waitForIdleSync()
            val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
            val file = File(context.cacheDir, filename)
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
            println("EMOJI_UI_SCREENSHOT=${file.absolutePath}")
        }

        fun expectCommit(expected: String, click: View) = expectCommit(expected) { click }

        fun expectCommit(expected: String, currentView: () -> View?) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val commits = CopyOnWriteArrayList<String>()
            try {
                val flow = connection.runImmediately { eventFlow }
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    flow.filterIsInstance<FcitxEvent.CommitStringEvent>().collect { commits.add(it.data.text) }
                }
                val client = connection.runImmediately { clientPreeditCached.toString() }
                await("clickable $expected candidate", diagnostics = { rowDiagnostics() }) {
                    val click = currentView() ?: return@await false
                    println("EMOJI_UI_PRECLICK_EDITOR=${editorDiagnostics()}, clientPreedit=$client")
                    assertEquals("The editor must contain exactly the native client preedit", client, editor.text.toString())
                    if (client.isEmpty()) {
                        assertEquals(-1, BaseInputConnection.getComposingSpanStart(editor.text))
                        assertEquals(-1, BaseInputConnection.getComposingSpanEnd(editor.text))
                    } else {
                        assertEquals(0, BaseInputConnection.getComposingSpanStart(editor.text))
                        assertEquals(editor.text.length, BaseInputConnection.getComposingSpanEnd(editor.text))
                    }
                    assertTrue(click.performClick())
                    true
                }
                await("exact finished $expected commit", diagnostics = { "${editorDiagnostics()}, nativeCommits=$commits" }) {
                    editor.text.toString() == expected && commits.toList() == listOf(expected) &&
                        BaseInputConnection.getComposingSpanStart(editor.text) == -1 &&
                        BaseInputConnection.getComposingSpanEnd(editor.text) == -1
                }
                onMain {
                    assertEquals(expected, editor.text.toString())
                    assertEquals(listOf(expected), commits.toList())
                    assertEquals(-1, BaseInputConnection.getComposingSpanStart(editor.text))
                    assertEquals(-1, BaseInputConnection.getComposingSpanEnd(editor.text))
                    println("EMOJI_UI_POSTCLICK_EDITOR=${editorDiagnostics()}, nativeCommits=$commits")
                }
            } finally {
                scope.cancel()
            }
        }

        private val component get() =
            InputView::class.java.getDeclaredField("horizontalCandidate").apply { isAccessible = true }
                .get(inputView) as HorizontalCandidateComponent

        // onSizeChanged posts the viewport probe. A completed layout can still present the old width.
        private val completedGeometry = HorizontalCandidateComponent::class.java
            .getDeclaredField("completedViewportGeometry").apply { isAccessible = true }
        private val currentGeometry = HorizontalCandidateComponent::class.java
            .getDeclaredMethod("viewportGeometry").apply { isAccessible = true }
        private val completedSource = HorizontalCandidateComponent::class.java
            .getDeclaredField("completedViewportSource").apply { isAccessible = true }
        private val currentSource = HorizontalCandidateComponent::class.java
            .getDeclaredField("nativeCandidateSnapshot").apply { isAccessible = true }
        private val viewportApplying = HorizontalCandidateComponent::class.java
            .getDeclaredField("viewportApplying").apply { isAccessible = true }
        private val inputVersion = HorizontalCandidateComponent::class.java
            .getDeclaredField("viewportInputVersion").apply { isAccessible = true }
        private val completedVersion = HorizontalCandidateComponent::class.java
            .getDeclaredField("completedViewportInputVersion").apply { isAccessible = true }

        fun isPinRowReady(): Boolean = isLuaRowReady() && !row.isAnimating &&
            !viewportApplying.getBoolean(component) && inputVersion.getLong(component) == completedVersion.getLong(component)

        fun isLuaRowReady(): Boolean = row.isShown && !row.isLayoutRequested && !row.isComputingLayout &&
            !row.hasPendingAdapterUpdates() && completedGeometry.get(component) == currentGeometry.invoke(component) &&
            completedSource.get(component) === currentSource.get(component) && visibleHolders().isNotEmpty()

        fun awaitLuaRow(label: String): HorizontalCandidateComponent.ExpandedCandidateRow {
            lateinit var firstRow: HorizontalCandidateComponent.ExpandedCandidateRow
            await("bound Lua candidate row for $label", diagnostics = { luaDiagnostics() }) {
                if (!isLuaRowReady()) return@await false
                firstRow = component.expandedCandidateRow.replayCache.lastOrNull() ?: return@await false
                assertEquals(luaDiagnostics(), firstRow.visibleIndices, visibleHolders().map { it.candidate.nativeIndex })
                true
            }
            return firstRow
        }

        fun luaDiagnostics(expanded: BaseExpandedCandidateWindow<*>? = null): String =
            "${rowDiagnostics()}, actual=${visibleHolders().map { it.candidate.nativeIndex }}, " +
                "presented=${component.expandedCandidateRow.replayCache.lastOrNull()}, " +
                "geometry=${completedGeometry.get(component)}, current=${completedSource.get(component) === currentSource.get(component)}, " +
                "applying=${viewportApplying.getBoolean(component)}, inputVersion=${inputVersion.getLong(component)}, completedVersion=${completedVersion.getLong(component)}, " +
                "offset=${expanded?.adapter?.offset}, items=${expanded?.adapter?.snapshot()?.items?.take(10)?.map { it.nativeIndex to it.text }}"

        fun rowDiagnostics(): String =
            "width=${row.width}, measured=${row.measuredWidth}, shown=${row.isShown}, children=${row.childCount}, " +
                "layoutWidth=${row.layoutParams?.width}, layoutRequested=${row.isLayoutRequested}, " +
                "visible=${visibleTexts()}"

        private fun editorDiagnostics(): String =
            "text=${editor.text}, selection=${editor.selectionStart}..${editor.selectionEnd}, " +
                "editor=${editor.id}, serviceEditor=${service.currentInputEditorInfo?.fieldId}, inputConnection=${System.identityHashCode(service.currentInputConnection)}, " +
                "composing=${BaseInputConnection.getComposingSpanStart(editor.text)}.." +
                BaseInputConnection.getComposingSpanEnd(editor.text)
    }

    private fun windowManager(service: FcitxInputMethodService): InputWindowManager =
        service.inputView!!.javaClass.getDeclaredField("windowManager").apply { isAccessible = true }
            .get(service.inputView) as InputWindowManager

    private fun runningService(): FcitxInputMethodService? {
        val type = Class.forName("android.app.ActivityThread")
        val thread = type.getDeclaredMethod("currentActivityThread").invoke(null)
        val services = type.getDeclaredField("mServices").apply { isAccessible = true }.get(thread) as Map<*, *>
        return services.values.filterIsInstance<FcitxInputMethodService>().firstOrNull()
    }

    private fun await(label: String, diagnostics: () -> String = { "" }, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            var done = false
            onMain { done = condition() }
            if (done) return
            SystemClock.sleep(50)
        }
        onMain { assertTrue("Timed out waiting for $label: ${diagnostics()}", condition()) }
    }

    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)

    /** A candidate whose pinyin annotation is drawn beside the text, not above it. */
    private fun CandidateViewHolder.hasRightAnnotation(): Boolean =
        (candidate.displayComment ?: candidate.comment).isNotBlank() &&
            candidate.topPinyinAnnotation == null

    companion object {
        @ClassRule
        @JvmField
        val defaultIme = RequireDefaultImeRule()

        private val CHA_SYMBOLS = setOf("👎", "🍵", "❌", "❎")
    }
}
