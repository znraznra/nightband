package com.example.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "stations",
    indices = [
        Index(value = ["name"]),
        Index(value = ["isFavorite"]),
        Index(value = ["isRecent", "lastPlayedTimestamp"]),
        Index(value = ["clickCount"])
    ]
)
data class StationEntity(
    @PrimaryKey
    val stationuuid: String,
    val name: String,
    val url: String,
    val urlResolved: String,
    val tags: String,
    val country: String,
    val codec: String,
    val bitrate: Int,
    val clickCount: Int = 0,
    val isFavorite: Boolean = false,
    val isRecent: Boolean = false,
    val lastPlayedTimestamp: Long = 0L
)
