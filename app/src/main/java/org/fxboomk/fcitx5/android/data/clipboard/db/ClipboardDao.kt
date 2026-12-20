/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.data.clipboard.db

import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ClipboardDao {
    @Insert
    suspend fun insert(clipboardEntry: ClipboardEntry): Long

    @Query("UPDATE ${ClipboardEntry.TABLE_NAME} SET pinned=:pinned WHERE id=:id")
    suspend fun updatePinStatus(id: Int, pinned: Boolean)

    @Query("UPDATE ${ClipboardEntry.TABLE_NAME} SET text=:text WHERE id=:id")
    suspend fun updateText(id: Int, text: String)

    @Query("UPDATE ${ClipboardEntry.TABLE_NAME} SET timestamp=:timestamp WHERE id=:id")
    suspend fun updateTime(id: Int, timestamp: Long)

    @Query("UPDATE ${ClipboardEntry.TABLE_NAME} SET favoriteOrder=:order WHERE id=:id AND pinned=1")
    suspend fun updateFavoriteOrder(id: Int, order: Long)

    @Query("SELECT COALESCE(MAX(favoriteOrder), 0) FROM ${ClipboardEntry.TABLE_NAME} WHERE pinned=1")
    suspend fun maxFavoriteOrder(): Long

    @Query("SELECT COUNT(*) FROM ${ClipboardEntry.TABLE_NAME} WHERE deleted=0")
    suspend fun itemCount(): Int

    @Query("SELECT * FROM ${ClipboardEntry.TABLE_NAME} WHERE id=:id AND deleted=0 LIMIT 1")
    suspend fun get(id: Int): ClipboardEntry?

    @Query("SELECT * FROM ${ClipboardEntry.TABLE_NAME} WHERE rowId=:rowId AND deleted=0 LIMIT 1")
    suspend fun get(rowId: Long): ClipboardEntry?

    @Query(
        "SELECT * FROM ${ClipboardEntry.TABLE_NAME} " +
            "WHERE source=:source AND pinned=0 AND deleted=0 " +
            "AND text NOT LIKE 'content://%' AND text NOT LIKE 'file://%' " +
            "AND instr(lower(text), lower(:query)) > 0 " +
            "ORDER BY timestamp DESC"
    )
    suspend fun searchTextEntriesBySource(source: String, query: String): List<ClipboardEntry>

    @Query(
        "SELECT * FROM ${ClipboardEntry.TABLE_NAME} " +
            "WHERE deleted=0 " +
            "AND text NOT LIKE 'content://%' AND text NOT LIKE 'file://%' " +
            "AND instr(lower(text), lower(:query)) > 0 " +
            "ORDER BY timestamp DESC"
    )
    suspend fun searchTextEntries(query: String): List<ClipboardEntry>

    @Query(
        "SELECT * FROM ${ClipboardEntry.TABLE_NAME} " +
            "WHERE pinned=1 AND deleted=0 " +
            "AND text NOT LIKE 'content://%' AND text NOT LIKE 'file://%' " +
            "AND instr(lower(text), lower(:query)) > 0 " +
            "ORDER BY favoriteOrder DESC, id DESC"
    )
    suspend fun searchFavoriteTextEntries(query: String): List<ClipboardEntry>

    @Query("SELECT * FROM ${ClipboardEntry.TABLE_NAME} WHERE deleted=0 ORDER BY pinned DESC, timestamp DESC")
    fun allEntries(): PagingSource<Int, ClipboardEntry>

    @Query("SELECT * FROM ${ClipboardEntry.TABLE_NAME} WHERE pinned=1 AND deleted=0 ORDER BY favoriteOrder DESC, id DESC")
    fun favoriteEntries(): PagingSource<Int, ClipboardEntry>

    @Query("SELECT * FROM ${ClipboardEntry.TABLE_NAME} WHERE pinned=1 AND deleted=0 ORDER BY favoriteOrder DESC, id DESC")
    suspend fun getFavoriteEntries(): List<ClipboardEntry>

    @Query("SELECT * FROM ${ClipboardEntry.TABLE_NAME} WHERE pinned=1 AND deleted=0 ORDER BY favoriteOrder DESC, id DESC")
    fun observeFavoriteEntries(): Flow<List<ClipboardEntry>>

    @Query(
        "SELECT * FROM ${ClipboardEntry.TABLE_NAME} " +
            "WHERE pinned=1 AND deleted=0 " +
            "AND text NOT LIKE 'content://%' AND text NOT LIKE 'file://%' " +
            "ORDER BY favoriteOrder DESC, id DESC"
    )
    suspend fun getFavoriteTextEntries(): List<ClipboardEntry>

    @Query(
        "SELECT * FROM ${ClipboardEntry.TABLE_NAME} " +
                "WHERE source=:source AND text NOT LIKE 'content://%' AND text NOT LIKE 'file://%' AND pinned=0 AND deleted=0 " +
                "ORDER BY timestamp DESC"
    )
    fun textEntriesBySource(source: String): PagingSource<Int, ClipboardEntry>

    @Query(
        "SELECT * FROM ${ClipboardEntry.TABLE_NAME} " +
                "WHERE (text LIKE 'content://%' OR text LIKE 'file://%') AND deleted=0 " +
                "ORDER BY pinned DESC, timestamp DESC"
    )
    fun mediaEntries(): PagingSource<Int, ClipboardEntry>

    @Query(
        "SELECT * FROM ${ClipboardEntry.TABLE_NAME} " +
                "WHERE text=:text AND sensitive=:sensitive AND source=:source AND deleted=0 LIMIT 1"
    )
    suspend fun find(
        text: String,
        sensitive: Boolean = false,
        source: String = ClipboardEntry.SOURCE_LOCAL
    ): ClipboardEntry?

    @Query("SELECT id FROM ${ClipboardEntry.TABLE_NAME} WHERE deleted=0")
    suspend fun findAllIds(): IntArray

    @Query("SELECT id FROM ${ClipboardEntry.TABLE_NAME} WHERE pinned=0 AND deleted=0")
    suspend fun findUnpinnedIds(): IntArray

    @Query("SELECT id FROM ${ClipboardEntry.TABLE_NAME} WHERE pinned=1 AND deleted=0")
    suspend fun findPinnedIds(): IntArray

    @Query(
        "SELECT EXISTS(SELECT 1 FROM ${ClipboardEntry.TABLE_NAME} " +
            "WHERE source=:source AND text NOT LIKE 'content://%' AND text NOT LIKE 'file://%' " +
            "AND pinned=0 AND deleted=0)"
    )
    suspend fun haveUnpinnedTextEntriesBySource(source: String): Boolean

    @Query(
        "SELECT EXISTS(SELECT 1 FROM ${ClipboardEntry.TABLE_NAME} " +
            "WHERE (text LIKE 'content://%' OR text LIKE 'file://%') AND pinned=0 AND deleted=0)"
    )
    suspend fun haveUnpinnedMediaEntries(): Boolean

    @Query(
        "SELECT id FROM ${ClipboardEntry.TABLE_NAME} " +
            "WHERE source=:source AND text NOT LIKE 'content://%' AND text NOT LIKE 'file://%' AND deleted=0"
    )
    suspend fun findAllTextEntryIdsBySource(source: String): IntArray

    @Query(
        "SELECT id FROM ${ClipboardEntry.TABLE_NAME} " +
            "WHERE source=:source AND text NOT LIKE 'content://%' AND text NOT LIKE 'file://%' " +
            "AND pinned=0 AND deleted=0"
    )
    suspend fun findUnpinnedTextEntryIdsBySource(source: String): IntArray

    @Query(
        "SELECT id FROM ${ClipboardEntry.TABLE_NAME} " +
            "WHERE (text LIKE 'content://%' OR text LIKE 'file://%') AND deleted=0"
    )
    suspend fun findAllMediaEntryIds(): IntArray

    @Query(
        "SELECT id FROM ${ClipboardEntry.TABLE_NAME} " +
            "WHERE (text LIKE 'content://%' OR text LIKE 'file://%') AND pinned=0 AND deleted=0"
    )
    suspend fun findUnpinnedMediaEntryIds(): IntArray

    @Query(
        "SELECT * FROM ${ClipboardEntry.TABLE_NAME} " +
            "WHERE source=:source AND text NOT LIKE 'content://%' AND text NOT LIKE 'file://%' " +
            "AND pinned=0 AND deleted=0"
    )
    suspend fun getAllUnpinnedTextEntriesBySource(source: String): List<ClipboardEntry>

    @Query(
        "SELECT * FROM ${ClipboardEntry.TABLE_NAME} " +
            "WHERE (text LIKE 'content://%' OR text LIKE 'file://%') AND pinned=0 AND deleted=0"
    )
    suspend fun getAllUnpinnedMediaEntries(): List<ClipboardEntry>

    @Query(
        "SELECT * FROM ${ClipboardEntry.TABLE_NAME} " +
            "WHERE (text LIKE 'content://%' OR text LIKE 'file://%') AND deleted=0"
    )
    suspend fun getAllMediaEntries(): List<ClipboardEntry>

    @Query("UPDATE ${ClipboardEntry.TABLE_NAME} SET deleted=1 WHERE id in (:ids)")
    suspend fun markAsDeleted(vararg ids: Int)

    @Query("DELETE FROM ${ClipboardEntry.TABLE_NAME} WHERE id IN (:ids) AND pinned=0 AND deleted=0")
    suspend fun deleteTrimmedEntries(ids: List<Int>)

    @Query("UPDATE ${ClipboardEntry.TABLE_NAME} SET DELETED=1 WHERE timestamp<:timestamp AND pinned=0 AND deleted=0")
    suspend fun markUnpinnedAsDeletedEarlierThan(timestamp: Long)

    @Query("UPDATE ${ClipboardEntry.TABLE_NAME} SET deleted=0 WHERE id in (:ids) AND deleted=1")
    suspend fun undoDelete(vararg ids: Int)

    @Query("DELETE FROM ${ClipboardEntry.TABLE_NAME} WHERE deleted=1")
    suspend fun realDelete()

    @Query(
        "SELECT * FROM ${ClipboardEntry.TABLE_NAME} " +
            "WHERE (text LIKE 'content://%' OR text LIKE 'file://%') AND deleted=1"
    )
    suspend fun getDeletedMediaEntries(): List<ClipboardEntry>

    @Query(
        "SELECT DISTINCT text FROM ${ClipboardEntry.TABLE_NAME} " +
            "WHERE text LIKE 'content://%' OR text LIKE 'file://%'"
    )
    suspend fun getMediaUrisIncludingDeleted(): List<String>
}
