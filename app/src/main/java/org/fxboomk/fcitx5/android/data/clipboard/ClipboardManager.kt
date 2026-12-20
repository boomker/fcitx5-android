/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.data.clipboard

import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import androidx.annotation.Keep
import androidx.room.Room
import androidx.room.withTransaction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.fxboomk.fcitx5.android.data.clipboard.db.ClipboardDao
import org.fxboomk.fcitx5.android.data.clipboard.db.ClipboardDatabase
import org.fxboomk.fcitx5.android.data.clipboard.db.ClipboardEntry
import org.fxboomk.fcitx5.android.data.prefs.AppPrefs
import org.fxboomk.fcitx5.android.data.prefs.ManagedPreference
import org.fxboomk.fcitx5.android.utils.ClipboardSourceDeletionTarget
import org.fxboomk.fcitx5.android.utils.ClipboardUriStore.deleteClipboardCacheFile
import org.fxboomk.fcitx5.android.utils.ClipboardUriStore.deleteClipboardSourceFile
import org.fxboomk.fcitx5.android.utils.ClipboardUriStore.normalizeClipboardText
import org.fxboomk.fcitx5.android.utils.ClipboardUriStore.originalClipboardTextOrEmpty
import org.fxboomk.fcitx5.android.utils.ClipboardUriStore.stageForCommit
import org.fxboomk.fcitx5.android.utils.ClipboardUriStore.toClipboardUriOrNull
import org.fxboomk.fcitx5.android.utils.WeakHashSet
import org.fxboomk.fcitx5.android.utils.appContext
import org.fxboomk.fcitx5.android.utils.clipboardManager
import org.fxboomk.fcitx5.android.utils.resolveClipboardUriFileName
import timber.log.Timber

