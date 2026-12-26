package com.invictus.xmd.repository

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import com.invictus.xmd.database.AppDatabase
import com.invictus.xmd.database.dao.BookmarkDao
import com.invictus.xmd.database.entities.Bookmark
import com.invictus.xmd.database.entities.BookmarkFolder
import com.invictus.xmd.database.entities.ReadingItem
import com.invictus.xmd.domain.bookmarks.BookmarkHtml
import com.invictus.xmd.domain.bookmarks.BookmarkTree

/**
 * Real bookmarks -- pages the user starred in the Browser toolbar, listed
 * on their own Bookmarks screen (most-recent first). Same simple
 * Room-backed shape as HistoryRepository. Not to be confused with
 * [ShortcutRepository], which backs the speed-dial tiles on the new-tab
 * page; adding a bookmark can optionally also add a shortcut, but the two
 * are stored and managed independently.
 */
object BookmarkRepository {

    /** SQLite caps the number of values in an IN (...) list. */
    private const val CHUNK = 500

    private lateinit var dao: BookmarkDao
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var bookmarks: StateFlow<List<Bookmark>>
        private set

    lateinit var folders: StateFlow<List<BookmarkFolder>>
        private set

    lateinit var readingList: StateFlow<List<ReadingItem>>
        private set

    fun init(context: Context) {
        if (::dao.isInitialized) return
        dao = AppDatabase.get(context).bookmarkDao()
        // WhileSubscribed(5000) -- keeps the query alive briefly across the
        // Bookmarks screen being backgrounded/recreated (e.g. rotation),
        // same tolerance collectAsStateWithLifecycle() expects, without
        // holding the DB flow open for the whole app lifetime like
        // Eagerly would.
        bookmarks = dao.observeAll()
            .stateIn(scope, SharingStarted.WhileSubscribed(5000), emptyList())
        folders = dao.observeFolders()
            .stateIn(scope, SharingStarted.WhileSubscribed(5000), emptyList())
        readingList = dao.observeReading()
            .stateIn(scope, SharingStarted.WhileSubscribed(5000), emptyList())
    }

    fun add(title: String, url: String, folderId: String = BookmarkFolder.MOBILE) {
        if (folderId == BookmarkFolder.READING) return addToReadingList(title, url)
        write {
            dao.upsert(
                Bookmark(
                    id = newId(),
                    title = title.ifBlank { hostOf(url) },
                    url = url,
                    folderId = folderId,
                )
            )
        }
    }

    fun update(bookmark: Bookmark) = write { dao.upsert(bookmark) }

    fun remove(bookmark: Bookmark) = write { dao.delete(bookmark) }

    fun createFolder(name: String, parentId: String): BookmarkFolder {
        val folder = BookmarkFolder(newId(), name.trim(), parentId)
        write { dao.upsertFolders(listOf(folder)) }
        return folder
    }

    fun renameFolder(id: String, name: String) = write { dao.renameFolder(id, name.trim()) }

    fun move(bookmarkIds: Collection<String>, folderIds: Collection<String>, target: String) = write {
        val folders = dao.getFolders()
        val movable = folderIds.filter { BookmarkTree.canMoveFolder(folders, it, target) }
        movable.chunked(CHUNK).forEach { dao.moveFolders(it, target) }
        // The top level holds folders only.
        if (target != BookmarkFolder.ROOT) bookmarkIds.chunked(CHUNK).forEach { dao.moveBookmarks(it, target) }
    }

    /** Deletes the bookmarks, and the folders with everything inside them. */
    fun delete(bookmarkIds: Collection<String>, folderIds: Collection<String>) = write {
        val folders = dao.getFolders()
        val doomed = folderIds.flatMap { BookmarkTree.descendants(folders, it) + it }.distinct()
        doomed.chunked(CHUNK).forEach {
            dao.deleteBookmarksIn(it)
            dao.deleteFolders(it)
        }
        bookmarkIds.chunked(CHUNK).forEach { dao.deleteBookmarks(it) }
    }

    /** Puts deleted entries back exactly as they were (Undo). */
    fun restoreDeleted(
        bookmarks: List<Bookmark>,
        folders: List<BookmarkFolder>,
        reading: List<ReadingItem>,
    ) = write {
        if (folders.isNotEmpty()) dao.upsertFolders(folders)
        if (bookmarks.isNotEmpty()) dao.upsertAll(bookmarks)
        if (reading.isNotEmpty()) dao.upsertReading(reading)
    }

    fun clearAll() = write {
        dao.clearAll()
        dao.clearFolders()
        dao.clearReading()
    }

    /** Saving a page again moves it back to the top as unread. */
    fun addToReadingList(title: String, url: String) = write {
        dao.deleteReadingByUrl(url)
        dao.upsertReading(listOf(ReadingItem(newId(), title.ifBlank { hostOf(url) }, url)))
    }

    fun setRead(id: String, read: Boolean) = write { dao.setRead(id, read) }

    fun deleteReading(ids: Collection<String>) = write { ids.chunked(CHUNK).forEach { dao.deleteReading(it) } }

    /** Returns how many links were added. */
    suspend fun importHtml(html: String, folderName: String): Int = withContext(Dispatchers.IO) {
        val imported = BookmarkHtml.parse(html, folderName, System.currentTimeMillis(), ::newId)
        if (imported.bookmarks.isEmpty()) return@withContext 0
        dao.upsertFolders(imported.folders)
        dao.upsertAll(imported.bookmarks)
        imported.bookmarks.size
    }

    suspend fun exportHtml(mobileName: String): String = withContext(Dispatchers.IO) {
        BookmarkHtml.export(dao.getFolders(), dao.getAll(), mobileName)
    }

    /** Snapshot for account backup. */
    suspend fun allBookmarks(): List<Bookmark> = withContext(Dispatchers.IO) {
        runCatching { dao.getAll() }.getOrDefault(emptyList())
    }

    suspend fun allFolders(): List<BookmarkFolder> = withContext(Dispatchers.IO) {
        runCatching { dao.getFolders() }.getOrDefault(emptyList())
    }

    suspend fun allReading(): List<ReadingItem> = withContext(Dispatchers.IO) {
        runCatching { dao.getReading() }.getOrDefault(emptyList())
    }

    /** Account restore. A null [reading] (old backup) leaves the reading list alone. */
    suspend fun replaceAll(
        list: List<Bookmark>,
        folders: List<BookmarkFolder>,
        reading: List<ReadingItem>?,
    ) = withContext(Dispatchers.IO) {
        val (fixedFolders, fixedBookmarks) = BookmarkTree.sanitize(folders, list)
        dao.clearAll()
        dao.clearFolders()
        dao.upsertFolders(fixedFolders)
        dao.upsertAll(fixedBookmarks)
        if (reading != null) {
            dao.clearReading()
            dao.upsertReading(reading)
        }
    }

    private fun write(block: suspend () -> Unit) {
        scope.launch { runCatching { block() } }
    }

    private fun newId(): String = UUID.randomUUID().toString()

    private fun hostOf(url: String): String =
        runCatching { java.net.URI(url).host }.getOrNull() ?: url
}
