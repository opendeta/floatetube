package com.floattube.app.player

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.ComponentName
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.PlayerView
import com.floattube.app.R
import com.google.common.util.concurrent.ListenableFuture

/** Playback screen; hands off to PiP on leave so audio/video keeps running. */
@UnstableApi
class PlayerActivity : Activity() {

    private lateinit var playerView: PlayerView
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = FrameLayout(this)
        root.setBackgroundColor(0xFF000000.toInt())
        playerView = PlayerView(this).apply {
            useController = true
            setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        root.addView(playerView)
        setContentView(root)

        connectController()
        maybeEnterPipOnStart()
    }

    private fun connectController() {
        val token = SessionToken(this, ComponentName(this, PlayerService::class.java))
        controllerFuture = MediaController.Builder(this, token).buildAsync().also { future ->
            future.addListener({
                runCatching {
                    controller = future.get()
                    playerView.player = controller
                }
            }, ContextCompat.getMainExecutor(this))
        }
    }

    private fun maybeEnterPipOnStart() {
        // Launched straight into PiP by the "floating" action.
        if (intent?.getBooleanExtra(EXTRA_START_PIP, false) == true) {
            enterPip()
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (com.floattube.app.App.instance.settings.autoPip) enterPip()
    }

    private fun enterPip() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE).not()) return
        val builder = PictureInPictureParams.Builder()
        val h = controller?.videoSize?.height ?: 0
        val w = controller?.videoSize?.width ?: 0
        if (h > 0 && w > 0) builder.setAspectRatio(Rational(w, h))
        runCatching { enterPictureInPictureMode(builder.build()) }
    }

    override fun onPictureInPictureModeChanged(
        isInPip: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPip, newConfig)
        playerView.useController = !isInPip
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
