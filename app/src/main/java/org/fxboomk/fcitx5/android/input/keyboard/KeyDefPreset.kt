/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.keyboard

import android.graphics.Typeface
import androidx.annotation.DrawableRes
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.core.FcitxKeyMapping
import org.fxboomk.fcitx5.android.core.KeyState
import org.fxboomk.fcitx5.android.core.KeyStates
import org.fxboomk.fcitx5.android.core.KeySym
import org.fxboomk.fcitx5.android.data.InputFeedbacks
import org.fxboomk.fcitx5.android.input.keyboard.KeyDef.Appearance.Border
import org.fxboomk.fcitx5.android.input.keyboard.KeyDef.Appearance.Variant
import org.fxboomk.fcitx5.android.input.picker.PickerWindow

// Import Macro types
import org.fxboomk.fcitx5.android.input.keyboard.MacroAction
import org.fxboomk.fcitx5.android.input.keyboard.MacroStep
import org.fxboomk.fcitx5.android.input.keyboard.KeyRef

private val symbolKeyActionMapping = mapOf(
    "。" to "."
)

val NumLockState = KeyStates(KeyState.NumLock, KeyState.Virtual)

class SymbolKey(
    val symbol: String,
    percentWidth: Float = 0.1f,
    variant: Variant = Variant.Normal,
    popup: Array<Popup>? = null,
    textColor: Int? = null,
    textColorMonet: String? = null,
    backgroundColor: Int? = null,
    backgroundColorMonet: String? = null,
    shadowColor: Int? = null,
    shadowColorMonet: String? = null,
    val swipe: MacroAction? = null,
    val swipeLabel: String? = null,
    val swipeUp: MacroAction? = null,
    val swipeDown: MacroAction? = null,
    val swipeUpLabel: String? = null,
    val swipeDownLabel: String? = null
) : KeyDef(
    if (swipeLabel.isNullOrEmpty() && swipeUpLabel.isNullOrEmpty() && swipeDownLabel.isNullOrEmpty()) {
        Appearance.Text(
            displayText = symbol,
            textSize = 23f,
            percentWidth = percentWidth,
            variant = variant,
            textColor = textColor,
            textColorMonet = textColorMonet,
            backgroundColor = backgroundColor,
            backgroundColorMonet = backgroundColorMonet,
            shadowColor = shadowColor,
            shadowColorMonet = shadowColorMonet
        )
    } else {
        Appearance.AltText(
            displayText = symbol,
            altText = swipeUpLabel ?: if (swipeDownLabel == null) swipeLabel.orEmpty() else "",
            altText1 = swipeDownLabel,
            character = symbol,
            textSize = 23f,
            percentWidth = percentWidth,
            variant = variant,
            textColor = textColor,
            textColorMonet = textColorMonet,
            backgroundColor = backgroundColor,
            backgroundColorMonet = backgroundColorMonet,
            shadowColor = shadowColor,
            shadowColorMonet = shadowColorMonet
        ).apply {
            directionalSwipeLabels = swipeUpLabel != null || swipeDownLabel != null
        }
    },
    buildSet {
        add(Behavior.Press(KeyAction.FcitxKeyAction(symbolKeyActionMapping[symbol] ?: symbol)))
        if (swipeUp != null || swipeDown != null) {
            add(Behavior.Swipe(upMacro = swipeUp, downMacro = swipeDown, overrideDefaults = true))
        } else {
            swipe?.let { add(Behavior.Swipe(it)) }
        }
    },
    popup ?: arrayOf(
        Popup.Preview(symbol),
        Popup.Keyboard.Preset(symbol)
    )
)

