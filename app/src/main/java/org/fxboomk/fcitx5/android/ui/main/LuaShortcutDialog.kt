/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.ui.main

import android.annotation.SuppressLint
import android.content.Context
import android.text.InputType
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SwitchCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.input.plugin.lua.LuaDateTime
import org.fxboomk.fcitx5.android.input.plugin.lua.LuaPlugin
import org.fxboomk.fcitx5.android.ui.common.DynamicListEntryUi
import org.fxboomk.fcitx5.android.utils.toast
import splitties.views.setPaddingDp
import java.time.ZonedDateTime
import java.time.format.TextStyle
import java.util.Locale

private const val digits = "〇一二三四五六七八九"

private fun Int.chineseNumber(): String {
    if (this < 10) return digits[this].toString()
    val tens = if (this < 20) "" else digits[this / 10].toString()
    val ones = if (this % 10 == 0) "" else digits[this % 10].toString()
    return "${tens}十$ones"
}

private fun Int.padded() = toString().padStart(2, '0')

// Keep every format in the built-in Lua scripts' mask order, even when two outputs coincide.
private fun ZonedDateTime.dateExamples(): List<String> {
    val day = dayOfMonth
    val monthName = month.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
    val suffix = when (day) {
        1, 21, 31 -> "st"
        2, 22 -> "nd"
        3, 23 -> "rd"
        else -> "th"
    }
    val ordinal = day.padded() + suffix
    val chineseYear = year.toString().map { digits[it.digitToInt()] }.joinToString("")
    val date = toLocalDate().toString()
    val dotted = date.replace('-', '.')
    val local = "${year}年${monthValue.padded()}月${day.padded()}日"
    val time = "${hour.padded()}:${minute.padded()}:${second.padded()}"
    return listOf(
        date, "${year}年${monthValue}月${day}日",
        "${chineseYear}年${monthValue.chineseNumber()}月${day.chineseNumber()}日",
        local, date.replace('-', '/'), dotted, "$dotted $time",
        "${monthName.take(3)} $ordinal, $year", "$ordinal $monthName, $year", "$monthName $ordinal, $year",
        "${date}T$time${offset.id}", "$local ${hour.padded()}点${minute.padded()}分${second.padded()}秒",
    )
}

private fun ZonedDateTime.timeExamples(prefix: Boolean): List<String> {
    val label = when {
        !prefix -> ""
        hour == 0 -> "午夜 "
        hour < 6 -> "凌晨 "
        hour < 8 -> "早上 "
        hour < 12 -> "上午 "
        hour == 12 -> "中午 "
        hour < 18 -> "下午 "
        else -> "夜晚 "
    }
    val shortHour = (hour + 11) % 12 + 1
    val amPm = if (hour < 12) "AM" else "PM"
    val h = if (prefix) shortHour else hour
    val hh = if (prefix) "$label$h" else h.padded()
    val mm = minute.padded()
    val ss = second.padded()
    val chineseMinutes = if (minute == 0) "" else "${minute.chineseNumber()}分"
    return listOf(
        "$hh:$mm", "$label${h}时${minute}分", "$label${h.chineseNumber()}时$chineseMinutes",
        "$shortHour:$mm $amPm", "$shortHour:$mm:$ss $amPm", "$hh:$mm:$ss",
        "${hh}点${mm}分", "${hh}点${mm}分${ss}秒", "${hh}时${mm}分${ss}秒",
    )
}

internal fun Context.showLuaShortcutDialog(plugin: LuaPlugin, current: LuaDateTime, save: (LuaDateTime) -> Unit) {
    val defaults = LuaDateTime()
    val content = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPaddingDp(20, 10, 20, 8)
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
    val dialog = AlertDialog.Builder(this)
        .setTitle(getString(plugin.title) + getString(R.string.js_plugin_colon) + getString(R.string.lua_shortcut))
        .setView(ScrollView(this).apply { addView(content) })
        .setPositiveButton(R.string.save, null)
        .setNegativeButton(android.R.string.cancel, null)
        .show()
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val code = input.text.toString()
        val updated = try {
            when (plugin) {
                LuaPlugin.Date -> current.copy(dateCode = code)
                LuaPlugin.Time -> current.copy(timeCode = code)
                LuaPlugin.Timestamp -> current.copy(timestampCode = code)
                LuaPlugin.Symbol -> error("No shortcut for symbols")
            }
        } catch (_: IllegalArgumentException) {
            input.error = getString(R.string.lua_shortcut_invalid)
            input.requestFocus()
            return@setOnClickListener
        }
        save(updated)
        dialog.dismiss()
    }
}

