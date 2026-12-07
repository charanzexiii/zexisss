package com.zexi.tv

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView

/**
 * Native movie player (direct .mp4 / .m3u8 / .mkv / .webm links):
 *  - tap            : show / hide the controls
 *  - double tap     : left half = -10s, right half = +10s
 *  - swipe up/down  : left side = brightness (small bar pops up and fades away)
 *  - big play/pause, -10s / +10s buttons, seek bar
 *  - bottom row     : Speed, Quality, Lock, Audio & Subtitles
 */
class NativePlayerActivity : AppCompatActivity() {

    private var player: ExoPlayer? = null

    private lateinit var playerView: PlayerView
    private lateinit var touchLayer: View
    private lateinit var controlsLayer: View
    private lateinit var loading: ProgressBar
    private lateinit var playPauseBtn: ImageView
    private lateinit var seekBar: SeekBar
    private lateinit var timeText: TextView
    private lateinit var durationText: TextView
    private lateinit var brightnessBox: View
    private lateinit var brightnessBar: LevelBar

    private var brightnessLevel = 0.5f // 0..1

    private val handler = Handler(Looper.getMainLooper())
    private var controlsVisible = false
    private var dragging = false
    private var locked = false
    private var retries = 0
    private var speedIndex = 2

    private lateinit var qualityBtn: TextView
    private lateinit var speedBtn: TextView
    private lateinit var unlockBtn: View
    private val hideUnlockRunnable = Runnable { unlockBtn.visibility = View.GONE }
    private val hideBrightnessRunnable = Runnable { fadeOut(brightnessBox) }
    private val speeds = floatArrayOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)

    // ---- Episode playlist (sent by the detail screen for TV shows) ----
    private var epUrls: List<String> = emptyList()
    private var epTitles: List<String> = emptyList()
    private var epIndex = -1
    private var epSeasons: List<Int> = emptyList()
    private var epNums: List<Int> = emptyList()
    private var epPanel: View? = null
    private var nextPrompt: View? = null
    private lateinit var titleText: TextView

    private val hideControlsRunnable = Runnable { hideControls() }
    private val progressRunnable = object : Runnable {
        override fun run() {
            updateProgress()
            handler.postDelayed(this, 500)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_native_player)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        val url = intent.getStringExtra("url") ?: ""
        val title = intent.getStringExtra("title") ?: ""
        if (url.isBlank()) {
            Toast.makeText(this, "Video not available", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        playerView = findViewById(R.id.playerView)
        touchLayer = findViewById(R.id.touchLayer)
        controlsLayer = findViewById(R.id.controlsLayer)
        loading = findViewById(R.id.loading)
        playPauseBtn = findViewById(R.id.playPauseBtn)
        seekBar = findViewById(R.id.seekBar)
        timeText = findViewById(R.id.timeText)
        durationText = findViewById(R.id.durationText)
        brightnessBox = findViewById(R.id.brightnessBox)
        brightnessBar = findViewById(R.id.brightnessBar)
        titleText = findViewById(R.id.titleText)
        titleText.text = title

        epUrls = intent.getStringArrayListExtra("epUrls") ?: arrayListOf()
        epTitles = intent.getStringArrayListExtra("epTitles") ?: arrayListOf()
        epIndex = intent.getIntExtra("epIndex", -1)
        epSeasons = intent.getIntegerArrayListExtra("epSeasons") ?: arrayListOf()
        epNums = intent.getIntegerArrayListExtra("epNums") ?: arrayListOf()

        findViewById<View>(R.id.backBtn).setOnClickListener { finish() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (epPanel != null) { closeEpisodesPanel(); return }
                if (nextPrompt != null) { dismissNextPrompt(); return }
                if (locked) showUnlockBtn() else finish()
            }
        })

        initLevels()
        initPlayer(url)
        initButtons()
        initExtraButtons()
        initGestures()
        initEpisodesButton()
        showControls()
    }

    // ---------------------------------------------------------------- player

    private fun initPlayer(url: String) {
        val http = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(30_000)   // slow servers need more than the 8s default
            .setReadTimeoutMs(30_000)
            .setUserAgent(
                "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 " +
                        "(KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"
            )

        // start playing after 1.5s of buffer instead of waiting for a big one
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(15_000, 60_000, 1_500, 3_000)
            .build()

        // if a hardware decoder fails, try another one instead of hanging
        val renderers = DefaultRenderersFactory(this).setEnableDecoderFallback(true)

        val p = ExoPlayer.Builder(this, renderers)
            .setMediaSourceFactory(DefaultMediaSourceFactory(http))
            .setLoadControl(loadControl)
            .build()
        player = p
        playerView.player = p

        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                loading.visibility = if (state == Player.STATE_BUFFERING) View.VISIBLE else View.GONE
                if (state == Player.STATE_READY) {
                    val d = p.duration
                    if (d != C.TIME_UNSET && d > 0) {
                        seekBar.max = d.toInt()
                        durationText.text = fmt(d)
                    }
                }
                if (state == Player.STATE_ENDED) {
                    showControls()
                    showNextEpisodePrompt()
                }
                updatePlayIcon()
                // buffering / ended / paused / playing: keep the hide timer in step with the player
                if (controlsVisible) scheduleHide()
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                updatePlayIcon()
                // paused (even by the system) -> controls stay; playing -> they start counting down
                if (controlsVisible) scheduleHide()
            }

            override fun onTracksChanged(tracks: Tracks) = updateQualityLabel()

            override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) = updateQualityLabel()

            override fun onPlayerError(error: PlaybackException) {
                loading.visibility = View.GONE
                if (retries < 2) {                 // try again twice before giving up
                    retries++
                    p.prepare()
                    p.play()
                    return
                }
                Toast.makeText(
                    this@NativePlayerActivity,
                    "Can't play this video (${error.errorCodeName})", Toast.LENGTH_LONG
                ).show()
            }
        })

        loadMedia(url)
    }

    /** Loads [url] into the (already created) player and starts it. */
    private fun loadMedia(url: String) {
        val p = player ?: return
        retries = 0
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        val item = MediaItem.Builder().setUri(url).apply {
            if (path.endsWith(".m3u8")) setMimeType(MimeTypes.APPLICATION_M3U8)
        }.build()

        p.setMediaItem(item)
        p.prepare()
        p.playWhenReady = true
    }

    // --------------------------------------------------------------- buttons

    private fun initButtons() {
        playPauseBtn.setOnClickListener {
            val p = player ?: return@setOnClickListener
            if (p.playbackState == Player.STATE_ENDED) {
                p.seekTo(0)
                p.play()
            } else if (p.playWhenReady) {
                p.pause()
            } else {
                p.play()
            }
            updatePlayIcon()
            scheduleHide()
        }
        findViewById<View>(R.id.rewindBtn).setOnClickListener { seekBy(-10_000); scheduleHide() }
        findViewById<View>(R.id.forwardBtn).setOnClickListener { seekBy(10_000); scheduleHide() }

        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) timeText.text = fmt(progress.toLong())
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {
                dragging = true
                handler.removeCallbacks(hideControlsRunnable)
            }

            override fun onStopTrackingTouch(sb: SeekBar?) {
                dragging = false
                player?.seekTo((sb?.progress ?: 0).toLong())
                scheduleHide()
            }
        })
    }

    private fun seekBy(deltaMs: Long) {
        val p = player ?: return
        var target = p.currentPosition + deltaMs
        val d = p.duration
        if (d != C.TIME_UNSET && d > 0) target = target.coerceAtMost(d)
        p.seekTo(target.coerceAtLeast(0))
        updateProgress()
    }

    // ------------------------------------------- Speed / Quality / Lock / Audio & Subs

    private fun initExtraButtons() {
        speedBtn = findViewById(R.id.speedBtn)
        qualityBtn = findViewById(R.id.qualityBtn)
        unlockBtn = findViewById(R.id.unlockBtn)

        speedBtn.setOnClickListener { showSpeedDialog() }
        qualityBtn.setOnClickListener { showQualityDialog() }
        findViewById<View>(R.id.lockBtn).setOnClickListener { setLocked(true) }
        unlockBtn.setOnClickListener { setLocked(false) }
        findViewById<View>(R.id.audioSubBtn).setOnClickListener { showAudioSubtitleDialog() }
    }

    private fun showDialog(title: String, labels: List<String>, checked: Int, onPick: (Int) -> Unit) {
        handler.removeCallbacks(hideControlsRunnable)
        AlertDialog.Builder(this, com.google.android.material.R.style.ThemeOverlay_MaterialComponents_Dialog_Alert)
            .setTitle(title)
            .setSingleChoiceItems(labels.toTypedArray(), checked) { d, which -> onPick(which); d.dismiss() }
            .setOnDismissListener { scheduleHide() }
            .show()
    }

    private fun showSpeedDialog() {
        val labels = speeds.map { if (it == 1f) "Normal" else "${it}x" }
        showDialog("Playback speed", labels, speedIndex) { i ->
            speedIndex = i
            player?.setPlaybackSpeed(speeds[i])
            speedBtn.text = if (speeds[i] == 1f) "Speed" else "${speeds[i]}x"
        }
    }

    private fun trackLabel(f: androidx.media3.common.Format, fallback: String): String {
        val lang = f.language?.takeIf { it != "und" }
            ?.let { java.util.Locale(it).displayLanguage.replaceFirstChar { c -> c.uppercase() } }
        return f.label ?: lang ?: fallback
    }

    private fun updateQualityLabel() {
        val h = player?.videoSize?.height ?: 0
        if (h <= 0) return
        val tag = when {
            h >= 2160 -> "4K"
            h >= 1080 -> "FHD"
            h >= 720 -> "HD"
            else -> "SD"
        }
        qualityBtn.text = "$tag ${h}P"
    }

    private fun showQualityDialog() {
        val p = player ?: return
        val groups = p.currentTracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
        val options = mutableListOf<Pair<Int, Int>>() // group index, track index
        val heights = mutableListOf<Int>()
        groups.forEachIndexed { gi, g ->
            for (ti in 0 until g.length) {
                if (g.isTrackSupported(ti)) { options.add(gi to ti); heights.add(g.getTrackFormat(ti).height) }
            }
        }
        if (options.size < 2) {
            Toast.makeText(this, "Only one quality available for this video", Toast.LENGTH_SHORT).show()
            return
        }
        val order = options.indices.sortedByDescending { heights[it] }
        val labels = listOf("Auto") + order.map { "${heights[it]}P" }
        showDialog("Quality", labels, 0) { i ->
            val builder = p.trackSelectionParameters.buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
            if (i > 0) {
                val (gi, ti) = options[order[i - 1]]
                builder.setOverrideForType(TrackSelectionOverride(groups[gi].mediaTrackGroup, ti))
            }
            p.trackSelectionParameters = builder.build()
        }
    }

    private fun showAudioSubtitleDialog() {
        showDialog("Audio & Subtitles", listOf("Audio", "Subtitles"), -1) { i ->
            if (i == 0) showTrackPicker(C.TRACK_TYPE_AUDIO) else showTrackPicker(C.TRACK_TYPE_TEXT)
        }
    }

    private fun showTrackPicker(type: Int) {
        val p = player ?: return
        val groups = p.currentTracks.groups.filter { it.type == type }
        val entries = mutableListOf<Pair<Int, Int>>()
        val labels = mutableListOf<String>()
        groups.forEachIndexed { gi, g ->
            for (ti in 0 until g.length) {
                if (g.isTrackSupported(ti)) {
                    entries.add(gi to ti)
                    labels.add(trackLabel(g.getTrackFormat(ti), "Track ${labels.size + 1}"))
                }
            }
        }
        val isText = type == C.TRACK_TYPE_TEXT
        if (entries.isEmpty()) {
            Toast.makeText(this, if (isText) "No subtitles available" else "No other audio tracks", Toast.LENGTH_SHORT).show()
            return
        }
        val all = if (isText) listOf("Off") + labels else labels
        var checked = if (isText) 0 else -1
        entries.forEachIndexed { i, (gi, ti) ->
            if (groups[gi].isTrackSelected(ti)) checked = if (isText) i + 1 else i
        }
        showDialog(if (isText) "Subtitles" else "Audio", all, checked) { i ->
            val b = p.trackSelectionParameters.buildUpon().clearOverridesOfType(type)
            if (isText) {
                if (i == 0) b.setTrackTypeDisabled(type, true)
                else {
                    val (gi, ti) = entries[i - 1]
                    b.setTrackTypeDisabled(type, false)
                    b.setOverrideForType(TrackSelectionOverride(groups[gi].mediaTrackGroup, ti))
                }
            } else {
                val (gi, ti) = entries[i]
                b.setOverrideForType(TrackSelectionOverride(groups[gi].mediaTrackGroup, ti))
            }
            p.trackSelectionParameters = b.build()
        }
    }

    private fun setLocked(lock: Boolean) {
        locked = lock
        if (lock) {
            closeEpisodesPanel()
            dismissNextPrompt()
            hideControls()
            handler.removeCallbacks(hideBrightnessRunnable)
            brightnessBox.visibility = View.GONE
            showUnlockBtn()
        } else {
            handler.removeCallbacks(hideUnlockRunnable)
            unlockBtn.visibility = View.GONE
            showControls()
        }
    }

    /** Tap on the locked screen: show the unlock button if hidden, hide it if showing. */
    private fun toggleUnlockBtn() {
        if (unlockBtn.visibility == View.VISIBLE) {
            handler.removeCallbacks(hideUnlockRunnable)
            unlockBtn.visibility = View.GONE
        } else {
            showUnlockBtn()
        }
    }

    private fun showUnlockBtn() {
        unlockBtn.visibility = View.VISIBLE
        handler.removeCallbacks(hideUnlockRunnable)
        handler.postDelayed(hideUnlockRunnable, PlayerUi.UNLOCK_BTN_MS)
    }

    // -------------------------------------------------------------- gestures

    @SuppressLint("ClickableViewAccessibility")
    private fun initGestures() {
        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (locked) { toggleUnlockBtn(); return true }
                if (controlsVisible) hideControls() else showControls()
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (locked) return true
                if (e.x < touchLayer.width / 2f) seekBy(-10_000) else seekBy(10_000)
                if (controlsVisible) scheduleHide()   // a seek counts as activity
                return true
            }

            override fun onScroll(
                e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float
            ): Boolean {
                if (locked) return true
                val startX = e1?.x ?: return false
                // mostly vertical swipes only
                if (Math.abs(distanceY) < Math.abs(distanceX)) return false
                val delta = distanceY / (touchLayer.height * 0.8f)
                // left third of the screen = brightness; right side does nothing
                if (startX < touchLayer.width / 3f) changeBrightness(delta)
                return true
            }
        })
        touchLayer.setOnTouchListener { _, ev ->
            detector.onTouchEvent(ev)
            true
        }
    }

    private fun initLevels() {
        val current = window.attributes.screenBrightness
        brightnessLevel = if (current >= 0f) current else try {
            Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f
        } catch (e: Exception) {
            0.5f
        }
        brightnessBar.level = brightnessLevel
    }

    // A small bar pops up while swiping, then fades out by itself.
    private fun changeBrightness(delta: Float) {
        brightnessLevel = (brightnessLevel + delta).coerceIn(0.02f, 1f)
        val lp = window.attributes
        lp.screenBrightness = brightnessLevel
        window.attributes = lp
        brightnessBar.level = brightnessLevel
        fadeIn(brightnessBox)
        handler.removeCallbacks(hideBrightnessRunnable)
        handler.postDelayed(hideBrightnessRunnable, PlayerUi.SWIPE_BARS_MS)
    }

    private fun fadeIn(v: View) {
        v.animate().cancel()
        if (v.visibility != View.VISIBLE) {
            v.alpha = 0f
            v.visibility = View.VISIBLE
        }
        v.animate().alpha(1f).setDuration(120).start()
    }

    private fun fadeOut(v: View) {
        v.animate().cancel()
        v.animate().alpha(0f).setDuration(250).withEndAction { v.visibility = View.GONE }.start()
    }

    // ------------------------------------------------------- show / hide UI

    /** Pause/play, -10/+10, seek bar, title and the bottom row show together. */
    private fun showControls() {
        controlsVisible = true
        controlsLayer.visibility = View.VISIBLE
        updatePlayIcon()
        updateProgress()
        scheduleHide()
    }

    /** ...and all hide together. */
    private fun hideControls() {
        controlsVisible = false
        controlsLayer.visibility = View.GONE
        handler.removeCallbacks(hideControlsRunnable)
    }

    /** Auto-hide (same timing as every player), only while playing and not dragging the seek bar. */
    private fun scheduleHide() {
        handler.removeCallbacks(hideControlsRunnable)
        if (controlsVisible && !dragging && !PlayerUi.keepControlsVisible(player)) {
            handler.postDelayed(hideControlsRunnable, PlayerUi.AUTO_HIDE_MS)
        }
    }

    private fun updatePlayIcon() {
        val p = player
        val playing = p != null && p.playWhenReady && p.playbackState != Player.STATE_ENDED
        playPauseBtn.setImageResource(if (playing) R.drawable.ic_np_pause else R.drawable.ic_np_play)
    }

    private fun updateProgress() {
        val p = player ?: return
        if (dragging) return
        seekBar.progress = p.currentPosition.toInt()
        seekBar.secondaryProgress = p.bufferedPosition.toInt()
        timeText.text = fmt(p.currentPosition)
    }

    private fun fmt(ms: Long): String {
        val total = (ms / 1000).coerceAtLeast(0)
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%d:%02d", m, s)
    }

    // ------------------------------------------------------------ episodes (TV shows)

    private fun isDirectVideo(url: String): Boolean {
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return listOf(".mp4", ".m3u8", ".mkv", ".webm", ".mov", ".m4v").any { path.endsWith(it) }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    /** "Episodes" button in the top-right corner of the top bar (TV shows only). */
    private fun initEpisodesButton() {
        if (epUrls.size < 2 || epIndex < 0) return
        val bar = findViewById<LinearLayout>(R.id.topBar)
        val b = TextView(this).apply {
            text = "\u2630  Episodes"
            setTextColor(Color.WHITE)
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(16), 0, dp(16), 0)
            background = GradientDrawable().apply {
                setColor(0x66000000)
                cornerRadius = dp(23).toFloat()
            }
            isClickable = true
            contentDescription = "Episodes"
            setOnClickListener { showEpisodesPanel() }
        }
        bar.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(46)).apply {
            marginStart = dp(8)
        })
    }

    private fun hasNextEpisode(): Boolean =
        epIndex >= 0 && epIndex + 1 < epUrls.size && epUrls[epIndex + 1].isNotBlank()

    /** Plays episode [index]: in this player if it is a direct video, otherwise hands over to the WebView player. */
    private fun playEpisodeAt(index: Int) {
        if (index !in epUrls.indices || epUrls[index].isBlank()) return
        closeEpisodesPanel()
        dismissNextPrompt()
        val url = epUrls[index]
        val epTitle = epTitles.getOrNull(index)?.takeIf { it.isNotBlank() } ?: titleText.text.toString()

        if (!isDirectVideo(url)) {
            startActivity(Intent(this, PlayerActivity::class.java).apply {
                putExtra("title", epTitle)
                putExtra("url", url)
                putStringArrayListExtra("epUrls", ArrayList(epUrls))
                putStringArrayListExtra("epTitles", ArrayList(epTitles))
                putExtra("epIndex", index)
                putIntegerArrayListExtra("epSeasons", ArrayList(epSeasons))
                putIntegerArrayListExtra("epNums", ArrayList(epNums))
            })
            finish()
            return
        }

        epIndex = index
        titleText.text = epTitle
        seekBar.progress = 0
        timeText.text = fmt(0)
        loadMedia(url)
        showControls()
    }

    private fun showNextEpisodePrompt() {
        if (!hasNextEpisode() || nextPrompt != null || locked) return
        val nextTitle = epTitles.getOrNull(epIndex + 1)?.takeIf { it.isNotBlank() } ?: "Next episode"

        val scrim = FrameLayout(this).apply {
            setBackgroundColor(0x99000000.toInt())
            isClickable = true
            isFocusable = true
            setOnClickListener { dismissNextPrompt() }
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = GradientDrawable().apply {
                setColor(0xF2181A20.toInt())
                cornerRadius = dp(16).toFloat()
            }
            setPadding(dp(24), dp(20), dp(24), dp(20))
            isClickable = true
        }
        card.addView(TextView(this).apply {
            text = "Episode finished"
            setTextColor(Color.WHITE)
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
        })
        card.addView(TextView(this).apply {
            text = nextTitle
            setTextColor(0xFFB4B8BF.toInt())
            textSize = 13f
            maxLines = 1
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(4) })
        card.addView(TextView(this).apply {
            text = "\u25B6   Play next episode"
            setTextColor(Color.parseColor("#111111"))
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(22), 0, dp(22), 0)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F5D78E"))
                cornerRadius = dp(24).toFloat()
            }
            isClickable = true
            setOnClickListener { playEpisodeAt(epIndex + 1) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)).apply {
            topMargin = dp(16)
        })
        scrim.addView(card, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
        ))
        findViewById<ViewGroup>(android.R.id.content).addView(
            scrim, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        nextPrompt = scrim
    }

    private fun dismissNextPrompt() {
        nextPrompt?.let { (it.parent as? ViewGroup)?.removeView(it) }
        nextPrompt = null
    }

    /** Right-hand panel: season chips + every episode of the show; tap one to play it. */
    private fun showEpisodesPanel() {
        if (epPanel != null || epUrls.size < 2) return
        handler.removeCallbacks(hideControlsRunnable)   // keep the controls while browsing
        fun seasonOf(i: Int) = epSeasons.getOrNull(i) ?: 1
        fun numOf(i: Int) = epNums.getOrNull(i) ?: (i + 1)

        val seasons = epUrls.indices.map { seasonOf(it) }.distinct().sorted()
        var shown = seasonOf(epIndex)

        val scrim = FrameLayout(this).apply {
            setBackgroundColor(0x99000000.toInt())
            isClickable = true
            isFocusable = true
            setOnClickListener { closeEpisodesPanel() }
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(0xF2181A20.toInt())
                cornerRadius = dp(16).toFloat()
            }
            setPadding(dp(8), dp(14), dp(8), dp(8))
            isClickable = true
        }
        card.addView(TextView(this).apply {
            text = "Episodes"
            setTextColor(Color.WHITE)
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(12), 0, dp(12), dp(10))
        })

        val chipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        if (seasons.size > 1) {
            card.addView(
                HorizontalScrollView(this).apply {
                    isHorizontalScrollBarEnabled = false
                    addView(chipRow)
                },
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6) }
            )
        }
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        card.addView(
            ScrollView(this).apply { addView(list) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )

        fun rebuild() {
            chipRow.removeAllViews()
            if (seasons.size > 1) {
                for (sn in seasons) {
                    chipRow.addView(TextView(this).apply {
                        text = "Season $sn"
                        setTextColor(Color.WHITE)
                        textSize = 13f
                        setPadding(dp(14), dp(7), dp(14), dp(7))
                        background = GradientDrawable().apply {
                            setColor(if (sn == shown) 0x55FFFFFF else 0x22FFFFFF)
                            cornerRadius = dp(16).toFloat()
                        }
                        isClickable = true
                        setOnClickListener { shown = sn; rebuild() }
                    }, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = dp(6) })
                }
            }
            list.removeAllViews()
            for (i in epUrls.indices) {
                if (seasonOf(i) != shown) continue
                val current = i == epIndex
                list.addView(TextView(this).apply {
                    text = if (current) "\u25B6   Episode ${numOf(i)}   (playing)" else "      Episode ${numOf(i)}"
                    setTextColor(if (current) Color.parseColor("#F5D78E") else Color.WHITE)
                    textSize = 15f
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12), 0, dp(12), 0)
                    background = GradientDrawable().apply {
                        setColor(if (current) 0x33FFFFFF else 0x14FFFFFF)
                        cornerRadius = dp(10).toFloat()
                    }
                    isClickable = true
                    setOnClickListener {
                        if (current) closeEpisodesPanel() else playEpisodeAt(i)
                    }
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)).apply {
                    topMargin = dp(6)
                })
            }
        }
        rebuild()

        scrim.addView(card, FrameLayout.LayoutParams(
            dp(300), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END
        ).apply {
            marginEnd = dp(16)
            topMargin = dp(16)
            bottomMargin = dp(16)
        })
        findViewById<ViewGroup>(android.R.id.content).addView(
            scrim, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        epPanel = scrim
    }

    private fun closeEpisodesPanel() {
        epPanel?.let { (it.parent as? ViewGroup)?.removeView(it) }
        epPanel = null
        if (controlsVisible) scheduleHide()
    }

    // ------------------------------------------------------------ lifecycle

    override fun onStart() {
        super.onStart()
        handler.post(progressRunnable)
    }

    override fun onStop() {
        super.onStop()
        handler.removeCallbacks(progressRunnable)
        player?.pause() // don't keep playing in the background
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        player?.release()
        player = null
        super.onDestroy()
    }
}