class AlphabetKey(
    val character: String,
    val punctuation: String,
    val punctuation1: String? = null,
    val displayText: String = character,
    variant: Variant = Variant.Normal,
    popup: Array<Popup>? = null,
    weight: Float? = null,
    textColor: Int? = null,
    textColorMonet: String? = null,
    altTextColor: Int? = null,
    altTextColorMonet: String? = null,
    backgroundColor: Int? = null,
    backgroundColorMonet: String? = null,
    shadowColor: Int? = null,
    shadowColorMonet: String? = null,
    commitPunctuationDirectly: Boolean = false
) : KeyDef(
    Appearance.AltText(
        displayText = displayText,
        altText = punctuation,
        altText1 = punctuation1,
        character = character,
        supportsUppercaseHint = true,
        textSize = 23f,
        variant = variant,
        percentWidth = weight ?: 0.1f,
        textColor = textColor,
        textColorMonet = textColorMonet,
        altTextColor = altTextColor,
        altTextColorMonet = altTextColorMonet,
        backgroundColor = backgroundColor,
        backgroundColorMonet = backgroundColorMonet,
        shadowColor = shadowColor,
        shadowColorMonet = shadowColorMonet
    ),
    setOf(
        Behavior.Press(KeyAction.FcitxKeyAction(character)),
        Behavior.Swipe(
            if (commitPunctuationDirectly) {
                KeyAction.CommitAction(punctuation)
            } else {
                KeyAction.FcitxKeyAction(punctuation)
            },
            punctuation1?.takeIf { it.isNotEmpty() }?.let {
                if (commitPunctuationDirectly) {
                    KeyAction.CommitAction(it)
                } else {
                    KeyAction.FcitxKeyAction(it)
                }
            }
        )
    ),
    popup ?: arrayOf(
        Popup.AltPreview(character, punctuation, punctuation1),
        Popup.Keyboard.Preset(character)
    )
)

class AlphabetDigitKey(
    val character: String,
    altText: String,
    val sym: Int,
    popup: Array<Popup>? = null
) : KeyDef(
    Appearance.AltText(
        displayText = character,
        altText = altText,
        character = character,
        textSize = 23f
    ),
    setOf(
        Behavior.Press(KeyAction.FcitxKeyAction(character)),
        Behavior.Swipe(KeyAction.SymAction(KeySym(sym), NumLockState))
    ),
    popup ?: arrayOf(
        Popup.AltPreview(character, altText),
        Popup.Keyboard.Preset(character)
    )
) {
    constructor(
        char: String,
        digit: Int,
        popup: Array<Popup>? = null
    ) : this(
        char,
        digit.toString(),
        FcitxKeyMapping.FcitxKey_KP_0 + digit,
        popup
    )
}

class CapsKey(
    percentWidth: Float = 0.15f,
    textColor: Int? = null,
    textColorMonet: String? = null,
    backgroundColor: Int? = null,
    backgroundColorMonet: String? = null,
    shadowColor: Int? = null,
    shadowColorMonet: String? = null,
    val swipe: MacroAction? = null,
    val swipeLabel: String? = null,
    val swipeUp: MacroAction? = null,
    val swipeDown: MacroAction? = null,
    val swipeUpLabel: String? = null,
    val swipeDownLabel: String? = null
) : KeyDef(
    if (swipeLabel.isNullOrEmpty() && swipeUpLabel.isNullOrEmpty() && swipeDownLabel.isNullOrEmpty()) {
        Appearance.Image(
            src = R.drawable.ic_capslock_none,
            viewId = R.id.button_caps,
            percentWidth = percentWidth,
            variant = Variant.Alternative,
            textColor = textColor,
            textColorMonet = textColorMonet,
            backgroundColor = backgroundColor,
            backgroundColorMonet = backgroundColorMonet,
            shadowColor = shadowColor,
            shadowColorMonet = shadowColorMonet
        )
    } else {
        Appearance.ImageAltText(
            src = R.drawable.ic_capslock_none,
            altText = swipeUpLabel ?: if (swipeDownLabel == null) swipeLabel.orEmpty() else "",
            altText1 = swipeDownLabel,
            viewId = R.id.button_caps,
            percentWidth = percentWidth,
            variant = Variant.Alternative,
            textColor = textColor,
            textColorMonet = textColorMonet,
            backgroundColor = backgroundColor,
            backgroundColorMonet = backgroundColorMonet,
            shadowColor = shadowColor,
            shadowColorMonet = shadowColorMonet
        ).apply {
            directionalSwipeLabels = swipeUpLabel != null || swipeDownLabel != null
        }
    },
    buildSet {
        add(Behavior.Press(KeyAction.CapsAction(false)))
        add(Behavior.LongPress(KeyAction.CapsAction(true)))
        add(Behavior.DoubleTap(KeyAction.CapsAction(true)))
        if (swipeUp != null || swipeDown != null) {
            add(Behavior.Swipe(upMacro = swipeUp, downMacro = swipeDown, overrideDefaults = true))
        } else {
            swipe?.let { add(Behavior.Swipe(it)) }
        }
    }
)

