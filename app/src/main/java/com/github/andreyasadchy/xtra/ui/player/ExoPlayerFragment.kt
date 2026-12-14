package com.github.andreyasadchy.xtra.ui.player

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.app.AlertDialog
import android.content.ServiceConnection
import android.graphics.Color
import android.os.Build
import android.os.IBinder
import android.text.format.DateUtils
import android.util.Base64
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.view.isVisible
import androidx.core.widget.NestedScrollView
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.hls.HlsManifest
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.model.VideoQuality
import com.github.andreyasadchy.xtra.player.lowlatency.TwitchVodUnmuteDataSource
import com.github.andreyasadchy.xtra.ui.game.GameMediaFragmentDirections
import com.github.andreyasadchy.xtra.ui.game.GamePagerFragmentDirections
import com.github.andreyasadchy.xtra.ui.main.MainActivity
import com.github.andreyasadchy.xtra.ui.player.cast.DlnaRendererRepository
import com.github.andreyasadchy.xtra.ui.player.cast.DlnaCastingPlaybackStatus
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.getAlertDialogBuilder
import com.github.andreyasadchy.xtra.util.prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException

@OptIn(UnstableApi::class)
class ExoPlayerFragment : PlayerFragment() {

    override var playbackService: ExoPlayerService? = null
    override fun supportsCasting(): Boolean = true

    private var serviceConnection: ServiceConnection? = null
    private var playerListener: Player.Listener? = null
    private var castingStatusJob: Job? = null
    private var latestCastingStatus: DlnaCastingPlaybackStatus? = null
    private val updateProgressAction = Runnable { if (view != null) updateProgress() }

