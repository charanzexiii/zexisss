package com.zexi.tv

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.bumptech.glide.Glide

class MovieDetailActivity : AppCompatActivity() {

    private lateinit var trailerWebView: WebView

    // The movie's links + language names, handed to the player so it can offer a language picker
    private var langUrls: List<String> = emptyList()
    private var langLabels: List<String> = emptyList()

    // Every playable episode (season, episode, url) in order - filled once the show's episodes load.
    // Used so WATCH NOW can start episode 1 *with* the playlist (-> "Episodes" button in the player).
    private var episodePlaylist: List<Triple<Int, Int, String>> = emptyList()

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {

        super.onCreate(savedInstanceState)

        setContentView(R.layout.activity_movie_detail)

        // RECEIVE MOVIE INFORMATION
        val title = intent.getStringExtra("title") ?: ""
        val url1 = intent.getStringExtra("url1") ?: ""
        val url2 = intent.getStringExtra("url2") ?: ""
        val url3 = intent.getStringExtra("url3") ?: ""
        val serverLabels = (intent.getStringExtra("serverLabels") ?: "")
            .split(",").map { it.trim() }
        val server1Langs = intent.getStringExtra("server1Langs") ?: ""   // NEW
        val s1Langs = parseServer1Langs(server1Langs)                    // NEW
        val newMode = s1Langs.isNotEmpty()                               // NEW
        if (newMode) {
            // Server 1 = several languages, Server 2 / 3 = separate links
            langLabels = s1Langs.map { it.first }
            langUrls = s1Langs.map { it.second }
        } else {
            // old behaviour
            langUrls = listOf(url1, url2, url3)
            langLabels = (0..2).map { serverLabels.getOrNull(it).orEmpty() }
        }
        val play1 = if (newMode) s1Langs.first().second else url1        // NEW
        val imageUrl = intent.getStringExtra("imageUrl") ?: ""
        val description = intent.getStringExtra("description") ?: ""
        val language = intent.getStringExtra("language") ?: ""
        val rating = intent.getStringExtra("rating") ?: ""
        val trailerUrl = intent.getStringExtra("trailerUrl") ?: ""
        val quality = intent.getStringExtra("quality") ?: ""
        val year = intent.getStringExtra("year") ?: ""
        val genres = intent.getStringExtra("genres") ?: ""
        val categories = intent.getStringExtra("categories") ?: ""

        // FIND XML VIEWS
        val backButton = findViewById<TextView>(R.id.detailBackBtn)
        val titleView = findViewById<TextView>(R.id.detailTitle)
        val descView = findViewById<TextView>(R.id.detailDescription)
        val imageView = findViewById<ImageView>(R.id.detailImage)
        val watchNowBtn = findViewById<TextView>(R.id.watchNowBtn)
        val playOverlay = findViewById<ImageView>(R.id.playOverlayBtn)
        val server1Btn = findViewById<TextView>(R.id.server1Btn)
        val server2Btn = findViewById<TextView>(R.id.server2Btn)
        val server3Btn = findViewById<TextView>(R.id.server3Btn)
        val addToListContainer = findViewById<View>(R.id.addToListContainer)
        val addToListBtn = findViewById<TextView>(R.id.addToListBtn)
        val blurredBackground = findViewById<ImageView>(R.id.blurredBackground)

        trailerWebView = findViewById(R.id.detailTrailerWebView)

        // DISPLAY MOVIE INFORMATION
        titleView.text = title
        descView.text = description

        // Year • rating • language line, genre chips and HD/HDTC stamp
        bindMeta(findViewById(R.id.detailMeta), year, rating, language)
        bindGenres(
            findViewById(R.id.genreScroll),
            findViewById(R.id.genreContainer),
            genres.ifBlank { categories }
        )
        QualityBadge.bind(findViewById(R.id.detailQuality), quality)

        // Rate / Share
        findViewById<View>(R.id.rateBtn).setOnClickListener {
            Toast.makeText(this, "Thanks for your feedback!", Toast.LENGTH_SHORT).show()
        }
        findViewById<View>(R.id.shareBtn).setOnClickListener {
            val label = if (year.isNotBlank()) "$title ($year)" else title
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, "Check out \"$label\"!")
            }
            startActivity(Intent.createChooser(send, "Share"))
        }

        // Load image into the hidden image view (used for data)
        Glide.with(this)
            .load(imageUrl)
            .placeholder(android.R.drawable.ic_menu_gallery)
            .into(imageView)

        // Load image into the backdrop
        Glide.with(this)
            .load(imageUrl)
            .into(blurredBackground)

        // BACK BUTTON
        backButton.setOnClickListener {
            finish()
        }

        // HIDE UNAVAILABLE SERVERS
        server2Btn.visibility = if (url2.isBlank()) View.GONE else View.VISIBLE
        server3Btn.visibility = if (url3.isBlank()) View.GONE else View.VISIBLE

        // CREATE MOVIE OBJECT
        val currentMovie = Movie(
            title = title,
            rating = rating,
            embedUrl = url1,
            posterUrl = imageUrl,
            description = description,
            language = language,
            embedUrl2 = url2,
            embedUrl3 = url3,
            serverLabels = serverLabels.joinToString(","),
            server1Langs = server1Langs,
            trailerUrl = trailerUrl,
            quality = quality,
            categories = categories,
            year = year,
            genres = genres
        )

        // INITIAL MY LIST STATE
        updateMyListButton(addToListBtn, title)

        // SERIES: season tabs + episode list (only if the movie has episode fields)
        loadEpisodes(title)

        // ADD OR REMOVE FROM MY LIST
        addToListContainer.setOnClickListener {

            val alreadyAdded = MyListHelper.getMyList(this).any { it.title == title }

            if (alreadyAdded) {
                MyListHelper.removeMovie(this, currentMovie)
                Toast.makeText(this, "Removed from My List", Toast.LENGTH_SHORT).show()
            } else {
                MyListHelper.addMovie(this, currentMovie)
                Toast.makeText(this, "Added to My List", Toast.LENGTH_SHORT).show()
            }

            updateMyListButton(addToListBtn, title)
        }

        // CONFIGURE AND LOAD TRAILER
        configureTrailerWebView()

        val trailerThumb = findViewById<ImageView>(R.id.trailerThumb)
        val trailerPlayBtn = findViewById<TextView>(R.id.trailerPlayBtn)
        val trailerVideoId = if (trailerUrl.isNotBlank()) getYouTubeVideoId(trailerUrl) else null

        if (trailerVideoId != null) {
            Glide.with(this)
                .load("https://img.youtube.com/vi/$trailerVideoId/hqdefault.jpg")
                .into(trailerThumb)

            val startTrailer = View.OnClickListener {
                trailerThumb.visibility = View.GONE
                trailerPlayBtn.visibility = View.GONE
                loadTrailer(trailerUrl)
            }
            trailerThumb.setOnClickListener(startTrailer)
            trailerPlayBtn.setOnClickListener(startTrailer)
        } else {
            // No trailer link: hide the whole trailer section
            findViewById<View>(R.id.trailerSection).visibility = View.GONE
        }

        // MORE LIKE THIS (movies that share a genre with this one)
        loadMoreLikeThis(title, genres.ifBlank { categories })

        // WATCH NOW
        watchNowBtn.setOnClickListener { watchNow(title, play1) }

        // POSTER PLAY BUTTON
        playOverlay.setOnClickListener { watchNow(title, play1) }

        // SERVERS
        // Server 1 always opens the language picker; in the new mode Server 2/3 play alone
        server1Btn.setOnClickListener { playVideo(title, play1, true) }
        server2Btn.setOnClickListener { playVideo(title, url2, !newMode) }
        server3Btn.setOnClickListener { playVideo(title, url3, !newMode) }
    }

    // ---------------------------------------------------------------- EPISODES

    /** Looks the title up in the shared movie list to get its episode fields. */
    private fun loadEpisodes(title: String) {
        MovieRepository.get(onData = { list ->
            val movie = list.firstOrNull { it.title == title }
            if (movie != null && !isFinishing) bindEpisodes(title, movie)
        })
    }

    private fun episodeUrl(template: String, season: Int, episode: Int): String =
        template
            .replace("{ss}", "%02d".format(season))
            .replace("{ee}", "%02d".format(episode))
            .replace("{s}", season.toString())
            .replace("{e}", episode.toString())

    /**
     * Firestore field "episodeLinks", one episode per line:
     *   S1E1|https://turboembed.com/aaaa
     *   S1E2|https://turboembed.com/bbbb
     *   S2E1|https://turboembed.com/cccc
     * (also accepted: 1x1|url, 1-1|url). Plain links with no tag are used in order,
     * split into seasons by the "episodes" counts (or all in season 1 if that is empty).
     */
    private fun parseEpisodeLinks(raw: String, counts: List<Int>): Map<Pair<Int, Int>, String> {
        val out = LinkedHashMap<Pair<Int, Int>, String>()
        val tagged = Regex("""^[sS]?(\d+)\s*[eExX\-]\s*[eE]?(\d+)\s*\|\s*(\S+)$""")
        val plain = ArrayList<String>()
        for (line in raw.lines().map { it.trim() }.filter { it.isNotEmpty() }) {
            val m = tagged.matchEntire(line)
            if (m != null) {
                out[m.groupValues[1].toInt() to m.groupValues[2].toInt()] = m.groupValues[3]
            } else if (line.startsWith("http", ignoreCase = true)) {
                plain.add(line)
            }
        }
        var season = 1
        var ep = 0
        for (u in plain) {
            ep++
            if (counts.isNotEmpty() && season <= counts.size && ep > counts[season - 1]) {
                season++; ep = 1
            }
            if (!out.containsKey(season to ep)) out[season to ep] = u
        }
        return out
    }

    private fun bindEpisodes(baseTitle: String, m: Movie) {
        val template = m.episodeUrlTemplate.trim()
        var counts = m.episodes.split(",").mapNotNull { it.trim().toIntOrNull() }.filter { it > 0 }
        val links = parseEpisodeLinks(m.episodeLinks, counts)
        if (counts.isEmpty() && links.isNotEmpty()) {
            val maxSeason = links.keys.maxOf { it.first }
            counts = (1..maxSeason).map { s -> links.keys.filter { it.first == s }.maxOfOrNull { it.second } ?: 0 }
        }
        if ((template.isBlank() && links.isEmpty()) || counts.isEmpty()) return

        // Ordered list of every playable episode (all seasons) for "next episode"
        val flat = ArrayList<Triple<Int, Int, String>>()
        for (sIdx in counts.indices) {
            for (eNo in 1..counts[sIdx]) {
                val u = links[(sIdx + 1) to eNo]
                    ?: if (template.isNotBlank()) episodeUrl(template, sIdx + 1, eNo) else ""
                if (u.isNotBlank()) flat.add(Triple(sIdx + 1, eNo, u))
            }
        }

        episodePlaylist = flat

        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        findViewById<View>(R.id.episodeSection).visibility = View.VISIBLE
        val seasonScroll = findViewById<View>(R.id.seasonScroll)
        val seasonBox = findViewById<LinearLayout>(R.id.seasonContainer)
        val epBox = findViewById<LinearLayout>(R.id.episodeContainer)
        seasonScroll.visibility = if (counts.size > 1) View.VISIBLE else View.GONE

        fun showSeason(season: Int) {
            for (i in 0 until seasonBox.childCount) {
                seasonBox.getChildAt(i).setBackgroundResource(
                    if (i + 1 == season) R.drawable.bg_chip_active else R.drawable.bg_chip_idle
                )
            }
            epBox.removeAllViews()
            for (ep in 1..counts[season - 1]) {
                val row = TextView(this).apply {
                    text = "\u25B6   Episode $ep"
                    setTextColor(Color.WHITE)
                    textSize = 15f
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(18), 0, dp(18), 0)
                    setBackgroundResource(R.drawable.bg_server_pill)
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        val idx = flat.indexOfFirst { it.first == season && it.second == ep }
                        if (idx >= 0) {
                            playEpisode(baseTitle, flat, idx)
                        } else {
                            Toast.makeText(
                                this@MovieDetailActivity,
                                "This episode is not available",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
                epBox.addView(
                    row,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, dp(52)
                    ).apply { topMargin = dp(8) }
                )
            }
        }

        seasonBox.removeAllViews()
        counts.indices.forEach { i ->
            val chip = TextView(this).apply {
                text = "Season ${i + 1}"
                setTextColor(Color.WHITE)
                textSize = 14f
                setPadding(dp(18), dp(9), dp(18), dp(9))
                setOnClickListener { showSeason(i + 1) }
            }
            seasonBox.addView(
                chip,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(8) }
            )
        }
        showSeason(1)
    }

    /** Plays episode [index] of [list] and hands the whole list to the player (top-right Episodes panel). */
    private fun playEpisode(baseTitle: String, list: List<Triple<Int, Int, String>>, index: Int) {
        val e = list[index]
        playVideo(
            "$baseTitle  S${e.first} E${e.second}", e.third,
            epUrls = list.map { it.third },
            epTitles = list.map { "$baseTitle  S${it.first} E${it.second}" },
            epIndex = index,
            epSeasons = list.map { it.first },
            epNums = list.map { it.second }
        )
    }

    /** WATCH NOW: for a TV show start the first episode with the playlist, otherwise play normally. */
    private fun watchNow(title: String, defaultUrl: String) {
        if (episodePlaylist.isNotEmpty()) playEpisode(title, episodePlaylist, 0)
        else playVideo(title, defaultUrl, true)
    }

    /** "Hindi|url, Telugu|url" (or one per line) -> [("Hindi","url"), ("Telugu","url")] */
    private fun parseServer1Langs(raw: String): List<Pair<String, String>> =
        raw.split(Regex("\\n|,\\s*(?=[^|,/]+\\|)"))
            .mapNotNull { entry ->
                val i = entry.indexOf('|')
                if (i <= 0) return@mapNotNull null
                val label = entry.substring(0, i).trim()
                val url = entry.substring(i + 1).trim()
                if (label.isEmpty() || url.isBlank()) null else label to url
            }

    // PLAY MOVIE
    private fun playVideo(
        title: String,
        url: String,
        withLanguages: Boolean = false,
        epUrls: List<String>? = null,
        epTitles: List<String>? = null,
        epIndex: Int = -1,
        epSeasons: List<Int>? = null,
        epNums: List<Int>? = null
    ) {
        if (url.isBlank()) {
            Toast.makeText(this, "This server is not available", Toast.LENGTH_SHORT).show()
            return
        }

        // Direct video links -> native player (brightness / volume / +-10s controls).
        // Anything else (embed pages) -> WebView player as before.
        val target = if (isDirectVideo(url)) NativePlayerActivity::class.java
        else PlayerActivity::class.java
        val playerIntent = Intent(this, target).apply {
            putExtra("title", title)
            putExtra("url", url)
            // Episode playlist -> the player offers "Play next episode" when one ends
            if (epUrls != null && epIndex >= 0) {
                putStringArrayListExtra("epUrls", ArrayList(epUrls))
                putStringArrayListExtra("epTitles", ArrayList(epTitles ?: emptyList()))
                putExtra("epIndex", epIndex)
                putIntegerArrayListExtra("epSeasons", ArrayList(epSeasons ?: emptyList()))
                putIntegerArrayListExtra("epNums", ArrayList(epNums ?: emptyList()))
            }
            // Language picker in the player (episodes never get one)
            if (withLanguages && langLabels.any { it.isNotEmpty() }) {
                putStringArrayListExtra("langUrls", ArrayList(langUrls))
                putStringArrayListExtra("langLabels", ArrayList(langLabels))
            }
        }
        startActivity(playerIntent)
    }

    private fun isDirectVideo(url: String): Boolean {
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return listOf(".mp4", ".m3u8", ".mkv", ".webm", ".mov", ".m4v").any { path.endsWith(it) }
    }

    // CONFIGURE TRAILER WEBVIEW
    @SuppressLint("SetJavaScriptEnabled")
    private fun configureTrailerWebView() {
        trailerWebView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            loadWithOverviewMode = true
            useWideViewPort = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        }
        trailerWebView.webViewClient = WebViewClient()
        trailerWebView.webChromeClient = WebChromeClient()
    }

    // LOAD YOUTUBE TRAILER
    private fun loadTrailer(url: String) {
        val videoId = getYouTubeVideoId(url)
        if (videoId == null) {
            Toast.makeText(this, "Invalid YouTube trailer URL", Toast.LENGTH_SHORT).show()
            return
        }

        val appId = applicationContext.packageName
        val appBaseUrl = "https://$appId/"

        val html = """
            <!DOCTYPE html>
            <html>
            <head>
                <meta name="viewport" content="width=device-width, initial-scale=1.0">
                <style>
                    * { margin: 0; padding: 0; }
                    html, body { width: 100%; height: 100%; background: black; overflow: hidden; }
                    iframe { width: 100%; height: 100%; border: 0; }
                </style>
            </head>
            <body>
                <iframe src="https://www.youtube.com/embed/$videoId?autoplay=1&controls=0&fs=0&rel=0&modestbranding=1&iv_load_policy=3&disablekb=1&playsinline=1" 
                allow="accelerometer; autoplay; encrypted-media; gyroscope; picture-in-picture; web-share" 
                allowfullscreen>
                </iframe>
            </body>
            </html>
        """.trimIndent()

        trailerWebView.visibility = View.VISIBLE
        trailerWebView.loadDataWithBaseURL(appBaseUrl, html, "text/html", "UTF-8", null)
    }

    // EXTRACT YOUTUBE VIDEO ID
    private fun getYouTubeVideoId(url: String): String? {
        return try {
            val uri = Uri.parse(url)
            val host = uri.host ?: return null

            when {
                host.contains("youtu.be") -> uri.lastPathSegment
                host.contains("youtube.com") -> {
                    when {
                        uri.path?.startsWith("/embed/") == true -> uri.lastPathSegment
                        uri.path?.startsWith("/shorts/") == true -> uri.lastPathSegment
                        uri.path?.startsWith("/live/") == true -> uri.lastPathSegment
                        else -> uri.getQueryParameter("v")
                    }
                }
                else -> null
            }
        } catch (e: Exception) {
            null
        }
    }

    // UPDATE MY LIST BUTTON
    private fun updateMyListButton(button: TextView, movieTitle: String) {
        val isAdded = MyListHelper.getMyList(this).any { it.title == movieTitle }

        if (isAdded) {
            button.text = "✓"
            button.setTextColor(Color.parseColor("#4CAF50"))
        } else {
            button.text = "+"
            button.setTextColor(Color.WHITE)
        }
    }

    // "2026  •  ★ 7.8  •  Telugu, Hindi"  (rating in gold; hidden when empty)
    private fun bindMeta(view: TextView, year: String, rating: String, language: String) {
        val gold = Color.parseColor("#EAB437")
        val sb = SpannableStringBuilder()

        fun addPart(text: String, color: Int? = null) {
            if (sb.isNotEmpty()) sb.append("   •   ")
            val start = sb.length
            sb.append(text)
            if (color != null) {
                sb.setSpan(
                    ForegroundColorSpan(color),
                    start, sb.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
        }

        if (year.isNotBlank()) addPart(year.trim())
        if (rating.isNotBlank()) addPart("★ ${rating.trim()}", gold)

        // Show ALL languages
        val langs = language.split(",", "/", "|", "&")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (langs.isNotEmpty()) addPart(langs.joinToString(", "))

        if (sb.isEmpty()) {
            view.visibility = View.GONE
        } else {
            view.text = sb
            view.visibility = View.VISIBLE
        }
    }

    // Rounded genre chips: "drama, webseries" -> [Drama] [Web Series]
    private fun bindGenres(scroll: HorizontalScrollView, container: LinearLayout, raw: String) {
        container.removeAllViews()

        val names = raw.split(",", "/", "|", "&", ";")
            .map { prettyGenre(it) }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(6)

        if (names.isEmpty()) {
            scroll.visibility = View.GONE
            return
        }

        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        names.forEachIndexed { index, name ->
            val chip = TextView(this).apply {
                text = name
                setTextColor(Color.parseColor("#EEEEEE"))
                textSize = 12.5f
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.bg_genre_chip)
                setPadding(dp(14), dp(7), dp(14), dp(7))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { if (index > 0) marginStart = dp(8) }
            }
            container.addView(chip)
        }
        scroll.visibility = View.VISIBLE
    }

    private fun prettyGenre(tag: String): String {
        val t = tag.trim()
        if (t.isEmpty()) return ""
        return when (t.lowercase().filter { it.isLetterOrDigit() }) {
            "webseries" -> "Web Series"
            "scifi" -> "Sci-Fi"
            else -> t.split(" ").filter { it.isNotEmpty() }
                .joinToString(" ") { w -> w.replaceFirstChar { c -> c.uppercase() } }
        }
    }

    // ---------------------------------------------------------------- MORE LIKE THIS

    /** "Action, Drama" -> {"action","drama"} (ignores case, spaces and dashes). */
    private fun genreTags(raw: String): Set<String> =
        raw.split(",", "/", "|", "&", ";")
            .map { t -> t.lowercase().filter { it.isLetterOrDigit() } }
            .filter { it.isNotEmpty() }
            .toSet()

    /** Finds other movies that share genres with this one; most shared genres first, then newest. */
    private fun loadMoreLikeThis(currentTitle: String, rawGenres: String) {
        val wanted = genreTags(rawGenres)
        if (wanted.isEmpty()) return

        MovieRepository.get(onData = { all ->
            if (!isFinishing && !isDestroyed) {
                val similar = all
                    .filter { it.title != currentTitle }
                    .map { m -> m to genreTags(m.genres.ifBlank { m.categories }).count { it in wanted } }
                    .filter { it.second > 0 }
                    .sortedWith(
                        compareByDescending<Pair<Movie, Int>> { it.second }
                            .thenByDescending { it.first.createdAtMs }
                    )
                    .take(12)
                    .map { it.first }
                showMoreLikeThis(similar)
            }
        })
    }

    private fun showMoreLikeThis(movies: List<Movie>) {
        if (movies.isEmpty()) return

        val section = findViewById<View>(R.id.moreLikeSection)
        val grid = findViewById<android.widget.GridLayout>(R.id.moreLikeGrid)
        grid.removeAllViews()
        grid.columnCount = 3

        val inflater = android.view.LayoutInflater.from(this)

        for (movie in movies) {
            val item = inflater.inflate(R.layout.item_movie_grid, grid, false)

            item.findViewById<TextView>(R.id.gridTitle).text = movie.title

            LanguageBadges.bind(item.findViewById(R.id.languageBadges), movie.language, 4)
            QualityBadge.bind(item.findViewById(R.id.qualityBadge), movie.quality)
            YearBadge.bind(item.findViewById(R.id.yearBadge), movie.year)

            Glide.with(this)
                .load(movie.posterUrl)
                .into(item.findViewById<ImageView>(R.id.gridPoster))

            item.setOnClickListener { openMovie(movie) }

            // 3 equal-width columns
            val lp = android.widget.GridLayout.LayoutParams(
                android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED),
                android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED, 1f)
            )
            lp.width = 0
            lp.height = android.view.ViewGroup.LayoutParams.WRAP_CONTENT

            grid.addView(item, lp)
        }

        section.visibility = View.VISIBLE
    }

    /** Opens another movie's detail page (Back returns to this one). */
    private fun openMovie(movie: Movie) {
        val i = Intent(this, MovieDetailActivity::class.java).apply {
            putExtra("title", movie.title)
            putExtra("url1", movie.embedUrl)
            putExtra("url2", movie.embedUrl2)
            putExtra("url3", movie.embedUrl3)
            putExtra("serverLabels", movie.serverLabels)
            putExtra("server1Langs", movie.server1Langs)
            putExtra("trailerUrl", movie.trailerUrl)
            putExtra("imageUrl", movie.posterUrl)
            putExtra("description", movie.description)
            putExtra("language", movie.language)
            putExtra("rating", movie.rating)
            putExtra("quality", movie.quality)
            putExtra("year", movie.year)
            putExtra("genres", movie.genres)
            putExtra("categories", movie.categories)
        }
        startActivity(i)
    }

    // CLEAN UP WEBVIEW
    override fun onDestroy() {
        if (::trailerWebView.isInitialized) {
            trailerWebView.stopLoading()
            trailerWebView.loadUrl("about:blank")
            trailerWebView.removeAllViews()
            trailerWebView.destroy()
        }
        super.onDestroy()
    }
}