class LayoutSwitchKey(
    displayText: String,
    val to: String = "",
    percentWidth: Float = 0.15f,
    variant: Variant = Variant.Alternative,
    viewId: Int = R.id.button_layout_switch,
    textColor: Int? = null,
    textColorMonet: String? = null,
    backgroundColor: Int? = null,
    backgroundColorMonet: String? = null,
    shadowColor: Int? = null,
    shadowColorMonet: String? = null,
    val swipe: MacroAction? = null,
    val swipeLabel: String? = null,
    val swipeUp: MacroAction? = null,
    val swipeDown: MacroAction? = null,
    val swipeUpLabel: String? = null,
    val swipeDownLabel: String? = null
) : KeyDef(
    if (swipeLabel.isNullOrEmpty() && swipeUpLabel.isNullOrEmpty() && swipeDownLabel.isNullOrEmpty()) {
        Appearance.Text(
            displayText,
            textSize = 16f,
            textStyle = Typeface.BOLD,
            percentWidth = percentWidth,
            variant = variant,
            viewId = viewId,
            textColor = textColor,
            textColorMonet = textColorMonet,
            backgroundColor = backgroundColor,
            backgroundColorMonet = backgroundColorMonet,
            shadowColor = shadowColor,
            shadowColorMonet = shadowColorMonet
        )
    } else {
        Appearance.AltText(
            displayText = displayText,
            altText = swipeUpLabel ?: if (swipeDownLabel == null) swipeLabel.orEmpty() else "",
            altText1 = swipeDownLabel,
            character = displayText,
            textSize = 16f,
            textStyle = Typeface.BOLD,
            percentWidth = percentWidth,
            variant = variant,
            viewId = viewId,
            textColor = textColor,
            textColorMonet = textColorMonet,
            backgroundColor = backgroundColor,
            backgroundColorMonet = backgroundColorMonet,
            shadowColor = shadowColor,
            shadowColorMonet = shadowColorMonet
        ).apply {
            directionalSwipeLabels = swipeUpLabel != null || swipeDownLabel != null
        }
    },
    buildSet {
        add(Behavior.Press(KeyAction.LayoutSwitchAction(to)))
        if (swipeUp != null || swipeDown != null) {
            add(Behavior.Swipe(upMacro = swipeUp, downMacro = swipeDown, overrideDefaults = true))
        } else {
            swipe?.let { add(Behavior.Swipe(it)) }
        }
    },
    arrayOf(
       Popup.Menu(
        // PickerWindow symbols or numberkeyboard switch
        arrayOf(
            Popup.Menu.Item(
                "Symbols",
                R.drawable.ic_baseline_emoji_symbols_24,
                KeyAction.LayoutSwitchAction(PickerWindow.Key.Symbol.name)
            ),
            Popup.Menu.Item(
                "NumPad",
                R.drawable.ic_number_pad,
                KeyAction.LayoutSwitchAction(NumberKeyboard.Name)
            )
        )
       )
    )
)

