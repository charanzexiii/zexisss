
package com.zexi.tv

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.bumptech.glide.Glide

class MainActivity : AppCompatActivity() {

    private var allMovies = listOf<Movie>()

    // Languages from Firebase Remote Config
    private val languages get() = AppConfig.languages

    private lateinit var heroStack: HeroStackView

    // Notification movie ID
    private var pendingMovieId: String? = null

    // Track current selected language
    private var selectedLanguage = "All"

    // Track whether movies have loaded
    private var moviesLoaded = false

    override fun onCreate(savedInstanceState: Bundle?) {

        val splashScreen = installSplashScreen()
        super.onCreate(savedInstanceState)

        setContentView(R.layout.activity_main)

        heroStack = findViewById(R.id.heroStack)

        // ---- Firebase Remote Config ----
        AppConfig.init {
            runOnUiThread {

                // Apply updated Firebase settings
                if (moviesLoaded) {
                    setupLanguageFilters()
                    loadMovies(selectedLanguage)
                }

                // Show maintenance, update and announcement messages
                AppConfig.showMessagesIfAny(this)
            }
        }

        // ---- Push Notifications ----

        pendingMovieId = intent.getStringExtra("movieId")

        NotificationHelper.createChannel(this)

        com.google.firebase.messaging.FirebaseMessaging
            .getInstance()
            .subscribeToTopic("all")

        if (
            android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(
                android.Manifest.permission.POST_NOTIFICATIONS
            ) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(
                arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),
                101
            )
        }

        // ---- Splash Screen ----

        var isReady = false

        splashScreen.setKeepOnScreenCondition {
            !isReady
        }

        // ---- Load Movies from Firebase ----

        MovieRepository.get(

            onData = { movies ->

                allMovies = movies
                moviesLoaded = true

                setupLanguageFilters()

                loadMovies(selectedLanguage)

                openPendingMovie()

                isReady = true
            },

            onError = { exception ->

                android.util.Log.e(
                    "FirebaseError",
                    "Error getting documents.",
                    exception
                )

                isReady = true
            }
        )

        // ---- Fresh Movie Updates ----

        MovieRepository.onFresh = { fresh ->

            if (fresh != allMovies) {

                allMovies = fresh

                if (
                    findViewById<View>(
                        R.id.homeSections
                    ).visibility == View.VISIBLE
                ) {
                    loadMovies(selectedLanguage)
                }
            }
        }

        // ---- Pull to Refresh ----

        val swipe =
            findViewById<androidx.swiperefreshlayout.widget.SwipeRefreshLayout>(
                R.id.swipeRefresh
            )

        swipe.setColorSchemeColors(
            android.graphics.Color.parseColor("#F5C518")
        )

        swipe.setProgressBackgroundColorSchemeColor(
            android.graphics.Color.parseColor("#1A1D24")
        )

