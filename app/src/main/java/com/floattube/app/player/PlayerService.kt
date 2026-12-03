package com.floattube.app.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.floattube.app.App
import com.floattube.app.MainActivity
import com.floattube.app.core.DeviceTier
import com.floattube.app.core.Diag
import com.floattube.app.extract.Stream
import com.floattube.app.extract.StreamSet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Owns playback end to end. The Activity only sends a videoId: resolving happens *here*, so a
 * dropped MediaController connection or an unavailable custom command can never leave the player
 * empty (which is exactly what produced the black screen / 0:00 / endless spinner before).
 *
 * Playback attempts, in order of preference:
 *   AUDIO_ONLY (audio stream alone)  ->  MUXED (single decoder)  ->  MERGE (video+audio)
 *   -> VIDEO_ONLY (last resort, no sound but at least an image)
 * Each failure is reported through [Diag] instead of failing silently.
 */
@UnstableApi
class PlayerService : MediaSessionService() {

    private enum class Attempt { AUDIO_ONLY, MUXED, MERGE, VIDEO_ONLY }

    private var session: MediaSession? = null
    private lateinit var exo: ExoPlayer
    private lateinit var dataSources: DefaultHttpDataSource.Factory

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var resolveJob: Job? = null

    private var currentSet: StreamSet? = null
    private var pendingVideoId: String? = null
    private var foregroundPrepared = false
    private var currentAudioOnly = false
    private var attempt: Attempt? = null
    private var triedMerge = false

