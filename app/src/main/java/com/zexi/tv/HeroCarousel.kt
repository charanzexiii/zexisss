package com.zexi.tv

import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.bumptech.glide.Glide

/**
 * JioHotstar-style hero: big front card, next cards peek out behind it.
 * Pager needs: clipToPadding=false, paddingEnd >= peek * 3.
 *
 * Cards stay fully opaque near the front so nothing looks see-through,
 * even if the pager is caught between two pages.
 */
class StackedCardTransformer(
    private val peekPx: Float,
    private val scaleStep: Float = 0.07f
) : ViewPager2.PageTransformer {

    override fun transformPage(page: View, position: Float) {
        val w = page.width.toFloat()

        when {
            // card already swiped away
            position <= -1f -> {
                page.alpha = 0f
                page.scaleX = 1f
                page.scaleY = 1f
                page.translationX = 0f
                page.translationZ = 0f
            }

            // front card leaving to the left (stays solid, fades only at the very end)
            position <= 0f -> {
                page.alpha = if (position > -0.7f) 1f else (1f + position) / 0.3f
                page.scaleX = 1f
                page.scaleY = 1f
                page.translationX = 0f
                page.translationZ = 1f
            }

            // cards waiting behind the front card
            else -> {
                val scale = (1f - scaleStep * position).coerceAtLeast(0.6f)
                page.scaleX = scale
                page.scaleY = scale

                // keep every back card's right edge peeking out by `peekPx`
                page.translationX =
                    -position * w + position * peekPx + w * (1f - scale) / 2f

                page.translationZ = -position

                // solid for the first 2 cards behind, fade out only the 3rd
                page.alpha = when {
                    position <= 2f -> 1f
                    position >= 3f -> 0f
                    else -> 3f - position
                }
            }
        }
    }
}

class HeroAdapter(
    private val movies: List<Movie>,
    private val onCardClick: (Movie) -> Unit,
    private val onWatchClick: (Movie) -> Unit
) : RecyclerView.Adapter<HeroAdapter.VH>() {

    /** Called whenever a card is attached, so the pager can re-apply the stack effect. */
    var onViewAttached: (() -> Unit)? = null

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val image: ImageView = v.findViewById(R.id.heroImage)
        val badge: TextView = v.findViewById(R.id.heroBadge)
        val quality: TextView = v.findViewById(R.id.heroQuality)
        val title: TextView = v.findViewById(R.id.heroTitle)
        val meta: TextView = v.findViewById(R.id.heroMeta)
        val desc: TextView = v.findViewById(R.id.heroDesc)
        val watch: TextView = v.findViewById(R.id.heroWatchBtn)
        val add: TextView = v.findViewById(R.id.heroAddBtn)
    }

    /** Position to start at, so the user can swipe left or right forever. */
    val startPosition: Int
        get() = if (movies.size > 1) (itemCount / 2) - (itemCount / 2) % movies.size else 0

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(
            LayoutInflater.from(parent.context)
                .inflate(R.layout.item_hero_card, parent, false)
        )

    // fake huge count = endless loop (after the last movie comes the first again)
    override fun getItemCount() =
        if (movies.size > 1) movies.size * 1000 else movies.size

    override fun onViewAttachedToWindow(holder: VH) {
        super.onViewAttachedToWindow(holder)
        onViewAttached?.invoke()
    }

    // Light refresh: only update the "+" / "✓" button (used by onResume)
    override fun onBindViewHolder(h: VH, position: Int, payloads: MutableList<Any>) {
        if (payloads.isNotEmpty()) {
            refreshAddButton(h.add, movies[position % movies.size])
            return
        }
        super.onBindViewHolder(h, position, payloads)
    }

    override fun onBindViewHolder(h: VH, position: Int) {
        val movie = movies[position % movies.size]
        val ctx = h.itemView.context

        Glide.with(ctx).load(movie.posterUrl).centerCrop().into(h.image)

        h.badge.text = when (movie.hero.trim().lowercase()) { "trending" -> "🔥 Trending Now"; "hot" -> "💥 Hot"; else -> "✨ New Release" }
        h.title.text = movie.title
        h.meta.text = buildMeta(movie)

        h.desc.text = movie.description
        h.desc.visibility =
            if (movie.description.isBlank()) View.GONE else View.VISIBLE

        QualityBadge.bind(h.quality, movie.quality)

        h.itemView.setOnClickListener { onCardClick(movie) }
        h.watch.setOnClickListener { onWatchClick(movie) }

        refreshAddButton(h.add, movie)
        h.add.setOnClickListener {
            val inList = MyListHelper.getMyList(ctx).any { it.title == movie.title }
            if (inList) {
                MyListHelper.removeMovie(ctx, movie)
                Toast.makeText(ctx, "Removed from My List", Toast.LENGTH_SHORT).show()
            } else {
                MyListHelper.addMovie(ctx, movie)
                Toast.makeText(ctx, "Added to My List", Toast.LENGTH_SHORT).show()
            }
            refreshAddButton(h.add, movie)
        }
    }

    private fun refreshAddButton(btn: TextView, movie: Movie) {
        val inList = MyListHelper.getMyList(btn.context).any { it.title == movie.title }
        btn.text = if (inList) "✓" else "+"
    }

    // "★ 8.1 • Hindi, Tamil • Romantic"
    private fun buildMeta(movie: Movie): String {
        val parts = mutableListOf<String>()

        if (movie.rating.isNotBlank()) parts.add("★ ${movie.rating}")

        val langs = movie.language.split(",", "/", "|", "&")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .take(2)
        if (langs.isNotEmpty()) parts.add(langs.joinToString(", "))

        val cat = movie.categories.split(",")
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() }
        if (cat != null) parts.add(cat)

        return parts.joinToString("  •  ")
    }
}

/** Slides the hero to the next card every few seconds; pauses while the user drags. */
class HeroAutoScroll(
    private val pager: ViewPager2,
    private val intervalMs: Long = 4500L
) {
    private val handler = Handler(Looper.getMainLooper())
    private var enabled = false

    private val tick = object : Runnable {
        override fun run() {
            val count = pager.adapter?.itemCount ?: 0

            // only slide when the pager is resting, never in the middle of another slide
            if (count > 1 && pager.scrollState == ViewPager2.SCROLL_STATE_IDLE) {
                pager.setCurrentItem(pager.currentItem + 1, true)
            }
            handler.postDelayed(this, intervalMs)
        }
    }

    private val callback = object : ViewPager2.OnPageChangeCallback() {
        override fun onPageScrollStateChanged(state: Int) {
            when (state) {
                ViewPager2.SCROLL_STATE_DRAGGING ->
                    handler.removeCallbacks(tick)

                ViewPager2.SCROLL_STATE_IDLE ->
                    if (enabled) {
                        handler.removeCallbacks(tick)
                        handler.postDelayed(tick, intervalMs)
                    }
            }
        }
    }

    init {
        pager.registerOnPageChangeCallback(callback)
    }

    /** Call before creating a new HeroAutoScroll for the same pager. */
    fun release() {
        stop()
        pager.unregisterOnPageChangeCallback(callback)
    }

    fun start() {
        enabled = true
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, intervalMs)
    }

    fun stop() {
        enabled = false
        handler.removeCallbacks(tick)
    }
}