class BackspaceKey(
    percentWidth: Float = 0.15f,
    variant: Variant = Variant.Alternative,
    textColor: Int? = null,
    textColorMonet: String? = null,
    backgroundColor: Int? = null,
    backgroundColorMonet: String? = null,
    shadowColor: Int? = null,
    shadowColorMonet: String? = null,
    val swipe: MacroAction? = null,
    val swipeLabel: String? = null,
    val swipeUp: MacroAction? = null,
    val swipeDown: MacroAction? = null,
    val swipeUpLabel: String? = null,
    val swipeDownLabel: String? = null
) : KeyDef(
    if (swipeLabel.isNullOrEmpty() && swipeUpLabel.isNullOrEmpty() && swipeDownLabel.isNullOrEmpty()) {
        Appearance.Image(
            src = R.drawable.ic_baseline_backspace_24,
            percentWidth = percentWidth,
            variant = variant,
            viewId = R.id.button_backspace,
            soundEffect = InputFeedbacks.SoundEffect.Delete,
            textColor = textColor,
            textColorMonet = textColorMonet,
            backgroundColor = backgroundColor,
            backgroundColorMonet = backgroundColorMonet,
            shadowColor = shadowColor,
            shadowColorMonet = shadowColorMonet
        )
    } else {
        Appearance.ImageAltText(
            src = R.drawable.ic_baseline_backspace_24,
            altText = swipeUpLabel ?: if (swipeDownLabel == null) swipeLabel.orEmpty() else "",
            altText1 = swipeDownLabel,
            percentWidth = percentWidth,
            variant = variant,
            viewId = R.id.button_backspace,
            soundEffect = InputFeedbacks.SoundEffect.Delete,
            textColor = textColor,
            textColorMonet = textColorMonet,
            backgroundColor = backgroundColor,
            backgroundColorMonet = backgroundColorMonet,
            shadowColor = shadowColor,
            shadowColorMonet = shadowColorMonet
        ).apply {
            directionalSwipeLabels = swipeUpLabel != null || swipeDownLabel != null
        }
    },
    buildSet {
        add(Behavior.Press(KeyAction.SymAction(KeySym(FcitxKeyMapping.FcitxKey_BackSpace))))
        add(Behavior.Repeat(KeyAction.SymAction(KeySym(FcitxKeyMapping.FcitxKey_BackSpace))))
        if (swipeUp != null || swipeDown != null) {
            add(Behavior.Swipe(upMacro = swipeUp, downMacro = swipeDown, overrideDefaults = true))
        } else {
            swipe?.let { add(Behavior.Swipe(it)) }
        }
    }
)

class QuickPhraseKey : KeyDef(
    Appearance.Image(
        src = R.drawable.ic_baseline_format_quote_24,
        variant = Variant.Alternative,
        viewId = R.id.button_quickphrase
    ),
    setOf(
        Behavior.Press(KeyAction.QuickPhraseAction),
        Behavior.LongPress(KeyAction.UnicodeAction)
    )
)

class CommaKey(
    percentWidth: Float,
    variant: Variant,
    textColor: Int? = null,
    textColorMonet: String? = null,
    backgroundColor: Int? = null,
    backgroundColorMonet: String? = null,
    shadowColor: Int? = null,
    shadowColorMonet: String? = null
) : KeyDef(
    Appearance.ImageText(
        displayText = ",",
        textSize = 23f,
        percentWidth = percentWidth,
        variant = variant,
        src = R.drawable.ic_baseline_tag_faces_24,
        textColor = textColor,
        textColorMonet = textColorMonet,
        backgroundColor = backgroundColor,
        backgroundColorMonet = backgroundColorMonet,
        shadowColor = shadowColor,
        shadowColorMonet = shadowColorMonet
    ),
    setOf(
        Behavior.Press(KeyAction.FcitxKeyAction(","))
    ),
    arrayOf(
        Popup.Preview(","),
        Popup.Menu(
            arrayOf(
                Popup.Menu.Item(
                    "Emoji",
                    R.drawable.ic_baseline_tag_faces_24,
                    KeyAction.PickerSwitchAction(PickerWindow.Key.Emoji)
                ),
                Popup.Menu.Item(
                    "QuickPhrase",
                    R.drawable.ic_baseline_format_quote_24,
                    KeyAction.QuickPhraseAction
                ),
                Popup.Menu.Item(
                    "Unicode",
                    R.drawable.ic_logo_unicode,
                    KeyAction.UnicodeAction
                )
            )
        )
    )
)

