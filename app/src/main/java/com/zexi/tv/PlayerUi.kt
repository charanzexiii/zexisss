package com.zexi.tv

import androidx.media3.common.Player

/**
 * One shared set of timings and rules, so the native player, the WebView player and
 * Live TV all show and hide their controls the same way.
 */
object PlayerUi {
    /** Controls auto-hide this long after the last touch, while the video is playing. */
    const val AUTO_HIDE_MS = 3000L

    /** Brightness / volume bars stay this long after a swipe (WebView player). */
    const val SWIPE_BARS_MS = 1500L

    /** Unlock button stays this long after touching a locked screen. */
    const val UNLOCK_BTN_MS = 3000L

    /**
     * Same rule Media3's own controller uses: controls stay on screen while the player is
     * idle, ended or paused. They only count down to hiding while playWhenReady is true.
     */
    fun keepControlsVisible(p: Player?): Boolean =
        p == null ||
                p.playbackState == Player.STATE_IDLE ||
                p.playbackState == Player.STATE_ENDED ||
                !p.playWhenReady
}