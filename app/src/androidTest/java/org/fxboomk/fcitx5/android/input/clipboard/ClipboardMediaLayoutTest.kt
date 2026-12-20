/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.clipboard

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.testing.TestLifecycleOwner
import androidx.paging.PagingData
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FileOutputStream
import org.fxboomk.fcitx5.android.data.clipboard.db.ClipboardEntry
import org.fxboomk.fcitx5.android.data.theme.ThemePreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import splitties.dimensions.dp

class ClipboardMediaLayoutTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun switchingToMediaKeepsVisibleRowsAlignedWithoutScrolling() {
        val owner = TestLifecycleOwner(Lifecycle.State.RESUMED)
        val adapter = TestClipboardAdapter(context)
        val recyclerView = RecyclerView(context).apply {
            layoutManager = StaggeredGridLayoutManager(2, StaggeredGridLayoutManager.VERTICAL)
            itemAnimator = null
            this.adapter = adapter
        }
        val sourceBitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        val mediaFiles = (0 until 4).map { index ->
            File.createTempFile("clipboard-media-layout-$index-", ".png", context.cacheDir).also { file ->
                FileOutputStream(file).use { output ->
                    assertTrue("The test image must be writable", sourceBitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
                }
            }
        }
        sourceBitmap.recycle()
        val mediaEntries = mediaFiles.mapIndexed { index, file ->
            ClipboardEntry(
                id = index + 10,
                text = Uri.fromFile(file).toString(),
                type = "image/png"
            )
        }

        try {
            onMain {
                adapter.submitData(
                    owner.lifecycle,
                    PagingData.from(
                        listOf(
                            ClipboardEntry(id = 1, text = "old\n".repeat(16)),
                            ClipboardEntry(id = 2, text = "short"),
                            ClipboardEntry(id = 3, text = "old\n".repeat(8)),
                            ClipboardEntry(id = 4, text = "short")
                        )
                    )
                )
            }
            await("old clipboard entries must be laid out") {
                layout(recyclerView)
                adapter.itemCount == 4 && recyclerView.childCount == 4
            }

            onMain { adapter.submitData(owner.lifecycle, PagingData.from(mediaEntries)) }
            await("media clipboard entries must be laid out") {
                layout(recyclerView)
                adapter.itemCount == mediaEntries.size &&
                    mediaEntries.indices.all { position ->
                        val holder = recyclerView.findViewHolderForAdapterPosition(position)
                        holder is ClipboardAdapter.ViewHolder &&
                            holder.entryUi.preview.visibility == View.VISIBLE
                    }
            }

            onMain {
                layout(recyclerView)
                val holders = mediaEntries.indices.map { position ->
                    requireNotNull(recyclerView.findViewHolderForAdapterPosition(position))
                        as ClipboardAdapter.ViewHolder
                }
                assertAlignedRows(holders)
                assertTrue("Media entries must have equal card heights", holders.map { it.itemView.height }.distinct().size == 1)
            }
        } finally {
            onMain {
                recyclerView.adapter = null
                owner.currentState = Lifecycle.State.DESTROYED
            }
            mediaEntries.forEach { ClipboardAdapter.thumbnailCache.remove(it.text) }
            mediaFiles.forEach(File::delete)
        }
    }

    @Test
    fun changingVisibleMediaCardsRecomputesStaggeredSpansImmediately() {
        val owner = TestLifecycleOwner(Lifecycle.State.RESUMED)
        val adapter = TestClipboardAdapter(context)
        val recyclerView = RecyclerView(context).apply {
            layoutManager = StaggeredGridLayoutManager(2, StaggeredGridLayoutManager.VERTICAL)
            itemAnimator = null
            this.adapter = adapter
        }
        val entries = listOf(
            ClipboardEntry(id = 1, text = "old\n".repeat(16)),
            ClipboardEntry(id = 2, text = "short"),
            ClipboardEntry(id = 3, text = "old\n".repeat(8)),
            ClipboardEntry(id = 4, text = "short")
        )
        val preview = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)

        try {
            onMain { adapter.submitData(owner.lifecycle, PagingData.from(entries)) }
            await("clipboard cards must be laid out before the media update") {
                layout(recyclerView)
                adapter.itemCount == entries.size && recyclerView.childCount == entries.size
            }
            onMain {
                val holders = entries.indices.map { position ->
                    requireNotNull(recyclerView.findViewHolderForAdapterPosition(position))
                        as ClipboardAdapter.ViewHolder
                }
                holders.forEach { it.entryUi.setEntry("", pinned = false, previewBitmap = preview) }
                adapter.relayoutAfterEntryUpdate(holders.first())
                layout(recyclerView)
                assertAlignedRows(holders)
            }
        } finally {
            onMain {
                recyclerView.adapter = null
                owner.currentState = Lifecycle.State.DESTROYED
            }
            preview.recycle()
        }
    }

    private fun layout(recyclerView: RecyclerView) {
        val width = context.dp(320)
        val height = context.dp(400)
        recyclerView.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
        )
        recyclerView.layout(0, 0, width, height)
    }

    private fun await(message: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5_000
        do {
            var ready = false
            onMain { ready = condition() }
            if (ready) return
            SystemClock.sleep(50)
        } while (SystemClock.uptimeMillis() < deadline)
        onMain { assertTrue(message, condition()) }
    }

    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)

    private fun assertAlignedRows(holders: List<ClipboardAdapter.ViewHolder>) {
        assertEquals("The first row must share one top", holders[0].itemView.top, holders[1].itemView.top)
        assertEquals("The second row must share one top", holders[2].itemView.top, holders[3].itemView.top)
        assertEquals("The left column must stay stable", holders[0].itemView.left, holders[2].itemView.left)
        assertEquals("The right column must stay stable", holders[1].itemView.left, holders[3].itemView.left)
    }

    private class TestClipboardAdapter(context: Context) : ClipboardAdapter(
        ThemePreset.MaterialLight,
        context.dp(8).toFloat(),
        false
    ) {
        override fun onPaste(entry: ClipboardEntry) = Unit
        override fun onCopy(entry: ClipboardEntry) = Unit
        override fun onPin(id: Int) = Unit
        override fun onUnpin(id: Int) = Unit
        override fun onEdit(id: Int) = Unit
        override fun onShare(entry: ClipboardEntry) = Unit
        override fun onSplitText(text: String) = Unit
        override fun onSearch(query: String) = Unit
        override fun onDial(number: String) = Unit
        override fun onPasteContent(entry: ClipboardEntry) = false
        override fun onOpenFile(uri: Uri) = Unit
        override fun onOpenLink(uri: Uri) = Unit
        override fun onViewImage(uri: Uri) = Unit
        override fun onDelete(id: Int) = Unit
    }
}
