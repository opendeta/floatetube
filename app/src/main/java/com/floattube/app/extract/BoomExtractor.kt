package com.floattube.app.extract

import android.content.Context
import android.util.Log
import com.farimarwat.commons.VideoFormat
import com.farimarwat.commons.VideoInfo
import com.farimarwat.commons.YoutubeDLRequest
import com.farimarwat.library.YoutubeDL
import com.floattube.app.App
import com.floattube.app.core.DeviceTier
import com.floattube.app.core.Diag
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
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

    override suspend fun resolve(videoId: String, maxHeight: Int): StreamSet {
        YtDlp.ensureReady(context)
        val weak = App.instance.device.tier == DeviceTier.WEAK

        // On a weak device yt-dlp's default client list walks web -> bot check -> ... and took
        // ~59 s on a 1 GB phone. Forcing android_vr returns a single 360p muxed format in <1 s,
        // which is exactly what a 360p-capped device wants. Strong devices keep the full list.
        var info = fetch(videoId, forceFastClient = weak)
        var formats = info.formats ?: arrayListOf()
        if (formats.isEmpty() && weak) {
            Diag.info("android_vr gave 0 formats, retrying with default clients")
            info = fetch(videoId, forceFastClient = false)
            formats = info.formats ?: arrayListOf()
        }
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
            width = f.width,
            height = f.height,
            mime = if (f.ext == "webm") "video/webm" else "video/mp4",
            vcodec = f.vcodec ?: "none",
            acodec = f.acodec ?: "none",
            bitrate = f.tbr,
            itag = f.formatId?.toIntOrNull() ?: 0,
            contentLength = if (f.fileSize > 0) f.fileSize else f.fileSizeApproximate,
        )

        fun quality(f: VideoFormat): Int = when {
            f.width > 0 && f.height > 0 -> minOf(f.width, f.height)
            else -> f.height
        }

        val inBudget = formats.filter { usable(it) && quality(it) in 1..maxHeight }

        val bestMuxed = inBudget.filter { muxed(it) }
            .sortedWith(compareBy({ if (it.ext == "mp4") 0 else 1 }, { -quality(it) }))
            .firstOrNull()

        val bestVideo = inBudget.filter { videoOnly(it) }
            .sortedWith(compareBy({ if (it.ext == "mp4") 0 else 1 }, { -quality(it) }))
            .firstOrNull()

        val bestAudio = formats.filter { usable(it) && audioOnly(it) }
            .sortedWith(compareBy({ if (it.ext == "m4a" || it.ext == "mp4") 0 else 1 }, { -it.tbr }))
            .firstOrNull()

        if (bestMuxed == null && bestVideo == null) {
            val seen = formats.joinToString { "${it.width}x${it.height}" }.take(120)
            throw ExtractorException("no format within ${maxHeight}p (yt-dlp offered ${formats.size}: $seen)")
        }

        val useMuxed = bestMuxed != null && (bestVideo == null || quality(bestMuxed) >= quality(bestVideo))

        return StreamSet(
            videoId = videoId,
            title = info.title.orEmpty(),
            durationMs = (info.duration.toLong() * 1000L),
            muxed = if (useMuxed) bestMuxed?.let(::toStream) else null,
            video = if (useMuxed) null else bestVideo?.let(::toStream),
            audio = bestAudio?.let(::toStream),
            source = "yt-dlp",
        )
    }

    private suspend fun fetch(videoId: String, forceFastClient: Boolean): VideoInfo =
        withContext(Dispatchers.IO) {
            withTimeout(90_000) {
                val deferred = CompletableDeferred<VideoInfo>()
                val request = YoutubeDLRequest("https://www.youtube.com/watch?v=$videoId")
                    .addOption("--no-playlist")
                    .addOption("--no-warnings")
                    .addOption("--no-progress")
                    .addOption("--retries", 1)
                    .addOption("--fragment-retries", 1)
                    .addOption("--socket-timeout", 10)
                if (forceFastClient) {
                    request.addOption("--extractor-args", "youtube:player_client=android_vr")
                }
                YoutubeDL.getInfo(
                    request,
                    onSuccess = { deferred.complete(it) },
                    onError = { deferred.completeExceptionally(it) },
                )
                deferred.await()
            }
        }

    companion object {
        private const val TAG = "FloatTube/Boom"
    }
}
