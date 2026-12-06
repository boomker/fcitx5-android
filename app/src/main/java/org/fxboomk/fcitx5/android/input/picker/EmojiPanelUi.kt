/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.picker

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.serialization.json.Json
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.core.CapabilityFlags
import org.fxboomk.fcitx5.android.core.FcitxEvent
import org.fxboomk.fcitx5.android.core.FcitxKeyMapping
import org.fxboomk.fcitx5.android.core.InputMethodEntry
import org.fxboomk.fcitx5.android.core.KeyState
import org.fxboomk.fcitx5.android.core.KeySym
import org.fxboomk.fcitx5.android.core.KeyStates
import org.fxboomk.fcitx5.android.data.CountryFlagHistory
import org.fxboomk.fcitx5.android.data.RecentlyUsed
import org.fxboomk.fcitx5.android.data.theme.Theme
import org.fxboomk.fcitx5.android.input.AutoScaleTextView
import org.fxboomk.fcitx5.android.input.bar.hasVisibleCandidateContent
import org.fxboomk.fcitx5.android.input.broadcast.InputBroadcastReceiver
import org.fxboomk.fcitx5.android.input.clipboard.ClipboardSearchInputState
import org.fxboomk.fcitx5.android.input.config.KeyIconIds
import org.fxboomk.fcitx5.android.input.config.KeyIconThemeStore
import org.fxboomk.fcitx5.android.input.font.FontProviders
import org.fxboomk.fcitx5.android.input.keyboard.KeyAction
import org.fxboomk.fcitx5.android.input.keyboard.KeyAction.SymAction
import org.fxboomk.fcitx5.android.input.keyboard.KeyActionListener
import org.fxboomk.fcitx5.android.input.keyboard.KeyDef
import org.fxboomk.fcitx5.android.input.keyboard.CustomGestureView.GestureType
import org.fxboomk.fcitx5.android.input.keyboard.CustomGestureView.OnGestureListener
import org.fxboomk.fcitx5.android.input.keyboard.ImageKeyView
import org.fxboomk.fcitx5.android.input.keyboard.TextKeyView
import org.fxboomk.fcitx5.android.input.keyboard.TextKeyboard
import org.fxboomk.fcitx5.android.input.keyboard.shouldComposeForKeyboardOverride
import org.fxboomk.fcitx5.android.input.popup.PopupAction
import org.fxboomk.fcitx5.android.input.popup.PopupActionListener
import org.fxboomk.fcitx5.android.utils.AppLanguage
import org.fxboomk.fcitx5.android.utils.FlagEmoji
import splitties.dimensions.dp
import timber.log.Timber
import kotlin.math.min

internal fun applyEmojiSearchKeyAction(
    action: KeyAction,
    state: ClipboardSearchInputState,
    hasPreedit: Boolean = state.preeditText.isNotEmpty(),
    onReturn: () -> Unit = {}
): Boolean = when (action) {
    is KeyAction.CommitAction -> {
        state.commit(action.text)
        true
    }
    // Character keys must reach the engine so Chinese input can compose and select candidates.
    is KeyAction.SymAction -> if (hasPreedit) false else when (action.sym.sym) {
        FcitxKeyMapping.FcitxKey_BackSpace -> state.backspace().let { true }
        FcitxKeyMapping.FcitxKey_Delete -> state.delete().let { true }
        FcitxKeyMapping.FcitxKey_Left -> state.moveCursor(-1).let { true }
        FcitxKeyMapping.FcitxKey_Right -> state.moveCursor(1).let { true }
        FcitxKeyMapping.FcitxKey_Return,
        FcitxKeyMapping.FcitxKey_Escape -> onReturn().let { true }
        else -> false
    }
    else -> false
}

internal fun shouldHandleEmojiSearchKeyEvent(sym: Int, unicode: Int, states: KeyStates): Boolean {
    if (states.has(KeyState.Ctrl) || states.has(KeyState.Alt) || states.has(KeyState.Meta) ||
        states.has(KeyState.Super) || states.has(KeyState.Hyper) || states.has(KeyState.Super2) ||
        states.has(KeyState.Hyper2)
    ) return false
    return sym in setOf(
        FcitxKeyMapping.FcitxKey_BackSpace,
        FcitxKeyMapping.FcitxKey_Delete,
        FcitxKeyMapping.FcitxKey_Left,
        FcitxKeyMapping.FcitxKey_Right,
        FcitxKeyMapping.FcitxKey_Return,
        FcitxKeyMapping.FcitxKey_Escape,
    ) || unicode.isPrintableEmojiSearchCodePoint() || sym.printableEmojiSearchKeyCodePoint() != null
}

private fun Int.isPrintableEmojiSearchCodePoint(): Boolean =
    Character.isValidCodePoint(this) && !Character.isISOControl(this)

private fun Int.printableEmojiSearchKeyCodePoint(): Int? {
    val isUnicodeKeysym = this and 0xff000000.toInt() == 0x01000000
    val codePoint = if (isUnicodeKeysym) this and 0x00ffffff else this
    if (!codePoint.isPrintableEmojiSearchCodePoint()) return null
    return codePoint.takeIf { isUnicodeKeysym || it in 0x20..0x7e }
}

