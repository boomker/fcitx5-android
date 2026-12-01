/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.picker

import org.fxboomk.fcitx5.android.core.FcitxKeyMapping
import org.fxboomk.fcitx5.android.core.FormattedText
import org.fxboomk.fcitx5.android.core.KeyState
import org.fxboomk.fcitx5.android.core.KeySym
import org.fxboomk.fcitx5.android.core.KeyStates
import org.fxboomk.fcitx5.android.input.clipboard.ClipboardSearchInputState
import org.fxboomk.fcitx5.android.input.keyboard.KeyAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EmojiSearchInputActionTest {
    @Test
    fun literalTextIsConsumedAndCharacterKeysReachTheEngine() {
        val state = ClipboardSearchInputState()

        assertFalse(applyEmojiSearchKeyAction(KeyAction.FcitxKeyAction("s"), state))
        assertFalse(applyEmojiSearchKeyAction(
            KeyAction.SymAction(KeySym('s'.code)), state
        ))
        assertFalse(applyEmojiSearchKeyAction(
            KeyAction.SymAction(KeySym(FcitxKeyMapping.FcitxKey_space)), state
        ))
        assertEquals("", state.text)
        assertTrue(applyEmojiSearchKeyAction(KeyAction.CommitAction("smile"), state))

        assertEquals("smile", state.text)
    }

    @Test
    fun composingKeysReachTheEngineWithoutEditingTheQueryOrFinishingSearch() {
        val state = ClipboardSearchInputState().apply {
            commit("笑")
            setPreedit(FormattedText(arrayOf("lian"), intArrayOf(0), 4))
        }
        var returned = false

        for (sym in listOf(
            FcitxKeyMapping.FcitxKey_space,
            FcitxKeyMapping.FcitxKey_BackSpace,
            FcitxKeyMapping.FcitxKey_Delete,
            FcitxKeyMapping.FcitxKey_Left,
            FcitxKeyMapping.FcitxKey_Right,
            FcitxKeyMapping.FcitxKey_Return,
            FcitxKeyMapping.FcitxKey_Escape,
        )) {
            assertFalse(applyEmojiSearchKeyAction(KeyAction.SymAction(KeySym(sym)), state) {
                returned = true
            })
        }
        assertFalse(returned)
        assertEquals("笑lian", state.text)
        assertEquals("lian", state.preeditText)
        assertEquals(4, state.preeditCursor)
    }

    @Test
    fun inputPanelPreeditAlsoKeepsReturnInTheEngine() {
        val state = ClipboardSearchInputState()
        var returned = false

        assertFalse(applyEmojiSearchKeyAction(
            KeyAction.SymAction(KeySym(FcitxKeyMapping.FcitxKey_Return)), state,
            hasPreedit = true
        ) { returned = true })
        assertFalse(returned)
    }

    @Test
    fun editingAndReturnActionsStayInsideSearch() {
        val state = ClipboardSearchInputState().apply { commit("smile") }
        var returned = false

        assertTrue(applyEmojiSearchKeyAction(
            KeyAction.SymAction(KeySym(FcitxKeyMapping.FcitxKey_BackSpace)), state
        ))
        assertEquals("smil", state.text)
        assertTrue(applyEmojiSearchKeyAction(
            KeyAction.SymAction(KeySym(FcitxKeyMapping.FcitxKey_Return)), state
        ) { returned = true })
        assertTrue(returned)
        assertFalse(applyEmojiSearchKeyAction(KeyAction.LayoutSwitchAction(), state))
    }

    @Test
    fun nonTextKeysPassThroughForInputMethodSwitching() {
        val state = ClipboardSearchInputState()

        assertFalse(applyEmojiSearchKeyAction(KeyAction.LangSwitchAction, state))
        assertFalse(applyEmojiSearchKeyAction(
            KeyAction.FcitxKeyAction("Shift_L"), state
        ))
        assertFalse(applyEmojiSearchKeyAction(
            KeyAction.SymAction(KeySym(FcitxKeyMapping.FcitxKey_Up)), state
        ))
        assertFalse(shouldHandleEmojiSearchKeyEvent(
            FcitxKeyMapping.FcitxKey_Up, 0, KeyStates.Virtual
        ))
        assertTrue(shouldHandleEmojiSearchKeyEvent('s'.code, 's'.code, KeyStates.Virtual))
        assertTrue(shouldHandleEmojiSearchKeyEvent(
            'S'.code, 'S'.code, KeyStates(KeyState.Shift)
        ))
        assertFalse(shouldHandleEmojiSearchKeyEvent(
            0x60, 0x60, KeyStates(KeyState.Ctrl)
        ))
        assertEquals("", state.text)
    }

    @Test
    fun emojiSearchMatchesChineseAndEnglishAnnotationsAsWellAsSymbols() {
        val searchTerms = mapOf(
            "🐶" to listOf("狗", "dog", "puppy"),
            "🐱" to listOf("猫", "cat")
        )

        val groups = listOf(SymbolGroup("动物与自然", listOf("🐶", "🐱")))
        fun search(query: String) = searchEmojiCatalog(groups, query, emptyMap(), searchTerms)

        assertEquals(listOf("🐶"), search("狗"))
        assertEquals(listOf("🐶"), search("PUP"))
        assertEquals(listOf("🐶"), search("🐶"))
        assertEquals(listOf("🐶", "🐱"), search("动物与自然"))
        assertEquals(emptyList<String>(), search("bird"))
    }

    @Test
    fun recentEmojiShowsSmileySectionOnlyWhileRecentItemsLeaveRoom() {
        val smileys = SymbolGroup("表情符号", listOf("😀", "😁", "😂"))

        assertEquals(
            listOf(
                EmojiGridItem.Section("最近使用"),
                EmojiGridItem.Symbol("🐶"),
                EmojiGridItem.Section("表情符号"),
                EmojiGridItem.Symbol("😀"),
                EmojiGridItem.Symbol("😁"),
                EmojiGridItem.Symbol("😂")
            ),
            buildEmojiRecentSections(listOf("🐶"), smileys, 4, "最近使用")
        )
        assertEquals(
            listOf(EmojiGridItem.Section("最近使用")) +
                listOf("🐶", "🐱", "🐭", "🐹", "🐰").map(EmojiGridItem::Symbol),
            buildEmojiRecentSections(
                listOf("🐶", "🐱", "🐭", "🐹", "🐰"), smileys, 4, "最近使用"
            )
        )
        assertTrue(
            buildEmojiRecentSections(listOf("🐶", "🐱", "🐭", "🐹"), smileys, 5, "最近使用")
                .contains(EmojiGridItem.Section("表情符号"))
        )
        assertFalse(
            buildEmojiRecentSections(listOf("🐶", "🐱", "🐭", "🐹"), smileys, 4, "最近使用")
                .contains(EmojiGridItem.Section("表情符号"))
        )
        assertEquals(
            listOf(EmojiGridItem.Section("表情符号")) + smileys.symbols.map(EmojiGridItem::Symbol),
            buildEmojiRecentSections(emptyList(), smileys, 4, "最近使用")
        )
        assertEquals(
            16, emojiRecentCellCapacity(spanCount = 8, availableHeightPx = 3 * 44, itemHeightPx = 44, sectionHeaderHeightPx = 32)
        )
        assertEquals(
            24, emojiRecentCellCapacity(spanCount = 8, availableHeightPx = 4 * 44, itemHeightPx = 44, sectionHeaderHeightPx = 32)
        )
        assertEquals(
            32, emojiRecentCellCapacity(spanCount = 8, availableHeightPx = 5 * 44, itemHeightPx = 44, sectionHeaderHeightPx = 32)
        )
        assertFalse(
            buildEmojiRecentSections((1..33).map { "recent-$it" }, smileys, 32, "最近使用")
                .contains(EmojiGridItem.Section("表情符号"))
        )
    }

    @Test
    fun flagCategoryUsesNeutralIconWhileKeepingEmojiAndKaomojiIconsIntact() {
        assertEquals(
            "🏳️",
            emojiSubgroupIcon(SymbolCatalogType.Emoji, false, true, "旗子", "🎌")
        )
        assertEquals(
            "🇺🇸",
            emojiSubgroupIcon(SymbolCatalogType.Emoji, false, false, "国旗", "🇺🇸")
        )
        assertEquals(
            "Smile",
            emojiSubgroupIcon(SymbolCatalogType.Kaomoji, false, false, "Smile", null)
        )
        assertEquals(
            "🕘",
            emojiSubgroupIcon(SymbolCatalogType.Emoji, true, false, "最近使用", "😀")
        )
    }

    @Test
    fun neutralFlagIconOnlyAppliesToGroupsContainingFlagSymbols() {
        assertTrue(isFlagEmojiGroup(listOf("🎌", "🇺🇸", "🇪🇺", "🏴‍☠️")))
        assertFalse(isFlagEmojiGroup(listOf("😀", "😁")))
        assertFalse(isFlagEmojiGroup(emptyList()))
    }

    @Test
    fun multiLineKaomojiCatalogUsesThreeGridColumns() {
        assertEquals(3, emojiGridColumnCount(multiLine = true))
        assertEquals(8, emojiGridColumnCount(multiLine = false))
    }
}
