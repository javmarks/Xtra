package com.github.andreyasadchy.xtra.ui.chat

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.util.Base64
import android.util.JsonReader
import android.util.JsonToken
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.XtraApp
import com.bumptech.glide.Glide
import com.github.andreyasadchy.xtra.model.chat.Badge
import com.github.andreyasadchy.xtra.model.chat.ChannelPointReward
import com.github.andreyasadchy.xtra.model.chat.WatchStreakInfo
import com.github.andreyasadchy.xtra.model.chat.ChatMessage
import com.github.andreyasadchy.xtra.model.chat.Chatter
import com.github.andreyasadchy.xtra.model.chat.CheerEmote
import com.github.andreyasadchy.xtra.model.chat.Emote
import com.github.andreyasadchy.xtra.model.chat.NamePaint
import com.github.andreyasadchy.xtra.model.chat.Poll
import com.github.andreyasadchy.xtra.model.chat.Prediction
import com.github.andreyasadchy.xtra.model.chat.Raid
import com.github.andreyasadchy.xtra.model.chat.RecentEmote
import com.github.andreyasadchy.xtra.model.chat.RoomState
import com.github.andreyasadchy.xtra.model.chat.STVBadge
import com.github.andreyasadchy.xtra.model.chat.STVUser
import com.github.andreyasadchy.xtra.model.chat.TwitchBadge
import com.github.andreyasadchy.xtra.model.chat.TwitchEmote
import com.github.andreyasadchy.xtra.model.chat.TopGifter
import com.github.andreyasadchy.xtra.model.chat.VideoChatMessage
import com.github.andreyasadchy.xtra.model.ui.TranslatedChannel
import com.github.andreyasadchy.xtra.model.helix.user.User
import com.github.andreyasadchy.xtra.model.gql.chat.PinnedChatResponse
import com.github.andreyasadchy.xtra.model.helix.chat.PinnedChatMessageResponse
import com.github.andreyasadchy.xtra.repository.GraphQLRepository
import com.github.andreyasadchy.xtra.repository.HelixRepository
import com.github.andreyasadchy.xtra.repository.PlayerRepository
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.github.andreyasadchy.xtra.util.chat.ChatReadIRCSocket
import com.github.andreyasadchy.xtra.util.chat.ChatReadWebSocket
import com.github.andreyasadchy.xtra.util.chat.ChatReadWebSocketManager
import com.github.andreyasadchy.xtra.util.chat.ChatUtils
import com.github.andreyasadchy.xtra.util.chat.ChatWriteIRCSocket
import com.github.andreyasadchy.xtra.util.chat.ChatWriteWebSocket
import com.github.andreyasadchy.xtra.util.chat.EventSubUtils
import com.github.andreyasadchy.xtra.util.chat.EventSubWebSocket
import com.github.andreyasadchy.xtra.util.chat.ModerationEventSubManager
import com.github.andreyasadchy.xtra.util.chat.HermesWebSocket
import com.github.andreyasadchy.xtra.util.chat.PubSubUtils
import com.github.andreyasadchy.xtra.util.chat.STVEventApiUtils
import com.github.andreyasadchy.xtra.util.chat.STVEventApiWebSocket
import com.github.andreyasadchy.xtra.util.prefs
import com.github.andreyasadchy.xtra.util.tokenPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Timer
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterOutputStream
import kotlin.concurrent.scheduleAtFixedRate
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class ChatViewModel(
    private val applicationContext: Context,
    private val graphQLRepository: GraphQLRepository,
    private val helixRepository: HelixRepository,
    private val playerRepository: PlayerRepository,
    private val json: Json,
    private val moderationEventSubManager: ModerationEventSubManager,
    private val chatReadWebSocketManager: ChatReadWebSocketManager,
) : ViewModel() {

    val integrity = MutableSharedFlow<String?>()

    private var chatReadIRCSocket: ChatReadIRCSocket? = null
    private var chatWriteIRCSocket: ChatWriteIRCSocket? = null
    private var chatReadWebSocket: ChatReadWebSocket? = null
    private var chatWriteWebSocket: ChatWriteWebSocket? = null
    private var chatReadJob: Job? = null
    private var sharedChatReadChannelLogin: String? = null
    private var chatWriteJob: Job? = null
    private var eventSub: EventSubWebSocket? = null
    private var moderationEventSubListener: EventSubWebSocket.Listener? = null
    private var moderationEventSubChannelId: String? = null
    private var sharedChatEventSubListener: EventSubWebSocket.Listener? = null
    private var sharedChatEventSubChannelId: String? = null
    private var hermesWebSocket: HermesWebSocket? = null
    private var pubSubJob: Job? = null
    private var stvEventApi: STVEventApiWebSocket? = null
    private var stvEventApiJob: Job? = null
    private var stvUserId: String? = null
    private var stvLastPresenceUpdate: Long? = null
    private val allEmotes = mutableListOf<String>()
    private val seenBitsBadgeEvents = ConcurrentHashMap.newKeySet<String>()
    private var usedRaidId: String? = null
    private var usedPollId: String? = null
    private var pollTimeoutJob: Job? = null
    private var usedPredictionId: String? = null
    private var predictionTimeoutJob: Job? = null
    private var pinnedChatExpiryJob: Job? = null
    private var sharedChatRefreshJob: Job? = null
    private var channelPointsRetryJob: Job? = null
    private var started = false
    // Ignore the first ROOMSTATE snapshot after each connection; it is a baseline, not a mode change.
    private var roomStateInitialized = false
    private var rendererResourcesLoaded = false
    var autoReconnect = true

    private var chatReplayManager: ChatReplayManager? = null
    private var chatReplayManagerLocal: ChatReplayManagerLocal? = null

    val recentEmotes by lazy { playerRepository.loadRecentEmotesFlow() }
    val hasRecentEmotes = MutableStateFlow(false)
    val userEmotes = mutableListOf<Emote>()
    private var loadedUserEmotes = false
    val localTwitchEmotes = mutableListOf<TwitchEmote>()
    val thirdPartyEmotes = mutableListOf<Emote>()
    val globalBadges = mutableListOf<TwitchBadge>()
    val channelBadges = mutableListOf<TwitchBadge>()
    val cheerEmotes = mutableListOf<CheerEmote>()

    val roomState = MutableStateFlow<RoomState?>(null)
    val raid = MutableStateFlow<Raid?>(null)
    val raidClicked = MutableStateFlow<Raid?>(null)
    var raidClosed = false
    val poll = MutableStateFlow<Poll?>(null)
    var pollClosed = false
    val pollSecondsLeft = MutableStateFlow<Int?>(null)
    var pollTimer: Timer? = null
    val prediction = MutableStateFlow<Prediction?>(null)
    var predictionClosed = false
    val predictionSecondsLeft = MutableStateFlow<Int?>(null)
    var predictionTimer: Timer? = null
    private val _streamInfo = MutableStateFlow<PubSubUtils.StreamInfo?>(null)
    val sharedChatParticipants = MutableStateFlow<List<String>>(emptyList())
    // True only when Twitch confirms this broadcaster is in a native Shared Chat session.
    val isNativeSharedChatActive = MutableStateFlow(false)
    // Event timestamp drives the short-lived Twitch-style start banner without replaying it later.
    val sharedChatStartedAt = MutableStateFlow<Long?>(null)
    private var lastSharedChatStartedSessionId: String? = null
    private var sharedChatSessionSnapshotInitialized = false
    // Twitch-authoritative badge selection reported by the authenticated USERSTATE message.
    val userChatBadges = MutableStateFlow<List<Badge>?>(null)
    val channelPointsBalance = MutableStateFlow<Int?>(null)
    val channelPointRewards = MutableStateFlow<List<ChannelPointReward>>(emptyList())
    val channelPointRewardsStatus = MutableStateFlow("Not loaded")
    val watchStreak = MutableStateFlow<WatchStreakInfo?>(null)
    private var watchStreakChannelId: String? = null
    private var watchStreakChannelLogin: String? = null
    private val watchStreakUpdateLock = Any()
    val watchStreakStatus = MutableStateFlow("Not loaded")
    val pinnedChatMessage = MutableStateFlow<PinnedChatMessageResponse.PinnedMessage?>(null)
    val moderationLogs = MutableStateFlow<List<String>>(emptyList())
    val sharedChatParticipantUsers = MutableStateFlow<List<User>>(emptyList())
    // Top Gifters is scoped to the current live stream and uses the existing EventSub chat feed.
    val topGifters = MutableStateFlow<List<TopGifter>>(emptyList())
    private val topGifterTotals = linkedMapOf<String, TopGifter>()
    private val seenTopGifterEventIds = LinkedHashSet<String>()
    private val seenCommunityGiftIds = LinkedHashSet<String>()
    private val requestedTopGifterProfileIds = ConcurrentHashMap.newKeySet<String>()
    // Source-channel IDs observed in actual Shared Chat messages; dedupe profile lookups.
    private val resolvedSharedChatSourceIds = ConcurrentHashMap.newKeySet<String>()
    // Badge catalogs for confirmed Shared Chat broadcasters; requests are deduplicated by channel ID.
    val sourceChannelBadges = ConcurrentHashMap<String, List<TwitchBadge>>()
    private val requestedSourceBadgeChannelIds = ConcurrentHashMap.newKeySet<String>()
    val streamInfo: StateFlow<PubSubUtils.StreamInfo?> = _streamInfo
    private val _playbackMessage = MutableStateFlow<PubSubUtils.PlaybackMessage?>(null)
    val playbackMessage: StateFlow<PubSubUtils.PlaybackMessage?> = _playbackMessage
    var streamId: String? = null
    private val rewardList = mutableListOf<ChatMessage>()
    val namePaints = mutableListOf<NamePaint>()
    val stvBadges = mutableListOf<STVBadge>()
    val personalEmoteSets = mutableMapOf<String, List<Emote>>()
    val stvUsers = mutableListOf<STVUser>()
    var channelSTVEmoteSetId: String? = null
    var userSTVEmoteSetId: String? = null
    val translateAllMessages = MutableStateFlow<Boolean?>(null)

    val reloadMessages = MutableStateFlow(0)
    val hideRaid = MutableStateFlow(false)
    val hidePoll = MutableStateFlow(false)
    val hidePrediction = MutableStateFlow(false)

    // Buffer UI updates so a busy RecyclerView cannot stall the socket callback while it holds messageMutex.
    val newMessage = MutableSharedFlow<Triple<ChatMessage, Int, Int>>(extraBufferCapacity = 64)
    val addMessages = MutableSharedFlow<Pair<List<ChatMessage>, Int>>()
    val removeMessages = MutableSharedFlow<Int>()
    val updateUserMessages = MutableSharedFlow<String>()
    val userEmotesUpdated = MutableSharedFlow<Unit>()
    val thirdPartyEmotesUpdated = MutableSharedFlow<Unit>()

    private var messageLimit = 600
    // Serializes list mutation and adapter notifications when IRC/EventSub callbacks overlap.
    private val messageMutex = Mutex()
    private val moderationLogMutex = Mutex()
    // Twitch message IDs are stable across duplicate deliveries from overlapping connections.
    // Keep a bounded recent-ID cache so genuine repeated text with a new ID is never hidden.
    private val seenChatMessageIds = LinkedHashMap<String, Unit>()
    val chatMessages = mutableListOf<ChatMessage>()
    val autoCompleteList = mutableListOf<Any?>()
    // Keep autocomplete usernames bounded independently from emotes and saved suggestions.
    private val chatters = LinkedHashMap<String, Chatter>()
    private val maxCachedChatters = 1_000

    fun startLive(networkLibrary: String?, recentMessagesUrl: String?, channelId: String?, channelLogin: String?, channelName: String?, streamId: String?) {
        // Reset session-scoped rankings even when the existing channel reader can be reused.
        if (this.streamId != streamId) {
            clearTopGifters()
            this.streamId = streamId
        }
        // The shared read-socket manager stores its connection in chatReadJob, not chatReadWebSocket.
        // Avoid tearing down and re-registering an already-active shared reader when the chat view is recreated.
        if (started && sharedChatReadChannelLogin == channelLogin && chatReadJob?.isActive == true) return
        if (chatReadIRCSocket == null && chatReadWebSocket == null && eventSub == null && channelLogin != null) {
            messageLimit = applicationContext.prefs().getInt(C.CHAT_LIMIT, 600)
            startLiveChat(channelId, channelLogin)
            startLiveRefreshJobs(channelId, channelLogin)
            addChatter(channelName)
            loadEmotes(channelId, channelLogin)
            if (applicationContext.prefs().getBoolean(C.CHAT_RECENT, true)) {
                loadRecentMessages(networkLibrary, recentMessagesUrl, channelLogin)
            }
            val isLoggedIn = !applicationContext.tokenPrefs().getString(C.USERNAME, null).isNullOrBlank() &&
                    (!TwitchApiHelper.getGQLHeaders(applicationContext, true)[C.HEADER_TOKEN].isNullOrBlank() ||
                            !TwitchApiHelper.getHelixHeaders(applicationContext)[C.HEADER_TOKEN].isNullOrBlank())
            if (isLoggedIn) {
                loadUserEmotes(channelId)
            }
        }
    }

    private fun refreshChannelPointsBalance(channelLogin: String?) {
        if (channelLogin.isNullOrBlank()) {
            channelPointRewardsStatus.value = "Missing channel login"
            return
        }
        val headers = TwitchApiHelper.getGQLHeaders(applicationContext, true)
        if (headers[C.HEADER_TOKEN].isNullOrBlank()) {
            channelPointRewardsStatus.value = "Twitch sign-in token is missing"
            return
        }
        channelPointRewardsStatus.value = "Loading rewards…"
        viewModelScope.launch {
            try {
                val response = graphQLRepository.loadChannelPointsContext(
                    applicationContext.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                    headers,
                    channelLogin,
                )
                if (applicationContext.prefs().getBoolean(C.ENABLE_INTEGRITY, false)) {
                    response.errors?.find { it.message == C.FAILED_INTEGRITY_CHECK }?.let {
                        integrity.emit("refresh")
                        return@launch
                    }
                }
                val channel = response.data?.community?.channel
                // Do not erase a previously loaded balance/reward list on a partial
                // GraphQL response; transient Twitch failures must not hide the UI.
                channel?.self?.communityPoints?.balance?.let { channelPointsBalance.value = it }
                val settings = channel?.communityPointsSettings
                if (settings != null) channelPointRewards.value = if (settings.isEnabled == true) {
                    settings.customRewards.orEmpty().mapNotNull { reward ->
                        val id = reward.id?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                        val title = reward.title?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                        ChannelPointReward(
                            id = id, title = title, cost = reward.cost, prompt = reward.prompt,
                            enabled = reward.isEnabled == true, inStock = reward.isInStock != false,
                            paused = reward.isPaused == true, userInputRequired = reward.isUserInputRequired == true, url1x = reward.image?.url1x,
                            url2x = reward.image?.url2x, url4x = reward.image?.url4x,
                        )
                    }.sortedBy { it.cost ?: Int.MAX_VALUE }
                } else emptyList()
                channelPointRewardsStatus.value = when {
                    response.errors?.isNotEmpty() == true -> "Twitch GraphQL error: ${response.errors.firstOrNull()?.message ?: "unknown error"}"
                    channel == null -> "Twitch response did not include channel data"
                    settings == null -> "Twitch response did not include communityPointsSettings"
                    settings.isEnabled != true -> "Channel Points rewards are disabled in Twitch's response"
                    channelPointRewards.value.isEmpty() -> "Twitch returned settings but no usable custom rewards"
                    else -> "Loaded ${channelPointRewards.value.size} custom reward(s)"
                }
            } catch (e: Exception) {
                channelPointRewardsStatus.value = "Request failed: ${e.javaClass.simpleName}: ${e.message ?: "no details"}"
            }
        }
    }

    fun redeemChannelPointReward(
        channelId: String,
        channelLogin: String?,
        reward: ChannelPointReward,
        textInput: String,
        onResult: (Boolean, String?) -> Unit,
    ) {
        if (channelId.isBlank() || reward.id.isNullOrBlank() || reward.title.isNullOrBlank() || reward.cost == null) {
            onResult(false, "Required reward information is missing")
            return
        }
        viewModelScope.launch {
            try {
                val headers = TwitchApiHelper.getGQLHeaders(applicationContext, true)
                if (headers[C.HEADER_TOKEN].isNullOrBlank()) {
                    onResult(false, "Please sign in to Twitch again")
                    return@launch
                }
                val response = graphQLRepository.redeemChannelPointReward(
                    applicationContext.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                    headers,
                    channelId,
                    reward.id,
                    reward.title,
                    reward.cost,
                    reward.prompt,
                    textInput,
                )
                val error = response.errors?.firstOrNull()?.message
                if (!error.isNullOrBlank()) {
                    onResult(false, error)
                } else {
                    onResult(true, null)
                    refreshChannelPointsBalance(channelLogin)
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                onResult(false, e.message ?: "Could not redeem this reward")
            }
        }
    }

    private suspend fun <T> loadSTVWithRetry(request: suspend () -> T): T {
        var lastError: Exception? = null
        repeat(3) { attempt ->
            try {
                return request()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                lastError = e
                if (attempt < 2) delay(400L * (attempt + 1))
            }
        }
        throw lastError ?: IllegalStateException("7TV request failed")
    }

    fun refreshWatchStreakForUi(channelId: String?) = refreshWatchStreak(channelId)

    private fun refreshWatchStreak(channelId: String?) {
        if (channelId.isNullOrBlank()) {
            watchStreakStatus.value = "Missing channel ID"
            return
        }
        val headers = TwitchApiHelper.getGQLHeaders(applicationContext, true).toMutableMap().apply {
            put(C.HEADER_CLIENT_ID, "kimne78kx3ncx6brgo4mv6wki5h1ko")
        }
        if (headers[C.HEADER_TOKEN].isNullOrBlank()) {
            watchStreakStatus.value = "Twitch sign-in token is missing"
            return
        }
        watchStreakStatus.value = "Loading watch streak…"
        viewModelScope.launch {
            try {
                val response = graphQLRepository.loadWatchStreak(
                    applicationContext.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                    headers,
                    channelId,
                )
                if (applicationContext.prefs().getBoolean(C.ENABLE_INTEGRITY, false)) {
                    response.errors?.find { it.message == C.FAILED_INTEGRITY_CHECK }?.let {
                        watchStreakStatus.value = "Integrity check failed"
                        integrity.emit("refresh")
                        return@launch
                    }
                }
                response.errors?.firstOrNull()?.let {
                    watchStreakStatus.value = "Twitch GraphQL error: ${it.message}"
                    return@launch
                }
                val channel = response.data?.channel
                if (channel == null) {
                    watchStreakStatus.value = "Twitch returned incomplete Watch Streak data"
                    return@launch
                }
                if (channel.id != channelId) {
                    watchStreakStatus.value = "Twitch returned a different channel ID (requested $channelId, received ${channel.id ?: "missing"})"
                    return@launch
                }
                val self = channel.self
                if (self == null) {
                    watchStreakStatus.value = "Twitch returned incomplete Watch Streak data"
                    return@launch
                }
                val milestone = self.watchStreakMilestone
                val parsedStreak = if (milestone == null) {
                    null
                } else {
                    val viewerMilestone = milestone.watchStreakMilestone
                    val count = viewerMilestone?.value?.toIntOrNull()
                    if (viewerMilestone == null || count == null) {
                        watchStreakStatus.value = "Twitch returned incomplete Watch Streak data"
                        return@launch
                    }
                    WatchStreakInfo(
                        count = count,
                        threshold = milestone.watchStreakThreshold,
                        bonusPoints = milestone.watchStreakCopoBonus,
                        state = milestone.state,
                        expiresAt = milestone.expiresAt,
                        milestoneId = viewerMilestone.id,
                        shareStatus = viewerMilestone.shareStatus.orEmpty(),
                    )
                }
                if (parsedStreak == null) {
                    synchronized(watchStreakUpdateLock) {
                        if (watchStreakChannelId == channelId) watchStreak.value = null
                        watchStreakChannelId = channelId
                    }
                } else {
                    updateWatchStreakFromTwitch(
                        channelId = channelId,
                        channelName = watchStreakChannelLogin ?: channelId,
                        incoming = parsedStreak,
                        notifyWhenFirstSeen = false,
                    )
                }
                watchStreakStatus.value = if (parsedStreak == null) {
                    "No active watch streak returned by Twitch"
                } else {
                    buildString {
                        append("Twitch returned count=${parsedStreak.count}")
                        append(" · state=${parsedStreak.state.ifBlank { "missing" }}")
                        append(" · threshold=${parsedStreak.threshold}")
                        append(" · bonus=${parsedStreak.bonusPoints}")
                        append(" · milestoneId=${parsedStreak.milestoneId ?: "missing"}")
                        append(" · shareStatus=${parsedStreak.shareStatus.ifBlank { "missing" }}")
                        append(" · expiresAt=${parsedStreak.expiresAt ?: "missing"}")
                    }
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                watchStreakStatus.value = "Request failed: ${e.javaClass.simpleName}: ${e.message ?: "no details"}"
                // Keep the last known streak during transient GraphQL/network failures.
            }
        }
    }

    // IRC, EventSub and GraphQL can report the same milestone in different orders.
    // Keep the highest Twitch-confirmed count and persist the last notified count per channel.
    private fun updateWatchStreakFromTwitch(
        channelId: String,
        channelName: String,
        incoming: WatchStreakInfo,
        notifyWhenFirstSeen: Boolean,
    ) {
        synchronized(watchStreakUpdateLock) {
            val current = if (watchStreakChannelId == channelId) watchStreak.value else null
            val increased = current != null && incoming.count > current.count
            val firstEvent = current == null && notifyWhenFirstSeen
            val lastNotifiedKey = "watch_streak_last_notified_$channelId"
            val lastNotified = applicationContext.prefs().getInt(lastNotifiedKey, 0)
            if ((increased || firstEvent) && incoming.count > lastNotified) {
                applicationContext.prefs().edit().putInt(lastNotifiedKey, incoming.count).apply()
                notifyWatchStreakIncreased(channelId, channelName, incoming.count)
            }

            // Never let a delayed response or duplicate event move the displayed count backwards.
            if (current == null || incoming.count >= current.count) {
                watchStreakChannelId = channelId
                watchStreak.value = if (current != null && incoming.count == current.count) {
                    incoming.copy(
                        bonusPoints = if (incoming.bonusPoints > 0) incoming.bonusPoints else current.bonusPoints,
                        milestoneId = incoming.milestoneId ?: current.milestoneId,
                        shareStatus = incoming.shareStatus.ifBlank { current.shareStatus },
                        expiresAt = incoming.expiresAt ?: current.expiresAt,
                    )
                } else incoming

                // Twitch supplies expiresAt for an at-risk streak; never infer this from stream status.
                if (incoming.count >= 3 && !incoming.expiresAt.isNullOrBlank()) {
                    notifyWatchStreakAtRisk(channelId, channelName, incoming.count, incoming.expiresAt)
                }
            }
        }
    }

    private fun notifyWatchStreakAtRisk(channelId: String, channelName: String, count: Int, expiresAt: String) {
        val prefs = applicationContext.prefs()
        if (!prefs.getBoolean(C.WATCH_STREAK_NOTIFICATIONS_ENABLED, false)) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return

        val expiryMillis = runCatching { java.time.Instant.parse(expiresAt).toEpochMilli() }.getOrNull() ?: return
        if (expiryMillis <= System.currentTimeMillis()) return

        val lastExpiryKey = "watch_streak_at_risk_notified_$channelId"
        if (prefs.getString(lastExpiryKey, null) == expiresAt) return

        val notificationManager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val notificationChannelId = applicationContext.getString(R.string.notification_watch_streak_channel_id)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            notificationManager.getNotificationChannel(notificationChannelId) == null
        ) {
            notificationManager.createNotificationChannel(
                NotificationChannel(
                    notificationChannelId,
                    applicationContext.getString(R.string.notification_watch_streak_channel_title),
                    NotificationManager.IMPORTANCE_DEFAULT,
                )
            )
        }
        val notification = NotificationCompat.Builder(applicationContext, notificationChannelId)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(applicationContext.getString(R.string.watch_streak_at_risk_title))
            .setContentText(applicationContext.getString(R.string.watch_streak_at_risk_text, channelName, count))
            .setAutoCancel(true)
            .build()
        notificationManager.notify((channelId + "_at_risk").hashCode(), notification)
        prefs.edit().putString(lastExpiryKey, expiresAt).apply()
    }

    private fun notifyWatchStreakIncreased(channelId: String, channelName: String, count: Int) {
        val prefs = applicationContext.prefs()
        if (!prefs.getBoolean(C.WATCH_STREAK_NOTIFICATIONS_ENABLED, false)) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return

        val notificationManager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val notificationChannelId = applicationContext.getString(R.string.notification_watch_streak_channel_id)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            notificationManager.getNotificationChannel(notificationChannelId) == null
        ) {
            notificationManager.createNotificationChannel(
                NotificationChannel(
                    notificationChannelId,
                    applicationContext.getString(R.string.notification_watch_streak_channel_title),
                    NotificationManager.IMPORTANCE_DEFAULT,
                )
            )
        }
        val notification = NotificationCompat.Builder(applicationContext, notificationChannelId)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(applicationContext.getString(R.string.watch_streak_increased_title))
            .setContentText(applicationContext.getString(R.string.watch_streak_increased_text, channelName, count))
            .setAutoCancel(true)
            .build()
        notificationManager.notify(channelId.hashCode(), notification)
    }

    private suspend fun notifyBitsBadgeEarned(
        event: JSONObject,
        networkLibrary: String?,
        helixHeaders: Map<String, String>,
        accountId: String?,
        channelLogin: String,
    ) {
        val prefs = applicationContext.prefs()
        if (!prefs.getBoolean(C.BITS_BADGE_NOTIFICATIONS_ENABLED, false)) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        if (accountId.isNullOrBlank() || event.optString("chatter_user_id") != accountId) return
        if (event.optString("notice_type") != "bits_badge_tier") return

        val tier = event.optJSONObject("bits_badge_tier")?.optInt("tier", 0) ?: 0
        if (tier <= 0) return
        val eventId = event.optString("message_id").takeIf { it.isNotBlank() } ?: return
        val storedIds = prefs.getStringSet("bits_badge_notified_event_ids", emptySet()).orEmpty()
        if (eventId in storedIds || !seenBitsBadgeEvents.add(eventId)) return
        var notificationPosted = false

        try {
            var badge = synchronized(globalBadges) {
                globalBadges.firstOrNull { it.setId.equals("bits", ignoreCase = true) && it.version == tier.toString() }
            }
            if (badge == null) {
                val response = helixRepository.getGlobalBadges(networkLibrary, helixHeaders)
                val bitsSet = response.data.firstOrNull { it.setId.equals("bits", ignoreCase = true) }
                val version = bitsSet?.versions?.firstOrNull { it.id == tier.toString() }
                if (version != null) {
                    badge = TwitchBadge(
                        setId = "bits",
                        version = tier.toString(),
                        url1x = version.url1x,
                        url2x = version.url2x,
                        url4x = version.url4x,
                        title = version.title,
                        description = version.description,
                        clickAction = version.clickAction,
                        clickUrl = version.clickUrl,
                    )
                    synchronized(globalBadges) { globalBadges.add(badge!!) }
                }
            }
            val resolvedBadge = badge ?: return
            val badgeName = resolvedBadge.title?.takeIf { it.isNotBlank() } ?: return
            val imageUrl = resolvedBadge.url2x ?: resolvedBadge.url1x ?: resolvedBadge.url4x
            val bitmap = if (!imageUrl.isNullOrBlank()) {
                withContext(Dispatchers.IO) {
                    runCatching {
                        val target = Glide.with(applicationContext).asBitmap().load(imageUrl).submit()
                        try {
                            target.get()
                        } finally {
                            Glide.with(applicationContext).clear(target)
                        }
                    }.getOrNull()
                }
            } else null

            val channelName = event.optString("source_broadcaster_user_name")
                .takeIf { it.isNotBlank() }
                ?: event.optString("broadcaster_user_name").takeIf { it.isNotBlank() }
                ?: channelLogin
            val notificationManager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val notificationChannelId = applicationContext.getString(R.string.notification_bits_badge_channel_id)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                notificationManager.getNotificationChannel(notificationChannelId) == null
            ) {
                notificationManager.createNotificationChannel(
                    NotificationChannel(
                        notificationChannelId,
                        applicationContext.getString(R.string.notification_bits_badge_channel_title),
                        NotificationManager.IMPORTANCE_DEFAULT,
                    )
                )
            }
            val builder = NotificationCompat.Builder(applicationContext, notificationChannelId)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(applicationContext.getString(R.string.bits_badge_earned_title))
                .setContentText(applicationContext.getString(R.string.bits_badge_earned_text, badgeName, channelName))
                .setAutoCancel(true)
            if (bitmap != null) {
                builder.setLargeIcon(bitmap)
                    .setStyle(NotificationCompat.BigPictureStyle().bigPicture(bitmap).bigLargeIcon(bitmap))
            }
            notificationManager.notify(("bits_badge_$eventId").hashCode(), builder.build())

            val updatedIds = prefs.getStringSet("bits_badge_notified_event_ids", emptySet())?.toMutableSet() ?: mutableSetOf()
            updatedIds.add(eventId)
            while (updatedIds.size > 100) updatedIds.remove(updatedIds.first())
            prefs.edit().putStringSet("bits_badge_notified_event_ids", updatedIds).apply()
            notificationPosted = true
        } finally {
            if (!notificationPosted) seenBitsBadgeEvents.remove(eventId)
        }
    }

    fun shareWatchStreak(channelId: String?, onResult: (Boolean, String?) -> Unit) {
        if (channelId.isNullOrBlank()) {
            onResult(false, "Channel information is missing")
            return
        }
        val streak = watchStreak.value
        val milestoneId = streak?.milestoneId
        if (streak == null || milestoneId.isNullOrBlank() || streak.shareStatus != "CAN_SHARE") {
            onResult(false, "Twitch has not made this Watch Streak shareable")
            return
        }
        viewModelScope.launch {
            try {
                val headers = TwitchApiHelper.getGQLHeaders(applicationContext, true).toMutableMap().apply {
                    // ShareMilestone is an Android-client mutation; do not use the web client ID used by RewardList.
                    put(C.HEADER_CLIENT_ID, "kd1unb4b3q4t58fwlpcbzcbnm76a8fp")
                }
                if (headers[C.HEADER_TOKEN].isNullOrBlank()) {
                    onResult(false, "Please sign in to Twitch again")
                    return@launch
                }
                val response = graphQLRepository.shareWatchStreak(
                    applicationContext.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                    headers,
                    channelId,
                    milestoneId,
                )
                val error = response.errors?.firstOrNull()?.message
                val payload = response.data?.shareViewerMilestone
                when {
                    !error.isNullOrBlank() -> onResult(false, error)
                    payload == null -> onResult(false, "Twitch did not confirm the share")
                    !payload.error?.code.isNullOrBlank() -> onResult(false, payload.error?.code)
                    else -> {
                        watchStreak.value = streak.copy(shareStatus = "SHARED")
                        onResult(true, null)
                        refreshWatchStreak(channelId)
                    }
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                onResult(false, e.message ?: "Could not share Watch Streak")
            }
        }
    }

    private var pinnedChatRefreshGeneration = 0

    fun refreshPinnedChatMessage(channelId: String?) {
        if (channelId.isNullOrBlank()) return
        val generation = ++pinnedChatRefreshGeneration
        viewModelScope.launch {
            val networkLibrary = applicationContext.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP)
            var fetchSucceeded = false
            val pinned = try {
                // Twitch's viewer-facing web client exposes pinned chat through this public GQL query.
                val response = graphQLRepository.loadPinnedChatMessage(
                    networkLibrary,
                    TwitchApiHelper.getGQLHeaders(applicationContext).toMutableMap().apply {
                        // GetPinnedChat is a Twitch web-client persisted query; use the web Client-ID.
                        put(C.HEADER_CLIENT_ID, "kimne78kx3ncx6brgo4mv6wki5h1ko")
                    },
                    channelId,
                )
                // A successful response with an empty edge list means there is no active pin.
                // Missing channel/pin data is different: treat it as an incomplete response and
                // try Helix instead of silently clearing a banner that may still be valid.
                val pinnedMessages = response.data?.channel?.pinnedChatMessages
                    ?: throw IllegalStateException("Pinned chat response was incomplete")
                val firstEdge = pinnedMessages.edges.firstOrNull()
                val node = firstEdge?.node
                if (firstEdge != null && node == null) {
                    throw IllegalStateException("Pinned chat edge was incomplete")
                }
                val message = node?.pinnedMessage
                if (node != null && message == null) {
                    throw IllegalStateException("Pinned chat message was incomplete")
                }
                fetchSucceeded = true
                if (node != null && message != null) {
                    PinnedChatMessageResponse.PinnedMessage(
                        messageId = message.id,
                        broadcasterId = channelId,
                        senderName = message.sender?.displayName,
                        pinnedByName = node.pinnedBy?.displayName,
                        message = PinnedChatMessageResponse.Message(message.content?.text),
                        pinnedAt = node.startsAt,
                        expiresAt = node.endsAt,
                    )
                } else null
            } catch (_: Exception) {
                // Fall back to Helix for accounts that can moderate this channel.
                val helixHeaders = TwitchApiHelper.getHelixHeaders(applicationContext)
                val moderatorId = applicationContext.tokenPrefs().getString(C.USER_ID, null)
                if (helixHeaders[C.HEADER_TOKEN].isNullOrBlank() || moderatorId.isNullOrBlank()) {
                    null
                } else {
                    try {
                        val result = helixRepository.getPinnedChatMessage(
                            networkLibrary,
                            helixHeaders,
                            channelId,
                            moderatorId,
                        ).data.firstOrNull()
                        fetchSucceeded = true
                        result
                    } catch (_: Exception) {
                        null
                    }
                }
            }
            // Ignore older overlapping refreshes. Keep the last known pin if both sources failed;
            // only a valid empty response is allowed to clear it.
            if (generation != pinnedChatRefreshGeneration || !fetchSucceeded) return@launch
            pinnedChatExpiryJob?.cancel()
            pinnedChatMessage.value = pinned
            val expiryTime = pinned?.expiresAt?.let {
                runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull()
            }
            if (pinned != null && expiryTime != null) {
                val messageId = pinned.messageId
                pinnedChatExpiryJob = viewModelScope.launch {
                    delay((expiryTime - System.currentTimeMillis()).coerceAtLeast(0L))
                    if (pinnedChatMessage.value?.messageId == messageId) {
                        pinnedChatMessage.value = null
                        refreshPinnedChatMessage(channelId)
                    }
                }
            }
        }
    }

    private fun loadSharedChatSourceBadges(sourceChannelId: String?) {
        if (sourceChannelId.isNullOrBlank() ||
            sourceChannelBadges.containsKey(sourceChannelId) ||
            !requestedSourceBadgeChannelIds.add(sourceChannelId)
        ) return
        viewModelScope.launch {
            try {
                val networkLibrary = applicationContext.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP)
                val helixHeaders = TwitchApiHelper.getHelixHeaders(applicationContext)
                val gqlHeaders = TwitchApiHelper.getGQLHeaders(applicationContext, true)
                val emoteQuality = applicationContext.prefs().getString(C.CHAT_IMAGE_QUALITY, "4") ?: "4"
                val enableIntegrity = applicationContext.prefs().getBoolean(C.ENABLE_INTEGRITY, false)
                val badges = playerRepository.loadChannelBadges(
                    networkLibrary, helixHeaders, gqlHeaders, sourceChannelId, null,
                    emoteQuality, enableIntegrity
                )
                if (badges.isNotEmpty()) {
                    sourceChannelBadges[sourceChannelId] = badges
                    // Keep only the active Shared Chat participants to bound memory use.
                    val activeIds = sharedChatParticipants.value.toSet()
                    sourceChannelBadges.keys.removeAll { it !in activeIds }
                    reloadMessages.value = reloadMessages.value + 1
                } else {
                    requestedSourceBadgeChannelIds.remove(sourceChannelId)
                }
            } catch (e: Exception) {
                requestedSourceBadgeChannelIds.remove(sourceChannelId)
                if (e.message == C.FAILED_INTEGRITY_CHECK) integrity.emit("refresh")
            }
        }
    }

    private fun loadSharedChatSourceProfile(sourceChannelId: String?) {
        if (sourceChannelId.isNullOrBlank() || !resolvedSharedChatSourceIds.add(sourceChannelId)) return
        viewModelScope.launch {
            try {
                val users = helixRepository.getUsers(
                    applicationContext.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                    TwitchApiHelper.getHelixHeaders(applicationContext),
                    ids = listOf(sourceChannelId),
                ).data
                val user = users.firstOrNull { it.id == sourceChannelId }
                if (user == null || user.profileImageURL.isNullOrBlank()) {
                    // Let a later message retry if Twitch did not return a usable profile.
                    resolvedSharedChatSourceIds.remove(sourceChannelId)
                    return@launch
                }
                sharedChatParticipants.value =
                    (sharedChatParticipants.value + sourceChannelId).distinct()
                loadSharedChatSourceBadges(sourceChannelId)
                sharedChatParticipantUsers.value =
                    (sharedChatParticipantUsers.value.filterNot { it.id == sourceChannelId } + user)
                // Attach the resolved broadcaster identity to messages already received
                // from this source so RecyclerView can redraw their source avatar.
                var changedMessages = false
                synchronized(chatMessages) {
                    chatMessages.forEach { chatMessage ->
                        if (chatMessage.sourceRoomId == sourceChannelId ||
                            (chatMessage.sourceRoomId.isNullOrBlank() && chatMessage.roomId == sourceChannelId)
                        ) {
                            chatMessage.sourceChannelImageUrl = user.profileImageURL
                            chatMessage.sourceChannelName = user.displayName ?: user.login
                            changedMessages = true
                        }
                    }
                }
                if (changedMessages) reloadMessages.value = reloadMessages.value + 1
            } catch (_: Exception) {
                resolvedSharedChatSourceIds.remove(sourceChannelId)
            }
        }
    }

    private suspend fun announceSharedChatStarted(sessionId: String?) {
        if (sessionId != null) lastSharedChatStartedSessionId = sessionId
        sharedChatStartedAt.value = System.currentTimeMillis()
        // Twitch shows this as a temporary banner, not a permanent chat-history message.
    }

    private fun loadSharedChatParticipants(channelId: String?) {
        if (channelId.isNullOrBlank()) return
        viewModelScope.launch {
            // Twitch may not expose the Shared Chat session immediately when chat
            // connects. Retry briefly so we can resolve participant profile images
            // instead of permanently rendering source-channel initials.
            repeat(3) { attempt ->
                if (attempt > 0) delay(4_000L * attempt)
                try {
                    val response = helixRepository.getSharedChatSession(
                        applicationContext.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                        TwitchApiHelper.getHelixHeaders(applicationContext),
                        channelId,
                    )
                    val participantIds = response.data
                        .flatMap { session ->
                            // Include the host explicitly as well as every participant.
                            // Some session responses may omit the host from participants.
                            session.participants.mapNotNull { it.broadcasterId } +
                                listOfNotNull(session.hostBroadcasterId)
                        }
                        .distinct()
                    sharedChatParticipants.value = participantIds
                    val activeSession = response.data.firstOrNull()
                    val wasActive = isNativeSharedChatActive.value
                    val isActive = response.data.isNotEmpty()
                    val sessionId = activeSession?.sessionId
                    if (sharedChatSessionSnapshotInitialized && isActive &&
                        (!wasActive || (sessionId != null && lastSharedChatStartedSessionId != null &&
                            sessionId != lastSharedChatStartedSessionId))
                    ) {
                        announceSharedChatStarted(sessionId)
                    } else if (!sharedChatSessionSnapshotInitialized && sessionId != null) {
                        // Opening a stream mid-session should show the active header,
                        // not replay a start notification that happened before the viewer arrived.
                        lastSharedChatStartedSessionId = sessionId
                    }
                    sharedChatSessionSnapshotInitialized = true
                    isNativeSharedChatActive.value = isActive
                    // An empty session response can be a transient/incomplete Twitch snapshot.
                    // Preserve last-known-good source badge catalogs until we have participants.
                    if (participantIds.isNotEmpty()) {
                        sourceChannelBadges.keys.removeAll { it !in participantIds }
                        requestedSourceBadgeChannelIds.removeAll { it !in participantIds }
                        participantIds.filter { it != channelId }.forEach(::loadSharedChatSourceBadges)
                    }
                    val users = if (participantIds.isNotEmpty()) {
                        helixRepository.getUsers(
                            applicationContext.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                            TwitchApiHelper.getHelixHeaders(applicationContext),
                            ids = participantIds
                        ).data
                    } else {
                        emptyList()
                    }
                    // Keep last-known-good profiles when Twitch temporarily returns a partial
                    // users response; missing profiles can still be resolved individually.
                    sharedChatParticipantUsers.value =
                        (sharedChatParticipantUsers.value.filterNot { existing ->
                            users.any { it.id == existing.id }
                        } + users)

                    // A session/profile response can arrive after chat messages. Attach
                    // the batched profile results to those messages in one pass so
                    // All Chats does not leave early rows showing initials indefinitely.
                    val usersById = users.associateBy { it.id }
                    var changedMessages = false
                    synchronized(chatMessages) {
                        chatMessages.forEach { chatMessage ->
                            val sourceId = chatMessage.sourceRoomId
                            val user = sourceId?.let(usersById::get)
                            val imageUrl = user?.profileImageURL?.takeIf { it.isNotBlank() }
                            if (imageUrl != null &&
                                (chatMessage.sourceChannelImageUrl != imageUrl ||
                                    chatMessage.sourceChannelName.isNullOrBlank())
                            ) {
                                chatMessage.sourceChannelImageUrl = imageUrl
                                chatMessage.sourceChannelName = user.displayName ?: user.login
                                changedMessages = true
                            }
                        }
                    }
                    if (changedMessages) {
                        reloadMessages.value = reloadMessages.value + 1
                    }
                    // Do not stop after the first successful profile: keep retrying
                    // while any Shared Chat participant is still missing an avatar.
                    val allProfilesLoaded = participantIds.all { participantId ->
                        users.any { it.id == participantId && !it.profileImageURL.isNullOrBlank() }
                    }
                    if (allProfilesLoaded) return@launch
                } catch (_: Exception) {
                    // A failed refresh must not erase profiles already attached to chat messages.
                    // Keep the last-known-good data and let the next reconnect retry.
                }
            }
        }
    }

    fun startReplay(channelId: String?, channelLogin: String?, chatUrl: String? = null, videoId: String? = null, createdAt: String?, startTime: Int = 0, getCurrentPosition: () -> Long?, getCurrentSpeed: () -> Float?) {
        if (chatReplayManager == null && chatReplayManagerLocal == null) {
            messageLimit = applicationContext.prefs().getInt(C.CHAT_LIMIT, 600)
            startReplayChat(videoId, createdAt, startTime, chatUrl, getCurrentPosition, getCurrentSpeed, channelId, channelLogin)
            if (videoId != null) {
                loadEmotes(channelId, channelLogin)
            }
        }
    }

    fun resumeLive(channelId: String?, channelLogin: String?) {
        // stopLiveChat() clears chatReadJob, so a null job also means the reader needs
        // reconnecting after the fragment returns from the stopped state.
        if (chatReadJob?.isActive != true && channelLogin != null && autoReconnect) {
            startLiveChat(channelId, channelLogin)
            startLiveRefreshJobs(channelId, channelLogin)
        }
    }

    private fun startLiveRefreshJobs(channelId: String?, channelLogin: String?) {
        if (!started) return
        sharedChatRefreshJob?.cancel()
        channelPointsRetryJob?.cancel()
        loadSharedChatParticipants(channelId)
        refreshChannelPointsBalance(channelLogin)
        refreshWatchStreak(channelId)
        refreshPinnedChatMessage(channelId)
        // Keep Shared Chat and pinned-message refreshes alive after returning to a stream.
        // Account data uses the existing five-minute interval to avoid excess requests.
        sharedChatRefreshJob = viewModelScope.launch {
            var accountRefreshMinutes = 0
            while (started) {
                delay(60_000L)
                if (started) {
                    loadSharedChatParticipants(channelId)
                    refreshPinnedChatMessage(channelId)
                    accountRefreshMinutes++
                    if (accountRefreshMinutes >= 5) {
                        refreshWatchStreak(channelId)
                        accountRefreshMinutes = 0
                        refreshChannelPointsBalance(channelLogin)
                    }
                }
            }
        }
        // Retry initial account/channel fetches when Twitch has not populated the data yet.
        channelPointsRetryJob = viewModelScope.launch {
            for (waitMs in listOf(20_000L, 60_000L, 120_000L, 600_000L)) {
                delay(waitMs)
                if (!started) break
                if (channelPointsBalance.value == null) refreshChannelPointsBalance(channelLogin)
                if ((watchStreak.value?.count ?: 0) == 0) refreshWatchStreak(channelId)
            }
        }
    }

    fun resumeReplay(channelId: String?, channelLogin: String?, chatUrl: String?, videoId: String?, createdAt: String?, startTime: Int, getCurrentPosition: () -> Long?, getCurrentSpeed: () -> Float?) {
        if (chatReplayManager?.isActive == false || chatReplayManagerLocal?.isActive == false) {
            startReplayChat(videoId, createdAt, startTime, chatUrl, getCurrentPosition, getCurrentSpeed, channelId, channelLogin)
        }
    }

    override fun onCleared() {
        stopLiveChat()
        stopReplayChat()
        pollSecondsLeft.value = null
        pollTimer?.cancel()
        predictionSecondsLeft.value = null
        predictionTimer?.cancel()
        super.onCleared()
    }

    fun loadRendererResources(channelId: String?, channelLogin: String?) {
        if (rendererResourcesLoaded) return
        rendererResourcesLoaded = true
        loadEmotes(channelId, channelLogin)
        val isLoggedIn = !applicationContext.tokenPrefs().getString(C.USERNAME, null).isNullOrBlank() &&
                (!TwitchApiHelper.getGQLHeaders(applicationContext, true)[C.HEADER_TOKEN].isNullOrBlank() ||
                        !TwitchApiHelper.getHelixHeaders(applicationContext)[C.HEADER_TOKEN].isNullOrBlank())
        if (isLoggedIn) {
            loadUserEmotes(channelId)
        }
    }

    private fun loadEmotes(channelId: String?, channelLogin: String?) {
        val networkLibrary = applicationContext.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP)
        val helixHeaders = TwitchApiHelper.getHelixHeaders(applicationContext)
        val gqlHeaders = TwitchApiHelper.getGQLHeaders(applicationContext, true)
        val emoteQuality = applicationContext.prefs().getString(C.CHAT_IMAGE_QUALITY, "4") ?: "4"
        val animateGifs = applicationContext.prefs().getBoolean(C.ANIMATED_EMOTES, true)
        val useWebp = applicationContext.prefs().getBoolean(C.CHAT_USE_WEBP, true)
        val enableIntegrity = applicationContext.prefs().getBoolean(C.ENABLE_INTEGRITY, false)
        synchronized(thirdPartyEmotes) {
            thirdPartyEmotes.clear()
        }
        val saved = savedGlobalBadges
        if (!saved.isNullOrEmpty()) {
            synchronized(globalBadges) {
                globalBadges.clear()
                globalBadges.addAll(saved)
            }
            reloadMessages.value = reloadMessages.value + 1
        } else {
            viewModelScope.launch {
                try {
                    val badges = playerRepository.loadGlobalBadges(networkLibrary, helixHeaders, gqlHeaders, emoteQuality, enableIntegrity)
                    if (badges.isNotEmpty()) {
                        savedGlobalBadges = badges
                        synchronized(globalBadges) {
                            globalBadges.clear()
                            globalBadges.addAll(badges)
                        }
                        reloadMessages.value = reloadMessages.value + 1
                    }
                } catch (e: Exception) {
                    if (e.message == C.FAILED_INTEGRITY_CHECK) {
                        integrity.emit("refresh")
                    }
                }
            }
        }
        if (applicationContext.prefs().getBoolean(C.CHAT_ENABLE_STV, true)) {
            val saved = savedGlobalSTVEmotes
            if (!saved.isNullOrEmpty()) {
                synchronized(thirdPartyEmotes) {
                    thirdPartyEmotes.addAll(saved)
                    thirdPartyEmotes.sortBy { it.source }
                }
                reloadMessages.value = reloadMessages.value + 1
                viewModelScope.launch {
                    thirdPartyEmotesUpdated.emit(Unit)
                }
                synchronized(autoCompleteList) {
                    autoCompleteList.addAll(saved.filter { it !in autoCompleteList })
                }
                synchronized(allEmotes) {
                    allEmotes.addAll(saved.filter { it.name !in allEmotes }.mapNotNull { it.name })
                }
            } else {
                viewModelScope.launch {
                    val pair = try {
                        loadSTVWithRetry { playerRepository.loadGlobalSTVEmoteSetResponse(networkLibrary) } to true
                    } catch (e: Exception) {
                        try {
                            val compressedBytes = FileInputStream("${applicationContext.cacheDir}/emote_responses/global.stv").use {
                                it.readBytes()
                            }
                            val decompressedStream = ByteArrayOutputStream()
                            InflaterOutputStream(decompressedStream).use {
                                it.write(compressedBytes)
                            }
                            decompressedStream.toByteArray().decodeToString() to false
                        } catch (e: Exception) {
                            null to false
                        }
                    }
                    val response = pair.first
                    val online = pair.second
                    if (response != null) {
                        try {
                            val emotes = playerRepository.loadSTVEmoteSet(response, useWebp, true).second
                            if (emotes.isNotEmpty()) {
                                savedGlobalSTVEmotes = emotes
                                synchronized(thirdPartyEmotes) {
                                    thirdPartyEmotes.addAll(emotes)
                                    thirdPartyEmotes.sortBy { it.source }
                                }
                                reloadMessages.value = reloadMessages.value + 1
                                thirdPartyEmotesUpdated.emit(Unit)
                                synchronized(autoCompleteList) {
                                    autoCompleteList.addAll(emotes.filter { it !in autoCompleteList })
                                }
                                synchronized(allEmotes) {
                                    allEmotes.addAll(emotes.filter { it.name !in allEmotes }.mapNotNull { it.name })
                                }
                                if (online) {
                                    val directory = File(applicationContext.cacheDir, "emote_responses")
                                    directory.mkdir()
                                    val compressedStream = ByteArrayOutputStream()
                                    DeflaterOutputStream(compressedStream).use {
                                        it.write(response.toByteArray())
                                    }
                                    val compressedBytes = compressedStream.toByteArray()
                                    FileOutputStream("${applicationContext.cacheDir}/emote_responses/global.stv").use {
                                        it.write(compressedBytes)
                                    }
                                }
                            }
                        } catch (e: Exception) {

                        }
                    }
                }
            }
            if (!channelId.isNullOrBlank()) {
                viewModelScope.launch {
                    var response: String? = null
                    var setId: String? = null
                    var emotes: List<Emote>? = null
                    var online = false
                    try {
                        val userResponse = loadSTVWithRetry { playerRepository.loadSTVUserResponse(networkLibrary, channelId) }
                        val user = playerRepository.loadSTVUser(userResponse, useWebp)
                        val userSetId = user.first
                        val userEmotes = user.second
                        if (!userEmotes.isNullOrEmpty()) {
                            response = userResponse
                            setId = userSetId
                            emotes = userEmotes
                            online = true
                        } else {
                            if (!userSetId.isNullOrBlank()) {
                                val emoteSetResponse = loadSTVWithRetry { playerRepository.loadSTVEmoteSetResponse(networkLibrary, userSetId) }
                                val emoteSet = playerRepository.loadSTVEmoteSet(emoteSetResponse, useWebp, false)
                                response = emoteSetResponse
                                setId = userSetId
                                emotes = emoteSet.second
                                online = true
                            }
                        }
                    } catch (e: Exception) {
                        try {
                            val compressedBytes = FileInputStream("${applicationContext.cacheDir}/emote_responses/${channelId}.stv").use {
                                it.readBytes()
                            }
                            val decompressedStream = ByteArrayOutputStream()
                            InflaterOutputStream(decompressedStream).use {
                                it.write(compressedBytes)
                            }
                            val savedResponse = decompressedStream.toByteArray().decodeToString()
                            val user = playerRepository.loadSTVUser(savedResponse, useWebp)
                            val userEmotes = user.second
                            if (!userEmotes.isNullOrEmpty()) {
                                setId = user.first
                                emotes = userEmotes
                            } else {
                                val emoteSet = playerRepository.loadSTVEmoteSet(savedResponse, useWebp, false)
                                setId = emoteSet.first
                                emotes = emoteSet.second
                            }
                            response = savedResponse
                            online = false
                        } catch (e: Exception) {

                        }
                    }
                    if (response != null) {
                        try {
                            if (!emotes.isNullOrEmpty()) {
                                channelSTVEmoteSetId = setId
                                synchronized(thirdPartyEmotes) {
                                    thirdPartyEmotes.addAll(emotes)
                                    thirdPartyEmotes.sortBy { it.source }
                                }
                                reloadMessages.value = reloadMessages.value + 1
                                thirdPartyEmotesUpdated.emit(Unit)
                                synchronized(autoCompleteList) {
                                    autoCompleteList.addAll(emotes.filter { it !in autoCompleteList })
                                }
                                synchronized(allEmotes) {
                                    allEmotes.addAll(emotes.filter { it.name !in allEmotes }.mapNotNull { it.name })
                                }
                                if (online) {
                                    val directory = File(applicationContext.cacheDir, "emote_responses")
                                    directory.mkdir()
                                    val files = directory.listFiles()
                                    if (files != null && files.size >= 100) {
                                        files.minBy { it.lastModified() }.delete()
                                    }
                                    val compressedStream = ByteArrayOutputStream()
                                    DeflaterOutputStream(compressedStream).use {
                                        it.write(response.toByteArray())
                                    }
                                    val compressedBytes = compressedStream.toByteArray()
                                    FileOutputStream("${applicationContext.cacheDir}/emote_responses/${channelId}.stv").use {
                                        it.write(compressedBytes)
                                    }
                                } else {
                                    onMessage(ChatMessage(systemMsg = ContextCompat.getString(applicationContext, R.string.loaded_cached_stv_emotes)))
                                }
                            } else {
                                if (online) {
                                    File("${applicationContext.cacheDir}/emote_responses/${channelId}.stv").delete()
                                }
                            }
                        } catch (e: Exception) {

                        }
                    }
                }
            }
        }
        if (applicationContext.prefs().getBoolean(C.CHAT_ENABLE_BTTV, true)) {
            val saved = savedGlobalBTTVEmotes
            if (!saved.isNullOrEmpty()) {
                synchronized(thirdPartyEmotes) {
                    thirdPartyEmotes.addAll(saved)
                    thirdPartyEmotes.sortBy { it.source }
                }
                reloadMessages.value = reloadMessages.value + 1
                viewModelScope.launch {
                    thirdPartyEmotesUpdated.emit(Unit)
                }
                synchronized(autoCompleteList) {
                    autoCompleteList.addAll(saved.filter { it !in autoCompleteList })
                }
                synchronized(allEmotes) {
                    allEmotes.addAll(saved.filter { it.name !in allEmotes }.mapNotNull { it.name })
                }
            } else {
                viewModelScope.launch {
                    val pair = try {
                        playerRepository.loadGlobalBTTVEmotesResponse(networkLibrary) to true
                    } catch (e: Exception) {
                        try {
                            val compressedBytes = FileInputStream("${applicationContext.cacheDir}/emote_responses/global.bttv").use {
                                it.readBytes()
                            }
                            val decompressedStream = ByteArrayOutputStream()
                            InflaterOutputStream(decompressedStream).use {
                                it.write(compressedBytes)
                            }
                            decompressedStream.toByteArray().decodeToString() to false
                        } catch (e: Exception) {
                            null to false
                        }
                    }
                    val response = pair.first
                    val online = pair.second
                    if (response != null) {
                        try {
                            val emotes = playerRepository.loadGlobalBTTVEmotes(response, useWebp)
                            if (emotes.isNotEmpty()) {
                                savedGlobalBTTVEmotes = emotes
                                synchronized(thirdPartyEmotes) {
                                    thirdPartyEmotes.addAll(emotes)
                                    thirdPartyEmotes.sortBy { it.source }
                                }
                                reloadMessages.value = reloadMessages.value + 1
                                thirdPartyEmotesUpdated.emit(Unit)
                                synchronized(autoCompleteList) {
                                    autoCompleteList.addAll(emotes.filter { it !in autoCompleteList })
                                }
                                synchronized(allEmotes) {
                                    allEmotes.addAll(emotes.filter { it.name !in allEmotes }.mapNotNull { it.name })
                                }
                                if (online) {
                                    val directory = File(applicationContext.cacheDir, "emote_responses")
                                    directory.mkdir()
                                    val compressedStream = ByteArrayOutputStream()
                                    DeflaterOutputStream(compressedStream).use {
                                        it.write(response.toByteArray())
                                    }
                                    val compressedBytes = compressedStream.toByteArray()
                                    FileOutputStream("${applicationContext.cacheDir}/emote_responses/global.bttv").use {
                                        it.write(compressedBytes)
                                    }
                                } else {
                                    onMessage(ChatMessage(systemMsg = ContextCompat.getString(applicationContext, R.string.loaded_cached_bttv_emotes)))
                                }
                            }
                        } catch (e: Exception) {

                        }
                    }
                }
            }
            if (!channelId.isNullOrBlank()) {
                viewModelScope.launch {
                    val pair = try {
                        playerRepository.loadBTTVEmotesResponse(networkLibrary, channelId) to true
                    } catch (e: Exception) {
                        try {
                            val compressedBytes = FileInputStream("${applicationContext.cacheDir}/emote_responses/${channelId}.bttv").use {
                                it.readBytes()
                            }
                            val decompressedStream = ByteArrayOutputStream()
                            InflaterOutputStream(decompressedStream).use {
                                it.write(compressedBytes)
                            }
                            decompressedStream.toByteArray().decodeToString() to false
                        } catch (e: Exception) {
                            null to false
                        }
                    }
                    val response = pair.first
                    val online = pair.second
                    if (response != null) {
                        try {
                            val emotes = playerRepository.loadBTTVEmotes(response, useWebp)
                            if (emotes.isNotEmpty()) {
                                synchronized(thirdPartyEmotes) {
                                    thirdPartyEmotes.addAll(emotes)
                                    thirdPartyEmotes.sortBy { it.source }
                                }
                                reloadMessages.value = reloadMessages.value + 1
                                thirdPartyEmotesUpdated.emit(Unit)
                                synchronized(autoCompleteList) {
                                    autoCompleteList.addAll(emotes.filter { it !in autoCompleteList })
                                }
                                synchronized(allEmotes) {
                                    allEmotes.addAll(emotes.filter { it.name !in allEmotes }.mapNotNull { it.name })
                                }
                                if (online) {
                                    val directory = File(applicationContext.cacheDir, "emote_responses")
                                    directory.mkdir()
                                    val files = directory.listFiles()
                                    if (files != null && files.size >= 100) {
                                        files.minBy { it.lastModified() }.delete()
                                    }
                                    val compressedStream = ByteArrayOutputStream()
                                    DeflaterOutputStream(compressedStream).use {
                                        it.write(response.toByteArray())
                                    }
                                    val compressedBytes = compressedStream.toByteArray()
                                    FileOutputStream("${applicationContext.cacheDir}/emote_responses/${channelId}.bttv").use {
                                        it.write(compressedBytes)
                                    }
                                } else {
                                    onMessage(ChatMessage(systemMsg = ContextCompat.getString(applicationContext, R.string.loaded_cached_ffz_emotes)))
                                }
                            } else {
                                if (online) {
                                    File("${applicationContext.cacheDir}/emote_responses/${channelId}.bttv").delete()
                                }
                            }
                        } catch (e: Exception) {

                        }
                    }
                }
            }
        }
        if (applicationContext.prefs().getBoolean(C.CHAT_ENABLE_FFZ, true)) {
            val saved = savedGlobalFFZEmotes
            if (!saved.isNullOrEmpty()) {
                synchronized(thirdPartyEmotes) {
                    thirdPartyEmotes.addAll(saved)
                    thirdPartyEmotes.sortBy { it.source }
                }
                reloadMessages.value = reloadMessages.value + 1
                viewModelScope.launch {
                    thirdPartyEmotesUpdated.emit(Unit)
                }
                synchronized(autoCompleteList) {
                    autoCompleteList.addAll(saved.filter { it !in autoCompleteList })
                }
                synchronized(allEmotes) {
                    allEmotes.addAll(saved.filter { it.name !in allEmotes }.mapNotNull { it.name })
                }
            } else {
                viewModelScope.launch {
                    val pair = try {
                        playerRepository.loadGlobalFFZEmotesResponse(networkLibrary) to true
                    } catch (e: Exception) {
                        try {
                            val compressedBytes = FileInputStream("${applicationContext.cacheDir}/emote_responses/global.ffz").use {
                                it.readBytes()
                            }
                            val decompressedStream = ByteArrayOutputStream()
                            InflaterOutputStream(decompressedStream).use {
                                it.write(compressedBytes)
                            }
                            decompressedStream.toByteArray().decodeToString() to false
                        } catch (e: Exception) {
                            null to false
                        }
                    }
                    val response = pair.first
                    val online = pair.second
                    if (response != null) {
                        try {
                            val emotes = playerRepository.loadGlobalFFZEmotes(response, useWebp)
                            if (emotes.isNotEmpty()) {
                                savedGlobalFFZEmotes = emotes
                                synchronized(thirdPartyEmotes) {
                                    thirdPartyEmotes.addAll(emotes)
                                    thirdPartyEmotes.sortBy { it.source }
                                }
                                reloadMessages.value = reloadMessages.value + 1
                                thirdPartyEmotesUpdated.emit(Unit)
                                synchronized(autoCompleteList) {
                                    autoCompleteList.addAll(emotes.filter { it !in autoCompleteList })
                                }
                                synchronized(allEmotes) {
                                    allEmotes.addAll(emotes.filter { it.name !in allEmotes }.mapNotNull { it.name })
                                }
                                if (online) {
                                    val directory = File(applicationContext.cacheDir, "emote_responses")
                                    directory.mkdir()
                                    val compressedStream = ByteArrayOutputStream()
                                    DeflaterOutputStream(compressedStream).use {
                                        it.write(response.toByteArray())
                                    }
                                    val compressedBytes = compressedStream.toByteArray()
                                    FileOutputStream("${applicationContext.cacheDir}/emote_responses/global.ffz").use {
                                        it.write(compressedBytes)
                                    }
                                }
                            }
                        } catch (e: Exception) {

                        }
                    }
                }
            }
            if (!channelId.isNullOrBlank()) {
                viewModelScope.launch {
                    val pair = try {
                        playerRepository.loadFFZEmotesResponse(networkLibrary, channelId) to true
                    } catch (e: Exception) {
                        try {
                            val compressedBytes = FileInputStream("${applicationContext.cacheDir}/emote_responses/${channelId}.ffz").use {
                                it.readBytes()
                            }
                            val decompressedStream = ByteArrayOutputStream()
                            InflaterOutputStream(decompressedStream).use {
                                it.write(compressedBytes)
                            }
                            decompressedStream.toByteArray().decodeToString() to false
                        } catch (e: Exception) {
                            null to false
                        }
                    }
                    val response = pair.first
                    val online = pair.second
                    if (response != null) {
                        try {
                            val emotes = playerRepository.loadFFZEmotes(response, useWebp)
                            if (emotes.isNotEmpty()) {
                                synchronized(thirdPartyEmotes) {
                                    thirdPartyEmotes.addAll(emotes)
                                    thirdPartyEmotes.sortBy { it.source }
                                }
                                reloadMessages.value = reloadMessages.value + 1
                                thirdPartyEmotesUpdated.emit(Unit)
                                synchronized(autoCompleteList) {
                                    autoCompleteList.addAll(emotes.filter { it !in autoCompleteList })
                                }
                                synchronized(allEmotes) {
                                    allEmotes.addAll(emotes.filter { it.name !in allEmotes }.mapNotNull { it.name })
                                }
                                if (online) {
                                    val directory = File(applicationContext.cacheDir, "emote_responses")
                                    directory.mkdir()
                                    val files = directory.listFiles()
                                    if (files != null && files.size >= 100) {
                                        files.minBy { it.lastModified() }.delete()
                                    }
                                    val compressedStream = ByteArrayOutputStream()
                                    DeflaterOutputStream(compressedStream).use {
                                        it.write(response.toByteArray())
                                    }
                                    val compressedBytes = compressedStream.toByteArray()
                                    FileOutputStream("${applicationContext.cacheDir}/emote_responses/${channelId}.ffz").use {
                                        it.write(compressedBytes)
                                    }
                                }
                            } else {
                                if (online) {
                                    File("${applicationContext.cacheDir}/emote_responses/${channelId}.ffz").delete()
                                }
                            }
                        } catch (e: Exception) {

                        }
                    }
                }
            }
        }
        if (!channelId.isNullOrBlank() || !channelLogin.isNullOrBlank()) {
            viewModelScope.launch {
                try {
                    val badges = playerRepository.loadChannelBadges(networkLibrary, helixHeaders, gqlHeaders, channelId, channelLogin, emoteQuality, enableIntegrity)
                    if (badges.isNotEmpty()) {
                        synchronized(channelBadges) {
                            channelBadges.clear()
                            channelBadges.addAll(badges)
                        }
                        reloadMessages.value = reloadMessages.value + 1
                    }
                } catch (e: Exception) {
                    if (e.message == C.FAILED_INTEGRITY_CHECK) {
                        integrity.emit("refresh")
                    }
                }
            }
            viewModelScope.launch {
                try {
                    val emotes = playerRepository.loadCheerEmotes(networkLibrary, helixHeaders, gqlHeaders, channelId, channelLogin, animateGifs, enableIntegrity)
                    if (emotes.isNotEmpty()) {
                        synchronized(cheerEmotes) {
                            cheerEmotes.clear()
                            cheerEmotes.addAll(emotes)
                        }
                        reloadMessages.value = reloadMessages.value + 1
                    }
                } catch (e: Exception) {
                    if (e.message == C.FAILED_INTEGRITY_CHECK) {
                        integrity.emit("refresh")
                    }
                }
            }
        }
    }

    private fun loadUserEmotes(channelId: String?) {
        val saved = savedUserEmotes
        if (!saved.isNullOrEmpty()) {
            synchronized(userEmotes) {
                userEmotes.clear()
                userEmotes.addAll(
                    saved.sortedByDescending { it.ownerId == channelId }.map {
                        Emote(
                            name = it.name,
                            url1x = it.url1x,
                            url2x = it.url2x,
                            url3x = it.url3x,
                            url4x = it.url4x,
                            format = it.format
                        )
                    }
                )
            }
            viewModelScope.launch {
                userEmotesUpdated.emit(Unit)
            }
            synchronized(autoCompleteList) {
                autoCompleteList.addAll(saved.map {
                    Emote(
                        name = it.name,
                        url1x = it.url1x,
                        url2x = it.url2x,
                        url3x = it.url3x,
                        url4x = it.url4x,
                        format = it.format
                    )
                }.filter { it !in autoCompleteList })
            }
            synchronized(allEmotes) {
                allEmotes.addAll(saved.filter { it.name !in allEmotes }.mapNotNull { it.name })
            }
        } else {
            val helixHeaders = TwitchApiHelper.getHelixHeaders(applicationContext)
            val gqlHeaders = TwitchApiHelper.getGQLHeaders(applicationContext, true)
            if (!gqlHeaders[C.HEADER_TOKEN].isNullOrBlank() || !helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                viewModelScope.launch {
                    try {
                        val networkLibrary = applicationContext.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP)
                        val accountId = applicationContext.tokenPrefs().getString(C.USER_ID, null)
                        val animateGifs =  applicationContext.prefs().getBoolean(C.ANIMATED_EMOTES, true)
                        val enableIntegrity = applicationContext.prefs().getBoolean(C.ENABLE_INTEGRITY, false)
                        val emotes = playerRepository.loadUserEmotes(networkLibrary, helixHeaders, gqlHeaders, channelId, accountId, animateGifs, enableIntegrity)
                        if (emotes.isNotEmpty()) {
                            val sorted = emotes.sortedByDescending { it.setId }
                            synchronized(userEmotes) {
                                userEmotes.clear()
                                userEmotes.addAll(
                                    sorted.sortedByDescending { it.ownerId == channelId }.map {
                                        Emote(
                                            name = it.name,
                                            url1x = it.url1x,
                                            url2x = it.url2x,
                                            url3x = it.url3x,
                                            url4x = it.url4x,
                                            format = it.format
                                        )
                                    }
                                )
                            }
                            userEmotesUpdated.emit(Unit)
                            synchronized(autoCompleteList) {
                                autoCompleteList.addAll(sorted.map {
                                    Emote(
                                        name = it.name,
                                        url1x = it.url1x,
                                        url2x = it.url2x,
                                        url3x = it.url3x,
                                        url4x = it.url4x,
                                        format = it.format
                                    )
                                }.filter { it !in autoCompleteList })
                            }
                            synchronized(allEmotes) {
                                allEmotes.addAll(sorted.filter { it.name !in allEmotes }.mapNotNull { it.name })
                            }
                            loadedUserEmotes = true
                        }
                    } catch (e: Exception) {
                        if (e.message == C.FAILED_INTEGRITY_CHECK) {
                            integrity.emit("refresh")
                        }
                    }
                }
            }
        }
    }

    fun loadRecentEmotes() {
        viewModelScope.launch {
            hasRecentEmotes.value = playerRepository.loadRecentEmotes().isNotEmpty()
        }
    }

    fun getEmoteBytes(chatUrl: String, localData: Pair<Long, Int>): ByteArray? {
        return if (chatUrl.toUri().scheme == ContentResolver.SCHEME_CONTENT) {
            applicationContext.contentResolver.openInputStream(chatUrl.toUri())?.bufferedReader()
        } else {
            FileInputStream(File(chatUrl)).bufferedReader()
        }?.use { fileReader ->
            val buffer = CharArray(localData.second)
            fileReader.skip(localData.first)
            fileReader.read(buffer, 0, localData.second)
            Base64.decode(buffer.concatToString(), Base64.NO_WRAP or Base64.NO_PADDING)
        }
    }

    fun reloadEmotes(channelId: String?, channelLogin: String?) {
        savedGlobalBadges = null
        savedGlobalSTVEmotes = null
        savedGlobalBTTVEmotes = null
        savedGlobalFFZEmotes = null
        loadEmotes(channelId, channelLogin)
    }

    fun loadRecentMessages(networkLibrary: String?, recentMessagesUrl: String?, channelLogin: String) {
        if (!recentMessagesUrl.isNullOrBlank()) {
            viewModelScope.launch {
                try {
                    val list = mutableListOf<ChatMessage>()
                    playerRepository.loadRecentMessages(networkLibrary, recentMessagesUrl, channelLogin, applicationContext.prefs().getInt(C.CHAT_RECENT_LIMIT, 100).toString()).messages.forEach { message ->
                        val ircMessage = ChatUtils.parseIRCMessage(message)
                        when (ircMessage.command) {
                            "PRIVMSG" -> ChatUtils.parseChatMessage(ircMessage)
                            "USERNOTICE" -> {
                                if (applicationContext.prefs().getBoolean(C.CHAT_SHOW_USER_NOTICE, true)) {
                                    ChatUtils.parseChatMessage(ircMessage)
                                } else null
                            }
                            "CLEARMSG" -> {
                                if (applicationContext.prefs().getBoolean(C.CHAT_SHOW_CLEAR_MSG, true)) {
                                    val chatMessage = ChatUtils.parseClearMessage(ircMessage)
                                    val deletedMessage = chatMessage.targetMsgId?.let { targetId ->
                                        list.find { it.id == targetId }
                                    }
                                    getClearMessage(chatMessage, deletedMessage, applicationContext.prefs().getString(C.UI_NAME_DISPLAY, "0"))
                                } else null
                            }
                            "CLEARCHAT" -> {
                                if (applicationContext.prefs().getBoolean(C.CHAT_SHOW_CLEAR_CHAT, true)) {
                                    ChatUtils.parseClearChat(applicationContext, ircMessage)
                                } else null
                            }
                            "NOTICE" -> ChatUtils.parseNotice(ircMessage)
                            else -> null
                        }?.let {
                            if (it.reply?.message != null) {
                                list.add(ChatMessage(
                                    type = ChatMessage.REPLY_MESSAGE,
                                    reply = it.reply,
                                    replyParent = it,
                                ))
                            }
                            list.add(it)
                        }
                    }
                    if (list.isNotEmpty()) {
                        // Skip history entries already delivered live (and duplicate IDs within
                        // the history response) without suppressing repeated text with new IDs.
                        val uniqueList = list.filterNot { isDuplicateChatMessage(it) }
                        // Serialize history insertion with live messages so adapter positions
                        // always match the order of backing-list mutations and notifications.
                        messageMutex.withLock {
                            synchronized(chatMessages) {
                                val left = messageLimit - chatMessages.size
                                if (left > 0) {
                                    val items = uniqueList.takeLast(left)
                                    chatMessages.addAll(0, items)
                                    Pair(items, chatMessages.lastIndex)
                                } else null
                            }.let {
                                if (it != null) {
                                    addMessages.emit(it)
                                }
                            }
                        }
                    }
                } catch (e: Exception) {

                }
            }
        }
    }

    fun checkTranslateAllMessages(id: String) {
        viewModelScope.launch {
            translateAllMessages.value = playerRepository.getTranslatedChannel(id) != null
        }
    }

    fun saveTranslatedChannel(channelId: String) {
        viewModelScope.launch {
            playerRepository.saveTranslatedChannel(TranslatedChannel(channelId))
        }
    }

    fun deleteTranslatedChannel(channelId: String) {
        viewModelScope.launch {
            playerRepository.deleteTranslatedChannel(TranslatedChannel(channelId))
        }
    }

    private fun getClearMessage(chatMessage: ChatMessage, deletedMessage: ChatMessage?, nameDisplay: String?): ChatMessage {
        val login = deletedMessage?.userLogin ?: chatMessage.userLogin
        val userName = if (deletedMessage?.userName != null && login != null && !login.equals(deletedMessage.userName, true)) {
            when (nameDisplay) {
                "0" -> "${deletedMessage.userName}(${login})"
                "1" -> deletedMessage.userName
                else -> login
            }
        } else {
            deletedMessage?.userName ?: login
        }
        val message = ContextCompat.getString(applicationContext, R.string.chat_clearmsg).format(userName, deletedMessage?.message ?: chatMessage.message)
        val messageIndex = message.indexOf(": ") + 2
        return ChatMessage(
            type = ChatMessage.USER_MESSAGE,
            userId = deletedMessage?.userId,
            userLogin = login,
            userName = deletedMessage?.userName,
            systemMsg = message,
            emotes = deletedMessage?.emotes?.map {
                TwitchEmote(
                    id = it.id,
                    begin = it.begin + messageIndex,
                    end = it.end + messageIndex
                )
            },
            timestamp = chatMessage.timestamp,
            fullMsg = chatMessage.fullMsg
        )
    }

    private fun isDuplicateChatMessage(message: ChatMessage): Boolean {
        if (message.type != ChatMessage.USER_MESSAGE) return false
        // Prefer Twitch's original Shared Chat message ID. Mirrored deliveries can
        // have different room-local IDs while referring to the same original message.
        val id = message.sourceMessageId?.takeIf { it.isNotBlank() }
            ?: message.id?.takeIf { it.isNotBlank() }
            ?: return false
        return synchronized(seenChatMessageIds) {
            if (seenChatMessageIds.containsKey(id)) {
                true
            } else {
                seenChatMessageIds[id] = Unit
                while (seenChatMessageIds.size > 2048) {
                    val oldest = seenChatMessageIds.keys.iterator()
                    if (oldest.hasNext()) {
                        oldest.next()
                        oldest.remove()
                    }
                }
                false
            }
        }
    }

    suspend fun onMessage(message: ChatMessage) = messageMutex.withLock {
        if (isDuplicateChatMessage(message)) return@withLock
        val update = synchronized(chatMessages) {
            chatMessages.add(message)
            val removeCount = (chatMessages.size - messageLimit).coerceAtLeast(0)
            // Keep the backing list bounded before notifying the UI. The collector must never
            // mutate this list later, because another live message may already have arrived.
            if (removeCount > 0) {
                repeat(removeCount) {
                    chatMessages.removeAt(0)
                }
            }
            if (newMessage.subscriptionCount.value > 0) {
                Triple(message, chatMessages.size, removeCount)
            } else {
                null
            }
        }
        // The adapter receives append then trim notifications in the same order as mutations.
        update?.let { newMessage.emit(it) }
    }

    private fun loadModerationLogs(channelId: String?) {
        if (channelId.isNullOrBlank()) {
            moderationLogs.value = emptyList()
            return
        }
        val saved = applicationContext.prefs().getString("moderation_logs_$channelId", null)
        moderationLogs.value = runCatching {
            val array = JSONArray(saved ?: "[]")
            (0 until array.length()).mapNotNull { index ->
                array.optString(index).takeIf { it.isNotBlank() && it != "null" }
            }
        }.getOrDefault(emptyList())
    }

    private fun findRecentModeratedMessage(
        login: String?,
        userId: String?,
        eventTimestamp: Long?,
        targetMessageId: String?,
    ): String? {
        synchronized(chatMessages) {
            val exact = targetMessageId?.takeIf { it.isNotBlank() }?.let { id ->
                chatMessages.lastOrNull { it.id == id || it.msgId == id }
            }
            if (!exact?.message.isNullOrBlank()) return exact?.message?.take(500)
            val normalizedLogin = login?.lowercase()
            val candidate = chatMessages.asReversed().firstOrNull { chat ->
                chat.type == ChatMessage.USER_MESSAGE &&
                    ((userId != null && chat.userId == userId) ||
                        (normalizedLogin != null && chat.userLogin.equals(normalizedLogin, ignoreCase = true))) &&
                    chat.message?.isNotBlank() == true &&
                    (eventTimestamp == null || chat.timestamp == null ||
                        (eventTimestamp - chat.timestamp!! in 0L..600_000L))
            }
            return candidate?.message?.take(500)
        }
    }

    // A duration of 0 means the mode is enabled but its duration is not known yet.
    // Do not treat that placeholder as a real change; do preserve genuine 10 -> 30 updates.
    private fun hasFollowerModeChanged(previous: String, next: String): Boolean {
        val wasEnabled = previous.toIntOrNull()?.let { it >= 0 } == true
        val isEnabled = next.toIntOrNull()?.let { it >= 0 } == true
        if (wasEnabled != isEnabled) return true
        if (!wasEnabled) return false
        val previousDuration = previous.toIntOrNull() ?: 0
        val nextDuration = next.toIntOrNull() ?: 0
        return previousDuration > 0 && nextDuration > 0 && previousDuration != nextDuration
    }

    private fun saveModerationLog(channelId: String?, entry: String) {
        if (channelId.isNullOrBlank()) return
        viewModelScope.launch {
            moderationLogMutex.withLock {
                // Twitch can deliver the same moderation event through overlapping IRC
                // and EventSub paths. Suppress an exact repeat in the recent window while
                // preserving distinct actions and the existing persisted history.
                if (moderationLogs.value.take(25).any { it == entry }) return@withLock
                // Update from the in-memory flow instead of re-reading SharedPreferences
                // for every event. This prevents concurrent callbacks from overwriting one
                // another and keeps the rolling 300-entry window moving indefinitely.
                val bounded = (listOf(entry) + moderationLogs.value).take(300)
                moderationLogs.value = bounded
                val json = JSONArray()
                bounded.forEach(json::put)
                withContext(Dispatchers.IO) {
                    applicationContext.prefs().edit()
                        .putString("moderation_logs_$channelId", json.toString())
                        .apply()
                }
            }
        }
    }

    fun startLiveChat(channelId: String?, channelLogin: String) {
        watchStreakChannelLogin = channelLogin
        loadModerationLogs(channelId)
        stopLiveChat()
        // A ViewModel can survive a stream switch. Treat the next session response
        // as a fresh baseline so an already-active session on the new channel does
        // not look like a new Shared Chat start.
        sharedChatSessionSnapshotInitialized = false
        lastSharedChatStartedSessionId = null
        isNativeSharedChatActive.value = false
        sharedChatParticipants.value = emptyList()
        sharedChatStartedAt.value = null
        started = true
        roomStateInitialized = false
        val gqlHeaders = TwitchApiHelper.getGQLHeaders(applicationContext, true)
        val helixHeaders = TwitchApiHelper.getHelixHeaders(applicationContext)
        val networkLibrary = applicationContext.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP)
        val enableIntegrity = applicationContext.prefs().getBoolean(C.ENABLE_INTEGRITY, false)
        val accountId = applicationContext.tokenPrefs().getString(C.USER_ID, null)
        val accountLogin = applicationContext.tokenPrefs().getString(C.USERNAME, null)
        val isLoggedIn = !accountLogin.isNullOrBlank() && (!gqlHeaders[C.HEADER_TOKEN].isNullOrBlank() || !helixHeaders[C.HEADER_TOKEN].isNullOrBlank())
        val usePubSub = applicationContext.prefs().getBoolean(C.CHAT_PUB_SUB_ENABLED, true)
        val showUserNotice = applicationContext.prefs().getBoolean(C.CHAT_SHOW_USER_NOTICE, true)
        val showClearMsg = applicationContext.prefs().getBoolean(C.CHAT_SHOW_CLEAR_MSG, true)
        val showClearChat = applicationContext.prefs().getBoolean(C.CHAT_SHOW_CLEAR_CHAT, true)
        val nameDisplay = applicationContext.prefs().getString(C.UI_NAME_DISPLAY, "0")
        val useApiChatMessages = applicationContext.prefs().getBoolean(C.DEBUG_API_CHAT_MESSAGES, true)
        val showWebSocketDebugInfo = applicationContext.prefs().getBoolean(C.DEBUG_WEBSOCKET_INFO, false)
        if (applicationContext.prefs().getBoolean(C.DEBUG_EVENT_SUB_CHAT, false) && !helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
            eventSub = EventSubWebSocket(EventSubListener(helixHeaders, channelLogin, showUserNotice, showClearChat, usePubSub, networkLibrary, isLoggedIn, accountId, channelId))
            chatReadJob = eventSub?.connect(viewModelScope)
        } else {
            val gqlToken = gqlHeaders[C.HEADER_TOKEN]?.removePrefix("OAuth ")
            val helixToken = helixHeaders[C.HEADER_TOKEN]?.removePrefix("Bearer ")
            if (applicationContext.prefs().getBoolean(C.CHAT_USE_WEBSOCKET, true)) {
                val readListener = ChatReadListener(
                    channelLogin, nameDisplay, showUserNotice, showClearMsg, showClearChat,
                    usePubSub, networkLibrary, isLoggedIn, accountId, channelId
                )
                val writeListener = if (isLoggedIn &&
                    (!gqlToken.isNullOrBlank() || !helixHeaders[C.HEADER_TOKEN].isNullOrBlank() && !useApiChatMessages)
                ) {
                    ChatWriteListener(channelId, showWebSocketDebugInfo)
                } else null
                sharedChatReadChannelLogin = channelLogin
                chatReadJob = chatReadWebSocketManager.register(
                    channelLogin = channelLogin,
                    userLogin = accountLogin.takeIf { isLoggedIn },
                    userToken = (gqlToken?.takeIf { it.isNotBlank() } ?: helixToken).takeIf { isLoggedIn },
                    readListener = readListener,
                    writeListener = writeListener
                )
                chatWriteJob = null
            } else {
                val useSSL = applicationContext.prefs().getBoolean(C.CHAT_USE_SSL, true)
                chatReadIRCSocket = ChatReadIRCSocket(useSSL, channelLogin, ChatReadListener(channelLogin, nameDisplay, showUserNotice, showClearMsg, showClearChat, usePubSub, networkLibrary, isLoggedIn, accountId, channelId))
                chatReadJob = viewModelScope.launch(Dispatchers.IO) {
                    chatReadIRCSocket?.start()
                }
                if (isLoggedIn && (!gqlToken.isNullOrBlank() || !helixHeaders[C.HEADER_TOKEN].isNullOrBlank() && !useApiChatMessages)) {
                    chatWriteIRCSocket = ChatWriteIRCSocket(
                        useSSL = useSSL,
                        userLogin = accountLogin,
                        userToken = gqlToken?.takeIf { it.isNotBlank() } ?: helixToken,
                        channelLogin = channelLogin,
                        listener = ChatWriteListener(channelId, showWebSocketDebugInfo)
                    )
                    chatWriteJob = viewModelScope.launch(Dispatchers.IO) {
                        chatWriteIRCSocket?.start()
                    }
                }
            }
        }
        if (!applicationContext.prefs().getBoolean(C.DEBUG_EVENT_SUB_CHAT, false) &&
            !channelId.isNullOrBlank() && !accountId.isNullOrBlank() && isLoggedIn &&
            !helixHeaders[C.HEADER_TOKEN].isNullOrBlank()
        ) {
            // Shared Chat lifecycle events are available to ordinary viewers and do not
            // require chat scopes. Reuse the account-wide EventSub transport rather than
            // opening another WebSocket alongside the normal IRC chat connection.
            val sharedListener = EventSubListener(
                helixHeaders, channelLogin, showUserNotice, showClearChat, usePubSub,
                networkLibrary, isLoggedIn, accountId, channelId, sharedChatOnly = true
            )
            sharedChatEventSubListener = sharedListener
            sharedChatEventSubChannelId = channelId
            moderationEventSubManager.register(channelId, sharedListener, "shared_chat")
        }
        if (!applicationContext.prefs().getBoolean(C.DEBUG_EVENT_SUB_CHAT, false) &&
            !channelId.isNullOrBlank() && !accountId.isNullOrBlank() &&
            !helixHeaders[C.HEADER_TOKEN].isNullOrBlank()
        ) {
            // channel.moderate is only valid for channels this account moderates.
            // Resolve that list once per account/token and skip unauthorized subscriptions.
            viewModelScope.launch {
                val canModerate = isModeratedChannel(channelId, accountId, helixHeaders)
                if (canModerate && started && moderationEventSubListener == null) {
                    val listener = EventSubListener(
                        helixHeaders, channelLogin, showUserNotice, showClearChat, usePubSub,
                        networkLibrary, isLoggedIn, accountId, channelId, moderationOnly = true
                    )
                    moderationEventSubListener = listener
                    moderationEventSubChannelId = channelId
                    moderationEventSubManager.register(channelId, listener, "moderation")
                }
            }
        }
        if (usePubSub && !channelId.isNullOrBlank()) {
            val collectPoints = applicationContext.prefs().getBoolean(C.CHAT_POINTS_COLLECT, true)
            val gqlWebClientId = applicationContext.prefs().getString(C.GQL_CLIENT_ID_WEB, "kimne78kx3ncx6brgo4mv6wki5h1ko")
            val gqlWebToken = applicationContext.tokenPrefs().getString(C.GQL_TOKEN_WEB, null)
            val notifyPoints = applicationContext.prefs().getBoolean(C.CHAT_POINTS_NOTIFY, false)
            val showRaids = applicationContext.prefs().getBoolean(C.CHAT_RAIDS_SHOW, true)
            val showPolls = applicationContext.prefs().getBoolean(C.CHAT_POLLS_SHOW, true)
            val showPredictions = applicationContext.prefs().getBoolean(C.CHAT_PREDICTIONS_SHOW, true)
            hermesWebSocket = HermesWebSocket(
                channelId = channelId,
                userId = accountId,
                gqlClientId = if (enableIntegrity) {
                    gqlHeaders[C.HEADER_CLIENT_ID]
                } else {
                    gqlWebClientId
                },
                gqlToken = if (enableIntegrity) {
                    gqlHeaders[C.HEADER_TOKEN]?.removePrefix("OAuth ")
                } else {
                    if (!gqlWebToken.isNullOrBlank()) {
                        gqlWebToken
                    } else null
                },
                collectPoints = collectPoints,
                showRaids = applicationContext.prefs().getBoolean(C.CHAT_RAIDS_SHOW, true),
                showPolls = applicationContext.prefs().getBoolean(C.CHAT_POLLS_SHOW, true),
                showPredictions = applicationContext.prefs().getBoolean(C.CHAT_PREDICTIONS_SHOW, true),
                listener = PubSubListener(channelLogin, collectPoints, notifyPoints, showRaids, showPolls, showPredictions, networkLibrary, gqlHeaders, isLoggedIn, accountId, channelId, enableIntegrity, showWebSocketDebugInfo)
            )
            pubSubJob = hermesWebSocket?.connect(viewModelScope)
        }
        val showNamePaints = applicationContext.prefs().getBoolean(C.CHAT_SHOW_PAINTS, true)
        val showSTVBadges = applicationContext.prefs().getBoolean(C.CHAT_SHOW_STV_BADGES, true)
        val showPersonalEmotes = applicationContext.prefs().getBoolean(C.CHAT_SHOW_PERSONAL_EMOTES, true)
        val stvLiveUpdates = applicationContext.prefs().getBoolean(C.CHAT_STV_LIVE_UPDATES, true)
        if ((showNamePaints || showSTVBadges || showPersonalEmotes || stvLiveUpdates) && !channelId.isNullOrBlank()) {
            val useWebp = applicationContext.prefs().getBoolean(C.CHAT_USE_WEBP, true)
            stvEventApi = STVEventApiWebSocket(
                channelId = channelId,
                listener = STVEventApiListener(useWebp, showNamePaints, showSTVBadges, showPersonalEmotes, stvLiveUpdates, networkLibrary, isLoggedIn, accountId, channelId, showWebSocketDebugInfo)
            )
            stvEventApiJob = stvEventApi?.connect(viewModelScope)
            if (isLoggedIn && !accountId.isNullOrBlank()) {
                viewModelScope.launch {
                    try {
                        stvUserId = playerRepository.getSTVUser(networkLibrary, accountId).takeIf { !it.isNullOrBlank() }
                    } catch (e: Exception) {

                    }
                }
            }
        }
    }

    private suspend fun isModeratedChannel(
        channelId: String,
        accountId: String,
        headers: Map<String, String>,
    ): Boolean {
        if (channelId == accountId) return true
        val token = headers[C.HEADER_TOKEN].orEmpty()
        val cacheKey = "$accountId:${token.hashCode()}"
        val now = System.currentTimeMillis()
        val moderatedChannels = moderatedChannelsMutex.withLock {
            val cached = moderatedChannelsCache
            if (cached != null && cached.first == cacheKey) {
                val cacheAge = now - cached.second.first
                val cacheDuration = if (cached.second.second.isEmpty()) 60_000L else 10 * 60_000L
                if (cacheAge in 0..cacheDuration) {
                    return@withLock cached.second.second
                }
            }
            val loaded = runCatching {
                helixRepository.getModeratedChannels(headers, accountId)
            }.getOrElse { emptySet() }
            moderatedChannelsCache = cacheKey to (System.currentTimeMillis() to loaded)
            loaded
        }
        return channelId in moderatedChannels
    }

    fun stopLiveChat() {
        if (started) {
            started = false
            sharedChatRefreshJob?.cancel()
            sharedChatRefreshJob = null
            channelPointsRetryJob?.cancel()
            channelPointsRetryJob = null

            // Capture the exact connections being stopped before launching asynchronous cleanup.
            // startLiveChat() may immediately install replacement sockets; cleanup must never
            // accidentally disconnect the new socket while leaving the old reader alive.
            val oldChatReadIRCSocket = chatReadIRCSocket
            val oldChatWriteIRCSocket = chatWriteIRCSocket
            val oldChatReadWebSocket = chatReadWebSocket
            val oldChatWriteWebSocket = chatWriteWebSocket
            val oldChatReadJob = chatReadJob
            val oldSharedChatReadChannelLogin = sharedChatReadChannelLogin
            val oldChatWriteJob = chatWriteJob
            val oldEventSub = eventSub
            val oldModerationEventSubListener = moderationEventSubListener
            val oldModerationEventSubChannelId = moderationEventSubChannelId
            val oldSharedChatEventSubListener = sharedChatEventSubListener
            val oldSharedChatEventSubChannelId = sharedChatEventSubChannelId
            val oldHermesWebSocket = hermesWebSocket
            val oldPubSubJob = pubSubJob
            val oldStvEventApi = stvEventApi
            val oldStvEventApiJob = stvEventApiJob

            chatReadIRCSocket = null
            chatWriteIRCSocket = null
            chatReadWebSocket = null
            chatWriteWebSocket = null
            chatReadJob = null
            sharedChatReadChannelLogin = null
            chatWriteJob = null
            eventSub = null
            moderationEventSubListener = null
            moderationEventSubChannelId = null
            sharedChatEventSubListener = null
            sharedChatEventSubChannelId = null
            hermesWebSocket = null
            pubSubJob = null
            stvEventApi = null
            stvEventApiJob = null

            MainScope().launch(Dispatchers.IO) {
                // One failed socket close must not abort the remaining cleanup or crash the app.
                runCatching { oldChatReadIRCSocket?.disconnect(oldChatReadJob) }
                runCatching { oldChatReadWebSocket?.disconnect(oldChatReadJob) }
                runCatching {
                    if (!oldSharedChatReadChannelLogin.isNullOrBlank() && oldChatReadJob != null) {
                        chatReadWebSocketManager.unregister(oldSharedChatReadChannelLogin, oldChatReadJob)
                    }
                }
                runCatching { oldEventSub?.disconnect(oldChatReadJob) }
                runCatching { oldChatWriteIRCSocket?.disconnect(oldChatWriteJob) }
                runCatching { oldChatWriteWebSocket?.disconnect(oldChatWriteJob) }
                runCatching {
                    if (oldModerationEventSubListener != null && !oldModerationEventSubChannelId.isNullOrBlank()) {
                        moderationEventSubManager.unregister(oldModerationEventSubChannelId, oldModerationEventSubListener)
                    }
                }
                runCatching {
                    if (oldSharedChatEventSubListener != null && !oldSharedChatEventSubChannelId.isNullOrBlank()) {
                        moderationEventSubManager.unregister(oldSharedChatEventSubChannelId, oldSharedChatEventSubListener)
                    }
                }
                runCatching { oldHermesWebSocket?.disconnect(oldPubSubJob) }
                runCatching { oldStvEventApi?.disconnect(oldStvEventApiJob) }
            }
        }
    }

    fun isActive(): Boolean? {
        return chatReadJob?.isActive
    }

    fun disconnect() {
        stopLiveChat()
        clearTopGifters()
        usedRaidId = null
        raidClosed = true
        usedPollId = null
        pollClosed = true
        pollSecondsLeft.value = null
        pollTimer?.cancel()
        usedPredictionId = null
        predictionClosed = true
        predictionSecondsLeft.value = null
        predictionTimer?.cancel()
        viewModelScope.launch {
            messageMutex.withLock {
                synchronized(chatMessages) {
                    val size = chatMessages.size
                    chatMessages.clear()
                    size
                }.let {
                    removeMessages.emit(it)
                }
            }
            onMessage(ChatMessage(systemMsg = ContextCompat.getString(applicationContext, R.string.disconnected)))
        }
        if (!hideRaid.value) {
            hideRaid.value = true
        }
        if (!hidePoll.value) {
            hidePoll.value = true
        }
        if (!hidePrediction.value) {
            hidePrediction.value = true
        }
        roomState.value = RoomState("0", "-1", "0", "0", "0")
        autoReconnect = false
    }

    private inner class ChatReadListener(
        private val channelLogin: String,
        private val nameDisplay: String?,
        private val showUserNotice: Boolean,
        private val showClearMsg: Boolean,
        private val showClearChat: Boolean,
        private val usePubSub: Boolean,
        private val networkLibrary: String?,
        private val isLoggedIn: Boolean,
        private val accountId: String?,
        private val channelId: String?,
    ) : ChatReadWebSocket.Listener {
        override suspend fun onConnect() {
            // Every socket reconnect starts with a fresh ROOMSTATE snapshot.
            // Do not interpret that baseline as a real mode change.
            roomStateInitialized = false
            // Do not add a permanent "Connected to" system row for every source
            // channel; these rows flood the merged All Chats timeline.
        }

        override suspend fun onChatMessage(message: ChatUtils.IRCMessage, userNotice: Boolean) {
            // Keep the Twitch Watch Streak chat notice in chat, but do not use
            // its milestone value as the account's current streak count. GraphQL
            // is the authoritative source for the indicator and count notifications.
            if (!userNotice || showUserNotice) {
                val chatMessage = ChatUtils.parseChatMessage(message)
                if (chatMessage.reply?.message != null) {
                    onMessage(ChatMessage(
                        type = ChatMessage.REPLY_MESSAGE,
                        reply = chatMessage.reply,
                        replyParent = chatMessage,
                    ))
                }
                if (usePubSub && chatMessage.reward != null && !chatMessage.reward.id.isNullOrBlank()) {
                    onRewardMessage(chatMessage, networkLibrary, isLoggedIn, accountId, channelId)
                } else {
                    onChatMessage(chatMessage, networkLibrary, isLoggedIn, accountId, channelId)
                    if (chatMessage.msgId == "unraid") {
                        if (!hideRaid.value) {
                            hideRaid.value = true
                        }
                    }
                }
            }
        }

        override suspend fun onClearMessage(message: ChatUtils.IRCMessage) {
            val deletedLogin = message.tags["login"]?.takeIf { it.isNotBlank() }
            val deletedText = message.params.lastOrNull()?.takeIf { it.isNotBlank() }
            val deletedAt = message.tags["tmi-sent-ts"]?.toLongOrNull()
                ?.let { java.text.DateFormat.getDateTimeInstance().format(java.util.Date(it)) }
            saveModerationLog(channelId, buildString {
                if (deletedAt != null) append(deletedAt).append(" · ")
                append("7TV LOG · Message deleted")
                if (deletedLogin != null) append(" · ").append(deletedLogin)
                if (deletedText != null) append(" · ").append(deletedText.take(120))
                append(" · #").append(channelLogin)
            })
            if (showClearMsg) {
                val chatMessage = ChatUtils.parseClearMessage(message)
                val deletedMessage = chatMessage.targetMsgId?.let { targetId ->
                    synchronized(chatMessages) {
                        chatMessages.find { it.id == targetId }
                    }
                }
                val clearMessage = getClearMessage(chatMessage, deletedMessage, nameDisplay)
                onMessage(clearMessage)
            }
        }

        override suspend fun onClearChat(message: ChatUtils.IRCMessage) {
            val target = message.params.lastOrNull()?.takeIf { it.isNotBlank() }
            val targetUserId = message.tags["target-user-id"]?.takeIf { it.isNotBlank() }
            val duration = message.tags["ban-duration"]?.toLongOrNull()
            val action = when {
                target == null -> "Chat cleared"
                duration != null -> "Timeout"
                else -> "Ban"
            }
            val eventTimestamp = message.tags["tmi-sent-ts"]?.toLongOrNull()
            val eventAt = eventTimestamp?.let {
                java.text.DateFormat.getDateTimeInstance().format(java.util.Date(it))
            }
            val associatedMessage = findRecentModeratedMessage(
                target, targetUserId, eventTimestamp, message.tags["target-msg-id"]
            )
            val log = JSONObject().apply {
                put("action", action)
                put("target", target ?: JSONObject.NULL)
                put("duration", duration ?: JSONObject.NULL)
                put("durationLabel", duration?.let {
                    TwitchApiHelper.getDurationFromSeconds(applicationContext, it.toString())
                } ?: JSONObject.NULL)
                // Twitch IRC CLEARCHAT can include the moderator-supplied ban reason.
                // Keep it separate from the affected user's message context.
                put("reason", message.tags["ban-reason"]?.takeIf { it.isNotBlank() } ?: JSONObject.NULL)
                put("time", eventAt ?: JSONObject.NULL)
                put("channel", channelLogin)
                put("message", associatedMessage ?: JSONObject.NULL)
            }
            saveModerationLog(channelId, log.toString())
            if (showClearChat) {
                onMessage(ChatUtils.parseClearChat(applicationContext, message))
            }
        }

        override suspend fun onNotice(message: ChatUtils.IRCMessage) {
            if (!isLoggedIn) {
                onMessage(ChatUtils.parseNotice(message))
            }
        }

        override suspend fun onRoomState(message: ChatUtils.IRCMessage) {
            val previous = roomState.value
            val emote = message.tags["emote-only"]
            val followers = message.tags["followers-only"]
            val unique = message.tags["r9k"]
            val slow = message.tags["slow"]
            val subs = message.tags["subs-only"]

            // Twitch sends a full ROOMSTATE snapshot on connection and can repeat
            // unchanged fields alongside a single mode change. Treat the first snapshot
            // as a baseline and only log fields that actually changed afterwards.
            // The first ROOMSTATE after connecting/reconnecting is a snapshot of the
            // current settings. Do not report differences from the previous socket session.
            val modeChanges = if (roomStateInitialized) buildList {
                emote?.takeIf { previous?.emote != null && previous.emote != it }?.let {
                    add(if (it == "1") "Emote-only enabled" else "Emote-only disabled")
                }
                followers?.takeIf { previous?.followers != null && hasFollowerModeChanged(previous.followers, it) }?.let { value ->
                    add(if (value.toIntOrNull()?.let { it >= 0 } == true) "Followers-only enabled ($value m)" else "Followers-only disabled")
                }
                unique?.takeIf { previous?.unique != null && previous.unique != it }?.let {
                    add(if (it == "1") "Unique chat enabled" else "Unique chat disabled")
                }
                slow?.takeIf { previous?.slow != null && previous.slow != it }?.let { value ->
                    add(if (value.toIntOrNull()?.let { it > 0 } == true) "Slow mode enabled ($value s)" else "Slow mode disabled")
                }
                subs?.takeIf { previous?.subs != null && previous.subs != it }?.let {
                    add(if (it == "1") "Subscriber-only mode enabled" else "Subscriber-only mode disabled")
                }
            } else emptyList()
            roomStateInitialized = true
            if (modeChanges.isNotEmpty()) {
                saveModerationLog(channelId, buildString {
                    append(java.text.DateFormat.getDateTimeInstance().format(java.util.Date()))
                    append(" · 7TV LOG · ")
                    append(modeChanges.joinToString(", "))
                    append(" · #").append(channelLogin)
                })
            }
            roomState.value = RoomState(
                emote = emote ?: previous?.emote,
                followers = followers ?: previous?.followers,
                unique = unique ?: previous?.unique,
                slow = slow ?: previous?.slow,
                subs = subs ?: previous?.subs
            )
        }

        override suspend fun onDisconnect(message: String, fullMsg: String?) {
            onMessage(ChatMessage(
                systemMsg = ContextCompat.getString(applicationContext, R.string.chat_disconnect).format(channelLogin, message),
                fullMsg = fullMsg
            ))
        }
    }

    private inner class ChatWriteListener(
        private val channelId: String?,
        private val showWebSocketDebugInfo: Boolean,
    ) : ChatReadWebSocket.Listener {
        override suspend fun onConnect() {
            if (showWebSocketDebugInfo) {
                onMessage(ChatMessage(systemMsg = ContextCompat.getString(applicationContext, R.string.websocket_connected).format("Chat write socket")))
            }
        }

        override suspend fun onNotice(message: ChatUtils.IRCMessage) {
            onMessage(ChatUtils.parseNotice(message))
        }

        override suspend fun onUserState(message: ChatUtils.IRCMessage) {
            // USERSTATE is sent by Twitch on the existing authenticated write connection.
            // Treat its badge tags as authoritative; never infer a selection from cached catalogs.
            message.tags["badges"]?.let { badgeTag ->
                val badgeInfo = message.tags["badge-info"]
                    ?.split(',')
                    ?.mapNotNull { entry ->
                        val parts = entry.split('/', limit = 2)
                        val setId = parts.getOrNull(0)
                        val info = parts.getOrNull(1)
                        if (!setId.isNullOrBlank() && info != null) setId to info else null
                    }
                    ?.toMap()
                    .orEmpty()
                val selectedBadges = badgeTag.split(',')
                    .mapNotNull { entry ->
                        val parts = entry.split('/', limit = 2)
                        val setId = parts.getOrNull(0)
                        val version = parts.getOrNull(1)
                        if (!setId.isNullOrBlank() && !version.isNullOrBlank()) {
                            Badge(setId, version, badgeInfo[setId].orEmpty())
                        } else null
                    }
                userChatBadges.value = selectedBadges
            }
            val emoteSets = message.tags["emote-sets"]?.split(",")
            if (emoteSets != null && savedEmoteSets != emoteSets) {
                savedEmoteSets = emoteSets
                if (!loadedUserEmotes) {
                    loadEmoteSets(channelId)
                }
            }
        }

        override suspend fun onDisconnect(message: String, fullMsg: String?) {
            if (showWebSocketDebugInfo) {
                onMessage(ChatMessage(
                    systemMsg = ContextCompat.getString(applicationContext, R.string.websocket_disconnected).format("Chat write socket", message),
                    fullMsg = fullMsg
                ))
            }
        }
    }

    @Synchronized
    private fun clearTopGifters() {
        topGifterTotals.clear()
        seenTopGifterEventIds.clear()
        seenCommunityGiftIds.clear()
        requestedTopGifterProfileIds.clear()
        topGifters.value = emptyList()
    }

    @Synchronized
    private fun recordTopGifterEvent(event: JSONObject, networkLibrary: String?, helixHeaders: Map<String, String>) {
        // Shared-chat notices from another broadcaster belong to that channel's leaderboard,
        // not the main channel's board.
        if (event.has("source_broadcaster_user_id") && !event.isNull("source_broadcaster_user_id")) return

        val noticeType = event.optString("notice_type")
        val isCommunityGift = noticeType == "community_sub_gift"
        val isIndividualGift = noticeType == "sub_gift"
        if (!isCommunityGift && !isIndividualGift) return

        if (event.optBoolean("chatter_is_anonymous", false)) return
        val gifterId = event.optString("chatter_user_id").takeIf { it.isNotBlank() } ?: return
        val gifterName = event.optString("chatter_user_name").takeIf { it.isNotBlank() }
            ?: event.optString("chatter_user_login").takeIf { it.isNotBlank() }
            ?: return

        val giftDetails = event.optJSONObject(if (isCommunityGift) "community_sub_gift" else "sub_gift") ?: return
        // Null identifies anonymous gifts. Twitch has also been observed to send
        // zero for users who opted out of sharing their gifting total.
        if (!giftDetails.has("cumulative_total") || giftDetails.isNull("cumulative_total") ||
            giftDetails.optInt("cumulative_total", -1) == 0
        ) return

        val eventId = event.optString("message_id").takeIf { it.isNotBlank() }
        if (eventId != null && !seenTopGifterEventIds.add(eventId)) return
        if (seenTopGifterEventIds.size > 1000) {
            val iterator = seenTopGifterEventIds.iterator()
            repeat(seenTopGifterEventIds.size - 750) { if (iterator.hasNext()) { iterator.next(); iterator.remove() } }
        }

        val communityGiftId = if (isCommunityGift) {
            giftDetails.optString("id").takeIf { it.isNotBlank() }
        } else {
            giftDetails.optString("community_gift_id").takeIf { it.isNotBlank() }
        }
        // A community gift is counted once from its bundle notice. Its following
        // per-recipient sub_gift notices must not add another gift to the total.
        if (isIndividualGift && communityGiftId != null) return
        if (isCommunityGift && communityGiftId != null && !seenCommunityGiftIds.add(communityGiftId)) return
        if (seenCommunityGiftIds.size > 1000) {
            val iterator = seenCommunityGiftIds.iterator()
            repeat(seenCommunityGiftIds.size - 750) { if (iterator.hasNext()) { iterator.next(); iterator.remove() } }
        }
        val giftCount = if (isCommunityGift) giftDetails.optInt("total", 0) else 1
        if (giftCount <= 0) return

        synchronized(topGifterTotals) {
            val previous = topGifterTotals[gifterId]
            topGifterTotals[gifterId] = TopGifter(
                userId = gifterId,
                displayName = previous?.displayName ?: gifterName,
                giftCount = (previous?.giftCount ?: 0) + giftCount,
                profileImageUrl = previous?.profileImageUrl,
            )
            topGifters.value = topGifterTotals.values.sortedWith(
                compareByDescending<TopGifter> { it.giftCount }.thenBy { it.displayName.lowercase() }
            ).take(10)
        }
        refreshTopGifterProfiles(networkLibrary, helixHeaders)
    }

    private fun refreshTopGifterProfiles(networkLibrary: String?, helixHeaders: Map<String, String>) {
        val ids = topGifters.value.filter { it.profileImageUrl.isNullOrBlank() }
            .map { it.userId }
            .filter { requestedTopGifterProfileIds.add(it) }
        if (ids.isEmpty()) return
        viewModelScope.launch {
            try {
                val users = helixRepository.getUsers(networkLibrary, helixHeaders, ids = ids).data
                synchronized(topGifterTotals) {
                    users.forEach { user ->
                        val id = user.id ?: return@forEach
                        val current = topGifterTotals[id] ?: return@forEach
                        topGifterTotals[id] = current.copy(profileImageUrl = user.profileImageURL)
                    }
                    topGifters.value = topGifterTotals.values.sortedWith(
                        compareByDescending<TopGifter> { it.giftCount }.thenBy { it.displayName.lowercase() }
                    ).take(10)
                }
            } catch (_: Exception) {
                ids.forEach { requestedTopGifterProfileIds.remove(it) }
            }
        }
    }

    private inner class EventSubListener(
        private val helixHeaders: Map<String, String>,
        private val channelLogin: String,
        private val showUserNotice: Boolean,
        private val showClearChat: Boolean,
        private val usePubSub: Boolean,
        private val networkLibrary: String?,
        private val isLoggedIn: Boolean,
        private val accountId: String?,
        private val channelId: String?,
        private val moderationOnly: Boolean = false,
        private val sharedChatOnly: Boolean = false,
    ) : EventSubWebSocket.Listener {
        override suspend fun onConnect() {
            if (!moderationOnly && !sharedChatOnly) onMessage(ChatMessage(systemMsg = ContextCompat.getString(applicationContext, R.string.chat_join).format(channelLogin)))
        }

        override suspend fun onWelcomeMessage(sessionId: String) {
            val subscriptions = when {
                moderationOnly -> listOf(
                    Triple("channel.moderate", "2", true),
                )
                sharedChatOnly -> listOf(
                    // The viewer token pays cost 1 for each broadcaster-scoped
                    // Shared Chat subscription. Subscribe only to begin; the existing
                    // Helix session refresh detects participant updates and session end.
                    // Three subscriptions per channel exhaust Twitch's cost-10 limit
                    // quickly when All Chats has several channels open.
                    Triple("channel.shared_chat.begin", "1", false),
                )
                else -> listOf(
                    Triple("channel.chat.clear", "1", false),
                    Triple("channel.chat.message", "1", false),
                    Triple("channel.chat.notification", "1", false),
                    Triple("channel.chat_settings.update", "1", false),
                    Triple("channel.moderate", "2", true),
                    // Twitch documents these broadcaster-only Shared Chat events at cost 0.
                    Triple("channel.shared_chat.begin", "1", false),
                    Triple("channel.shared_chat.update", "1", false),
                    Triple("channel.shared_chat.end", "1", false),
                )
            }
            // Create subscriptions one at a time. Parallel POSTs from every open
            // chat can race Twitch's per-transport cost accounting and trigger 429s.
            for ((type, version, moderatorCondition) in subscriptions) {
                try {
                    helixRepository.createEventSubSubscription(
                        networkLibrary, helixHeaders, accountId, channelId, type, sessionId, version,
                        moderatorCondition, broadcasterOnlyCondition = type.startsWith("channel.shared_chat.")
                    )?.let { error ->
                        if (type != "channel.moderate" && !type.startsWith("channel.shared_chat.") ||
                            moderationEventSubManager.shouldReportSubscriptionError()
                        ) {
                            val costDiagnostic = if (
                                error.startsWith("HTTP 429:") &&
                                moderationEventSubManager.shouldCollectCostDiagnostic()
                            ) {
                                try {
                                    helixRepository.getEventSubSubscriptionCost(networkLibrary, helixHeaders)
                                } catch (_: Exception) {
                                    null
                                }
                            } else null
                            val details = listOfNotNull(error, costDiagnostic).joinToString("\n")
                            onMessage(ChatMessage(
                                systemMsg = "Twitch EventSub $type subscription failed: $details",
                                fullMsg = details
                            ))
                        }
                    }
                } catch (e: Exception) {
                    if ((type == "channel.moderate" || type.startsWith("channel.shared_chat.")) &&
                        moderationEventSubManager.shouldReportSubscriptionError()
                    ) {
                        onMessage(ChatMessage(
                            systemMsg = "Twitch EventSub $type subscription failed: ${e.message ?: "Unknown error"}",
                            fullMsg = e.stackTraceToString()
                        ))
                    }
                }
            }
        }

        override suspend fun onChatMessage(event: JSONObject, timestamp: String?) {
            val chatMessage = EventSubUtils.parseChatMessage(event, timestamp)
            if (usePubSub && chatMessage.reward != null && !chatMessage.reward.id.isNullOrBlank()) {
                onRewardMessage(chatMessage, networkLibrary, isLoggedIn, accountId, channelId)
            } else {
                onChatMessage(chatMessage, networkLibrary, isLoggedIn, accountId, channelId)
            }
        }

        override suspend fun onUserNotice(event: JSONObject, timestamp: String?) {
            // Watch-streak EventSub notices remain available to chat rendering,
            // but their event count is not used for the account indicator or
            // notifications. Only the Twitch GraphQL milestone refresh may update those.
            if (moderationOnly) {
                if (event.optString("notice_type") == "watch_streak" &&
                    applicationContext.prefs().getBoolean(C.CHAT_WATCH_STREAKS, true)
                ) {
                    val streak = event.optJSONObject("watch_streak")
                    val count = streak?.optInt("streak_count", 0)?.takeIf { it > 0 }
                    val points = streak?.let {
                        it.optInt("channel_points_awarded", it.optInt("points_awarded", 0))
                    }?.takeIf { it > 0 }
                    if (count != null) {
                        val message = buildString {
                            append("Watch streak · ")
                            append(count)
                            append(if (count == 1) " stream" else " streams")
                            if (points != null) append(" · +").append(points).append(" Channel Points")
                        }
                        onMessage(ChatMessage(systemMsg = message, fullMsg = event.toString()))
                    }
                }
            } else {
                // Badge unlock notices are account-specific and independent of chat notice visibility.
                if (event.optString("notice_type") == "bits_badge_tier") {
                    viewModelScope.launch {
                        notifyBitsBadgeEarned(event, networkLibrary, helixHeaders, accountId, channelLogin)
                    }
                }
                // Leaderboard tracking must not depend on whether the user has chat notices hidden.
                recordTopGifterEvent(event, networkLibrary, helixHeaders)
                if (showUserNotice) {
                    onChatMessage(EventSubUtils.parseUserNotice(event, timestamp), networkLibrary, isLoggedIn, accountId, channelId)
                }
            }
        }

        override suspend fun onClearChat(event: JSONObject, timestamp: String?) {
            val eventTime = timestamp?.let { Instant.parseOrNull(it)?.toEpochMilliseconds() }
                ?.takeIf { it > 0L }
                ?.let { java.text.DateFormat.getDateTimeInstance().format(java.util.Date(it)) }
            val logEntry = JSONObject().apply {
                put("action", "Chat cleared")
                put("target", JSONObject.NULL)
                put("moderator", JSONObject.NULL)
                put("time", eventTime ?: JSONObject.NULL)
                put("channel", channelLogin)
                put("message", JSONObject.NULL)
            }
            saveModerationLog(channelId, logEntry.toString())
            if (showClearChat) {
                onMessage(EventSubUtils.parseClearChat(applicationContext, event, timestamp))
            }
        }

        override suspend fun onRoomState(event: JSONObject, timestamp: String?) {
            val previous = roomState.value
            val updated = EventSubUtils.parseRoomState(event)
            // EventSub and IRC can report the same setting change. Only log a field
            // when its value actually changes, and preserve fields omitted by a
            // partial EventSub payload instead of resetting them to defaults.
            fun includes(field: String) = event.has(field) && !event.isNull(field)
            val hasEmote = includes("emote_mode")
            val hasFollowers = includes("follower_mode")
            val hasUnique = includes("unique_chat_mode")
            val hasSlow = includes("slow_mode")
            val hasSubs = includes("subscriber_mode")
            // EventSub sometimes omits the follower duration on a partial update.
            // Keep the last known duration rather than turning an active mode into
            // "0 minutes", which would look like a second setting change.
            val nextFollowers = if (updated.followers == "-1") {
                "-1"
            } else {
                event.optInt("follower_mode_duration_minutes", 0).takeIf { it > 0 }?.toString()
                    ?: previous?.followers?.takeIf { it != "-1" }
                    ?: "0"
            }
            val changes = buildList {
                if (hasEmote && previous?.emote != null && previous.emote != updated.emote) {
                    add(if (updated.emote == "1") "Emote-only enabled" else "Emote-only disabled")
                }
                if (hasFollowers && previous?.followers != null && hasFollowerModeChanged(previous.followers, nextFollowers)) {
                    val duration = nextFollowers.toIntOrNull() ?: 0
                    add(if (nextFollowers != "-1") {
                        if (duration > 0) "Followers-only enabled ($duration min)" else "Followers-only enabled"
                    } else "Followers-only disabled")
                }
                if (hasUnique && previous?.unique != null && previous.unique != updated.unique) {
                    add(if (updated.unique == "1") "Unique chat enabled" else "Unique chat disabled")
                }
                if (hasSlow && previous?.slow != null && previous.slow != updated.slow) {
                    val duration = event.optInt("slow_mode_wait_time_seconds", 0)
                    add(if (updated.slow != "0") {
                        if (duration > 0) "Slow mode enabled ($duration sec)" else "Slow mode enabled"
                    } else "Slow mode disabled")
                }
                if (hasSubs && previous?.subs != null && previous.subs != updated.subs) {
                    add(if (updated.subs == "1") "Subscriber-only mode enabled" else "Subscriber-only mode disabled")
                }
            }
            if (changes.isNotEmpty()) {
                val eventTime = timestamp?.let { Instant.parseOrNull(it)?.toEpochMilliseconds()?.takeIf { ms -> ms > 0L } }
                    ?.let { java.text.DateFormat.getDateTimeInstance().format(java.util.Date(it)) }
                val logEntry = JSONObject().apply {
                    put("action", "Chat settings updated")
                    put("moderator", JSONObject.NULL)
                    put("time", eventTime ?: JSONObject.NULL)
                    put("channel", channelLogin)
                    put("message", changes.joinToString(" · "))
                }
                saveModerationLog(channelId, logEntry.toString())
            }
            roomState.value = RoomState(
                emote = if (hasEmote) updated.emote else previous?.emote,
                followers = if (hasFollowers) nextFollowers else previous?.followers,
                unique = if (hasUnique) updated.unique else previous?.unique,
                slow = if (hasSlow) updated.slow else previous?.slow,
                subs = if (hasSubs) updated.subs else previous?.subs,
            )
        }

        override suspend fun onSharedChat(event: JSONObject, subscriptionType: String) {
            if (event.optString("broadcaster_user_id") != channelId) return
            // EventSub is the immediate signal; the Helix session response below supplies
            // the authoritative participant list and profile images.
            val wasActive = isNativeSharedChatActive.value
            isNativeSharedChatActive.value = subscriptionType != "channel.shared_chat.end"
            if (subscriptionType == "channel.shared_chat.begin") {
                val sessionId = event.optString("session_id").takeIf { it.isNotBlank() && it != "null" }
                if (sessionId != null && sessionId != lastSharedChatStartedSessionId ||
                    sessionId == null && !wasActive
                ) {
                    announceSharedChatStarted(sessionId)
                }
            }
            (applicationContext.applicationContext as? XtraApp)
                ?.xtraModule?.sharedChatParticipantsCache?.invalidate(channelId.orEmpty())
            if (subscriptionType == "channel.shared_chat.end") delay(500L)
            loadSharedChatParticipants(channelId)
        }

        override suspend fun onModerate(event: JSONObject, timestamp: String?) {
            val moderator = event.optString("moderator_user_name").takeIf { it.isNotBlank() } ?: event.optString("moderator_user_login")
            val action = event.optString("action").takeIf { it.isNotBlank() } ?: "moderation action"
            val sourceChannel = event.optString("source_broadcaster_user_name").takeIf { it.isNotBlank() } ?: event.optString("source_broadcaster_user_login").takeIf { it.isNotBlank() }
            val actionData = event.optJSONObject(action)
            val target = actionData?.optString("user_name")?.takeIf { it.isNotBlank() } ?: actionData?.optString("user_login")?.takeIf { it.isNotBlank() }
            val reason = actionData?.optString("reason")?.takeIf { it.isNotBlank() }
            val duration = actionData?.optInt("duration", 0)?.takeIf { it > 0 }
            val eventTime = timestamp?.let { Instant.parseOrNull(it)?.toEpochMilliseconds()?.takeIf { ms -> ms > 0 } }
            val timeLabel = eventTime?.let { java.text.DateFormat.getDateTimeInstance().format(java.util.Date(it)) }
            val sourceLabel = sourceChannel ?: channelLogin
            val actionMessage = actionData?.optString("message")?.takeIf { it.isNotBlank() && it != "null" }
                ?: actionData?.optString("text")?.takeIf { it.isNotBlank() && it != "null" }
                ?: findRecentModeratedMessage(target, actionData?.optString("user_id"), eventTime, null)
            val logEntry = JSONObject().apply {
                put("action", action.replace('_', ' '))
                put("target", target ?: JSONObject.NULL)
                put("moderator", moderator ?: JSONObject.NULL)
                put("duration", duration ?: JSONObject.NULL)
                put("reason", reason ?: JSONObject.NULL)
                put("time", timeLabel ?: JSONObject.NULL)
                put("channel", sourceLabel)
                put("message", actionMessage ?: JSONObject.NULL)
            }
            saveModerationLog(channelId, logEntry.toString())
        }

        override suspend fun onDisconnect(message: String, fullMsg: String?) {
            if (!sharedChatOnly) {
                onMessage(ChatMessage(
                    systemMsg = ContextCompat.getString(applicationContext, R.string.chat_disconnect).format(channelLogin, message),
                    fullMsg = fullMsg
                ))
            }
        }
    }

    private inner class PubSubListener(
        private val channelLogin: String,
        private val collectPoints: Boolean,
        private val notifyPoints: Boolean,
        private val showRaids: Boolean,
        private val showPolls: Boolean,
        private val showPredictions: Boolean,
        private val networkLibrary: String?,
        private val gqlHeaders: Map<String, String>,
        private val isLoggedIn: Boolean,
        private val accountId: String?,
        private val channelId: String?,
        private val enableIntegrity: Boolean,
        private val showWebSocketDebugInfo: Boolean,
    ) : HermesWebSocket.Listener {
        override suspend fun onConnect() {
            if (showWebSocketDebugInfo) {
                onMessage(ChatMessage(systemMsg = ContextCompat.getString(applicationContext, R.string.websocket_connected).format("PubSub")))
            }
        }

        override suspend fun onPlaybackMessage(message: JSONObject) {
            val playbackMessage = PubSubUtils.parsePlaybackMessage(message)
            if (playbackMessage != null) {
                playbackMessage.live?.let {
                    if (it) {
                        onMessage(ChatMessage(
                            type = ChatMessage.NOTICE_MESSAGE,
                            systemMsg = ContextCompat.getString(applicationContext, R.string.stream_live).format(channelLogin),
                        ))
                    } else {
                        onMessage(ChatMessage(
                            type = ChatMessage.NOTICE_MESSAGE,
                            systemMsg = ContextCompat.getString(applicationContext, R.string.stream_offline).format(channelLogin),
                        ))
                    }
                }
                _playbackMessage.value = playbackMessage
            }
        }

        override suspend fun onStreamInfo(message: JSONObject) {
            _streamInfo.value = PubSubUtils.parseStreamInfo(message)
        }

        override suspend fun onRewardMessage(message: JSONObject) {
            val chatMessage = PubSubUtils.parseRewardMessage(message)
            if (!chatMessage.message.isNullOrBlank()) {
                onRewardMessage(chatMessage, networkLibrary, isLoggedIn, accountId, channelId)
            } else {
                onChatMessage(chatMessage, networkLibrary, isLoggedIn, accountId, channelId)
            }
        }

        override suspend fun onPointsEarned(message: JSONObject) {
            val result = PubSubUtils.parsePointsEarned(message)
            val points = result.first
            val messageChannelId = result.second
            if (channelId == messageChannelId) {
                val gained = points.pointsGained
                if (gained != null) {
                    val current = channelPointsBalance.value
                    if (current != null) channelPointsBalance.value = current + gained
                    else refreshChannelPointsBalance(channelLogin)
                } else {
                    refreshChannelPointsBalance(channelLogin)
                }
                if (notifyPoints) {
                    onMessage(ChatMessage(
                        type = ChatMessage.NOTICE_MESSAGE,
                        systemMsg = ContextCompat.getString(applicationContext, R.string.points_earned).format(points.pointsGained),
                        timestamp = points.timestamp,
                        fullMsg = points.fullMsg
                    ))
                }
            }
        }

        override suspend fun onClaimAvailable() {
            if (collectPoints && !gqlHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                viewModelScope.launch {
                    try {
                        val contextResponse = graphQLRepository.loadChannelPointsContext(networkLibrary, gqlHeaders, channelLogin)
                        if (enableIntegrity) {
                            contextResponse.errors?.find { it.message == C.FAILED_INTEGRITY_CHECK }?.let {
                                integrity.emit("refresh")
                                return@launch
                            }
                        }
                        val pointsContext = contextResponse.data?.community?.channel?.self?.communityPoints
                        pointsContext?.balance?.let { channelPointsBalance.value = it }
                        pointsContext?.availableClaim?.id?.let { claimId ->
                            val claimResponse = graphQLRepository.loadClaimPoints(networkLibrary, gqlHeaders, channelId, claimId)
                            if (enableIntegrity) {
                                claimResponse.errors?.find { it.message == C.FAILED_INTEGRITY_CHECK }?.let {
                                    integrity.emit("refresh")
                                    return@launch
                                }
                            }
                            refreshChannelPointsBalance(channelLogin)
                        }
                    } catch (e: Exception) {
                    }
                }
            }
        }

        override suspend fun onMinuteWatched() {
            if (!streamId.isNullOrBlank()) {
                try {
                    playerRepository.sendMinuteWatched(networkLibrary, accountId, streamId, channelId, channelLogin, gqlHeaders = gqlHeaders)
                } catch (e: Exception) {

                }
            }
        }

        override suspend fun onRaidUpdate(message: JSONObject, openStream: Boolean) {
            if (showRaids) {
                PubSubUtils.onRaidUpdate(message, openStream)?.let {
                    if (it.raidId != usedRaidId) {
                        usedRaidId = it.raidId
                        raidClosed = false
                        if (collectPoints && !gqlHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                            viewModelScope.launch {
                                try {
                                    val response = graphQLRepository.loadJoinRaid(networkLibrary, gqlHeaders, it.raidId)
                                    if (enableIntegrity) {
                                        response.errors?.find { it.message == C.FAILED_INTEGRITY_CHECK }?.let {
                                            integrity.emit("refresh")
                                            return@launch
                                        }
                                    }
                                } catch (e: Exception) {

                                }
                            }
                        }
                    }
                    raid.value = it
                }
            }
        }

        override suspend fun onPollUpdate(message: JSONObject) {
            if (showPolls) {
                PubSubUtils.onPollUpdate(message)?.let {
                    if (it.id != usedPollId) {
                        usedPollId = it.id
                        pollClosed = false
                        pollTimeoutJob?.cancel()
                        if (it.remainingMilliseconds != null) {
                            val secondsLeft = it.remainingMilliseconds / 1000
                            if (secondsLeft > 0) {
                                pollSecondsLeft.value = secondsLeft
                                pollTimer?.cancel()
                                pollTimer = Timer().apply {
                                    scheduleAtFixedRate(1000, 1000) {
                                        val seconds = pollSecondsLeft.value
                                        if (seconds != null) {
                                            pollSecondsLeft.value = seconds - 1
                                            if (seconds <= 1) {
                                                this@apply.cancel()
                                            }
                                        } else {
                                            this@apply.cancel()
                                        }
                                    }
                                }
                            }
                        }
                    } else if (it.status == "COMPLETED" || it.status == "TERMINATED") {
                        pollClosed = false
                    }
                    poll.value = it
                }
            }
        }

        override suspend fun onPredictionUpdate(message: JSONObject) {
            if (showPredictions) {
                PubSubUtils.onPredictionUpdate(message)?.let {
                    if (it.id != usedPredictionId) {
                        usedPredictionId = it.id
                        predictionClosed = false
                        predictionTimeoutJob?.cancel()
                        if (it.createdAt != null && it.predictionWindowSeconds != null) {
                            val secondsLeft = ((((it.createdAt + (it.predictionWindowSeconds * 1000)) - System.currentTimeMillis())) / 1000).toInt()
                            if (secondsLeft > 0) {
                                predictionSecondsLeft.value = secondsLeft
                                predictionTimer?.cancel()
                                predictionTimer = Timer().apply {
                                    scheduleAtFixedRate(1000, 1000) {
                                        val seconds = predictionSecondsLeft.value
                                        if (seconds != null) {
                                            predictionSecondsLeft.value = seconds - 1
                                            if (seconds <= 1) {
                                                this@apply.cancel()
                                            }
                                        } else {
                                            this@apply.cancel()
                                        }
                                    }
                                }
                            }
                        }
                    } else if (it.status == "LOCKED" || it.status == "CANCEL_PENDING" || it.status == "RESOLVE_PENDING") {
                        predictionClosed = false
                    }
                    prediction.value = it
                }
            }
        }

        override suspend fun onDisconnect(message: String, fullMsg: String?) {
            if (showWebSocketDebugInfo) {
                onMessage(ChatMessage(
                    systemMsg = ContextCompat.getString(applicationContext, R.string.websocket_disconnected).format("PubSub", message),
                    fullMsg = fullMsg
                ))
            }
        }
    }

    private inner class STVEventApiListener(
        private val useWebp: Boolean,
        private val showNamePaints: Boolean,
        private val showSTVBadges: Boolean,
        private val showPersonalEmotes: Boolean,
        private val stvLiveUpdates: Boolean,
        private val networkLibrary: String?,
        private val isLoggedIn: Boolean,
        private val accountId: String?,
        private val channelId: String?,
        private val showWebSocketDebugInfo: Boolean,
    ) : STVEventApiWebSocket.Listener {
        override suspend fun onConnect() {
            if (showWebSocketDebugInfo) {
                onMessage(ChatMessage(systemMsg = ContextCompat.getString(applicationContext, R.string.websocket_connected).format("7TV Event API")))
            }
        }

        override suspend fun onEmoteSetUpdate(body: JSONObject) {
            val result = STVEventApiUtils.parseEmoteSetUpdate(body, useWebp, channelSTVEmoteSetId)
            if (result != null) {
                if (result.channelSet) {
                    if (stvLiveUpdates) {
                        val removedEmotes = (result.removed + result.updated.map { it.first }).map { it.name }
                        val newEmotes = result.added + result.updated.map { it.second }
                        synchronized(thirdPartyEmotes) {
                            thirdPartyEmotes.removeAll { it.name in removedEmotes }
                            thirdPartyEmotes.addAll(newEmotes)
                        }
                        reloadMessages.value = reloadMessages.value + 1
                        viewModelScope.launch {
                            thirdPartyEmotesUpdated.emit(Unit)
                        }
                        synchronized(allEmotes) {
                            allEmotes.removeAll { it in removedEmotes }
                            allEmotes.addAll(newEmotes.filter { it.name !in allEmotes }.mapNotNull { it.name })
                        }
                    }
                } else {
                    if (showPersonalEmotes) {
                        val removedEmotes = (result.removed + result.updated.map { it.first }).map { it.name }
                        synchronized(personalEmoteSets) {
                            val existingSet = personalEmoteSets[result.setId]?.filter { it.name !in removedEmotes } ?: emptyList()
                            personalEmoteSets.remove(result.setId)
                            val set = existingSet + result.added + result.updated.map { it.second }
                            personalEmoteSets[result.setId] = set
                        }
                        if (isLoggedIn && !accountId.isNullOrBlank() && result.setId == userSTVEmoteSetId) {
                            viewModelScope.launch {
                                thirdPartyEmotesUpdated.emit(Unit)
                            }
                        }
                    }
                }
            }
        }

        override suspend fun onCosmetic(body: JSONObject) {
            val result = STVEventApiUtils.parseCosmetic(body, useWebp)
            if (result != null) {
                when (result) {
                    is STVEventApiUtils.Cosmetic.Paint -> {
                        if (showNamePaints) {
                            synchronized(namePaints) {
                                namePaints.find { it.id == result.paint.id }?.let { namePaints.remove(it) }
                                namePaints.add(result.paint)
                            }
                        }
                    }
                    is STVEventApiUtils.Cosmetic.Badge -> {
                        if (showSTVBadges) {
                            synchronized(stvBadges) {
                                stvBadges.find { it.id == result.badge.id }?.let { stvBadges.remove(it) }
                                stvBadges.add(result.badge)
                            }
                        }
                    }
                }
            }
        }

        override suspend fun onEntitlement(body: JSONObject) {
            val result = STVEventApiUtils.parseEntitlement(body)
            if (result != null) {
                when (result) {
                    is STVEventApiUtils.Entitlement.Paint -> {
                        if (showNamePaints) {
                            synchronized(stvUsers) {
                                val user = stvUsers.find { it.userId == result.userId }
                                if (user != null) {
                                    if (user.paintId != result.paintId) {
                                        user.paintId = result.paintId
                                        true
                                    } else false
                                } else {
                                    stvUsers.add(STVUser(
                                        userId = result.userId,
                                        paintId = result.paintId
                                    ))
                                    true
                                }
                            }.let {
                                if (it) {
                                    updateUserMessages.emit(result.userId)
                                }
                            }
                        }
                    }
                    is STVEventApiUtils.Entitlement.Badge -> {
                        if (showSTVBadges) {
                            synchronized(stvUsers) {
                                val user = stvUsers.find { it.userId == result.userId }
                                if (user != null) {
                                    if (user.badgeId != result.badgeId) {
                                        user.badgeId = result.badgeId
                                        true
                                    } else false
                                } else {
                                    stvUsers.add(STVUser(
                                        userId = result.userId,
                                        badgeId = result.badgeId
                                    ))
                                    true
                                }
                            }.let {
                                if (it) {
                                    updateUserMessages.emit(result.userId)
                                }
                            }
                        }
                    }
                    is STVEventApiUtils.Entitlement.EmoteSet -> {
                        if (showPersonalEmotes) {
                            synchronized(stvUsers) {
                                val user = stvUsers.find { it.userId == result.userId }
                                if (user != null) {
                                    if (user.emoteSetId != result.setId) {
                                        user.emoteSetId = result.setId
                                        true
                                    } else false
                                } else {
                                    stvUsers.add(STVUser(
                                        userId = result.userId,
                                        emoteSetId = result.setId
                                    ))
                                    true
                                }
                            }.let {
                                if (it) {
                                    updateUserMessages.emit(result.userId)
                                }
                            }
                            if (isLoggedIn && !accountId.isNullOrBlank() && result.userId == accountId) {
                                userSTVEmoteSetId = result.setId
                                viewModelScope.launch {
                                    thirdPartyEmotesUpdated.emit(Unit)
                                }
                            }
                        }
                    }
                }
            }
        }

        override suspend fun onUpdatePresence(sessionId: String) {
            onUpdatePresence(networkLibrary, sessionId, channelId, true)
        }

        override suspend fun onDisconnect(message: String, fullMsg: String?) {
            if (showWebSocketDebugInfo) {
                onMessage(ChatMessage(
                    systemMsg = ContextCompat.getString(applicationContext, R.string.websocket_disconnected).format("7TV Event API", message),
                    fullMsg = fullMsg
                ))
            }
        }
    }

    private suspend fun onChatMessage(message: ChatMessage, networkLibrary: String?, isLoggedIn: Boolean, accountId: String?, channelId: String?) {
        // Ordinary channel messages identify their broadcaster through roomId. Resolve
        // that profile once per channel so All Chats can show the channel avatar even
        // when the channel was restored from a saved tab. The merged adapter applies
        // this metadata only in All Chats; individual chat keeps its normal layout.
        // Twitch omits source-room-id for messages from the local broadcaster.
        // Use roomId as their source so the host avatar is available too.
        val sourceChannelId = message.sourceRoomId?.takeIf { it.isNotBlank() } ?: message.roomId
        if (message.sourceRoomId.isNullOrBlank()) {
            loadSharedChatSourceProfile(message.roomId)
        }
        if (!sourceChannelId.isNullOrBlank()) {
            val knownProfile = sharedChatParticipantUsers.value.firstOrNull { it.id == sourceChannelId }
            if (knownProfile != null && sharedChatParticipants.value.contains(sourceChannelId)) {
                message.sourceChannelImageUrl = knownProfile.profileImageURL
                message.sourceChannelName = knownProfile.displayName ?: knownProfile.login
            } else if (sourceChannelId != channelId) {
                loadSharedChatSourceProfile(sourceChannelId)
            }
        }
        onMessage(message)
        addChatter(message.userName)
        if (isLoggedIn && !accountId.isNullOrBlank() && message.userId == accountId) {
            onUpdatePresence(networkLibrary, null, channelId, false)
        }
    }

    private fun addChatter(displayName: String?) {
        if (displayName.isNullOrBlank()) return
        synchronized(autoCompleteList) {
            if (chatters.containsKey(displayName)) return
            if (chatters.size >= maxCachedChatters) {
                val oldest = chatters.entries.iterator()
                if (oldest.hasNext()) {
                    val entry = oldest.next()
                    oldest.remove()
                    autoCompleteList.remove(entry.value)
                }
            }
            val chatter = Chatter(displayName)
            chatters[displayName] = chatter
            autoCompleteList.add(chatter)
        }
    }

    private fun onUpdatePresence(networkLibrary: String?, sessionId: String?, channelId: String?, self: Boolean) {
        stvUserId?.let { stvUserId ->
            if (stvUserId.isNotBlank() && !channelId.isNullOrBlank() && (self && !sessionId.isNullOrBlank() || !self) &&
                stvLastPresenceUpdate?.let { (System.currentTimeMillis() - it) > 10000 } != false) {
                stvLastPresenceUpdate = System.currentTimeMillis()
                viewModelScope.launch {
                    try {
                        playerRepository.sendSTVPresence(networkLibrary, stvUserId, channelId, sessionId, self)
                    } catch (e: Exception) {

                    }
                }
            }
        }
    }

    private suspend fun onRewardMessage(message: ChatMessage, networkLibrary: String?, isLoggedIn: Boolean, accountId: String?, channelId: String?) {
        if (message.reward?.id != null) {
            synchronized(rewardList) {
                val item = rewardList.find { it.reward?.id == message.reward.id && it.userId == message.userId }
                if (item != null) {
                    rewardList.remove(item)
                    item
                } else {
                    rewardList.add(message)
                    null
                }
            }.let { item ->
                if (item != null) {
                    onChatMessage(ChatMessage(
                        type = ChatMessage.USER_MESSAGE,
                        id = message.id ?: item.id,
                        userId = message.userId ?: item.userId,
                        userLogin = message.userLogin ?: item.userLogin,
                        userName = message.userName ?: item.userName,
                        message = message.message ?: item.message,
                        color = message.color ?: item.color,
                        emotes = message.emotes ?: item.emotes,
                        badges = message.badges ?: item.badges,
                        isAction = message.isAction || item.isAction,
                        isFirst = message.isFirst || item.isFirst,
                        bits = message.bits ?: item.bits,
                        systemMsg = message.systemMsg ?: item.systemMsg,
                        msgId = message.msgId ?: item.msgId,
                        reward = ChannelPointReward(
                            id = message.reward.id,
                            title = message.reward.title ?: item.reward?.title,
                            cost = message.reward.cost ?: item.reward?.cost,
                            url1x = message.reward.url1x ?: item.reward?.url1x,
                            url2x = message.reward.url2x ?: item.reward?.url2x,
                            url4x = message.reward.url4x ?: item.reward?.url4x,
                        ),
                        timestamp = message.timestamp ?: item.timestamp,
                        fullMsg = message.fullMsg ?: item.fullMsg,
                    ), networkLibrary, isLoggedIn, accountId, channelId)
                }
            }
        } else {
            onChatMessage(message, networkLibrary, isLoggedIn, accountId, channelId)
        }
    }

    private fun loadEmoteSets(channelId: String?) {
        val helixHeaders = TwitchApiHelper.getHelixHeaders(applicationContext)
        if (!savedEmoteSets.isNullOrEmpty() && !helixHeaders[C.HEADER_CLIENT_ID].isNullOrBlank() && !helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
            viewModelScope.launch {
                try {
                    val networkLibrary = applicationContext.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP)
                    val animateGifs =  applicationContext.prefs().getBoolean(C.ANIMATED_EMOTES, true)
                    val emotes = mutableListOf<TwitchEmote>()
                    savedEmoteSets?.chunked(25)?.forEach { list ->
                        playerRepository.loadEmotesFromSet(networkLibrary, helixHeaders, list, animateGifs).let { emotes.addAll(it) }
                    }
                    if (emotes.isNotEmpty()) {
                        val sorted = emotes.sortedByDescending { it.setId }
                        savedUserEmotes = sorted
                        synchronized(userEmotes) {
                            userEmotes.clear()
                            userEmotes.addAll(
                                sorted.sortedByDescending { it.ownerId == channelId }.map {
                                    Emote(
                                        name = it.name,
                                        url1x = it.url1x,
                                        url2x = it.url2x,
                                        url3x = it.url3x,
                                        url4x = it.url4x,
                                        format = it.format
                                    )
                                }
                            )
                        }
                        userEmotesUpdated.emit(Unit)
                        synchronized(autoCompleteList) {
                            autoCompleteList.addAll(sorted.map {
                                Emote(
                                    name = it.name,
                                    url1x = it.url1x,
                                    url2x = it.url2x,
                                    url3x = it.url3x,
                                    url4x = it.url4x,
                                    format = it.format
                                )
                            }.filter { it !in autoCompleteList })
                        }
                        synchronized(allEmotes) {
                            allEmotes.addAll(sorted.filter { it.name !in allEmotes }.mapNotNull { it.name })
                        }
                    }
                } catch (e: Exception) {

                }
            }
        }
    }

    fun startPollTimeout(hide: () -> Unit) {
        pollTimeoutJob?.cancel()
        pollTimeoutJob = viewModelScope.launch {
            delay(20.seconds)
            hide()
        }
    }

    fun startPredictionTimeout(hide: () -> Unit) {
        predictionTimeoutJob?.cancel()
        predictionTimeoutJob = viewModelScope.launch {
            delay(20.seconds)
            hide()
        }
    }

    fun send(message: CharSequence, replyId: String?, networkLibrary: String?, gqlHeaders: Map<String, String>, helixHeaders: Map<String, String>, accountId: String?, channelId: String?, channelLogin: String?, useApiCommands: Boolean, useApiChatMessages: Boolean, enableIntegrity: Boolean) {
        if (useApiCommands) {
            viewModelScope.launch {
                try {
                    if (replyId == null && message.startsWith("/")) {
                        sendCommand(message, networkLibrary, gqlHeaders, helixHeaders, accountId, channelId, channelLogin, useApiChatMessages, enableIntegrity)
                    } else {
                        sendMessage(message, networkLibrary, gqlHeaders, helixHeaders, accountId, channelId, useApiChatMessages, enableIntegrity, replyId)
                    }
                } catch (e: Exception) {

                }
            }
        } else {
            if (replyId == null && (message == "/dc" || message == "/disconnect")) {
                disconnect()
            } else {
                viewModelScope.launch {
                    try {
                        sendMessage(message, networkLibrary, gqlHeaders, helixHeaders, accountId, channelId, useApiChatMessages, enableIntegrity, replyId)
                    } catch (e: Exception) {

                    }
                }
            }
        }
    }

    private suspend fun sendMessage(message: CharSequence, networkLibrary: String?, gqlHeaders: Map<String, String>, helixHeaders: Map<String, String>, accountId: String?, channelId: String?, useApiChatMessages: Boolean, enableIntegrity: Boolean, replyId: String? = null) {
        if (useApiChatMessages) {
            if (!gqlHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                graphQLRepository.sendMessage(networkLibrary, gqlHeaders, channelId, message.toString(), replyId).also { response ->
                    if (enableIntegrity) {
                        response.errors?.find { it.message == C.FAILED_INTEGRITY_CHECK }?.let {
                            integrity.emit("refresh")
                            return
                        }
                    }
                }.takeIf { !it.errors.isNullOrEmpty() }?.toString()
            } else {
                if (!helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                    helixRepository.sendMessage(networkLibrary, helixHeaders, accountId, channelId, message.toString(), replyId)
                } else null
            }?.let {
                onMessage(ChatMessage(systemMsg = it))
            }
        } else {
            chatWriteIRCSocket?.send(message, replyId) ?: chatWriteWebSocket?.send(message, replyId)
        }
        val usedEmotes = hashSetOf<RecentEmote>()
        val currentTime = System.currentTimeMillis()
        synchronized(allEmotes) {
            message.split(' ').forEach { word ->
                allEmotes.find { it == word }?.let { usedEmotes.add(RecentEmote(word, currentTime)) }
            }
        }
        if (usedEmotes.isNotEmpty()) {
            playerRepository.insertRecentEmotes(usedEmotes)
        }
    }

    private suspend fun sendCommand(message: CharSequence, networkLibrary: String?, gqlHeaders: Map<String, String>, helixHeaders: Map<String, String>, accountId: String?, channelId: String?, channelLogin: String?, useApiChatMessages: Boolean, enableIntegrity: Boolean) {
        val command = message.toString().substringBefore(" ")
        when {
            command.startsWith("/announce", true) -> {
                val splits = message.split(" ", limit = 2)
                val color = splits.getOrNull(0)?.lowercase()?.substringAfter("/announce", "")?.takeIf { it.isNotBlank() }
                val message = splits.getOrNull(1)?.takeIf { it.isNotBlank() }
                if (message != null) {
                    if (!gqlHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                        graphQLRepository.sendAnnouncement(networkLibrary, gqlHeaders, channelId, message, color).also { response ->
                            if (enableIntegrity) {
                                response.errors?.find { it.message == C.FAILED_INTEGRITY_CHECK }?.let {
                                    integrity.emit("refresh")
                                    return
                                }
                            }
                        }.takeIf { !it.errors.isNullOrEmpty() }?.toString()
                    } else {
                        if (!helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                            helixRepository.sendAnnouncement(networkLibrary, helixHeaders, channelId, accountId, message, color)
                        } else null
                    }?.let {
                        onMessage(ChatMessage(systemMsg = it))
                    }
                }
            }
            command.equals("/ban", true) -> {
                val splits = message.split(" ", limit = 3)
                val targetLogin = splits.getOrNull(1)?.removePrefix("@")?.takeIf { it.isNotBlank() }
                val reason = splits.getOrNull(2)?.takeIf { it.isNotBlank() }
                if (targetLogin != null) {
                    if (!gqlHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                        graphQLRepository.banUser(networkLibrary, gqlHeaders, channelId, targetLogin, reason = reason).also { response ->
                            if (enableIntegrity) {
                                response.errors?.find { it.message == C.FAILED_INTEGRITY_CHECK }?.let {
                                    integrity.emit("refresh")
                                    return
                                }
                            }
                        }.takeIf { !it.errors.isNullOrEmpty() }?.toString()
                    } else {
                        if (!helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                            val targetId = helixRepository.getUsers(
                                networkLibrary = networkLibrary,
                                headers = helixHeaders,
                                logins = listOf(targetLogin)
                            ).data.firstOrNull()?.id
                            helixRepository.banUser(networkLibrary, helixHeaders, channelId, accountId, targetId, reason = reason)
                        } else null
                    }?.let {
                        onMessage(ChatMessage(systemMsg = it))
                    }
                }
            }
            command.equals("/unban", true) -> {
                val splits = message.split(" ")
                val targetLogin = splits.getOrNull(1)?.removePrefix("@")?.takeIf { it.isNotBlank() }
                if (targetLogin != null) {
                    if (!gqlHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                        graphQLRepository.unbanUser(networkLibrary, gqlHeaders, channelId, targetLogin).also { response ->
                            if (enableIntegrity) {
                                response.errors?.find { it.message == C.FAILED_INTEGRITY_CHECK }?.let {
                                    integrity.emit("refresh")
                                    return
                                }
                            }
                        }.takeIf { !it.errors.isNullOrEmpty() }?.toString()
                    } else {
                        if (!helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                            val targetId = helixRepository.getUsers(
                                networkLibrary = networkLibrary,
                                headers = helixHeaders,
                                logins = listOf(targetLogin)
                            ).data.firstOrNull()?.id
                            helixRepository.unbanUser(networkLibrary, helixHeaders, channelId, accountId, targetId)
                        } else null
                    }?.let {
                        onMessage(ChatMessage(systemMsg = it))
                    }
                }
            }
            command.equals("/clear", true) -> {
                if (!helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                    helixRepository.deleteMessages(networkLibrary, helixHeaders, channelId, accountId)?.let {
                        onMessage(ChatMessage(systemMsg = it))
                    }
                } else {
                    if (!gqlHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                        sendMessage(message, networkLibrary, gqlHeaders, helixHeaders, accountId, channelId, useApiChatMessages, enableIntegrity)
                    }
                }
            }
            command.equals("/color", true) -> {
                val splits = message.split(" ")
                val color = splits.getOrNull(1)?.takeIf { it.isNotBlank() }
                if (color != null) {
                    if (!gqlHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                        graphQLRepository.updateChatColor(networkLibrary, gqlHeaders, color).also { response ->
                            if (enableIntegrity) {
                                response.errors?.find { it.message == C.FAILED_INTEGRITY_CHECK }?.let {
                                    integrity.emit("refresh")
                                    return
                                }
                            }
                        }.takeIf { !it.errors.isNullOrEmpty() }?.toString()
                    } else {
                        if (!helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                            helixRepository.updateChatColor(networkLibrary, helixHeaders, accountId, color)
                        } else null
                    }
                } else {
                    if (!helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                        helixRepository.getChatColor(networkLibrary, helixHeaders, accountId)
                    } else null
                }?.let {
                    onMessage(ChatMessage(systemMsg = it))
                }
            }
            command.equals("/commercial", true) -> {
                if (!helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                    val splits = message.split(" ")
                    val length = splits.getOrNull(1)?.takeIf { it.isNotBlank() }
                    if (length != null) {
                        helixRepository.startCommercial(networkLibrary, helixHeaders, channelId, length)?.let {
                            onMessage(ChatMessage(systemMsg = it))
                        }
                    }
                } else {
                    if (!gqlHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                        sendMessage(message, networkLibrary, gqlHeaders, helixHeaders, accountId, channelId, useApiChatMessages, enableIntegrity)
                    }
                }
            }
            command.equals("/delete", true) -> {
                if (!helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                    val splits = message.split(" ")
                    val messageId = splits.getOrNull(1)?.takeIf { it.isNotBlank() }
                    if (messageId != null) {
                        helixRepository.deleteMessages(networkLibrary, helixHeaders, channelId, accountId, messageId)?.let {
                            onMessage(ChatMessage(systemMsg = it))
                        }
                    }
                } else {
                    if (!gqlHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                        sendMessage(message, networkLibrary, gqlHeaders, helixHeaders, accountId, channelId, useApiChatMessages, enableIntegrity)
                    }
                }
            }
            command.equals("/disconnect", true) -> disconnect()
            command.equals("/emoteonly", true) -> {
                if (!gqlHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                    graphQLRepository.updateChatSettings(networkLibrary, gqlHeaders, channelId, emote = true).also { response ->
                        if (enableIntegrity) {
                            response.errors?.find { it.message == C.FAILED_INTEGRITY_CHECK }?.let {
                                integrity.emit("refresh")
                                return
                            }
                        }
                    }.takeIf { !it.errors.isNullOrEmpty() }?.toString()
                } else {
                    if (!helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                        helixRepository.updateChatSettings(networkLibrary, helixHeaders, channelId, accountId, emote = true)
                    } else null
                }?.let {
                    onMessage(ChatMessage(systemMsg = it))
                }
            }
            command.equals("/emoteonlyoff", true) -> {
                if (!gqlHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                    graphQLRepository.updateChatSettings(networkLibrary, gqlHeaders, channelId, emote = false).also { response ->
                        if (enableIntegrity) {
                            response.errors?.find { it.message == C.FAILED_INTEGRITY_CHECK }?.let {
                                integrity.emit("refresh")
                                return
                            }
                        }
                    }.takeIf { !it.errors.isNullOrEmpty() }?.toString()
                } else {
                    if (!helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                        helixRepository.updateChatSettings(networkLibrary, helixHeaders, channelId, accountId, emote = false)
                    } else null
                }?.let {
                    onMessage(ChatMessage(systemMsg = it))
                }
            }
            command.equals("/followers", true) -> {
                val splits = message.split(" ")
                val duration = splits.getOrNull(1)?.takeIf { it.isNotBlank() }?.toIntOrNull()
                if (!gqlHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                    graphQLRepository.setFollowersOnlyMode(networkLibrary, gqlHeaders, channelId, duration ?: 0).also { response ->
                        if (enableIntegrity) {
                            response.errors?.find { it.message == C.FAILED_INTEGRITY_CHECK }?.let {
                                integrity.emit("refresh")
                                return
                            }
                        }
                    }.takeIf { !it.errors.isNullOrEmpty() }?.toString()
                } else {
                    if (!helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                        helixRepository.updateChatSettings(networkLibrary, helixHeaders, channelId, accountId,
                            followers = true,
                            followersDuration = duration
                        )
                    } else null
                }?.let {
                    onMessage(ChatMessage(systemMsg = it))
                }
            }
            command.equals("/followersoff", true) -> {
                if (!gqlHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                    graphQLRepository.setFollowersOnlyMode(networkLibrary, gqlHeaders, channelId, -1).also { response ->
                        if (enableIntegrity) {
                            response.errors?.find { it.message == C.FAILED_INTEGRITY_CHECK }?.let {
                                integrity.emit("refresh")
                                return
                            }
                        }
                    }.takeIf { !it.errors.isNullOrEmpty() }?.toString()
                } else {
                    if (!helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                        helixRepository.updateChatSettings(networkLibrary, helixHeaders, channelId, accountId, followers = false)
                    } else null
                }?.let {
                    onMessage(ChatMessage(systemMsg = it))
                }
            }
            command.equals("/marker", true) -> {
                val splits = message.split(" ", limit = 2)
                val description = splits.getOrNull(1)?.takeIf { it.isNotBlank() }
                if (!gqlHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                    graphQLRepository.createStreamMarker(networkLibrary, gqlHeaders, channelLogin).also { response ->
                        if (enableIntegrity) {
                            response.errors?.find { it.message == C.FAILED_INTEGRITY_CHECK }?.let {
                                integrity.emit("refresh")
                                return
                            }
                        }
                    }.takeIf { !it.errors.isNullOrEmpty() }?.toString()
                } else {
                    if (!helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                        helixRepository.createStreamMarker(networkLibrary, helixHeaders, channelId, description)
                    } else null
                }?.let {
                    onMessage(ChatMessage(systemMsg = it))
                }
            }
            command.equals("/mod", true) -> {
                val splits = message.split(" ")
                val targetLogin = splits.getOrNull(1)?.removePrefix("@")?.takeIf { it.isNotBlank() }
                if (targetLogin != null) {
                    if (!gqlHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                        graphQLRepository.addModerator(networkLibrary, gqlHeaders, channelId, targetLogin).also { response ->
                            if (enableIntegrity) {
                                response.errors?.find { it.message == C.FAILED_INTEGRITY_CHECK }?.let {
                                    integrity.emit("refresh")
                                    return
                                }
                            }
                        }.takeIf { !it.errors.isNullOrEmpty() }?.toString()
                    } else {
                        if (!helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                            val targetId = helixRepository.getUsers(
                                networkLibrary = networkLibrary,
                                headers = helixHeaders,
                                logins = listOf(targetLogin)
                            ).data.firstOrNull()?.id
                            helixRepository.addModerator(networkLibrary, helixHeaders, channelId, targetId)
                        } else null
                    }?.let {
                        onMessage(ChatMessage(systemMsg = it))
                    }
                }
            }
            command.equals("/unmod", true) -> {
                val splits = message.split(" ")
                val targetLogin = splits.getOrNull(1)?.removePrefix("@")?.takeIf { it.isNotBlank() }
                if (targetLogin != null) {
                    if (!gqlHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                        graphQLRepository.removeModerator(networkLibrary, gqlHeaders, channelId, targetLogin).also { response ->
                            if (enableIntegrity) {
                                response.errors?.find { it.message == C.FAILED_INTEGRITY_CHECK }?.let {
                                    integrity.emit("refresh")
                                    return
                                }
                            }
                        }.takeIf { !it.errors.isNullOrEmpty() }?.toString()
                    } else {
                        if (!helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                            val targetId = helixRepository.getUsers(
                                networkLibrary = networkLibrary,
                                headers = helixHeaders,
                                logins = listOf(targetLogin)
                            ).data.firstOrNull()?.id
                            helixRepository.removeModerator(networkLibrary, helixHeaders, channelId, targetId)
                        } else null
                    }?.let {
                        onMessage(ChatMessage(systemMsg = it))
                    }
                }
            }
            command.equals("/mods", true) -> {
                graphQLRepository.getModerators(networkLibrary, gqlHeaders, channelLogin).also { response ->
                    if (enableIntegrity) {
                        response.errors?.find { it.message == C.FAILED_INTEGRITY_CHECK }?.let {
                            integrity.emit("refresh")
                            return
                        }
                    }
                }.let {
                    onMessage(ChatMessage(systemMsg = it.data?.user?.mods?.edges?.map { it.node.login }?.toString() ?: it.toString()))
                }
            }
            command.equals("/raid", true) -> {
                val splits = message.split(" ")
                val targetLogin = splits.getOrNull(1)?.removePrefix("@")?.takeIf { it.isNotBlank() }
                if (targetLogin != null) {
                    if (!gqlHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                        val targetId = try {
                            graphQLRepository.loadQueryUser(networkLibrary, gqlHeaders, login = targetLogin).also { response ->
                                if (enableIntegrity) {
                                    response.errors?.find { it.message == C.FAILED_INTEGRITY_CHECK }?.let {
                                        integrity.emit("refresh")
                                        return
                                    }
                                }
                            }.data!!.user?.id
                        } catch (e: Exception) {
                            if (!helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                                helixRepository.getUsers(
                                    networkLibrary = networkLibrary,
                                    headers = helixHeaders,
                                    logins = listOf(targetLogin)
                                ).data.firstOrNull()?.id
                            } else null
                        }
                        if (targetId != null) {
                            graphQLRepository.startRaid(networkLibrary, gqlHeaders, channelId, targetId).also { response ->
                                if (enableIntegrity) {
                                    response.errors?.find { it.message == C.FAILED_INTEGRITY_CHECK }?.let {
                                        integrity.emit("refresh")
                                        return
                                    }
                                }
                            }.takeIf { !it.errors.isNullOrEmpty() }?.toString()
                        } else null
                    } else {
                        if (!helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                            val targetId = helixRepository.getUsers(
                                networkLibrary = networkLibrary,
                                headers = helixHeaders,
                                logins = listOf(targetLogin)
                            ).data.firstOrNull()?.id
                            helixRepository.startRaid(networkLibrary, helixHeaders, channelId, targetId)
                        } else null
                    }?.let {
                        onMessage(ChatMessage(systemMsg = it))
                    }
                }
            }
            command.equals("/unraid", true) -> {
                if (!gqlHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                    graphQLRepository.cancelRaid(networkLibrary, gqlHeaders, channelId).also { response ->
                        if (enableIntegrity) {
                            response.errors?.find { it.message == C.FAILED_INTEGRITY_CHECK }?.let {
                                integrity.emit("refresh")
                                return
                            }
                        }
                    }.takeIf { !it.errors.isNullOrEmpty() }?.toString()
                } else {
                    if (!helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                        helixRepository.cancelRaid(networkLibrary, helixHeaders, channelId)
                    } else null
                }?.let {
                    onMessage(ChatMessage(systemMsg = it))
                }
            }
            command.equals("/slow", true) -> {
                val splits = message.split(" ")
                val duration = if (splits.size >= 2) splits[1].toIntOrNull() else null
                if (!gqlHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                    graphQLRepository.setSlowMode(networkLibrary, gqlHeaders, channelId, duration ?: 30).also { response ->
                        if (enableIntegrity) {
                            response.errors?.find { it.message == C.FAILED_INTEGRITY_CHECK }?.let {
                                integrity.emit("refresh")
                                return
                            }
                        }
                    }.takeIf { !it.errors.isNullOrEmpty() }?.toString()
                } else {
                    if (!helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                        helixRepository.updateChatSettings(networkLibrary, helixHeaders, channelId, accountId,
                            slow = true,
                            slowDuration = duration
                        )
                    } else null
                }?.let {
                    onMessage(ChatMessage(systemMsg = it))
                }
            }
            command.equals("/slowoff", true) -> {
                if (!gqlHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                    graphQLRepository.setSlowMode(networkLibrary, gqlHeaders, channelId, 0).also { response ->
                        if (enableIntegrity) {
                            response.errors?.find { it.message == C.FAILED_INTEGRITY_CHECK }?.let {
                                integrity.emit("refresh")
                                return
                            }
                        }
                    }.takeIf { !it.errors.isNullOrEmpty() }?.toString()
                } else {
                    if (!helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                        helixRepository.updateChatSettings(networkLibrary, helixHeaders, channelId, accountId, slow = false)
                    } else null
                }?.let {
                    onMessage(ChatMessage(systemMsg = it))
                }
            }
            command.equals("/subscribers", true) -> {
                if (!helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                    helixRepository.updateChatSettings(networkLibrary, helixHeaders, channelId, accountId, subs = true)?.let {
                        onMessage(ChatMessage(systemMsg = it))
                    }
                } else {
                    if (!gqlHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                        sendMessage(message, networkLibrary, gqlHeaders, helixHeaders, accountId, channelId, useApiChatMessages, enableIntegrity)
                    }
                }
            }
            command.equals("/subscribersoff", true) -> {
                if (!helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                    helixRepository.updateChatSettings(networkLibrary, helixHeaders, channelId, accountId, subs = false)?.let {
                        onMessage(ChatMessage(systemMsg = it))
                    }
                } else {
                    if (!gqlHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                        sendMessage(message, networkLibrary, gqlHeaders, helixHeaders, accountId, channelId, useApiChatMessages, enableIntegrity)
                    }
                }
            }
            command.equals("/timeout", true) -> {
                val splits = message.split(" ", limit = 4)
                val targetLogin = splits.getOrNull(1)?.removePrefix("@")?.takeIf { it.isNotBlank() }
                val duration = splits.getOrNull(2)?.takeIf { it.isNotBlank() }
                val reason = splits.getOrNull(3)?.takeIf { it.isNotBlank() }
                if (targetLogin != null) {
                    if (!gqlHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                        graphQLRepository.banUser(networkLibrary, gqlHeaders, channelId, targetLogin, duration ?: "10m", reason).also { response ->
                            if (enableIntegrity) {
                                response.errors?.find { it.message == C.FAILED_INTEGRITY_CHECK }?.let {
                                    integrity.emit("refresh")
                                    return
                                }
                            }
                        }.takeIf { !it.errors.isNullOrEmpty() }?.toString()
                    } else {
                        if (!helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                            val targetId = helixRepository.getUsers(
                                networkLibrary = networkLibrary,
                                headers = helixHeaders,
                                logins = listOf(targetLogin)
                            ).data.firstOrNull()?.id
                            val durationSeconds = duration?.lastOrNull()?.takeIf { it.isLetter() }?.let { char ->
                                duration.substringBefore(char).toIntOrNull()?.let { input ->
                                    when (char.lowercaseChar()) {
                                        's' -> input
                                        'm' -> input * 60
                                        'h' -> input * 3600
                                        'd' -> input * 86400
                                        else -> null
                                    }
                                }
                            }
                            helixRepository.banUser(networkLibrary, helixHeaders, channelId, accountId, targetId, durationSeconds ?: 600, reason)
                        } else null
                    }?.let {
                        onMessage(ChatMessage(systemMsg = it))
                    }
                }
            }
            command.equals("/untimeout", true) -> {
                val splits = message.split(" ")
                val targetLogin = splits.getOrNull(1)?.removePrefix("@")?.takeIf { it.isNotBlank() }
                if (targetLogin != null) {
                    if (!gqlHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                        graphQLRepository.unbanUser(networkLibrary, gqlHeaders, channelId, targetLogin).also { response ->
                            if (enableIntegrity) {
                                response.errors?.find { it.message == C.FAILED_INTEGRITY_CHECK }?.let {
                                    integrity.emit("refresh")
                                    return
                                }
                            }
                        }.takeIf { !it.errors.isNullOrEmpty() }?.toString()
                    } else {
                        if (!helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                            val targetId = helixRepository.getUsers(
                                networkLibrary = networkLibrary,
                                headers = helixHeaders,
                                logins = listOf(targetLogin)
                            ).data.firstOrNull()?.id
                            helixRepository.unbanUser(networkLibrary, helixHeaders, channelId, accountId, targetId)
                        } else null
                    }?.let {
                        onMessage(ChatMessage(systemMsg = it))
                    }
                }
            }
            command.equals("/uniquechat", true) -> {
                if (!helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                    helixRepository.updateChatSettings(networkLibrary, helixHeaders, channelId, accountId, unique = true)?.let {
                        onMessage(ChatMessage(systemMsg = it))
                    }
                } else {
                    if (!gqlHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                        sendMessage(message, networkLibrary, gqlHeaders, helixHeaders, accountId, channelId, useApiChatMessages, enableIntegrity)
                    }
                }
            }
            command.equals("/uniquechatoff", true) -> {
                if (!helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                    helixRepository.updateChatSettings(networkLibrary, helixHeaders, channelId, accountId, unique = false)?.let {
                        onMessage(ChatMessage(systemMsg = it))
                    }
                } else {
                    if (!gqlHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                        sendMessage(message, networkLibrary, gqlHeaders, helixHeaders, accountId, channelId, useApiChatMessages, enableIntegrity)
                    }
                }
            }
            command.equals("/vip", true) -> {
                val splits = message.split(" ")
                val targetLogin = splits.getOrNull(1)?.removePrefix("@")?.takeIf { it.isNotBlank() }
                if (targetLogin != null) {
                    if (!gqlHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                        graphQLRepository.addVip(networkLibrary, gqlHeaders, channelId, targetLogin).also { response ->
                            if (enableIntegrity) {
                                response.errors?.find { it.message == C.FAILED_INTEGRITY_CHECK }?.let {
                                    integrity.emit("refresh")
                                    return
                                }
                            }
                        }.takeIf { !it.errors.isNullOrEmpty() }?.toString()
                    } else {
                        if (!helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                            val targetId = helixRepository.getUsers(
                                networkLibrary = networkLibrary,
                                headers = helixHeaders,
                                logins = listOf(targetLogin)
                            ).data.firstOrNull()?.id
                            helixRepository.addVip(networkLibrary, helixHeaders, channelId, targetId)
                        } else null
                    }?.let {
                        onMessage(ChatMessage(systemMsg = it))
                    }
                }
            }
            command.equals("/unvip", true) -> {
                val splits = message.split(" ")
                val targetLogin = splits.getOrNull(1)?.removePrefix("@")?.takeIf { it.isNotBlank() }
                if (targetLogin != null) {
                    if (!gqlHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                        graphQLRepository.removeVip(networkLibrary, gqlHeaders, channelId, targetLogin).also { response ->
                            if (enableIntegrity) {
                                response.errors?.find { it.message == C.FAILED_INTEGRITY_CHECK }?.let {
                                    integrity.emit("refresh")
                                    return
                                }
                            }
                        }.takeIf { !it.errors.isNullOrEmpty() }?.toString()
                    } else {
                        if (!helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                            val targetId = helixRepository.getUsers(
                                networkLibrary = networkLibrary,
                                headers = helixHeaders,
                                logins = listOf(targetLogin)
                            ).data.firstOrNull()?.id
                            helixRepository.removeVip(networkLibrary, helixHeaders, channelId, targetId)
                        } else null
                    }?.let {
                        onMessage(ChatMessage(systemMsg = it))
                    }
                }
            }
            command.equals("/vips", true) -> {
                graphQLRepository.getVips(networkLibrary, gqlHeaders, channelLogin).also { response ->
                    if (enableIntegrity) {
                        response.errors?.find { it.message == C.FAILED_INTEGRITY_CHECK }?.let {
                            integrity.emit("refresh")
                            return
                        }
                    }
                }.let {
                    onMessage(ChatMessage(systemMsg = it.data?.user?.vips?.edges?.map { it.node.login }?.toString() ?: it.toString()))
                }
            }
            command.equals("/w", true) -> {
                if (!helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                    val splits = message.split(" ", limit = 3)
                    val targetLogin = splits.getOrNull(1)?.removePrefix("@")?.takeIf { it.isNotBlank() }
                    val message = splits.getOrNull(2)?.takeIf { it.isNotBlank() }
                    if (targetLogin != null && message != null) {
                        val targetId = helixRepository.getUsers(
                            networkLibrary = networkLibrary,
                            headers = helixHeaders,
                            logins = listOf(targetLogin)
                        ).data.firstOrNull()?.id
                        helixRepository.sendWhisper(networkLibrary, helixHeaders, accountId, targetId, message)?.let {
                            onMessage(ChatMessage(systemMsg = it))
                        }
                    }
                }
            }
            else -> sendMessage(message, networkLibrary, gqlHeaders, helixHeaders, accountId, channelId, useApiChatMessages, enableIntegrity)
        }
    }

    fun startReplayChat(videoId: String?, createdAt: String?, startTime: Int, chatUrl: String?, getCurrentPosition: () -> Long?, getCurrentSpeed: () -> Float?, channelId: String?, channelLogin: String?) {
        stopReplayChat()
        if (!chatUrl.isNullOrBlank()) {
            chatReplayManagerLocal = ChatReplayManagerLocal(
                createdAt = createdAt?.toLongOrNull() ?: createdAt?.let { Instant.parseOrNull(it)?.toEpochMilliseconds()?.takeIf { ms -> ms > 0 } },
                getCurrentPosition = getCurrentPosition,
                getCurrentSpeed = getCurrentSpeed,
                coroutineScope = viewModelScope,
                listener = ChatReplayListener(),
            )
            readChatFile(chatUrl, channelId, channelLogin)
        } else {
            if (!videoId.isNullOrBlank()) {
                chatReplayManager = ChatReplayManager(
                    networkLibrary = applicationContext.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                    gqlHeaders = TwitchApiHelper.getGQLHeaders(applicationContext, true),
                    graphQLRepository = graphQLRepository,
                    json = json,
                    enableIntegrity = applicationContext.prefs().getBoolean(C.ENABLE_INTEGRITY, false),
                    videoId = videoId,
                    createdAt = createdAt?.let { Instant.parseOrNull(it)?.toEpochMilliseconds()?.takeIf { ms -> ms > 0 } },
                    startTime = startTime.times(1000L),
                    getCurrentPosition = getCurrentPosition,
                    getCurrentSpeed = getCurrentSpeed,
                    coroutineScope = viewModelScope,
                    listener = ChatReplayListener(),
                )
            }
        }
    }

    fun startReplayChatLoad() {
        chatReplayManager?.start() ?: chatReplayManagerLocal?.startLoad()
    }

    fun stopReplayChat() {
        chatReplayManager?.stop() ?: chatReplayManagerLocal?.stop()
    }

    fun updatePosition(position: Long) {
        chatReplayManager?.updatePosition(position) ?: chatReplayManagerLocal?.updatePosition(position)
    }

    fun updateSpeed(speed: Float) {
        chatReplayManager?.updateSpeed(speed) ?: chatReplayManagerLocal?.updateSpeed(speed)
    }

    private inner class ChatReplayListener : ChatReplayManager.Listener {
        override suspend fun onChatMessage(message: ChatMessage) {
            onMessage(message)
        }

        override suspend fun clearMessages() = messageMutex.withLock {
            synchronized(chatMessages) {
                val size = chatMessages.size
                chatMessages.clear()
                size
            }.let {
                removeMessages.emit(it)
            }
        }

        override suspend fun getIntegrityToken() {
            integrity.emit("refresh")
        }
    }

    private fun readChatFile(url: String, channelId: String?, channelLogin: String?) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val nameDisplay = applicationContext.prefs().getString(C.UI_NAME_DISPLAY, "0")
                val liveMessages = mutableListOf<ChatMessage>()
                val messages = mutableListOf<VideoChatMessage>()
                var startTimeMs = 0L
                val twitchEmotes = mutableListOf<TwitchEmote>()
                val twitchBadges = mutableListOf<TwitchBadge>()
                val cheerEmotesList = mutableListOf<CheerEmote>()
                val emotes = mutableListOf<Emote>()
                if (url.toUri().scheme == ContentResolver.SCHEME_CONTENT) {
                    applicationContext.contentResolver.openInputStream(url.toUri())?.bufferedReader()
                } else {
                    FileInputStream(File(url)).bufferedReader()
                }?.use { fileReader ->
                    JsonReader(fileReader).use { reader ->
                        reader.isLenient = true
                        var position = 0L
                        var token: JsonToken
                        do {
                            token = reader.peek()
                            when (token) {
                                JsonToken.END_DOCUMENT -> {}
                                JsonToken.BEGIN_OBJECT -> {
                                    reader.beginObject().also { position += 1 }
                                    while (reader.hasNext()) {
                                        when (reader.peek()) {
                                            JsonToken.NAME -> {
                                                when (reader.nextName().also { position += it.length + 3 }) {
                                                    "liveStartTime" -> {
                                                        val time = reader.nextString().also { position += it.length + 2 }
                                                        Instant.parseOrNull(time)?.toEpochMilliseconds()?.takeIf { ms -> ms > 0 }?.let { startTimeMs = it }
                                                    }
                                                    "liveComments" -> {
                                                        reader.beginArray().also { position += 1 }
                                                        while (reader.hasNext()) {
                                                            val message = reader.nextString().also { position += it.length + 2 + it.count { c -> c == '"' || c == '\\' } }
                                                            val ircMessage = ChatUtils.parseIRCMessage(message)
                                                            when (ircMessage.command) {
                                                                "PRIVMSG", "USERNOTICE" -> {
                                                                    val chatMessage = ChatUtils.parseChatMessage(ircMessage)
                                                                    if (chatMessage.reply?.message != null) {
                                                                        liveMessages.add(ChatMessage(
                                                                            type = ChatMessage.REPLY_MESSAGE,
                                                                            reply = chatMessage.reply,
                                                                            replyParent = chatMessage,
                                                                        ))
                                                                    }
                                                                    liveMessages.add(chatMessage)
                                                                }
                                                                "CLEARMSG" -> {
                                                                    val chatMessage = ChatUtils.parseClearMessage(ircMessage)
                                                                    val deletedMessage = chatMessage.targetMsgId?.let { targetId ->
                                                                        liveMessages.find { it.id == targetId }
                                                                    }
                                                                    liveMessages.add(getClearMessage(chatMessage, deletedMessage, nameDisplay))
                                                                }
                                                                "CLEARCHAT" -> liveMessages.add(ChatUtils.parseClearChat(applicationContext, ircMessage))
                                                                "NOTICE" -> liveMessages.add(ChatUtils.parseNotice(ircMessage))
                                                            }
                                                            if (reader.peek() != JsonToken.END_ARRAY) {
                                                                position += 1
                                                            }
                                                        }
                                                        reader.endArray().also { position += 1 }
                                                    }
                                                    "comments" -> {
                                                        reader.beginArray().also { position += 1 }
                                                        while (reader.hasNext()) {
                                                            reader.beginObject().also { position += 1 }
                                                            val message = StringBuilder()
                                                            var id: String? = null
                                                            var offsetSeconds: Int? = null
                                                            var createdAt: String? = null
                                                            var userId: String? = null
                                                            var userLogin: String? = null
                                                            var userName: String? = null
                                                            var color: String? = null
                                                            val emotesList = mutableListOf<TwitchEmote>()
                                                            val badgesList = mutableListOf<Badge>()
                                                            while (reader.hasNext()) {
                                                                when (reader.nextName().also { position += it.length + 3 }) {
                                                                    "id" -> id = reader.nextString().also { position += it.length + 2 }
                                                                    "commenter" -> {
                                                                        reader.beginObject().also { position += 1 }
                                                                        while (reader.hasNext()) {
                                                                            when (reader.nextName().also { position += it.length + 3 }) {
                                                                                "id" -> userId = reader.nextString().also { position += it.length + 2 }
                                                                                "login" -> userLogin = reader.nextString().also { position += it.length + 2 }
                                                                                "displayName" -> userName = reader.nextString().also { position += it.length + 2 }
                                                                                else -> position += skipJsonValue(reader)
                                                                            }
                                                                            if (reader.peek() != JsonToken.END_OBJECT) {
                                                                                position += 1
                                                                            }
                                                                        }
                                                                        reader.endObject().also { position += 1 }
                                                                    }
                                                                    "contentOffsetSeconds" -> offsetSeconds = reader.nextInt().also { position += it.toString().length }
                                                                    "createdAt" -> createdAt = reader.nextString().also { position += it.length + 2 }
                                                                    "message" -> {
                                                                        reader.beginObject().also { position += 1 }
                                                                        while (reader.hasNext()) {
                                                                            when (reader.nextName().also { position += it.length + 3 }) {
                                                                                "fragments" -> {
                                                                                    reader.beginArray().also { position += 1 }
                                                                                    while (reader.hasNext()) {
                                                                                        reader.beginObject().also { position += 1 }
                                                                                        var emoteId: String? = null
                                                                                        var fragmentText: String? = null
                                                                                        while (reader.hasNext()) {
                                                                                            when (reader.nextName().also { position += it.length + 3 }) {
                                                                                                "emote" -> {
                                                                                                    when (reader.peek()) {
                                                                                                        JsonToken.BEGIN_OBJECT -> {
                                                                                                            reader.beginObject().also { position += 1 }
                                                                                                            while (reader.hasNext()) {
                                                                                                                when (reader.nextName().also { position += it.length + 3 }) {
                                                                                                                    "emoteID" -> emoteId = reader.nextString().also { position += it.length + 2 }
                                                                                                                    else -> position += skipJsonValue(reader)
                                                                                                                }
                                                                                                                if (reader.peek() != JsonToken.END_OBJECT) {
                                                                                                                    position += 1
                                                                                                                }
                                                                                                            }
                                                                                                            reader.endObject().also { position += 1 }
                                                                                                        }
                                                                                                        else -> position += skipJsonValue(reader)
                                                                                                    }
                                                                                                }
                                                                                                "text" -> fragmentText = reader.nextString().also { position += it.length + 2 + it.count { c -> c == '"' || c == '\\' } }
                                                                                                else -> position += skipJsonValue(reader)
                                                                                            }
                                                                                            if (reader.peek() != JsonToken.END_OBJECT) {
                                                                                                position += 1
                                                                                            }
                                                                                        }
                                                                                        if (fragmentText != null && !emoteId.isNullOrBlank()) {
                                                                                            emotesList.add(TwitchEmote(
                                                                                                id = emoteId,
                                                                                                begin = message.codePointCount(0, message.length),
                                                                                                end = message.codePointCount(0, message.length) + fragmentText.lastIndex
                                                                                            ))
                                                                                        }
                                                                                        message.append(fragmentText)
                                                                                        reader.endObject().also { position += 1 }
                                                                                        if (reader.peek() != JsonToken.END_ARRAY) {
                                                                                            position += 1
                                                                                        }
                                                                                    }
                                                                                    reader.endArray().also { position += 1 }
                                                                                }
                                                                                "userBadges" -> {
                                                                                    reader.beginArray().also { position += 1 }
                                                                                    while (reader.hasNext()) {
                                                                                        reader.beginObject().also { position += 1 }
                                                                                        var set: String? = null
                                                                                        var version: String? = null
                                                                                        while (reader.hasNext()) {
                                                                                            when (reader.nextName().also { position += it.length + 3 }) {
                                                                                                "setID" -> set = reader.nextString().also { position += it.length + 2 }
                                                                                                "version" -> version = reader.nextString().also { position += it.length + 2 }
                                                                                                else -> position += skipJsonValue(reader)
                                                                                            }
                                                                                            if (reader.peek() != JsonToken.END_OBJECT) {
                                                                                                position += 1
                                                                                            }
                                                                                        }
                                                                                        if (!set.isNullOrBlank() && !version.isNullOrBlank()) {
                                                                                            badgesList.add(Badge(set, version))
                                                                                        }
                                                                                        reader.endObject().also { position += 1 }
                                                                                        if (reader.peek() != JsonToken.END_ARRAY) {
                                                                                            position += 1
                                                                                        }
                                                                                    }
                                                                                    reader.endArray().also { position += 1 }
                                                                                }
                                                                                "userColor" -> {
                                                                                    when (reader.peek()) {
                                                                                        JsonToken.STRING -> color = reader.nextString().also { position += it.length + 2 }
                                                                                        else -> position += skipJsonValue(reader)
                                                                                    }
                                                                                }
                                                                                else -> position += skipJsonValue(reader)
                                                                            }
                                                                            if (reader.peek() != JsonToken.END_OBJECT) {
                                                                                position += 1
                                                                            }
                                                                        }
                                                                        reader.endObject().also { position += 1 }
                                                                    }
                                                                    else -> position += skipJsonValue(reader)
                                                                }
                                                                if (reader.peek() != JsonToken.END_OBJECT) {
                                                                    position += 1
                                                                }
                                                            }
                                                            messages.add(VideoChatMessage(
                                                                id = id,
                                                                offsetSeconds = offsetSeconds,
                                                                createdAt = createdAt,
                                                                userId = userId,
                                                                userLogin = userLogin,
                                                                userName = userName,
                                                                message = message.toString(),
                                                                color = color,
                                                                emotes = emotesList,
                                                                badges = badgesList,
                                                                fullMsg = null
                                                            ))
                                                            reader.endObject().also { position += 1 }
                                                            if (reader.peek() != JsonToken.END_ARRAY) {
                                                                position += 1
                                                            }
                                                        }
                                                        reader.endArray().also { position += 1 }
                                                    }
                                                    "twitchEmotes" -> {
                                                        reader.beginArray().also { position += 1 }
                                                        while (reader.hasNext()) {
                                                            reader.beginObject().also { position += 1 }
                                                            var id: String? = null
                                                            var data: Pair<Long, Int>? = null
                                                            while (reader.hasNext()) {
                                                                when (reader.nextName().also { position += it.length + 3 }) {
                                                                    "data" -> {
                                                                        position += 1
                                                                        val length = reader.nextString().length
                                                                        data = Pair(position, length)
                                                                        position += length + 1
                                                                    }
                                                                    "id" -> id = reader.nextString().also { position += it.length + 2 }
                                                                    else -> position += skipJsonValue(reader)
                                                                }
                                                                if (reader.peek() != JsonToken.END_OBJECT) {
                                                                    position += 1
                                                                }
                                                            }
                                                            if (!id.isNullOrBlank() && data != null) {
                                                                twitchEmotes.add(TwitchEmote(
                                                                    id = id,
                                                                    localData = data
                                                                ))
                                                            }
                                                            reader.endObject().also { position += 1 }
                                                            if (reader.peek() != JsonToken.END_ARRAY) {
                                                                position += 1
                                                            }
                                                        }
                                                        reader.endArray().also { position += 1 }
                                                    }
                                                    "twitchBadges" -> {
                                                        reader.beginArray().also { position += 1 }
                                                        while (reader.hasNext()) {
                                                            reader.beginObject().also { position += 1 }
                                                            var setId: String? = null
                                                            var version: String? = null
                                                            var data: Pair<Long, Int>? = null
                                                            while (reader.hasNext()) {
                                                                when (reader.nextName().also { position += it.length + 3 }) {
                                                                    "data" -> {
                                                                        position += 1
                                                                        val length = reader.nextString().length
                                                                        data = Pair(position, length)
                                                                        position += length + 1
                                                                    }
                                                                    "setId" -> setId = reader.nextString().also { position += it.length + 2 }
                                                                    "version" -> version = reader.nextString().also { position += it.length + 2 }
                                                                    else -> position += skipJsonValue(reader)
                                                                }
                                                                if (reader.peek() != JsonToken.END_OBJECT) {
                                                                    position += 1
                                                                }
                                                            }
                                                            if (!setId.isNullOrBlank() && !version.isNullOrBlank() && data != null) {
                                                                twitchBadges.add(TwitchBadge(
                                                                    setId = setId,
                                                                    version = version,
                                                                    localData = data
                                                                ))
                                                            }
                                                            reader.endObject().also { position += 1 }
                                                            if (reader.peek() != JsonToken.END_ARRAY) {
                                                                position += 1
                                                            }
                                                        }
                                                        reader.endArray().also { position += 1 }
                                                    }
                                                    "cheerEmotes" -> {
                                                        reader.beginArray().also { position += 1 }
                                                        while (reader.hasNext()) {
                                                            reader.beginObject().also { position += 1 }
                                                            var name: String? = null
                                                            var data: Pair<Long, Int>? = null
                                                            var minBits: Int? = null
                                                            var color: String? = null
                                                            while (reader.hasNext()) {
                                                                when (reader.nextName().also { position += it.length + 3 }) {
                                                                    "data" -> {
                                                                        position += 1
                                                                        val length = reader.nextString().length
                                                                        data = Pair(position, length)
                                                                        position += length + 1
                                                                    }
                                                                    "name" -> name = reader.nextString().also { position += it.length + 2 }
                                                                    "minBits" -> minBits = reader.nextInt().also { position += it.toString().length }
                                                                    "color" -> {
                                                                        when (reader.peek()) {
                                                                            JsonToken.STRING -> color = reader.nextString().also { position += it.length + 2 }
                                                                            else -> position += skipJsonValue(reader)
                                                                        }
                                                                    }
                                                                    else -> position += skipJsonValue(reader)
                                                                }
                                                                if (reader.peek() != JsonToken.END_OBJECT) {
                                                                    position += 1
                                                                }
                                                            }
                                                            if (!name.isNullOrBlank() && minBits != null && data != null) {
                                                                cheerEmotesList.add(CheerEmote(
                                                                    name = name,
                                                                    localData = data,
                                                                    minBits = minBits,
                                                                    color = color
                                                                ))
                                                            }
                                                            reader.endObject().also { position += 1 }
                                                            if (reader.peek() != JsonToken.END_ARRAY) {
                                                                position += 1
                                                            }
                                                        }
                                                        reader.endArray().also { position += 1 }
                                                    }
                                                    "emotes" -> {
                                                        reader.beginArray().also { position += 1 }
                                                        while (reader.hasNext()) {
                                                            reader.beginObject().also { position += 1 }
                                                            var data: Pair<Long, Int>? = null
                                                            var name: String? = null
                                                            var isOverlayEmote = false
                                                            while (reader.hasNext()) {
                                                                when (reader.nextName().also { position += it.length + 3 }) {
                                                                    "data" -> {
                                                                        position += 1
                                                                        val length = reader.nextString().length
                                                                        data = Pair(position, length)
                                                                        position += length + 1
                                                                    }
                                                                    "name" -> name = reader.nextString().also { position += it.length + 2 }
                                                                    "isZeroWidth" -> isOverlayEmote = reader.nextBoolean().also { position += it.toString().length }
                                                                    else -> position += skipJsonValue(reader)
                                                                }
                                                                if (reader.peek() != JsonToken.END_OBJECT) {
                                                                    position += 1
                                                                }
                                                            }
                                                            if (!name.isNullOrBlank() && data != null) {
                                                                emotes.add(Emote(
                                                                    name = name,
                                                                    localData = data,
                                                                    isOverlayEmote = isOverlayEmote
                                                                ))
                                                            }
                                                            reader.endObject().also { position += 1 }
                                                            if (reader.peek() != JsonToken.END_ARRAY) {
                                                                position += 1
                                                            }
                                                        }
                                                        reader.endArray().also { position += 1 }
                                                    }
                                                    "startTime" -> { startTimeMs = reader.nextInt().also { position += it.toString().length }.times(1000L) }
                                                    else -> position += skipJsonValue(reader)
                                                }
                                            }
                                            else -> position += skipJsonValue(reader)
                                        }
                                        if (reader.peek() != JsonToken.END_OBJECT) {
                                            position += 1
                                        }
                                    }
                                    reader.endObject().also { position += 1 }
                                }
                                else -> position += skipJsonValue(reader)
                            }
                        } while (token != JsonToken.END_DOCUMENT)
                    }
                }
                synchronized(localTwitchEmotes) {
                    localTwitchEmotes.clear()
                    localTwitchEmotes.addAll(twitchEmotes)
                }
                synchronized(channelBadges) {
                    channelBadges.clear()
                    channelBadges.addAll(twitchBadges)
                }
                synchronized(cheerEmotes) {
                    cheerEmotes.clear()
                    cheerEmotes.addAll(cheerEmotesList)
                }
                synchronized(thirdPartyEmotes) {
                    thirdPartyEmotes.clear()
                    thirdPartyEmotes.addAll(emotes)
                }
                if (emotes.isEmpty()) {
                    viewModelScope.launch {
                        loadEmotes(channelId, channelLogin)
                    }
                }
                if (liveMessages.isNotEmpty() || messages.isNotEmpty()) {
                    viewModelScope.launch {
                        chatReplayManagerLocal?.setMessages(liveMessages, messages, startTimeMs)
                    }
                }
            } catch (e: Exception) {

            }
        }
    }

    private fun skipJsonValue(reader: JsonReader): Int {
        var length = 0
        when (reader.peek()) {
            JsonToken.BEGIN_ARRAY -> {
                reader.beginArray().also { length += 1 }
                while (reader.hasNext()) {
                    when (reader.peek()) {
                        JsonToken.NAME -> length += reader.nextName().length + 3
                        else -> {
                            length += skipJsonValue(reader)
                            if (reader.peek() != JsonToken.END_ARRAY) {
                                length += 1
                            }
                        }
                    }
                }
                reader.endArray().also { length += 1 }
            }
            JsonToken.END_ARRAY -> length += 1
            JsonToken.BEGIN_OBJECT -> {
                reader.beginObject().also { length += 1 }
                while (reader.hasNext()) {
                    when (reader.peek()) {
                        JsonToken.NAME -> length += reader.nextName().length + 3
                        else -> {
                            length += skipJsonValue(reader)
                            if (reader.peek() != JsonToken.END_OBJECT) {
                                length += 1
                            }
                        }
                    }
                }
                reader.endObject().also { length += 1 }
            }
            JsonToken.END_OBJECT -> length += 1
            JsonToken.STRING -> reader.nextString().let { length += it.length + 2 + it.count { c -> c == '"' || c == '\\' } }
            JsonToken.NUMBER -> length += reader.nextString().length
            JsonToken.BOOLEAN -> length += reader.nextBoolean().toString().length
            else -> reader.skipValue()
        }
        return length
    }

    companion object {
        private val moderatedChannelsMutex = Mutex()
        private var moderatedChannelsCache: Pair<String, Pair<Long, Set<String>>>? = null

        private var savedEmoteSets: List<String>? = null
        private var savedUserEmotes: List<TwitchEmote>? = null
        private var savedGlobalBadges: List<TwitchBadge>? = null
        private var savedGlobalSTVEmotes: List<Emote>? = null
        private var savedGlobalBTTVEmotes: List<Emote>? = null
        private var savedGlobalFFZEmotes: List<Emote>? = null

        val ChatViewModelFactory = viewModelFactory {
            initializer {
                val application = (this[APPLICATION_KEY] as XtraApp)
                val xtraModule = application.xtraModule
                ChatViewModel(application.applicationContext, xtraModule.graphQLRepository, xtraModule.helixRepository, xtraModule.playerRepository, xtraModule.json, xtraModule.moderationEventSubManager, xtraModule.chatReadWebSocketManager)
            }
        }
    }
}