internal fun searchEmojiCatalog(
    groups: List<SymbolGroup>,
    query: String,
    keywords: Map<String, List<String>>,
    annotations: Map<String, List<String>> = emptyMap(),
    flagRegion: String? = null,
    recentFlagRegion: String? = null
): List<String> {
    fun matches(text: String) = text.contains(query, ignoreCase = true)
    val results = buildSet {
        for (group in groups) {
            val matchesGroup = group.names.any(::matches)
            for (symbol in group.symbols) {
                if (matchesGroup || matches(symbol) ||
                    keywords[symbol].orEmpty().any(::matches) ||
                    annotations[symbol].orEmpty().any(::matches)
                ) {
                    add(symbol)
                }
            }
        }
    }.toList()
    if (flagRegion == null || !isGenericFlagQuery(query)) return results
    // Respect imported catalogs and glyph filtering when adding preferred flags.
    val available = groups.flatMap { it.symbols }.toSet()
    val preferred = listOfNotNull(
        FlagEmoji.countryFlag(recentFlagRegion.orEmpty()),
        FlagEmoji.NEUTRAL,
        FlagEmoji.countryFlag(flagRegion)
    )
        .filter { it in available }
    return (preferred + results).distinct()
}

private fun isGenericFlagQuery(query: String): Boolean = query.lowercase() in setOf(
    "旗", "旗子", "旗帜", "旗幟", "flag", "flags", "flagge", "flaggen",
    "bandera", "banderas", "フラッグ", "깃발", "флаг", "флаги"
)

internal fun emojiSubgroupIcon(
    catalogType: SymbolCatalogType,
    isRecent: Boolean,
    isFlagGroup: Boolean,
    groupName: String,
    firstSymbol: String?
): String = when {
    isRecent -> "🕘"
    catalogType == SymbolCatalogType.Kaomoji -> groupName
    catalogType == SymbolCatalogType.Emoji && isFlagGroup -> "🏳️"
    else -> firstSymbol.orEmpty()
}

internal fun isFlagEmojiGroup(symbols: List<String>): Boolean = symbols.isNotEmpty() && symbols.all { symbol ->
    val codePoints = symbol.codePoints().toArray()
    (codePoints.size == 2 && codePoints.all { it in 0x1f1e6..0x1f1ff }) ||
        codePoints.firstOrNull() in setOf(0x1f3c1, 0x1f38c, 0x1f3f3, 0x1f3f4, 0x1f6a9)
}

internal fun emojiGridColumnCount(multiLine: Boolean): Int = if (multiLine) 3 else 8

internal const val EMOJI_SEARCH_GRID_WEIGHT = 0.5f

internal sealed interface EmojiGridItem {
    data class Section(val title: String) : EmojiGridItem
    data class Symbol(val value: String) : EmojiGridItem
}

internal fun buildEmojiRecentSections(
    recent: List<String>,
    smileyGroup: SymbolGroup?,
    visibleCellCapacity: Int,
    recentTitle: String
): List<EmojiGridItem> = buildList {
    if (recent.isNotEmpty()) {
        add(EmojiGridItem.Section(recentTitle))
        recent.forEach { add(EmojiGridItem.Symbol(it)) }
    }
    if (smileyGroup != null && (recent.isEmpty() ||
            (visibleCellCapacity > 0 && recent.size < visibleCellCapacity))
    ) {
        add(EmojiGridItem.Section(smileyGroup.name))
        smileyGroup.symbols.forEach { add(EmojiGridItem.Symbol(it)) }
    }
}

internal fun emojiRecentCellCapacity(
    spanCount: Int,
    availableHeightPx: Int,
    itemHeightPx: Int,
    sectionHeaderHeightPx: Int
): Int {
    val itemHeight = itemHeightPx.coerceAtLeast(1)
    val recentRows = (availableHeightPx - sectionHeaderHeightPx.coerceAtLeast(0))
        .coerceAtLeast(0) / itemHeight
    return spanCount.coerceAtLeast(1) * recentRows
}

