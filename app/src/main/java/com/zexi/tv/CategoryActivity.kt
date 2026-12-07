package com.zexi.tv

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView

/** Shows ALL movies of one Home category (opened by the ">" arrow). */
class CategoryActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_category)
        BottomNavHelper.setup(this, NavTab.HOME)

        val title = intent.getStringExtra("title") ?: ""
        val tag = intent.getStringExtra("tag") ?: ""

        findViewById<TextView>(R.id.categoryScreenTitle).text = title
        findViewById<View>(R.id.categoryBack).setOnClickListener { finish() }

        val grid = findViewById<RecyclerView>(R.id.categoryGrid)
        val emptyText = findViewById<TextView>(R.id.categoryEmpty)
        grid.layoutManager = GridLayoutManager(this, 3)

        MovieRepository.get(
            onData = { all ->
                val movies = all.filter { HomeCategories.matches(it, tag) }

                if (movies.isEmpty()) {
                    emptyText.visibility = View.VISIBLE
                    grid.visibility = View.GONE
                } else {
                    emptyText.visibility = View.GONE
                    grid.visibility = View.VISIBLE
                    grid.adapter = MovieGridAdapter(movies) { openDetail(it) }
                }
            },
            onError = {
                emptyText.text = "Could not load movies"
                emptyText.visibility = View.VISIBLE
            }
        )
    }

    private fun openDetail(movie: Movie) {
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
}