class LanguageKey(
    percentWidth: Float = 0.1f,
    textColor: Int? = null,
    textColorMonet: String? = null,
    backgroundColor: Int? = null,
    backgroundColorMonet: String? = null,
    shadowColor: Int? = null,
    shadowColorMonet: String? = null
) : KeyDef(
    Appearance.Image(
        src = R.drawable.ic_baseline_language_24,
        variant = Variant.AltForeground,
        viewId = R.id.button_lang,
        percentWidth = percentWidth,
        textColor = textColor,
        textColorMonet = textColorMonet,
        backgroundColor = backgroundColor,
        backgroundColorMonet = backgroundColorMonet,
        shadowColor = shadowColor,
        shadowColorMonet = shadowColorMonet
    ),
    setOf(
        Behavior.Press(KeyAction.LangSwitchAction),
        Behavior.LongPress(KeyAction.ShowInputMethodPickerAction)
    )
)

class SpaceKey(
    percentWidth: Float = 0f,
    textColor: Int? = null,
    textColorMonet: String? = null,
    backgroundColor: Int? = null,
    backgroundColorMonet: String? = null,
    shadowColor: Int? = null,
    shadowColorMonet: String? = null
) : KeyDef(
    Appearance.Text(
        displayText = " ",
        textSize = 13f,
        percentWidth = percentWidth,
        border = Border.Special,
        viewId = R.id.button_space,
        soundEffect = InputFeedbacks.SoundEffect.SpaceBar,
        textColor = textColor,
        textColorMonet = textColorMonet,
        backgroundColor = backgroundColor,
        backgroundColorMonet = backgroundColorMonet,
        shadowColor = shadowColor,
        shadowColorMonet = shadowColorMonet
    ),
    setOf(
        Behavior.Press(KeyAction.SymAction(KeySym(FcitxKeyMapping.FcitxKey_space))),
        Behavior.LongPress(KeyAction.SpaceLongPressAction)
    )
)

class ReturnKey(
    percentWidth: Float = 0.15f,
    textColor: Int? = null,
    textColorMonet: String? = null,
    backgroundColor: Int? = null,
    backgroundColorMonet: String? = null,
    shadowColor: Int? = null,
    shadowColorMonet: String? = null,
    val swipe: MacroAction? = null,
    val swipeLabel: String? = null,
    val swipeUp: MacroAction? = null,
    val swipeDown: MacroAction? = null,
    val swipeUpLabel: String? = null,
    val swipeDownLabel: String? = null
) : KeyDef(
    if (swipeLabel.isNullOrEmpty() && swipeUpLabel.isNullOrEmpty() && swipeDownLabel.isNullOrEmpty()) {
        Appearance.Image(
            src = R.drawable.ic_baseline_keyboard_return_24,
            percentWidth = percentWidth,
            variant = Variant.Accent,
            border = Border.Special,
            viewId = R.id.button_return,
            soundEffect = InputFeedbacks.SoundEffect.Return,
            textColor = textColor,
            textColorMonet = textColorMonet,
            backgroundColor = backgroundColor,
            backgroundColorMonet = backgroundColorMonet,
            shadowColor = shadowColor,
            shadowColorMonet = shadowColorMonet
        )
    } else {
        Appearance.ImageAltText(
            src = R.drawable.ic_baseline_keyboard_return_24,
            altText = swipeUpLabel ?: if (swipeDownLabel == null) swipeLabel.orEmpty() else "",
            altText1 = swipeDownLabel,
            percentWidth = percentWidth,
            variant = Variant.Accent,
            border = Border.Special,
            viewId = R.id.button_return,
            soundEffect = InputFeedbacks.SoundEffect.Return,
            textColor = textColor,
            textColorMonet = textColorMonet,
            backgroundColor = backgroundColor,
            backgroundColorMonet = backgroundColorMonet,
            shadowColor = shadowColor,
            shadowColorMonet = shadowColorMonet
        ).apply {
            directionalSwipeLabels = swipeUpLabel != null || swipeDownLabel != null
        }
    },
    buildSet {
        add(Behavior.Press(KeyAction.SymAction(KeySym(FcitxKeyMapping.FcitxKey_Return))))
        if (swipeUp != null || swipeDown != null) {
            add(Behavior.Swipe(upMacro = swipeUp, downMacro = swipeDown, overrideDefaults = true))
        } else {
            swipe?.let { add(Behavior.Swipe(it)) }
        }
    },
    arrayOf(
        Popup.Menu(
            arrayOf(
                Popup.Menu.Item(
                    "Emoji", R.drawable.ic_baseline_tag_faces_24, KeyAction.PickerSwitchAction()
                )
            )
        )
    ),
)

