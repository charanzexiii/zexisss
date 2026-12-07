package com.zexi.tv

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide

class MyListActivity : AppCompatActivity() {

    private lateinit var recyclerView: RecyclerView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_my_list)
        BottomNavHelper.setup(this, NavTab.MY_LIST)

        recyclerView = findViewById(R.id.myListRecyclerView)
        recyclerView.layoutManager = GridLayoutManager(this, 3)
    }

    // The tab stays alive now, so reload the saved list every time it is shown.
    override fun onResume() {
        super.onResume()
        val savedMovies = MyListHelper.getMyList(this)
        recyclerView.adapter = MyListAdapter(savedMovies) { movie ->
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

    inner class MyListAdapter(
        private var movies: List<Movie>,
        private val onClick: (Movie) -> Unit
    ) : RecyclerView.Adapter<MyListAdapter.VH>() {

        inner class VH(view: android.view.View) : RecyclerView.ViewHolder(view) {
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