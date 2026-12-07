package com.zexi.tv

import android.graphics.Color
import android.graphics.Typeface
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Fills a LinearLayout with small language chips (HI, TA, TE ...) for a movie.
 * Reads the Firestore "language" text, e.g. "Hindi,English,Tamil,Telugu".
 */
object LanguageBadges {

    private val codes = mapOf(
        "hindi" to "HI", "english" to "EN", "tamil" to "TA", "telugu" to "TE",
        "malayalam" to "ML", "kannada" to "KN", "bengali" to "BN", "marathi" to "MR",
        "punjabi" to "PA", "gujarati" to "GU", "urdu" to "UR", "korean" to "KO",
        "japanese" to "JA", "spanish" to "ES", "french" to "FR", "chinese" to "ZH"
    )

    /**
     * @param maxBadges most chips to show. If there are more languages, the last
     * chip becomes "+N" so the row never overflows the poster.
     */
    fun bind(container: LinearLayout, language: String, maxBadges: Int = 5) {
        container.removeAllViews()

        val list = language.split(",", "/", "|", "&")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { codes[it.lowercase()] ?: it.take(2).uppercase() }
            .distinct()

        if (list.isEmpty()) {
            container.visibility = View.GONE
            return
        }
        container.visibility = View.VISIBLE

        val shown = if (list.size > maxBadges) {
            list.take(maxBadges - 1) + "+${list.size - (maxBadges - 1)}"
        } else list

        val d = container.resources.displayMetrics.density
        for (text in shown) {
            val chip = TextView(container.context).apply {
                this.text = text
                setTextColor(Color.WHITE)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 9f)
                typeface = Typeface.DEFAULT_BOLD
                setBackgroundResource(R.drawable.bg_lang_badge)
                setPadding((4 * d).toInt(), (2 * d).toInt(), (4 * d).toInt(), (2 * d).toInt())
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = (3 * d).toInt() }
            container.addView(chip, lp)
        }
    }
}
