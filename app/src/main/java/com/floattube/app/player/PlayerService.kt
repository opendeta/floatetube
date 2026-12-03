package com.floattube.app.player

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.floattube.app.App
import com.floattube.app.MainActivity
import com.floattube.app.core.DeviceTier
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * Single source of truth for playback: a Media3 MediaSessionService, so a video keeps
 * playing in the background / PiP / notification while the WebView shell is gone.
 */
@UnstableApi
class PlayerService : androidx.media3.session.MediaSessionService() {

    private var session: MediaSession? = null
    private lateinit var exo: ExoPlayer
    private lateinit var dataSources: DefaultHttpDataSource.Factory

    override fun onCreate() {
        super.onCreate()
        val device = App.instance.device
        val weak = device.tier == DeviceTier.WEAK

        dataSources = DefaultHttpDataSource.Factory()
            .setUserAgent(UA)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(10_000)
            .setReadTimeoutMs(15_000)

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                if (weak) 15_000 else 30_000,
                if (weak) 30_000 else 60_000,
                if (weak) 1_000 else 2_500,
                if (weak) 2_000 else 5_000,
            )
            .setTargetBufferBytes(if (weak) 16 * 1024 * 1024 else 64 * 1024 * 1024)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        // Tier ceiling enforced at the player, so no resolver/UI bug can exceed it.
        val trackSelection = device
            .applyToTrackSelection(TrackSelectionParameters.Builder())
            .build()

        exo = ExoPlayer.Builder(this)
            .setLoadControl(loadControl)
            .build()
        exo.trackSelectionParameters = trackSelection

        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )

        session = MediaSession.Builder(this, exo)
            .setSessionActivity(openApp)
            .setCallback(object : MediaSession.Callback {
                override fun onConnect(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                ): MediaSession.ConnectionResult {
                    val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS
                        .buildUpon()
                        .add(SessionCommand(CMD_SET_STREAM, Bundle.EMPTY))
                        .add(SessionCommand(CMD_TOGGLE_FLOATING, Bundle.EMPTY))
                        .build()
                    return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                        .setAvailableSessionCommands(commands)
                        .build()
                }

                override fun onCustomCommand(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    customCommand: SessionCommand,
                    args: Bundle,
                ): ListenableFuture<SessionResult> {
                    when (customCommand.customAction) {
                        CMD_SET_STREAM -> {
                            setStream(args)
                            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                        }
                        CMD_TOGGLE_FLOATING -> {
                            startActivity(
                                Intent(this@PlayerService, PlayerActivity::class.java)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                        }
                    }
                    return super.onCustomCommand(session, controller, customCommand, args)
                }
            })
            .build()
    }

    private fun setStream(args: Bundle) {
        val videoUrl = args.getString(KEY_VIDEO_URL) ?: return
        val audioUrl = args.getString(KEY_AUDIO_URL)
        val title = args.getString(KEY_TITLE).orEmpty()
        val artist = args.getString(KEY_ARTIST).orEmpty()
        val artwork = args.getString(KEY_ARTWORK)
        val positionMs = args.getLong(KEY_POSITION, 0L)

        val metadata = MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(artist)
            .apply { if (!artwork.isNullOrBlank()) setArtworkUri(Uri.parse(artwork)) }
            .build()

        val videoItem = MediaItem.Builder()
            .setUri(videoUrl)
            .setMediaMetadata(metadata)
            .build()

        if (!audioUrl.isNullOrBlank() && audioUrl != videoUrl) {
            // Separate DASH video + audio: merge tracks instead of re-muxing.
            val videoSource: MediaSource = ProgressiveMediaSource.Factory(dataSources)
                .createMediaSource(videoItem)
            val audioSource: MediaSource = ProgressiveMediaSource.Factory(dataSources)
                .createMediaSource(MediaItem.fromUri(audioUrl))
            exo.setMediaSource(MergingMediaSource(videoSource, audioSource), positionMs)
        } else {
            exo.setMediaItem(videoItem, positionMs)
        }
        exo.prepare()
        exo.playWhenReady = true
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }

    companion object {
        const val CMD_SET_STREAM = "com.floattube.app.action.SET_STREAM"
        const val CMD_TOGGLE_FLOATING = "com.floattube.app.action.TOGGLE_FLOATING"

        const val KEY_VIDEO_URL = "videoUrl"
        const val KEY_AUDIO_URL = "audioUrl"
        const val KEY_TITLE = "title"
        const val KEY_ARTIST = "artist"
        const val KEY_ARTWORK = "artwork"
        const val KEY_POSITION = "position"
        const val KEY_VIDEO_ID = "videoId"

        private const val UA =
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/122.0.0.0 Mobile Safari/537.36"
    }
}
