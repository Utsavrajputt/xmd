package com.invictus.xmd.database.entities

import androidx.room.Entity
import androidx.room.PrimaryKey

/** A page saved to read later. */
@Entity(tableName = "reading_list")
data class ReadingItem(
    @PrimaryKey
    val id: String,
    val title: String,
    val url: String,
    val isRead: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis(),
)
