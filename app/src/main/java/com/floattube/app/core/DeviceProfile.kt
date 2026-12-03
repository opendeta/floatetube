package com.floattube.app.core

import android.app.ActivityManager
import android.content.Context

enum class DeviceTier { WEAK, STRONG }

/**
 * Confirmed quality policy (user spec):
 *
 *  - WEAK   (RAM <= 3 GB, or Android reports low-RAM): 360p ceiling. 720p/1080p hard-blocked.
 *  - STRONG (RAM >= 4 GB): 360p / 720p / 1080p all available.
 *
 * Anything above 1080p (1440p/2160p) stays off on every tier.
 *
 * The tier boundary lives in [WEAK_MAX_RAM_GB] and the ceilings in [WEAK_MAX_HEIGHT] /
 * [STRONG_MAX_HEIGHT] so the policy can be retuned without touching call sites.
 */
class DeviceProfile(
    val tier: DeviceTier,
    val totalRamMb: Int,
    val isLowRamDevice: Boolean,
) {
    val maxHeight: Int
        get() = if (tier == DeviceTier.WEAK) WEAK_MAX_HEIGHT else STRONG_MAX_HEIGHT

    /** Heights offered in the UI picker, ascending. */
    val allowedHeights: List<Int>
        get() = ALL_HEIGHTS.filter { it <= maxHeight }

    fun isBlocked(height: Int): Boolean = height > maxHeight

    /** ExoPlayer safety net: even a hand-fed 1080p URL cannot exceed the tier budget. */
    fun applyToTrackSelection(params: androidx.media3.common.TrackSelectionParameters.Builder):
        androidx.media3.common.TrackSelectionParameters.Builder =
        // A "360p" portrait video is 360x640, so a max-height of 360 would reject it outright and
        // show a black screen. Use a square box of 2x the cap: 360p landscape (640x360) and 360p
        // portrait (360x640) both fit, while 720p (1280x720) and up stay blocked.
        params.setMaxVideoSize(maxHeight * 2, maxHeight * 2)
            .setMaxVideoBitrate(if (tier == DeviceTier.WEAK) 2_500_000 else Int.MAX_VALUE)

    val label: String
        get() = if (tier == DeviceTier.WEAK) "Weak · ${totalRamMb / 1024} GB · max ${maxHeight}p"
                else "Strong · ${totalRamMb / 1024} GB · max ${maxHeight}p"

    companion object {
        /** <= 3 GB counts as weak (2 GB phones included). */
        const val WEAK_MAX_RAM_GB = 3.0
        const val WEAK_MAX_HEIGHT = 360
        const val STRONG_MAX_HEIGHT = 1080
        val ALL_HEIGHTS = listOf(360, 720, 1080)

        fun detect(context: Context): DeviceProfile {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val info = ActivityManager.MemoryInfo()
            am.getMemoryInfo(info)
            val totalMb = (info.totalMem / (1024 * 1024)).toInt()
            val lowRam = am.isLowRamDevice
            val weak = lowRam || totalMb <= (WEAK_MAX_RAM_GB * 1024).toInt()
            return DeviceProfile(if (weak) DeviceTier.WEAK else DeviceTier.STRONG, totalMb, lowRam)
        }
    }
}
