package com.zexi.tv

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentSnapshot

/**
 * Order used everywhere: newest upload first.
 * 1) "createdAt" on the Firestore document (Timestamp, number or text) - newest first
 * 2) a movie with NO "createdAt": the time this phone first saw it (see [LocalFirstSeen]),
 *    so it keeps a fixed place and nothing is ever written to Firebase
 * 3) ties: the number at the end of the document ID, then the document ID itself
 */
object MovieSorting {

    val newestFirst: Comparator<DocumentSnapshot> =
        compareByDescending<DocumentSnapshot> { createdAtMillis(it) }
            .thenByDescending { it.id.takeLastWhile { c -> c.isDigit() }.toLongOrNull() ?: -1L }
            .thenByDescending { it.id }

    /** The time written in Firebase, or null if there is none (or it cannot be read). */
    fun explicitMillis(doc: DocumentSnapshot): Long? =
        when (val value = doc.get("createdAt")) {
            is Timestamp -> value.toDate().time
            is Number -> value.toLong()
            is String -> parseText(value)
            else -> null
        }

    private fun createdAtMillis(doc: DocumentSnapshot): Long =
        explicitMillis(doc) ?: LocalFirstSeen.get(doc.id) ?: Long.MAX_VALUE

    /** "createdAt" typed as text: epoch number, or a date like 2026-12-06 21:30:00 / 2026-12-06T21:30:00Z. */
    private fun parseText(text: String): Long? {
        val t = text.trim()
        t.toLongOrNull()?.let { return it }
        val formats = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX", "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mm:ss", "yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd HH:mm", "yyyy-MM-dd",
            "dd-MM-yyyy HH:mm:ss", "dd-MM-yyyy HH:mm", "dd-MM-yyyy", "dd/MM/yyyy HH:mm:ss", "dd/MM/yyyy"
        )
        for (f in formats) {
            try {
                return java.text.SimpleDateFormat(f, java.util.Locale.US).parse(t)!!.time
            } catch (e: Exception) { /* try the next format */ }
        }
        return null
    }
}

/**
 * Remembers on THIS phone when each movie without a "createdAt" was first seen.
 * - First run of this version: those movies go right below the newest movie that has a
 *   real "createdAt" (keeps them near the top, but a movie you dated yourself stays first).
 * - Later: a movie that appears without "createdAt" is new, so it goes on top.
 * The values are saved, so the order is the same after every reload and restart.
 */
object LocalFirstSeen {
    private const val INIT_KEY = "__initialized"
    private val seen = HashMap<String, Long>()
    private var loaded = false
    private var initialized = false

    private fun prefs() = FirebaseApp.getInstance().applicationContext
        .getSharedPreferences("first_seen", Context.MODE_PRIVATE)

    @Synchronized
    private fun load() {
        if (loaded) return
        loaded = true
        val p = prefs()
        initialized = p.getBoolean(INIT_KEY, false)
        for ((k, v) in p.all) if (v is Long) seen[k] = v
    }

    @Synchronized
    fun get(id: String): Long? {
        load()
        return seen[id]
    }

    /** Call with the full list of documents BEFORE sorting. */
    @Synchronized
    fun assign(docs: List<DocumentSnapshot>) {
        load()
        val missing = docs
            .filter { MovieSorting.explicitMillis(it) == null && it.id !in seen }
            .sortedWith(
                compareByDescending<DocumentSnapshot> { it.id.takeLastWhile { c -> c.isDigit() }.toLongOrNull() ?: -1L }
                    .thenByDescending { it.id }
            )                                    // index 0 = counts as the newest of them
        if (missing.isEmpty() && initialized) return

        val now = System.currentTimeMillis()
        val edit = prefs().edit()

        missing.forEachIndexed { i, d ->
            val t = if (!initialized) {
                val newestDated = docs.mapNotNull { MovieSorting.explicitMillis(it) }.maxOrNull()
                (newestDated?.minus(1000L) ?: now) - i
            } else {
                now + (missing.size - i)
            }
            seen[d.id] = t
            edit.putLong(d.id, t)
        }
        if (!initialized) {
            initialized = true
            edit.putBoolean(INIT_KEY, true)
        }
        edit.apply()
    }
}

/** A themed row on the Home screen ("Marvel Universe", "Horror" ...). */
data class HomeCategory(val title: String, val tag: String)

object HomeCategories {

    // To add a new row: add a line here, then put its tag in the movie's "categories" field.
    val all = listOf(
        HomeCategory("POPULAR WEB SERIES", "webseries"),
        HomeCategory("ROMANTIC MOVIES & SERIES", "romance"),
        HomeCategory("MARVEL UNIVERSEE", "marvel"),
        HomeCategory("HORROR", "horror") ,
        HomeCategory("MYSTERY AND THRILLER","thriller,mystery"),
        HomeCategory("ACTION AND CRIME","action,crime"),
        HomeCategory("FAMILY DRAMA","drama"),
        HomeCategory("FANTASY AND ADVENTURE","fantasy,adventure"),
        HomeCategory("POPULAR COMEDY","comedy")


    )

    /** True if the movie's "categories" text contains the tag (case/space/dash insensitive). */
    fun matches(movie: Movie, tag: String): Boolean {
        val want = normalize(tag)
        return movie.categories.split(",", "/", "|", "&", ";")
            .any { normalize(it) == want }
    }

    private fun normalize(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
}