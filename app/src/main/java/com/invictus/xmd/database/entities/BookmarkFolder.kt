package com.invictus.xmd.database.entities

import androidx.room.Entity
import androidx.room.PrimaryKey

/** A user-made bookmark folder. [parentId] is another folder's id, [MOBILE], or [ROOT]. */
@Entity(tableName = "bookmark_folders")
data class BookmarkFolder(
    @PrimaryKey
    val id: String,
    val name: String,
    val parentId: String,
    val createdAtMs: Long = System.currentTimeMillis(),
) {
    companion object {
        /** Top level: holds folders only, like Chrome. */
        const val ROOT = ""

        /** Built-in "Mobile bookmarks" folder. It is never stored. */
        const val MOBILE = "mobile"

        /** Stands for the reading list wherever a destination is picked. Never stored. */
        const val READING = "reading"
    }
}
