/* SPDX-License-Identifier: LGPL-2.1-or-later */
@file:Suppress("SetTextI18n")
package org.fxboomk.fcitx5.android.ui.main.settings.rime

import android.content.Context
import android.graphics.Typeface
import android.text.InputFilter
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.widget.AppCompatButton
import androidx.appcompat.widget.AppCompatCheckBox
import androidx.appcompat.widget.AppCompatEditText
import androidx.appcompat.widget.SwitchCompat
import androidx.core.widget.doAfterTextChanged
import com.google.android.flexbox.AlignItems
import com.google.android.flexbox.FlexWrap
import com.google.android.flexbox.FlexboxLayout
import com.google.android.flexbox.JustifyContent
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.input.config.rimeupdate.RimeSchemeTask
import splitties.dimensions.dp
import splitties.resources.styledColor

private fun actions(context: Context) = FlexboxLayout(context).apply {
    flexWrap = FlexWrap.WRAP
    justifyContent = JustifyContent.FLEX_END
}

private fun button(
    context: Context,
    title: Int,
    style: Int = androidx.appcompat.R.attr.buttonBarPositiveButtonStyle,
    click: () -> Unit
) = AppCompatButton(context, null, style).apply {
    setText(title)
    isAllCaps = false
    minHeight = dp(48)
    setOnClickListener { click() }
}

internal class OperationStatusView(context: Context) : LinearLayout(context) {
    enum class State { IDLE, WORKING, SUCCESS, ERROR }

    private val heading = TextView(context).apply {
        textSize = 16f
        typeface = Typeface.DEFAULT_BOLD
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val detail = TextView(context).apply {
        textSize = 14f
        setTextColor(context.styledColor(android.R.attr.textColorSecondary))
        setTextIsSelectable(true)
    }
    private val progress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal)

    init {
        orientation = VERTICAL
        addView(heading)
        addView(detail, LayoutParams(-1, -2).apply { topMargin = dp(4) })
        addView(progress, LayoutParams(-1, -2).apply { topMargin = dp(8) })
    }

    fun show(title: String, message: String = "", state: State = State.IDLE, percent: Int? = null) {
        heading.text = title
        val color = if (state == State.ERROR) androidx.appcompat.R.attr.colorError else android.R.attr.textColorPrimary
        heading.setTextColor(context.styledColor(color))
        detail.text = message
        detail.visibility = if (message.isEmpty()) GONE else VISIBLE
        progress.visibility = if (state == State.WORKING) VISIBLE else GONE
        progress.isIndeterminate = percent == null
        if (percent != null) progress.progress = percent
    }
}

internal class RimeSchemeUpdateForm(context: Context) : LinearLayout(context) {
    private val content = column().apply { setPadding(dp(16), dp(12), dp(16), dp(16)) }
    val scroll = ScrollView(context).apply { isFillViewport = true; addView(content) }
    val profile = text(context.getString(R.string.scheme_update_preparing), true)
    val target = text("").apply { setTextIsSelectable(true); visibility = GONE }
    val pathToggle = button(context, R.string.scheme_update_show_path) { showPath(target.visibility != VISIBLE) }
    val status = OperationStatusView(context)
    val add = button(context, R.string.scheme_update_add) { onAdd() }
    val execute = button(context, R.string.scheme_update_run_selected, androidx.appcompat.R.attr.buttonStyle) {
        onExecute()
    }
    val delete = button(context, R.string.scheme_update_delete_selected, androidx.appcompat.R.attr.borderlessButtonStyle) {
        onDelete()
    }
    val cancel = button(context, android.R.string.cancel) { onCancel() }
    val retry = button(context, R.string.scheme_update_retry) { onRetry() }
    private val tasks = column()
    private val empty = text(context.getString(R.string.scheme_update_empty))
    private val footerParams = LayoutParams(-1, -2)
    private val footer = column().apply { setPadding(dp(16), 0, dp(16), dp(8)) }
    private val editors = mutableListOf<View>()
    private val runners = mutableListOf<View>()
    private var selectedCount = 0
    private var busy = false
    private var allowed = false
    private var compact = false
    var onAdd: () -> Unit = {}
    var onExecute: () -> Unit = {}
    var onDelete: () -> Unit = {}
    var onCancel: () -> Unit = {}
    var onRetry: () -> Unit = {}
    var onEdit: (RimeSchemeTask) -> Unit = {}
    var onRunOne: (RimeSchemeTask) -> Unit = {}
    var onSelect: (RimeSchemeTask, Boolean) -> Unit = { _, _ -> }

