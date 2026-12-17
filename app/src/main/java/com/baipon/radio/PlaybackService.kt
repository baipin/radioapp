
package com.baipon.radio

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Process
import androidx.annotation.RequiresApi
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import org.json.JSONObject

@UnstableApi
class PlaybackService : MediaSessionService(), MediaSessionService.Listener {
    private var mediaSession: MediaSession? = null
    private lateinit var player: ExoPlayer
    private lateinit var handler: Handler
    private var recovery: Runnable? = null
    private var limitedPlaybackSince: Long? = null
    private var station: Station? = null
    private var routes = emptyList<String>()
    private var routeIndex = 0
    private var retryCount = 0

    override fun onCreate() {
        super.onCreate()
        RadioDiagnostics.event("playback_service_created")
        try {
            initializePlayback()
        } catch (error: RuntimeException) {
            handleStartupFailure(error)
        } catch (error: LinkageError) {
            handleStartupFailure(error)
        }
    }

    private fun handleStartupFailure(error: Throwable) {
        RadioDiagnostics.recordPlaybackStartupFailure(this, error)
        // The controller receives no session and can reconnect after this instance is unbound.
        stopSelf()
    }

    private fun initializePlayback() {
        RadioDiagnostics.event("playback_player_initializing")
        val renderers = DefaultRenderersFactory(this).setEnableDecoderFallback(true)
        player = ExoPlayer.Builder(this, renderers)
            .setAudioAttributes(AudioAttributes.Builder()
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).setUsage(C.USAGE_MEDIA).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .build()
        handler = Handler(player.applicationLooper)
        RadioDiagnostics.event("playback_player_ready")
        setListener(this)
        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                RadioDiagnostics.event("player_${error.errorCodeName}", error.errorCode, error)
                generateSequence<Throwable>(error) { it.cause }.take(6)
                    .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
                    .firstOrNull()?.let { RadioDiagnostics.event("stream_http_status", it.responseCode) }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                RadioDiagnostics.event(when (playbackState) {
                    Player.STATE_BUFFERING -> "player_buffering"
                    Player.STATE_READY -> "player_ready"
                    Player.STATE_ENDED -> "player_ended"
                    else -> "player_idle"
                })
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                RadioDiagnostics.event(if (playWhenReady) "play_when_ready_enabled" else "play_when_ready_disabled", reason)
            }

