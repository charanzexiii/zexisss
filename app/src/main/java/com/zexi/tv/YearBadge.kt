package com.zexi.tv

import android.view.View
import android.widget.TextView

/** Shows the movie's release year on a poster's bottom-right corner. Empty year hides it. */
object YearBadge {

    fun bind(badge: TextView?, year: String) {
        if (badge == null) return
        val y = year.trim()
        if (y.isEmpty()) {
            badge.visibility = View.GONE
        } else {
            badge.text = y
            badge.visibility = View.VISIBLE
        }
    }
}