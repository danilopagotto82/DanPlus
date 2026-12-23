package com.nuvio.tv.data.simkl

import javax.inject.Inject
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.decodeFromJsonElement

sealed interface SimklAllItemsRequest {
    val type: SimklMediaType?

    data class Bootstrap(override val type: SimklMediaType) : SimklAllItemsRequest

    data class Changes(val dateFrom: String) : SimklAllItemsRequest {
        override val type: SimklMediaType? = null
    }

    data object CurrentIds : SimklAllItemsRequest {
        override val type: SimklMediaType? = null
    }
}

interface SimklSyncRemote {
    suspend fun fetchActivities(): SimklActivities
    suspend fun fetchAllItems(request: SimklAllItemsRequest): SimklAllItemsResponse
    suspend fun fetchPlayback(): List<SimklPlaybackSession>

    suspend fun fetchActivities(owner: SimklAuthScope?): SimklActivities = fetchActivities()
    suspend fun fetchAllItems(request: SimklAllItemsRequest, owner: SimklAuthScope?): SimklAllItemsResponse =
        fetchAllItems(request)
    suspend fun fetchPlayback(owner: SimklAuthScope?): List<SimklPlaybackSession> = fetchPlayback()
}

class SimklApiSyncRemote @Inject constructor(
    private val client: SimklApiClient
) : SimklSyncRemote {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    override suspend fun fetchActivities(): SimklActivities = fetchActivities(null)

    override suspend fun fetchActivities(owner: SimklAuthScope?): SimklActivities = client.execute(
        SimklApiRequest(SimklHttpMethod.GET, "/sync/activities"),
        expectedAuthScope = owner
    ).body.decode()

    override suspend fun fetchAllItems(request: SimklAllItemsRequest): SimklAllItemsResponse =
        fetchAllItems(request, null)

    override suspend fun fetchAllItems(
        request: SimklAllItemsRequest,
        owner: SimklAuthScope?
    ): SimklAllItemsResponse {
        val path = request.type?.let { type -> "/sync/all-items/${type.apiValue}" } ?: "/sync/all-items"
        val query = when (request) {
            is SimklAllItemsRequest.Bootstrap -> mapOf(
                "extended" to "full_anime_seasons",
                "episode_watched_at" to "yes",
                "episode_tvdb_id" to "yes",
                "include_all_episodes" to "yes",
                "language" to "en"
            )
            is SimklAllItemsRequest.Changes -> mapOf(
                "date_from" to request.dateFrom,
                "extended" to "full_anime_seasons",
                "episode_watched_at" to "yes",
                "episode_tvdb_id" to "yes",
                "include_all_episodes" to "yes",
                "language" to "en"
            )
            SimklAllItemsRequest.CurrentIds -> mapOf("extended" to "simkl_ids_only")
        }
        return client.execute(
            SimklApiRequest(SimklHttpMethod.GET, path, query),
            expectedAuthScope = owner
        ).body.decodeAllItems()
    }

    override suspend fun fetchPlayback(): List<SimklPlaybackSession> = fetchPlayback(null)

    override suspend fun fetchPlayback(owner: SimklAuthScope?): List<SimklPlaybackSession> = client.execute(
        SimklApiRequest(SimklHttpMethod.GET, "/sync/playback"),
        expectedAuthScope = owner
    ).body.decode()

    private inline fun <reified T> String.decode(): T = json.decodeFromString(this)

    private fun String.decodeAllItems(): SimklAllItemsResponse {
        val element = json.parseToJsonElement(this)
        return when {
            element is JsonNull -> SimklAllItemsResponse()
            element is JsonArray && element.isEmpty() -> SimklAllItemsResponse()
            else -> json.decodeFromJsonElement(element)
        }
    }
}
