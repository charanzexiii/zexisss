package com.zexi.tv

import android.os.Handler
import android.os.Looper
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.QuerySnapshot
import com.google.firebase.firestore.Source
import java.util.concurrent.Executors

/**
 * One shared, cached copy of the "channels" collection.
 *
 * - Prefetched when the app starts (see MainActivity), so Live TV opens instantly.
 * - If not in memory yet, shows the on-disk Firestore cache instantly,
 *   then quietly refreshes from the server in the background.
 */
object ChannelRepository {

    private const val STALE_MS = 5 * 60 * 1000L

    @Volatile private var cached: List<Channel>? = null
    @Volatile private var lastFetch = 0L
    @Volatile private var refreshing = false

    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    /** Returns the in-memory list right now, or null if nothing is loaded yet. */
    fun peek(): List<Channel>? = cached

    fun get(onData: (List<Channel>) -> Unit = {}, onError: (Exception) -> Unit = {}) {
        val mem = cached
        if (mem != null) {
            onData(mem)
            if (System.currentTimeMillis() - lastFetch > STALE_MS) refresh()
            return
        }

        val col = FirebaseFirestore.getInstance().collection("channels")

        // 1) Disk cache = instant
        col.get(Source.CACHE)
            .addOnSuccessListener { snap ->
                if (snap.isEmpty) {
                    fromServer(onData, onError)
                } else {
                    parse(snap) { list ->
                        cached = list
                        onData(list)
                        refresh() // 2) update from the server silently
                    }
                }
            }
            .addOnFailureListener { fromServer(onData, onError) }
    }

    private fun fromServer(onData: (List<Channel>) -> Unit, onError: (Exception) -> Unit) {
        FirebaseFirestore.getInstance().collection("channels").get()
            .addOnSuccessListener { snap ->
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
        FirebaseFirestore.getInstance().collection("channels").get(Source.SERVER)
            .addOnSuccessListener { snap ->
                parse(snap) { list ->
                    cached = list
                    lastFetch = System.currentTimeMillis()
                    refreshing = false
                }
            }
            .addOnFailureListener { refreshing = false }
    }

    private fun parse(snap: QuerySnapshot, done: (List<Channel>) -> Unit) {
        val docs = snap.documents
        worker.execute {
            val list = docs.mapNotNull { it.toObject(Channel::class.java) }
            main.post { done(list) }
        }
    }
}