class ImageLayoutSwitchKey(
    @DrawableRes
    icon: Int,
    to: String,
    percentWidth: Float = 0.1f,
    variant: Variant = Variant.AltForeground,
    viewId: Int = -1
) : KeyDef(
    Appearance.Image(
        src = icon,
        percentWidth = percentWidth,
        variant = variant,
        viewId = viewId
    ),
    setOf(
        Behavior.Press(KeyAction.LayoutSwitchAction(to))
    )
)

class ImagePickerSwitchKey(
    @DrawableRes
    icon: Int,
    to: PickerWindow.Key,
    percentWidth: Float = 0.1f,
    variant: Variant = Variant.AltForeground,
    viewId: Int = -1
) : KeyDef(
    Appearance.Image(
        src = icon,
        percentWidth = percentWidth,
        variant = variant,
        viewId = viewId
    ),
    setOf(
        Behavior.Press(KeyAction.PickerSwitchAction(to))
    )
)

class TextPickerSwitchKey(
    text: String,
    to: PickerWindow.Key,
    percentWidth: Float = 0.1f,
    variant: Variant = Variant.AltForeground,
    viewId: Int = -1
) : KeyDef(
    Appearance.Text(
        displayText = text,
        textSize = 16f,
        percentWidth = percentWidth,
        variant = variant,
        viewId = viewId,
        textStyle = Typeface.BOLD
    ),
    setOf(
        Behavior.Press(KeyAction.PickerSwitchAction(to))
    )
)

class MiniSpaceKey : KeyDef(
    Appearance.Image(
        src = R.drawable.ic_baseline_space_bar_24,
        percentWidth = 0.15f,
        variant = Variant.Alternative,
        viewId = R.id.button_mini_space
    ),
    setOf(
        Behavior.Press(KeyAction.SymAction(KeySym(FcitxKeyMapping.FcitxKey_space)))
    )
)

class NumPadKey(
    displayText: String,
    val sym: Int,
    textSize: Float = 16f,
    percentWidth: Float = 0.1f,
    variant: Variant = Variant.Normal
) : KeyDef(
    Appearance.Text(
        displayText,
        textSize = textSize,
        percentWidth = percentWidth,
        variant = variant
    ),
    setOf(
        Behavior.Press(KeyAction.SymAction(KeySym(sym), NumLockState))
    )
)

/**
 * Macro 按键，支持自定义 tap/swipe/longPress 行为
 * @param label 显示文本（点击行为）
 * @param altLabel 备选显示文本（上划行为，可选）
 * @param altLabel1 第二个备选显示文本（下划行为，可选）
 * @param longPressLabel 长按时在 Popup 选单中显示的标签文本（可选）
 * @param tap 点击时执行的 macro
 * @param swipeUp 上划执行的 macro（“划动事件(上划)”，优先级高于副标签，可选）
 * @param swipeDown 下划执行的 macro（“划动事件(下划)”，优先级高于副标签，可选）
 * @param swipe 旧版单个 “划动事件” macro；仅作运行时回退兼容旧布局（可选）
 * @param longPress 长按时执行的 macro（可选）
 * @param percentWidth 按键宽度比例
 * @param variant 样式变体
 * @param popup 弹出菜单（可选）
 */
