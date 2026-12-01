package com.example.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface RadioDao {

    @Query("SELECT * FROM stations ORDER BY clickCount DESC, name ASC LIMIT :limit")
    fun getStationsPaged(limit: Int): Flow<List<StationEntity>>

    @Query("SELECT COUNT(*) FROM stations")
    fun observeStationsCount(): Flow<Int>

    @Query("SELECT * FROM stations WHERE isFavorite = 1 ORDER BY name ASC")
    fun getFavoriteStations(): Flow<List<StationEntity>>

    @Query("SELECT * FROM stations WHERE isRecent = 1 ORDER BY lastPlayedTimestamp DESC LIMIT 50")
    fun getRecentStations(): Flow<List<StationEntity>>

    @Query(
        "SELECT * FROM stations WHERE name LIKE '%' || :query || '%' " +
            "OR tags LIKE '%' || :query || '%' " +
            "OR country LIKE '%' || :query || '%' " +
            "ORDER BY clickCount DESC, name ASC LIMIT :limit"
    )
    fun searchStations(query: String, limit: Int = 80): Flow<List<StationEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(stations: List<StationEntity>): LongArray

    @Query(
        "UPDATE stations SET name = :name, url = :url, urlResolved = :urlResolved, " +
            "tags = :tags, country = :country, codec = :codec, bitrate = :bitrate, clickCount = :clickCount " +
            "WHERE stationuuid = :uuid"
    )
    suspend fun updateMetadata(
        uuid: String,
        name: String,
        url: String,
        urlResolved: String,
        tags: String,
        country: String,
        codec: String,
        bitrate: Int,
        clickCount: Int
    )

    @Transaction
    suspend fun upsertPreservingUserState(stations: List<StationEntity>) {
        val results = insertIgnore(stations)
        for (i in results.indices) {
            if (results[i] == -1L) {
                val s = stations[i]
                updateMetadata(
                    uuid = s.stationuuid,
                    name = s.name,
                    url = s.url,
                    urlResolved = s.urlResolved,
                    tags = s.tags,
                    country = s.country,
                    codec = s.codec,
                    bitrate = s.bitrate,
                    clickCount = s.clickCount
                )
            }
        }
    }

    @Query("UPDATE stations SET isFavorite = :isFavorite WHERE stationuuid = :uuid")
    suspend fun updateFavorite(uuid: String, isFavorite: Boolean)

    @Query("UPDATE stations SET isRecent = 1, lastPlayedTimestamp = :timestamp WHERE stationuuid = :uuid")
    suspend fun markAsRecent(uuid: String, timestamp: Long)

    @Query("SELECT COUNT(*) FROM stations")
    suspend fun getStationsCount(): Int

    @Query("DELETE FROM stations WHERE stationuuid = :uuid")
    suspend fun deleteStation(uuid: String)

    @Query("DELETE FROM stations WHERE isFavorite = 0 AND isRecent = 0 AND stationuuid NOT LIKE 'custom-%'")
    suspend fun clearNonFavorites()
}
