package com.zexi.tv

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import android.widget.ImageView
import com.bumptech.glide.Glide
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * JioHotstar-style stacked hero carousel.
 *
 * - Front card is big, next cards peek out behind it.
 * - Endless loop (after the last movie comes the first one).
 * - Draw order is decided here (front card always on top), so cards can never
 *   end up drawn over each other in the wrong order.
 */
class HeroStackView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    companion object {
        private const val AUTO_MS = 4500L
        private const val ANIM_MS = 350L
        private const val SCALE_STEP = 0.07f
    }

    private var movies: List<Movie> = emptyList()
    private val cards = ArrayList<View>()
    private var onOpen: (Movie) -> Unit = {}

    // continuous position: 0f = first movie in front, 1f = second movie, ...
    private var offset = 0f

    private var depths = FloatArray(0)
    private var drawOrder = IntArray(0)

    private val density = resources.displayMetrics.density
    private val peekPx = 16f * density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val minFling = 300f * density

    private var animator: ValueAnimator? = null
    private var tracker: VelocityTracker? = null
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var dragging = false

    private val autoHandler = Handler(Looper.getMainLooper())
    private var autoEnabled = false
    private val tick = object : Runnable {
        override fun run() {
            if (movies.size > 1 && !dragging && animator?.isRunning != true && isShown) {
                animateTo(offset.roundToInt() + 1)
            }
            autoHandler.postDelayed(this, AUTO_MS)
        }
    }

    init {
        clipChildren = false
        clipToPadding = false
        setChildrenDrawingOrderEnabled(true)
    }

    // ------------------------------------------------------------------ public API

    // heroAt / heroNo only decide the order, so they are ignored when checking "same list?"
    private fun shown(m: Movie) = m.copy(heroAt = 0, heroNo = 0)

    fun setMovies(list: List<Movie>, onOpenMovie: (Movie) -> Unit) {
        onOpen = onOpenMovie

        // Same cards as before (Home redrawn after fresh data arrived): do NOT rebuild,
        // so the carousel does not jump back to the first card.
        if (cards.size == list.size && movies.size == list.size &&
            list.indices.all { shown(list[it]) == shown(movies[it]) }
        ) {
            movies = list
            return
        }

        // The list really changed (a new hero was added): start again from the first
        // card, which is the newest hero.
        stopAutoPlay()
        animator?.cancel()

        movies = list
        offset = 0f

        removeAllViews()
        cards.clear()

        val inflater = LayoutInflater.from(context)
        list.forEachIndexed { index, movie ->
            val card = inflater.inflate(R.layout.item_hero_card, this, false)
            card.layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            bindCard(card, index, movie)
            addView(card)
            cards.add(card)
        }

        depths = FloatArray(list.size)
        drawOrder = IntArray(list.size) { it }
        applyTransforms()
    }

    fun startAutoPlay() {
        autoEnabled = true
        autoHandler.removeCallbacks(tick)
        autoHandler.postDelayed(tick, AUTO_MS)
    }

    fun stopAutoPlay() {
        autoEnabled = false
        autoHandler.removeCallbacks(tick)
    }

    /** Refresh the "+" / "✓" buttons (call from onResume). */
    fun refreshAddButtons() {
        cards.forEachIndexed { i, card ->
            val movie = movies.getOrNull(i) ?: return@forEachIndexed
            refreshAddButton(card.findViewById(R.id.heroAddBtn), movie)
        }
    }

    // ------------------------------------------------------------------ card content

    private fun frontIndex(): Int {
        val n = movies.size
        if (n == 0) return 0
        return ((offset.roundToInt() % n) + n) % n
    }

    private fun bindCard(card: View, index: Int, movie: Movie) {
        val ctx = card.context

        Glide.with(ctx)
            .load(movie.posterUrl)
            .centerCrop()
            .into(card.findViewById<ImageView>(R.id.heroImage))

        card.findViewById<TextView>(R.id.heroBadge).text =
            when (movie.hero.trim().lowercase()) { "trending" -> "🔥 Trending Now"; "hot" -> "💥 Hot"; else -> "✨ New Release" }

        card.findViewById<TextView>(R.id.heroTitle).text = movie.title
        card.findViewById<TextView>(R.id.heroMeta).text = buildMeta(movie)

        val desc = card.findViewById<TextView>(R.id.heroDesc)
        desc.text = movie.description
        desc.visibility =
            if (movie.description.isBlank()) View.GONE else View.VISIBLE

        QualityBadge.bind(card.findViewById(R.id.heroQuality), movie.quality)

        // only the front card reacts to taps
        card.setOnClickListener {
            if (frontIndex() == index) onOpen(movie)
        }
        card.findViewById<View>(R.id.heroWatchBtn).setOnClickListener {
            if (frontIndex() == index) onOpen(movie)
        }

        val addBtn = card.findViewById<TextView>(R.id.heroAddBtn)
        refreshAddButton(addBtn, movie)
        addBtn.setOnClickListener {
            if (frontIndex() != index) return@setOnClickListener

            val inList = MyListHelper.getMyList(ctx).any { it.title == movie.title }
            if (inList) {
                MyListHelper.removeMovie(ctx, movie)
                Toast.makeText(ctx, "Removed from My List", Toast.LENGTH_SHORT).show()
            } else {
                MyListHelper.addMovie(ctx, movie)
                Toast.makeText(ctx, "Added to My List", Toast.LENGTH_SHORT).show()
            }
            refreshAddButton(addBtn, movie)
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

    // ------------------------------------------------------------------ stacking

    /** How far card [i] is from the front: 0 = front, 1 = next card behind, -0.5 = leaving. */
    private fun depthOf(i: Int, n: Int): Float {
        if (n == 1) return 0f
        return ((i - offset + 1f) % n + n) % n - 1f
    }

    private fun applyTransforms() {
        val n = movies.size
        if (n == 0 || cards.size != n) return

        val w = (width - paddingLeft - paddingRight).toFloat()
        if (w <= 0f) return

        for (i in 0 until n) {
            val d = depthOf(i, n)
            depths[i] = d
            val v = cards[i]

            if (d <= -1f || d >= 3f) {
                v.visibility = View.INVISIBLE
                continue
            }
            v.visibility = View.VISIBLE

            if (d <= 0f) {
                // front card sliding out to the left
                v.scaleX = 1f
                v.scaleY = 1f
                v.translationX = d * w
                v.alpha = if (d > -0.7f) 1f else (1f + d) / 0.3f
            } else {
                // cards waiting behind
                val scale = max(0.6f, 1f - SCALE_STEP * d)
                v.scaleX = scale
                v.scaleY = scale
                v.translationX = d * peekPx + w * (1f - scale) / 2f
                v.alpha = when {
                    d <= 2f -> 1f
                    else -> 3f - d
                }
            }
        }

        // far cards first, front card LAST (= on top)
        drawOrder = (0 until n).sortedByDescending { depths[it] }.toIntArray()
        invalidate()
    }

    override fun getChildDrawingOrder(childCount: Int, drawingPosition: Int): Int {
        return if (drawOrder.size == childCount) drawOrder[drawingPosition] else drawingPosition
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        applyTransforms()
    }

    // ------------------------------------------------------------------ animation

    private fun animateTo(target: Int) {
        animator?.cancel()

        val a = ValueAnimator.ofFloat(offset, target.toFloat())
        a.duration = ANIM_MS
        a.interpolator = DecelerateInterpolator()
        a.addUpdateListener {
            offset = it.animatedValue as Float
            applyTransforms()
        }
        a.addListener(object : AnimatorListenerAdapter() {
            private var cancelled = false
            override fun onAnimationCancel(animation: Animator) {
                cancelled = true
            }

            override fun onAnimationEnd(animation: Animator) {
                if (!cancelled) {
                    offset = target.toFloat()
                    applyTransforms()
                    restartAuto()
                }
            }
        })
        animator = a
        a.start()
    }

    private fun restartAuto() {
        if (autoEnabled) {
            autoHandler.removeCallbacks(tick)
            autoHandler.postDelayed(tick, AUTO_MS)
        }
    }

    // ------------------------------------------------------------------ touch

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                tracker?.recycle()
                tracker = VelocityTracker.obtain()
                tracker?.addMovement(ev)
                downX = ev.x
                downY = ev.y
                lastX = ev.x
                dragging = false
                animator?.cancel()
                autoHandler.removeCallbacks(tick)
            }

            MotionEvent.ACTION_MOVE -> {
                tracker?.addMovement(ev)
                checkStartDrag(ev)
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!dragging) finishTouch(0f)
            }
        }
        return dragging
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        tracker?.addMovement(ev)

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (tracker == null) tracker = VelocityTracker.obtain()
                downX = ev.x
                downY = ev.y
                lastX = ev.x
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                checkStartDrag(ev)
                if (dragging) {
                    val cardW = max(1f, (width - paddingLeft - paddingRight).toFloat())
                    offset -= (ev.x - lastX) / cardW
                    lastX = ev.x
                    applyTransforms()
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    tracker?.computeCurrentVelocity(1000)
                    val vx = tracker?.xVelocity ?: 0f
                    dragging = false
                    finishTouch(vx)
                } else {
                    finishTouch(0f)
                }
            }
        }
        return true
    }

    private fun checkStartDrag(ev: MotionEvent) {
        if (dragging) return
        val dx = ev.x - downX
        val dy = ev.y - downY
        if (abs(dx) > touchSlop && abs(dx) > abs(dy)) {
            dragging = true
            lastX = ev.x
            parent?.requestDisallowInterceptTouchEvent(true)
        }
    }

    private fun finishTouch(vx: Float) {
        tracker?.recycle()
        tracker = null

        val n = movies.size
        if (n == 0) return

        val target = when {
            n > 1 && vx < -minFling -> floor(offset).toInt() + 1
            n > 1 && vx > minFling -> ceil(offset).toInt() - 1
            else -> offset.roundToInt()
        }

        if (abs(offset - target) > 0.001f) {
            animateTo(target)
        } else {
            offset = target.toFloat()
            applyTransforms()
            restartAuto()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        autoHandler.removeCallbacks(tick)
        animator?.cancel()
    }
}