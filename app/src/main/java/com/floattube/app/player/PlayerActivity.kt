package com.floattube.app.player

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.PlayerView
import com.floattube.app.core.Diag
import com.google.common.util.concurrent.ListenableFuture

/**
 * Playback screen. Shows an on-screen status/error line, because a silent black screen with
 * "0:00" is impossible to diagnose from the user's side.
 */
@OptIn(UnstableApi::class)
class PlayerActivity : Activity() {

    private lateinit var playerView: PlayerView
    private lateinit var statusView: TextView

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null

    private val diagListener: (String) -> Unit = { msg ->
        runOnUiThread {
            statusView.text = msg
            statusView.visibility = TextView.VISIBLE
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val dp = { v: Int ->
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
        }

        val root = FrameLayout(this).apply { setBackgroundColor(0xFF000000.toInt()) }

        playerView = PlayerView(this).apply {
            useController = true
            setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        root.addView(playerView)

        statusView = TextView(this).apply {
            setTextColor(0xFFFFD166.toInt())
            textSize = 12f
            setPadding(dp(12), dp(8), dp(12), dp(8))
            text = "Connecting to player…"
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { gravity = Gravity.BOTTOM }
        }
        root.addView(statusView)

        setContentView(root)
        connectController()
        if (intent?.getBooleanExtra(EXTRA_START_PIP, false) == true) enterPip()
    }

    private fun connectController() {
        val token = SessionToken(this, ComponentName(this, PlayerService::class.java))
        controllerFuture = MediaController.Builder(this, token).buildAsync().also { future ->
            future.addListener({
                runCatching {
                    val c = future.get()
                    controller = c
                    playerView.player = c
                    c.addListener(object : Player.Listener {
                        override fun onPlaybackStateChanged(state: Int) {
                            statusView.text = when (state) {
                                Player.STATE_IDLE -> "Player idle (no stream loaded)"
                                Player.STATE_BUFFERING -> "Buffering…"
                                Player.STATE_READY -> if (c.isPlaying) "" else "Ready — press play"
                                Player.STATE_ENDED -> "Finished"
                                else -> ""
                            }
                            statusView.visibility =
                                if (statusView.text.isNullOrBlank()) TextView.GONE else TextView.VISIBLE
                        }

                        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                            statusView.visibility = TextView.VISIBLE
                            statusView.text = "Playback error: ${error.errorCodeName} — ${error.message}"
                        }
                    })
                }.onFailure {
                    statusView.text = "Could not connect to player: ${it.message}"
                }
            }, ContextCompat.getMainExecutor(this))
        }
    }

    override fun onStart() {
        super.onStart()
        Diag.addListener(diagListener)
    }

    override fun onStop() {
        Diag.removeListener(diagListener)
        super.onStop()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (com.floattube.app.App.instance.settings.autoPip) enterPip()
    }

    private fun enterPip() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
        val builder = PictureInPictureParams.Builder()
        val h = controller?.videoSize?.height ?: 0
        val w = controller?.videoSize?.width ?: 0
        if (h > 0 && w > 0) builder.setAspectRatio(Rational(w, h))
        runCatching { enterPictureInPictureMode(builder.build()) }
    }

    override fun onPictureInPictureModeChanged(isInPip: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPip, newConfig)
        playerView.useController = !isInPip
        statusView.visibility = if (isInPip) TextView.GONE else TextView.VISIBLE
    }

    override fun onDestroy() {
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        controller = null
        playerView.player = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_START_PIP = "startPip"

        fun intent(context: Context, startPip: Boolean): android.content.Intent =
            android.content.Intent(context, PlayerActivity::class.java)
                .putExtra(EXTRA_START_PIP, startPip)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
