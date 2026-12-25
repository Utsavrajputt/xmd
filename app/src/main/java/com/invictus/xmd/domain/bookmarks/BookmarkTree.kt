package com.invictus.xmd.domain.bookmarks

import com.invictus.xmd.database.entities.Bookmark
import com.invictus.xmd.database.entities.BookmarkFolder
import com.invictus.xmd.database.entities.BookmarkFolder.Companion.MOBILE
import com.invictus.xmd.database.entities.BookmarkFolder.Companion.ROOT

/** Folder-tree rules, kept free of Android so they can be unit tested. */
object BookmarkTree {

    /** Ids of every folder below [id], not including [id]. Safe against cycles. */
    fun descendants(folders: List<BookmarkFolder>, id: String): Set<String> {
        val children = folders.groupBy { it.parentId }
        val found = LinkedHashSet<String>()
        val pending = ArrayDeque(listOf(id))
        while (pending.isNotEmpty()) {
            children[pending.removeFirst()].orEmpty().forEach {
                if (it.id != id && found.add(it.id)) pending.addLast(it.id)
            }
        }
        return found
    }

    /** A folder can't move into itself or into anything below it. */
    fun canMoveFolder(folders: List<BookmarkFolder>, id: String, target: String): Boolean =
        target != id && target !in descendants(folders, id)

    /** Every folder with its depth, parents before children: Mobile bookmarks first. */
    fun flatten(folders: List<BookmarkFolder>): List<Pair<String, Int>> {
        val children = folders.groupBy { it.parentId }
        val out = ArrayList<Pair<String, Int>>()
        val seen = HashSet<String>()
        fun walk(id: String, depth: Int) {
            if (!seen.add(id)) return
            out.add(id to depth)
            children[id].orEmpty().sortedBy { it.name.lowercase() }.forEach { walk(it.id, depth + 1) }
        }
        walk(MOBILE, 0)
        children[ROOT].orEmpty().sortedBy { it.name.lowercase() }.forEach { walk(it.id, 0) }
        return out
    }

    /**
     * Repairs restored data: a folder whose parent is gone (or that sits in a cycle) moves to the top
     * level, and a bookmark whose folder is gone moves to Mobile bookmarks.
     */
    fun sanitize(
        folders: List<BookmarkFolder>,
        bookmarks: List<Bookmark>,
    ): Pair<List<BookmarkFolder>, List<Bookmark>> {
        val own = folders.filter { it.id != ROOT && it.id != MOBILE && it.id != BookmarkFolder.READING }
        val byId = own.associateBy { it.id }
        fun reachesTop(folder: BookmarkFolder): Boolean {
            val seen = HashSet<String>()
            var current = folder
            while (seen.add(current.id)) {
                if (current.parentId == ROOT || current.parentId == MOBILE) return true
                current = byId[current.parentId] ?: return false
            }
            return false
        }
        val fixedFolders = own.map { if (reachesTop(it)) it else it.copy(parentId = ROOT) }
        val fixedBookmarks = bookmarks.map {
            if (it.folderId == MOBILE || it.folderId in byId) it else it.copy(folderId = MOBILE)
        }
        return fixedFolders to fixedBookmarks
    }
}
