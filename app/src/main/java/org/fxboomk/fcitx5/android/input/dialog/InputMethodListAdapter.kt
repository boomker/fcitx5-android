/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.dialog

import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView

class InputMethodListAdapter(
    val entries: List<InputMethodData>,
    private var enabledIndex: Int,
    private val activeSchemaIndex: Int = -1,
    private val onEntryClick: (InputMethodData) -> Unit
) : RecyclerView.Adapter<InputMethodListAdapter.Holder>() {

    inner class Holder(val ui: InputMethodEntryUi) : RecyclerView.ViewHolder(ui.root)

    override fun getItemCount() = entries.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        Holder(InputMethodEntryUi(parent.context))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val ime = entries[position]
        val isChild = ime.isGroupChild
        val nextIsChild = entries.getOrNull(position + 1)?.isGroupChild == true
        val isGroupTitle = !isChild && (nextIsChild || ime.isGroupHeader || !ime.showRadioIndicator)
        // An active Rime schema is the selected choice, not a second selection
        // alongside its engine row.
        val selected = !ime.isGroupHeader && if (ime.rimeSchemaActionId != null) {
            position == activeSchemaIndex
        } else {
            position == enabledIndex && activeSchemaIndex < 0
        }
        holder.ui.setHierarchy(
            isChild = isChild,
            isParent = isGroupTitle,
            isGroupHeader = ime.isGroupHeader,
            showRadioIndicator = ime.showRadioIndicator
        )
        holder.ui.setSchemaSelected(selected)
        holder.ui.root.apply {
            holder.ui.setActivated(selected)
            holder.ui.title.text = ime.nameRes?.let { context.getString(it) } ?: ime.name
            holder.ui.subtitle.text = ime.secondaryName
            holder.ui.subtitle.visibility = if (ime.secondaryName == null) View.GONE else View.VISIBLE
            val lp = layoutParams as? ViewGroup.MarginLayoutParams
            lp?.let {
                it.topMargin = if (ime.secondaryName == null) 0 else it.topMargin
                it.bottomMargin = if (ime.secondaryName == null) 0 else it.bottomMargin
                layoutParams = it
            }
            setOnClickListener(if (ime.isGroupHeader) null else View.OnClickListener { onEntryClick(ime) })
            isClickable = !ime.isGroupHeader
            isFocusable = !ime.isGroupHeader
        }
    }

    fun setEnabled(position: Int) {
        if (position == enabledIndex) return
        notifyItemChanged(enabledIndex)
        enabledIndex = position
        notifyItemChanged(position)
    }
}