    override fun onStart() {
        super.onStart()
        castingStatusJob?.cancel()
        castingStatusJob = viewLifecycleOwner.lifecycleScope.launch {
            while (isActive) {
                val service = playbackService
                if (service?.isCasting() == true) {
                    val status = try {
                        service.getCastingPlaybackStatus()
                    } catch (_: Exception) {
                        null
                    }
                    if (status != null && view != null) {
                        latestCastingStatus = status
                        updateCastingPlaybackUi(status)
                    }
                } else {
                    latestCastingStatus = null
                }
                delay(CAST_STATUS_POLL_INTERVAL_MS)
            }
        }
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackService?.isCasting() == true) {
                    latestCastingStatus?.let(::updateCastingPlaybackUi)
                    binding.bufferingIndicator.isVisible = false
                    return
                }
                binding.bufferingIndicator.isVisible = playbackState == Player.STATE_BUFFERING
                val showPlayButton = Util.shouldShowPlayButton(playbackService?.player)
                if (showPlayButton) {
                    binding.playerControls.playPause.setImageResource(R.drawable.baseline_play_arrow_black_48)
                    binding.playerControls.playPause.visibility = View.VISIBLE
                } else {
                    binding.playerControls.playPause.setImageResource(R.drawable.baseline_pause_black_48)
                    if (playbackService?.type == BasePlaybackService.STREAM && !requireContext().prefs().getBoolean(C.PLAYER_PAUSE, false)) {
                        binding.playerControls.playPause.visibility = View.GONE
                    }
                }
                setPipActions(!showPlayButton)
                updateProgress()
                controllerAutoHide = !showPlayButton
                if (useController) {
                    showController(show = playbackService?.type != BasePlaybackService.STREAM && playbackState == Player.STATE_ENDED)
                }
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (playbackService?.isCasting() == true) {
                    latestCastingStatus?.let(::updateCastingPlaybackUi)
                    binding.bufferingIndicator.isVisible = false
                    return
                }
                binding.bufferingIndicator.isVisible = playbackService?.player?.playbackState == Player.STATE_BUFFERING
                val showPlayButton = Util.shouldShowPlayButton(playbackService?.player)
                if (showPlayButton) {
                    binding.playerControls.playPause.setImageResource(R.drawable.baseline_play_arrow_black_48)
                    binding.playerControls.playPause.visibility = View.VISIBLE
                } else {
                    binding.playerControls.playPause.setImageResource(R.drawable.baseline_pause_black_48)
                    if (playbackService?.type == BasePlaybackService.STREAM && !requireContext().prefs().getBoolean(C.PLAYER_PAUSE, false)) {
                        binding.playerControls.playPause.visibility = View.GONE
                    }
                }
                setPipActions(!showPlayButton)
                updateProgress()
                controllerAutoHide = !showPlayButton
                if (useController) {
                    showController(show = playbackService?.type != BasePlaybackService.STREAM && playbackService?.player?.playbackState == Player.STATE_ENDED)
                }
            }

            override fun onAvailableCommandsChanged(availableCommands: Player.Commands) {
                if (playbackService?.isCasting() == true) {
                    latestCastingStatus?.let(::updateCastingPlaybackUi)
                    return
                }
                if (Util.shouldShowPlayButton(playbackService?.player)) {
                    binding.playerControls.playPause.setImageResource(R.drawable.baseline_play_arrow_black_48)
                    binding.playerControls.playPause.visibility = View.VISIBLE
                } else {
                    binding.playerControls.playPause.setImageResource(R.drawable.baseline_pause_black_48)
                    if (playbackService?.type == BasePlaybackService.STREAM && !requireContext().prefs().getBoolean(C.PLAYER_PAUSE, false)) {
                        binding.playerControls.playPause.visibility = View.GONE
                    }
                }
                val duration = playbackService?.player?.duration.takeIf { it != androidx.media3.common.C.TIME_UNSET } ?: 0
                binding.playerControls.progressBar.setDuration(duration)
                binding.playerControls.duration.text = DateUtils.formatElapsedTime(duration / 1000)
                updateProgress()
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize != VideoSize.UNKNOWN && playbackService?.player?.let { it.playbackState != Player.STATE_IDLE } == true) {
                    val aspectRatio = (videoSize.width * videoSize.pixelWidthHeightRatio) / videoSize.height
                    binding.aspectRatioFrameLayout.setAspectRatio(aspectRatio)
                }
            }

            override fun onCues(cueGroup: CueGroup) {
                binding.subtitleView.setCues(cueGroup.cues)
            }

            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                if (playbackService?.isCasting() == true) return
                val duration = playbackService?.player?.duration.takeIf { it != androidx.media3.common.C.TIME_UNSET } ?: 0
                binding.playerControls.progressBar.setDuration(duration)
                binding.playerControls.duration.text = DateUtils.formatElapsedTime(duration / 1000)
                updateProgress()
                if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                    if (chatFragment?.context != null) { // TODO
                        chatFragment?.updatePosition(newPosition.positionMs)
                    }
                }
            }

            override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
                if (chatFragment?.context != null) { // TODO
                    chatFragment?.updateSpeed(playbackParameters.speed)
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                updateProgress()
                if (!requireContext().prefs().getBoolean(C.PLAYER_KEEP_SCREEN_ON_WHEN_PAUSED, false) && canEnterPictureInPicture()) {
                    requireView().keepScreenOn = isPlaying
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                setSubtitlesButton()
                if (!tracks.isEmpty) {
                    chatFragment?.startReplayChatLoad()
                }
            }

            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                if (playbackService?.isCasting() == true) return
                val duration = playbackService?.player?.duration.takeIf { it != androidx.media3.common.C.TIME_UNSET } ?: 0
                binding.playerControls.progressBar.setDuration(duration)
                binding.playerControls.duration.text = DateUtils.formatElapsedTime(duration / 1000)
                updateProgress()
            }

            override fun onTrackSelectionParametersChanged(parameters: TrackSelectionParameters) {
                if (parameters.disabledTrackTypes.contains(androidx.media3.common.C.TRACK_TYPE_VIDEO)) {
                    binding.playerSurface.visibility = View.GONE
                } else {
                    binding.playerSurface.visibility = View.VISIBLE
                }
            }
        }
        val serviceListener = object : ExoPlayerService.Listener {
            override fun started() {
                if (view != null) {
                    if (!started) {
                        if (isInitialized || !enableNetworkCheck) {
                            started = true
                            start()
                        }
                    } else {
                        chatFragment?.startReplayChatLoad()
                        if (playbackService?.restoreQuality == true) {
                            playbackService?.restoreQuality = false
                            changeQuality(playbackService?.previousQuality)
                        }
                    }
                }
            }

            override fun loaded() {
                if (view != null) {
                    with(binding.playerControls) {
                        quality.isEnabled = true
                        quality.setColorFilter(Color.WHITE)
                        download.isEnabled = true
                        download.setColorFilter(Color.WHITE)
                        audioOnly.isEnabled = true
                        audioOnly.setColorFilter(Color.WHITE)
                        setQualityText()
                    }
                }
            }

            override fun changePlayerMode() {
                if (view != null) {
                    this@ExoPlayerFragment.changePlayerMode()
                }
            }

            override fun toast(resId: Int, duration: Int) {
                if (view != null) {
                    Toast.makeText(requireContext(), resId, duration).show()
                }
            }

            override fun toast(text: CharSequence, duration: Int) {
                if (view != null) {
                    Toast.makeText(requireContext(), text, duration).show()
                }
            }

            override fun updateVideoInfo() {
                if (view != null) {
                    with(binding.playerControls) {
                        val titleText = playbackService?.title
                        if (!titleText.isNullOrBlank() && requireContext().prefs().getBoolean(C.PLAYER_TITLE, true)) {
                            title.visibility = View.VISIBLE
                            title.text = titleText
                        }
                        val gameName = playbackService?.gameName
                        if (!gameName.isNullOrBlank() && requireContext().prefs().getBoolean(C.PLAYER_CATEGORY, true)) {
                            category.visibility = View.VISIBLE
                            category.text = gameName
                            category.setOnClickListener {
                                findNavController().navigate(
                                    if (requireContext().prefs().getBoolean(C.UI_GAME_PAGER, true)) {
                                        GamePagerFragmentDirections.actionGlobalGamePagerFragment(
                                            gameId = playbackService?.gameId,
                                            gameSlug = playbackService?.gameSlug,
                                            gameName = gameName
                                        )
                                    } else {
                                        GameMediaFragmentDirections.actionGlobalGameMediaFragment(
                                            gameId = playbackService?.gameId,
                                            gameSlug = playbackService?.gameSlug,
                                            gameName = gameName
                                        )
                                    }
                                )
                                minimize()
                            }
                        }
                    }
                }
            }

            override fun setPlayerSurface(secondaryPlayer: Boolean) {
                if (secondaryPlayer) {
                    binding.playerSurface.visibility = View.VISIBLE
                    playbackService?.player?.setVideoSurfaceView(null)
                    playbackService?.secondaryPlayer?.setVideoSurfaceView(binding.playerSurface)
                    playerListener?.let {
                        playbackService?.player?.removeListener(it)
                        playbackService?.secondaryPlayer?.addListener(it)
                    }
                } else {
                    playbackService?.secondaryPlayer?.setVideoSurfaceView(null)
                    playbackService?.player?.setVideoSurfaceView(binding.playerSurface)
                    playerListener?.let {
                        playbackService?.secondaryPlayer?.removeListener(it)
                        playbackService?.player?.addListener(it)
                    }
                }
                if (!requireContext().prefs().getBoolean(C.PLAYER_KEEP_SCREEN_ON_WHEN_PAUSED, false) && canEnterPictureInPicture()) {
                    requireView().keepScreenOn = playbackService?.player?.isPlaying == true
                }
            }
        }
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                if (view != null) {
                    val binder = service as ExoPlayerService.ServiceBinder
                    playbackService = binder.getService()
                    playbackService?.serviceListener = serviceListener
                    (playbackService?.secondaryPlayer ?: playbackService?.player)?.setVideoSurfaceView(binding.playerSurface)
                    (playbackService?.secondaryPlayer ?: playbackService?.player)?.addListener(listener)
                    playerListener = listener
                    val endTime = playbackService?.setSleepTimer(-1)
                    if (endTime != null && endTime > 0L) {
                        val duration = endTime - System.currentTimeMillis()
                        if (duration > 0L) {
                            (activity as? MainActivity)?.setSleepTimer(duration)
                        } else {
                            minimize()
                            close()
                            (activity as? MainActivity)?.closePlayer()
                        }
                    }
                    playbackService?.setStopServiceTimer(false)
                    (playbackService?.secondaryPlayer ?: playbackService?.player)?.let { player ->
                        if (!requireContext().prefs().getBoolean(C.PLAYER_KEEP_SCREEN_ON_WHEN_PAUSED, false) && canEnterPictureInPicture()) {
                            requireView().keepScreenOn = player.isPlaying
                        }
                        updateProgress()
                        if (Util.shouldShowPlayButton(player)) {
                            binding.playerControls.playPause.setImageResource(R.drawable.baseline_play_arrow_black_48)
                            binding.playerControls.playPause.visibility = View.VISIBLE
                        } else {
                            binding.playerControls.playPause.setImageResource(R.drawable.baseline_pause_black_48)
                            if (playbackService?.type == BasePlaybackService.STREAM && !requireContext().prefs().getBoolean(C.PLAYER_PAUSE, false)) {
                                binding.playerControls.playPause.visibility = View.GONE
                            }
                        }
                    }
                    if (playbackService?.started == true) {
                        if (!started) {
                            if (isInitialized || !enableNetworkCheck) {
                                started = true
                                start()
                            }
                        } else {
                            chatFragment?.startReplayChatLoad()
                            if (playbackService?.restoreQuality == true) {
                                playbackService?.restoreQuality = false
                                changeQuality(playbackService?.previousQuality)
                            }
                        }
                    }
                    playbackService?.player?.let { player ->
                        setPipActions(player.playbackState != Player.STATE_ENDED && player.playbackState != Player.STATE_IDLE && player.playWhenReady)
                    }
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                playbackService = null
            }
        }
        val intent = Intent(requireContext(), ExoPlayerService::class.java).apply {
            action = ExoPlayerService.INTENT_START
        }
        requireContext().startService(intent)
        requireContext().bindService(intent, connection, Context.BIND_AUTO_CREATE)
        serviceConnection = connection
    }

    override fun isCasting(): Boolean = playbackService?.isCasting() == true

    override fun stopCasting() {
        val service = playbackService ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { service.stopCasting() }
                updateCastingButton()
                if (view != null) {
                    Toast.makeText(requireContext(), R.string.casting_stopped, Toast.LENGTH_SHORT).show()
                }
            } catch (error: Exception) {
                if (view != null) {
                    Toast.makeText(requireContext(), error.message ?: getString(R.string.player_error), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    override fun showCastingDiagnostics() {
        val diagnostic = playbackService?.getCastingDiagnostics()
            ?: "Xtra DLNA casting diagnostics\nPlayback service is not connected."
        requireContext().getAlertDialogBuilder().apply {
            setTitle("Casting diagnostics")
            setView(NestedScrollView(context).apply {
                addView(TextView(context).apply {
                    text = diagnostic
                    textSize = 13F
                    setTextIsSelectable(true)
                    setPadding(24, 16, 24, 16)
                })
            })
            setNegativeButton(R.string.copy_clip) { _, _ ->
                val clipboard = ContextCompat.getSystemService(requireContext(), ClipboardManager::class.java)
                clipboard?.setPrimaryClip(ClipData.newPlainText("Xtra DLNA casting diagnostics", diagnostic))
                Toast.makeText(requireContext(), "Casting diagnostics copied", Toast.LENGTH_SHORT).show()
            }
            setPositiveButton(android.R.string.ok, null)
        }.show()
    }

    private fun showCastingErrorDialog(error: Exception) {
        val diagnostic = buildString {
            appendLine("Xtra casting error")
            appendLine("Error: ${error.message ?: error.javaClass.simpleName}")
            appendLine("Type: ${error.javaClass.name}")
            error.cause?.let { appendLine("Cause: ${it.javaClass.name}: ${it.message ?: "no details"}") }
        }.trim()
        requireContext().getAlertDialogBuilder().apply {
            setTitle(R.string.cast_to_tv)
            setView(NestedScrollView(context).apply {
                addView(TextView(context).apply {
                    text = diagnostic
                    textSize = 14F
                    setTextIsSelectable(true)
                    setPadding(24, 16, 24, 16)
                })
            })
            setNegativeButton(R.string.copy_clip) { _, _ ->
                val clipboard = ContextCompat.getSystemService(requireContext(), ClipboardManager::class.java)
                clipboard?.setPrimaryClip(ClipData.newPlainText("Xtra casting diagnostic", diagnostic))
            }
            setPositiveButton(android.R.string.ok, null)
        }.show()
    }

    override fun castToDevice() {
        val service = playbackService ?: return
        val appContext = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val repository = DlnaRendererRepository(appContext)
                val renderers = withContext(Dispatchers.IO) {
                    repository.discover().filter { it.hasAvTransport }
                }
                if (view == null) return@launch
                if (renderers.isEmpty()) {
                    val diagnostic = repository.lastDiagnostic
                    requireContext().getAlertDialogBuilder().apply {
                        setTitle(R.string.cast_to_tv)
                        setView(NestedScrollView(context).apply {
                            addView(TextView(context).apply {
                                text = diagnostic
                                textSize = 14F
                                setTextIsSelectable(true)
                                setPadding(24, 16, 24, 16)
                            })
                        })
                        setNegativeButton(R.string.copy_clip) { _, _ ->
                            val clipboard = ContextCompat.getSystemService(requireContext(), ClipboardManager::class.java)
                            clipboard?.setPrimaryClip(ClipData.newPlainText("DLNA discovery diagnostic", diagnostic))
                        }
                        setPositiveButton(android.R.string.ok, null)
                    }.show()
                    return@launch
                }
                AlertDialog.Builder(requireContext())
                    .setTitle(R.string.cast_to_tv)
                    .setItems(renderers.map { it.displayName }.toTypedArray()) { _, index ->
                        val selected = renderers[index]
                        viewLifecycleOwner.lifecycleScope.launch {
                            try {
                                val started = withContext(Dispatchers.IO) {
                                    service.castToRenderer(selected)
                                }
                                updateCastingButton()
                                if (view != null) {
                                    Toast.makeText(
                                        requireContext(),
                                        if (started) R.string.casting_started else R.string.player_error,
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            } catch (error: Exception) {
                                if (view != null) showCastingErrorDialog(error)
                            }
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            } catch (error: Exception) {
                if (view != null) showCastingErrorDialog(error)
            }
        }
    }

    override fun getCurrentPosition() = if (playbackService?.isCasting() == true) {
        latestCastingStatus?.position?.positionMs ?: playbackService?.player?.currentPosition
    } else playbackService?.player?.currentPosition

    override fun getCurrentSpeed() = playbackService?.player?.playbackParameters?.speed

    override fun getCurrentVolume(): Float? {
        return playbackService?.getCurrentVolume()
    }

    override fun getTotalDuration(): Long? = if (playbackService?.isCasting() == true) {
        latestCastingStatus?.position?.durationMs
    } else {
        (playbackService?.player?.currentManifest as? HlsManifest)?.mediaPlaylist?.durationUs?.div(1000)
    }

    override fun playPause() {
        val service = playbackService ?: return
        if (service.isCasting()) {
            val currentlyPlaying = latestCastingStatus?.transportState
                ?.let { it == "PLAYING" || it == "TRANSITIONING" } ?: true
            viewLifecycleOwner.lifecycleScope.launch {
                service.toggleCastingPlayback(currentlyPlaying)
            }
        } else {
            service.togglePause()
        }
    }

    override fun rewind() {
        val service = playbackService ?: return
        if (service.isCasting()) {
            val seconds = (requireContext().prefs().getString(C.PLAYER_REWIND, "10")?.toLongOrNull() ?: 10L)
            viewLifecycleOwner.lifecycleScope.launch { service.seekCastingBySeconds(-seconds) }
        } else {
            service.seekBack()
        }
    }

    override fun fastForward() {
        val service = playbackService ?: return
        if (service.isCasting()) {
            val seconds = (requireContext().prefs().getString(C.PLAYER_FORWARD, "10")?.toLongOrNull() ?: 10L)
            viewLifecycleOwner.lifecycleScope.launch { service.seekCastingBySeconds(seconds) }
        } else {
            service.seekForward()
        }
    }

    override fun seek(position: Long) {
        val service = playbackService ?: return
        if (service.isCasting()) {
            viewLifecycleOwner.lifecycleScope.launch { service.seekCastingTo(position) }
        } else {
            service.seekTo(position)
        }
    }

    override fun seekToLivePosition() {
        playbackService?.seekToDefaultPosition()
    }

    override fun setPlaybackSpeed(speed: Float) {
        playbackService?.player?.setPlaybackSpeed(speed)
    }

    override fun changeVolume(volume: Float) {
        playbackService?.changeVolume(volume)
    }

    private fun updateCastingPlaybackUi(status: DlnaCastingPlaybackStatus) {
        val controls = binding.playerControls
        val isPlaying = status.transportState == "PLAYING" || status.transportState == "TRANSITIONING"
        controls.playPause.setImageResource(
            if (isPlaying) R.drawable.baseline_pause_black_48 else R.drawable.baseline_play_arrow_black_48
        )
        controls.playPause.visibility = View.VISIBLE
        status.position?.let { position ->
            position.durationMs?.let { duration ->
                controls.progressBar.setDuration(duration)
                controls.duration.text = DateUtils.formatElapsedTime(duration / 1000L)
            }
            position.positionMs?.let { current ->
                if (!controls.progressBar.isPressed) {
                    controls.position.text = DateUtils.formatElapsedTime(current / 1000L)
                    controls.progressBar.setPosition(current)
                    controls.progressBar.setBufferedPosition(current)
                }
                if (playbackService?.type == BasePlaybackService.VIDEO) {
                    chatFragment?.updatePosition(current)
                }
            }
        }
    }

    override fun updateProgress() {
        if (playbackService?.isCasting() == true) {
            latestCastingStatus?.let(::updateCastingPlaybackUi)
            return
        }
        with(binding.playerControls) {
            if (root.isVisible && !progressBar.isPressed) {
                val currentPosition = playbackService?.player?.currentPosition ?: 0
                position.text = DateUtils.formatElapsedTime(currentPosition / 1000)
                progressBar.setPosition(currentPosition)
                progressBar.setBufferedPosition(playbackService?.player?.bufferedPosition ?: 0)
                root.removeCallbacks(updateProgressAction)
                playbackService?.player?.let { player ->
                    if (player.isPlaying) {
                        val speed = player.playbackParameters.speed
                        val delay = if (speed > 0f) {
                            (progressBar.preferredUpdateDelay / speed).toLong().coerceIn(200L..1000L)
                        } else {
                            1000
                        }
                        root.postDelayed(updateProgressAction, delay)
                    }
                }
            }
        }
    }

    override fun restartPlayer() {
        playbackService?.restartPlayer()
    }

    override fun toggleAudioCompressor() {
        val enabled = playbackService?.toggleDynamicsProcessing()
        if (enabled == true) {
            binding.playerControls.audioCompressor.setImageResource(R.drawable.baseline_audio_compressor_on_24dp)
        } else {
            binding.playerControls.audioCompressor.setImageResource(R.drawable.baseline_audio_compressor_off_24dp)
        }
    }

    override fun setSubtitlesButton() {
        with(binding.playerControls) {
            val textTracks = playbackService?.player?.currentTracks?.groups?.find { it.type == androidx.media3.common.C.TRACK_TYPE_TEXT }
            if (textTracks != null && requireContext().prefs().getBoolean(C.PLAYER_SUBTITLES, false)) {
                subtitles.visibility = View.VISIBLE
                if (textTracks.isSelected) {
                    subtitles.setImageResource(androidx.media3.ui.R.drawable.exo_ic_subtitle_on)
                    subtitles.setOnClickListener {
                        showController(force = true)
                        toggleSubtitles(false)
                        requireContext().prefs().edit { putBoolean(C.PLAYER_SUBTITLES_ENABLED, false) }
                    }
                } else {
                    subtitles.setImageResource(androidx.media3.ui.R.drawable.exo_ic_subtitle_off)
                    subtitles.setOnClickListener {
                        showController(force = true)
                        toggleSubtitles(true)
                        requireContext().prefs().edit { putBoolean(C.PLAYER_SUBTITLES_ENABLED, true) }
                    }
                }
            } else {
                subtitles.visibility = View.GONE
            }
            (childFragmentManager.findFragmentByTag("closeOnPip") as? PlayerSettingsDialog?)?.setSubtitles(textTracks)
        }
    }

    override fun toggleSubtitles(enabled: Boolean) {
        playbackService?.toggleSubtitles(enabled)
    }

    override fun getUnavailableQualities(): List<VideoQuality> {
        val stableVariantIds = mutableListOf<VideoQuality>()
        (playbackService?.player?.currentManifest as? HlsManifest)?.multivariantPlaylist?.tags?.let { playlist ->
            playlist.filter { it.startsWith("#EXT-X-SESSION-DATA") }.forEach { line ->
                val id = Regex("DATA-ID=\"(.+?)\"").find(line)?.groups?.get(1)?.value
                if (id == "com.amazon.ivs.unavailable-media") {
                    val value = Regex("VALUE=\"(.+?)\"").find(line)?.groups?.get(1)?.value
                    if (value != null) {
                        val bytes = try {
                            Base64.decode(value, Base64.DEFAULT)
                        } catch (e: IllegalArgumentException) {
                            null
                        }
                        if (bytes != null) {
                            val string = String(bytes)
                            val array = try {
                                JSONArray(string)
                            } catch (e: JSONException) {
                                null
                            }
                            if (array != null) {
                                for (i in 0 until array.length()) {
                                    val obj = array.optJSONObject(i)
                                    if (obj != null) {
                                        var skip = false
                                        val filterReasons = obj.optJSONArray("FILTER_REASONS")
                                        if (filterReasons != null) {
                                            for (filterIndex in 0 until filterReasons.length()) {
                                                val filter = filterReasons.optString(filterIndex)
                                                if (filter == "FR_CODEC_NOT_REQUESTED"
                                                    || filter == "FR_DUALFORMAT_INCOMPATIBLE" // portrait
                                                ) {
                                                    skip = true
                                                    break
                                                }
                                            }
                                        }
                                        if (!skip) {
                                            val newVariantId = obj.optString("STABLE-VARIANT-ID")
                                            val resolution = obj.optString("RESOLUTION")
                                            val frameRate = obj.optString("FRAME-RATE").toFloatOrNull()
                                            val bitrate = obj.optInt("BANDWIDTH")
                                            val codec = obj.optString("CODECS")
                                            if (!newVariantId.isNullOrBlank()) {
                                                stableVariantIds.add(VideoQuality(
                                                    name = newVariantId,
                                                    resolution = resolution.takeIf { !it.isNullOrBlank() }?.substringAfter('x')?.toIntOrNull(),
                                                    frameRate = frameRate.takeIf { it != null && it > 0 },
                                                    bitrate = bitrate.takeIf { it > 0 },
                                                    codecs = codec.takeIf { !it.isNullOrBlank() },
                                                ))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        return stableVariantIds
    }

    override fun showPlaylistTags(mediaPlaylist: Boolean) {
        val tags = playbackService?.getPlaylistTags(mediaPlaylist)
        if (!tags.isNullOrBlank()) {
            requireContext().getAlertDialogBuilder().apply {
                setView(NestedScrollView(context).apply {
                    addView(HorizontalScrollView(context).apply {
                        addView(TextView(context).apply {
                            text = tags
                            textSize = 12F
                            setTextIsSelectable(true)
                        })
                    })
                })
                setNegativeButton(R.string.copy_clip) { _, _ ->
                    val clipboard = ContextCompat.getSystemService(requireContext(), ClipboardManager::class.java)
                    clipboard?.setPrimaryClip(ClipData.newPlainText("label", tags))
                }
                setPositiveButton(android.R.string.ok, null)
            }.show()
        }
    }

    override fun showVodDiagnostics() {
        val service = playbackService ?: return
        val player = service.player
        val positionMs = player?.currentPosition ?: -1L
        val mediaPlaylist = (player?.currentManifest as? HlsManifest)?.mediaPlaylist
        val report = buildString {
            appendLine("Xtra VOD playback diagnostics")
            appendLine("Video ID: ${service.videoId ?: "unknown"}")
            appendLine("Position: $positionMs ms")
            appendLine("Playback state: ${player?.playbackState ?: -1}")
            appendLine("Is playing: ${player?.isPlaying ?: false}")
            appendLine("Play when ready: ${player?.playWhenReady ?: false}")
            appendLine("Player volume: ${player?.volume ?: -1f}")
            appendLine("Buffered position: ${player?.bufferedPosition ?: -1L} ms")
            appendLine("Selected quality: ${service.quality?.name ?: "unknown"}")
            service.quality?.let {
                appendLine("Selected format: ${it.resolution ?: "?"}p, ${it.frameRate ?: "?"} fps, ${it.bitrate ?: "?"} bps, codecs=${it.codecs ?: "?"}")
            }
            appendLine()
            appendLine("Available qualities:")
            service.qualities.orEmpty().forEach {
                appendLine("- ${it.name}: ${it.resolution ?: "?"}p, ${it.frameRate ?: "?"} fps, ${it.bitrate ?: "?"} bps, codecs=${it.codecs ?: "?"}")
            }
            appendLine()
            appendLine("Selected and available tracks:")
            val tracks = player?.currentTracks
            if (tracks == null || tracks.groups.isEmpty()) {
                appendLine("No track information available")
            } else {
                tracks.groups.forEachIndexed { groupIndex, group ->
                    val typeName = when (group.type) {
                        androidx.media3.common.C.TRACK_TYPE_AUDIO -> "audio"
                        androidx.media3.common.C.TRACK_TYPE_VIDEO -> "video"
                        else -> "type-${group.type}"
                    }
                    for (trackIndex in 0 until group.length) {
                        val format = group.getTrackFormat(trackIndex)
                        appendLine("group=$groupIndex type=$typeName selected=${group.isTrackSelected(trackIndex)} mime=${format.sampleMimeType ?: "?"} codecs=${format.codecs ?: "?"} language=${format.language ?: "?"} size=${format.width}x${format.height} fps=${format.frameRate} bitrate=${format.bitrate} sampleRate=${format.sampleRate} channels=${format.channelCount}")
                    }
                }
            }
            appendLine()
            appendLine("Media playlist segments around current position:")
            if (mediaPlaylist == null) {
                appendLine("No HLS media playlist available")
            } else {
                val targetUs = positionMs.coerceAtLeast(0L) * 1000L
                var elapsedUs = 0L
                var currentIndex = -1
                mediaPlaylist.segments.forEachIndexed { index, segment ->
                    if (currentIndex == -1 && targetUs < elapsedUs + segment.durationUs) {
                        currentIndex = index
                    }
                    elapsedUs += segment.durationUs
                }
                appendLine("Media sequence: ${mediaPlaylist.mediaSequence}")
                appendLine("Playlist segments: ${mediaPlaylist.segments.size}, durationMs=${elapsedUs / 1000}")
                appendLine("Estimated current segment index: $currentIndex")
                if (currentIndex >= 0) {
                    val firstIndex = (currentIndex - 4).coerceAtLeast(0)
                    val lastIndex = (currentIndex + 6).coerceAtMost(mediaPlaylist.segments.lastIndex)
                    for (index in firstIndex..lastIndex) {
                        val segment = mediaPlaylist.segments[index]
                        val safeName = segment.url.substringAfterLast('/').substringBefore('?').substringBefore('#')
                        val marker = if (index == currentIndex) " CURRENT" else ""
                        appendLine("index=$index sequence=${mediaPlaylist.mediaSequence + index} $safeName durationMs=${segment.durationUs / 1000}$marker")
                    }
                } else {
                    appendLine("Current position is outside the playlist duration")
                }
            }
            appendLine()
            appendLine("Recent VOD unmute recovery requests (last 60):")
            val unmuteEvents = TwitchVodUnmuteDataSource.getRecentDiagnostics()
            if (unmuteEvents.isEmpty()) {
                appendLine("No alternate segment requests recorded yet")
            } else {
                unmuteEvents.forEach { appendLine(it) }
            }
        }
        requireContext().getAlertDialogBuilder().apply {
            setTitle(R.string.vod_diagnostics)
            setView(NestedScrollView(context).apply {
                addView(TextView(context).apply {
                    text = report
                    textSize = 12F
                    setTextIsSelectable(true)
                    setPadding(24, 12, 24, 12)
                })
            })
            setNegativeButton(R.string.copy_clip) { _, _ ->
                val clipboard = ContextCompat.getSystemService(requireContext(), ClipboardManager::class.java)
                clipboard?.setPrimaryClip(ClipData.newPlainText("Xtra VOD diagnostics", report))
            }
            setPositiveButton(R.string.share) { _, _ ->
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "Xtra VOD playback diagnostics")
                    putExtra(Intent.EXTRA_TEXT, report)
                }
                startActivity(Intent.createChooser(intent, getString(R.string.share)))
            }
        }.show()
    }

    override fun changeQuality(selectedQuality: VideoQuality?) {
        playbackService?.changeQuality(selectedQuality)
    }

    override fun startAudioOnly() {
        markAudioOnlyBackgroundMode()
        if (playbackService != null) {
            playbackService?.startAudioOnly()
            playbackService?.setSleepTimer((activity as? MainActivity)?.getSleepTimerTimeLeft() ?: 0)
            playbackService?.setStopServiceTimer(true)
        }
        playerListener?.let { (playbackService?.secondaryPlayer ?: playbackService?.player)?.removeListener(it) }
        playerListener = null
        playbackService?.serviceListener = null
        serviceConnection?.let { requireContext().unbindService(it) }
        serviceConnection = null
        playbackService = null
    }

    override fun close(deleteStates: Boolean) {
        playbackService?.pause()
        playbackService?.stop()
        if (deleteStates) {
            viewModel.deletePlaybackStates()
        }
        playerListener?.let { (playbackService?.secondaryPlayer ?: playbackService?.player)?.removeListener(it) }
        playerListener = null
        playbackService?.serviceListener = null
        serviceConnection?.let { requireContext().unbindService(it) }
        serviceConnection = null
        playbackService?.stopSelf()
        playbackService = null
        latestCastingStatus = null
    }

    override fun retry(item: String) {
        playbackService?.retry(item)
    }

    override fun onStop() {
        castingStatusJob?.cancel()
        castingStatusJob = null
        super.onStop()
        if (playbackService != null) {
            val isInPIPMode = when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> requireActivity().isInPictureInPictureMode
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.O -> !useController && isMaximized
                else -> false
            }
            playbackService?.stop(isInPIPMode)
            playbackService?.setSleepTimer((activity as? MainActivity)?.getSleepTimerTimeLeft() ?: 0)
            playbackService?.setStopServiceTimer(true)
        }
        binding.playerControls.root.removeCallbacks(updateProgressAction)
        playerListener?.let { (playbackService?.secondaryPlayer ?: playbackService?.player)?.removeListener(it) }
        playerListener = null
        playbackService?.serviceListener = null
        serviceConnection?.let { requireContext().unbindService(it) }
        serviceConnection = null
    }

    private companion object {
        const val CAST_STATUS_POLL_INTERVAL_MS = 4_000L
    }

    override fun onNetworkRestored() {
        if (playbackService?.isCasting() == true) return
        if (isResumed) {
            if (playbackService?.type == BasePlaybackService.STREAM) {
                restartPlayer()
            } else {
                playbackService?.player?.prepare()
            }
        }
    }

    override fun onNetworkLost() {
        if (playbackService?.isCasting() != true &&
            playbackService?.type != BasePlaybackService.STREAM && isResumed
        ) {
            playbackService?.stop()
        }
    }
}