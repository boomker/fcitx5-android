/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Rect
import android.os.SystemClock
import android.text.InputType
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.test.platform.app.InstrumentationRegistry
import org.fxboomk.fcitx5.android.data.prefs.AppPrefs
import org.fxboomk.fcitx5.android.input.editing.GestureEditingTestActivity
import org.fxboomk.fcitx5.android.testing.RequireDefaultImeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.ClassRule
import org.junit.Test
import kotlin.math.abs

class FloatingKeyboardResizeImeTest {
    companion object {
        @ClassRule
        @JvmField
        val defaultIme = RequireDefaultImeRule()
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun landscapeStartsAtPortraitFloatingSizeAndBottomDragCanGrowIt() {
        val internal = AppPrefs.getInstance().internal
        val storage = internal.floatingKeyboardHeightLandscapeRatio.sharedPreferences
        fun floatingKey(key: String) = key.startsWith("floating_keyboard_") ||
            key == internal.floatingModeEnabled.key
        val originalPreferences = storage.all.filterKeys(::floatingKey)
        var activity: GestureEditingTestActivity? = null
        var testedInput: InputView? = null
        var originalFloating = false
        var originalOneHanded = false
        var originalHeight = 0
        var originalWidth = 0
        var originalX = 0f
        var originalY = 0f
        try {
            val firstHost = instrumentation.startActivitySync(
                Intent(context, GestureEditingTestActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ) as GestureEditingTestActivity
            activity = firstHost
            val monitor = instrumentation.addMonitor(GestureEditingTestActivity::class.java.name, null, false)
            try {
                var recreatesHost = false
                onMain {
                    recreatesHost = firstHost.resources.configuration.orientation !=
                        Configuration.ORIENTATION_LANDSCAPE
                    // This activity request is released when the host finishes.
                    firstHost.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                }
                if (recreatesHost) {
                    activity = instrumentation.waitForMonitorWithTimeout(monitor, 10_000)
                        as? GestureEditingTestActivity
                        ?: error("The editor activity was not recreated in landscape")
                }
            } finally {
                instrumentation.removeMonitor(monitor)
            }
            val host = requireNotNull(activity)
            await("landscape configuration") {
                !host.isDestroyed && host.resources.configuration.orientation ==
                    Configuration.ORIENTATION_LANDSCAPE
            }
            lateinit var editor: EditText
            onMain {
                editor = EditText(host).apply {
                    id = View.generateViewId()
                    inputType = InputType.TYPE_CLASS_TEXT
                    imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or
                        EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                    hint = "Floating keyboard resize validation"
                }
                host.setContentView(editor)
                editor.requestFocus()
            }
            await("editor focus") { editor.isShown && editor.hasWindowFocus() }
            onMain {
                host.getSystemService(InputMethodManager::class.java)
                    .showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT)
            }
            await("real input view") {
                runningService()?.let { service ->
                    service.isInputViewShown && service.inputView?.isShown == true &&
                        service.currentInputEditorInfo?.fieldId == editor.id
                } == true
            }
            lateinit var input: InputView
            onMain {
                input = requireNotNull(runningService()?.inputView).also { testedInput = it }
                originalFloating = input.isFloating
                originalOneHanded = input.isOneHanded
                originalHeight = intField(input, "floatingHeightPx")
                originalWidth = intField(input, "floatingWidthPx")
                originalX = input.keyboardView.translationX
                originalY = input.keyboardView.translationY
                if (!input.isFloating) input.toggleFloatingMode(persist = false)
            }
            await("floating bottom handle") {
                input.keyboardView.height > 0 && bottomHandle(input).isShown &&
                    bottomHandle(input).height > 0 && !input.isLayoutRequested &&
                    !input.keyboardView.isLayoutRequested && !bottomHandle(input).isLayoutRequested
            }

            var expectedDefaultHeight = 0
            var expectedDefaultWidth = 0
            onMain {
                val metrics = input.resources.displayMetrics
                val portraitWidthRatio = 0.72f
                val portraitHeightRatio = 0.31f
                storage.edit()
                    .remove(internal.floatingKeyboardWidthLandscapeRatio.key)
                    .remove(internal.floatingKeyboardWidthRatio.key)
                    .remove(internal.floatingKeyboardWidthLegacy.key)
                    .remove(internal.floatingKeyboardHeightLandscapeRatio.key)
                    .remove(internal.floatingKeyboardHeightRatio.key)
                    .remove(internal.floatingKeyboardHeightLegacy.key)
                    .putFloat(internal.floatingKeyboardWidthPortraitRatio.key, portraitWidthRatio)
                    .putFloat(internal.floatingKeyboardHeightPortraitRatio.key, portraitHeightRatio)
                    .commit()
                expectedDefaultWidth = (metrics.heightPixels * portraitWidthRatio).toInt()
                    .coerceIn(intMethod(input, "getMinFloatingWidthPx"), intMethod(input, "getMaxFloatingWidthPx"))
                expectedDefaultHeight = (metrics.widthPixels * portraitHeightRatio).toInt()
                    .coerceIn(intMethod(input, "getMinFloatingHeightPx"), intMethod(input, "getMaxFloatingHeightPx"))
                setIntField(input, "floatingWidthPx", 0)
                setIntField(input, "floatingHeightPx", 0)
                invoke(input, "applyFloatingWidth")
                invoke(input, "applyFloatingHeight")
            }
            await("default floating size reuses portrait dimensions") {
                bodyHeight(input) == expectedDefaultHeight && input.keyboardView.width == expectedDefaultWidth &&
                    !input.keyboardView.isLayoutRequested
            }

            var compactLimit = 0
            var targetHeight = 0
            var initialHeight = 0
            onMain {
                val bodyHeight = bodyHeight(input)
                val bottomSpace = viewField(input, "bottomPaddingSpace")
                val margin = (bottomSpace.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin
                val toolbarAndPadding = input.keyboardView.height - bodyHeight - margin
                compactLimit = (input.resources.displayMetrics.heightPixels * 0.55f).toInt() -
                    toolbarAndPadding
                val minimum = intMethod(input, "getMinFloatingHeightPx")
                val maximum = intMethod(input, "getMaxFloatingHeightPx")
                initialHeight = compactLimit.coerceAtLeast(minimum)
                assertTrue("Manual resizing must have room beyond the old compact limit",
                    maximum > initialHeight + 2)
                targetHeight = initialHeight + (maximum - initialHeight) / 2
                // Only seed the starting geometry; growth below must pass through the touch listener.
                setIntField(input, "floatingHeightPx", initialHeight)
                input.keyboardView.translationY = 0f
                invoke(input, "applyFloatingHeight")
            }
            await("starting keyboard geometry") {
                bodyHeight(input) == initialHeight && !input.keyboardView.isLayoutRequested
            }
            var initialSurfaceHeight = 0
            onMain { initialSurfaceHeight = input.keyboardView.height }
            dragBottomHandle(input, targetHeight - initialHeight)
            await("height beyond the old compact limit") {
                bodyHeight(input) == targetHeight && input.keyboardView.height > initialSurfaceHeight &&
                    !input.keyboardView.isLayoutRequested
            }
            var grownSurfaceHeight = 0
            onMain {
                assertTrue(bodyHeight(input) > compactLimit)
                grownSurfaceHeight = input.keyboardView.height
                assertEquals("The rendered keyboard must grow with the drag, not only its cache",
                    (initialSurfaceHeight + targetHeight - initialHeight).toFloat(),
                    grownSurfaceHeight.toFloat(), 1f)
                assertEquals(targetHeight.toFloat() / input.resources.displayMetrics.heightPixels,
                    internal.floatingKeyboardHeightLandscapeRatio.getValue(), 0.00001f)
                // Reload the preference instead of letting the in-memory pixel cache mask a clamp.
                setIntField(input, "floatingHeightPx", 0)
                invoke(input, "applyFloatingHeight")
            }
            await("saved height after clearing the cache") {
                abs(bodyHeight(input) - targetHeight) <= 1 &&
                    abs(input.keyboardView.height - grownSurfaceHeight) <= 1 &&
                    !input.keyboardView.isLayoutRequested
            }

            // Request more than the screen allows so this also exercises the physical upper bound.
            dragBottomHandle(input, input.resources.displayMetrics.heightPixels * 2)
            await("maximum-size keyboard layout") {
                bodyHeight(input) == intMethod(input, "getMaxFloatingHeightPx") &&
                    input.keyboardView.height > grownSurfaceHeight &&
                    !input.keyboardView.isLayoutRequested && !bottomHandle(input).isLayoutRequested
            }
            onMain {
                assertWithinContainer(input.keyboardView, input.height, "keyboard")
                assertWithinContainer(bottomHandle(input), input.height, "bottom resize handle")
                assertWithinKeyboard(viewField(input, "adjustableHandle"), input.keyboardView)
            }
        } finally {
            try {
                onMain {
                    testedInput?.let { input ->
                        invoke(input, "cancelPendingSizeCommit")
                        if (input.isFloating != originalFloating) input.toggleFloatingMode(persist = false)
                        if (input.isOneHanded != originalOneHanded) input.toggleOneHandMode()
                        setIntField(input, "floatingHeightPx", originalHeight)
                        setIntField(input, "floatingWidthPx", originalWidth)
                        if (originalFloating) invoke(input, "applyFloatingHeight")
                        input.keyboardView.translationX = originalX
                        input.keyboardView.translationY = originalY
                        invoke(input, "updateHandlePosition")
                    }
                }
            } finally {
                try {
                    onMain {
                        activity?.let { host ->
                            try {
                                host.getSystemService(InputMethodManager::class.java)
                                    .hideSoftInputFromWindow(host.window.decorView.windowToken, 0)
                            } finally {
                                host.finish()
                            }
                        }
                    }
                    instrumentation.waitForIdleSync()
                    await("editor host destruction") { activity?.isDestroyed != false }
                } finally {
                    onMain {
                        storage.edit().apply {
                            storage.all.keys.filter(::floatingKey).forEach { remove(it) }
                            originalPreferences.forEach { (key, value) ->
                                when (value) {
                                    is Float -> putFloat(key, value)
                                    is Int -> putInt(key, value)
                                    is Boolean -> putBoolean(key, value)
                                    is Long -> putLong(key, value)
                                    is String -> putString(key, value)
                                    is Set<*> -> putStringSet(key, value.map { it as String }.toSet())
                                    else -> error("Unexpected floating preference type for $key")
                                }
                            }
                        }.commit()
                        runningService()?.inputView?.let { input ->
                            setIntField(input, "floatingHeightPx", 0)
                            setIntField(input, "floatingWidthPx", 0)
                        }
                    }
                }
            }
        }
    }

    private fun dragBottomHandle(input: InputView, delta: Int) {
        lateinit var handle: View
        val location = IntArray(2)
        var x = 0f
        var y = 0f
        onMain {
            handle = bottomHandle(input)
            handle.getLocationOnScreen(location)
            x = location[0] + handle.width / 2f
            y = location[1] + handle.height / 2f
        }
        val downTime = SystemClock.uptimeMillis()
        fun dispatch(action: Int, offset: Int) = onMain {
            val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y + offset, 0)
            try {
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                event.offsetLocation(-location[0].toFloat(), -location[1].toFloat())
                assertTrue("Bottom handle must consume resize events", handle.dispatchTouchEvent(event))
            } finally {
                event.recycle()
            }
        }
        dispatch(MotionEvent.ACTION_DOWN, 0)
        dispatch(MotionEvent.ACTION_MOVE, delta)
        instrumentation.waitForIdleSync()
        dispatch(MotionEvent.ACTION_UP, delta)
        instrumentation.waitForIdleSync()
    }

    private fun assertWithinContainer(view: View, height: Int, label: String) {
        val bounds = Rect().also(view::getHitRect)
        assertTrue("$label must be shown", view.isShown)
        assertTrue("$label must stay inside the input view: $bounds; height=$height",
            bounds.top >= 0 && bounds.bottom <= height)
    }

    private fun assertWithinKeyboard(handle: View, keyboard: View) {
        val handleLocation = IntArray(2).also(handle::getLocationOnScreen)
        val keyboardLocation = IntArray(2).also(keyboard::getLocationOnScreen)
        val handleBounds = Rect(handleLocation[0], handleLocation[1],
            handleLocation[0] + handle.width, handleLocation[1] + handle.height)
        val keyboardBounds = Rect(keyboardLocation[0], keyboardLocation[1],
            keyboardLocation[0] + keyboard.width, keyboardLocation[1] + keyboard.height)
        assertTrue("Four-way move handle must stay inside the keyboard: $handleBounds; keyboard=$keyboardBounds",
            keyboardBounds.contains(handleBounds))
    }

    private fun bottomHandle(input: InputView) = viewField(input, "floatingBottomHandle")
    private fun bodyHeight(input: InputView) = intMethod(input, "resolveFloatingHeight")
    private fun viewField(input: InputView, name: String) = field(name).get(input) as View
    private fun intField(input: InputView, name: String) = field(name).getInt(input)
    private fun setIntField(input: InputView, name: String, value: Int) = field(name).setInt(input, value)
    private fun field(name: String) = InputView::class.java.getDeclaredField(name).apply { isAccessible = true }
    private fun intMethod(input: InputView, name: String) = invoke(input, name) as Int
    private fun invoke(input: InputView, name: String): Any? = InputView::class.java
        .getDeclaredMethod(name).apply { isAccessible = true }.invoke(input)

    private fun runningService(): FcitxInputMethodService? {
        val type = Class.forName("android.app.ActivityThread")
        val thread = type.getDeclaredMethod("currentActivityThread").invoke(null)
        val services = type.getDeclaredField("mServices").apply { isAccessible = true }
            .get(thread) as Map<*, *>
        return services.values.filterIsInstance<FcitxInputMethodService>().firstOrNull()
    }

    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)

    private fun await(label: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            var ready = false
            onMain { ready = condition() }
            if (ready) return
            SystemClock.sleep(50)
        }
        onMain { assertTrue("Timed out waiting for $label", condition()) }
    }
}
