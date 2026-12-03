package com.floattube.app.extract

import android.content.Context
import android.util.Log
import com.farimarwat.library.YoutubeDL
import com.floattube.app.core.Diag
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout

/**
 * Single owner of the yt-dlp runtime (python + lite ffmpeg). Initialisation is expensive
 * (~1.5-3 s, ~60-100 MB) and must never happen twice, so every caller goes through here.
 */
object YtDlp {

    private const val TAG = "FloatTube/YtDlp"
    private val mutex = Mutex()

    @Volatile
    private var ready = false

    @Volatile
    var version: String = "?"
        private set

    suspend fun ensureReady(context: Context) {
        if (ready) return
        mutex.withLock {
            if (ready) return
            Diag.info("initialising yt-dlp (python + lite ffmpeg)")
            withTimeout(120_000) {
                val done = CompletableDeferred<Unit>()
                YoutubeDL.init(
                    appContext = context.applicationContext,
                    withFfmpeg = true,
                    withAria2c = false,
                    onSuccess = { done.complete(Unit) },
                    onError = { done.completeExceptionally(it) },
                )
                done.await()
            }
            version = runCatching { YoutubeDL.version(context) }.getOrNull() ?: "?"
            ready = true
            Log.i(TAG, "yt-dlp ready: $version")
            Diag.info("yt-dlp ready: $version")
        }
    }

    fun isReady(): Boolean = ready
}