        swipe.setOnRefreshListener {

            MovieRepository.forceRefresh { ok ->

                swipe.isRefreshing = false

                if (!ok) {

                    android.widget.Toast.makeText(
                        this,
                        "Could not refresh. Check your internet.",
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }

        // ---- Search Button ----

        findViewById<View>(R.id.searchIcon).setOnClickListener {

            startActivity(
                Intent(this, SearchResultsActivity::class.java)
            )
        }

        // ---- Profile Button ----

        findViewById<View>(R.id.profileIcon).setOnClickListener {

            BottomNavHelper.open(this, NavTab.PROFILE)
        }

        // ---- Warm up Live TV Channels ----

        ChannelRepository.get()

        // ---- Bottom Navigation ----

        BottomNavHelper.setup(this, NavTab.HOME)

        // Movie ordering comes from Firebase createdAt.
    }

    // =====================================================
    // LANGUAGE FILTERS
    // =====================================================

    private fun setupLanguageFilters() {

        val langContainer =
            findViewById<LinearLayout>(
                R.id.languageContainer
            )

        // Remove old buttons before rebuilding
        langContainer.removeAllViews()

        val availableLanguages = languages

        // If selected language no longer exists, return to All
        if (
            selectedLanguage != "All" &&
            !availableLanguages.contains(selectedLanguage)
        ) {
            selectedLanguage = "All"
        }

        val inflater = LayoutInflater.from(this)

        for (lang in availableLanguages) {

            val btn = inflater.inflate(
                R.layout.item_language,
                langContainer,
                false
            ) as TextView

            btn.text = lang

            // Restore selected language appearance
            if (lang == selectedLanguage) {

                btn.setBackgroundColor(AppConfig.accentColor)
                btn.setTextColor(Color.BLACK)

            } else {

                btn.setBackgroundResource(
                    R.drawable.bg_language_btn
                )

                btn.setTextColor(Color.WHITE)
            }

            btn.setOnClickListener {

                selectedLanguage = lang

                // Update all button appearances
                for (i in 0 until langContainer.childCount) {

                    val child =
                        langContainer.getChildAt(i) as TextView

                    if (child.text.toString() == lang) {

                        child.setBackgroundColor(
                            AppConfig.accentColor
                        )

                        child.setTextColor(Color.BLACK)

                    } else {

                        child.setBackgroundResource(
                            R.drawable.bg_language_btn
                        )

                        child.setTextColor(Color.WHITE)
                    }
                }

                loadMovies(lang)
            }

            langContainer.addView(btn)
        }
    }

    // =====================================================
    // LOAD MOVIES
    // =====================================================

    private fun loadMovies(language: String) {

        selectedLanguage = language

        val homeSections =
            findViewById<View>(R.id.homeSections)

        val languageTitle =
            findViewById<TextView>(R.id.languageTitle)

        val languageGrid =
            findViewById<GridLayout>(R.id.languageGrid)

        if (language == "All") {

            languageTitle.visibility = View.GONE

            languageGrid.visibility = View.GONE

            homeSections.visibility = View.VISIBLE

            displayMovies(allMovies)

            return
        }

        heroStack.stopAutoPlay()

        homeSections.visibility = View.GONE

        val filteredMovies = allMovies.filter {

            it.language.contains(
                language,
                ignoreCase = true
            )
        }

        languageTitle.text =
            if (filteredMovies.isEmpty()) {

                "No $language movies yet"

            } else {

                "$language Movies (${filteredMovies.size})"
            }

        languageTitle.visibility = View.VISIBLE

        showLanguageGrid(
            languageGrid,
            filteredMovies
        )

        languageGrid.visibility =
            if (filteredMovies.isEmpty()) {
                View.GONE
            } else {
                View.VISIBLE
            }
    }

    // =====================================================
    // LANGUAGE MOVIE GRID
    // =====================================================

    private fun showLanguageGrid(
        grid: GridLayout,
        movies: List<Movie>
    ) {

        grid.removeAllViews()

        grid.columnCount = 3

        val inflater = LayoutInflater.from(this)

        for (movie in movies) {

            val item = inflater.inflate(
                R.layout.item_movie_grid,
                grid,
                false
            )

            item.findViewById<TextView>(
                R.id.gridTitle
            ).text = movie.title

            LanguageBadges.bind(
                item.findViewById(R.id.languageBadges),
                movie.language,
                4
            )

            QualityBadge.bind(
                item.findViewById(R.id.qualityBadge),
                movie.quality
            )

            YearBadge.bind(
                item.findViewById(R.id.yearBadge),
                movie.year
            )

            Glide.with(this)
                .load(movie.posterUrl)
                .into(
                    item.findViewById<ImageView>(
                        R.id.gridPoster
                    )
                )

            item.setOnClickListener {
                openDetail(movie)
            }

            // Three equal-width columns
            val lp = GridLayout.LayoutParams(
                GridLayout.spec(
                    GridLayout.UNDEFINED
                ),
                GridLayout.spec(
                    GridLayout.UNDEFINED,
                    1f
                )
            )

            lp.width = 0

            lp.height =
                ViewGroup.LayoutParams.WRAP_CONTENT

            grid.addView(item, lp)
        }
    }

    // =====================================================
    // DISPLAY HOME MOVIES
    // =====================================================

    private fun displayMovies(
        moviesToDisplay: List<Movie>
    ) {

        val inflater = LayoutInflater.from(this)

        // ---- NEW MOVIES ROW ----

        val popularContainer =
            findViewById<LinearLayout>(
                R.id.popularMoviesContainer
            )

        popularContainer.removeAllViews()

        for (
        movie in moviesToDisplay.take(
            AppConfig.maxRowMovies
        )
        ) {

            val itemView = inflater.inflate(
                R.layout.item_movie_poster,
                popularContainer,
                false
            )

            val poster =
                itemView.findViewById<ImageView>(
                    R.id.moviePoster
                )

            val title =
                itemView.findViewById<TextView>(
                    R.id.movieTitle
                )

            val rating =
                itemView.findViewById<TextView>(
                    R.id.movieRating
                )

            LanguageBadges.bind(
                itemView.findViewById(
                    R.id.languageBadges
                ),
                movie.language,
                5
            )

            QualityBadge.bind(
                itemView.findViewById(
                    R.id.qualityBadge
                ),
                movie.quality
            )

            YearBadge.bind(
                itemView.findViewById(
                    R.id.yearBadge
                ),
                movie.year
            )

            title.text = movie.title

            rating.text = "★ ${movie.rating}"

            Glide.with(this)
                .load(movie.posterUrl)
                .into(poster)

            itemView.setOnClickListener {
                openDetail(movie)
            }

            popularContainer.addView(itemView)
        }

        // ---- TRENDING ROW ----

        val trendingContainer =
            findViewById<LinearLayout>(
                R.id.trendingMoviesContainer
            )

        trendingContainer.removeAllViews()

        val trendingMovies = moviesToDisplay
            .filter { it.trending }
            .take(AppConfig.maxRowMovies)

        val trendingVisibility =
            if (trendingMovies.isEmpty()) {
                View.GONE
            } else {
                View.VISIBLE
            }

        findViewById<View>(
            R.id.trendingTitle
        ).visibility = trendingVisibility

        findViewById<View>(
            R.id.trendingScroll
        ).visibility = trendingVisibility

        for (movie in trendingMovies) {

            val itemView = inflater.inflate(
                R.layout.item_movie_poster,
                trendingContainer,
                false
            )

            val poster =
                itemView.findViewById<ImageView>(
                    R.id.moviePoster
                )

            val title =
                itemView.findViewById<TextView>(
                    R.id.movieTitle
                )

            val rating =
                itemView.findViewById<TextView>(
                    R.id.movieRating
                )

            LanguageBadges.bind(
                itemView.findViewById(
                    R.id.languageBadges
                ),
                movie.language,
                5
            )

            QualityBadge.bind(
                itemView.findViewById(
                    R.id.qualityBadge
                ),
                movie.quality
            )

            YearBadge.bind(
                itemView.findViewById(
                    R.id.yearBadge
                ),
                movie.year
            )

            title.text = movie.title

            rating.text = "★ ${movie.rating}"

            Glide.with(this)
                .load(movie.posterUrl)
                .into(poster)

            itemView.setOnClickListener {
                openDetail(movie)
            }

            trendingContainer.addView(itemView)
        }

        // ---- CATEGORY SECTIONS ----

        buildCategorySections(
            inflater,
            moviesToDisplay
        )

        // ---- FEATURED HERO ----

        fun group(
            name: String,
            count: Int
        ) = moviesToDisplay
            .filter {
                it.hero.trim().lowercase() == name
            }
            .sortedByDescending {
                heroKey(it)
            }
            .take(count)

        val trendingHero = group("trending", 2)

        val newHero = group("new", 2)

        val hotHero = group("hot", 1)

        // Alternate cards: Trending, New, Hot
        val heroList = mutableListOf<Movie>()

        for (
        i in 0 until maxOf(
            trendingHero.size,
            newHero.size,
            hotHero.size
        )
        ) {

            trendingHero.getOrNull(i)?.let {
                heroList.add(it)
            }

            newHero.getOrNull(i)?.let {
                heroList.add(it)
            }

            hotHero.getOrNull(i)?.let {
                heroList.add(it)
            }
        }

        // Fallback to newest movies
        setupHero(
            if (heroList.isNotEmpty()) {
                heroList
            } else {
                moviesToDisplay.take(8)
            }
        )
    }

    // =====================================================
    // HERO ORDERING
    // =====================================================

    private fun heroKey(m: Movie): Long {

        return if (m.heroAt > 0) {
            m.heroAt
        } else {
            m.createdAtMs
        }
    }

    private fun setupHero(
        heroMovies: List<Movie>
    ) {

        if (heroMovies.isEmpty()) {

            heroStack.visibility = View.GONE

            return
        }

        heroStack.visibility = View.VISIBLE

        heroStack.setMovies(heroMovies) { movie ->
            openDetail(movie)
        }

        heroStack.startAutoPlay()
    }

    // =====================================================
    // ACTIVITY DESTROY
    // =====================================================

    override fun onDestroy() {

        MovieRepository.onFresh = null

        super.onDestroy()
    }

    // =====================================================
    // ACTIVITY RESUME
    // =====================================================

    override fun onResume() {

        super.onResume()

        MovieRepository.refreshIfStale(30_000L)

        // Refresh add buttons
        heroStack.refreshAddButtons()

        if (
            findViewById<View>(
                R.id.homeSections
            ).visibility == View.VISIBLE &&
            heroStack.visibility == View.VISIBLE
        ) {

            heroStack.startAutoPlay()
        }
    }

    // =====================================================
    // ACTIVITY PAUSE
    // =====================================================

    override fun onPause() {

        super.onPause()

        heroStack.stopAutoPlay()
    }

    // =====================================================
    // BUILD CATEGORY SECTIONS
    // =====================================================

    private fun buildCategorySections(
        inflater: LayoutInflater,
        movies: List<Movie>
    ) {

        val container =
            findViewById<LinearLayout>(
                R.id.categorySections
            )

        container.removeAllViews()

        for (category in HomeCategories.all) {

            val inCategory = movies.filter {

                HomeCategories.matches(
                    it,
                    category.tag
                )
            }

            if (inCategory.isEmpty()) continue

            val section = inflater.inflate(
                R.layout.item_category_section,
                container,
                false
            )

            section.findViewById<TextView>(
                R.id.categoryTitle
            ).text = category.title

            val openAll = View.OnClickListener {

                startActivity(
                    Intent(
                        this,
                        CategoryActivity::class.java
                    ).apply {

                        putExtra(
                            "title",
                            category.title
                        )

                        putExtra(
                            "tag",
                            category.tag
                        )
                    }
                )
            }

            section.findViewById<View>(
                R.id.categoryHeader
            ).setOnClickListener(openAll)

            val row =
                section.findViewById<LinearLayout>(
                    R.id.categoryRow
                )

            for (
            movie in inCategory.take(
                AppConfig.maxRowMovies
            )
            ) {

                val itemView = inflater.inflate(
                    R.layout.item_movie_poster,
                    row,
                    false
                )

                itemView.findViewById<TextView>(
                    R.id.movieTitle
                ).text = movie.title

                itemView.findViewById<TextView>(
                    R.id.movieRating
                ).text = "★ ${movie.rating}"

                LanguageBadges.bind(
                    itemView.findViewById(
                        R.id.languageBadges
                    ),
                    movie.language,
                    5
                )

                QualityBadge.bind(
                    itemView.findViewById(
                        R.id.qualityBadge
                    ),
                    movie.quality
                )

                YearBadge.bind(
                    itemView.findViewById(
                        R.id.yearBadge
                    ),
                    movie.year
                )

                Glide.with(this)
                    .load(movie.posterUrl)
                    .into(
                        itemView.findViewById(
                            R.id.moviePoster
                        )
                    )

                itemView.setOnClickListener {
                    openDetail(movie)
                }

                row.addView(itemView)
            }

            container.addView(section)
        }
    }

    // =====================================================
    // OPEN MOVIE FROM NOTIFICATION
    // =====================================================

    private fun openPendingMovie() {

        val id = pendingMovieId ?: return

        pendingMovieId = null

        allMovies.firstOrNull {
            it.id == id
        }?.let {
            openDetail(it)
        }
    }

    // =====================================================
    // OPEN MOVIE DETAILS
    // =====================================================

    private fun openDetail(movie: Movie) {

        val intent = Intent(
            this,
            MovieDetailActivity::class.java
        ).apply {

            putExtra("title", movie.title)

            putExtra("url1", movie.embedUrl)

            putExtra("url2", movie.embedUrl2)

            putExtra("url3", movie.embedUrl3)

            putExtra(
                "serverLabels",
                movie.serverLabels
            )

            putExtra(
                "server1Langs",
                movie.server1Langs
            )

            putExtra(
                "trailerUrl",
                movie.trailerUrl
            )

            putExtra(
                "imageUrl",
                movie.posterUrl
            )

            putExtra(
                "description",
                movie.description
            )

            putExtra(
                "language",
                movie.language
            )

            putExtra(
                "rating",
                movie.rating
            )

            putExtra(
                "quality",
                movie.quality
            )

            putExtra(
                "year",
                movie.year
            )

            putExtra(
                "genres",
                movie.genres
            )

            putExtra(
                "categories",
                movie.categories
            )
        }

        startActivity(intent)
    }
}
