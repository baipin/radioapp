
package com.baipon.radio

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Process
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.preference.PreferenceManager
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import org.json.JSONObject

@UnstableApi
class PlaybackService : MediaSessionService() {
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
        player = ExoPlayer.Builder(this)
            .setAudioAttributes(AudioAttributes.Builder()
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).setUsage(C.USAGE_MEDIA).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .build()
        handler = Handler(player.applicationLooper)
        player.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (events.contains(Player.EVENT_IS_PLAYING_CHANGED)) {
                    val now = android.os.SystemClock.elapsedRealtime()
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
        setMediaNotificationProvider(DefaultMediaNotificationProvider.Builder(this).build().apply {
            setSmallIcon(R.drawable.ic_launcher_foreground)
        })
        val openApp = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        mediaSession = MediaSession.Builder(this, player)
            .setId("BaiponRadioSession")
            .setSessionActivity(openApp)
            .setCallback(object : MediaSession.Callback {
                override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo):
                    MediaSession.ConnectionResult {
                    val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                    if (controller.uid == Process.myUid()) commands.add(playCommand)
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
                    val requested = if (controller.uid == Process.myUid()) {
                        runCatching { Station.fromJson(JSONObject(args.getString("station").orEmpty())) }.getOrNull()
                    } else null
                    if (requested == null) {
                        return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_BAD_VALUE))
                    }
                    playStation(requested)
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
            }).build()
    }

    private fun playStation(station: Station) {
        cancelRecovery()
        this.station = station
        routeIndex = 0
        retryCount = 0
        limitedPlaybackSince = null
        val forceProxy = PreferenceManager.getDefaultSharedPreferences(this)
            .getBoolean("use_media_proxy", false)
        routes = streamRoutes(station, forceProxy)
        loadRoute()
    }

    private fun loadRoute() {
        val current = station ?: return
        val url = routes.getOrNull(routeIndex) ?: return
        val metadata = MediaMetadata.Builder().setTitle(current.name)
            .setArtist(getString(R.string.app_name))
            .setIsBrowsable(false).setIsPlayable(true)
            .setMediaType(MediaMetadata.MEDIA_TYPE_RADIO_STATION)
            .apply { if (isRadioUrl(current.logo)) setArtworkUri(Uri.parse(current.logo)) }.build()
        val item = MediaItem.Builder().setMediaId(current.url).setUri(url).setMediaMetadata(metadata)
        if (isHlsStream(url)) item.setMimeType(MimeTypes.APPLICATION_M3U8)
        setStatus(proxy = isRadioProxy(url) && routeIndex > 0)
        player.setMediaItem(item.build())
        player.prepare()
        player.play()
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
            when {
                failed && player.playerError?.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW &&
                    retryCount < 1 -> {
                    retryCount++
                    player.seekToDefaultPosition()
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
                    setStatus(unavailable = true)
                    player.pause()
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

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onDestroy() {
        cancelRecovery()
        mediaSession?.release()
        mediaSession = null
        player.release()
        super.onDestroy()
    }

    companion object {
        internal val playCommand = SessionCommand("PLAY_STREAM", Bundle.EMPTY)
    }
}

internal fun isRadioProxy(address: String): Boolean {
    val uri = Uri.parse(address)
    return uri.host.equals("radio.baipon.com", true) && uri.path == "/api/proxy"
}

internal fun isHlsStream(address: String): Boolean {
    val uri = Uri.parse(address)
    return uri.path.orEmpty().contains(".m3u8", ignoreCase = true) ||
        uri.getQueryParameter("type").equals("hls", true) ||
        (isRadioProxy(address) && uri.getQueryParameter("url")?.let(::isHlsStream) == true)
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
