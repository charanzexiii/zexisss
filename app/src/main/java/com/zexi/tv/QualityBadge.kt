package com.zexi.tv

import android.view.View
import android.widget.TextView

/**
 * Shows a small quality stamp (HD / HDTC) on a poster's top-right corner.
 * Reads the Firestore "quality" text. Anything else (or empty) hides the stamp.
 */
object QualityBadge {

    fun bind(badge: TextView, quality: String) {
        when (quality.trim().uppercase()) {
            "HD" -> show(badge, "HD", R.drawable.bg_quality_hd, 0xFF111111.toInt())
            "HDTC" -> show(badge, "HDTC", R.drawable.bg_quality_hdtc, 0xFFFFFFFF.toInt())
            else -> badge.visibility = View.GONE
        }
    }

    private fun show(badge: TextView, label: String, bg: Int, textColor: Int) {
        badge.text = label
        badge.setBackgroundResource(bg)
        badge.setTextColor(textColor)
        badge.visibility = View.VISIBLE
    }
}