/** 独立于符号面板的 emoji / 颜文字浏览布局。 */
@SuppressLint("ViewConstructor")
class EmojiPanelUi(
    private val ctx: Context,
    private val theme: Theme,
    private val catalogType: SymbolCatalogType,
    private val columns: Int,
    private val textSize: Float,
    private val policy: PickerPolicy,
    private val keyActionListener: KeyActionListener,
    private val popupActionListener: PopupActionListener,
    private val onSearchStateChanged: (Boolean) -> Unit = {}
) {
    internal interface SearchHandler : InputBroadcastReceiver {
        val active: Boolean
        val keyboard: TextKeyboard
        val searchBarHeightPx: Int
        fun handleEvent(event: FcitxEvent<*>): Boolean
    }
    private companion object {
        const val TOP_BAR_HEIGHT_DP = 48
        const val SUBGROUP_BAR_HEIGHT_DP = 40
        const val BOTTOM_BAR_HEIGHT_DP = 48
        const val CATEGORY_ICON_SIZE_DP = 48
        const val SECTION_HEADER_HEIGHT_DP = 32
        const val SEARCH_BOX_HEIGHT_DP = 36
        const val SEARCH_ICON_SIZE_DP = 24
        const val EMOJI_CELL_WIDTH_DP = 38
        const val GRID_ITEM_HEIGHT_DP = 44
        const val MIN_VISIBLE_ROWS = 3
        const val SELECTED_BACKGROUND_ALPHA = 28
        const val RECENT_ROWS = 10
        const val VIEW_TYPE_SECTION = 0
        const val VIEW_TYPE_SYMBOL = 1
    }

    private var catalog = SymbolCatalogs.get(catalogType)
    private val emojiSearchTerms by lazy(LazyThreadSafetyMode.NONE) {
        if (catalogType != SymbolCatalogType.Emoji) emptyMap() else runCatching {
            ctx.assets.open("bundled/symbols/emoji-search.json").bufferedReader().use { reader ->
                Json.decodeFromString<Map<String, List<String>>>(reader.readText())
            }
        }.onFailure { Timber.w(it, "Failed to load emoji search annotations") }
            .getOrDefault(emptyMap())
    }
    private val recentlyUsed = RecentlyUsed(catalogType.recentKey, columns * RECENT_ROWS)
    private var groups: List<SymbolGroup> = emptyList()
    private var selectedGroupIndex = 0
    private var listeningForKeyIconTheme = false
    private var searchActive = false
    private var showingEmojiRecent = false
    private val searchState = ClipboardSearchInputState()
    private var preeditEmpty = true
    private var hasVisibleCandidates = false
    private var currentInputMethod = TextKeyboard.ime
    private var gridItemHeightPx = ctx.dp(GRID_ITEM_HEIGHT_DP)

    private val subgroupAdapter = SubgroupAdapter()
    private val itemAdapter = ItemAdapter()
    private val gridLayoutManager = GridLayoutManager(ctx, emojiGridColumnCount(catalog.multiLine)).apply {
        spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int =
                if (showingEmojiRecent &&
                    itemAdapter.items.getOrNull(position) is EmojiGridItem.Section
                ) spanCount else 1
        }
    }

    private val searchField = TextView(ctx).apply {
        id = View.generateViewId()
        isSingleLine = true
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        isFocusable = true
        isFocusableInTouchMode = false
        isClickable = true
        setHorizontallyScrolling(true)
        textSize = 14f
        setTextColor(theme.keyTextColor)
        setHintTextColor(theme.altKeyTextColor)
        hint = ctx.getString(R.string.search)
        background = null
        setPadding(ctx.dp(32), 0, ctx.dp(32), 0)
        contentDescription = ctx.getString(R.string.search)
        setOnClickListener { activateSearch() }
    }

    private val subgroupRecycler = RecyclerView(ctx).apply {
        layoutManager = LinearLayoutManager(ctx, LinearLayoutManager.HORIZONTAL, false)
        adapter = subgroupAdapter
        clipToPadding = false
        setPadding(ctx.dp(2), 0, ctx.dp(2), 0)
        itemAnimator = null
    }

    private val gridRecycler = RecyclerView(ctx).apply {
        layoutManager = gridLayoutManager
        adapter = itemAdapter
        clipToPadding = true
        setPadding(ctx.dp(4), 0, ctx.dp(4), 0)
        itemAnimator = null
    }

    private val backspaceKey = createBackspaceKey()
    internal val searchKeyboard = TextKeyboard(ctx, theme, TextKeyboard.ime).apply {
        keyActionListener = KeyActionListener { action, source ->
            if (searchActive && applyEmojiSearchKeyAction(
                    action, searchState,
                    hasPreedit = !preeditEmpty || searchState.preeditText.isNotEmpty(),
                    onReturn = ::deactivateSearch
                )
            ) {
                renderSearch()
                updateItems()
            } else {
                this@EmojiPanelUi.keyActionListener.onKeyAction(action, source)
            }
        }
        popupActionListener = this@EmojiPanelUi.popupActionListener
    }
    private val iconThemeListener: () -> Unit = ::updateBackspaceIcon
    private val clearSearchButton = ImageView(ctx).apply {
        setImageDrawable(ContextCompat.getDrawable(ctx, R.drawable.ic_baseline_close_24)
            ?.mutate()?.apply { setTint(theme.altKeyTextColor) })
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setPadding(ctx.dp(6), ctx.dp(6), ctx.dp(6), ctx.dp(6))
        contentDescription = ctx.getString(R.string.clear)
        isClickable = true
        isFocusable = true
        background = tabRipple()
        setOnClickListener {
            searchState.clear()
            onSearchStateChanged(searchActive)
            renderSearch()
            updateItems()
            gridRecycler.scrollToPosition(0)
        }
    }
    private val searchBox = buildSearchBox()
    private val searchBackButton = ImageView(ctx).apply {
        setImageDrawable(ContextCompat.getDrawable(ctx, R.drawable.ic_baseline_arrow_back_24)
            ?.mutate()?.apply { setTint(theme.keyTextColor) })
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setPadding(ctx.dp(10), ctx.dp(10), ctx.dp(10), ctx.dp(10))
        contentDescription = ctx.getString(R.string.back_to_keyboard)
        isClickable = true
        isFocusable = true
        background = tabRipple()
        setOnClickListener { deactivateSearch() }
        visibility = View.GONE
    }
    private val topBar = buildTopBar()
    private val bottomBar = buildBottomBar()

    private val rootLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(theme.keyboardColor)
        addView(topBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ctx.dp(SUBGROUP_BAR_HEIGHT_DP)
        ))
        addView(gridRecycler, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        addView(bottomBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ctx.dp(BOTTOM_BAR_HEIGHT_DP)
        ))
    }

    val root: View = rootLayout

    internal val searchHandler: SearchHandler = object : SearchHandler {
        override val active: Boolean get() = searchActive
        override val keyboard: TextKeyboard get() = searchKeyboard
        override val searchBarHeightPx: Int get() = ctx.dp(TOP_BAR_HEIGHT_DP)

        override fun handleEvent(event: FcitxEvent<*>): Boolean {
            if (!searchActive) return false
            when (event) {
                is FcitxEvent.CommitStringEvent ->
                    searchState.commit(event.data.text, event.data.cursor)
                is FcitxEvent.ClientPreeditEvent ->
                    searchState.setPreedit(event.data)
                is FcitxEvent.DeleteSurroundingEvent ->
                    searchState.deleteSurrounding(event.data.before, event.data.after)
                is FcitxEvent.KeyEvent -> {
                    val sym = event.data.sym.sym
                    if (!shouldHandleEmojiSearchKeyEvent(sym, event.data.unicode, event.data.states)) return false
                    if (event.data.up) return true
                    when (sym) {
                        FcitxKeyMapping.FcitxKey_BackSpace -> searchState.backspace()
                        FcitxKeyMapping.FcitxKey_Delete -> searchState.delete()
                        FcitxKeyMapping.FcitxKey_Left -> searchState.moveCursor(-1)
                        FcitxKeyMapping.FcitxKey_Right -> searchState.moveCursor(1)
                        FcitxKeyMapping.FcitxKey_Return -> {
                            deactivateSearch()
                            return true
                        }
                        FcitxKeyMapping.FcitxKey_Escape -> {
                            deactivateSearch()
                            return true
                        }
                        else -> {
                            val codePoint = event.data.unicode.takeIf { it.isPrintableEmojiSearchCodePoint() }
                                ?: sym.printableEmojiSearchKeyCodePoint()
                                ?: return false
                            searchState.commit(Character.toString(codePoint))
                        }
                    }
                }
                else -> return false
            }
            renderSearch()
            updateItems()
            return true
        }

        override fun onImeUpdate(ime: InputMethodEntry) {
            currentInputMethod = ime
            searchKeyboard.onInputMethodUpdate(ime)
            updateSearchKeyboardComposition()
        }

        override fun onPunctuationUpdate(mapping: Map<String, String>) {
            searchKeyboard.onPunctuationUpdate(mapping)
        }

        override fun onPreeditEmptyStateUpdate(empty: Boolean) {
            preeditEmpty = empty
            updateSearchKeyboardComposition()
        }

        override fun onCandidateUpdate(data: FcitxEvent.CandidateListEvent.Data) {
            hasVisibleCandidates = hasVisibleCandidateContent(data.candidates)
            updateSearchKeyboardComposition()
        }

        override fun onStartInput(info: EditorInfo, capFlags: CapabilityFlags, restarting: Boolean) {
            preeditEmpty = true
            hasVisibleCandidates = false
            TextKeyboard.ime?.let(::onImeUpdate)
            updateSearchKeyboardComposition()
        }

        override fun onReturnKeyDrawableUpdate(resourceId: Int) {
            searchKeyboard.onReturnDrawableUpdate(R.drawable.ic_baseline_search_24)
        }
    }

    private fun updateSearchKeyboardComposition() {
        searchKeyboard.onCompositionStateChanged(
            shouldComposeForKeyboardOverride(preeditEmpty, hasVisibleCandidates, currentInputMethod),
            hasPreedit = !preeditEmpty
        )
        updateSearchReturnKeyIcon()
    }

    private fun updateSearchReturnKeyIcon() {
        if (searchActive) searchKeyboard.onReturnDrawableUpdate(R.drawable.ic_baseline_search_24)
    }

    init {
        updateBackspaceIcon()
        renderSearch()
        gridRecycler.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (right - left != oldRight - oldLeft) {
                updateGridColumns(right - left)
            }
            if (bottom - top != oldBottom - oldTop && bottom > top) {
                val availableHeight = bottom - top - gridRecycler.paddingTop - gridRecycler.paddingBottom
                val itemHeight = minOf(ctx.dp(GRID_ITEM_HEIGHT_DP), availableHeight / MIN_VISIBLE_ROWS)
                    .coerceAtLeast(1)
                if (itemHeight != gridItemHeightPx) {
                    gridItemHeightPx = itemHeight
                    itemAdapter.notifyItemRangeChanged(0, itemAdapter.itemCount)
                }
            }
            if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) {
                gridRecycler.post { refresh() }
            }
        }
        refresh()
    }

    private fun buildTopBar(): LinearLayout {
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dp(8), ctx.dp(2), ctx.dp(8), ctx.dp(2))
            addView(subgroupRecycler, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            ))
        }
    }

    private fun buildBottomBar(): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(ctx.dp(8), 0, ctx.dp(8), 0)
        addView(pickerBackToKeyboardKey(ctx, theme, keyActionListener),
            LinearLayout.LayoutParams(ctx.dp(CATEGORY_ICON_SIZE_DP), ViewGroup.LayoutParams.MATCH_PARENT))
        addView(createCategoryButton("😀", R.string.emoji_picker_emoji, catalogType == SymbolCatalogType.Emoji) {
            switchTo(SymbolCatalogType.Emoji)
        }, LinearLayout.LayoutParams(ctx.dp(CATEGORY_ICON_SIZE_DP), ViewGroup.LayoutParams.MATCH_PARENT))
        addView(createCategoryButton(":-)", R.string.emoji_picker_kaomoji, catalogType == SymbolCatalogType.Kaomoji) {
            switchTo(SymbolCatalogType.Kaomoji)
        }, LinearLayout.LayoutParams(ctx.dp(CATEGORY_ICON_SIZE_DP), ViewGroup.LayoutParams.MATCH_PARENT))
        addView(searchBox, LinearLayout.LayoutParams(0, ctx.dp(SEARCH_BOX_HEIGHT_DP), 1f).apply {
            marginStart = ctx.dp(4)
            marginEnd = ctx.dp(4)
        })
        addView(backspaceKey, LinearLayout.LayoutParams(ctx.dp(CATEGORY_ICON_SIZE_DP), ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun buildSearchBox(): View {
        val searchIcon = ImageView(ctx).apply {
            setImageDrawable(ContextCompat.getDrawable(ctx, R.drawable.ic_baseline_search_24)
                ?.mutate()?.apply { setTint(theme.altKeyTextColor) })
            contentDescription = ctx.getString(R.string.search)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
        }
        return FrameLayout(ctx).apply {
            background = rounded(theme.keyBackgroundColor, ctx.dp(24).toFloat())
            isClickable = true
            isFocusable = true
            setOnClickListener { activateSearch() }
            addView(searchField, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            ))
            addView(searchIcon, FrameLayout.LayoutParams(ctx.dp(SEARCH_ICON_SIZE_DP), ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.START or Gravity.CENTER_VERTICAL).apply {
                marginStart = ctx.dp(4)
            })
            addView(clearSearchButton, FrameLayout.LayoutParams(ctx.dp(32), ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.END or Gravity.CENTER_VERTICAL))
        }
    }

    private fun createCategoryButton(
        label: String,
        descriptionRes: Int,
        selected: Boolean,
        action: () -> Unit
    ) = TextView(ctx).apply {
        gravity = Gravity.CENTER
        text = label
        textSize = 20f
        setTextColor(theme.keyTextColor)
        contentDescription = ctx.getString(descriptionRes)
        isSelected = selected
        isClickable = true
        isFocusable = true
        background = if (selected) {
            android.graphics.drawable.InsetDrawable(
                rounded(selectedBackgroundColor(), ctx.dp(16).toFloat()), ctx.dp(5)
            )
        } else {
            tabRipple()
        }
        setOnClickListener { action() }
    }

    private fun createBackspaceKey(): ImageKeyView {
        val appearance = KeyDef.Appearance.Image(
            src = R.drawable.ic_baseline_backspace_24,
            variant = KeyDef.Appearance.Variant.Alternative,
            border = KeyDef.Appearance.Border.Default,
            viewId = View.generateViewId()
        )
        return ImageKeyView(ctx, theme, appearance).apply {
            contentDescription = ctx.getString(R.string.backspace)
            swipeEnabled = false
            onGestureListener = null
            val action = SymAction(KeySym(FcitxKeyMapping.FcitxKey_BackSpace))
            val fire = { searchKeyboard.keyActionListener?.onKeyAction(action, KeyActionListener.Source.Keyboard) }
            setOnClickListener { fire() }
            repeatEnabled = true
            onRepeatListener = { fire() }
        }
    }

    private fun updateBackspaceIcon() {
        backspaceKey.img.setImageDrawable(
            KeyIconThemeStore.resolveDrawableObject(
                ctx, KeyIconIds.BACKSPACE, R.drawable.ic_baseline_backspace_24
            )
        )
    }

    private fun switchTo(type: SymbolCatalogType) {
        if (type == catalogType) return
        val target = if (type == SymbolCatalogType.Emoji) PickerWindow.Key.Emoji else PickerWindow.Key.Kaomoji
        keyActionListener.onKeyAction(
            KeyAction.PickerSwitchAction(target), KeyActionListener.Source.Keyboard
        )
    }

    private fun activateSearch() {
        if (searchActive) return
        searchActive = true
        topBar.layoutParams = topBar.layoutParams.apply { height = ctx.dp(TOP_BAR_HEIGHT_DP) }
        gridRecycler.layoutParams = (gridRecycler.layoutParams as LinearLayout.LayoutParams).apply {
            weight = EMOJI_SEARCH_GRID_WEIGHT
        }
        renderSearch()
        bottomBar.visibility = View.GONE
        subgroupRecycler.visibility = View.GONE
        bottomBar.removeView(searchBox)
        topBar.addView(searchBackButton, LinearLayout.LayoutParams(
            ctx.dp(CATEGORY_ICON_SIZE_DP), ViewGroup.LayoutParams.MATCH_PARENT
        ))
        searchBackButton.visibility = View.VISIBLE
        topBar.addView(searchBox, LinearLayout.LayoutParams(0, ctx.dp(SEARCH_BOX_HEIGHT_DP), 1f))
        rootLayout.removeView(searchKeyboard)
        rootLayout.addView(searchKeyboard, rootLayout.indexOfChild(gridRecycler) + 1, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        searchKeyboard.onReturnDrawableUpdate(R.drawable.ic_baseline_search_24)
        onSearchStateChanged(true)
        updateSearchReturnKeyIcon()
        searchField.requestFocus()
    }

    private fun deactivateSearch() {
        if (!searchActive) return
        searchActive = false
        topBar.layoutParams = topBar.layoutParams.apply { height = ctx.dp(SUBGROUP_BAR_HEIGHT_DP) }
        gridRecycler.layoutParams = (gridRecycler.layoutParams as LinearLayout.LayoutParams).apply {
            weight = 1f
        }
        rootLayout.removeView(searchKeyboard)
        bottomBar.visibility = View.VISIBLE
        topBar.removeView(searchBackButton)
        topBar.removeView(searchBox)
        searchBackButton.visibility = View.GONE
        bottomBar.addView(searchBox, bottomBar.childCount - 1,
            LinearLayout.LayoutParams(0, ctx.dp(SEARCH_BOX_HEIGHT_DP), 1f).apply {
                marginStart = ctx.dp(4)
                marginEnd = ctx.dp(4)
            })
        subgroupRecycler.visibility = View.VISIBLE
        renderSearch()
        updateItems()
        onSearchStateChanged(false)
    }

    private fun renderSearch() {
        val text = searchState.text
        clearSearchButton.visibility = if (text.isNotEmpty()) View.VISIBLE else View.GONE
        searchField.text = if (!searchActive) {
            text
        } else {
            val cursor = searchState.displayCursor.coerceIn(0, text.length)
            buildString(text.length + 1) {
                append(text, 0, cursor)
                append('|')
                append(text, cursor, text.length)
            }
        }
    }

    private fun rounded(color: Int, radius: Float) = GradientDrawable().apply {
        cornerRadius = radius
        setColor(color)
    }

    /** Draw a true circle inside the subgroup item bounds, even when the item is rectangular. */
    private fun circular(color: Int): Drawable = CircularDrawable(color, ctx.dp(2).toFloat())

    private fun selectedBackgroundColor(): Int =
        (theme.genericActiveBackgroundColor and 0x00ffffff) or (SELECTED_BACKGROUND_ALPHA shl 24)

    private fun tabRipple(): Drawable = RippleDrawable(
        ColorStateList.valueOf(theme.keyPressHighlightColor),
        null,
        rounded(Color.WHITE, ctx.dp(24).toFloat())
    )

    fun attach() {
        if (listeningForKeyIconTheme) return
        listeningForKeyIconTheme = true
        KeyIconThemeStore.addOnChangedListener(iconThemeListener)
    }

    fun detach() {
        if (searchActive) deactivateSearch()
        if (!listeningForKeyIconTheme) return
        listeningForKeyIconTheme = false
        KeyIconThemeStore.removeOnChangedListener(iconThemeListener)
    }

    fun refresh() {
        val selection = saveGroupSelection()
        val previousGroups = groups
        val previousSelectedGroupIndex = selectedGroupIndex
        val previousMultiLine = catalog.multiLine
        catalog = SymbolCatalogs.get(catalogType)
        updateGridColumns(gridRecycler.width)
        val catalogGroups = catalog.groups.mapNotNull { group ->
            val filtered = group.symbols.filter(policy::filter)
            if (filtered.isEmpty()) null else group.copy(symbols = filtered)
        }
        val recent = recentlyUsed.items.filter(policy::filter)
        val recentGroup = if (catalogType == SymbolCatalogType.Emoji) {
            SymbolGroup(
                ctx.getString(R.string.symbol_panel_recent),
                recent
            )
        } else {
            SymbolGroup(ctx.getString(R.string.symbol_panel_recent), recent)
        }
        val updatedGroups = listOf(recentGroup) + catalogGroups
        val updatedSelectedGroupIndex = selection?.indexIn(updatedGroups, hasRecent = true) ?: 0
        val updatedMultiLine = catalog.multiLine
        groups = updatedGroups
        selectedGroupIndex = updatedSelectedGroupIndex
        DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = previousGroups.size

            override fun getNewListSize() = updatedGroups.size

            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                if (oldItemPosition == 0 || newItemPosition == 0) {
                    return oldItemPosition == 0 && newItemPosition == 0
                }
                return previousGroups[oldItemPosition].names == updatedGroups[newItemPosition].names
            }

            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
                previousGroups[oldItemPosition] == updatedGroups[newItemPosition] &&
                    (oldItemPosition == previousSelectedGroupIndex) ==
                    (newItemPosition == updatedSelectedGroupIndex) &&
                    previousMultiLine == updatedMultiLine
        }).dispatchUpdatesTo(subgroupAdapter)
        updateItems()
    }

    private fun updateGridColumns(width: Int) {
        val availableWidth = width - gridRecycler.paddingLeft - gridRecycler.paddingRight
        gridLayoutManager.spanCount = if (catalog.multiLine || availableWidth <= 0) {
            emojiGridColumnCount(catalog.multiLine)
        } else {
            (availableWidth / ctx.dp(EMOJI_CELL_WIDTH_DP)).coerceIn(4, 16)
        }
    }

    fun scrollToTop() {
        subgroupRecycler.scrollToPosition(selectedGroupIndex)
        gridRecycler.scrollToPosition(0)
    }

    internal fun saveGroupSelection(): PickerGroupSelection? =
        PickerGroupSelection.capture(groups, selectedGroupIndex, hasRecent = true)

    internal fun restoreGroupSelection(selection: PickerGroupSelection) {
        selection.indexIn(groups, hasRecent = true)?.let(::selectGroup)
    }

    private fun selectGroup(index: Int) {
        if (index !in groups.indices || index == selectedGroupIndex) return
        val previousSelectedGroupIndex = selectedGroupIndex
        selectedGroupIndex = index
        if (searchState.text.isNotEmpty()) {
            searchState.clear()
            renderSearch()
        }
        updateItems()
        subgroupAdapter.notifyItemChanged(previousSelectedGroupIndex)
        subgroupAdapter.notifyItemChanged(index)
        subgroupRecycler.smoothScrollToPosition(index)
        gridRecycler.scrollToPosition(0)
    }

    private fun updateItems() {
        val query = searchState.text.trim()
        showingEmojiRecent = query.isEmpty() && catalogType == SymbolCatalogType.Emoji &&
            selectedGroupIndex == 0
        itemAdapter.items = if (query.isEmpty()) {
            if (showingEmojiRecent) {
                buildEmojiRecentSections(
                    groups.firstOrNull()?.symbols.orEmpty(),
                    groups.getOrNull(1),
                    recentEmojiCapacity(),
                    ctx.getString(R.string.symbol_panel_recent)
                )
            } else {
                groups.getOrNull(selectedGroupIndex)?.symbols.orEmpty().map {
                    EmojiGridItem.Symbol(it)
                }
            }
        } else {
            // The first group is history, which can contain entries from another catalog.
            searchEmojiCatalog(
                groups.drop(1), query, catalog.keywords, emojiSearchTerms,
                flagRegion = if (catalogType == SymbolCatalogType.Emoji) {
                    FlagEmoji.regionForLanguageTag(AppLanguage.currentLocaleTag(ctx))
                } else null,
                recentFlagRegion = CountryFlagHistory.shared.recentRegion
            )
                .map { EmojiGridItem.Symbol(it) }
        }
        gridRecycler.scrollToPosition(0)
    }

    private fun recentEmojiCapacity(): Int {
        val availableHeight = if (gridRecycler.height > 0) {
            gridRecycler.height - gridRecycler.paddingTop - gridRecycler.paddingBottom
        } else {
            gridItemHeightPx * MIN_VISIBLE_ROWS
        }
        return emojiRecentCellCapacity(
            gridLayoutManager.spanCount,
            availableHeight,
            gridItemHeightPx,
            ctx.dp(SECTION_HEADER_HEIGHT_DP)
        )
    }

    private fun commit(raw: String) {
        val text = policy.transform(raw)
        keyActionListener.onKeyAction(KeyAction.CommitAction(text), KeyActionListener.Source.Keyboard)
        if (catalogType == SymbolCatalogType.Emoji) {
            CountryFlagHistory.shared.remember(text)
        }
        recentlyUsed.insert(text)
        refresh()
    }

    private inner class SubgroupAdapter : RecyclerView.Adapter<SubgroupHolder>() {
        override fun getItemCount() = groups.size

        override fun getItemViewType(position: Int) = if (catalog.multiLine) 1 else 0

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SubgroupHolder {
            val multiLine = viewType == 1
            return SubgroupHolder(AutoScaleTextView(ctx).apply {
                gravity = Gravity.CENTER
                scaleMode = if (multiLine) AutoScaleTextView.Mode.None else AutoScaleTextView.Mode.Proportional
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (multiLine) 12f else 16f)
                includeFontPadding = false
                isSingleLine = true
                if (multiLine) {
                    minWidth = ctx.dp(52)
                    setPadding(ctx.dp(8), 0, ctx.dp(8), 0)
                }
                layoutParams = RecyclerView.LayoutParams(
                    if (multiLine) ViewGroup.LayoutParams.WRAP_CONTENT else ctx.dp(36),
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                isClickable = true
                isFocusable = true
            })
        }

        override fun onBindViewHolder(holder: SubgroupHolder, position: Int) = holder.bind(position)
    }

    private inner class SubgroupHolder(private val iconView: AutoScaleTextView) :
        RecyclerView.ViewHolder(iconView) {
        fun bind(position: Int) {
            val group = groups[position]
            val isRecent = position == 0
            val selected = position == selectedGroupIndex
            iconView.text = emojiSubgroupIcon(
                catalogType = catalogType,
                isRecent = isRecent,
                isFlagGroup = isFlagEmojiGroup(group.symbols),
                groupName = group.name,
                firstSymbol = group.symbols.firstOrNull()
            )
            iconView.contentDescription = group.name
            iconView.isSelected = selected
            iconView.setTextColor(theme.keyTextColor)
            iconView.background = if (selected) {
                circular(selectedBackgroundColor())
            } else {
                tabRipple()
            }
            iconView.setOnClickListener {
                this@SubgroupHolder.bindingAdapterPosition
                    .takeIf { it != RecyclerView.NO_POSITION }
                    ?.let(::selectGroup)
            }
        }
    }

    private inner class ItemAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        var items: List<EmojiGridItem> = emptyList()
            set(value) {
                val oldSize = field.size
                if (oldSize > 0) {
                    field = emptyList()
                    notifyItemRangeRemoved(0, oldSize)
                }
                field = value
                if (value.isNotEmpty()) notifyItemRangeInserted(0, value.size)
            }

        override fun getItemCount() = items.size

        override fun getItemViewType(position: Int): Int = when (items[position]) {
            is EmojiGridItem.Section -> VIEW_TYPE_SECTION
            is EmojiGridItem.Symbol -> VIEW_TYPE_SYMBOL
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            if (viewType == VIEW_TYPE_SECTION) {
                return SectionHolder(TextView(ctx).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(ctx.dp(10), 0, ctx.dp(10), 0)
                    setTextColor(theme.keyTextColor)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                    layoutParams = RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ctx.dp(SECTION_HEADER_HEIGHT_DP)
                    )
                })
            }
            val appearance = KeyDef.Appearance.Text(
                displayText = "",
                textSize = if (catalog.multiLine) textSize else maxOf(textSize, 26f),
                variant = KeyDef.Appearance.Variant.Normal,
                border = KeyDef.Appearance.Border.Off,
                margin = false
            )
            val keyView = TextKeyView(ctx, theme, appearance).apply {
                id = View.generateViewId()
                swipeEnabled = false
                onGestureListener = null
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    gridItemHeightPx
                )
            }
            return ItemHolder(keyView)
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val item = items[position]) {
                is EmojiGridItem.Section -> (holder as SectionHolder).bind(item)
                is EmojiGridItem.Symbol -> (holder as ItemHolder).bind(item.value)
            }
        }

    }

    private class SectionHolder(private val view: TextView) : RecyclerView.ViewHolder(view) {
        fun bind(section: EmojiGridItem.Section) {
            view.text = section.title
        }
    }

    private inner class ItemHolder(private val keyView: TextKeyView) :
        RecyclerView.ViewHolder(keyView) {
        fun bind(raw: String) {
            if (keyView.layoutParams.height != gridItemHeightPx) {
                keyView.layoutParams = keyView.layoutParams.apply { height = gridItemHeightPx }
            }
            keyView.mainText.text = policy.transform(raw)
            keyView.contentDescription = policy.transform(raw)
            keyView.mainText.setTextSize(
                TypedValue.COMPLEX_UNIT_SP,
                FontProviders.getFontSize(
                    "key_main_font",
                    if (catalog.multiLine) textSize else maxOf(textSize, 26f)
                )
            )
            keyView.mainText.setFontTypeFace("key_main_font")
            keyView.setOnClickListener { commit(raw) }
            val popup = policy.popup(raw)
            var showingPopup = false
            keyView.swipeEnabled = popup != null
            keyView.onGestureListener = if (popup == null) null else OnGestureListener { _, event ->
                when (event.type) {
                    GestureType.Down -> false
                    GestureType.Move -> {
                        if (showingPopup) {
                            popupActionListener.onPopupAction(
                                PopupAction.ChangeFocusAction(keyView.id, event.x, event.y)
                            )
                        }
                        false
                    }
                    GestureType.Up -> {
                        if (!showingPopup) false else {
                            showingPopup = false
                            if (!event.consumed) {
                                val trigger = PopupAction.TriggerAction(keyView.id)
                                popupActionListener.onPopupAction(trigger)
                                trigger.outAction?.let { action ->
                                    keyActionListener.onKeyAction(action, KeyActionListener.Source.Popup)
                                    val text = when (action) {
                                        is KeyAction.CommitAction -> action.text
                                        is KeyAction.FcitxKeyAction -> action.act
                                        else -> null
                                    }
                                    if (text != null) {
                                        recentlyUsed.insert(text)
                                        refresh()
                                    }
                                }
                            }
                            popupActionListener.onPopupAction(PopupAction.DismissAction(keyView.id))
                            keyView.parent?.requestDisallowInterceptTouchEvent(false)
                            true
                        }
                    }
                }
            }
            keyView.setOnLongClickListener {
                if (popup == null) return@setOnLongClickListener false
                showingPopup = true
                keyView.parent?.requestDisallowInterceptTouchEvent(true)
                keyView.updateBounds()
                popupActionListener.onPopupAction(
                    PopupAction.ShowKeyboardAction(keyView.id, popup, keyView.bounds)
                )
                false
            }
        }
    }
}

private class CircularDrawable(
    color: Int,
    private val inset: Float
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }

    override fun draw(canvas: Canvas) {
        val diameter = min(bounds.width(), bounds.height()).toFloat() - inset * 2f
        if (diameter <= 0f) return
        canvas.drawCircle(bounds.exactCenterX(), bounds.exactCenterY(), diameter / 2f, paint)
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
