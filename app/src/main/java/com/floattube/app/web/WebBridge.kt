package com.floattube.app.web

import android.webkit.JavascriptInterface

/**
 * The only bridge surface exposed to the page as `FloatTubeBridge`.
 * Mirrors the original app: onAction(action, videoId, title).
 */
class WebBridge(private val onAction: (action: String, videoId: String, title: String) -> Unit) {

    @JavascriptInterface
    fun onAction(action: String, videoId: String, title: String) {
        onAction(action, videoId, title)
    }
}
