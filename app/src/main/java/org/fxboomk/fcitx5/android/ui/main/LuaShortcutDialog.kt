/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.ui.main

import android.annotation.SuppressLint
import android.content.Context
import android.text.InputType
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.input.plugin.lua.LuaDateTime
import org.fxboomk.fcitx5.android.input.plugin.lua.LuaPlugin
import org.fxboomk.fcitx5.android.ui.common.DynamicListEntryUi
import org.fxboomk.fcitx5.android.utils.toast

// Literal output samples, in wire order. Use single-digit fields to expose padding.
private val dateExamples = listOf(
    "2026-02-05", "2026年2月5日", "二〇二六年二月五日", "2026年02月05日",
    "2026/02/05", "2026.02.05", "2026.02.05 09:05:06", "Feb 05th, 2026",
    "05th February, 2026", "February 05th, 2026", "2026-02-05T09:05:06+08:00",
    "2026年02月05日 09点05分06秒",
)
private val timeExamples = listOf(
    "09:05", "9时5分", "九时五分", "9:05 AM", "9:05:06 AM", "09:05:06",
    "09点05分", "09点05分06秒", "09时05分06秒",
)

internal fun Context.showLuaShortcutDialog(plugin: LuaPlugin, current: LuaDateTime, save: (LuaDateTime) -> Unit) {
    val defaults = LuaDateTime()
    val content = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val padding = (20 * resources.displayMetrics.density).toInt()
        setPadding(padding, padding / 2, padding, 0)
    }
    val input = EditText(this).apply {
        setHint(R.string.lua_shortcut)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        setSingleLine(true)
        setText(current.shortcut(plugin))
    }
    content.addView(TextView(this).apply { setText(R.string.lua_shortcut_hint) })
    content.addView(input)
    content.addView(LinearLayout(this).apply {
        addView(Button(context).apply {
            setText(R.string.clear)
            setOnClickListener { input.setText("") }
        })
        addView(Button(context).apply {
            setText(R.string.reset)
            setOnClickListener { input.setText(defaults.shortcut(plugin)) }
        })
    })
    val formats = LuaFormatList(plugin, current)
    val prefix = if (plugin == LuaPlugin.Time) CheckBox(this).apply {
        setText(R.string.lua_time_prefix)
        isChecked = current.timePrefix
        content.addView(this)
    } else null
    val adapter = LuaFormatAdapter(content, formats)
    val list = RecyclerView(this).apply {
        layoutManager = LinearLayoutManager(context)
        this.adapter = adapter
        adapter.drag.attachToRecyclerView(this)
    }
    prefix?.setOnCheckedChangeListener { _, checked ->
        formats.prefix = checked
        adapter.notifyItemRangeChanged(1, formats.ids.size)
    }
    val dialog = AlertDialog.Builder(this)
        .setTitle(getString(plugin.title) + getString(R.string.js_plugin_colon) + getString(R.string.lua_shortcut))
        .setView(list)
        .setPositiveButton(R.string.save, null)
        .setNegativeButton(android.R.string.cancel, null)
        .show()
    // AlertDialog checks for editors before RecyclerView attaches its header.
    dialog.window?.clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        if (formats.ids.isNotEmpty() && '1' !in formats.mask) {
            toast(R.string.lua_format_required)
            return@setOnClickListener
        }
        val updated = try {
            formats.updated(input.text.toString())
        } catch (_: IllegalArgumentException) {
            input.error = getString(R.string.lua_shortcut_invalid)
            list.scrollToPosition(0)
            input.requestFocus()
            return@setOnClickListener
        }
        save(updated)
        dialog.dismiss()
    }
}

/** Dialog-local draft. Only the display IDs move. Mask bits always refer to the original formats. */
internal class LuaFormatList(private val plugin: LuaPlugin, private val current: LuaDateTime) {
    val ids = when (plugin) {
        LuaPlugin.Date -> current.dateOrder
        LuaPlugin.Time -> current.timeOrder
        else -> ""
    }.toMutableList()
    val mask = when (plugin) {
        LuaPlugin.Date -> current.dateMask
        LuaPlugin.Time -> current.timeMask
        else -> ""
    }.toCharArray()
    var prefix = current.timePrefix

    fun move(from: Int, to: Int) {
        ids.add(to, ids.removeAt(from))
    }

    fun example(id: Int): String {
        if (plugin == LuaPlugin.Date) return dateExamples[id]
        val sample = timeExamples[id]
        return if (prefix && id !in 3..4) "上午 " + sample.removePrefix("0") else sample
    }

    fun updated(code: String): LuaDateTime = when (plugin) {
        LuaPlugin.Date -> current.copy(
            dateCode = code, dateMask = mask.concatToString(), dateOrder = ids.joinToString(""),
        )
        LuaPlugin.Time -> current.copy(
            timeCode = code, timeMask = mask.concatToString(), timePrefix = prefix, timeOrder = ids.joinToString(""),
        )
        LuaPlugin.Timestamp -> current.copy(timestampCode = code)
        LuaPlugin.Symbol -> error("No shortcut for symbols")
    }
}

private class LuaFormatAdapter(
    private val header: View,
    private val formats: LuaFormatList,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    private class Row(val ui: DynamicListEntryUi) : RecyclerView.ViewHolder(ui.root)

    override fun getItemCount() = formats.ids.size + 1
    override fun getItemViewType(position: Int) = if (position == 0) 0 else 1

    @SuppressLint("ClickableViewAccessibility") // Handle starts a drag only. The row and checkbox handle clicks.
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        if (viewType == 0) return object : RecyclerView.ViewHolder(header) {}
        val row = Row(DynamicListEntryUi(parent.context))
        with(row.ui) {
            multiselectCheckBox.visibility = View.GONE
            editButton.visibility = View.GONE
            settingsButton.visibility = View.GONE
            handleImage.contentDescription = parent.context.getString(R.string.clipboard_phrase_drag)
            handleImage.setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) drag.startDrag(row)
                true
            }
            root.setOnClickListener { checkBox.toggle() }
        }
        return row
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        if (holder !is Row) return
        val id = formats.ids[position - 1].digitToInt(16)
        with(holder.ui) {
            nameText.text = formats.example(id)
            checkBox.contentDescription = nameText.text
            checkBox.setOnCheckedChangeListener(null)
            checkBox.isChecked = formats.mask[id] == '1'
            checkBox.setOnCheckedChangeListener { _, checked -> formats.mask[id] = if (checked) '1' else '0' }
        }
    }

    val drag = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
        override fun isLongPressDragEnabled() = false
        override fun canDropOver(
            recyclerView: RecyclerView, current: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder,
        ) = target is Row

        override fun onMove(
            recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder,
        ): Boolean {
            val from = viewHolder.bindingAdapterPosition
            val to = target.bindingAdapterPosition
            if (from <= 0 || to <= 0) return false
            formats.move(from - 1, to - 1)
            notifyItemMoved(from, to)
            return true
        }

        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit
    })
}
