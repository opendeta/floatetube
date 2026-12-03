package com.floattube.app.core

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Last-error breadcrumbs. Playback failures used to be invisible (black screen, 0:00, spinner),
 * so everything user-visible is funnelled through here: logcat + an on-screen listener + Settings.
 */
object Diag {

    private const val TAG = "FloatTube/Diag"
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val listeners = CopyOnWriteArrayList<(String) -> Unit>()
    private var logFile: File? = null

    /** Rotate at 512 KB so a long session can never fill the device. */
    fun init(context: Context) {
        runCatching {
            val f = File(context.filesDir, "diag.log")
            if (f.length() > 512 * 1024) f.delete()
            logFile = f
            append("---- app start ----")
        }
    }

    fun readAll(): String = runCatching { logFile?.readText().orEmpty() }.getOrDefault("")

    private fun append(line: String) {
        runCatching { logFile?.appendText(line + "\n") }
    }

    @Volatile
    var last: String = ""
        private set

    fun log(msg: String) {
        val line = "${fmt.format(Date())}  $msg"
        last = line
        Log.e(TAG, msg)
        append("E $line")
        listeners.forEach { runCatching { it(line) } }
    }

    fun info(msg: String) {
        Log.i(TAG, msg)
        append("I ${fmt.format(Date())}  $msg")
    }

    fun clear() {
        last = ""
    }

    fun addListener(l: (String) -> Unit) { listeners.addIfAbsent(l) }

    fun removeListener(l: (String) -> Unit) { listeners.remove(l) }
}
