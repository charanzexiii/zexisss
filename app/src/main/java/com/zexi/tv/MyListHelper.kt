package com.zexi.tv

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

object MyListHelper {
    private const val PREF_NAME = "MyListPrefs"
    private const val KEY_MY_LIST = "my_list_movies"

    // Save a movie to My List
    fun addMovie(context: Context, movie: Movie) {
        val currentList = getMyList(context).toMutableList()
        // Check if it's already in the list to prevent duplicates
        if (!currentList.any { it.title == movie.title }) {
            currentList.add(movie)
            saveList(context, currentList)
        }
    }

    // Get all movies in My List
    fun getMyList(context: Context): List<Movie> {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val json = prefs.getString(KEY_MY_LIST, null) ?: return emptyList()
        val type = object : TypeToken<List<Movie>>() {}.type
        return Gson().fromJson(json, type)
    }

    // Remove a movie from My List
    fun removeMovie(context: Context, movie: Movie) {
        val currentList = getMyList(context).toMutableList()
        currentList.removeAll { it.title == movie.title }
        saveList(context, currentList)
    }

    private fun saveList(context: Context, list: List<Movie>) {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val json = Gson().toJson(list)
        prefs.edit().putString(KEY_MY_LIST, json).apply()
    }
}