    init {
        orientation = VERTICAL
        addView(scroll, LayoutParams(-1, 0, 1f))
        addView(footer, footerParams)
        content.addView(FlexboxLayout(context).apply {
            flexWrap = FlexWrap.WRAP
            alignItems = AlignItems.CENTER
            justifyContent = JustifyContent.SPACE_BETWEEN
            addView(column().apply {
                addView(text(context.getString(R.string.scheme_update_current)).apply {
                    setTextColor(context.styledColor(android.R.attr.colorAccent))
                })
                addView(profile, gap())
            })
            addView(pathToggle)
        }, LayoutParams(-1, -2))
        content.addView(target, gap())
        content.addView(text(context.getString(R.string.scheme_update_hint)), gap())
        content.addView(divider(), LayoutParams(-1, dp(1)).apply { topMargin = dp(16) })
        content.addView(actions(context).apply { addView(delete); addView(add) }, gap())
        content.addView(empty, gap())
        content.addView(tasks, LayoutParams(-1, -2))
        footer.addView(divider(), LayoutParams(-1, dp(1)))
        footer.addView(status, LayoutParams(-1, -2).apply { topMargin = dp(12) })
        footer.addView(actions(context).apply { addView(cancel); addView(retry); addView(execute) }, gap())
        setControls(false, false, true)
    }

    fun showPath(expanded: Boolean) {
        target.visibility = if (expanded) VISIBLE else GONE
        pathToggle.setText(if (expanded) R.string.scheme_update_hide_path else R.string.scheme_update_show_path)
    }

    fun showTasks(items: List<RimeSchemeTask>) {
        val offset = scroll.scrollY
        tasks.removeAllViews(); editors.clear(); runners.clear()
        selectedCount = items.count { it.selected }
        empty.visibility = if (items.isEmpty()) VISIBLE else GONE
        delete.visibility = if (items.isEmpty()) GONE else VISIBLE
        execute.text = context.getString(R.string.scheme_update_run_count, selectedCount)
        items.forEachIndexed { index, task ->
            if (index > 0) tasks.addView(divider(), LayoutParams(-1, dp(1)))
            tasks.addView(column().apply {
                val selection = AppCompatCheckBox(context).apply {
                    text = task.name; textSize = 16f; typeface = Typeface.DEFAULT_BOLD
                    minHeight = dp(48); isChecked = task.selected
                    setOnCheckedChangeListener { _, checked -> onSelect(task, checked) }
                }
                editors += selection
                addView(selection, LayoutParams(-1, -2))
                addView(text(task.fileName + " · " + context.getString(if (task.unpack) R.string.scheme_update_unpack else R.string.scheme_update_raw)), gap())
                addView(text(task.destinations.joinToString() { it.ifEmpty { context.getString(R.string.scheme_update_root) } }), gap())
                val edit = button(context, R.string.scheme_update_edit, androidx.appcompat.R.attr.borderlessButtonStyle) { onEdit(task) }
                val run = button(context, R.string.scheme_update_run_one) { onRunOne(task) }
                editors += edit; runners += run
                addView(actions(context).apply { addView(edit); addView(run) }, gap())
            }, gap())
        }
        updateControls()
        scroll.post { scroll.scrollTo(0, offset) }
    }

