package com.github.andreyasadchy.xtra.repository.datasource

import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.repository.GraphQLRepository
import com.github.andreyasadchy.xtra.repository.HelixRepository
import com.github.andreyasadchy.xtra.repository.LocalChannelFollowsRepository
import com.github.andreyasadchy.xtra.util.C

class FollowedStreamsDataSource(
    private val userId: String?,
    private val localChannelFollowsRepository: LocalChannelFollowsRepository,
    private val gqlHeaders: Map<String, String>,
    private val graphQLRepository: GraphQLRepository,
    private val helixHeaders: Map<String, String>,
    private val helixRepository: HelixRepository,
    private val enableIntegrity: Boolean,
    private val networkLibrary: String?,
    private val sort: String,
    private val recentChannelIds: List<String> = emptyList(),
    private val recentGameIds: List<String> = emptyList(),
) : PagingSource<Int, Stream>() {
    private var api: String? = null
    private var offset: String? = null

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Stream> {
        return if (!offset.isNullOrBlank()) {
            try {
                val result = loadFromApi(params)
                if (result is LoadResult.Page) {
                    LoadResult.Page(sortStreams(result.data), result.prevKey, result.nextKey)
                } else result
            } catch (e: Exception) {
                LoadResult.Error(e)
            }
        } else {
            val list = mutableListOf<Stream>()
            localChannelFollowsRepository.getAll().mapNotNull { it.userId }.takeIf { it.isNotEmpty() }?.let {
                try {
                    gqlQueryLocal(it)
                } catch (e: Exception) {
                    try {
                        if (!helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) helixLocal(it) else throw Exception()
                    } catch (e: Exception) {
                        null
                    }
                }
            }?.let {
                if (it is LoadResult.Error && it.throwable.message == C.FAILED_INTEGRITY_CHECK) {
                    return it
                }
                (it as? LoadResult.Page)?.data?.let { list.addAll(it) }
            }
            val result = if (!gqlHeaders[C.HEADER_TOKEN].isNullOrBlank() || !helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                try {
                    api = C.GQL
                    loadFromApi(params)
                } catch (e: Exception) {
                    try {
                        api = C.GQL_PERSISTED_QUERY
                        loadFromApi(params)
                    } catch (e: Exception) {
                        try {
                            api = C.HELIX
                            loadFromApi(params)
                        } catch (e: Exception) {
                            null
                        }
                    }
                }?.let {
                    if (it is LoadResult.Error && it.throwable.message == C.FAILED_INTEGRITY_CHECK) {
                        return it
                    }
                    it as? LoadResult.Page
                }
            } else null
            result?.data?.forEach { stream ->
                val item = list.find { it.channelId == stream.channelId }
                if (item == null) {
                    list.add(stream)
                }
            }
            val sortedList = sortStreams(list)
            LoadResult.Page(
                data = sortedList,
                prevKey = null,
                nextKey = result?.nextKey
            )
        }
    }


    private fun sortStreams(streams: List<Stream>): List<Stream> {
        return when (sort) {
            // The followed-live-streams endpoint does not expose Twitch's personalized
            // browse relevance score. Preserve its native order rather than silently
            // treating Recommended as Viewers (high to low).
            "RELEVANCE" -> {
                val channelCounts = recentChannelIds.groupingBy { it }.eachCount()
                val gameCounts = recentGameIds.groupingBy { it }.eachCount()
                val channelRecency = recentChannelIds.distinct().withIndex().associate { it.value to it.index }
                val gameRecency = recentGameIds.distinct().withIndex().associate { it.value to it.index }
                streams.sortedWith(
                    compareByDescending<Stream> { stream ->
                        stream.channelId?.let { channelCounts[it] } ?: 0
                    }.thenByDescending { stream ->
                        stream.gameId?.let { gameCounts[it] } ?: 0
                    }.thenByDescending { stream ->
                        stream.channelId?.let { channelRecency[it] }?.let { recentChannelIds.size - it } ?: 0
                    }.thenByDescending { stream ->
                        stream.gameId?.let { gameRecency[it] }?.let { recentGameIds.size - it } ?: 0
                    }.thenByDescending { it.createdAt.orEmpty() }
                        .thenByDescending { it.viewerCount ?: 0 }
                )
            }
            "VIEWER_COUNT" -> streams.sortedByDescending { it.viewerCount ?: 0 }
            "VIEWER_COUNT_ASC" -> streams.sortedBy { it.viewerCount ?: 0 }
            "RECENT" -> streams.sortedByDescending { it.createdAt.orEmpty() }
            else -> streams
        }
    }

    private suspend fun loadFromApi(params: LoadParams<Int>): LoadResult<Int, Stream> {
        return when (api) {
            C.GQL -> if (!gqlHeaders[C.HEADER_TOKEN].isNullOrBlank()) gqlQueryLoad(params) else throw Exception()
            C.GQL_PERSISTED_QUERY -> if (!gqlHeaders[C.HEADER_TOKEN].isNullOrBlank()) gqlLoad(params) else throw Exception()
            C.HELIX -> if (!helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) helixLoad(params) else throw Exception()
            else -> throw Exception()
        }
    }

    private suspend fun gqlQueryLoad(params: LoadParams<Int>): LoadResult<Int, Stream> {
        val response = graphQLRepository.loadQueryUserFollowedStreams(networkLibrary, gqlHeaders, 100, offset)
        if (enableIntegrity) {
            response.errors?.find { it.message == C.FAILED_INTEGRITY_CHECK }?.let { return LoadResult.Error(Exception(it.message)) }
        }
        val data = response.data!!.user!!.followedLiveUsers!!
        val items = data.edges!!
        val list = items.mapNotNull { item ->
            item?.node?.let {
                Stream(
                    id = it.stream?.id,
                    channelId = it.id,
                    channelLogin = it.login,
                    channelName = it.displayName,
                    channelImageURL = it.profileImageURL,
                    gameId = it.stream?.game?.id,
                    gameSlug = it.stream?.game?.slug,
                    gameName = it.stream?.game?.displayName,
                    title = it.stream?.broadcaster?.broadcastSettings?.title,
                    thumbnailURL = it.stream?.previewImageURL,
                    createdAt = it.stream?.createdAt?.toString(),
                    viewerCount = it.stream?.viewersCount,
                    tags = it.stream?.freeformTags?.mapNotNull { tag -> tag.name },
                )
            }
        }
        offset = items.lastOrNull()?.cursor?.toString()
        val nextPage = data.pageInfo?.hasNextPage != false
        return LoadResult.Page(
            data = list,
            prevKey = null,
            nextKey = if (!offset.isNullOrBlank() && nextPage) {
                (params.key ?: 1) + 1
            } else null
        )
    }

    private suspend fun gqlLoad(params: LoadParams<Int>): LoadResult<Int, Stream> {
        val response = graphQLRepository.loadFollowedStreams(networkLibrary, gqlHeaders, 100, offset)
        if (enableIntegrity) {
            response.errors?.find { it.message == C.FAILED_INTEGRITY_CHECK }?.let { return LoadResult.Error(Exception(it.message)) }
        }
        val data = response.data!!.currentUser.followedLiveUsers
        val items = data.edges
        val list = items.map { item ->
            item.node.let {
                Stream(
                    id = it.stream?.id,
                    channelId = it.id,
                    channelLogin = it.login,
                    channelName = it.displayName,
                    channelImageURL = it.profileImageURL,
                    gameId = it.stream?.game?.id,
                    gameSlug = it.stream?.game?.slug,
                    gameName = it.stream?.game?.displayName,
                    title = it.stream?.title,
                    thumbnailURL = it.stream?.previewImageURL,
                    createdAt = it.stream?.createdAt,
                    viewerCount = it.stream?.viewersCount,
                    tags = it.stream?.freeformTags?.mapNotNull { tag -> tag.name },
                )
            }
        }
        offset = items.lastOrNull()?.cursor
        val nextPage = data.pageInfo?.hasNextPage != false
        return LoadResult.Page(
            data = list,
            prevKey = null,
            nextKey = if (!offset.isNullOrBlank() && nextPage) {
                (params.key ?: 1) + 1
            } else null
        )
    }

    private suspend fun helixLoad(params: LoadParams<Int>): LoadResult<Int, Stream> {
        val response = helixRepository.getFollowedStreams(
            networkLibrary = networkLibrary,
            headers = helixHeaders,
            userId = userId,
            limit = 100,
            offset = offset,
        )
        val users = response.data.mapNotNull { it.channelId }.let {
            helixRepository.getUsers(
                networkLibrary = networkLibrary,
                headers = helixHeaders,
                ids = it,
            ).data
        }
        val list = response.data.map {
            Stream(
                id = it.id,
                channelId = it.channelId,
                channelLogin = it.channelLogin,
                channelName = it.channelName,
                channelImageURL = it.channelId?.let { id ->
                    users.find { user -> user.id == id }?.profileImageURL
                },
                gameId = it.gameId,
                gameName = it.gameName,
                title = it.title,
                thumbnailURL = it.thumbnailURL,
                createdAt = it.startedAt,
                viewerCount = it.viewerCount,
                tags = it.tags,
            )
        }
        offset = response.pagination?.cursor
        return LoadResult.Page(
            data = list,
            prevKey = null,
            nextKey = if (!offset.isNullOrBlank()) {
                (params.key ?: 1) + 1
            } else null
        )
    }

    private suspend fun gqlQueryLocal(ids: List<String>): LoadResult<Int, Stream> {
        val items = ids.chunked(100).map { list ->
            graphQLRepository.loadQueryUsersStream(networkLibrary, gqlHeaders, list).also { response ->
                if (enableIntegrity) {
                    response.errors?.find { it.message == C.FAILED_INTEGRITY_CHECK }?.let { return LoadResult.Error(Exception(it.message)) }
                }
            }
        }.flatMap { it.data!!.users!! }
        val list = items.mapNotNull { item ->
            item?.let {
                if (it.stream?.viewersCount != null) {
                    Stream(
                        id = it.stream.id,
                        channelId = it.id,
                        channelLogin = it.login,
                        channelName = it.displayName,
                        channelImageURL = it.profileImageURL,
                        gameId = it.stream.game?.id,
                        gameSlug = it.stream.game?.slug,
                        gameName = it.stream.game?.displayName,
                        title = it.stream.broadcaster?.broadcastSettings?.title,
                        thumbnailURL = it.stream.previewImageURL,
                        createdAt = it.stream.createdAt?.toString(),
                        viewerCount = it.stream.viewersCount,
                        tags = it.stream.freeformTags?.mapNotNull { tag -> tag.name },
                    )
                } else null
            }
        }
        return LoadResult.Page(
            data = list,
            prevKey = null,
            nextKey = null
        )
    }

    private suspend fun helixLocal(ids: List<String>): LoadResult<Int, Stream> {
        val items = ids.chunked(100).map {
            helixRepository.getStreams(
                networkLibrary = networkLibrary,
                headers = helixHeaders,
                ids = it,
            )
        }.flatMap { it.data }
        val users = items.mapNotNull { it.channelId }.chunked(100).map {
            helixRepository.getUsers(
                networkLibrary = networkLibrary,
                headers = helixHeaders,
                ids = it,
            )
        }.flatMap { it.data }
        val list = items.mapNotNull {
            if (it.viewerCount != null) {
                Stream(
                    id = it.id,
                    channelId = it.channelId,
                    channelLogin = it.channelLogin,
                    channelName = it.channelName,
                    channelImageURL = it.channelId?.let { id ->
                        users.find { user -> user.id == id }?.profileImageURL
                    },
                    gameId = it.gameId,
                    gameName = it.gameName,
                    title = it.title,
                    thumbnailURL = it.thumbnailURL,
                    createdAt = it.startedAt,
                    viewerCount = it.viewerCount,
                    tags = it.tags,
                )
            } else null
        }
        return LoadResult.Page(
            data = list,
            prevKey = null,
            nextKey = null
        )
    }

    override fun getRefreshKey(state: PagingState<Int, Stream>): Int? {
        return state.anchorPosition?.let { anchorPosition ->
            val anchorPage = state.closestPageToPosition(anchorPosition)
            anchorPage?.prevKey?.plus(1) ?: anchorPage?.nextKey?.minus(1)
        }
    }
}