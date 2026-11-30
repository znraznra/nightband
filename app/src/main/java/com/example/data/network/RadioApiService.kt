package com.example.data.network

import retrofit2.http.GET
import retrofit2.http.Query

interface RadioApiService {

    @GET("json/stations/search")
    suspend fun getPagedTopStations(
        @Query("order") order: String = "clickcount",
        @Query("reverse") reverse: Boolean = true,
        @Query("hidebroken") hidebroken: Boolean = true,
        @Query("limit") limit: Int = 500,
        @Query("offset") offset: Int = 0
    ): List<RadioStationDto>

    @GET("json/stations/search")
    suspend fun searchStations(
        @Query("name") name: String? = null,
        @Query("tag") tag: String? = null,
        @Query("order") order: String = "clickcount",
        @Query("reverse") reverse: Boolean = true,
        @Query("hidebroken") hidebroken: Boolean = true,
        @Query("limit") limit: Int = 50
    ): List<RadioStationDto>
}
