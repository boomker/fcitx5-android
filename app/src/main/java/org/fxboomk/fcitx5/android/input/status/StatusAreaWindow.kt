/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.status

import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.PopupMenu
import android.widget.Toast
import androidx.core.text.buildSpannedString
import androidx.core.text.color
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.core.Action
import org.fxboomk.fcitx5.android.core.InputMethodEntry
import org.fxboomk.fcitx5.android.core.SubtypeManager
import org.fxboomk.fcitx5.android.daemon.FcitxConnection
import org.fxboomk.fcitx5.android.daemon.launchOnReady
import org.fxboomk.fcitx5.android.data.prefs.AppPrefs
import org.fxboomk.fcitx5.android.data.theme.ThemeManager
import org.fxboomk.fcitx5.android.input.FcitxInputMethodService
import org.fxboomk.fcitx5.android.input.bar.ui.ToolButton
import org.fxboomk.fcitx5.android.input.broadcast.InputBroadcastReceiver
import org.fxboomk.fcitx5.android.input.action.ButtonAction
import org.fxboomk.fcitx5.android.input.config.ButtonsLayoutConfig
import org.fxboomk.fcitx5.android.input.config.ButtonIconSpec
import org.fxboomk.fcitx5.android.input.config.ConfigChangeListener
import org.fxboomk.fcitx5.android.input.config.ConfigProviders
import org.fxboomk.fcitx5.android.input.config.ConfigurableButton
import org.fxboomk.fcitx5.android.input.dependency.fcitx
import org.fxboomk.fcitx5.android.input.dependency.inputMethodService
import org.fxboomk.fcitx5.android.input.dependency.theme
import org.fxboomk.fcitx5.android.input.editorinfo.EditorInfoWindow
import org.fxboomk.fcitx5.android.input.font.TextIconDrawable
import org.fxboomk.fcitx5.android.input.keyboard.KeyboardWindow
import org.fxboomk.fcitx5.android.input.status.StatusAreaEntry.ActionEntry
import org.fxboomk.fcitx5.android.input.wm.InputWindow
import org.fxboomk.fcitx5.android.input.wm.InputWindowManager
import org.fxboomk.fcitx5.android.ui.main.settings.SettingsRoute
import org.fxboomk.fcitx5.android.utils.AppUtil
import org.fxboomk.fcitx5.android.utils.DeviceUtil
import org.fxboomk.fcitx5.android.utils.alpha
import org.mechdancer.dependency.manager.must
import splitties.dimensions.dp
import splitties.resources.styledColor
import splitties.views.backgroundColor
import splitties.views.dsl.core.add
import splitties.views.dsl.core.horizontalLayout
import splitties.views.dsl.core.lParams
import androidx.recyclerview.widget.RecyclerView
import splitties.views.recyclerview.gridLayoutManager
import timber.log.Timber
import kotlin.math.abs

