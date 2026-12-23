/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2025 Fcitx5 for Android Contributors
 */
@file:Suppress("DiscouragedApi")

package org.fxboomk.fcitx5.android.ui.main.settings.theme

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Parcelable
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContract
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.parcelize.Parcelize
import kotlinx.serialization.Serializable
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.data.theme.MonetThemeMapping
import org.fxboomk.fcitx5.android.data.theme.SystemColorResourceId
import org.fxboomk.fcitx5.android.data.theme.Theme
import org.fxboomk.fcitx5.android.data.theme.ThemeMonet
import org.fxboomk.fcitx5.android.utils.alpha
import org.fxboomk.fcitx5.android.utils.parcelable
import org.fxboomk.fcitx5.android.utils.styledFloat
import splitties.resources.styledColor
import splitties.views.backgroundColor
import splitties.views.bottomPadding
import splitties.views.gravityCenter
import splitties.views.horizontalPadding
import splitties.views.topPadding
import splitties.views.verticalPadding
import kotlin.math.ceil

/**
 * Monet 主题编辑 Activity
 * 允许用户自定义 Monet 主题的颜色映射关系
 */
class MonetThemeEditorActivity : AppCompatActivity() {
    
    @Parcelize
    data class EditorResult(
        val themeName: String,
        val isDark: Boolean
    ) : Parcelable
    
    class Contract : ActivityResultContract<Theme.Monet, EditorResult?>() {
        override fun createIntent(context: Context, input: Theme.Monet): Intent =
            Intent(context, MonetThemeEditorActivity::class.java).apply {
                putExtra(EXTRA_THEME_NAME, input.name)
                putExtra(EXTRA_IS_DARK, input.isDark)
            }
        
        override fun parseResult(resultCode: Int, intent: Intent?): EditorResult? =
            intent?.parcelable(EXTRA_RESULT)
    }
    
    private lateinit var toolbar: Toolbar
    private lateinit var previewUi: KeyboardPreviewUi
    private lateinit var previewWrapper: FrameLayout
    private var previewScale = 1f
    
    private lateinit var themeName: String
    private var isDark: Boolean = false
    private lateinit var mapping: MonetThemeMapping
    private lateinit var originalMapping: MonetThemeMapping
    private lateinit var currentTheme: Theme.Monet
    private var saveMenuItem: MenuItem? = null
    
    // 颜色编辑项列表
    private val colorEditItems = listOf<ColorEditItem>(
        ColorEditItem(R.string.theme_color_background, { it.backgroundColor }) { m, c -> m.copy(backgroundColor = c) },
        ColorEditItem(R.string.theme_color_bar, { it.barColor }) { m, c -> m.copy(barColor = c) },
        ColorEditItem(R.string.theme_color_keyboard, { it.keyboardColor }) { m, c -> m.copy(keyboardColor = c) },
        ColorEditItem(R.string.theme_color_key_background, { it.keyBackgroundColor }) { m, c -> m.copy(keyBackgroundColor = c) },
        ColorEditItem(R.string.theme_color_key_text, { it.keyTextColor }) { m, c -> m.copy(keyTextColor = c) },
        ColorEditItem(R.string.theme_color_candidate_text, { it.candidateTextColor }) { m, c -> m.copy(candidateTextColor = c) },
        ColorEditItem(R.string.theme_color_candidate_label, { it.candidateLabelColor }) { m, c -> m.copy(candidateLabelColor = c) },
        ColorEditItem(R.string.theme_color_candidate_comment, { it.candidateCommentColor }) { m, c -> m.copy(candidateCommentColor = c) },
        ColorEditItem(R.string.theme_color_alt_key_background, { it.altKeyBackgroundColor }) { m, c -> m.copy(altKeyBackgroundColor = c) },
        ColorEditItem(R.string.theme_color_alt_key_text, { it.altKeyTextColor }) { m, c -> m.copy(altKeyTextColor = c) },
        ColorEditItem(R.string.theme_color_accent_key_background, { it.accentKeyBackgroundColor }) { m, c -> m.copy(accentKeyBackgroundColor = c) },
        ColorEditItem(R.string.theme_color_accent_key_text, { it.accentKeyTextColor }) { m, c -> m.copy(accentKeyTextColor = c) },
        ColorEditItem(R.string.theme_color_key_press_highlight, { it.keyPressHighlightColor }) { m, c -> m.copy(keyPressHighlightColor = c) },
        ColorEditItem(R.string.theme_color_key_shadow, { it.keyShadowColor }) { m, c -> m.copy(keyShadowColor = c) },
        ColorEditItem(R.string.theme_color_popup_background, { it.popupBackgroundColor }) { m, c -> m.copy(popupBackgroundColor = c) },
        ColorEditItem(R.string.theme_color_popup_text, { it.popupTextColor }) { m, c -> m.copy(popupTextColor = c) },
        ColorEditItem(R.string.theme_color_space_bar, { it.spaceBarColor }) { m, c -> m.copy(spaceBarColor = c) },
        ColorEditItem(R.string.theme_color_divider, { it.dividerColor }) { m, c -> m.copy(dividerColor = c) },
        ColorEditItem(R.string.theme_color_clipboard_entry, { it.clipboardEntryColor }) { m, c -> m.copy(clipboardEntryColor = c) },
        ColorEditItem(R.string.theme_color_generic_active_background, { it.genericActiveBackgroundColor }) { m, c -> m.copy(genericActiveBackgroundColor = c) },
        ColorEditItem(R.string.theme_color_generic_active_foreground, { it.genericActiveForegroundColor }) { m, c -> m.copy(genericActiveForegroundColor = c) }
    )
    
