/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.keyboard

import android.content.Context
import android.content.MutableContextWrapper
import android.content.res.Configuration
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import androidx.core.view.allViews
import androidx.core.view.children
import androidx.test.platform.app.InstrumentationRegistry
import org.fxboomk.fcitx5.android.data.theme.ThemePreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import splitties.dimensions.dp

class NumberSymbolColumnLayoutTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun portraitKeepsOneColumnAndTheOriginalRowHeight() = onMain {
        val column = createColumn(orientedContext(Configuration.ORIENTATION_PORTRAIT))
        measureAndLayout(column)

        val scroll = scrollView(column)
        assertGrid(column, columns = 1, itemHeight = scroll.height / NumberSymbolColumnView.VisibleItemCount)
    }

    @Test
    fun landscapeUsesTwoColumnsAndFourDpTallerRows() = onMain {
        val column = createColumn(orientedContext(Configuration.ORIENTATION_LANDSCAPE))
        measureAndLayout(column)

        val scroll = scrollView(column)
        val itemHeight = scroll.height / NumberSymbolColumnView.VisibleItemCount + column.context.dp(4)
        assertGrid(column, columns = 2, itemHeight = itemHeight)
        val list = scroll.getChildAt(0) as ViewGroup
        assertEquals("Exercise the uneven-width split", 1, list.width % 2)
        assertEquals(list.getChildAt(0).right, list.getChildAt(1).left)
        assertEquals(list.width, list.getChildAt(1).right)
    }

    @Test
    fun landscapeFinalOddItemHasAReachableNinthRowWithoutAnExtraChild() = onMain {
        val column = createColumn(orientedContext(Configuration.ORIENTATION_LANDSCAPE))
        measureAndLayout(column)
        val scroll = scrollView(column)
        val list = scroll.getChildAt(0) as ViewGroup
        val items = list.children.filterIsInstance<TextKeyView>().toList()
        val itemHeight = scroll.height / NumberSymbolColumnView.VisibleItemCount + column.context.dp(4)

        assertEquals(17, list.childCount)
        assertEquals(17, items.size)
        assertEquals("~", items.last().mainText.text.toString())
        assertEquals(8 * itemHeight, items.last().top)
        assertEquals(9 * itemHeight, list.height)
        assertEquals(0, items.last().left)
        assertEquals(list.getChildAt(0).width, items.last().width)

        scroll.scrollTo(0, list.height)
        assertEquals(list.height - scroll.height, scroll.scrollY)
        assertTrue(items.last().top - scroll.scrollY >= 0)
        assertEquals(scroll.height, items.last().bottom - scroll.scrollY)
    }

    @Test
    fun theSameViewRemeasuresItsChildrenAfterOrientationChangesAtTheSameSize() = onMain {
        val wrapper = MutableContextWrapper(orientedContext(Configuration.ORIENTATION_PORTRAIT))
        val column = createColumn(wrapper)
        measureAndLayout(column)
        assertGrid(column, columns = 1, itemHeight = scrollView(column).height / NumberSymbolColumnView.VisibleItemCount)

        wrapper.baseContext = orientedContext(Configuration.ORIENTATION_LANDSCAPE)
        column.requestLayout()
        measureAndLayout(column)

        val itemHeight = scrollView(column).height / NumberSymbolColumnView.VisibleItemCount + wrapper.dp(4)
        assertGrid(column, columns = 2, itemHeight = itemHeight)

        wrapper.baseContext = orientedContext(Configuration.ORIENTATION_PORTRAIT)
        column.requestLayout()
        measureAndLayout(column)
        assertGrid(column, columns = 1, itemHeight = scrollView(column).height / NumberSymbolColumnView.VisibleItemCount)
    }

    private fun assertGrid(column: NumberSymbolColumnView, columns: Int, itemHeight: Int) {
        val list = scrollView(column).getChildAt(0) as ViewGroup
        val items = list.children.filterIsInstance<TextKeyView>().toList()
        assertEquals(NumberKeyboard.SymbolColumnItems.map { it.label }, items.map { it.mainText.text.toString() })
        assertEquals(items.size, list.childCount)
        assertEquals((items.size + columns - 1) / columns * itemHeight, list.measuredHeight)
        assertEquals(list.measuredHeight, list.height)
        items.forEachIndexed { index, item ->
            val row = index / columns
            val col = index % columns
            val expected = Rect(col * list.width / columns, row * itemHeight,
                (col + 1) * list.width / columns, (row + 1) * itemHeight)
            assertEquals("Bounds of symbol ${item.mainText.text}", expected,
                Rect(item.left, item.top, item.right, item.bottom))
            assertEquals(expected.width(), item.measuredWidth)
            assertEquals(itemHeight, item.measuredHeight)
        }
    }

    private fun orientedContext(orientation: Int): Context = context.createConfigurationContext(
        Configuration(context.resources.configuration).apply { this.orientation = orientation }
    )

    private fun createColumn(context: Context) = NumberSymbolColumnView(
        context, ThemePreset.MaterialLight, NumberKeyboard.SymbolColumnItems, 1f, 1f
    ) {}

    private fun scrollView(column: NumberSymbolColumnView) =
        column.allViews.filterIsInstance<ScrollView>().single()

    private fun measureAndLayout(column: NumberSymbolColumnView) {
        // An odd pixel width verifies that adjacent cells share one exact boundary.
        column.measure(
            View.MeasureSpec.makeMeasureSpec(301, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY)
        )
        column.layout(0, 0, column.measuredWidth, column.measuredHeight)
    }

    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)
}
