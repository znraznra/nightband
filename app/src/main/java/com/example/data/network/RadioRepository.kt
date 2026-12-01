package com.example.data.network

import android.net.Uri
import android.util.Log
import com.example.data.db.RadioDao
import com.example.data.db.RadioDatabase
import com.example.data.db.StationEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.util.UUID
import java.util.concurrent.TimeUnit

class RadioRepository(
    private val database: RadioDatabase,
    private val radioDao: RadioDao = database.radioDao()
) {

    private val mirrors = listOf(
        "https://de1.api.radio-browser.info/",
        "https://nl1.api.radio-browser.info/",
        "https://at1.api.radio-browser.info/",
        "https://all.api.radio-browser.info/"
    )

    @Volatile
    private var currentMirrorIndex = 0

    private val okHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .connectionPool(ConnectionPool(2, 30, TimeUnit.SECONDS))
        .addInterceptor { chain ->
            val request = chain.request().newBuilder()
                .header("User-Agent", "NightbandRadio/1.0 (Android; LowRAM)")
                .build()
            chain.proceed(request)
        }
        .build()

    private val serviceCache = arrayOfNulls<RadioApiService>(mirrors.size)

    private fun getApiService(index: Int): RadioApiService {
        return serviceCache[index] ?: synchronized(this) {
            serviceCache[index] ?: Retrofit.Builder()
                .baseUrl(mirrors[index])
                .client(okHttpClient)
                .addConverterFactory(MoshiConverterFactory.create())
                .build()
                .create(RadioApiService::class.java)
                .also { serviceCache[index] = it }
        }
    }

    private suspend fun <T> executeWithFailover(block: suspend (RadioApiService) -> T): T {
        var lastError: Exception? = null
        val startIdx = currentMirrorIndex
        for (offset in mirrors.indices) {
            val idx = (startIdx + offset) % mirrors.size
            try {
                val result = block(getApiService(idx))
                currentMirrorIndex = idx
                return result
            } catch (e: Exception) {
                lastError = e
                Log.w("RadioRepository", "Mirror ${mirrors[idx]} failed: ${e.message}")
            }
        }
        throw lastError ?: RuntimeException("All Radio Browser mirrors failed")
    }

    val stationCount: Flow<Int> = radioDao.observeStationsCount()
    val favoriteStations: Flow<List<StationEntity>> = radioDao.getFavoriteStations()
    val recentStations: Flow<List<StationEntity>> = radioDao.getRecentStations()

    fun getStationsPaged(limit: Int): Flow<List<StationEntity>> = radioDao.getStationsPaged(limit)

    /**
     * Executes a one-shot SQLite cursor query that immediately closes its CursorWindow
     * instead of holding an active Room cursor observer in RAM.
     */
    suspend fun searchLocalStationsOneShot(query: String, limit: Int = 80): List<StationEntity> =
        withContext(Dispatchers.IO) {
            val pattern = "%${query.trim()}%"
            val sql = """
                SELECT stationuuid, name, url, urlResolved, tags, country, codec, bitrate,
                       clickCount, isFavorite, isRecent, lastPlayedTimestamp
                FROM stations
                WHERE name LIKE ? OR tags LIKE ? OR country LIKE ?
                ORDER BY clickCount DESC, name ASC
                LIMIT ?
            """.trimIndent()

            val results = ArrayList<StationEntity>(minOf(limit, 32))
            database.openHelper.readableDatabase
                .query(sql, arrayOf(pattern, pattern, pattern, limit.toString()))
                .use { cursor ->
                    val idxUuid = cursor.getColumnIndexOrThrow("stationuuid")
                    val idxName = cursor.getColumnIndexOrThrow("name")
                    val idxUrl = cursor.getColumnIndexOrThrow("url")
                    val idxResolved = cursor.getColumnIndexOrThrow("urlResolved")
                    val idxTags = cursor.getColumnIndexOrThrow("tags")
                    val idxCountry = cursor.getColumnIndexOrThrow("country")
                    val idxCodec = cursor.getColumnIndexOrThrow("codec")
                    val idxBitrate = cursor.getColumnIndexOrThrow("bitrate")
                    val idxClicks = cursor.getColumnIndexOrThrow("clickCount")
                    val idxFav = cursor.getColumnIndexOrThrow("isFavorite")
                    val idxRecent = cursor.getColumnIndexOrThrow("isRecent")
                    val idxTs = cursor.getColumnIndexOrThrow("lastPlayedTimestamp")

                    while (cursor.moveToNext()) {
                        results.add(
                            StationEntity(
                                stationuuid = cursor.getString(idxUuid),
                                name = cursor.getString(idxName),
                                url = cursor.getString(idxUrl),
                                urlResolved = cursor.getString(idxResolved),
                                tags = cursor.getString(idxTags),
                                country = cursor.getString(idxCountry),
                                codec = cursor.getString(idxCodec),
                                bitrate = cursor.getInt(idxBitrate),
                                clickCount = cursor.getInt(idxClicks),
                                isFavorite = cursor.getInt(idxFav) == 1,
                                isRecent = cursor.getInt(idxRecent) == 1,
                                lastPlayedTimestamp = cursor.getLong(idxTs)
                            )
                        )
                    }
                }
            results
        }

    suspend fun searchRemoteStations(query: String): Result<List<StationEntity>> = withContext(Dispatchers.IO) {
        try {
            val trimmed = query.trim()
            if (trimmed.isEmpty()) return@withContext Result.success(emptyList())
            val dtos = executeWithFailover { service ->
                service.searchStations(name = trimmed, limit = 40)
            }
            val normalized = normalizeDtos(dtos)
            if (normalized.isNotEmpty()) {
                radioDao.upsertPreservingUserState(normalized)
            }
            Result.success(normalized)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Fetches and persists stations in strict 500-item HTTP + SQLite batches
     * so peak heap allocation stays minimal on 128MB RAM devices.
     */
    suspend fun syncStations(
        cap: Int = 1500,
        onBatchProgress: (syncedSoFar: Int, totalCap: Int, mirrorHost: String) -> Unit = { _, _, _ -> }
    ): Result<Int> = withContext(Dispatchers.IO) {
        try {
            val batchSize = 500
            var offset = 0
            var totalInserted = 0

            while (offset < cap) {
                val limit = minOf(batchSize, cap - offset)
                val dtos = executeWithFailover { service ->
                    service.getPagedTopStations(limit = limit, offset = offset)
                }
                if (dtos.isEmpty()) break

                val entities = normalizeDtos(dtos)
                if (entities.isNotEmpty()) {
                    radioDao.upsertPreservingUserState(entities)
                    totalInserted += entities.size
                }

                onBatchProgress(totalInserted, cap, mirrors[currentMirrorIndex])

                if (dtos.size < limit) break
                offset += limit
            }

            clearRoomQueryCache()
            Result.success(totalInserted)
        } catch (e: Exception) {
            Log.e("RadioRepository", "Sync failed", e)
            Result.failure(e)
        }
    }

    private fun normalizeDtos(dtos: List<RadioStationDto>): List<StationEntity> {
        return dtos.mapNotNull { dto ->
            val uuid = dto.stationuuid?.trim()
            val rawUrl = dto.url?.trim()
            val resolved = dto.urlResolved?.trim()?.takeIf { it.isNotEmpty() } ?: rawUrl
            val name = dto.name?.trim()

            if (uuid.isNullOrEmpty() || resolved.isNullOrEmpty() || name.isNullOrEmpty()) {
                null
            } else {
                val safeCountry = dto.country?.trim()?.takeIf { it.isNotEmpty() }
                    ?: dto.countryCode?.trim()?.takeIf { it.isNotEmpty() }
                    ?: "Global"
                StationEntity(
                    stationuuid = uuid,
                    name = name.take(80),
                    url = (rawUrl ?: resolved).take(256),
                    urlResolved = resolved.take(256),
                    tags = (dto.tags?.trim() ?: "").take(80),
                    country = safeCountry.take(36),
                    codec = (dto.codec?.trim()?.uppercase()?.takeIf { it.isNotEmpty() } ?: "MP3").take(12),
                    bitrate = (dto.bitrate ?: 128).coerceAtLeast(0),
                    clickCount = dto.clickCount ?: 0
                )
            }
        }
    }

    suspend fun setFavorite(station: StationEntity, isFavorite: Boolean) = withContext(Dispatchers.IO) {
        radioDao.upsertPreservingUserState(listOf(station))
        radioDao.updateFavorite(station.stationuuid, isFavorite)
    }

    suspend fun markRecent(station: StationEntity) = withContext(Dispatchers.IO) {
        radioDao.upsertPreservingUserState(listOf(station))
        radioDao.markAsRecent(station.stationuuid, System.currentTimeMillis())
    }

    suspend fun addCustomStation(
        name: String,
        rawUrl: String,
        tags: String = "",
        addToFavorites: Boolean = true
    ): Result<StationEntity> = withContext(Dispatchers.IO) {
        val trimmedUrl = rawUrl.trim()
        val parsed = try {
            Uri.parse(trimmedUrl)
        } catch (_: Exception) {
            null
        }
        val scheme = parsed?.scheme?.lowercase()
        val host = parsed?.host
        if (parsed == null || (scheme != "http" && scheme != "https") || host.isNullOrBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Enter a valid http:// or https:// stream URL"))
        }

        val resolvedName = name.trim().ifBlank { host }.take(80)
        val lowerPath = (parsed.path ?: "").lowercase()
        val inferredCodec = when {
            lowerPath.endsWith(".m3u8") -> "HLS"
            lowerPath.endsWith(".aac") || lowerPath.endsWith(".m4a") -> "AAC"
            lowerPath.endsWith(".ogg") || lowerPath.endsWith(".oga") -> "OGG"
            lowerPath.endsWith(".opus") -> "OPUS"
            lowerPath.endsWith(".flac") -> "FLAC"
            lowerPath.endsWith(".mp3") -> "MP3"
            else -> "STREAM"
        }

        val customStation = StationEntity(
            stationuuid = "custom-${UUID.randomUUID()}",
            name = resolvedName,
            url = trimmedUrl.take(256),
            urlResolved = trimmedUrl.take(256),
            tags = tags.trim().take(80),
            country = "Custom",
            codec = inferredCodec,
            bitrate = 0,
            clickCount = 1_000_000,
            isFavorite = addToFavorites
        )

        radioDao.upsertPreservingUserState(listOf(customStation))
        if (addToFavorites) {
            radioDao.updateFavorite(customStation.stationuuid, true)
        }
        Result.success(customStation)
    }

    suspend fun deleteCustomStation(uuid: String) = withContext(Dispatchers.IO) {
        if (uuid.startsWith("custom-")) {
            radioDao.deleteStation(uuid)
        }
    }

    /**
     * Searches local SQLite first, then Radio Browser API failover mirrors for a
     * lower-bitrate (16..maxBitrateKbps) stream of the same station when the user's
     * connection struggles with higher bitrates (e.g. 128/320 kbps -> 24-48 kbps).
     */
    suspend fun findLowBitrateFallback(
        station: StationEntity,
        maxBitrateKbps: Int = 64
    ): StationEntity? = withContext(Dispatchers.IO) {
        val currentUrl = station.urlResolved.ifBlank { station.url }
        if (currentUrl.contains(".m3u8", ignoreCase = true)) {
            return@withContext null
        }

        val cleanBaseName = station.name
            .replace(Regex("\\b\\d{2,3}\\s*k(bps)?\\b", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\b(MP3|AAC\\+?|OGG|OPUS|FLAC|HQ|HD|HI-FI|STREAM)\\b", RegexOption.IGNORE_CASE), "")
            .replace(Regex("[\\(\\)\\[\\]\\-_|]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        if (cleanBaseName.length < 3) return@withContext null

        val localMatch = queryLocalLowBitrate(
            pattern = "%$cleanBaseName%",
            excludeUuid = station.stationuuid,
            excludeUrl = currentUrl,
            maxBitrateKbps = maxBitrateKbps
        )
        if (localMatch != null) return@withContext localMatch

        return@withContext try {
            val dtos = executeWithFailover { service ->
                service.searchStations(name = cleanBaseName.take(40), limit = 30)
            }
            val normalized = normalizeDtos(dtos)
            if (normalized.isNotEmpty()) {
                radioDao.upsertPreservingUserState(normalized)
            }
            normalized
                .filter {
                    it.stationuuid != station.stationuuid &&
                        it.urlResolved != currentUrl &&
                        it.bitrate in 16..maxBitrateKbps
                }
                .minByOrNull { kotlin.math.abs(it.bitrate - 32) }
        } catch (e: Exception) {
            Log.w("RadioRepository", "Low-bitrate mirror lookup failed: ${e.message}")
            null
        }
    }

    private fun queryLocalLowBitrate(
        pattern: String,
        excludeUuid: String,
        excludeUrl: String,
        maxBitrateKbps: Int
    ): StationEntity? {
        val sql = """
            SELECT stationuuid, name, url, urlResolved, tags, country, codec, bitrate,
                   clickCount, isFavorite, isRecent, lastPlayedTimestamp
            FROM stations
            WHERE name LIKE ?
              AND stationuuid != ?
              AND urlResolved != ?
              AND bitrate BETWEEN 16 AND ?
            ORDER BY ABS(bitrate - 32) ASC, clickCount DESC
            LIMIT 1
        """.trimIndent()

        database.openHelper.readableDatabase
            .query(sql, arrayOf(pattern, excludeUuid, excludeUrl, maxBitrateKbps.toString()))
            .use { cursor ->
                if (!cursor.moveToFirst()) return null
                return StationEntity(
                    stationuuid = cursor.getString(cursor.getColumnIndexOrThrow("stationuuid")),
                    name = cursor.getString(cursor.getColumnIndexOrThrow("name")),
                    url = cursor.getString(cursor.getColumnIndexOrThrow("url")),
                    urlResolved = cursor.getString(cursor.getColumnIndexOrThrow("urlResolved")),
                    tags = cursor.getString(cursor.getColumnIndexOrThrow("tags")),
                    country = cursor.getString(cursor.getColumnIndexOrThrow("country")),
                    codec = cursor.getString(cursor.getColumnIndexOrThrow("codec")),
                    bitrate = cursor.getInt(cursor.getColumnIndexOrThrow("bitrate")),
                    clickCount = cursor.getInt(cursor.getColumnIndexOrThrow("clickCount")),
                    isFavorite = cursor.getInt(cursor.getColumnIndexOrThrow("isFavorite")) == 1,
                    isRecent = cursor.getInt(cursor.getColumnIndexOrThrow("isRecent")) == 1,
                    lastPlayedTimestamp = cursor.getLong(cursor.getColumnIndexOrThrow("lastPlayedTimestamp"))
                )
            }
    }

    suspend fun clearNonFavorites() = withContext(Dispatchers.IO) {
        radioDao.clearNonFavorites()
        clearRoomQueryCache()
    }

    suspend fun clearRoomQueryCache() = withContext(Dispatchers.IO) {
        database.clearQueryCache()
        okHttpClient.connectionPool.evictAll()
    }

    fun trimCaches() {
        database.clearQueryCache()
        okHttpClient.connectionPool.evictAll()
    }

    fun getCurrentMirrorName(): String {
        return mirrors[currentMirrorIndex].removePrefix("https://").removeSuffix("/")
    }
}