            override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
                RadioDiagnostics.event("playback_suppression_reason", playbackSuppressionReason)
            }

            override fun onEvents(player: Player, events: Player.Events) {
                if (events.contains(Player.EVENT_IS_PLAYING_CHANGED)) {
                    val now = android.os.SystemClock.elapsedRealtime()
                    RadioDiagnostics.event(if (player.isPlaying) "audio_playing" else "audio_stopped")
                    if (player.isPlaying) {
                        limitedPlaybackSince = now
                    } else {
                        if (limitedPlaybackSince?.let { now - it >= 30_000 } == true) retryCount = 0
                        limitedPlaybackSince = null
                    }
                }
                if (events.containsAny(Player.EVENT_PLAYBACK_STATE_CHANGED,
                        Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_PLAYER_ERROR,
                        Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_PLAYBACK_SUPPRESSION_REASON_CHANGED)) {
                    scheduleRecovery()
                }
            }
        })
        RadioDiagnostics.event("playback_notification_initializing")
        setMediaNotificationProvider(DefaultMediaNotificationProvider.Builder(this).build().apply {
            setSmallIcon(R.drawable.ic_radio_wave)
        })
        val openApp = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        RadioDiagnostics.event("playback_session_initializing")
        mediaSession = MediaSession.Builder(this, player)
            .setId("BaiponRadioSession")
            .setSessionActivity(openApp)
            .setCallback(object : MediaSession.Callback {
                override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo):
                    MediaSession.ConnectionResult {
                    val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                    if (controller.uid == Process.myUid()) {
                        RadioDiagnostics.event("app_controller_accepted")
                        commands.add(playCommand)
                    }
                    return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                        .setAvailableSessionCommands(commands.build()).build()
                }

                override fun onCustomCommand(
                    session: MediaSession, controller: MediaSession.ControllerInfo,
                    customCommand: SessionCommand, args: Bundle
                ): ListenableFuture<SessionResult> {
                    if (customCommand.customAction != playCommand.customAction) {
                        return super.onCustomCommand(session, controller, customCommand, args)
                    }
                    if (controller.uid != Process.myUid()) {
                        return Futures.immediateFuture(SessionResult(SessionError.ERROR_PERMISSION_DENIED))
                    }
                    RadioDiagnostics.event("playback_command_received", args.getInt(REQUEST_ID))
                    val requested = runCatching { Station.fromJson(JSONObject(args.getString("station").orEmpty())) }
                        .onFailure { RadioDiagnostics.event("playback_command_decode_failed", error = it) }
                        .getOrNull()
                    if (requested == null) {
                        RadioDiagnostics.event("playback_command_rejected")
                        return Futures.immediateFuture(SessionResult(SessionError.ERROR_BAD_VALUE))
                    }
                    val result = if (playStation(requested, args.getBoolean(FORCE_PROXY))) {
                        SessionResult(SessionResult.RESULT_SUCCESS)
                    } else {
                        SessionResult(SessionError.ERROR_INVALID_STATE)
                    }
                    RadioDiagnostics.event("playback_command_replied", result.resultCode)
                    return Futures.immediateFuture(result)
                }
            }).build()
        RadioDiagnostics.event("playback_session_ready")
    }

    @RequiresApi(31)
    override fun onForegroundServiceStartNotAllowedException() {
        RadioDiagnostics.event("playback_foreground_start_denied")
        if (mediaSession != null && player.playWhenReady) markUnavailable()
    }

    private fun playStation(station: Station, forceProxy: Boolean): Boolean {
        RadioDiagnostics.event(if (forceProxy) "play_proxy_requested" else "play_requested")
        cancelRecovery()
        this.station = station
        routeIndex = 0
        retryCount = 0
        limitedPlaybackSince = null
        routes = streamRoutes(station, forceProxy)
        return loadRoute()
    }

    private fun loadRoute(): Boolean {
        val current = station ?: return false
        while (routeIndex < routes.size) {
            try {
                startRoute(current, routes[routeIndex])
                return true
            } catch (error: RuntimeException) {
                RadioDiagnostics.event("route_start_failed", routeIndex + 1, error)
                routeIndex++
                retryCount = 0
            }
        }
        markUnavailable()
        return false
    }

    private fun startRoute(current: Station, url: String) {
        val proxy = isRadioProxy(url)
        RadioDiagnostics.event(if (proxy) "proxy_route" else "direct_route", routeIndex + 1)
        val metadata = MediaMetadata.Builder().setTitle(current.name)
            .setArtist(getString(R.string.app_name))
            .setIsBrowsable(false).setIsPlayable(true)
            .setMediaType(MediaMetadata.MEDIA_TYPE_RADIO_STATION)
            // The UI loads station logos separately. Keep remote artwork out of system notification updates.
            .setExtras(Bundle().apply { putString(STATION_LOGO, current.logo) }).build()
        val item = MediaItem.Builder().setMediaId(current.url).setUri(url).setMediaMetadata(metadata)
        if (isHlsStream(url)) item.setMimeType(MimeTypes.APPLICATION_M3U8)
        setStatus(proxy = proxy && routeIndex > 0)
        player.setMediaItem(item.build())
        player.prepare()
        player.play()
    }

    private fun markUnavailable() {
        RadioDiagnostics.event("playback_unavailable")
        cancelRecovery()
        player.pause()
        setStatus(unavailable = true)
    }

    private fun cancelRecovery() {
        recovery?.let(handler::removeCallbacks)
        recovery = null
    }

    private fun scheduleRecovery() {
        val current = station
        if (current == null || !player.playWhenReady ||
            player.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE ||
            player.currentMediaItem?.mediaId != current.url) {
            cancelRecovery()
            return
        }
        val failed = player.playerError != null || player.playbackState == Player.STATE_ENDED
        val buffering = player.playbackState == Player.STATE_BUFFERING
        if (!failed && !buffering) {
            cancelRecovery()
            if (player.isPlaying) setStatus()
            return
        }
        cancelRecovery()
        val delay = if (failed) 600L else 25_000L
        val task = Runnable {
            recovery = null
            if (!player.playWhenReady || station != current ||
                player.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) return@Runnable
            RadioDiagnostics.event(if (failed) "recovering_failed_route" else "route_buffer_timeout", routeIndex + 1)
            when {
                failed && player.playerError?.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW &&
                    retryCount < 1 -> {
                    retryCount++
                    loadRoute()
                }
                routeIndex + 1 < routes.size -> {
                    routeIndex++
                    retryCount = 0
                    loadRoute()
                }
                retryCount < 2 -> {
                    retryCount++
                    loadRoute()
                }
                else -> {
                    markUnavailable()
                }
            }
        }
        recovery = task
        handler.postDelayed(task, delay)
    }

    private fun setStatus(proxy: Boolean = false, unavailable: Boolean = false) {
        mediaSession?.setSessionExtras(Bundle().apply {
            putBoolean("switchingProxy", proxy)
            putBoolean("unavailable", unavailable)
        })
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        if (controllerInfo.uid == Process.myUid()) {
            RadioDiagnostics.event(if (mediaSession != null) "app_session_requested" else "app_session_missing")
        }
        return mediaSession
    }

    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
        try {
            super.onUpdateNotification(session, startInForegroundRequired)
        } catch (error: RuntimeException) {
            RadioDiagnostics.event("playback_notification_failed", error = error)
            throw error
        }
    }

    override fun onDestroy() {
        RadioDiagnostics.event("playback_service_destroyed")
        try {
            clearListener()
            cancelRecovery()
            mediaSession?.release()
        } finally {
            mediaSession = null
            try {
                if (::player.isInitialized) player.release()
            } finally {
                super.onDestroy()
            }
        }
    }

    companion object {
        internal const val FORCE_PROXY = "force_proxy"
        internal const val REQUEST_ID = "request_id"
        internal const val STATION_LOGO = "com.baipon.radio.station_logo"
        internal val playCommand = SessionCommand("PLAY_STREAM", Bundle.EMPTY)
    }
}

