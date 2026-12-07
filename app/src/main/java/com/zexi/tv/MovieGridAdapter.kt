package com.zexi.tv

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide

class MovieGridAdapter(
    private val movies: List<Movie>,
    private val onClick: (Movie) -> Unit
) : RecyclerView.Adapter<MovieGridAdapter.VH>() {

    class VH(view: View) : RecyclerView.ViewHolder(view) {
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