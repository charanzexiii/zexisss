package com.zexi.tv

import com.google.firebase.firestore.Exclude

data class Movie(
    val id: String = "",
    val title: String = "",
    val rating: String = "",
    val embedUrl: String = "",
    val posterUrl: String = "",
    val description: String = "",
    val language: String = "",
    val embedUrl2: String = "",
    val embedUrl3: String = "",
    val serverLabels: String = "",        // old style: names of the 3 links, e.g. "Hindi,Telugu,Tamil"
    val server1Langs: String = "",        // NEW: "Hindi|url, Telugu|url, Tamil|url, English|url"
    val trailerUrl: String = "",
    val quality: String = "", // "HD" or "HDTC"
    val trending: Boolean = false,
    val hero: String = "",       // "trending" or "new" = show in the big hero card
    @get:Exclude val heroNo: Long = 0,        // number: bigger = added later. Hero shows the 4 biggest of each group
    @get:Exclude val heroAt: Long = 0,        // set automatically by the app: time the movie was first seen as hero
    @get:Exclude val createdAtMs: Long = 0,  // filled by the app: "createdAt" time, or the time this phone first saw the movie
    val categories: String = "", // e.g. "Romance, Marvel"
    val year: String = "",       // Firestore text field, e.g. "2026"
    val genres: String = "",     // Firestore text field, e.g. "Drama, Family"
    val type: String = "",       // Firestore text field: "Movie" or "TV Show"
    val episodeUrlTemplate: String = "",  // e.g. https://site/series/tt123/s-{ss}/ep-{ee}
    val episodes: String = "",            // episodes per season, e.g. "10,8,12" (optional with episodeLinks)
    val episodeLinks: String = ""         // one link per line: "S1E1|https://..." (or plain links in order)
)