object ClipboardManager : ClipboardManager.OnPrimaryClipChangedListener,
    CoroutineScope by CoroutineScope(SupervisorJob() + Dispatchers.Default) {
    private lateinit var clbDb: ClipboardDatabase
    private lateinit var clbDao: ClipboardDao

    fun interface OnClipboardUpdateListener {
        fun onUpdate(entry: ClipboardEntry)
    }

    private val clipboardManager = appContext.clipboardManager

    private val mutex = Mutex()

    var itemCount: Int = 0
        private set

    private suspend fun updateItemCount() {
        itemCount = clbDao.itemCount()
    }

    private val onUpdateListeners = WeakHashSet<OnClipboardUpdateListener>()

    var transformer: ((String) -> String)? = null

    fun addOnUpdateListener(listener: OnClipboardUpdateListener) {
        onUpdateListeners.add(listener)
    }

    fun removeOnUpdateListener(listener: OnClipboardUpdateListener) {
        onUpdateListeners.remove(listener)
    }

    private val enabledPref = AppPrefs.getInstance().clipboard.clipboardListening

    @Keep
    private val enabledListener = ManagedPreference.OnChangeListener<Boolean> { _, value ->
        if (value) {
            clipboardManager.addPrimaryClipChangedListener(this)
        } else {
            clipboardManager.removePrimaryClipChangedListener(this)
        }
    }

    private val localLimitPref = AppPrefs.getInstance().clipboard.clipboardHistoryLimitLocal
    private val remoteLimitPref = AppPrefs.getInstance().clipboard.clipboardHistoryLimitRemote
    private val mediaLimitPref = AppPrefs.getInstance().clipboard.clipboardHistoryLimitMedia

    @Keep
    private val limitListener = ManagedPreference.OnChangeListener<Int> { _, _ ->
        launch {
            mutex.withLock {
                val trimmed = clbDb.withTransaction { removeOutdated() }
                deleteClipboardCacheCopies(trimmed)
            }
        }
    }

    var lastEntry: ClipboardEntry? = null

    private fun updateLastEntry(entry: ClipboardEntry) {
        lastEntry = entry
        onUpdateListeners.forEach { it.onUpdate(entry) }
    }

    private fun normalizeEntry(entry: ClipboardEntry): ClipboardEntry {
        if (entry.text.startsWith("content://") || entry.text.startsWith("file://")) {
            // For URI entries (like clipboard images), try to stage the content
            // so we have a local copy with proper permissions
            val staged = normalizeClipboardText(appContext, entry.text)
            return if (staged == entry.text) {
                // Staging failed - check if this is an ExternalStorageProvider tree URI
                // that we can handle by extracting the file path directly
                val treeUri = entry.text.toClipboardUriOrNull()
                if (treeUri != null && isExternalStorageProviderTreeUri(treeUri)) {
                    val filePath = extractFilePathFromTreeUri(treeUri)
                    if (filePath != null) {
                        val stagedFromPath = normalizeClipboardText(appContext, "file://$filePath")
                        if (stagedFromPath != entry.text && !stagedFromPath.startsWith("content://com.android.externalstorage")) {
                            return entry.copy(text = stagedFromPath)
                        }
                    }
                }
                // Staging failed or returned same URI, keep original
                entry
            } else {
                // Staging succeeded, use FileProvider URI
                entry.copy(text = staged)
            }
        }
        val normalizedText = normalizeClipboardText(appContext, entry.text)
        val normalizedOriginalText = when {
            entry.originalText.isNotEmpty() -> entry.originalText
            normalizedText == entry.text -> ""
            else -> originalClipboardTextOrEmpty(entry.text, normalizedText)
        }
        return if (normalizedText == entry.text && normalizedOriginalText == entry.originalText) {
            entry
        } else {
            entry.copy(text = normalizedText, originalText = normalizedOriginalText)
        }
    }

    private fun isExternalStorageProviderTreeUri(uri: Uri): Boolean {
        return uri.authority == "com.android.externalstorage.documents" &&
                uri.path?.startsWith("/tree/") == true
    }

    private fun extractFilePathFromTreeUri(treeUri: Uri): String? {
        // Tree URI format: content://com.android.externalstorage.documents/tree/primary%3ADownload%2FFcitx5-clipboard/document/primary%3ADownload%2FFcitx5-clipboard%2FImage.png
        // Document ID format: primary:Download/Fcitx5-clipboard/Image.png
        val documentId = try {
            DocumentsContract.getTreeDocumentId(treeUri)
        } catch (e: Exception) {
            Timber.w("Failed to get document ID from tree URI: $treeUri")
            return null
        }
        val parts = documentId.split(":", limit = 2)
        if (parts.size != 2) return null
        val (volume, relativePath) = parts[0] to parts[1]
        return when {
            volume.equals("primary", ignoreCase = true) -> {
                if (relativePath.isBlank()) {
                    "/storage/emulated/0"
                } else {
                    "/storage/emulated/0/$relativePath"
                }
            }
            else -> "/storage/$volume/$relativePath"
        }
    }

    private suspend fun insertOrUpdateEntry(
        entry: ClipboardEntry,
        notifyListeners: Boolean
    ): ClipboardEntry {
        val normalizedEntry = normalizeEntry(entry)
        if (normalizedEntry.text.isBlank()) return normalizedEntry
        return try {
            saveKeywords(normalizedEntry)
            clbDao.find(normalizedEntry.text, normalizedEntry.sensitive, normalizedEntry.source)?.let {
                val updated = it.copy(
                    timestamp = normalizedEntry.timestamp,
                    originalText = normalizedEntry.originalText,
                    originalRootUri = normalizedEntry.originalRootUri,
                    type = normalizedEntry.type
                )
                if (notifyListeners) {
                    updateLastEntry(updated)
                }
                clbDao.updateTime(it.id, normalizedEntry.timestamp)
                updated
            } ?: run {
                val (insertedEntry, trimmed) = clbDb.withTransaction {
                    val rowId = clbDao.insert(normalizedEntry)
                    val trimmedMedia = removeOutdated()
                    // new entry can be deleted immediately if clipboard limit == 0
                    (clbDao.get(rowId) ?: normalizedEntry) to trimmedMedia
                }
                deleteClipboardCacheCopies(trimmed)
                if (notifyListeners) {
                    updateLastEntry(insertedEntry)
                }
                updateItemCount()
                insertedEntry
            }
        } catch (exception: Exception) {
            Timber.w("Failed to update clipboard database: $exception")
            if (notifyListeners) {
                updateLastEntry(normalizedEntry)
            }
            normalizedEntry
        }
    }

    fun init(context: Context) {
        clbDb = Room
            .databaseBuilder(context, ClipboardDatabase::class.java, "clbdb")
            // allow wipe the database instead of crashing when downgrade
            .fallbackToDestructiveMigrationOnDowngrade(dropAllTables = true)
            .build()
        clbDao = clbDb.clipboardDao()
        enabledListener.onChange(enabledPref.key, enabledPref.getValue())
        enabledPref.registerOnChangeListener(enabledListener)
        limitListener.onChange(localLimitPref.key, localLimitPref.getValue())
        localLimitPref.registerOnChangeListener(limitListener)
        remoteLimitPref.registerOnChangeListener(limitListener)
        mediaLimitPref.registerOnChangeListener(limitListener)
        launch { updateItemCount() }
    }

    suspend fun get(id: Int) = clbDao.get(id)

    suspend fun haveUnpinned(category: ClipboardCategory) = when (category) {
        ClipboardCategory.Keywords -> clbDao.haveUnpinnedTextEntriesBySource(ClipboardKeywords.SOURCE)
        ClipboardCategory.All -> clbDao.findUnpinnedIds().isNotEmpty()
        ClipboardCategory.Favorites -> false
        ClipboardCategory.Local -> clbDao.haveUnpinnedTextEntriesBySource(ClipboardEntry.SOURCE_LOCAL)
        ClipboardCategory.Remote -> clbDao.haveUnpinnedTextEntriesBySource(ClipboardEntry.SOURCE_REMOTE)
        ClipboardCategory.Media -> clbDao.haveUnpinnedMediaEntries()
    }

    fun allEntries() = clbDao.allEntries()

    fun keywordEntries() = clbDao.textEntriesBySource(ClipboardKeywords.SOURCE)

    private suspend fun saveKeywords(entry: ClipboardEntry) {
        if (entry.isUriEntry() || entry.source == ClipboardKeywords.SOURCE) return
        val keywords = ClipboardKeywords.extract(entry.text).values.flatten().distinct()
        if (keywords.isEmpty()) return
        clbDb.withTransaction {
            keywords.forEach { text ->
                val existing = clbDao.find(text, entry.sensitive, ClipboardKeywords.SOURCE)
                if (existing != null) {
                    clbDao.updateTime(existing.id, entry.timestamp)
                } else {
                    clbDao.insert(ClipboardEntry(text = text, timestamp = entry.timestamp,
                        source = ClipboardKeywords.SOURCE, sensitive = entry.sensitive))
                }
            }
            trimOutdatedEntries(clbDao.getAllUnpinnedTextEntriesBySource(ClipboardKeywords.SOURCE), localLimitPref.getValue())
        }
        updateItemCount()
    }

    fun favoriteEntries() = clbDao.favoriteEntries()

    fun observeFavoriteEntries() = clbDao.observeFavoriteEntries()

    suspend fun getFavoriteEntries() = clbDao.getFavoriteEntries()

    suspend fun exportPhrases(): List<String> =
        clbDao.getFavoriteTextEntries().map { it.text }.filter { it.isNotBlank() }.distinct()

    /** Merge a validated text file without touching the system clipboard or existing favorites. */
    suspend fun importPhrases(phrases: List<String>): Int {
        val texts = PhraseTransfer.validate(phrases)
        return mutex.withLock {
            val imported = clbDb.withTransaction {
                val favorites = clbDao.getFavoriteTextEntries().mapTo(mutableSetOf()) { it.text }
                val timestamp = System.currentTimeMillis()
                val firstOrder = clbDao.maxFavoriteOrder() + texts.size
                var added = 0
                texts.forEachIndexed { index, text ->
                    if (favorites.add(text)) {
                        val existing = clbDao.find(text, sensitive = false, source = ClipboardEntry.SOURCE_LOCAL)
                        if (existing != null) {
                            clbDao.updatePinStatus(existing.id, true)
                            clbDao.updateTime(existing.id, timestamp - index)
                            clbDao.updateFavoriteOrder(existing.id, firstOrder - index)
                        } else {
                            clbDao.insert(ClipboardEntry(
                                text = text,
                                pinned = true,
                                timestamp = timestamp - index,
                                favoriteOrder = firstOrder - index
                            ))
                        }
                        added++
                    }
                }
                added
            }
            updateItemCount()
            imported
        }
    }

    fun localTextEntries() = clbDao.textEntriesBySource(ClipboardEntry.SOURCE_LOCAL)

    fun remoteTextEntries() = clbDao.textEntriesBySource(ClipboardEntry.SOURCE_REMOTE)

    fun mediaEntries() = clbDao.mediaEntries()

    suspend fun search(
        query: String,
        category: ClipboardSearchCategory = ClipboardSearchCategory.Local,
        fallbackFromLocalToAll: Boolean = true
    ): ClipboardSearchResult = searchClipboardEntries(
        query = query,
        category = category,
        fallbackFromLocalToAll = fallbackFromLocalToAll,
        searchCategory = { target, normalizedQuery ->
            when (target) {
                ClipboardSearchCategory.Keywords -> clbDao.searchTextEntriesBySource(ClipboardKeywords.SOURCE, normalizedQuery)
                ClipboardSearchCategory.All -> mergeClipboardSearchEntries(
                    textEntries = clbDao.searchTextEntries(normalizedQuery),
                    mediaEntries = searchMediaEntries(
                        clbDao.getAllMediaEntries(),
                        normalizedQuery,
                        ::resolveMediaFileName
                    )
                )
                ClipboardSearchCategory.Favorites -> clbDao.searchFavoriteTextEntries(normalizedQuery)
                ClipboardSearchCategory.Local -> clbDao.searchTextEntriesBySource(
                    ClipboardEntry.SOURCE_LOCAL,
                    normalizedQuery
                )
                ClipboardSearchCategory.Remote -> clbDao.searchTextEntriesBySource(
                    ClipboardEntry.SOURCE_REMOTE,
                    normalizedQuery
                )
                ClipboardSearchCategory.Media -> searchMediaEntries(
                    clbDao.getAllMediaEntries(),
                    normalizedQuery,
                    ::resolveMediaFileName
                )
            }
        }
    )

    private fun resolveMediaFileName(entry: ClipboardEntry): String? =
        runCatching { Uri.parse(entry.text) }.getOrNull()
            ?.let { resolveClipboardUriFileName(appContext, it) }

    suspend fun pin(id: Int) {
        mutex.withLock {
            clbDb.withTransaction {
                val entry = clbDao.get(id) ?: return@withTransaction
                if (!entry.pinned) {
                    val order = clbDao.maxFavoriteOrder() + 1
                    clbDao.updatePinStatus(id, true)
                    clbDao.updateFavoriteOrder(id, order)
                }
            }
        }
    }

    suspend fun reorderFavorites(ids: List<Int>) = mutex.withLock {
        clbDb.withTransaction {
            val current = clbDao.getFavoriteEntries().associateBy { it.id }
            // A clipboard update can add or remove favorites during the drag.
            val requested = ids.toSet()
            val entries = ids.distinct().mapNotNull { current[it] } +
                current.values.filter { it.id !in requested }
            entries.forEachIndexed { index, entry ->
                clbDao.updateFavoriteOrder(entry.id, (entries.size - index).toLong())
            }
        }
    }

    /** Save an explicit text selection as a local favorite without replacing the system clipboard. */
    suspend fun addFavoriteText(text: String): ClipboardEntry? {
        if (text.isBlank()) return null
        return mutex.withLock {
            val entry = clbDb.withTransaction {
                val timestamp = System.currentTimeMillis()
                val existing = clbDao.find(text, sensitive = false, source = ClipboardEntry.SOURCE_LOCAL)
                if (existing != null) {
                    val order = if (existing.pinned) existing.favoriteOrder else clbDao.maxFavoriteOrder() + 1
                    clbDao.updatePinStatus(existing.id, true)
                    clbDao.updateTime(existing.id, timestamp)
                    clbDao.updateFavoriteOrder(existing.id, order)
                    existing.copy(pinned = true, timestamp = timestamp, favoriteOrder = order)
                } else {
                    // Pin at insertion so a zero local-history limit cannot trim the selection.
                    val rowId = clbDao.insert(ClipboardEntry(
                        text = text,
                        pinned = true,
                        timestamp = timestamp,
                        favoriteOrder = clbDao.maxFavoriteOrder() + 1
                    ))
                    checkNotNull(clbDao.get(rowId))
                }
            }
            updateItemCount()
            entry
        }
    }

    suspend fun unpin(id: Int) {
        mutex.withLock {
            val trimmed = clbDb.withTransaction {
                clbDao.updatePinStatus(id, false)
                removeOutdated()
            }
            deleteClipboardCacheCopies(trimmed)
        }
    }

    suspend fun markUsed(id: Int, timestamp: Long = System.currentTimeMillis()) {
        clbDao.updateTime(id, timestamp)
    }

    suspend fun updateText(id: Int, text: String) {
        lastEntry?.let {
            if (id == it.id) updateLastEntry(it.copy(text = text))
        }
        clbDao.updateText(id, text)
    }

    suspend fun delete(id: Int) {
        clbDao.markAsDeleted(id)
        updateItemCount()
    }

    suspend fun deleteAll(category: ClipboardCategory, skipPinned: Boolean = true): IntArray {
        val ids = when (category) {
            ClipboardCategory.Keywords -> {
                if (skipPinned) clbDao.findUnpinnedTextEntryIdsBySource(ClipboardKeywords.SOURCE)
                else clbDao.findAllTextEntryIdsBySource(ClipboardKeywords.SOURCE)
            }
            ClipboardCategory.All -> {
                if (skipPinned) {
                    clbDao.findUnpinnedIds()
                } else {
                    clbDao.findAllIds()
                }
            }

            ClipboardCategory.Favorites -> {
                if (skipPinned) {
                    intArrayOf()
                } else {
                    clbDao.findPinnedIds()
                }
            }

            ClipboardCategory.Local -> {
                if (skipPinned) {
                    clbDao.findUnpinnedTextEntryIdsBySource(ClipboardEntry.SOURCE_LOCAL)
                } else {
                    clbDao.findAllTextEntryIdsBySource(ClipboardEntry.SOURCE_LOCAL)
                }
            }

            ClipboardCategory.Remote -> {
                if (skipPinned) {
                    clbDao.findUnpinnedTextEntryIdsBySource(ClipboardEntry.SOURCE_REMOTE)
                } else {
                    clbDao.findAllTextEntryIdsBySource(ClipboardEntry.SOURCE_REMOTE)
                }
            }

            ClipboardCategory.Media -> {
                if (skipPinned) {
                    clbDao.findUnpinnedMediaEntryIds()
                } else {
                    clbDao.findAllMediaEntryIds()
                }
            }
        }
        if (ids.isNotEmpty()) {
            clbDao.markAsDeleted(*ids)
            updateItemCount()
        }
        return ids
    }

    suspend fun mediaDeletionTargets(skipPinned: Boolean): Map<Int, ClipboardSourceDeletionTarget> {
        val entries = if (skipPinned) {
            clbDao.getAllUnpinnedMediaEntries()
        } else {
            clbDao.getAllMediaEntries()
        }
        return entries.mapNotNull { entry ->
            entry.remoteMediaDeletionSource()?.let { entry.id to it }
        }.toMap()
    }

    suspend fun remoteMediaSuppressionContent(id: Int): String? {
        return clbDao.get(id)?.remoteMediaSuppressionContent()
    }

    suspend fun remoteMediaSuppressionContents(skipPinned: Boolean): List<String> {
        val entries = if (skipPinned) {
            clbDao.getAllUnpinnedMediaEntries()
        } else {
            clbDao.getAllMediaEntries()
        }
        return entries.mapNotNull { it.remoteMediaSuppressionContent() }.distinct()
    }

    suspend fun undoDelete(vararg ids: Int) {
        clbDao.undoDelete(*ids)
        updateItemCount()
    }

    suspend fun realDelete() {
        mutex.withLock {
            val deleted = clbDb.withTransaction {
                val entries = clbDao.getDeletedMediaEntries()
                clbDao.realDelete()
                entries
            }
            deleteClipboardCacheCopies(deleted.map { it.text })
        }
    }

    suspend fun nukeTable() {
        withContext(coroutineContext) {
            mutex.withLock {
                val uris = clbDao.getMediaUrisIncludingDeleted()
                clbDb.clearAllTables()
                updateItemCount()
                deleteClipboardCacheCopies(uris)
            }
        }
    }

    suspend fun importRemoteEntry(
        text: String,
        originalText: String = "",
        originalRootUri: String = "",
        type: String = android.content.ClipDescription.MIMETYPE_TEXT_PLAIN,
        timestamp: Long = System.currentTimeMillis(),
        sensitive: Boolean = false,
        notifyListeners: Boolean = false
    ): ClipboardEntry? {
        if (text.isBlank()) return null
        return mutex.withLock {
            insertOrUpdateEntry(
                ClipboardEntry(
                    text = text,
                    originalText = originalText,
                    originalRootUri = originalRootUri,
                    timestamp = timestamp,
                    type = type,
                    source = ClipboardEntry.SOURCE_REMOTE,
                    sensitive = sensitive
                ),
                notifyListeners = notifyListeners
            )
        }
    }

    private var lastClipTimestamp = -1L
    private var lastClipHash = 0

    override fun onPrimaryClipChanged() {
        val clip = clipboardManager.primaryClip ?: return
        /**
         * skip duplicate ClipData
         * https://developer.android.com/reference/android/content/ClipboardManager.OnPrimaryClipChangedListener#onPrimaryClipChanged()
         */
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val timestamp = clip.description.timestamp
            if (timestamp == lastClipTimestamp) return
            lastClipTimestamp = timestamp
        } else {
            val timestamp = System.currentTimeMillis()
            val hash = clip.hashCode()
            if (timestamp - lastClipTimestamp < 100L && hash == lastClipHash) return
            lastClipTimestamp = timestamp
            lastClipHash = hash
        }
        launch {
            mutex.withLock {
                val entry = ClipboardEntry.fromClipData(clip, transformer) ?: return@withLock
                // For URI entries (clipboard images), try to stage the content immediately
                // while we have clipboard permission, so we have a local copy
                var finalEntry = entry
                if (entry.isUriEntry() && entry.type.startsWith("image/")) {
                    val staged = stageForCommit(appContext, entry.text.toClipboardUriOrNull()!!)
                    if (staged != null) {
                        finalEntry = entry.copy(text = staged.uri.toString())
                        Timber.d("Staged clipboard image to local file: ${staged.uri}")
                    } else {
                        Timber.w("Failed to stage clipboard image URI: ${entry.text}")
                    }
                }
                insertOrUpdateEntry(finalEntry, notifyListeners = true)
            }
        }
    }

    // Return cache candidates to the caller so no files are removed until the transaction commits.
    private suspend fun removeOutdated(): List<String> {
        var deletedAny = false
        deletedAny = trimOutdatedEntries(
            clbDao.getAllUnpinnedTextEntriesBySource(ClipboardKeywords.SOURCE),
            localLimitPref.getValue()
        ) || deletedAny
        deletedAny = trimOutdatedEntries(
            clbDao.getAllUnpinnedTextEntriesBySource(ClipboardEntry.SOURCE_LOCAL),
            localLimitPref.getValue()
        ) || deletedAny
        deletedAny = trimOutdatedEntries(
            clbDao.getAllUnpinnedTextEntriesBySource(ClipboardEntry.SOURCE_REMOTE),
            remoteLimitPref.getValue()
        ) || deletedAny
        val media = clbDao.getAllUnpinnedMediaEntries()
        val ids = findClipboardIdsToTrim(media, mediaLimitPref.getValue())
        // Only these rows are final. Batch large limit reductions within SQLite's bind limit.
        ids.chunked(999).forEach { clbDao.deleteTrimmedEntries(it) }
        if (deletedAny || ids.isNotEmpty()) {
            updateItemCount()
        }
        if (ids.isEmpty()) return emptyList()
        val trimmedIds = ids.toSet()
        return media.mapNotNull { if (it.id in trimmedIds) it.text else null }
    }

    private suspend fun trimOutdatedEntries(entries: List<ClipboardEntry>, limit: Int): Boolean {
        val toDelete = findClipboardIdsToTrim(entries, limit)
        if (toDelete.isEmpty()) {
            return false
        }
        clbDao.markAsDeleted(*toDelete.toIntArray())
        return true
    }

    suspend fun deleteClipboardSourceFiles(targets: Collection<ClipboardSourceDeletionTarget>) {
        withContext(Dispatchers.IO) {
            targets.forEach { target ->
                runCatching { deleteClipboardSourceFile(appContext, target) }
                    .onFailure { Timber.w(it, "Failed to delete clipboard source file: %s", target.rawUri) }
            }
        }
    }

    private suspend fun deleteClipboardCacheCopies(uris: Collection<String>) {
        if (uris.isEmpty()) return
        // Both active rows and pending Snackbar deletions still need their shared copies.
        val retained = clbDao.getMediaUrisIncludingDeleted().toSet()
        withContext(Dispatchers.IO) {
            (uris.toSet() - retained).forEach { rawUri ->
                runCatching { deleteClipboardCacheFile(appContext, rawUri) }
                    .onFailure { Timber.w(it, "Failed to delete clipboard cache file: %s", rawUri) }
            }
        }
    }

    private fun ClipboardEntry.remoteMediaDeletionSource(): ClipboardSourceDeletionTarget? {
        if (!isUriEntry()) return null
        val rawUri = if (source == ClipboardEntry.SOURCE_REMOTE && originalText.isNotEmpty()) {
            originalText.takeIf { it.startsWith("content://") || it.startsWith("file://") }
        } else {
            text.takeIf { it.startsWith("content://") || it.startsWith("file://") }
        } ?: return null
        val rootUri = if (source == ClipboardEntry.SOURCE_REMOTE && originalRootUri.isNotEmpty()) {
            originalRootUri.takeIf { it.startsWith("content://") || it.startsWith("file://") }
        } else {
            rawUri
        } ?: return null
        return ClipboardSourceDeletionTarget(rawUri = rawUri, rootUri = rootUri)
    }

    private fun ClipboardEntry.remoteMediaSuppressionContent(): String? {
        if (source != ClipboardEntry.SOURCE_REMOTE || !isUriEntry()) return null
        return originalText
            .takeIf { it.startsWith("content://") || it.startsWith("file://") }
            ?: text.takeIf { it.startsWith("content://") || it.startsWith("file://") }
    }

}

internal fun findClipboardIdsToTrim(entries: List<ClipboardEntry>, limit: Int): List<Int> {
    if (entries.size <= limit) {
        return emptyList()
    }
    val retainedCount = limit.coerceAtLeast(0)
    return entries
        .sortedWith(compareBy<ClipboardEntry> { it.timestamp }.thenBy { it.id })
        .dropLast(retainedCount)
        .map { it.id }
}