    // 存储颜色编辑器视图以便更新
    private val colorEditorViews = mutableMapOf<Int, ColorEditorViewHolder>()
    
    data class ColorEditorViewHolder(
        val colorPreview: View,
        val resourceNameText: TextView,
        val item: ColorEditItem
    )
    
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!ThemeMonet.supportsCustomMappingEditor(this)) {
            finish()
            return
        }
        enableEdgeToEdge()
        
        themeName = intent.getStringExtra(EXTRA_THEME_NAME) ?: "Monet"
        isDark = intent.getBooleanExtra(EXTRA_IS_DARK, false)
        
        // 加载当前的映射配置
        mapping = MonetThemePrefs.getMapping(themeName) ?: MonetThemeMapping.createDefault(isDark)
        originalMapping = mapping
        currentTheme = buildThemeFromMapping()
        
        initUi()
    }
    
    private fun buildThemeFromMapping(): Theme.Monet {
        return ThemeMonet.createFromMapping(isDark = isDark, mapping = mapping, context = this)
    }
    
    private fun getColorForResource(resourceId: SystemColorResourceId): Int {
        return try {
            val colorResId = resources.getIdentifier(resourceId.resourceId, "color", "android")
            if (colorResId != 0) {
                getColor(colorResId)
            } else {
                Color.GRAY
            }
        } catch (e: Exception) {
            Color.GRAY
        }
    }
    
    private fun initUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val statusBars = insets.getInsets(WindowInsetsCompat.Type.statusBars())
            val navigationBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            view.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                topMargin = statusBars.top
                bottomMargin = navigationBars.bottom
            }
            insets
        }
        
        // Toolbar
        toolbar = Toolbar(this).apply {
            backgroundColor = styledColor(android.R.attr.colorPrimary)
            elevation = 4f // dp(4f)
        }
        root.addView(toolbar, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        
        setSupportActionBar(toolbar)
        supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            title = toThemeLabel(themeName)
        }
        
        toolbar.setNavigationOnClickListener { finish() }

        // 固定在顶部并水平居中的键盘预览
        previewUi = KeyboardPreviewUi(this, currentTheme.toCustom(), cropBottomBlank = true)
        previewWrapper = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            addView(
                previewUi.root,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    android.view.Gravity.TOP or android.view.Gravity.CENTER_HORIZONTAL
                )
            )
        }
        root.addView(
            previewWrapper,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(8f)
            }
        )

        // 下方可滚动的颜色映射列表
        val scrollView = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        val contentLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            verticalPadding = dp(12f)
        }

        TextView(this).apply {
            text = getString(R.string.monet_editor_color_mapping_title)
            textSize = 18f
            setTextColor(styledColor(android.R.attr.textColorPrimary))
            topPadding = dp(16f)
            bottomPadding = dp(8f)
            horizontalPadding = dp(16f)
            contentLayout.addView(this, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }

        // 描述
        TextView(this).apply {
            text = getString(R.string.monet_editor_description)
            textSize = 14f
            setTextColor(styledColor(android.R.attr.textColorSecondary))
            bottomPadding = dp(10f)
            horizontalPadding = dp(16f)
            contentLayout.addView(this, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }

        // 颜色编辑器容器
        colorEditItems.forEach { item ->
            val editorView = createColorEditor(item)
            contentLayout.addView(editorView, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
        contentLayout.bottomPadding = dp(28f)

        scrollView.addView(contentLayout)
        root.addView(scrollView)
        
        setContentView(root)
        
        // 初始化预览
        applyThemePreview(currentTheme)
        previewUi.onSizeMeasured = { _, _ -> updatePreviewScale() }
        updatePreviewScale()
        registerLayoutChangeObserver()
    }
    
    private fun toThemeLabel(name: String): String {
        return if (name.length == 36 && name.count { it == '-' } == 4) {
            name.take(8)
        } else {
            name
        }
    }
    
    private fun createColorEditor(item: ColorEditItem): View {
        val currentResource = item.getter(mapping)
        val color = getColorForResource(currentResource)

        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = gravityCenter
            verticalPadding = dp(8f)
            horizontalPadding = dp(16f)
            background = ResourcesCompat.getDrawable(
                resources,
                android.R.drawable.list_selector_background,
                this@MonetThemeEditorActivity.theme
            )

            // 颜色预览
            val colorPreview = View(this@MonetThemeEditorActivity).apply {
                backgroundColor = color
                layoutParams = LinearLayout.LayoutParams(dp(32f), dp(32f)).apply {
                    marginEnd = dp(12f)
                }
            }
            addView(colorPreview)

            // 颜色名称
            TextView(this@MonetThemeEditorActivity).apply {
                setText(item.labelRes)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    weight = 1f
                }
                setTextColor(styledColor(android.R.attr.textColorPrimary))
            }.also { addView(it) }

            // 当前资源名称（截断显示）
            val resourceNameText = TextView(this@MonetThemeEditorActivity).apply {
                text = formatResourceName(currentResource)
                setTextColor(styledColor(android.R.attr.textColorSecondary))
                textSize = 12f
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginStart = dp(8f)
                }
            }
            addView(resourceNameText)
            
            // 存储视图引用
            colorEditorViews[item.labelRes] = ColorEditorViewHolder(colorPreview, resourceNameText, item)
            setOnClickListener { showColorResourcePicker(item) }
        }
    }
    
    private fun showColorResourcePicker(item: ColorEditItem) {
        val currentResource = item.getter(mapping)
        
        SystemColorResourcePickerDialog.show(this, currentResource, object : SystemColorResourcePickerDialog.OnColorResourceSelectedListener {
            override fun onColorResourceSelected(resourceId: SystemColorResourceId) {
                // 更新映射
                mapping = item.setter(mapping, resourceId)
                
                // 更新主题预览
                currentTheme = buildThemeFromMapping()
                applyThemePreview(currentTheme)

                // 更新 UI
                updateColorEditorUi(item, resourceId)
                updateSaveButtonState()
            }
        })
    }
    
    private fun updateColorEditorUi(item: ColorEditItem, resourceId: SystemColorResourceId) {
        val holder = colorEditorViews[item.labelRes] ?: return
        val color = getColorForResource(resourceId)
        
        // 更新颜色预览
        holder.colorPreview.backgroundColor = color
        
        // 更新资源名称显示
        holder.resourceNameText.text = formatResourceName(resourceId)
    }
    
    private fun applyThemePreview(theme: Theme) {
        if (theme is Theme.Monet) {
            previewUi.setTheme(theme.toCustom())
            previewUi.root.post { updatePreviewScale() }
        }
    }

    private fun applyPreviewWrapperScale(scale: Float) {
        if (!::previewWrapper.isInitialized) return
        previewUi.root.apply {
            pivotX = (previewUi.intrinsicWidth.takeIf { it > 0 } ?: width).toFloat() / 2f
            pivotY = 0f
            scaleX = scale
            scaleY = scale
        }
        previewWrapper.updateLayoutParams<ViewGroup.LayoutParams> {
            height = (ceil(previewUi.intrinsicHeight * scale.toDouble()).toInt() + dp(12f)).coerceAtLeast(1)
        }
    }
    
    private fun updatePreviewScale() {
        if (!::previewUi.isInitialized || !::previewWrapper.isInitialized) return
        val contentHeight = window.decorView.height - toolbar.height
        val baseHeight = previewUi.intrinsicHeight
        if (contentHeight <= 0 || baseHeight <= 0) return
        val maxPreviewHeight = (contentHeight * 0.42f).toInt().coerceAtLeast(dp(156f))
        val newScale = (maxPreviewHeight.toFloat() / baseHeight).coerceIn(0.35f, 1f)
        if (kotlin.math.abs(newScale - previewScale) < 0.01f) {
            applyPreviewWrapperScale(previewScale)
            return
        }
        previewScale = newScale
        applyPreviewWrapperScale(previewScale)
    }
    
    private var layoutChangeJob: android.view.Choreographer.FrameCallback? = null
    private fun registerLayoutChangeObserver() {
        val observer = object : android.view.Choreographer.FrameCallback {
            private var lastWidth = 0
            private var lastHeight = 0
            
            override fun doFrame(frameTimeNanos: Long) {
                val w = window.decorView.width
                val h = window.decorView.height
                if (w != lastWidth || h != lastHeight) {
                    lastWidth = w
                    lastHeight = h
                    updatePreviewScale()
                }
                android.view.Choreographer.getInstance().postFrameCallback(this)
            }
        }
        layoutChangeJob = observer
        android.view.Choreographer.getInstance().postFrameCallback(observer)
    }
    
    private fun unregisterLayoutChangeObserver() {
        layoutChangeJob?.let {
            android.view.Choreographer.getInstance().removeFrameCallback(it)
        }
        layoutChangeJob = null
    }
    
    private fun saveAndFinish() {
        // 保存映射配置
        MonetThemePrefs.saveMapping(themeName, mapping)
        
        // 返回结果
        val result = EditorResult(themeName, isDark)
        val intent = Intent().apply {
            putExtra(EXTRA_RESULT, result)
        }
        setResult(RESULT_OK, intent)
        finish()
    }

    private fun shareTheme() {
        ThemeShareManager(
            context = this,
            lifecycleScope = lifecycleScope,
            previewViewProvider = { previewWrapper },
            startActivity = ::startActivity
        ).share(currentTheme.toCustom(), themeName)
    }

    private fun updateSaveButtonState() {
        val changed = mapping != originalMapping
        saveMenuItem?.isEnabled = changed
        saveMenuItem?.icon?.setTint(
            styledColor(android.R.attr.textColorPrimary).alpha(
                if (changed) 1f else styledFloat(android.R.attr.disabledAlpha)
            )
        )
    }
    
    override fun onDestroy() {
        unregisterLayoutChangeObserver()
        super.onDestroy()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(
            Menu.NONE,
            MENU_SHARE,
            Menu.NONE,
            getString(R.string.share)
        ).apply {
            setIcon(R.drawable.ic_baseline_share_24)
            setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
            icon?.setTint(styledColor(android.R.attr.textColorPrimary))
        }
        saveMenuItem = menu.add(
            Menu.NONE,
            MENU_SAVE,
            MENU_SHARE,
            getString(R.string.save)
        ).apply {
            setIcon(R.drawable.ic_baseline_save_24)
            setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)

            // Use themed color and refresh it in updateSaveButtonState() for a visible disabled state.
            icon?.let { ic ->
                val tintColor = styledColor(android.R.attr.textColorPrimary)
                ic.setTint(tintColor)
            }
        }
        updateSaveButtonState()
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        android.R.id.home -> {
            finish()
            true
        }
        MENU_SAVE -> {
            saveAndFinish()
            true
        }
        MENU_SHARE -> {
            shareTheme()
            true
        }
        else -> super.onOptionsItemSelected(item)
    }

    private fun formatResourceName(resourceId: SystemColorResourceId): String {
        return resourceId.resourceId
            .removePrefix("system_")
            .replace("_", " ")
    }
    
    private fun dp(value: Float): Int = resources.displayMetrics.density.times(value).toInt()
    
    companion object {
        private const val MENU_SAVE = 1
        private const val MENU_SHARE = 2
        private const val EXTRA_THEME_NAME = "monet_editor_theme_name"
        private const val EXTRA_IS_DARK = "monet_editor_is_dark"
        private const val EXTRA_RESULT = "monet_editor_result"
    }
}

@Serializable
data class ColorEditItem(
    @StringRes val labelRes: Int,
    val getter: (MonetThemeMapping) -> SystemColorResourceId,
    val setter: (MonetThemeMapping, SystemColorResourceId) -> MonetThemeMapping
)