class StatusAreaWindow : InputWindow.ExtendedInputWindow<StatusAreaWindow>(),
    InputBroadcastReceiver {

    private val service: FcitxInputMethodService by manager.inputMethodService()
    private val fcitx: FcitxConnection by manager.fcitx()
    private val theme by manager.theme()
    private val windowManager: InputWindowManager by manager.must()

    private val editorInfoInspector by AppPrefs.getInstance().internal.editorInfoInspector

    // Load buttons config from file or use default
    private fun loadButtonsConfig(): List<ConfigurableButton> {
        return try {
            val snapshot = ConfigProviders.readButtonsLayoutConfig<ButtonsLayoutConfig>()
            val config = snapshot?.value ?: ButtonsLayoutConfig.default()
            config.withKeyboardHeightAdjustButton().withToolbarCustomizeButton()
                .withGestureEditingButtons().withKeyboardLayoutButtons().statusAreaButtons
        } catch (e: Exception) {
            ButtonsLayoutConfig.default().statusAreaButtons
        }
    }

    private var currentButtonsConfig: List<ConfigurableButton> = emptyList()

    private val onButtonsLayoutChangeListener: ConfigChangeListener = {
        currentButtonsConfig = loadButtonsConfig()
        renderCurrentPage()
    }

    /**
     * Pages of the status area grid: Main shows the app-configurable buttons,
     * while InputMethod shows the actions provided by the active Fcitx input
     * method, such as pinyin, Wubi, or Rime options.
     */
    private enum class StatusPage { Main, InputMethod }

    private var currentPage = StatusPage.Main
    private var latestActions: Array<Action> = emptyArray()

    private fun staticEntries(): Array<StatusAreaEntry> {
        val config = currentButtonsConfig.ifEmpty { loadButtonsConfig() }
        // Render input_method_options separately so its position remains fixed at the end.
        val configurableEntries = config.filter { it.id != "input_method_options" }.mapNotNull { button ->
            // Find the corresponding ButtonAction
            val action = ButtonAction.fromId(button.id) ?: return@mapNotNull null

            // Get label (custom or default)
            val label = button.label ?: context.getString(action.defaultLabelRes)

            // Check if button should be active
            val active = action.isActive(service)

            StatusAreaEntry.ActionEntry(
                buttonAction = action,
                label = label,
                icon = ButtonIconSpec.drawableResource(context, button.icon, action.defaultIcon),
                iconText = ButtonIconSpec.glyph(button.icon),
                customIcon = ButtonIconSpec.drawable(context, button.icon, action.defaultIcon)
                    .takeIf { ButtonIconSpec.svg(button.icon) != null },
                active = active
            )
        }

        // Always add input_method_options at the end; its configured icon is still honored.
        val inputMethodOptionsAction = ButtonAction.allActions.find { it.id == "input_method_options" }!!
        val inputMethodOptionsConfig = config.firstOrNull { it.id == "input_method_options" }
        val inputMethodOptionsEntry = StatusAreaEntry.ActionEntry(
            inputMethodOptionsAction,
            inputMethodOptionsConfig?.label ?: context.getString(inputMethodOptionsAction.defaultLabelRes),
            ButtonIconSpec.drawableResource(
                context,
                inputMethodOptionsConfig?.icon,
                inputMethodOptionsAction.defaultIcon
            ),
            iconText = ButtonIconSpec.glyph(inputMethodOptionsConfig?.icon),
            customIcon = ButtonIconSpec.drawable(
                context,
                inputMethodOptionsConfig?.icon,
                inputMethodOptionsAction.defaultIcon
            ).takeIf { ButtonIconSpec.svg(inputMethodOptionsConfig?.icon) != null },
            active = false
        )

        return (configurableEntries + inputMethodOptionsEntry).toTypedArray()
    }

    private fun fcitxActionEntries(): Array<StatusAreaEntry> =
        Array(latestActions.size) { StatusAreaEntry.fromAction(context, latestActions[it]) }

    private fun renderEntries(actions: Array<Action>) {
        latestActions = actions
        renderCurrentPage()
    }

    private fun renderCurrentPage() {
        val inputMethodTabAvailable = latestActions.isNotEmpty()
        if (currentPage == StatusPage.InputMethod && !inputMethodTabAvailable) {
            currentPage = StatusPage.Main
        }
        adapter.entries = when (currentPage) {
            StatusPage.Main -> staticEntries()
            StatusPage.InputMethod -> fcitxActionEntries()
        }
        tabExtension.isVisible = inputMethodTabAvailable
        mainTabButton.setActive(currentPage == StatusPage.Main)
        inputMethodTabButton.setActive(currentPage == StatusPage.InputMethod)
    }

    private fun switchPage(page: StatusPage) {
        val target = when (page) {
            StatusPage.InputMethod ->
                page.takeIf { latestActions.isNotEmpty() } ?: return
            StatusPage.Main -> page
        }
        if (currentPage == target) return
        currentPage = target
        renderCurrentPage()
        animatePageTransition(target)
    }

    private fun animatePageTransition(page: StatusPage) {
        // The incoming page slides in from the side it was swiped/tapped towards
        view.translationX =
            (if (page == StatusPage.InputMethod) context.dp(48) else -context.dp(48)).toFloat()
        view.alpha = 0.3f
        view.animate()
            .translationX(0f)
            .alpha(1f)
            .setDuration(180L)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    private fun activateAction(action: Action) {
        // Check if this action opens addon config
        // Supports: fcitx://multiselect/addon/{addon}/{path}?option={option}&min={min}
        val addonConfigRoute = parseAddonConfigAction(action)
        if (addonConfigRoute != null) {
            AppUtil.launchMainToAddonMultiSelect(
                context = context,
                title = addonConfigRoute.title,
                addon = addonConfigRoute.addon,
                path = addonConfigRoute.path,
                option = addonConfigRoute.option,
                min = addonConfigRoute.min
            )
            return
        }
        
        fcitx.launchOnReady {
            it.activateAction(action.id)
        }
    }

    /**
     * Parse action name to check if it's an addon config action
     * Currently supports: fcitx://multiselect/addon/{addon}/{path}?option={option}&min={min}
     * Returns a Pair of (title, SettingsRoute.MultiSelect) if successful
     */
    private fun parseAddonConfigAction(action: Action): SettingsRoute.MultiSelect? {
        val actionName = action.name
        val prefix = "fcitx://multiselect/addon/"
        if (!actionName.startsWith(prefix)) return null
        
        return try {
            val uri = Uri.parse(actionName)
            val pathSegments = uri.pathSegments ?: return null
            
            // pathSegments: ["addon", "{addon}", "{path}..."]
            if (pathSegments.size < 3 || pathSegments[0] != "addon") return null
            
            val addon = pathSegments[1]
            val path = pathSegments.drop(2).joinToString("/")
            
            val option = uri.getQueryParameter("option") ?: return null
            val min = uri.getQueryParameter("min")?.toIntOrNull() ?: 0
            
            SettingsRoute.MultiSelect(
                title = action.shortText,
                addon = addon,
                path = path,
                option = option,
                min = min
            )
        } catch (e: Exception) {
            Timber.w("Failed to parse addon config action for $actionName: $e")
            null
        }
    }

    var popupMenu: PopupMenu? = null

    /**
     * Rime selector menus repeat the switch name in every entry
     * ("注解类型 ➜ 空白"); the invoking button already carries the name, so
     * keep only the value part. Non-matching entries are returned unchanged.
     */
    private fun selectorItemText(parent: Action, item: Action): String {
        val parentIndex = StatusAreaEntry.firstArrowIndex(parent.shortText)
        if (parentIndex <= 0) return item.shortText
        val name = parent.shortText.substring(0, parentIndex).trim()
        val itemIndex = StatusAreaEntry.firstArrowIndex(item.shortText)
        if (itemIndex <= 0) return item.shortText
        val itemName = item.shortText.substring(0, itemIndex).trim()
        val value = item.shortText.substring(itemIndex + 1).trim()
        return if (itemName == name && value.isNotEmpty()) value else item.shortText
    }

    private val adapter: StatusAreaAdapter by lazy {
        object : StatusAreaAdapter() {
            override fun onItemClick(view: View, entry: StatusAreaEntry) {
                when (entry) {
                    is StatusAreaEntry.Fcitx -> {
                        val actions = entry.action.menu
                        if (actions.isNullOrEmpty()) {
                            activateAction(entry.action)
                            return
                        }
                        val popup = PopupMenu(context, view)
                        val menu = popup.menu
                        val hasDivider =
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && !DeviceUtil.isHMOS && !DeviceUtil.isHonorMagicOS) {
                                menu.setGroupDividerEnabled(true)
                                true
                            } else {
                                false
                            }
                        var groupId = 0 // Menu.NONE; ungrouped
                        val parentAction = entry.action
                        actions.forEach {
                            if (it.isSeparator) {
                                if (hasDivider) {
                                    groupId++
                                } else {
                                    val dividerString = buildSpannedString {
                                        color(context.styledColor(android.R.attr.colorForeground).alpha(0.4f)) {
                                            append("──────────")
                                        }
                                    }
                                    menu.add(groupId, 0, 0, dividerString).apply {
                                        isEnabled = false
                                    }
                                }
                            } else {
                                // A selector menu carries no checked state on its
                                // entries; the current value is the one repeating
                                // the parent's "name <arrow> value" text.
                                val checked = it.isChecked ||
                                    (StatusAreaEntry.firstArrowIndex(parentAction.shortText) >= 0 &&
                                        it.shortText == parentAction.shortText)
                                val title = selectorItemText(parentAction, it) +
                                    if (checked) " ✓" else ""
                                menu.add(groupId, 0, 0, title).apply {
                                    setOnMenuItemClickListener { _ ->
                                        activateAction(it)
                                        true
                                    }
                                }
                            }
                        }
                        popupMenu?.dismiss()
                        popupMenu = popup
                        popup.show()
                    }
                    is StatusAreaEntry.Android -> when (entry.type) {
                        StatusAreaEntry.Android.Type.InputMethod -> fcitx.runImmediately { inputMethodEntryCached }.let {
                            AppUtil.launchMainToInputMethodConfig(
                                context, it.uniqueName, it.displayName
                            )
                        }
                        StatusAreaEntry.Android.Type.ReloadConfig -> fcitx.launchOnReady { f ->
                            f.reloadConfig()
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                                SubtypeManager.syncWith(f.enabledIme())
                            }
                            service.lifecycleScope.launch {
                                Toast.makeText(service, R.string.done, Toast.LENGTH_SHORT).show()
                            }
                        }
                        StatusAreaEntry.Android.Type.Keyboard -> AppUtil.launchMainToKeyboard(context)
                        StatusAreaEntry.Android.Type.ThemeList -> AppUtil.launchMainToThemeList(context)
                        StatusAreaEntry.Android.Type.OneHandKeyboard -> {
                            service.toggleOneHandKeyboard()
                            renderEntries(fcitx.runImmediately { statusAreaActionsCached })
                        }
                    }
                    is StatusAreaEntry.ActionEntry -> {
                        // Execute the button action
                        entry.buttonAction.execute(
                            context = context,
                            service = service,
                            fcitx = fcitx,
                            windowManager = windowManager,
                            view = view,
                            onActionComplete = {
                                // Refresh UI state after action completion (for floating toggle, etc.)
                                if (entry.buttonAction.id == "floating_toggle") {
                                    renderEntries(fcitx.runImmediately { statusAreaActionsCached })
                                    // Close Status Area and return to keyboard
                                    windowManager.attachWindow(KeyboardWindow)
                                }
                            }
                        )
                        // Actions that open their own windows should not close Status Area
                        val opensOwnWindow = entry.buttonAction.id in
                            listOf(
                                "cursor_move",
                                "text_selection",
                                "cursor_movement",
                                "clipboard",
                                "symbol_keyboard",
                                ButtonsLayoutConfig.KEYBOARD_LAYOUT_ID,
                                ButtonsLayoutConfig.KEYBOARD_ARRANGEMENT_ID,
                                ButtonsLayoutConfig.KEYBOARD_HEIGHT_ADJUST_ID
                            )
                        // For non-floating-toggle and non-window-opening actions that should close the Status Area
                        if (entry.buttonAction.id != "floating_toggle" && !opensOwnWindow) {
                            windowManager.attachWindow(KeyboardWindow)
                        }
                    }
                }
            }

            override val theme = this@StatusAreaWindow.theme
        }
    }

    private val keyBorder by ThemeManager.prefs.keyBorder

    private var swipeDownX = 0f
    private var swipeDownY = 0f
    private var swipeDownTime = 0L

    val view by lazy {
        object : RecyclerView(context) {
            override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        swipeDownX = ev.x
                        swipeDownY = ev.y
                        swipeDownTime = System.currentTimeMillis()
                    }
                    MotionEvent.ACTION_UP -> {
                        val dx = ev.x - swipeDownX
                        val dy = ev.y - swipeDownY
                        val quick = System.currentTimeMillis() - swipeDownTime < 500L
                        val horizontal = abs(dx) > dp(64) && abs(dx) > abs(dy) * 2
                        if (quick && horizontal) {
                            switchPage(if (dx < 0) StatusPage.InputMethod else StatusPage.Main)
                        }
                    }
                }
                return super.dispatchTouchEvent(ev)
            }
        }.apply {
            if (!keyBorder) {
                backgroundColor = theme.barColor
            }
            layoutManager = gridLayoutManager(4)
            adapter = this@StatusAreaWindow.adapter
        }
    }

    override fun onImeUpdate(ime: InputMethodEntry) {
        inputMethodTabButton.apply {
            when {
                ime.addon == "rime" -> setIconDrawable(
                    TextIconDrawable("㞢", Typeface.DEFAULT_BOLD, resources.displayMetrics.density)
                )
                ime.uniqueName == "shuangpin" || ime.uniqueName.startsWith("shuangpin-") ||
                    ime.icon == "fcitx-shuangpin" -> setIconText("\uE065")
                ime.addon == "pinyin" -> setIconText("\uE064")
                ime.uniqueName == "wbx" || ime.icon == "fcitx-wubi" -> setIconText("\uE066")
                else -> setIcon(R.drawable.ic_baseline_language_24)
            }
        }
    }

    override fun onStatusAreaUpdate(actions: Array<Action>) {
        onImeUpdate(fcitx.runImmediately { inputMethodEntryCached })
        // Reload the button config before rendering.
        currentButtonsConfig = loadButtonsConfig()
        renderEntries(actions)
    }

    override fun onCreateView() = view

    private val editorInfoButton by lazy {
        ToolButton(context, R.drawable.ic_baseline_info_24, theme).apply {
            contentDescription = context.getString(R.string.editor_info_inspector)
            setOnClickListener { windowManager.attachWindow(EditorInfoWindow()) }
        }
    }

    private val settingsButton by lazy {
        ToolButton(context, R.drawable.ic_baseline_settings_24, theme).apply {
            contentDescription = context.getString(R.string.open_input_method_settings)
            setOnClickListener { AppUtil.launchMain(context) }
        }
    }

    private val inputMethodTabButton by lazy {
        ToolButton(context, R.drawable.ic_baseline_language_24, theme).apply {
            contentDescription = context.getString(R.string.input_method_options)
            setOnClickListener { switchPage(StatusPage.InputMethod) }
        }
    }

    private val mainTabButton by lazy {
        ToolButton(context, R.drawable.ic_baseline_tune_24, theme).apply {
            contentDescription = context.getString(R.string.status_area_main_tab)
            setOnClickListener { switchPage(StatusPage.Main) }
        }
    }

    private val tabExtension by lazy {
        context.horizontalLayout {
            add(mainTabButton, lParams(dp(40), dp(40)))
            add(inputMethodTabButton, lParams(dp(40), dp(40)))
        }.apply { isVisible = false }
    }

    private val barExtension by lazy {
        context.horizontalLayout {
            if (editorInfoInspector) {
                add(editorInfoButton, lParams(dp(40), dp(40)))
            }
            add(settingsButton, lParams(dp(40), dp(40)))
        }
    }

    override fun onCreateLeadingBarExtension() = tabExtension

    override fun onCreateBarExtension() = barExtension

    override fun onAttached() {
        // Load config when attached and start from the Main page
        ConfigProviders.addButtonsLayoutListener(onButtonsLayoutChangeListener)
        currentPage = StatusPage.Main
        currentButtonsConfig = loadButtonsConfig()
        fcitx.launchOnReady {
            val data = it.statusArea()
            service.lifecycleScope.launch {
                onStatusAreaUpdate(data)
            }
        }
    }

    override fun onDetached() {
        ConfigProviders.removeButtonsLayoutListener(onButtonsLayoutChangeListener)
        popupMenu?.dismiss()
        popupMenu = null
    }
}
