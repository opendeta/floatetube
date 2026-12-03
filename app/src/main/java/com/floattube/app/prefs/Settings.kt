package com.floattube.app.prefs

import android.content.Context
import android.content.SharedPreferences

enum class DefaultAction { ASK, AUDIO, FLOATING }
enum class FloatSize(val w: Int, val h: Int) { SMALL(200, 113), MEDIUM(320, 180), LARGE(420, 236) }
enum class EngineMode { AUTO, FAST, ROBUST }

class Settings(context: Context) {

    private val sp: SharedPreferences =
        context.getSharedPreferences("floattube", Context.MODE_PRIVATE)

    var defaultAction: DefaultAction
        get() = runCatching { DefaultAction.valueOf(sp.getString("mode", "ASK")!!) }.getOrDefault(DefaultAction.ASK)
        set(v) = sp.edit().putString("mode", v.name).apply()

    var floatSize: FloatSize
        get() = runCatching { FloatSize.valueOf(sp.getString("size", "MEDIUM")!!) }.getOrDefault(FloatSize.MEDIUM)
        set(v) = sp.edit().putString("size", v.name).apply()

    /** User-selected ceiling; always clamped by the device tier at resolve time. */
    var maxQuality: Int
        get() = sp.getInt("maxq", 480)
        set(v) = sp.edit().putInt("maxq", v).apply()

    var adBlock: Boolean
        get() = sp.getBoolean("adblock", true)
        set(v) = sp.edit().putBoolean("adblock", v).apply()

    var autoPip: Boolean
        get() = sp.getBoolean("autopip", true)
        set(v) = sp.edit().putBoolean("autopip", v).apply()

    var lowData: Boolean
        get() = sp.getBoolean("lowdata", false)
        set(v) = sp.edit().putBoolean("lowdata", v).apply()

    var engine: EngineMode
        get() = runCatching { EngineMode.valueOf(sp.getString("engine", "AUTO")!!) }.getOrDefault(EngineMode.AUTO)
        set(v) = sp.edit().putString("engine", v.name).apply()

    var darkTheme: Boolean
        get() = sp.getBoolean("dark", false)
        set(v) = sp.edit().putBoolean("dark", v).apply()

    fun history(): MutableList<String> =
        (sp.getString("history", "") ?: "").split('\n').filter { it.isNotBlank() }.toMutableList()

    fun pushHistory(videoId: String) {
        val h = history().filter { it != videoId }.toMutableList()
        h.add(0, videoId)
        sp.edit().putString("history", h.take(80).joinToString("\n")).apply()
    }

    fun bookmarks(): MutableList<String> =
        (sp.getString("bookmarks", "") ?: "").split('\n').filter { it.isNotBlank() }.toMutableList()

    fun toggleBookmark(videoId: String): Boolean {
        val b = bookmarks()
        val added = if (b.contains(videoId)) { b.remove(videoId); false } else { b.add(0, videoId); true }
        sp.edit().putString("bookmarks", b.take(200).joinToString("\n")).apply()
        return added
    }
}
