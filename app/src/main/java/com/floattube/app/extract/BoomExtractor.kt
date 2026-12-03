package com.floattube.app.extract

import android.content.Context
import android.util.Log
import com.farimarwat.commons.VideoFormat
import com.farimarwat.commons.VideoInfo
import com.farimarwat.commons.YoutubeDLRequest
import com.farimarwat.library.YoutubeDL
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * Robust engine: runs yt-dlp on device through youtubedl-boom-lite (python + lite ffmpeg).
 *
 * Costs ~1.5-3 s cold and ~60-100 MB RSS, so it is the *fallback* engine, never the default,
 * and it is initialized lazily on first use (not in Application.onCreate) to keep weak devices
 * responsive at startup.
 */
class BoomExtractor(private val context: Context) : Extractor {

    override val name = "yt-dlp"

    private val initMutex = Mutex()

    @Volatile
    private var ready = false

    private suspend fun ensureReady() = initMutex.withLock {
        if (ready) return@withLock
        withTimeout(90_000) {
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
        ready = true
        Log.i(TAG, "yt-dlp ready: ${runCatching { YoutubeDL.version(context) }.getOrDefault("?")}")
    }

    override suspend fun resolve(videoId: String, maxHeight: Int): StreamSet {
        ensureReady()
        val info = withContext(Dispatchers.IO) {
            withTimeout(60_000) {
                val deferred = CompletableDeferred<VideoInfo>()
                val request = YoutubeDLRequest("https://www.youtube.com/watch?v=$videoId")
                    .addOption("--no-playlist")
                    .addOption("--no-warnings")
                    .addOption("--no-progress")
                YoutubeDL.getInfo(
                    request,
                    onSuccess = { deferred.complete(it) },
                    onError = { deferred.completeExceptionally(it) },
                )
                deferred.await()
            }
        }

        val formats = info.formats ?: arrayListOf()
        if (formats.isEmpty()) throw ExtractorException("yt-dlp returned 0 formats")

        fun usable(f: VideoFormat) = !f.url.isNullOrBlank()
        fun audioOnly(f: VideoFormat) = f.acodec != "none" && (f.vcodec == "none" || f.height <= 0)
        fun videoOnly(f: VideoFormat) = f.vcodec != "none" && f.acodec == "none" && f.height > 0
        fun muxed(f: VideoFormat) = f.vcodec != "none" && f.acodec != "none" && f.height > 0

        fun toStream(f: VideoFormat) = Stream(
            url = f.url.orEmpty(),
            kind = when {
                (f.vcodec ?: "none") != "none" && (f.acodec ?: "none") != "none" -> StreamKind.MUXED
                f.height > 0 -> StreamKind.VIDEO
                else -> StreamKind.AUDIO
            },
            height = f.height,
            mime = if (f.ext == "webm") "video/webm" else "video/mp4",
            vcodec = f.vcodec ?: "none",
            acodec = f.acodec ?: "none",
            bitrate = f.tbr,
            itag = f.formatId?.toIntOrNull() ?: 0,
            contentLength = if (f.fileSize > 0) f.fileSize else f.fileSizeApproximate,
        )

        val inBudget = formats.filter { usable(it) && it.height in 1..maxHeight }

        val bestMuxed = inBudget.filter { muxed(it) }
            .sortedWith(compareBy({ if (it.ext == "mp4") 0 else 1 }, { -it.height }))
            .firstOrNull()

        val bestVideo = inBudget.filter { videoOnly(it) }
            .sortedWith(compareBy({ if (it.ext == "mp4") 0 else 1 }, { -it.height }))
            .firstOrNull()

        val bestAudio = formats.filter { usable(it) && audioOnly(it) }
            .sortedWith(compareBy({ if (it.ext == "m4a" || it.ext == "mp4") 0 else 1 }, { -it.tbr }))
            .firstOrNull()

        if (bestMuxed == null && bestVideo == null) {
            throw ExtractorException("no format within ${maxHeight}p (yt-dlp offered ${formats.size})")
        }

        val useMuxed = bestMuxed != null && (bestVideo == null || bestMuxed.height >= bestVideo.height)

        return StreamSet(
            videoId = videoId,
            title = info.title.orEmpty(),
            durationMs = (info.duration.toLong() * 1000L),
            muxed = if (useMuxed) bestMuxed?.let(::toStream) else null,
            video = if (useMuxed) null else bestVideo?.let(::toStream),
            audio = if (useMuxed) null else bestAudio?.let(::toStream),
            source = "yt-dlp",
        )
    }

    companion object {
        private const val TAG = "FloatTube/Boom"
    }
}