internal fun Context.showLuaFormatDialog(plugin: LuaPlugin, current: LuaDateTime, save: (LuaDateTime) -> Unit) {
    val formats = LuaFormatList(plugin, current)
    val content = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPaddingDp(20, 10, 20, 12)
    }
    val hint = TextView(this).apply { setText(R.string.lua_format_hint) }
    val adapter = LuaFormatAdapter(content, formats)
    if (plugin == LuaPlugin.Time) {
        content.addView(SwitchCompat(this).apply {
            setText(R.string.lua_time_prefix)
            setPaddingDp(0, 8, 0, 12)
            isChecked = current.timePrefix
            setOnCheckedChangeListener { _, checked ->
                adapter.setTimePrefix(checked)
            }
        })
    }
    content.addView(hint)
    val list = RecyclerView(this).apply {
        layoutManager = LinearLayoutManager(context)
        this.adapter = adapter
        itemAnimator = null
        adapter.drag.attachToRecyclerView(this)
    }
    val dialog = AlertDialog.Builder(this)
        .setTitle(getString(plugin.title) + getString(R.string.js_plugin_colon) + getString(R.string.lua_format_preview))
        .setView(list)
        .setNeutralButton(R.string.edit, null)
        .setPositiveButton(R.string.save, null)
        .setNegativeButton(android.R.string.cancel, null)
        .show()
    fun hasSelection(): Boolean {
        if ('1' in formats.mask) return true
        toast(R.string.lua_format_required)
        return false
    }
    val edit = dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
    edit.setOnClickListener {
        if (adapter.editing && !hasSelection()) return@setOnClickListener
        adapter.editing = !adapter.editing
        edit.setText(if (adapter.editing) R.string.done else R.string.edit)
        hint.setText(if (adapter.editing) R.string.lua_format_edit_hint else R.string.lua_format_hint)
        adapter.notifyItemRangeChanged(1, formats.ids.size)
    }
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        if (!hasSelection()) return@setOnClickListener
        save(formats.updated())
        dialog.dismiss()
    }
}

/** Dialog-local draft. Only the display IDs move. Mask bits always refer to the original formats. */
internal class LuaFormatList(private val plugin: LuaPlugin, private val current: LuaDateTime) {
    val ids = when (plugin) {
        LuaPlugin.Date -> current.dateOrder
        LuaPlugin.Time -> current.timeOrder
        else -> error("No formats for $plugin")
    }.toMutableList()
    val mask = when (plugin) {
        LuaPlugin.Date -> current.dateMask
        LuaPlugin.Time -> current.timeMask
        else -> error("No formats for $plugin")
    }.toCharArray()
    var prefix = current.timePrefix

    fun move(from: Int, to: Int) {
        ids.add(to, ids.removeAt(from))
    }

    fun examples(at: ZonedDateTime) = if (plugin == LuaPlugin.Date) at.dateExamples() else at.timeExamples(prefix)

    fun updated(): LuaDateTime = when (plugin) {
        LuaPlugin.Date -> current.copy(
            dateMask = mask.concatToString(), dateOrder = ids.joinToString(""),
        )
        LuaPlugin.Time -> current.copy(
            timeMask = mask.concatToString(), timePrefix = prefix, timeOrder = ids.joinToString(""),
        )
        else -> error("No formats for $plugin")
    }
}

private class LuaFormatAdapter(
    private val header: View,
    private val formats: LuaFormatList,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    private class Row(val ui: DynamicListEntryUi) : RecyclerView.ViewHolder(ui.root)
    private val openedAt = ZonedDateTime.now()
    private var examples = formats.examples(openedAt)
    var editing = false

    fun setTimePrefix(checked: Boolean) {
        formats.prefix = checked
        examples = formats.examples(openedAt)
        notifyItemRangeChanged(1, formats.ids.size)
    }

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
        }
        return row
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        if (holder !is Row) return
        val id = formats.ids[position - 1].digitToInt(16)
        with(holder.ui) {
            nameText.text = examples[id]
            handleImage.isVisible = !editing
            checkBox.isVisible = editing
            val inactive = !editing && formats.mask[id] == '0'
            nameText.alpha = if (inactive) 0.65f else 1f
            nameText.contentDescription = if (inactive) {
                "${nameText.text}, ${nameText.context.getString(R.string.disabled)}"
            } else null
            root.setOnClickListener(if (editing) View.OnClickListener { checkBox.toggle() } else null)
            root.isClickable = editing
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
