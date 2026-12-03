package com.floattube.app.download

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import com.farimarwat.commons.YoutubeDLRequest
import com.farimarwat.library.YoutubeDL
import com.floattube.app.core.Diag
import com.floattube.app.extract.YtDlp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File

data class DownloadProgress(
    val percent: Float,
    val etaSeconds: Long,
    val line: String,
) {
    fun describe(): String = when {
        percent >= 0f && etaSeconds > 0 -> "${percent.toInt()}% · ETA ${etaSeconds}s"
        percent >= 0f -> "${percent.toInt()}%"
        else -> line.take(60).ifBlank { "starting…" }
    }
}

/**
 * Real downloads: yt-dlp fetches best video + best audio (capped by the device tier) and the
 * bundled lite ffmpeg merges them into one mp4, which is then published to Movies/FloatTube.
 */
class Downloader(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var job: Job? = null

    @Volatile
    private var processId: String? = null

    @Volatile
    var isRunning: Boolean = false
        private set

    val outputDir: File get() = File(context.filesDir, "downloads").apply { mkdirs() }

    fun cancel() {
        Diag.info("download cancel requested")
        processId?.let { runCatching { YoutubeDL.destroyProcessById(it) } }
        job?.cancel()
        isRunning = false
    }

    /** yt-dlp format string honouring the tier ceiling. */
    private fun formatSelector(maxHeight: Int): String =
        "bv*[height<=$maxHeight][ext=mp4]+ba[ext=m4a]/b[height<=$maxHeight][ext=mp4]/" +
            "bv*[height<=$maxHeight]+ba/b[height<=$maxHeight]/b"

    fun start(
        videoId: String,
        maxHeight: Int,
        onProgress: (DownloadProgress) -> Unit,
        onDone: (file: File, uri: Uri?) -> Unit,
        onError: (Throwable) -> Unit,
    ) {
        if (isRunning) {
            onError(IllegalStateException("a download is already running"))
            return
        }
        isRunning = true
        job = scope.launch {
            try {
                YtDlp.ensureReady(context)

                val dir = outputDir
                dir.listFiles()?.forEach { runCatching { it.delete() } }

                val request = YoutubeDLRequest("https://www.youtube.com/watch?v=$videoId")
                    .addOption("-f", formatSelector(maxHeight))
                    .addOption("--merge-output-format", "mp4")
                    .addOption("--no-playlist")
                    .addOption("--no-warnings")
                    .addOption("--newline")
                    .addOption("-o", File(dir, "%(title).80B.%(ext)s").absolutePath)

                val ended = CompletableDeferred<Int>()
                YoutubeDL.download(
                    request = request,
                    pId = null,
                    progressCallBack = { pct, eta, line ->
                        onProgress(DownloadProgress(pct, eta, line))
                    },
                    onStartProcess = { pid ->
                        processId = pid
                        Diag.info("yt-dlp download started pid=$pid")
                    },
                    onEndProcess = { response -> ended.complete(response.exitCode) },
                    onError = { t -> ended.completeExceptionally(t) },
                )

                val exit = withTimeout(45 * 60_000L) { ended.await() }
                // ffmpeg merges after yt-dlp's own exit report, so poll for the merged mp4
                // instead of grabbing the pre-merge video-only track.
                val file = withContext(Dispatchers.IO) { awaitMergedOutput(dir, exit) }
                    ?: throw IllegalStateException("no merged output (yt-dlp exit $exit)")
                Diag.info("downloaded ${file.name} (${file.length() / 1024 / 1024} MB), publishing")
                val uri = withContext(Dispatchers.IO) { publish(file) }
                withContext(Dispatchers.Main) { onDone(file, uri) }
            } catch (t: Throwable) {
                Log.e("FloatTube/Download", "download failed", t)
                Diag.log("download failed: ${t.message}")
                withContext(Dispatchers.Main) { onError(t) }
            } finally {
                isRunning = false
                processId = null
            }
        }
    }

    private fun awaitMergedOutput(dir: File, exitCode: Int): File? {
        val deadline = System.currentTimeMillis() + 25_000
        while (System.currentTimeMillis() < deadline) {
            val candidates = dir.listFiles()
                ?.filter { it.isFile && it.length() > 0 && it.extension.equals("mp4", true) }
                ?.filterNot { it.name.contains(".f") }
                .orEmpty()
            if (candidates.isNotEmpty()) {
                Thread.sleep(700)
                return candidates.maxByOrNull { it.lastModified() }
            }
            Thread.sleep(400)
        }
        Diag.log("no merged mp4 appeared (exit $exitCode)")
        return dir.listFiles()?.filter { it.isFile && it.length() > 0 }?.maxByOrNull { it.lastModified() }
    }

    /** Copy into the shared Movies/FloatTube collection (MediaStore on Q+, direct on legacy). */
    private fun publish(file: File): Uri? = runCatching {
        val displayName = file.name
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/FloatTube")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: return@runCatching null
            resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
            values.clear()
            values.put(MediaStore.Video.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            Diag.info("saved to Movies/FloatTube as $displayName")
            uri
        } else {
            @Suppress("DEPRECATION")
            val movies = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES)
            val target = File(movies, "FloatTube").apply { mkdirs() }
            val out = File(target, displayName)
            file.inputStream().use { input -> out.outputStream().use { input.copyTo(it) } }
            Diag.info("saved to ${out.absolutePath}")
            Uri.fromFile(out)
        }
    }.getOrElse {
        Diag.log("could not publish download: ${it.message}")
        null
    }
}
