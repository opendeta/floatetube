package com.floattube.app.extract

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import com.floattube.app.core.Diag
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Native InnerTube (youtubei/v1/player) resolver — Kotlin port of the original app's
 * X0/d + X0/e pipeline. Talks JSON directly, no Python, no WebView: ~200 ms and almost
 * no RAM, which is why it stays the primary engine on weak devices.
 *
 * The ANDROID_VR client is used first because it hands back plain `url` fields instead of
 * `signatureCipher`, so no JS player / nsig de-obfuscation is needed on-device.
 */
class InnerTubeExtractor(
    private val client: OkHttpClient = defaultClient(),
) : Extractor {

    override val name = "innertube"

    private class ClientCfg(
        val label: String,
        val key: String,
        val userAgent: String,
        val clientNameHeader: String,
        val client: JSONObject,
    )

    override suspend fun resolve(videoId: String, maxHeight: Int): StreamSet = withContext(Dispatchers.IO) {
        var last: Throwable? = null
        for (cfg in clients()) {
            try {
                val json = playerResponse(cfg, videoId)
                val status = json.optJSONObject("playabilityStatus")
                val state = status?.optString("status").orEmpty()
                if (!state.equals("OK", ignoreCase = true)) {
                    val reason = status?.optString("reason").orEmpty().ifBlank { state.ifBlank { "unknown" } }
                    throw ExtractorException("playability=$reason")
                }
                val set = parse(json, videoId, maxHeight, cfg.label)
                Log.i(TAG, "${cfg.label}: $videoId -> ${set.describe()}")
                return@withContext set
            } catch (t: Throwable) {
                last = t
                Log.w(TAG, "${cfg.label} failed for $videoId: ${t.message}")
                Diag.info("innertube/${cfg.label} failed: ${t.message}")
            }
        }
        throw ExtractorException("InnerTube could not resolve $videoId (${last?.message})", last)
    }

    private fun playerResponse(cfg: ClientCfg, videoId: String): JSONObject {
        val body = JSONObject()
            .put("videoId", videoId)
            .put("context", JSONObject()
                .put("client", cfg.client)
                .put("user", JSONObject().put("lockedSafetyMode", false))
                .put("request", JSONObject().put("useSsl", true)))
            .put("contentCheckOk", true)
            .put("racyCheckOk", true)
            .put("playbackContext", JSONObject()
                .put("contentPlaybackContext", JSONObject().put("html5Preference", "HTML5_PREF_WANTS")))

        val req = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/player?key=${cfg.key}&prettyPrint=false")
            .post(body.toString().toRequestBody(JSON))
            .header("User-Agent", cfg.userAgent)
            .header("Content-Type", "application/json")
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("X-Youtube-Client-Name", cfg.clientNameHeader)
            .header("X-Youtube-Client-Version", cfg.client.optString("clientVersion"))
            .build()

        client.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful || text.isBlank()) {
                throw ExtractorException("HTTP ${resp.code} / ${text.length} bytes")
            }
            return JSONObject(text)
        }
    }

    private fun parse(json: JSONObject, videoId: String, maxHeight: Int, label: String): StreamSet {
        val details = json.optJSONObject("videoDetails")
        val title = details?.optString("title").orEmpty()
        val durationMs = (details?.optInt("lengthSeconds", 0) ?: 0) * 1000L

        val streaming = json.optJSONObject("streamingData")
            ?: throw ExtractorException("no streamingData")

        val all = mutableListOf<Stream>()
        collect(streaming.optJSONArray("adaptiveFormats"), all)
        collect(streaming.optJSONArray("formats"), all)

        if (all.isEmpty()) {
            val sabr = streaming.has("serverAbrStreamingUrl")
            throw ExtractorException(
                if (sabr) "SABR-only response (no per-format urls)"
                else "0 usable streams",
            )
        }

        val videos = all.filter { it.isVideoOnly && it.height in 1..maxHeight }
        val audios = all.filter { it.isAudioOnly }
        val muxed = all.filter { it.isMuxed && it.height in 1..maxHeight }

        val bestMuxed = muxed.sortedWith(compareBy({ if (it.mime.contains("mp4")) 0 else 1 }, { -it.height })).firstOrNull()
        val bestVideo = videos.sortedWith(compareBy({ if (it.vcodec.startsWith("avc")) 0 else 1 }, { -it.height })).firstOrNull()
        val bestAudio = audios.sortedWith(compareBy({ if (it.mime.contains("mp4")) 0 else 1 }, { -it.bitrate })).firstOrNull()

        // Prefer a single muxed stream (one decoder = lowest RAM) *only* when it is at least as
        // tall as the best video-only stream. Otherwise merging wins, so strong devices are not
        // silently pinned to 360p just because itag 18 exists.
        val useMuxed = bestMuxed != null && (bestVideo == null || bestMuxed.height >= bestVideo.height)

        return StreamSet(
            videoId = videoId,
            title = title,
            durationMs = durationMs,
            muxed = if (useMuxed) bestMuxed else null,
            video = if (useMuxed) null else bestVideo,
            // keep the audio track even when a muxed stream wins, so "Audio only" can play
            // just the audio track and never decode video on a weak device
            audio = bestAudio,
            source = "innertube/$label",
        )
    }

    private fun collect(arr: JSONArray?, out: MutableList<Stream>) {
        if (arr == null) return
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val url = o.optString("url")
            // A signatureCipher stream needs the JS player; VR/Android clients give plain urls.
            if (url.isBlank()) continue

            val mime = o.optString("mimeType")
            val height = o.optInt("height", 0)
            val codecs = codecsOf(mime)

            // Codec fields are often absent on ANDROID_VR; mimeType is the reliable signal.
            val kind = when {
                mime.startsWith("audio/") -> StreamKind.AUDIO
                codecs.count { isAudioCodec(it) } >= 1 && codecs.count { isVideoCodec(it) } >= 1 -> StreamKind.MUXED
                codecs.count { isAudioCodec(it) } >= 1 && height <= 0 -> StreamKind.AUDIO
                else -> StreamKind.VIDEO
            }
            val vcodec = codecs.firstOrNull { isVideoCodec(it) }
                ?: o.optString("vcodec").takeIf { it.isNotBlank() && it != "none" }
                ?: if (kind == StreamKind.AUDIO) "none" else "unknown"
            val acodec = codecs.firstOrNull { isAudioCodec(it) }
                ?: o.optString("acodec").takeIf { it.isNotBlank() && it != "none" }
                ?: if (kind == StreamKind.VIDEO) "none" else "unknown"

            out += Stream(
                url = url,
                kind = kind,
                height = height,
                mime = mime,
                vcodec = vcodec,
                acodec = acodec,
                bitrate = o.optInt("bitrate", 0),
                itag = o.optInt("itag", 0),
                contentLength = o.optString("contentLength").toLongOrNull() ?: 0L,
            )
        }
    }

    private fun clients(): List<ClientCfg> = listOf(vrClient(), iosClient(), androidClient())

    private fun vrClient(): ClientCfg {
        val version = "1.61.48"
        val ua = "com.google.android.apps.youtube.vr.oculus/$version (Linux; U; Android 12; GB) gzip"
        val json = JSONObject()
            .put("clientName", "ANDROID_VR")
            .put("clientVersion", version)
            .put("deviceMake", "Oculus")
            .put("deviceModel", "Quest 3")
            .put("androidSdkVersion", 32)
            .put("osName", "Android")
            .put("osVersion", "12")
            .put("userAgent", ua)
            .put("hl", "en")
            .put("gl", "US")
            .put("timeZone", "UTC")
            .put("utcOffsetMinutes", 0)
        return ClientCfg("vr", INNERTUBE_KEY, ua, "28", json)
    }

    /** IOS still hands back plain urls and is a good third opinion when VR is throttled. */
    private fun iosClient(): ClientCfg {
        val version = "19.45.4"
        val ua = "com.google.ios.youtube/$version (iPhone16,2; U; CPU iOS 18_1_0 like Mac OS X;)"
        val json = JSONObject()
            .put("clientName", "IOS")
            .put("clientVersion", version)
            .put("deviceMake", "Apple")
            .put("deviceModel", "iPhone16,2")
            .put("osName", "iPhone")
            .put("osVersion", "18.1.0.22B83")
            .put("userAgent", ua)
            .put("hl", "en")
            .put("gl", "US")
            .put("timeZone", "UTC")
            .put("utcOffsetMinutes", 0)
        return ClientCfg("ios", INNERTUBE_KEY, ua, "5", json)
    }

    private fun androidClient(): ClientCfg {
        val version = "19.44.38"
        val ua = "com.google.android.youtube/$version (Linux; U; Android 12; GB) gzip"
        val json = JSONObject()
            .put("clientName", "ANDROID")
            .put("clientVersion", version)
            .put("androidSdkVersion", 32)
            .put("osName", "Android")
            .put("osVersion", "12")
            .put("userAgent", ua)
            .put("hl", "en")
            .put("gl", "US")
            .put("timeZone", "UTC")
            .put("utcOffsetMinutes", 0)
        return ClientCfg("android", INNERTUBE_KEY, ua, "3", json)
    }

    companion object {
        private const val TAG = "FloatTube/InnerTube"
        private const val INNERTUBE_KEY = "AIzaSyA8eiZmM1FaDVjRy-df2KTyQ_vz_yYM39w"
        private val JSON = "application/json; charset=utf-8".toMediaType()

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}
