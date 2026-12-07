package com.zexi.tv

import android.os.Handler
import android.os.Looper
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.QuerySnapshot
import com.google.firebase.firestore.Source
import java.util.concurrent.Executors

/**
 * One shared, cached copy of the "movies" collection for every screen.
 *
 * - 1st open of the app : shows the on-disk Firestore cache instantly, then quietly
 *                         refreshes from the server in the background.
 * - Home -> Search -> Category : served from memory, no network wait at all.
 * - Parsing runs off the main thread so the UI never freezes.
 */
object MovieRepository {

    private const val FRESH_MS = 30 * 1000L

    @Volatile private var cached: List<Movie>? = null
    @Volatile private var lastFetch = 0L
    @Volatile private var refreshing = false

    /** Debug text shown as a Toast on Home: where the list came from and what is first. */
    @Volatile var lastInfo = ""
    @Volatile private var source = "SERVER"

    /** Home screen sets this so it redraws as soon as fresh data arrives from the server. */
    @Volatile var onFresh: ((List<Movie>) -> Unit)? = null

    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    fun get(onData: (List<Movie>) -> Unit, onError: (Exception) -> Unit = {}) {
        val mem = cached

        // Quick switching between screens: reuse the list if it is under 30 seconds old.
        if (mem != null && System.currentTimeMillis() - lastFetch < FRESH_MS) {
            onData(mem)
            return
        }

        val col = FirebaseFirestore.getInstance().collection("movies")

        // Opening the app (or coming back after a while): ask the SERVER first,
        // so the old list is never shown before the new one.
        col.get(Source.SERVER)
            .addOnSuccessListener { snap ->
                source = "SERVER"
                parse(snap) { list ->
                    cached = list
                    lastFetch = System.currentTimeMillis()
                    onData(list)
                }
            }
            .addOnFailureListener { serverError ->
                // No internet / server problem -> use what we already have
                if (mem != null) {
                    onData(mem)
                } else {
                    col.get(Source.CACHE)
                        .addOnSuccessListener { snap ->
                            if (snap.isEmpty) {
                                onError(serverError)
                            } else {
                                source = "CACHE (server failed: " + serverError.message + ")"
                                parse(snap) { list ->
                                    cached = list
                                    onData(list)
                                    refresh() // keep trying the server in the background
                                }
                            }
                        }
                        .addOnFailureListener { e -> onError(e) }
                }
            }
    }

    /** Refresh again when the app comes back to the screen after more than [ms] milliseconds. */
    fun refreshIfStale(ms: Long) {
        if (System.currentTimeMillis() - lastFetch > ms) refresh()
    }

    /** Pull-to-refresh: always asks the server. [onDone] gets true if it worked. */
    fun forceRefresh(onDone: (Boolean) -> Unit) {
        FirebaseFirestore.getInstance().collection("movies").get(Source.SERVER)
            .addOnSuccessListener { snap ->
                source = "SERVER"
                parse(snap) { list ->
                    cached = list
                    lastFetch = System.currentTimeMillis()
                    onFresh?.invoke(list)
                    onDone(true)
                }
            }
            .addOnFailureListener { onDone(false) }
    }

    private fun fromServer(onData: (List<Movie>) -> Unit, onError: (Exception) -> Unit) {
        FirebaseFirestore.getInstance().collection("movies").get()
            .addOnSuccessListener { snap ->
                source = "SERVER"
                parse(snap) { list ->
                    cached = list
                    lastFetch = System.currentTimeMillis()
                    onData(list)
                }
            }
            .addOnFailureListener { onError(it) }
    }

    /** Silent background refresh. The next screen that opens gets the fresh list. */
    fun refresh() {
        if (refreshing) return
        refreshing = true
        FirebaseFirestore.getInstance().collection("movies").get(Source.SERVER)
            .addOnSuccessListener { snap ->
                source = "SERVER"
                parse(snap) { list ->
                    cached = list
                    lastFetch = System.currentTimeMillis()
                    refreshing = false
                    onFresh?.invoke(list)
                }
            }
            .addOnFailureListener { refreshing = false }
    }

    private fun parse(snap: QuerySnapshot, done: (List<Movie>) -> Unit) {
        val docs = snap.documents
        worker.execute {
            LocalFirstSeen.assign(docs)
            val list = docs
                .sortedWith(MovieSorting.newestFirst)
                .mapNotNull { d ->
                    try {
                        movieFrom(d)
                    } catch (e: Exception) {
                        // A field has the wrong type (for example heroNo saved as text)
                        android.util.Log.e("MovieParse", "Bad movie document " + d.id + ": " + e.message)
                        null
                    }
                }
            val dropped = docs.size - list.size
            lastInfo = source + ": " + docs.size + " docs" +
                    (if (dropped > 0) ", " + dropped + " could not be read (Logcat: MovieParse)" else "") +
                    "\nFirst: " + list.take(3).joinToString { it.title }
            main.post { done(list) }
        }
    }

    /**
     * Reads every field by hand, so a wrong type in Firebase (rating typed as a number,
     * year as a number, trending as text, heroAt as a Timestamp ...) can never make a movie
     * disappear from the app.
     */
    private fun movieFrom(d: com.google.firebase.firestore.DocumentSnapshot): Movie {
        fun text(name: String): String = when (val v = d.get(name)) {
            null -> ""
            is String -> v
            is Double -> if (v % 1.0 == 0.0) v.toLong().toString() else v.toString()
            is com.google.firebase.Timestamp -> v.toDate().time.toString()
            else -> v.toString()
        }
        fun flag(name: String): Boolean = when (val v = d.get(name)) {
            is Boolean -> v
            is Number -> v.toInt() != 0
            is String -> v.trim().lowercase() in setOf("true", "yes", "1", "y")
            else -> false
        }
        return Movie(
            id = d.id,
            title = text("title"),
            rating = text("rating"),
            embedUrl = text("embedUrl"),
            posterUrl = text("posterUrl"),
            description = text("description"),
            language = text("language"),
            embedUrl2 = text("embedUrl2"),
            embedUrl3 = text("embedUrl3"),
            serverLabels = text("serverLabels"),
            server1Langs = text("server1Langs"),
            trailerUrl = text("trailerUrl"),
            quality = text("quality"),
            trending = flag("trending"),
            hero = text("hero"),
            heroNo = millisOf(d.get("heroNo")),
            heroAt = millisOf(d.get("heroAt")),
            createdAtMs = MovieSorting.explicitMillis(d) ?: LocalFirstSeen.get(d.id) ?: 0L,
            categories = text("categories"),
            year = text("year"),
            genres = text("genres"),
            type = text("type"),
            episodeUrlTemplate = text("episodeUrlTemplate"),
            episodes = text("episodes"),
            episodeLinks = text("episodeLinks")
        )
    }

    /** Number, text ("123") or Firebase Timestamp -> a Long (Timestamp becomes milliseconds). */
    private fun millisOf(v: Any?): Long = when (v) {
        is com.google.firebase.Timestamp -> v.toDate().time
        is Number -> v.toLong()
        is String -> v.trim().toLongOrNull() ?: 0L
        else -> 0L
    }
}