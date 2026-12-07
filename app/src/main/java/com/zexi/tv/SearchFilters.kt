package com.zexi.tv

/** Filter logic for the search screen. */
object SearchFilters {

    const val ALL_TYPES = "All Types"
    const val ALL_LANGUAGES = "All Languages"
    const val ALL_GENRES = "All Genres"
    const val ALL_YEARS = "All Years"

    private const val MOVIES = "Movies"
    private const val TV_SHOWS = "TV Shows"
    private const val WEB_SERIES = "Web Series"
    private const val ANIME = "Anime"

    val types = listOf(ALL_TYPES, MOVIES, TV_SHOWS, WEB_SERIES, ANIME)

    /** Uses the "type" field. If it is empty, categories and genres are checked. */
    fun typeOf(movie: Movie): String {
        val type = movie.type.lowercase().filter { it.isLetter() }
        return when {
            type.contains("anime") -> ANIME
            type.contains("web") -> WEB_SERIES
            type.startsWith("tv") || type.contains("show") -> TV_SHOWS
            type.contains("series") -> WEB_SERIES
            type.isNotEmpty() -> MOVIES
            HomeCategories.matches(movie, "anime") || has(movie.genres, "anime") -> ANIME
            HomeCategories.matches(movie, "webseries") -> WEB_SERIES
            else -> MOVIES
        }
    }

    /** Language chips show in this order first; any other language found follows A to Z. */
    private val languageOrder = listOf("Hindi", "Telugu", "Tamil", "Kannada", "Malayalam", "English")

    fun languages(movies: List<Movie>): List<String> {
        val found = options(movies.map { it.language })
        val ordered = languageOrder.filter { pref -> found.any { it.equals(pref, ignoreCase = true) } }
        val others = found.filter { f -> languageOrder.none { it.equals(f, ignoreCase = true) } }
        return listOf(ALL_LANGUAGES) + ordered + others
    }

    fun genres(movies: List<Movie>) =
        listOf(ALL_GENRES) + options(movies.map { it.genres })

    /** Years found in the data, newest first. */
    fun years(movies: List<Movie>) =
        listOf(ALL_YEARS) + movies.map { it.year.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .sortedDescending()

    fun apply(
        movies: List<Movie>,
        query: String,
        type: String,
        language: String,
        genre: String,
        year: String
    ): List<Movie> = movies.filter { movie ->
        movie.title.contains(query, ignoreCase = true) &&
                (type == ALL_TYPES || typeOf(movie) == type) &&
                (language == ALL_LANGUAGES || has(movie.language, language)) &&
                (genre == ALL_GENRES || has(movie.genres, genre)) &&
                (year == ALL_YEARS || movie.year.trim() == year)
    }

    private fun split(text: String) =
        text.split(",", "/", "|", "&", ";").map { it.trim() }.filter { it.isNotEmpty() }

    private fun has(text: String, wanted: String) =
        split(text).any { it.equals(wanted, ignoreCase = true) }

    /** Every distinct value found in the data, A to Z. */
    private fun options(values: List<String>) =
        values.flatMap { split(it) }
            .distinctBy { it.lowercase() }
            .map { word -> word.replaceFirstChar { it.uppercase() } }
            .sorted()
}