    fun setControls(value: Boolean, canStart: Boolean, canCancel: Boolean) {
        busy = value; allowed = canStart
        cancel.visibility = if (value) VISIBLE else GONE
        cancel.isEnabled = value && canCancel
        retry.visibility = if (!value && !canStart) VISIBLE else GONE
        retry.isEnabled = !value
        updateControls()
    }
    private fun updateControls() {
        add.isEnabled = !busy
        delete.isEnabled = !busy && selectedCount > 0
        execute.isEnabled = !busy && allowed && selectedCount > 0
        editors.forEach { it.isEnabled = !busy }
        runners.forEach { it.isEnabled = !busy && allowed }
    }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        footer.measure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        val short = MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.UNSPECIFIED &&
            MeasureSpec.getSize(heightMeasureSpec) < maxOf(dp(420), footer.measuredHeight + dp(160))
        if (short != compact) {
            compact = short
            (footer.parent as ViewGroup).removeView(footer)
            // The scrolling column already supplies the horizontal margins.
            val side = if (short) 0 else dp(16)
            footer.setPadding(side, if (short) dp(12) else 0, side, dp(8))
            if (short) content.addView(footer, footerParams) else addView(footer, footerParams)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
    private fun column() = LinearLayout(context).apply { orientation = VERTICAL }
    private fun divider() = View(context).apply {
        setBackgroundColor(context.styledColor(android.R.attr.colorControlNormal))
        alpha = 0.24f
    }
    private fun text(value: String, title: Boolean = false) = TextView(context).apply {
        text = value; textSize = if (title) 16f else 14f
        if (title) typeface = Typeface.DEFAULT_BOLD
        setTextColor(context.styledColor(if (title) android.R.attr.textColorPrimary else android.R.attr.textColorSecondary))
    }
    private fun gap() = LayoutParams(-1, -2).apply { topMargin = dp(8) }
}

/** The Activity persists this draft across rotation and the system document picker. */
internal class RimeSchemeTaskEditor @JvmOverloads constructor(
    context: Context,
    private val initial: RimeSchemeTask = RimeSchemeTask(),
    browse: () -> Unit = {}
) : LinearLayout(context) {
    val taskId: String get() = initial.id
    private var automaticName = RimeSchemeTask.suggestedFileName(initial.source)
    private fun input(title: Int, value: String, max: Int, lines: Int = 1): AppCompatEditText {
        val inputId = View.generateViewId()
        addView(TextView(context).apply {
            setText(title)
            labelFor = inputId
        }, LayoutParams(-1, -2))
        val field = AppCompatEditText(context).apply {
            id = inputId
            setText(value)
            filters = arrayOf(InputFilter.LengthFilter(max))
            minLines = lines; maxLines = maxOf(lines, 8)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                if (lines > 1) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0
        }
        addView(field, LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        return field
    }
    val name: AppCompatEditText
    val source: AppCompatEditText
    val fileName: AppCompatEditText
    val unpack: SwitchCompat
    val strip: SwitchCompat
    val destinations: AppCompatEditText
    val excludes: AppCompatEditText
    val error = TextView(context).apply {
        setTextColor(context.styledColor(androidx.appcompat.R.attr.colorError))
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    init {
        orientation = VERTICAL; setPadding(dp(20), dp(12), dp(20), dp(16))
        name = input(R.string.scheme_update_name, initial.name, 120)
        source = input(R.string.scheme_update_source, initial.source, 8192, 2)
        addView(button(context, R.string.scheme_update_browse, click = browse), LayoutParams(-1, -2))
        fileName = input(R.string.scheme_update_filename, initial.fileName, 240)
        source.doAfterTextChanged {
            val next = RimeSchemeTask.suggestedFileName(it.toString().trim())
            if (fileName.text.isNullOrBlank() || fileName.text.toString() == automaticName) fileName.setText(next)
            automaticName = next
        }
        unpack = SwitchCompat(context).apply {
            showText = false
            setText(R.string.scheme_update_unpack)
            isChecked = initial.unpack
            minHeight = dp(48)
        }
        strip = SwitchCompat(context).apply {
            showText = false
            setText(R.string.scheme_update_strip)
            isChecked = initial.stripRoot
            minHeight = dp(48)
            isEnabled = initial.unpack
        }
        unpack.setOnCheckedChangeListener { _, checked -> strip.isEnabled = checked }
        addView(unpack, LayoutParams(-1, -2)); addView(strip, LayoutParams(-1, -2))
        addView(TextView(context).apply { setText(R.string.scheme_update_formats); textSize = 12f }, LayoutParams(-1, -2))
        destinations = input(R.string.scheme_update_destinations, initial.destinations.joinToString("\n") { it.ifEmpty { "." } }, 4096, 2)
        excludes = input(R.string.scheme_update_excludes, initial.excludes, 16384, 4)
        addView(TextView(context).apply { setText(R.string.scheme_update_exclude_hint); textSize = 12f }, LayoutParams(-1, -2))
        addView(error, LayoutParams(-1, -2))
    }
    fun selectedFile(uri: String, displayName: String) {
        source.setText(uri)
        fileName.setText(displayName)
        automaticName = displayName
    }
    fun showError(message: String?) {
        error.text = message
        post { (parent as? ScrollView)?.smoothScrollTo(0, error.top) }
    }
    fun draft() = initial.copy(name = name.text.toString().trim(), source = source.text.toString().trim(),
        fileName = fileName.text.toString().trim(), unpack = unpack.isChecked, stripRoot = strip.isChecked,
        destinations = destinations.text.toString().lines().map(String::trim).filter(String::isNotEmpty)
            .map { when (it) {
                "." -> ""
                "/" -> it
                else -> it.removeSuffix("/")
            } }.ifEmpty { listOf("") },
        excludes = excludes.text.toString()
    )
}
