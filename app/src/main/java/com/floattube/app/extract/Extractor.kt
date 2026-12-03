package com.floattube.app.extract

/**
 * What a resolved stream actually is. Derived from mimeType when the client omits
 * vcodec/acodec — ANDROID_VR responses carry codec info only inside `mimeType`, e.g.
 *   video/mp4; codecs="avc1.42001E, mp4a.40.2"   -> MUXED
 *   video/mp4; codecs="avc1.4D401F"              -> VIDEO
 *   audio/mp4                                    -> AUDIO
 */
enum class StreamKind { VIDEO, AUDIO, MUXED }

data class Stream(
    val url: String,
    val kind: StreamKind,
    val width: Int,
    val height: Int,
    val mime: String,
    val vcodec: String,
    val acodec: String,
    val bitrate: Int,
    val itag: Int,
    val contentLength: Long,
) {
    /**
     * Quality axis for the device cap. YouTube labels a *portrait* video by its SHORT side:
     * a "360p" Short is 360x640, so its height (640) must not be compared against a 360 cap.
     */
    val quality: Int
        get() = when {
            width > 0 && height > 0 -> minOf(width, height)
            height > 0 -> height
            else -> 0
        }

    val isPortrait: Boolean get() = width > 0 && height > width

    val isAudioOnly: Boolean get() = kind == StreamKind.AUDIO
    val isMuxed: Boolean get() = kind == StreamKind.MUXED
    val isVideoOnly: Boolean get() = kind == StreamKind.VIDEO
    val hasVideo: Boolean get() = kind != StreamKind.AUDIO
}

/** Result of a resolve: either a muxed stream, or a video+audio pair needing a merge. */
data class StreamSet(
    val videoId: String,
    val title: String,
    val durationMs: Long,
    val muxed: Stream?,
    val video: Stream?,
    val audio: Stream?,
    val source: String,
) {
    val playable: Boolean get() = muxed != null || video != null

    fun describe(): String {
        val s = muxed ?: video
        val shape = when {
            s == null -> ""
            s.isPortrait -> " portrait ${s.width}x${s.height}"
            else -> " ${s.width}x${s.height}"
        }
        return when {
            muxed != null -> "${muxed.quality}p muxed$shape · $source"
            video != null && audio != null -> "${video.quality}p + audio$shape · $source"
            video != null -> "${video.quality}p (no audio)$shape · $source"
            else -> "nothing playable"
        }
    }
}

class ExtractorException(message: String, cause: Throwable? = null) : Exception(message, cause)

interface Extractor {
    val name: String
    /** Resolve [videoId], never selecting video above [maxHeight] (device-tier ceiling). */
    suspend fun resolve(videoId: String, maxHeight: Int): StreamSet
}

/** Parses the codecs list out of a mimeType string. */
internal fun codecsOf(mime: String): List<String> {
    val start = mime.indexOf("codecs=\"")
    if (start < 0) return emptyList()
    val valueStart = start + 8
    val end = mime.indexOf('"', valueStart)
    if (end < 0) return emptyList()
    return mime.substring(valueStart, end)
        .split(',')
        .map { it.trim() }
        .filter { it.isNotEmpty() }
}

internal fun isAudioCodec(c: String) =
    c.startsWith("mp4a") || c.startsWith("opus") || c.startsWith("vorbis") ||
        c.startsWith("ac-3") || c.startsWith("ec-3") || c.startsWith("flac")

internal fun isVideoCodec(c: String) =
    c.startsWith("avc") || c.startsWith("vp") || c.startsWith("av01") ||
        c.startsWith("hev") || c.startsWith("hvc") || c.startsWith("dvh")