internal fun isRadioProxy(address: String): Boolean {
    val uri = Uri.parse(address)
    return uri.host.equals("radio.baipon.com", true) && uri.path == "/api/proxy"
}

internal fun isHlsStream(address: String): Boolean {
    var current = address
    while (isRadioUrl(current)) {
        val uri = Uri.parse(current)
        if (uri.path.orEmpty().contains(".m3u8", ignoreCase = true) ||
            uri.getQueryParameter("type").equals("hls", true)) return true
        if (!isRadioProxy(current)) return false
        val target = uri.getQueryParameter("url") ?: return false
        if (target.length >= current.length) return false
        current = target
    }
    return false
}

internal fun streamRoutes(station: Station, forceProxy: Boolean): List<String> {
    fun proxy(url: String): String = if (isRadioProxy(url)) url else radioEndpoint("proxy", "url", url)
    val candidates = listOf(station.url, station.fallback).filter(::isRadioUrl)
    val legacy = listOf(station.legacy).filter(::isRadioUrl)
    if (forceProxy) return (candidates + legacy).map(::proxy).distinct()
    return (candidates + candidates.map(::proxy) + legacy + legacy.map(::proxy)).distinct()
}

internal enum class RadioPlaybackState(val label: Int, val canPause: Boolean) {
    PLAYING(R.string.status_playing, true),
    BUFFERING(R.string.status_buffering, true),
    RECONNECTING(R.string.status_connecting, true),
    PROXY(R.string.status_proxy_switching, true),
    UNAVAILABLE(R.string.status_unavailable, false),
    PAUSED(R.string.status_paused, false)
}

internal fun radioPlaybackState(player: Player, extras: Bundle): RadioPlaybackState {
    if (player.isPlaying) return RadioPlaybackState.PLAYING
    if (extras.getBoolean("unavailable")) return RadioPlaybackState.UNAVAILABLE
    val failed = player.playerError != null || player.playbackState == Player.STATE_ENDED
    val wantsPlayback = player.playWhenReady &&
        player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE
    return when {
        wantsPlayback && extras.getBoolean("switchingProxy") -> RadioPlaybackState.PROXY
        wantsPlayback && failed -> RadioPlaybackState.RECONNECTING
        failed -> RadioPlaybackState.UNAVAILABLE
        wantsPlayback && player.playbackState == Player.STATE_BUFFERING -> RadioPlaybackState.BUFFERING
        else -> RadioPlaybackState.PAUSED
    }
}
