/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.picker

/** A null name identifies Recent independently of its translated label. */
internal data class PickerGroupSelection(val groupName: String?) {
    fun indexIn(groups: List<SymbolGroup>, hasRecent: Boolean): Int? {
        if (groupName == null) return 0.takeIf { hasRecent && groups.isNotEmpty() }
        return groups.indices.firstOrNull { index ->
            (!hasRecent || index > 0) && groups[index].name == groupName
        }
    }

    companion object {
        fun capture(groups: List<SymbolGroup>, index: Int, hasRecent: Boolean): PickerGroupSelection? {
            val group = groups.getOrNull(index) ?: return null
            return PickerGroupSelection(if (hasRecent && index == 0) null else group.name)
        }
    }
}
