package com.zexi.tv

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.concurrent.Executors

/**
 * Opened when the search bar on the Search tab is tapped.
 * Shows only a search box and the matching results (nothing is listed until you type).
 */
class SearchResultsActivity : AppCompatActivity() {

    private var allMovies = listOf<Movie>()
    private var query = ""

    private val worker = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())
    private var token = 0
    private val debounced = Runnable { showResults() }

    private lateinit var grid: RecyclerView
    private lateinit var info: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_search_results)

        val edit = findViewById<EditText>(R.id.resultsEditText)
        val clear = findViewById<View>(R.id.resultsClear)
        grid = findViewById(R.id.resultsGrid)
        info = findViewById(R.id.resultsInfo)

        grid.layoutManager = GridLayoutManager(this, 3)
        findViewById<View>(R.id.resultsBack).setOnClickListener { finish() }
        clear.setOnClickListener { edit.setText("") }

        edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                query = s.toString().trim()
                clear.visibility = if (query.isEmpty()) View.GONE else View.VISIBLE
                ui.removeCallbacks(debounced)
                ui.postDelayed(debounced, 150)
            }
        })
        edit.setOnEditorActionListener { v, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                    .hideSoftInputFromWindow(v.windowToken, 0)
                true
            } else false
        }

        showResults()   // empty at first: just the hint text

        MovieRepository.get(
            onData = { movies ->
                if (isFinishing || isDestroyed) return@get
                allMovies = movies
                showResults()
            },
            onError = { info.text = "Could not load movies" }
        )

        // open the keyboard straight away
        edit.requestFocus()
        edit.postDelayed({
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                .showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT)
        }, 150)
    }

    private fun showResults() {
        val q = query
        if (q.isEmpty()) {
            grid.adapter = null
            info.text = "Type a movie or show name"
            return
        }
        val movies = allMovies
        val my = ++token
        worker.execute {
            val results = SearchFilters.apply(
                movies, q,
                SearchFilters.ALL_TYPES, SearchFilters.ALL_LANGUAGES,
                SearchFilters.ALL_GENRES, SearchFilters.ALL_YEARS
            )
            ui.post {
                if (my != token || isFinishing || isDestroyed) return@post
                grid.adapter = MovieGridAdapter(results) { openDetail(it) }
                info.text = if (results.isEmpty()) "No results found" else "${results.size} results"
            }
        }
    }

    private fun openDetail(movie: Movie) {
        startActivity(Intent(this, MovieDetailActivity::class.java).apply {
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
        })
    }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        worker.shutdownNow()
        super.onDestroy()
    }
}