/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.picker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PickerGroupSelectionTest {
    private val punctuation = SymbolGroup("Punctuation", listOf("!"))
    private val mathematics = SymbolGroup("Mathematics", listOf("√"))
    private val recent = SymbolGroup("Recent", listOf("@"))

    @Test
    fun selectedGroupFollowsRecentInsertion() {
        val selection = requireNotNull(PickerGroupSelection.capture(
            listOf(punctuation, mathematics), 1, hasRecent = false
        ))
        assertEquals(2, selection.indexIn(listOf(recent, punctuation, mathematics), hasRecent = true))
    }

    @Test
    fun selectedGroupFollowsRecentRemoval() {
        val selection = requireNotNull(PickerGroupSelection.capture(
            listOf(recent, punctuation, mathematics), 2, hasRecent = true
        ))
        assertEquals(1, selection.indexIn(listOf(punctuation, mathematics), hasRecent = false))
    }

    @Test
    fun selectedGroupFollowsCatalogReordering() {
        val selection = requireNotNull(PickerGroupSelection.capture(
            listOf(punctuation, mathematics), 1, hasRecent = false
        ))
        assertEquals(0, selection.indexIn(listOf(mathematics, punctuation), hasRecent = false))
    }

    @Test
    fun recentSelectionDoesNotDependOnTranslatedLabel() {
        val selection = requireNotNull(PickerGroupSelection.capture(listOf(recent), 0, hasRecent = true))
        assertNull(selection.groupName)
        assertEquals(0, selection.indexIn(listOf(SymbolGroup("最近使用", emptyList())), hasRecent = true))
        assertNull(selection.indexIn(listOf(punctuation), hasRecent = false))
    }

    @Test
    fun catalogGroupWithRecentLabelIsDistinctFromRecent() {
        val sameNameGroup = SymbolGroup(recent.name, listOf("#"))
        val selection = requireNotNull(PickerGroupSelection.capture(
            listOf(recent, sameNameGroup), 1, hasRecent = true
        ))
        assertEquals(1, selection.indexIn(listOf(recent, sameNameGroup), hasRecent = true))
        assertNull(selection.indexIn(listOf(recent, mathematics), hasRecent = true))
    }

    @Test
    fun missingSelectedGroupDoesNotSelectAnUnrelatedGroup() {
        val selection = PickerGroupSelection(mathematics.name)
        assertNull(selection.indexIn(listOf(punctuation), hasRecent = false))
        assertNull(selection.indexIn(emptyList(), hasRecent = true))
        assertNull(PickerGroupSelection(null).indexIn(emptyList(), hasRecent = true))
    }

    @Test
    fun emptyOrInvalidSelectionIsNotSaved() {
        assertNull(PickerGroupSelection.capture(emptyList(), 0, hasRecent = false))
        assertNull(PickerGroupSelection.capture(listOf(punctuation), -1, hasRecent = false))
        assertNull(PickerGroupSelection.capture(listOf(punctuation), 1, hasRecent = false))
    }
}
