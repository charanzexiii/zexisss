package com.zexi.tv

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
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
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions

// Data class for Channels
data class Channel(
    val title: String = "",
    val language: String = "",
    val logoUrl: String = "",
    val embedUrl: String = ""
)

class LiveTvActivity : AppCompatActivity() {

    private var allChannels = listOf<Channel>()
    private val languages = listOf("All", "Hindi", "Telugu", "Tamil", "Malayalam", "Kannada")
    private lateinit var adapter: ChannelAdapter

    private var currentLanguage = "All"
    private var currentSearchQuery = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_live_tv)
        BottomNavHelper.setup(this, NavTab.LIVE_TV)

        val recyclerView = findViewById<RecyclerView>(R.id.channelsRecyclerView)
        recyclerView.layoutManager = GridLayoutManager(this, 3)
        recyclerView.itemAnimator = null

        adapter = ChannelAdapter(emptyList()) { channel ->
            val intent = Intent(this, LivePlayerActivity::class.java).apply {
                putExtra("title", channel.title)
                putExtra("url", channel.embedUrl)
            }
            startActivity(intent)
        }
        recyclerView.adapter = adapter

        setupLanguageFilters()
        setupSearchBar()

        // Pulsing red "LIVE" dot
        ObjectAnimator.ofFloat(findViewById<View>(R.id.liveDot), View.ALPHA, 1f, 0.2f).apply {
            duration = 800
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            start()
        }

        BottomNavHelper.afterFirstFrame(this) {
            // Channels: instant from memory/disk cache, refreshed quietly in background
            val preloaded = ChannelRepository.peek()
            if (preloaded != null) {
                showChannels(preloaded)
            }
            ChannelRepository.get(
                onData = { list -> showChannels(list) },
                onError = {
                    findViewById<View>(R.id.loadingBar).visibility = View.GONE
                    if (allChannels.isEmpty()) findViewById<View>(R.id.emptyState).visibility = View.VISIBLE
                    android.util.Log.e("FirebaseError", "Error getting channels", it)
                }
            )
        }
    }

    private fun showChannels(list: List<Channel>) {
        allChannels = list
        findViewById<View>(R.id.loadingBar).visibility = View.GONE
        findViewById<TextView>(R.id.channelCount).text = "${list.size} channels streaming"
        applyFilters()
    }

    private fun setupSearchBar() {
        val searchBar = findViewById<EditText>(R.id.tvSearchBar)
        searchBar.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                currentSearchQuery = s.toString().trim()
                applyFilters()
            }
        })
    }

    private fun setupLanguageFilters() {
        val langContainer = findViewById<LinearLayout>(R.id.tvLanguageContainer)
        val inflater = LayoutInflater.from(this)

        for (lang in languages) {
            val btn = inflater.inflate(R.layout.item_live_language, langContainer, false) as TextView
            btn.text = lang
            btn.isSelected = lang == currentLanguage
            btn.setTextColor(if (btn.isSelected) Color.BLACK else Color.parseColor("#C9CBD3"))

            btn.setOnClickListener {
                for (i in 0 until langContainer.childCount) {
                    val child = langContainer.getChildAt(i) as TextView
                    child.isSelected = child === btn
                    child.setTextColor(if (child.isSelected) Color.BLACK else Color.parseColor("#C9CBD3"))
                }
                currentLanguage = lang
                applyFilters()
            }
            langContainer.addView(btn)
        }
    }

    // Combines Search and Language filters
    private fun applyFilters() {
        var filtered = allChannels

        if (currentLanguage != "All") {
            filtered = filtered.filter { it.language.contains(currentLanguage, ignoreCase = true) }
        }
        if (currentSearchQuery.isNotEmpty()) {
            filtered = filtered.filter { it.title.contains(currentSearchQuery, ignoreCase = true) }
        }

        adapter.updateList(filtered)
        findViewById<View>(R.id.emptyState).visibility =
            if (filtered.isEmpty() && allChannels.isNotEmpty()) View.VISIBLE else View.GONE
    }

    inner class ChannelAdapter(
        private var channels: List<Channel>,
        private val onClick: (Channel) -> Unit
    ) : RecyclerView.Adapter<ChannelAdapter.VH>() {

        fun updateList(newList: List<Channel>) {
            channels = newList
            notifyDataSetChanged()
        }

        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val logo: ImageView = view.findViewById(R.id.channelLogo)
            val name: TextView = view.findViewById(R.id.channelName)
            val language: TextView = view.findViewById(R.id.channelLanguage)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_channel, parent, false)
            return VH(v)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val channel = channels[position]
            holder.name.text = channel.title
            holder.language.text = channel.language
            holder.language.visibility = if (channel.language.isBlank()) View.GONE else View.VISIBLE
            Glide.with(holder.itemView.context)
                .load(channel.logoUrl)
                .transition(DrawableTransitionOptions.withCrossFade())
                .into(holder.logo)
            holder.itemView.setOnClickListener { onClick(channel) }
        }

        override fun getItemCount() = channels.size
    }
}