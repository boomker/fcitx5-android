/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.clipboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.util.LruCache
import android.util.Patterns
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.PopupMenu
import androidx.core.net.toUri
import androidx.paging.PagingDataAdapter
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.data.clipboard.ClipboardKeywords
import org.fxboomk.fcitx5.android.data.clipboard.db.ClipboardEntry
import org.fxboomk.fcitx5.android.data.theme.Theme
import org.fxboomk.fcitx5.android.utils.DeviceUtil
import org.fxboomk.fcitx5.android.utils.item
import org.fxboomk.fcitx5.android.utils.resolveClipboardUriFileName
import splitties.resources.styledColor
import timber.log.Timber
import kotlin.math.min

abstract class ClipboardAdapter(
    private val theme: Theme,
    private val entryRadius: Float,
    private val maskSensitive: Boolean
) : PagingDataAdapter<ClipboardEntry, ClipboardAdapter.ViewHolder>(diffCallback) {

    companion object {
        internal val thumbnailCache = object : LruCache<String, Bitmap>(24) {}
        private val cnMainlandMobilePattern = Regex("^1[3-9]\\d{9}$")

        private val diffCallback = object : DiffUtil.ItemCallback<ClipboardEntry>() {
            override fun areItemsTheSame(
                oldItem: ClipboardEntry,
                newItem: ClipboardEntry
            ): Boolean {
                return oldItem.id == newItem.id
            }

            override fun areContentsTheSame(
                oldItem: ClipboardEntry,
                newItem: ClipboardEntry
            ): Boolean {
                return oldItem == newItem
            }
        }

        /**
         * excerpt text to show on ClipboardEntryUi, to reduce render time of very long text
         * @param str text to excerpt
         * @param mask mask text content with "•"
         * @param lines max output lines
         * @param chars max chars per output line
         */
        fun excerptText(
            str: String,
            mask: Boolean = false,
            lines: Int = 4,
            chars: Int = 128
        ): String = buildString {
            val length = str.length
            var lineBreak = -1
            for (i in 1..lines) {
                val start = lineBreak + 1   // skip previous '\n'
                val excerptEnd = min(start + chars, length)
                lineBreak = str.indexOf('\n', start)
                if (lineBreak < 0) {
                    // no line breaks remaining, substring to end of text
                    if (mask) {
                        append(ClipboardEntry.BULLET.repeat(excerptEnd - start))
                    } else {
                        append(str.substring(start, excerptEnd))
                    }
                    break
                } else {
                    val end = min(excerptEnd, lineBreak)
                    // append one line exactly
                    if (mask) {
                        append(ClipboardEntry.BULLET.repeat(end - start))
                    } else {
                        appendLine(str.substring(start, end))
                    }
                }
            }
        }

        internal fun compactUriLabel(context: Context, entry: ClipboardEntry): String {
            if (entry.type.startsWith("image/")) return ""
            val uri = runCatching { Uri.parse(entry.text) }.getOrNull()
            val fileName = uri?.let { resolveClipboardUriFileName(context, it) }
            return if (fileName.isNullOrBlank()) {
                context.getString(R.string.clipboard_entry_file)
            } else {
                context.getString(R.string.clipboard_entry_file_named, fileName)
            }
        }

        internal fun imagePreviewKey(entry: ClipboardEntry): String? =
            if (entry.isUriEntry() && entry.type.startsWith("image/")) entry.text else null

        internal suspend fun loadImagePreview(context: Context, entry: ClipboardEntry): Bitmap? {
            if (!entry.isUriEntry() || !entry.type.startsWith("image/")) return null
            val originalUri = runCatching { Uri.parse(entry.text) }.getOrNull() ?: run {
                Timber.w("loadImagePreview: failed to parse URI from entry.text")
                return null
            }
            var uri = originalUri
            if (isExternalStorageProviderTreeUri(originalUri)) {
                extractFilePathFromTreeUri(originalUri)?.let { filePath ->
                    uri = Uri.parse("file://$filePath")
                }
            }

            return withContext(Dispatchers.IO) {
                repeat(3) { attempt ->
                    val bitmap = runCatching {
                        val resolver = context.contentResolver
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        resolver.openInputStream(uri)?.use { stream ->
                            BitmapFactory.decodeStream(stream, null, bounds)
                        }
                        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                            return@runCatching null
                        }
                        val options = BitmapFactory.Options().apply {
                            inSampleSize = calculateInSampleSize(
                                bounds.outWidth,
                                bounds.outHeight,
                                192,
                                192
                            )
                            inPreferredConfig = Bitmap.Config.RGB_565
                        }
                        resolver.openInputStream(uri)?.use { stream ->
                            BitmapFactory.decodeStream(stream, null, options)
                        }
                    }.getOrNull()
                    if (bitmap != null) return@withContext bitmap
                    if (attempt < 2) kotlinx.coroutines.delay(100L shl attempt)
                }
                Timber.w("Unable to load clipboard image preview: %s", originalUri)
                null
            }
        }

        private fun isExternalStorageProviderTreeUri(uri: Uri): Boolean =
            uri.authority == "com.android.externalstorage.documents" &&
                uri.path?.startsWith("/tree/") == true

        private fun extractFilePathFromTreeUri(treeUri: Uri): String? {
            val documentId = runCatching {
                DocumentsContract.getTreeDocumentId(treeUri)
            }.getOrNull() ?: return null
            val parts = documentId.split(":", limit = 2)
            if (parts.size != 2) return null
            val (volume, relativePath) = parts
            return if (volume.equals("primary", ignoreCase = true)) {
                if (relativePath.isBlank()) "/storage/emulated/0" else "/storage/emulated/0/$relativePath"
            } else {
                "/storage/$volume/$relativePath"
            }
        }

        private fun calculateInSampleSize(
            width: Int,
            height: Int,
            reqWidth: Int,
            reqHeight: Int
        ): Int {
            var sampleSize = 1
            var currentWidth = width
            var currentHeight = height
            while (currentHeight / 2 >= reqHeight && currentWidth / 2 >= reqWidth) {
                currentHeight /= 2
                currentWidth /= 2
                sampleSize *= 2
            }
            return sampleSize
        }
    }

    private var popupMenu: PopupMenu? = null
    private var extractedKeywordsPopup: ClipboardExtractPopup? = null

    class ViewHolder(val entryUi: ClipboardEntryUi) : RecyclerView.ViewHolder(entryUi.root) {
        var thumbnailJob: Job? = null
        var boundThumbnailKey: String? = null
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder =
        ViewHolder(ClipboardEntryUi(parent.context, theme, entryRadius))

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val entry = getItem(position) ?: return
        bindEntry(holder, entry, draggable = false)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun bindEntry(holder: ViewHolder, entry: ClipboardEntry, draggable: Boolean) {
        with(holder.entryUi) {
            val displayText = if (entry.isUriEntry()) {
                compactUriLabel(ctx, entry)
            } else {
                excerptText(entry.text, entry.sensitive && maskSensitive)
            }
            val linkUri = entry.openableLinkUri()
            val searchQuery = entry.searchableQuery()
            val dialNumber = entry.dialableCnMobileNumber()
            val splittableText = entry.splittableText()
            val thumbnailKey = imagePreviewKey(entry)
            val cachedThumbnail = thumbnailKey?.let { thumbnailCache.get(it) }
            holder.thumbnailJob?.cancel()
            holder.boundThumbnailKey = thumbnailKey
            setEntry(displayText, entry.pinned, cachedThumbnail)
            setDragHandleVisible(draggable)
            dragHandle.setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN && draggable) {
                    onStartDrag(holder)
                }
                draggable
            }
            if (thumbnailKey != null && cachedThumbnail == null) {
                holder.thumbnailJob = scope.launch {
                    val bitmap = loadImagePreview(ctx, entry)
                    if (bitmap != null) {
                        thumbnailCache.put(thumbnailKey, bitmap)
                    }
                    if (holder.boundThumbnailKey == thumbnailKey) {
                        holder.entryUi.setEntry(displayText, entry.pinned, bitmap)
                        holder.entryUi.setDragHandleVisible(draggable)
                        holder.itemView.post {
                            if (holder.boundThumbnailKey != thumbnailKey) return@post
                            relayoutAfterEntryUpdate(holder)
                        }
                    }
                }
            }
            root.setOnClickListener {
                if (entry.isUriEntry()) {
                    if (!onPasteContent(entry)) {
                        showEntryMenu(
                            anchor = root,
                            entry = entry,
                            linkUri = linkUri,
                            searchQuery = searchQuery,
                            dialNumber = dialNumber,
                            splittableText = splittableText
                        )
                    }
                } else {
                    onPaste(entry)
                }
            }
            root.setOnLongClickListener {
                showEntryMenu(
                    anchor = root,
                    entry = entry,
                    linkUri = linkUri,
                    searchQuery = searchQuery,
                    dialNumber = dialNumber,
                    splittableText = splittableText
                )
                true
            }
        }
    }

    internal fun relayoutAfterEntryUpdate(holder: ViewHolder) {
        holder.itemView.requestLayout()
        val recyclerView = holder.itemView.parent as? RecyclerView ?: return
        (recyclerView.layoutManager as? StaggeredGridLayoutManager)?.invalidateSpanAssignments()
    }

    private fun showEntryMenu(
        anchor: android.view.View,
        entry: ClipboardEntry,
        linkUri: Uri?,
        searchQuery: String?,
        dialNumber: String?,
        splittableText: String?
    ) {
        extractedKeywordsPopup?.dismiss()
        val popup = PopupMenu(anchor.context, anchor)
        val menu = popup.menu
        val iconTint = anchor.context.styledColor(android.R.attr.colorControlNormal)
        val isUriEntry = entry.isUriEntry()
        val imageUri = entry.viewableImageUri()
        val fileUri = if (isUriEntry) runCatching { Uri.parse(entry.text) }.getOrNull() else null

        if (entry.pinned) {
            menu.item(R.string.remove_from_favorites, R.drawable.ic_outline_push_pin_24, iconTint) {
                onUnpin(entry.id)
            }
        } else {
            menu.item(R.string.add_to_favorites, R.drawable.ic_baseline_push_pin_24, iconTint) {
                onPin(entry.id)
            }
        }
        if (splittableText != null) {
            menu.item(R.string.split_words, R.drawable.ic_baseline_spellcheck_24, iconTint) {
                onSplitText(splittableText)
            }
        }
        menu.item(R.string.share, R.drawable.ic_baseline_share_24, iconTint) {
            onShare(entry)
        }
        if (shouldShowUpload(entry)) {
            menu.item(R.string.upload, R.drawable.ic_baseline_send_24, iconTint) {
                onUpload(entry)
            }
        }
        val extractedKeywords = if (isUriEntry) emptyMap() else ClipboardKeywords.extract(entry.text)
        if (extractedKeywords.isNotEmpty()) {
            menu.item(R.string.clipboard_extract, R.drawable.ic_baseline_filter_list_24, iconTint) {
                popup.dismiss()
                extractedKeywordsPopup?.dismiss()
                lateinit var extractPopup: ClipboardExtractPopup
                extractPopup = ClipboardExtractPopup(
                    anchor,
                    entry,
                    extractedKeywords,
                    theme,
                    maskSensitive,
                    onPaste = ::onPaste,
                    onCopy = ::onCopy,
                    onDismiss = {
                        if (extractedKeywordsPopup === extractPopup) extractedKeywordsPopup = null
                    }
                )
                extractedKeywordsPopup = extractPopup
                if (!extractPopup.show()) extractedKeywordsPopup = null
            }
        }
        if (searchQuery != null) {
            menu.item(R.string.search, R.drawable.ic_baseline_search_24, iconTint) {
                onSearch(searchQuery)
            }
        }
        if (imageUri == null && fileUri != null) {
            menu.item(R.string.open_link, R.drawable.ic_baseline_language_24, iconTint) {
                onOpenFile(fileUri)
            }
        }
        imageUri?.let { uri ->
            menu.item(R.string.view_image, R.drawable.ic_baseline_image_24, iconTint) {
                onViewImage(uri)
            }
        }
        if (linkUri != null) {
            menu.item(R.string.open_link, R.drawable.ic_baseline_language_24, iconTint) {
                onOpenLink(linkUri)
            }
        }
        if (dialNumber != null) {
            menu.item(R.string.dial, R.drawable.ic_baseline_call_24, iconTint) {
                onDial(dialNumber)
            }
        }
        menu.item(R.string.delete, R.drawable.ic_baseline_delete_24, iconTint) {
            onDelete(entry.id)
        }
        if (!isUriEntry) {
            menu.item(R.string.edit, R.drawable.ic_baseline_edit_24, iconTint) {
                onEdit(entry.id)
            }
        }
        menu.item(R.string.copy, R.drawable.ic_baseline_content_copy_24, iconTint) {
            onCopy(entry)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !DeviceUtil.isSamsungOneUI && !DeviceUtil.isFlyme) {
            popup.setForceShowIcon(true)
        }
        popup.setOnDismissListener {
            if (it === popupMenu) popupMenu = null
        }
        popupMenu?.dismiss()
        popupMenu = popup
        popup.show()
    }

    override fun onViewRecycled(holder: ViewHolder) {
        holder.thumbnailJob?.cancel()
        holder.thumbnailJob = null
        holder.boundThumbnailKey = null
        super.onViewRecycled(holder)
    }

    fun getEntryAt(position: Int) = getItem(position)

    /** Favorites keep a complete, mutable list so dragging also works across page boundaries. */
    inner class FavoritesAdapter : RecyclerView.Adapter<ViewHolder>() {
        private var entries = mutableListOf<ClipboardEntry>()
        private var dragging = false
        private var orderChanged = false

        init {
            setHasStableIds(true)
        }

        override fun getItemCount(): Int = entries.size

        override fun getItemId(position: Int): Long = entries[position].id.toLong()

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder =
            this@ClipboardAdapter.onCreateViewHolder(parent, viewType)

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            bindEntry(holder, entries[position], draggable = true)
        }

        override fun onViewRecycled(holder: ViewHolder) {
            this@ClipboardAdapter.onViewRecycled(holder)
        }

        fun getEntryAt(position: Int): ClipboardEntry? = entries.getOrNull(position)

        fun submitEntries(updated: List<ClipboardEntry>) {
            if (dragging) return
            val previous = entries
            val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
                override fun getOldListSize() = previous.size
                override fun getNewListSize() = updated.size
                override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int) =
                    previous[oldItemPosition].id == updated[newItemPosition].id
                override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int) =
                    previous[oldItemPosition] == updated[newItemPosition]
            })
            entries = updated.toMutableList()
            diff.dispatchUpdatesTo(this)
        }

        fun beginDrag() {
            dragging = true
            orderChanged = false
        }

        fun move(from: Int, to: Int): Boolean {
            if (!dragging || from !in entries.indices || to !in entries.indices || from == to) return false
            entries.add(to, entries.removeAt(from))
            orderChanged = true
            notifyItemMoved(from, to)
            return true
        }

        fun changedOrder(): List<Int>? = if (orderChanged) entries.map { it.id } else null

        fun finishDrag(updated: List<ClipboardEntry>) {
            dragging = false
            orderChanged = false
            submitEntries(updated)
        }
    }

    fun onDetached() {
        scope.cancel()
        popupMenu?.dismiss()
        popupMenu = null
        extractedKeywordsPopup?.dismiss()
        extractedKeywordsPopup = null
    }

    abstract fun onPaste(entry: ClipboardEntry)

    abstract fun onCopy(entry: ClipboardEntry)

    abstract fun onPin(id: Int)

    abstract fun onUnpin(id: Int)

    open fun onStartDrag(holder: ViewHolder) = Unit

    abstract fun onEdit(id: Int)

    abstract fun onShare(entry: ClipboardEntry)

    open fun shouldShowUpload(entry: ClipboardEntry): Boolean = false

    open fun onUpload(entry: ClipboardEntry) = Unit

    abstract fun onSplitText(text: String)

    abstract fun onSearch(query: String)

    abstract fun onDial(number: String)

    abstract fun onPasteContent(entry: ClipboardEntry): Boolean

    abstract fun onOpenFile(uri: Uri)

    abstract fun onOpenLink(uri: Uri)

    abstract fun onViewImage(uri: Uri)

    abstract fun onDelete(id: Int)

    private fun ClipboardEntry.openableLinkUri(): Uri? {
        if (isUriEntry()) return null
        val raw = text.trim()
        if (raw.isEmpty()) return null
        val direct = runCatching { raw.toUri() }.getOrNull()
        if (direct != null &&
            direct.scheme?.lowercase() in setOf("http", "https") &&
            !direct.host.isNullOrBlank()
        ) {
            return direct
        }
        return if (!raw.contains('\n') && Patterns.WEB_URL.matcher(raw).matches()) {
            "https://$raw".toUri()
        } else {
            null
        }
    }

    private fun ClipboardEntry.searchableQuery(): String? {
        if (isUriEntry()) return null
        val raw = text.trim()
        return raw.takeIf { it.isNotEmpty() }
    }

    private fun ClipboardEntry.splittableText(): String? {
        if (isUriEntry()) return null
        val raw = text.trim()
        return raw.takeIf { it.length > 10 }
    }

    private fun ClipboardEntry.dialableCnMobileNumber(): String? {
        if (isUriEntry()) return null
        val raw = text.trim()
        if (raw.isEmpty() || raw.contains('\n')) return null
        val compact = raw
            .replace(" ", "")
            .replace("-", "")
            .replace("(", "")
            .replace(")", "")
            .replace("（", "")
            .replace("）", "")
        val normalized = when {
            compact.startsWith("+86") -> compact.removePrefix("+86")
            compact.startsWith("86") && compact.length > 11 -> compact.removePrefix("86")
            else -> compact
        }
        if (!normalized.all { it.isDigit() }) return null
        return normalized.takeIf { cnMainlandMobilePattern.matches(it) }
    }

    private fun ClipboardEntry.viewableImageUri(): Uri? {
        if (!isUriEntry() || !type.startsWith("image/")) return null
        return runCatching { Uri.parse(text) }.getOrNull()
    }

}
