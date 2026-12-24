/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
@file:Suppress("NotifyDataSetChanged")
package org.fxboomk.fcitx5.android.input.clipboard

import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.google.android.flexbox.FlexboxLayoutManager
import org.fxboomk.fcitx5.android.data.theme.Theme
import splitties.dimensions.dp

internal fun applyDragSelection(
    selectedIndices: MutableSet<Int>,
    originalSelections: MutableMap<Int, Boolean>,
    selectValue: Boolean,
    previousRange: IntRange?,
    currentRange: IntRange
): Set<Int> {
    // Only visit the ends that moved, even after holding at an edge for many rows.
    fun IntRange.forEachOutside(other: IntRange?, action: (Int) -> Unit) {
        if (other == null) return forEach(action)
        for (index in first until minOf(other.first, last + 1)) action(index)
        for (index in maxOf(first, other.last + 1)..last) action(index)
    }

    val changedIndices = linkedSetOf<Int>()
    fun setSelection(index: Int, selected: Boolean) {
        val changed = if (selected) {
            selectedIndices.add(index)
        } else {
            selectedIndices.remove(index)
        }
        if (changed) changedIndices += index
    }

    previousRange?.forEachOutside(currentRange) { index ->
        setSelection(index, originalSelections[index] ?: (index in selectedIndices))
    }
    currentRange.forEachOutside(previousRange) { index ->
        originalSelections.putIfAbsent(index, index in selectedIndices)
        setSelection(index, selectValue)
    }
    return changedIndices
}

