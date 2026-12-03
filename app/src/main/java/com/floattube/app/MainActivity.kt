package com.floattube.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import android.provider.MediaStore
import android.os.Environment
import android.widget.Button
import com.floattube.app.core.DeviceTier
import com.floattube.app.core.Diag
import com.floattube.app.download.Downloader
import com.floattube.app.player.PlayerActivity
import com.floattube.app.player.PlayerService
import com.floattube.app.prefs.DefaultAction
import com.floattube.app.prefs.EngineMode
import com.floattube.app.prefs.FloatSize
import com.floattube.app.web.WebBridge
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.ByteArrayInputStream

class MainActivity : Activity() {

    private enum class Tab(val label: String) {
        HOME("FloatTube"), HISTORY("History"), BOOKMARKS("Bookmarks"),
        DOWNLOADS("Downloads"), SETTINGS("Settings")
    }

    private val scope = MainScope()
    private val ui = Handler(Looper.getMainLooper())
    private val settings get() = App.instance.settings
    private val device get() = App.instance.device

    private lateinit var root: LinearLayout
    private lateinit var headerTitle: TextView
    private lateinit var headerSub: TextView
    private lateinit var contentHost: FrameLayout
    private lateinit var spinner: ProgressBar
    private lateinit var navBar: LinearLayout
    private var web: WebView? = null
    private var tab = Tab.HOME

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null

    private val downloader by lazy { Downloader(applicationContext) }
    private var dlStatus: TextView? = null
    private var dlBar: ProgressBar? = null

    private val diagListener: (String) -> Unit = { msg ->
        runOnUiThread {
            headerSub.text = msg.take(90)
            toast(msg.take(160))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        connectController()
        selectTab(Tab.HOME)
        handleIntent(intent)
        askNotifications()
    }

    // ---------------------------------------------------------------- UI shell

    private fun dp(v: Int) = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics,
    ).toInt()

    private fun col(id: Int) = ContextCompat.getColor(this, id)

