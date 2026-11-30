package com.example.data.network

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class RadioStationDto(
    @Json(name = "stationuuid") val stationuuid: String?,
    @Json(name = "name") val name: String?,
    @Json(name = "url") val url: String?,
    @Json(name = "url_resolved") val urlResolved: String?,
    @Json(name = "tags") val tags: String?,
    @Json(name = "countrycode") val countryCode: String?,
    @Json(name = "country") val country: String?,
    @Json(name = "codec") val codec: String?,
    @Json(name = "bitrate") val bitrate: Int?,
    @Json(name = "clickcount") val clickCount: Int?
)
