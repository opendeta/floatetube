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
    val height: Int,
    val mime: String,
    val vcodec: String,
    val acodec: String,
    val bitrate: Int,
    val itag: Int,
    val contentLength: Long,
) {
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

    fun describe(): String = when {
        muxed != null -> "${muxed.height}p muxed · $source"
        video != null && audio != null -> "${video.height}p + audio · $source"
        video != null -> "${video.height}p (no audio) · $source"
        else -> "nothing playable"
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
