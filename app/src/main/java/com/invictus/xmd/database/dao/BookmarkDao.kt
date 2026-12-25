package com.invictus.xmd.database.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow
import com.invictus.xmd.database.entities.Bookmark
import com.invictus.xmd.database.entities.BookmarkFolder
import com.invictus.xmd.database.entities.ReadingItem

@Dao
interface BookmarkDao {

    // Flow, not LiveData -- BookmarkRepository turns this into a StateFlow
    // for collectAsStateWithLifecycle() in Compose (see BookmarkRepository).
    @Query("SELECT * FROM bookmarks ORDER BY createdAtMs DESC")
    fun observeAll(): Flow<List<Bookmark>>

    @Query("SELECT * FROM bookmarks ORDER BY createdAtMs DESC")
    suspend fun getAll(): List<Bookmark>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(bookmark: Bookmark)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(bookmarks: List<Bookmark>)

    @Delete
    suspend fun delete(bookmark: Bookmark)

    @Query("DELETE FROM bookmarks WHERE id IN (:ids)")
    suspend fun deleteBookmarks(ids: List<String>)

    @Query("DELETE FROM bookmarks WHERE folderId IN (:folderIds)")
    suspend fun deleteBookmarksIn(folderIds: List<String>)

    @Query("UPDATE bookmarks SET folderId = :target WHERE id IN (:ids)")
    suspend fun moveBookmarks(ids: List<String>, target: String)

    @Query("DELETE FROM bookmarks")
    suspend fun clearAll()

    // ── Folders ─────────────────────────────────────────────────────────

    @Query("SELECT * FROM bookmark_folders ORDER BY createdAtMs")
    fun observeFolders(): Flow<List<BookmarkFolder>>

    @Query("SELECT * FROM bookmark_folders ORDER BY createdAtMs")
    suspend fun getFolders(): List<BookmarkFolder>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFolders(folders: List<BookmarkFolder>)

    @Query("UPDATE bookmark_folders SET name = :name WHERE id = :id")
    suspend fun renameFolder(id: String, name: String)

    @Query("UPDATE bookmark_folders SET parentId = :target WHERE id IN (:ids)")
    suspend fun moveFolders(ids: List<String>, target: String)

    @Query("DELETE FROM bookmark_folders WHERE id IN (:ids)")
    suspend fun deleteFolders(ids: List<String>)

    @Query("DELETE FROM bookmark_folders")
    suspend fun clearFolders()

    // ── Reading list ────────────────────────────────────────────────────

    @Query("SELECT * FROM reading_list ORDER BY createdAtMs DESC")
    fun observeReading(): Flow<List<ReadingItem>>

    @Query("SELECT * FROM reading_list ORDER BY createdAtMs DESC")
    suspend fun getReading(): List<ReadingItem>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertReading(items: List<ReadingItem>)

    @Query("UPDATE reading_list SET isRead = :read WHERE id = :id")
    suspend fun setRead(id: String, read: Boolean)

    @Query("DELETE FROM reading_list WHERE id IN (:ids)")
    suspend fun deleteReading(ids: List<String>)

    @Query("DELETE FROM reading_list WHERE url = :url")
    suspend fun deleteReadingByUrl(url: String)

    @Query("DELETE FROM reading_list")
    suspend fun clearReading()
}
