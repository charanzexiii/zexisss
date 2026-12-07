package com.zexi.tv

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import java.util.concurrent.Executors

class SearchActivity : AppCompatActivity() {

    private var allMovies = listOf<Movie>()
    private lateinit var adapter: SearchAdapter

    private var query = ""
    private var selectedType = SearchFilters.ALL_TYPES
    private var selectedLanguage = SearchFilters.ALL_LANGUAGES
    private var selectedGenre = SearchFilters.ALL_GENRES
    private var selectedYear = SearchFilters.ALL_YEARS

    // Filter chip options (built in the background, after the screen is shown)
    private var languageOptions = listOf(SearchFilters.ALL_LANGUAGES)
    private var genreOptions = listOf(SearchFilters.ALL_GENRES)
    private var yearOptions = listOf(SearchFilters.ALL_YEARS)

    private val worker = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())
    private var searchToken = 0          // drops out-of-date filter results
    private val debounced = Runnable { updateResults() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_search)
        BottomNavHelper.setup(this, NavTab.SEARCH)

        val searchEditText = findViewById<EditText>(R.id.searchEditText)
        val cancelBtn = findViewById<TextView>(R.id.cancelBtn)
        val recyclerView = findViewById<RecyclerView>(R.id.searchRecyclerView)

        // 3-column grid
        recyclerView.layoutManager = GridLayoutManager(this, 3)
        recyclerView.setHasFixedSize(true)
        recyclerView.setItemViewCacheSize(12)

        // Setup adapter with empty list initially
        adapter = SearchAdapter(allMovies) { movie ->
            val intent = Intent(this, MovieDetailActivity::class.java).apply {
                putExtra("title", movie.title)
                putExtra("url1", movie.embedUrl)
                putExtra("url2", movie.embedUrl2)
                putExtra("url3", movie.embedUrl3)
                putExtra("serverLabels", movie.serverLabels)
                putExtra("server1Langs", movie.server1Langs)   // NEW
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
            startActivity(intent)
        }
        recyclerView.adapter = adapter

        // Only the 5 "type" chips are built up front; the rest come after data loads.
        showFilters()

        // Let the first frame draw (screen appears instantly), THEN load the data.
        BottomNavHelper.afterFirstFrame(this) { loadMovies() }

        searchEditText.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                query = s.toString().trim()
                ui.removeCallbacks(debounced)
                ui.postDelayed(debounced, 150)   // wait for a typing pause
            }
        })

        // Tapping the search bar opens the results-only search screen
        val openSearch = View.OnClickListener {
            startActivity(Intent(this, SearchResultsActivity::class.java))
        }
        findViewById<View>(R.id.searchBar).setOnClickListener(openSearch)
        searchEditText.setOnClickListener(openSearch)

        cancelBtn.setOnClickListener { BottomNavHelper.open(this, NavTab.HOME) }
    }

    private fun loadMovies() {
        val resultsText = findViewById<TextView>(R.id.resultsText)
        resultsText.text = "Loading..."
        resultsText.setOnClickListener(null)

        MovieRepository.get(
            onData = { movies ->
                if (isFinishing || isDestroyed) return@get
                allMovies = movies
                worker.execute {
                    val langs = SearchFilters.languages(movies)
                    val genres = SearchFilters.genres(movies)
                    val years = SearchFilters.years(movies)
                    ui.post {
                        if (isFinishing || isDestroyed) return@post
                        languageOptions = langs
                        genreOptions = genres
                        yearOptions = years
                        showFilters()
                        updateResults()
                    }
                }
            },
            onError = { exception ->
                android.util.Log.e("FirebaseError", "Error getting documents.", exception)
                resultsText.text = "Could not load. Tap to retry."
                resultsText.setOnClickListener { loadMovies() }
            }
        )
    }

    private fun showFilters() {
        showRow(R.id.typeFilters, SearchFilters.types, selectedType) { selectedType = it }
        showRow(R.id.languageFilters, languageOptions, selectedLanguage) {
            selectedLanguage = it
        }
        showRow(R.id.genreFilters, genreOptions, selectedGenre) {
            selectedGenre = it
        }
        showRow(R.id.yearFilters, yearOptions, selectedYear) {
            selectedYear = it
        }
    }

    /** Builds one scrolling row of filter buttons and highlights the selected one. */
    private fun showRow(
        containerId: Int,
        options: List<String>,
        selected: String,
        onSelect: (String) -> Unit
    ) {
        val container = findViewById<LinearLayout>(containerId)
        container.removeAllViews()

        for (option in options) {
            val chip = LayoutInflater.from(this)
                .inflate(R.layout.item_filter_chip, container, false) as TextView
            chip.text = option
            style(chip, option == selected)
            chip.setOnClickListener {
                for (i in 0 until container.childCount) {
                    val child = container.getChildAt(i) as TextView
                    style(child, child === chip)
                }
                onSelect(option)
                updateResults()
            }
            container.addView(chip)
        }
    }

    private fun style(chip: TextView, selected: Boolean) {
        chip.setBackgroundResource(
            if (selected) R.drawable.bg_filter_selected else R.drawable.bg_filter
        )
        chip.setTextColor(Color.parseColor(if (selected) "#F5D78E" else "#FFFFFF"))
    }

    private fun updateResults() {
        val token = ++searchToken
        val movies = allMovies
        val q = query
        val type = selectedType
        val lang = selectedLanguage
        val genre = selectedGenre
        val year = selectedYear
        worker.execute {
            val results = SearchFilters.apply(movies, q, type, lang, genre, year)
            ui.post {
                if (token != searchToken || isFinishing || isDestroyed) return@post
                adapter.updateList(results)
                findViewById<TextView>(R.id.resultsText).text =
                    if (results.isEmpty()) "No results found" else "${results.size} results"
            }
        }
    }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        worker.shutdownNow()
        super.onDestroy()
    }

    // Inner Adapter class for the Grid
    inner class SearchAdapter(
        private var movies: List<Movie>,
        private val onClick: (Movie) -> Unit
    ) : RecyclerView.Adapter<SearchAdapter.VH>() {

        fun updateList(newMovies: List<Movie>) {
            movies = newMovies
            notifyDataSetChanged()
        }

        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val poster: ImageView = view.findViewById(R.id.gridPoster)
            val title: TextView = view.findViewById(R.id.gridTitle)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_movie_grid, parent, false)
            return VH(v)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val movie = movies[position]
            holder.title.text = movie.title
            LanguageBadges.bind(holder.itemView.findViewById(R.id.languageBadges), movie.language, 4)
            QualityBadge.bind(holder.itemView.findViewById(R.id.qualityBadge), movie.quality)
            YearBadge.bind(holder.itemView.findViewById(R.id.yearBadge), movie.year)
            Glide.with(holder.itemView.context).load(movie.posterUrl).into(holder.poster)
            holder.itemView.setOnClickListener { onClick(movie) }
        }

        override fun getItemCount() = movies.size
    }
}