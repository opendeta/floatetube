package com.floattube.app.core

import android.util.Log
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

    @Volatile
    var last: String = ""
        private set

    fun log(msg: String) {
        val line = "${fmt.format(Date())}  $msg"
        last = line
        Log.e(TAG, msg)
        listeners.forEach { runCatching { it(line) } }
    }

    fun info(msg: String) {
        Log.i(TAG, msg)
    }

    fun clear() {
        last = ""
    }

    fun addListener(l: (String) -> Unit) { listeners.addIfAbsent(l) }

    fun removeListener(l: (String) -> Unit) { listeners.remove(l) }
}
