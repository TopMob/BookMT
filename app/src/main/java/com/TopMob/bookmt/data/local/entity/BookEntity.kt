package com.TopMob.bookmt.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Room representation of a library book. Indexed on the columns the bookshelf sorts/filters by so
 * large libraries stay responsive. Tags are stored as a delimited string via a type converter.
 */
@Entity(
    tableName = "books",
    indices = [
        Index(value = ["uri"], unique = true),
        Index(value = ["last_read_timestamp"]),
        Index(value = ["added_timestamp"]),
    ],
)
data class BookEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,

    @ColumnInfo(name = "uri")
    val uri: String,

    @ColumnInfo(name = "title")
    val title: String,

    @ColumnInfo(name = "author")
    val author: String?,

    @ColumnInfo(name = "format")
    val format: String,

    @ColumnInfo(name = "cover_image_path")
    val coverImagePath: String?,

    @ColumnInfo(name = "progress_percent")
    val progressPercent: Float,

    @ColumnInfo(name = "last_read_position")
    val lastReadPosition: Int,

    @ColumnInfo(name = "last_read_timestamp")
    val lastReadTimestamp: Long,

    @ColumnInfo(name = "added_timestamp")
    val addedTimestamp: Long,

    @ColumnInfo(name = "tags")
    val tags: List<String>,

    @ColumnInfo(name = "description")
    val description: String? = null,

    @ColumnInfo(name = "file_size")
    val fileSize: Long = 0L,

    @ColumnInfo(name = "total_reading_time_ms")
    val totalReadingTimeMs: Long = 0L,
    @ColumnInfo(name = "completed", defaultValue = "0") val completed: Boolean = false,
    @ColumnInfo(name = "position_anchor") val positionAnchor: String? = null,
    @ColumnInfo(name = "listening_position", defaultValue = "0") val listeningPosition: Int = 0,
    @ColumnInfo(name = "listening_anchor") val listeningAnchor: String? = null,
    @ColumnInfo(name = "content_revision", defaultValue = "1") val contentRevision: Int = 1,
    @ColumnInfo(name = "series") val series: String? = null,
    @ColumnInfo(name = "series_number") val seriesNumber: Int? = null,
)