class TokenizedClipboardAdapter(
    private val theme: Theme,
    private val onSelectionChanged: (selectedCount: Int, totalCount: Int) -> Unit
) : RecyclerView.Adapter<TokenizedClipboardAdapter.ViewHolder>() {

    companion object {
        private const val EDGE_HOLD_MS = 350L
        private const val ROW_INTERVAL_MS = 240L
        private const val PAYLOAD_SELECTION = "payload_selection"
    }

    class ViewHolder(val tokenUi: TokenizedClipboardTokenUi) : RecyclerView.ViewHolder(tokenUi.root)

    private var tokens: List<ClipboardToken> = emptyList()
    private val selectedIndices = linkedSetOf<Int>()
    private var dragSelecting = false
    private var dragSelectValue = false
    private var lastDragIndex = RecyclerView.NO_POSITION
    private var dragStartIndex = RecyclerView.NO_POSITION
    private var dragActivePointerId = MotionEvent.INVALID_POINTER_ID
    private var pendingDragIndex = RecyclerView.NO_POSITION
    private var pendingDragX = 0f
    private var pendingDragY = 0f
    private var edgeList: RecyclerView? = null
    private var edgeDirection = 0
    private var dragX = 0f
    private var dragY = 0f
    private val originalDragSelections = mutableMapOf<Int, Boolean>()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        return ViewHolder(TokenizedClipboardTokenUi(parent.context, theme)).apply {
            itemView.layoutParams = FlexboxLayoutManager.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                val margin = parent.context.dp(3)
                setMargins(margin, margin, margin, margin)
            }
        }
    }

    override fun getItemCount(): Int = tokens.size

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        bindItem(holder, position)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.contains(PAYLOAD_SELECTION)) {
            holder.tokenUi.setSelected(position in selectedIndices)
            return
        }
        super.onBindViewHolder(holder, position, payloads)
    }

    private fun bindItem(holder: ViewHolder, position: Int) {
        val token = tokens[position]
        holder.tokenUi.setText(token.text)
        holder.tokenUi.setSelected(position in selectedIndices)
        holder.itemView.setOnClickListener {
            if (dragSelecting) return@setOnClickListener
            toggleSelection(position)
        }
    }

    fun submitTokens(newTokens: List<ClipboardToken>) {
        endDragSelection()
        tokens = newTokens
        selectedIndices.clear()
        notifyDataSetChanged()
        dispatchSelectionChanged()
    }

    fun toggleSelectAll() {
        if (tokens.isEmpty()) return
        if (selectedIndices.size == tokens.size) {
            selectedIndices.clear()
        } else {
            selectedIndices.clear()
            selectedIndices.addAll(tokens.indices)
        }
        notifyDataSetChanged()
        dispatchSelectionChanged()
    }

    fun clearSelection() {
        if (selectedIndices.isEmpty()) return
        selectedIndices.clear()
        notifyDataSetChanged()
        dispatchSelectionChanged()
    }

    fun invertSelection() {
        if (tokens.isEmpty()) return
        val previous = selectedIndices.toSet()
        selectedIndices.clear()
        tokens.indices.forEach { index ->
            if (index !in previous) {
                selectedIndices.add(index)
            }
        }
        notifyDataSetChanged()
        dispatchSelectionChanged()
    }

    fun selectedTokens(): List<ClipboardToken> =
        selectedIndices.sorted().map { tokens[it] }

    private fun toggleSelection(index: Int) {
        if (index !in tokens.indices) return
        if (!selectedIndices.add(index)) {
            selectedIndices.remove(index)
        }
        notifySelectionChanged(index)
        dispatchSelectionChanged()
    }

    fun beginDragSelection(index: Int) {
        if (index !in tokens.indices) return
        dragSelecting = true
        dragSelectValue = index !in selectedIndices
        dragStartIndex = index
        lastDragIndex = RecyclerView.NO_POSITION
        originalDragSelections.clear()
        updateDragSelection(index)
    }

    fun updateDragSelection(index: Int) {
        if (!dragSelecting || index !in tokens.indices || index == lastDragIndex) return
        val previousRange = lastDragIndex
            .takeIf { it != RecyclerView.NO_POSITION }
            ?.let { minOf(dragStartIndex, it)..maxOf(dragStartIndex, it) }
        val currentRange = minOf(dragStartIndex, index)..maxOf(dragStartIndex, index)
        lastDragIndex = index
        val changedIndices = applyDragSelection(
            selectedIndices,
            originalDragSelections,
            dragSelectValue,
            previousRange,
            currentRange
        )
        if (changedIndices.isNotEmpty()) {
            val affectedFrom = changedIndices.min()
            val affectedTo = changedIndices.max()
            notifyItemRangeChanged(affectedFrom, affectedTo - affectedFrom + 1, PAYLOAD_SELECTION)
            dispatchSelectionChanged()
        }
    }

    fun endDragSelection() {
        stopEdgeScroll()
        pendingDragIndex = RecyclerView.NO_POSITION
        dragSelecting = false
        lastDragIndex = RecyclerView.NO_POSITION
        dragStartIndex = RecyclerView.NO_POSITION
        dragActivePointerId = MotionEvent.INVALID_POINTER_ID
        originalDragSelections.clear()
    }

    private fun dispatchSelectionChanged() {
        onSelectionChanged(selectedIndices.size, tokens.size)
    }

    fun handleRecyclerTouch(event: MotionEvent, rv: RecyclerView): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                endDragSelection()
                dragActivePointerId = event.getPointerId(0)
                val index = rv.getChildAdapterPosition(rv.findChildViewUnder(event.x, event.y) ?: return false)
                if (index == RecyclerView.NO_POSITION) return false
                pendingDragIndex = index
                pendingDragX = event.x
                pendingDragY = event.y
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                val pointerIndex = event.findPointerIndex(dragActivePointerId)
                if (pointerIndex < 0) return finishTouch()
                val x = event.getX(pointerIndex)
                val y = event.getY(pointerIndex)
                if (!dragSelecting) {
                    if (pendingDragIndex == RecyclerView.NO_POSITION) return false
                    val touchSlop = ViewConfiguration.get(rv.context).scaledTouchSlop
                    val dx = x - pendingDragX
                    val dy = y - pendingDragY
                    if (dx * dx + dy * dy < touchSlop * touchSlop) return false
                    beginDragSelection(pendingDragIndex)
                }
                dragX = x
                dragY = y
                updateDragTarget(rv)
                val edge = minOf(rv.dp(32), rv.height / 3)
                val direction = when {
                    y >= rv.height - edge -> 1
                    y <= edge -> -1
                    else -> 0
                }
                if (direction != edgeDirection) {
                    stopEdgeScroll()
                    if (direction != 0) {
                        edgeDirection = direction
                        edgeList = rv
                        rv.postDelayed(scrollOneRow, EDGE_HOLD_MS)
                    }
                }
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (event.getPointerId(event.actionIndex) == dragActivePointerId) return finishTouch()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> return finishTouch()
        }
        return false
    }

    private fun finishTouch(): Boolean {
        val consumed = dragSelecting
        endDragSelection()
        return consumed
    }

    private fun stopEdgeScroll() {
        edgeList?.removeCallbacks(scrollOneRow)
        edgeList = null
        edgeDirection = 0
    }

    private val scrollOneRow = object : Runnable {
        override fun run() {
            val rv = edgeList ?: return
            if (!rv.isShown || rv.childCount == 0) return stopEdgeScroll()
            val first = rv.getChildAt(0)
            val position = rv.getChildAdapterPosition(first)
            val top = first.top
            val params = first.layoutParams as ViewGroup.MarginLayoutParams
            val rowHeight = first.height + params.topMargin + params.bottomMargin
            rv.scrollBy(0, edgeDirection * rowHeight)
            // Flexbox estimates its scroll range. Stop when the actual layout stops moving.
            val after = rv.getChildAt(0) ?: return stopEdgeScroll()
            if (rv.getChildAdapterPosition(after) == position && after.top == top) {
                return stopEdgeScroll()
            }
            updateDragTarget(rv)
            rv.postDelayed(this, ROW_INTERVAL_MS)
        }
    }

    // A finger can rest in a gap, past a short line, or just outside the viewport.
    // Pick the closest visible row first, then the closest word in that row.
    private fun updateDragTarget(rv: RecyclerView) {
        var closest: View? = null
        var bestY = Float.MAX_VALUE
        var bestX = Float.MAX_VALUE
        for (i in 0 until rv.childCount) {
            val child = rv.getChildAt(i)
            if (child.bottom <= 0 || child.top >= rv.height) continue
            val dy = maxOf(child.top - dragY, dragY - child.bottom, 0f)
            val dx = maxOf(child.left - dragX, dragX - child.right, 0f)
            if (dy < bestY || (dy == bestY && dx < bestX)) {
                closest = child
                bestY = dy
                bestX = dx
            }
        }
        closest?.let { updateDragSelection(rv.getChildAdapterPosition(it)) }
    }

    private fun notifySelectionChanged(index: Int) {
        notifyItemChanged(index, PAYLOAD_SELECTION)
    }
}
