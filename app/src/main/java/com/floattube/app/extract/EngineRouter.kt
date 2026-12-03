package com.floattube.app.extract

import android.content.Context
import android.util.Log
import com.floattube.app.App
import com.floattube.app.prefs.EngineMode
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * AUTO (default): InnerTube first — fast and cheap — then yt-dlp when it fails
 * (403/410, bot check, empty streamingData, age gating, missing streams).
 * FAST: InnerTube only.  ROBUST: yt-dlp only.
 */
class EngineRouter(context: Context) {

    private val appContext = context.applicationContext
    private val innerTube by lazy { InnerTubeExtractor() }
    private val boom by lazy { BoomExtractor(appContext) }

    /** One extraction at a time keeps a 2 GB device from running two Pythons at once. */
    private val gate = Mutex()

    private val settings get() = App.instance.settings

    suspend fun resolve(videoId: String, maxHeight: Int): StreamSet = gate.withLock {
        val mode = settings.engine
        return when (mode) {
            EngineMode.FAST -> innerTube.resolve(videoId, maxHeight)
            EngineMode.ROBUST -> boom.resolve(videoId, maxHeight)
            EngineMode.AUTO -> try {
                innerTube.resolve(videoId, maxHeight)
            } catch (t: Throwable) {
                Log.w(TAG, "innertube failed (${t.message}); falling back to yt-dlp")
                boom.resolve(videoId, maxHeight)
            }
        }
    }

    /** Force a specific engine regardless of settings (used by the "try again" action). */
    suspend fun resolveWith(mode: EngineMode, videoId: String, maxHeight: Int): StreamSet = gate.withLock {
        when (mode) {
            EngineMode.FAST -> innerTube.resolve(videoId, maxHeight)
            EngineMode.ROBUST -> boom.resolve(videoId, maxHeight)
            EngineMode.AUTO -> resolveInternal(videoId, maxHeight)
        }
    }

    private suspend fun resolveInternal(videoId: String, maxHeight: Int): StreamSet = try {
        innerTube.resolve(videoId, maxHeight)
    } catch (t: Throwable) {
        boom.resolve(videoId, maxHeight)
    }

    companion object {
        private const val TAG = "FloatTube/Engines"
    }
}