    override fun onCreate() {
        super.onCreate()
        val device = App.instance.device
        val weak = device.tier == DeviceTier.WEAK

        dataSources = DefaultHttpDataSource.Factory()
            .setUserAgent(UA)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(12_000)
            .setReadTimeoutMs(20_000)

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

        val trackSelection: TrackSelectionParameters = device
            .applyToTrackSelection(TrackSelectionParameters.Builder())
            .build()

        exo = ExoPlayer.Builder(this)
            .setLoadControl(loadControl)
            .build()
        exo.trackSelectionParameters = trackSelection
        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                val name = when (playbackState) {
                    Player.STATE_IDLE -> "IDLE"
                    Player.STATE_BUFFERING -> "BUFFERING"
                    Player.STATE_READY -> "READY"
                    Player.STATE_ENDED -> "ENDED"
                    else -> "?$playbackState"
                }
                Diag.info("player state=$name attempt=$attempt")
                if (playbackState == Player.STATE_READY) {
                    triedMerge = false
                    stopPreparingForeground()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                Diag.log("playback error [${error.errorCodeName}] ${error.message}")
                fallbackAfter(error)
            }
        })

        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        session = MediaSession.Builder(this, exo)
            .setSessionActivity(openApp)
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_PLAY) {
            val videoId = intent.getStringExtra(EXTRA_VIDEO_ID).orEmpty()
            val audioOnly = intent.getBooleanExtra(EXTRA_AUDIO_ONLY, false)
            val title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
            if (videoId.isNotBlank()) {
                // Foreground *before* the first await: on low-RAM 32-bit devices the OS reaps a
                // plain background service while we resolve, which cancelled the coroutine
                // ("StandaloneCoroutine was cancelled") and left the player empty.
                enterPreparingForeground(title)
                startPlayback(videoId, title, audioOnly)
            }
        } else if (intent?.action == ACTION_STOP) {
            exo.stop()
            stopSelf()
        }
        return super.onStartCommand(intent, flags, startId)
    }

    private fun startPlayback(videoId: String, title: String, audioOnly: Boolean) {
        if (pendingVideoId == videoId && resolveJob?.isActive == true) {
            Diag.info("already resolving $videoId, ignoring duplicate request")
            return
        }
        pendingVideoId = videoId
        resolveJob?.cancel()
        currentAudioOnly = audioOnly
        triedMerge = false
        attempt = null
        Diag.info("resolve $videoId (audioOnly=$audioOnly)")

        resolveJob = scope.launch {
            val device = App.instance.device
            val settings = App.instance.settings
            val cap = minOf(device.maxHeight, settings.maxQuality)
            try {
                val set = withContext(Dispatchers.IO) {
                    App.instance.engines.resolve(videoId, cap)
                }
                Diag.info("resolved: ${set.describe()}")
                currentSet = set
                if (!set.playable) {
                    Diag.log("no playable stream: ${set.describe()}")
                    return@launch
                }
                playBest(set, audioOnly)
            } catch (c: CancellationException) {
                // Superseded by a newer request, or the service is going away: not an error.
                Diag.info("resolve cancelled for $videoId")
            } catch (t: Throwable) {
                Diag.log("resolve failed: ${t.message}")
                stopPreparingForeground()
            } finally {
                if (pendingVideoId == videoId) pendingVideoId = null
            }
        }
    }

    private fun playBest(set: StreamSet, audioOnly: Boolean) {
        val first = when {
            audioOnly && set.audio != null -> Attempt.AUDIO_ONLY
            set.muxed != null -> Attempt.MUXED
            set.video != null && set.audio != null -> Attempt.MERGE
            set.video != null -> Attempt.VIDEO_ONLY
            else -> Attempt.AUDIO_ONLY
        }
        play(set, first)
    }

    private fun play(set: StreamSet, which: Attempt) {
        attempt = which
        Diag.info("attempt=$which")
        when (which) {
            Attempt.AUDIO_ONLY -> {
                val audio = set.audio ?: run { fallbackFrom(which); return }
                exo.setMediaItem(item(audio, set, "audio"))
            }
            Attempt.MUXED -> {
                val muxed = set.muxed ?: run { fallbackFrom(which); return }
                exo.setMediaItem(item(muxed, set, "video"))
            }
            Attempt.MERGE -> {
                val video = set.video ?: run { fallbackFrom(which); return }
                val audio = set.audio ?: run { fallbackFrom(which); return }
                triedMerge = true
                val v: MediaSource = ProgressiveMediaSource.Factory(dataSources)
                    .createMediaSource(item(video, set, "video"))
                val a: MediaSource = ProgressiveMediaSource.Factory(dataSources)
                    .createMediaSource(MediaItem.fromUri(audio.url))
                exo.setMediaSource(MergingMediaSource(v, a))
            }
            Attempt.VIDEO_ONLY -> {
                val video = set.video ?: set.muxed ?: run { Diag.log("nothing to play"); return }
                exo.setMediaItem(item(video, set, "video (no audio)"))
            }
        }
        exo.prepare()
        exo.playWhenReady = true
    }

    /** After a hard failure, walk down the ladder once instead of dying silently. */
    private fun fallbackAfter(error: PlaybackException) {
        val set = currentSet ?: return
        val next = when (attempt) {
            Attempt.AUDIO_ONLY -> if (set.muxed != null) Attempt.MUXED else Attempt.MERGE
            Attempt.MERGE -> if (set.muxed != null) Attempt.MUXED else Attempt.VIDEO_ONLY
            Attempt.MUXED -> if (set.video != null) Attempt.VIDEO_ONLY else null
            Attempt.VIDEO_ONLY -> null
            null -> null
        }
        if (next == null) {
            Diag.log("giving up: ${error.errorCodeName} — ${error.message}")
            return
        }
        Diag.info("falling back to $next after ${error.errorCodeName}")
        play(set, next)
    }

    private fun fallbackFrom(which: Attempt) {
        val set = currentSet ?: return
        val next = when (which) {
            Attempt.AUDIO_ONLY -> if (set.muxed != null) Attempt.MUXED else Attempt.MERGE
            Attempt.MUXED -> if (set.video != null && set.audio != null) Attempt.MERGE else Attempt.VIDEO_ONLY
            Attempt.MERGE -> if (set.video != null) Attempt.VIDEO_ONLY else null
            Attempt.VIDEO_ONLY -> null
        }
        if (next != null) play(set, next) else Diag.log("nothing playable for $which")
    }

    private fun item(stream: Stream, set: StreamSet, label: String): MediaItem =
        MediaItem.Builder()
            .setUri(stream.url)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(set.title.ifBlank { "FloatTube" })
                    .setArtist("${set.source} · $label")
                    .build(),
            )
            .build()

    private fun enterPreparingForeground(title: String) {
        if (foregroundPrepared) return
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_PREP, "Preparing playback", NotificationManager.IMPORTANCE_LOW),
            )
        }
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_PREP)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title.ifBlank { "FloatTube" })
            .setContentText("Resolving stream…")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            // visibly ticking, so a slow yt-dlp resolve never looks like a dead spinner
            .setUsesChronometer(true)
            .setWhen(System.currentTimeMillis())
            .build()
        runCatching { startForeground(NOTIF_PREP, notification) }
            .onFailure { Diag.info("startForeground failed: ${it.message}") }
        foregroundPrepared = true
    }

    private fun stopPreparingForeground() {
        if (!foregroundPrepared) return
        foregroundPrepared = false
        // MediaSessionService posts its own media notification when playback starts; if we fail
        // before that, drop ours and let the service stop.
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        if (resolveJob?.isActive == true) Diag.info("service destroyed during resolve")
        resolveJob?.cancel()
        scope.cancel()
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }

    companion object {
        const val ACTION_PLAY = "com.floattube.app.action.PLAY"
        const val ACTION_STOP = "com.floattube.app.action.STOP"
        const val EXTRA_VIDEO_ID = "videoId"
        const val EXTRA_TITLE = "title"
        const val EXTRA_AUDIO_ONLY = "audioOnly"

        private const val CHANNEL_PREP = "floattube_preparing"
        private const val NOTIF_PREP = 1001

        private const val UA =
            "com.google.android.apps.youtube.vr.oculus/1.61.48 (Linux; U; Android 12; GB) gzip"

        fun intent(context: Context, videoId: String, title: String, audioOnly: Boolean): Intent =
            Intent(context, PlayerService::class.java)
                .setAction(ACTION_PLAY)
                .putExtra(EXTRA_VIDEO_ID, videoId)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_AUDIO_ONLY, audioOnly)
    }
}