class MacroKey(
    val label: String,
    val character: String = label,
    val altLabel: String? = null,
    val altLabel1: String? = null,
    val longPressLabel: String? = null,
    val tap: MacroAction,
    val swipeUp: MacroAction? = null,
    val swipeDown: MacroAction? = null,
    val swipe: MacroAction? = null,
    val longPress: MacroAction? = null,
    percentWidth: Float = 0.1f,
    variant: Variant = Variant.Normal,
    popup: Array<Popup>? = null,
    textColor: Int? = null,
    textColorMonet: String? = null,
    altTextColor: Int? = null,
    altTextColorMonet: String? = null,
    backgroundColor: Int? = null,
    backgroundColorMonet: String? = null,
    shadowColor: Int? = null,
    shadowColorMonet: String? = null,
    preserveConfiguredDisplayCase: Boolean = false
) : KeyDef(
    Appearance.AltText(
        displayText = label,
        altText = altLabel ?: "",
        altText1 = altLabel1,
        character = character,
        preserveConfiguredDisplayCase = preserveConfiguredDisplayCase,
        followsCapsState = false,
        caseAwareCapsState = true,
        textSize = 23f,
        percentWidth = percentWidth,
        variant = variant,
        textColor = textColor,
        textColorMonet = textColorMonet,
        altTextColor = altTextColor,
        altTextColorMonet = altTextColorMonet,
        backgroundColor = backgroundColor,
        backgroundColorMonet = backgroundColorMonet,
        shadowColor = shadowColor,
        shadowColorMonet = shadowColorMonet
    ),
    buildBehaviors(tap, swipeUp, swipeDown, swipe, longPress, altLabel, altLabel1),
    buildPopup(popup, tap, label, character, longPress, longPressLabel)
) {
    private companion object {
        private val FCITX_SYMBOL_LABELS = mapOf(
            "grave" to "`",
            "asciitilde" to "~",
            "tilde" to "~",
            "minus" to "-",
            "underscore" to "_",
            "equal" to "=",
            "plus" to "+",
            "bracketleft" to "[",
            "braceleft" to "{",
            "bracketright" to "]",
            "braceright" to "}",
            "backslash" to "\\",
            "bar" to "|",
            "semicolon" to ";",
            "colon" to ":",
            "apostrophe" to "'",
            "quotedbl" to "\"",
            "comma" to ",",
            "less" to "<",
            "period" to ".",
            "greater" to ">",
            "slash" to "/",
            "question" to "?",
            "exclam" to "!",
            "at" to "@",
            "numbersign" to "#",
            "dollar" to "$",
            "percent" to "%",
            "asciicircum" to "^",
            "ampersand" to "&",
            "asterisk" to "*",
            "parenleft" to "(",
            "parenright" to ")",
            "bracket_l" to "[",
            "bracket_r" to "]",
            "multiply" to "*",
            "add" to "+",
            "subtract" to "-",
            "divide" to "/",
            "separator" to ",",
            "kp_0" to "0",
            "kp_1" to "1",
            "kp_2" to "2",
            "kp_3" to "3",
            "kp_4" to "4",
            "kp_5" to "5",
            "kp_6" to "6",
            "kp_7" to "7",
            "kp_8" to "8",
            "kp_9" to "9",
            "kp_add" to "+",
            "kp_subtract" to "-",
            "kp_multiply" to "*",
            "kp_divide" to "/",
            "kp_decimal" to ".",
            "kp_equal" to "=",
            "kp_separator" to ",",
            "kp_tab" to "Tab",
            "kp_space" to "Space",
            "kp_enter" to "Enter"
        )

        fun buildBehaviors(
            tap: MacroAction,
            swipeUp: MacroAction?,
            swipeDown: MacroAction?,
            swipe: MacroAction?,
            longPress: MacroAction?,
            altLabel: String?,
            altLabel1: String?
        ): Set<Behavior> {
            return buildSet {
                add(Behavior.Press(tap))
                // 副标签提交动作（与显示布局 Primary/Secondary 绑定）
                val primaryCommit = altLabel?.takeIf { it.isNotEmpty() }
                    ?.let(KeyAction::CommitAction)
                val secondaryCommit = altLabel1?.takeIf { it.isNotEmpty() }
                    ?.let(KeyAction::CommitAction)
                // 只要存在任意一种划动来源就需要 Swipe 行为：
                // 自定义上/下划宏、副标签提交、或旧版回退宏。
                val hasSwipe = swipeUp != null || swipeDown != null ||
                    primaryCommit != null || secondaryCommit != null || swipe != null
                if (hasSwipe) {
                    add(
                        Behavior.Swipe(
                            action = primaryCommit,
                            downAction = secondaryCommit,
                            upMacro = swipeUp,
                            downMacro = swipeDown,
                            legacyMacro = swipe
                        )
                    )
                }
                longPress?.let { add(Behavior.LongPress(it)) }
            }
        }

        /**
         * Build popup based on macro content
         * - If longPress macro is configured, it appears as the first candidate in the popup
         * - If tap macro has only one tap key, generate popup for that key
         * - Otherwise, use the display label for previews and the logical character for
         *   popup preset lookup
         */
        fun buildPopup(
            explicitPopup: Array<Popup>?,
            tap: MacroAction,
            label: String,
            character: String,
            longPress: MacroAction? = null,
            longPressLabel: String? = null
        ): Array<Popup>? {
            // If explicit popup is provided, use it
            if (explicitPopup != null) {
                return explicitPopup
            }

            val popupList = mutableListOf<Popup>()
            val popupCharacter = character.filterNot(::isPopupFormattingCharacter)
                .ifBlank { character }
            val popupLabel = label.filterNot(::isPopupFormattingCharacter).ifBlank { label }
            // PopupPreset is keyed by the label the user sees. A MacroKey may emit a
            // different logical character, so keep that character as a fallback for
            // layouts that have no preset for the customized label.
            val popupFallback = popupCharacter.takeIf { it.isNotBlank() && it != popupLabel }

            // Check if there's exactly one tap step with one key
            val singleTapKey = if (tap.steps.size == 1 && tap.steps[0] is MacroStep.Tap) {
                val tapStep = tap.steps[0] as MacroStep.Tap
                if (tapStep.keys.size == 1) tapStep.keys[0] else null
            } else null

            val otherPopups = if (singleTapKey != null) {
                // Generate popup based on the single key
                when (singleTapKey) {
                    is KeyRef.Fcitx -> {
                        val display = FCITX_SYMBOL_LABELS[singleTapKey.code.lowercase()] ?: singleTapKey.code
                        // Keep AlphabetKey-like alt preview for letters.
                        if (display.length == 1 && display[0].isLetter()) {
                            val upper = display.uppercase()
                            arrayOf(
                                Popup.AltPreview(display, upper),
                                Popup.Keyboard.Preset(
                                    popupLabel,
                                    fallbackLabel = display,
                                    transformCaseWithCaps = false,
                                )
                            )
                        } else {
                            // Symbol/emoji/non-letter keys should still expose popup keyboard like SymbolKey.
                            arrayOf(
                                Popup.Preview(display),
                                Popup.Keyboard.Preset(
                                    popupLabel,
                                    fallbackLabel = display,
                                    transformCaseWithCaps = false,
                                )
                            )
                        }
                    }
                    is KeyRef.Android -> {
                        // Android key codes show as numbers
                        arrayOf(Popup.Preview(singleTapKey.code.toString()))
                    }
                }
            } else {
                // Non-single-tap case: generate popup based on label
                // If label is single letter, generate same popup as AlphabetKey
                if (label.length == 1 && label[0].isLetter()) {
                    val upper = label.uppercase()
                    arrayOf(
                        Popup.AltPreview(label, upper),
                        Popup.Keyboard.Preset(
                            popupLabel,
                            fallbackLabel = popupFallback,
                            transformCaseWithCaps = false,
                        )
                    )
                } else {
                    // Non-letter labels should still expose popup keyboard.
                    arrayOf(
                        Popup.Preview(label),
                        Popup.Keyboard.Preset(
                            popupLabel,
                            fallbackLabel = popupFallback,
                            transformCaseWithCaps = false,
                        )
                    )
                }
            }

            popupList.addAll(otherPopups)

            // Register LongPressKeyboard after previews so its gesture listener runs first on key-up.
            // The longPress macro still appears as the first candidate inside popup keyboard UI.
            if (longPress != null) {
                val displayLabel = longPressLabel?.takeIf { it.isNotBlank() } ?: label
                // Use the visible label for the preset first. The logical character
                // remains a fallback when a custom label has no preset entry.
                popupList.add(
                    Popup.LongPressKeyboard(
                        displayLabel,
                        longPress,
                        popupLabel,
                        popupFallback
                    )
                )
            }
            return popupList.toTypedArray()
        }

        private fun isPopupFormattingCharacter(ch: Char): Boolean = when (ch) {
            '\u200B', '\u200C', '\u200D', '\uFEFF' -> true
            else -> false
        }
    }
}