    private fun buildUi() {
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(col(R.color.ft_bg))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(16), dp(12), dp(12), dp(8))
            gravity = Gravity.CENTER_VERTICAL
        }
        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        headerTitle = TextView(this).apply {
            setTextColor(col(R.color.ft_text)); textSize = 18f
            text = getString(R.string.app_name)
        }
        headerSub = TextView(this).apply {
            setTextColor(col(R.color.ft_dim)); textSize = 11f
            text = device.label
        }
        titles.addView(headerTitle); titles.addView(headerSub)
        header.addView(titles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        spinner = ProgressBar(this).apply { visibility = View.GONE; indeterminateTintList = null }
        header.addView(spinner, LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(8) })

        val menu = TextView(this).apply {
            text = "⋮"; textSize = 22f; setTextColor(col(R.color.ft_text)); setPadding(dp(12), 0, dp(6), 0)
            setOnClickListener { showActionSheet(currentVideoId(), currentTitle()) }
        }
        header.addView(menu)
        root.addView(header)

        // action strip: audio / float / download / bookmark
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(8), 0, dp(8), dp(8))
        }
        actions.addView(actionButton("Audio", R.drawable.ic_music_note) { startPlayback(currentVideoId(), currentTitle(), DefaultAction.AUDIO) }, weight())
        actions.addView(actionButton("Float", R.drawable.ic_pip) { startPlayback(currentVideoId(), currentTitle(), DefaultAction.FLOATING) }, weight())
        actions.addView(actionButton("Download", R.drawable.ic_download) { toast("Downloads: coming in the next build (yt-dlp + ffmpeg)") }, weight())
        actions.addView(actionButton("Save", R.drawable.ic_bookmark) { toggleBookmark(currentVideoId()) }, weight())
        root.addView(actions)

        contentHost = FrameLayout(this)
        root.addView(contentHost, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        navBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(col(R.color.ft_surface))
        }
        Tab.entries.forEach { t ->
            navBar.addView(tabView(t), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        root.addView(navBar)

        setContentView(root)
    }

    private fun weight() = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)

    private fun actionButton(label: String, icon: Int, onClick: () -> Unit): LinearLayout {
        val ll = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, dp(6))
        }
        val iv = TextView(this).apply {
            text = label; textSize = 11f; setTextColor(col(R.color.ft_dim)); gravity = Gravity.CENTER
        }
        ll.addView(iv)
        ll.setOnClickListener { onClick(); headerSub.text = "Selected · $label" }
        return ll
    }

    private fun tabView(t: Tab): TextView = TextView(this).apply {
        text = t.label; textSize = 11f; gravity = Gravity.CENTER
        setPadding(0, dp(12), 0, dp(12))
        setTextColor(col(if (t == tab) R.color.ft_accent else R.color.ft_dim))
        setOnClickListener { selectTab(t) }
    }

    private fun selectTab(t: Tab) {
        tab = t
        for (i in 0 until navBar.childCount) {
            val v = navBar.getChildAt(i) as TextView
            v.setTextColor(col(if (Tab.entries[i] == t) R.color.ft_accent else R.color.ft_dim))
        }
        contentHost.removeAllViews()
        headerTitle.text = t.label
        headerSub.text = device.label
        when (t) {
            Tab.HOME -> contentHost.addView(webView())
            Tab.HISTORY -> contentHost.addView(listView(settings.history(), "No watch history yet"))
            Tab.BOOKMARKS -> contentHost.addView(listView(settings.bookmarks(), "No bookmarks yet"))
            Tab.DOWNLOADS -> contentHost.addView(downloadsView())
            Tab.SETTINGS -> contentHost.addView(settingsView())
        }
    }

    // ------------------------------------------------------------- web + bridge

    private fun webView(): WebView {
        web?.let { return it }
        val wv = WebView(this)
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = false
            mediaPlaybackRequiresUserGesture = false
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
            loadsImagesAutomatically = true
            useWideViewPort = true
            loadWithOverviewMode = true
            cacheMode = WebSettings.LOAD_DEFAULT
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            builtInZoomControls = false
            allowFileAccess = false
            userAgentString = UA
        }
        wv.addJavascriptInterface(
            WebBridge { action, videoId, title -> onBridge(action, videoId, title) },
            "FloatTubeBridge",
        )
        wv.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest,
            ): WebResourceResponse? {
                if (!settings.adBlock) return null
                val url = request.url?.toString()?.lowercase() ?: return null
                if (url.contains("googlevideo.com")) return null
                return if (AD_HOSTS.any { url.contains(it) }) {
                    WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                } else null
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                inject(view)
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                headerTitle.text = currentTitle()
            }
        }
        wv.loadUrl("https://m.youtube.com")
        web = wv
        return wv
    }

    private fun inject(view: WebView?) {
        runCatching {
            val js = assets.open("inject.js").bufferedReader().use { it.readText() }
            view?.evaluateJavascript(js, null)
        }
    }

    private fun onBridge(action: String, videoId: String, title: String) {
        ui.post {
            if (title.isNotBlank()) headerSub.text = title
            when (action) {
                "quick" -> when (settings.defaultAction) {
                    DefaultAction.ASK -> showActionSheet(videoId, title)
                    DefaultAction.AUDIO -> startPlayback(videoId, title, DefaultAction.AUDIO)
                    DefaultAction.FLOATING -> startPlayback(videoId, title, DefaultAction.FLOATING)
                }
                "open_sheet" -> showActionSheet(videoId, title)
                else -> headerTitle.text = title.ifBlank { getString(R.string.app_name) }
            }
        }
    }

    private fun currentVideoId(): String = runCatching {
        val url = web?.url ?: intent?.dataString ?: (intent?.getStringExtra(Intent.EXTRA_TEXT) ?: "")
        Regex("[?&]v=([A-Za-z0-9_-]{11})").find(url)?.groupValues?.get(1)
            ?: Regex("/(shorts|embed|live)/([A-Za-z0-9_-]{11})").find(url)?.groupValues?.get(2)
                ?: ""
    }.getOrDefault("")

    private fun currentTitle(): String = runCatching { web?.title.orEmpty() }.getOrDefault("")

    // ------------------------------------------------------------- playback flow

    private fun showActionSheet(videoId: String, title: String) {
        val items = arrayOf("Background audio", "Floating / PiP", "Copy link")
        AlertDialog.Builder(this)
            .setTitle(title.ifBlank { "FloatTube" }.take(60))
            .setItems(items) { _, which ->
                when (which) {
                    0 -> startPlayback(videoId, title, DefaultAction.AUDIO)
                    1 -> startPlayback(videoId, title, DefaultAction.FLOATING)
                    else -> toast("https://youtu.be/$videoId")
                }
            }
            .show()
    }

    private fun startPlayback(videoId: String, title: String, mode: DefaultAction) {
        if (videoId.isBlank()) { toast("No video open"); return }
        settings.pushHistory(videoId)
        val audioOnly = mode == DefaultAction.AUDIO
        Diag.info("start ${if (audioOnly) "audio" else "video"} for $videoId")
        headerSub.text = "Starting ${if (audioOnly) "audio" else "video"}…"
        runCatching {
            startService(PlayerService.intent(this, videoId, title, audioOnly))
        }.onFailure {
            Diag.log("could not start player service: ${it.message}")
            return
        }
        if (mode == DefaultAction.FLOATING) {
            startActivity(PlayerActivity.intent(this, startPip = false))
        }
    }

    private fun connectController() {
        val token = SessionToken(this, ComponentName(this, PlayerService::class.java))
        controllerFuture = MediaController.Builder(this, token).buildAsync().also { f ->
            f.addListener({
                runCatching { controller = f.get() }
                    .onFailure { toast("Session unavailable: ${it.message}") }
            }, ContextCompat.getMainExecutor(this))
        }
    }

    private fun progress(on: Boolean) {
        spinner.visibility = if (on) View.VISIBLE else View.GONE
    }

    // ------------------------------------------------------------- simple screens

    private fun listView(ids: List<String>, empty: String): View {
        if (ids.isEmpty()) return infoView(empty)
        val ll = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        ids.forEach { id ->
            ll.addView(TextView(this).apply {
                text = id
                textSize = 14f
                setTextColor(col(R.color.ft_text))
                setPadding(dp(12), dp(14), dp(12), dp(14))
                setOnClickListener { startPlayback(id, "", DefaultAction.AUDIO) }
            })
            ll.addView(View(this).apply { setBackgroundColor(col(R.color.ft_divider)) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1))
        }
        return ScrollView(this).apply { addView(ll) }
    }

    private fun infoView(text: String): View = ScrollView(this).apply {
        addView(TextView(this@MainActivity).apply {
            this.text = text
            textSize = 13f
            setTextColor(col(R.color.ft_dim))
            setPadding(dp(16), dp(16), dp(16), dp(16))
        })
    }

    private fun downloadsView(): View {
        val cap = minOf(device.maxHeight, settings.maxQuality)
        val ll = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(24))
        }

        ll.addView(TextView(this).apply {
            text = "yt-dlp + ffmpeg (Boom lite) · capped at ${cap}p for this device"
            textSize = 12f
            setTextColor(col(R.color.ft_dim))
        })

        dlStatus = TextView(this).apply {
            text = if (downloader.isRunning) "Downloading…" else "Idle"
            textSize = 13f
            setTextColor(col(R.color.ft_text))
            setPadding(0, dp(12), 0, dp(8))
        }
        ll.addView(dlStatus)

        dlBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            visibility = if (downloader.isRunning) View.VISIBLE else View.GONE
        }
        ll.addView(dlBar)

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(12), 0, dp(4))
        }
        row.addView(Button(this).apply {
            text = "Download current video"
            setOnClickListener { startDownload() }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(Button(this).apply {
            text = "Cancel"
            setOnClickListener {
                downloader.cancel()
                dlStatus?.text = "Cancelled"
                dlBar?.visibility = View.GONE
            }
        })
        ll.addView(row)

        ll.addView(TextView(this).apply {
            text = "Video and audio arrive as separate streams, so ffmpeg merges them into one mp4 " +
                "and the result is published to Movies/FloatTube."
            textSize = 11f
            setTextColor(col(R.color.ft_dim))
            setPadding(0, dp(8), 0, 0)
        })

        ll.addView(sectionHeader("Saved videos (Movies/FloatTube)"))
        val saved = listSavedVideos()
        if (saved.isEmpty()) {
            ll.addView(infoRow("Nothing downloaded yet", ""))
        } else {
            saved.forEach { (name, size) -> ll.addView(infoRow(name, size)) }
        }
        return ScrollView(this).apply { addView(ll) }
    }

    private fun startDownload() {
        val id = currentVideoId()
        if (id.isBlank()) { toast("No video open"); return }
        if (downloader.isRunning) { toast("A download is already running"); return }

        // Android 9 and below need the legacy write permission to reach Movies/FloatTube.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 8)
            toast("Grant storage permission, then tap download again")
            return
        }

        val cap = minOf(device.maxHeight, settings.maxQuality)
        dlBar?.visibility = View.VISIBLE
        dlBar?.progress = 0
        dlStatus?.text = "Preparing yt-dlp…"

        downloader.start(
            videoId = id,
            maxHeight = cap,
            onProgress = { p ->
                runOnUiThread {
                    dlStatus?.text = "Downloading ${p.describe()}"
                    if (p.percent >= 0f) dlBar?.progress = p.percent.toInt()
                }
            },
            onDone = { file, _ ->
                dlBar?.visibility = View.GONE
                dlStatus?.text = "Saved ${file.name} (${file.length() / 1024 / 1024} MB)"
                toast("Downloaded ${file.name}")
                selectTab(Tab.DOWNLOADS)
            },
            onError = { t ->
                dlBar?.visibility = View.GONE
                dlStatus?.text = "Failed: ${t.message}"
                toast("Download failed: ${t.message}")
            },
        )
    }

    private fun listSavedVideos(): List<Pair<String, String>> = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val projection = arrayOf(
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.SIZE,
            )
            val selection = "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?"
            val args = arrayOf("${Environment.DIRECTORY_MOVIES}/FloatTube%")
            val out = mutableListOf<Pair<String, String>>()
            contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI, projection, selection, args, null,
            )?.use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(0) ?: continue
                    val size = c.getLong(1)
                    out += name to "${size / 1024 / 1024} MB"
                }
            }
            out
        } else {
            @Suppress("DEPRECATION")
            val dir = java.io.File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
                "FloatTube",
            )
            dir.listFiles()?.filter { it.isFile }
                ?.map { it.name to "${it.length() / 1024 / 1024} MB" }
                ?: emptyList()
        }
    }.getOrElse { emptyList() }

    private fun settingsView(): View {
        val ll = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(24))
        }

        ll.addView(sectionHeader("Playback"))
        ll.addView(settingRow("Default action", settings.defaultAction.name.lowercase()) {
            pick("Default action",
                arrayOf("Ask me", "Background audio", "Floating window"),
                DefaultAction.entries.indexOf(settings.defaultAction)) { i ->
                settings.defaultAction = DefaultAction.entries[i]
            }
        })

        val cap = device.maxHeight
        ll.addView(settingRow("Max quality", "${settings.maxQuality.coerceAtMost(cap)}p · cap ${cap}p") {
            val labels = mutableListOf<String>()
            val values = mutableListOf<Int>()
            device.allowedHeights.forEach { h -> labels += "${h}p"; values += h }
            (DeviceProfileBlocks.blocked).forEach { h ->
                if (h > cap) labels += "$h — blocked (${device.tier.name.lowercase()} device)"
            }
            AlertDialog.Builder(this)
                .setTitle("Max quality")
                .setItems(labels.toTypedArray()) { _, which ->
                    if (which < values.size) {
                        settings.maxQuality = values[which]
                        toast("Quality ceiling: ${values[which]}p")
                        selectTab(Tab.SETTINGS)
                    } else {
                        toast("Blocked: this device allows up to ${cap}p")
                    }
                }
                .show()
        })

        ll.addView(settingRow("Engine", settings.engine.name.lowercase()) {
            pick("Extractor engine",
                arrayOf(getString(R.string.ft_engine_auto), getString(R.string.ft_engine_fast), getString(R.string.ft_engine_robust)),
                EngineMode.entries.indexOf(settings.engine)) { i ->
                settings.engine = EngineMode.entries[i]
                if (settings.engine == EngineMode.ROBUST && device.tier == DeviceTier.WEAK) {
                    toast("yt-dlp only: first run costs ~40 s on this device (AUTO is much faster)")
                }
            }
        })

        if (settings.engine == EngineMode.ROBUST && device.tier == DeviceTier.WEAK) {
            ll.addView(infoRow("⚠ yt-dlp only on a 1 GB device", "slow"))
        }

        ll.addView(sectionHeader("Device"))
        ll.addView(infoRow("Tier", device.tier.name.lowercase()))
        ll.addView(infoRow("RAM", "${device.totalRamMb / 1024} GB${if (device.isLowRamDevice) " (low-RAM)" else ""}"))
        ll.addView(infoRow("Video ceiling", "${device.maxHeight}p"))
        ll.addView(infoRow("Buffers", if (device.tier == DeviceTier.WEAK) "15s/30s · 16 MB" else "30s/60s · 64 MB"))

        ll.addView(sectionHeader("Interface"))
        ll.addView(settingRow("Ad blocking", onOff(settings.adBlock)) {
            settings.adBlock = !settings.adBlock
            selectTab(Tab.SETTINGS)
        })
        ll.addView(settingRow("Auto PiP", onOff(settings.autoPip)) {
            settings.autoPip = !settings.autoPip
            selectTab(Tab.SETTINGS)
        })
        ll.addView(settingRow("Low data", onOff(settings.lowData)) {
            settings.lowData = !settings.lowData
            selectTab(Tab.SETTINGS)
        })

        ll.addView(sectionHeader("Diagnostics"))
        ll.addView(infoRow("yt-dlp", if (com.floattube.app.extract.YtDlp.isReady()) "ready (${com.floattube.app.extract.YtDlp.version})" else "not initialised yet"))
        ll.addView(infoRow("Last event", Diag.last.ifBlank { "none" }))
        ll.addView(settingRow("Share diagnostics", "log file") { shareDiagnostics() })

        ll.addView(sectionHeader("About"))
        ll.addView(infoRow("Version", "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"))
        ll.addView(infoRow("Engines", "InnerTube + yt-dlp (boom lite)"))
        return ScrollView(this).apply { addView(ll) }
    }

    private object DeviceProfileBlocks { val blocked = listOf(360, 720, 1080, 1440, 2160) }

    private fun onOff(v: Boolean) = if (v) "on" else "off"

    private fun sectionHeader(text: String) = TextView(this).apply {
        this.text = text.uppercase()
        textSize = 10f
        setTextColor(col(R.color.ft_dim))
        setPadding(dp(16), dp(18), dp(16), dp(6))
    }

    private fun infoRow(label: String, value: String) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(dp(16), dp(10), dp(16), dp(10))
        addView(TextView(this@MainActivity).apply {
            text = label; textSize = 13f; setTextColor(col(R.color.ft_text))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(TextView(this@MainActivity).apply {
            text = value; textSize = 13f; setTextColor(col(R.color.ft_dim))
        })
    }

    private fun settingRow(label: String, value: String, onClick: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(dp(16), dp(14), dp(16), dp(14))
        isClickable = true
        setOnClickListener { onClick() }
        addView(TextView(this@MainActivity).apply {
            text = label; textSize = 14f; setTextColor(col(R.color.ft_text))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(TextView(this@MainActivity).apply {
            text = value; textSize = 13f; setTextColor(col(R.color.ft_accent))
        })
    }

    private fun pick(title: String, items: Array<String>, checked: Int, onPick: (Int) -> Unit) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setSingleChoiceItems(items, checked) { d, which ->
                onPick(which); d.dismiss(); selectTab(Tab.SETTINGS)
            }
            .show()
    }

    private fun shareDiagnostics() {
        val text = buildString {
            appendLine("FloatTube diagnostics")
            appendLine("version: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("device: ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
            appendLine("abi: ${Build.SUPPORTED_ABIS.joinToString()}")
            appendLine("tier: ${device.label}")
            appendLine("engine: ${settings.engine}")
            appendLine("yt-dlp: ${com.floattube.app.extract.YtDlp.version}")
            appendLine("---- log ----")
            appendLine(Diag.readAll().takeLast(20000))
        }
        runCatching {
            startActivity(
                Intent.createChooser(
                    Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, "FloatTube diagnostics")
                        putExtra(Intent.EXTRA_TEXT, text)
                    },
                    "Share diagnostics",
                ),
            )
        }.onFailure { toast("Nothing to share yet") }
    }

    private fun toggleBookmark(videoId: String) {
        if (videoId.isBlank()) { toast("No video open"); return }
        val added = settings.toggleBookmark(videoId)
        toast(if (added) "Bookmarked $videoId" else "Removed $videoId")
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    // ------------------------------------------------------------------ intents

    private fun handleIntent(intent: Intent?) {
        val text = intent?.getStringExtra(Intent.EXTRA_TEXT)
        if (intent?.action == Intent.ACTION_SEND && !text.isNullOrBlank()) {
            val id = Regex("[?&]v=([A-Za-z0-9_-]{11})").find(text)?.groupValues?.get(1)
                ?: Regex("youtu\\.be/([A-Za-z0-9_-]{11})").find(text)?.groupValues?.get(1)
            if (id != null) ui.post { web?.loadUrl("https://m.youtube.com/watch?v=$id") }
        }
    }

    private fun askNotifications() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            runCatching { requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7) }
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

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    override fun onDestroy() {
        scope.cancel()
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controller = null
        web?.destroy()
        web = null
        super.onDestroy()
    }

    companion object {
        private const val UA =
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/122.0.0.0 Mobile Safari/537.36"

        private val AD_HOSTS = listOf(
            "doubleclick.net", "googleadservices.com", "googlesyndication.com",
            "googletagservices.com", "googletagmanager.com", "adservice.google.com",
            "ads.youtube.com", "pagead2.googlesyndication.com", "google-analytics.com",
        )
    }
}
