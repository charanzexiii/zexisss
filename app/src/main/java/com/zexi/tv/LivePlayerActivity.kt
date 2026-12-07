package com.zexi.tv

import android.annotation.SuppressLint
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.Util
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.ui.PlayerView

/**
 * Live TV player:
 *  - back arrow (top left) : leaves the player
 *  - tap            : show / hide ALL controls together
 *                     (back arrow, LIVE badge, lock, play/pause, brightness + volume bars)
 *  - swipe up/down  : left side = brightness, right side = volume (also shows all controls)
 *  - lock button    : everything disappears and touches are blocked;
 *                     tap anywhere -> unlock button appears; tap anywhere again -> it hides
 *                     (it also hides by itself after 3s)
 *  - controls auto-hide 3s after the last touch while playing, and stay visible while paused
 */
class LivePlayerActivity : AppCompatActivity() {

    private var player: ExoPlayer? = null
    private lateinit var playerView: PlayerView
    private lateinit var touchLayer: View
    private lateinit var controlsLayer: View
    private lateinit var playPauseBtn: ImageView
    private lateinit var brightnessBar: LevelBar
    private lateinit var volumeBar: LevelBar
    private lateinit var lockShield: View
    private lateinit var unlockBtn: View
    private var livePulse: android.animation.ObjectAnimator? = null

    private lateinit var audioManager: AudioManager
    private var maxVolume = 1
    private var volumeLevel = 0f       // 0..1
    private var brightnessLevel = 0.5f // 0..1

    private val handler = Handler(Looper.getMainLooper())
    private var controlsVisible = false
    private var locked = false
    private val hideControlsRunnable = Runnable { hideControls() }
    private val hideUnlockRunnable = Runnable { unlockBtn.visibility = View.GONE }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 1. Make Fullscreen & Keep Screen On
        window.setFlags(
            WindowManager.LayoutParams.FLAG_FULLSCREEN,
            WindowManager.LayoutParams.FLAG_FULLSCREEN
        )
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        setContentView(R.layout.activity_live_player)

        val url = intent.getStringExtra("url") ?: ""
        playerView = findViewById(R.id.playerView)
        touchLayer = findViewById(R.id.touchLayer)
        controlsLayer = findViewById(R.id.controlsLayer)
        playPauseBtn = findViewById(R.id.playPauseBtn)
        brightnessBar = findViewById(R.id.brightnessBar)
        volumeBar = findViewById(R.id.volumeBar)
        lockShield = findViewById(R.id.lockShield)
        unlockBtn = findViewById(R.id.unlockBtn)
        val backBtn = findViewById<View>(R.id.backBtn)
        val lockBtn = findViewById<ImageView>(R.id.lockBtn)

        backBtn.setOnClickListener { finish() }
        lockBtn.setOnClickListener { lockScreen() }

        // Locked: tap anywhere -> unlock button appears; tap anywhere again -> it hides
        lockShield.setOnTouchListener { _, ev ->
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) toggleUnlock()
            true
        }
        unlockBtn.setOnClickListener { unlockScreen() }

        // Gold level bars + gently pulsing red LIVE dot
        brightnessBar.fillColor = android.graphics.Color.parseColor("#E5B03C")
        volumeBar.fillColor = android.graphics.Color.parseColor("#E5B03C")
        livePulse = android.animation.ObjectAnimator.ofFloat(findViewById<View>(R.id.liveDot), "alpha", 1f, 0.25f).apply {
            duration = 900
            repeatMode = android.animation.ValueAnimator.REVERSE
            repeatCount = android.animation.ValueAnimator.INFINITE
            start()
        }

        // Phone back button: while locked it only reveals the unlock button
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (locked) revealUnlock() else finish()
            }
        })

        if (url.isEmpty()) {
            Toast.makeText(this, "Stream not available", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        // 2. Initialize ExoPlayer
        player = ExoPlayer.Builder(this).build()
        playerView.player = player

        // 3. Create a DataSource that ALLOWS HTTP (Cleartext) links
        val httpDataSourceFactory = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setUserAgent(Util.getUserAgent(this, "ZexiMovies"))

        // 4. Create the Media Source for HLS (.m3u8)
        val mediaSource: MediaSource = HlsMediaSource.Factory(httpDataSourceFactory)
            .createMediaSource(MediaItem.fromUri(url))

        // 5. Set the media source, prepare, and play
        player?.setMediaSource(mediaSource)
        player?.prepare()
        player?.playWhenReady = true

        // 6. Controls, gestures, brightness / volume
        initLevels()
        setupPlayPause()
        initGestures()
        showControls()
    }

    // --------------------------------------------------------------- buttons

    private fun setupPlayPause() {
        // Keep the icon (and the auto-hide) in sync with the real player state
        player?.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) = onPlayStateChanged()
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = onPlayStateChanged()
            override fun onPlaybackStateChanged(playbackState: Int) = onPlayStateChanged()
        })

        // Tap the button -> pause / play
        playPauseBtn.setOnClickListener {
            player?.let { p ->
                if (p.playWhenReady) p.pause() else p.play()
            }
            updateIcon()
            scheduleHide()
        }
    }

    private fun onPlayStateChanged() {
        updateIcon()
        // Paused -> controls stay on screen; playing -> they auto-hide
        if (controlsVisible) scheduleHide()
    }

    // -------------------------------------------------------------- gestures

    @SuppressLint("ClickableViewAccessibility")
    private fun initGestures() {
        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (controlsVisible) hideControls() else showControls()
                return true
            }

            override fun onScroll(
                e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float
            ): Boolean {
                val startX = e1?.x ?: return false
                // mostly vertical swipes only
                if (Math.abs(distanceY) < Math.abs(distanceX)) return false
                val delta = distanceY / (touchLayer.height * 0.8f)
                val w = touchLayer.width
                when {
                    startX < w / 3f -> changeBrightness(delta)
                    startX > w * 2f / 3f -> changeVolume(delta)
                }
                return true
            }
        })
        touchLayer.setOnTouchListener { _, ev ->
            detector.onTouchEvent(ev)
            true
        }
    }

    private fun initLevels() {
        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
        maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        volumeLevel = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) / maxVolume.toFloat()

        val current = window.attributes.screenBrightness
        brightnessLevel = if (current >= 0f) current else try {
            Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f
        } catch (e: Exception) {
            0.5f
        }
        brightnessBar.level = brightnessLevel
        volumeBar.level = volumeLevel
    }

    private fun changeBrightness(delta: Float) {
        brightnessLevel = (brightnessLevel + delta).coerceIn(0.02f, 1f)
        val lp = window.attributes
        lp.screenBrightness = brightnessLevel
        window.attributes = lp
        brightnessBar.level = brightnessLevel
        showControls()   // show EVERYTHING together
    }

    private fun changeVolume(delta: Float) {
        volumeLevel = (volumeLevel + delta).coerceIn(0f, 1f)
        audioManager.setStreamVolume(
            AudioManager.STREAM_MUSIC, Math.round(volumeLevel * maxVolume), 0
        )
        volumeBar.level = volumeLevel
        showControls()   // show EVERYTHING together
    }

    // ------------------------------------------------------- show / hide UI

    /** Back arrow, LIVE badge, lock, play/pause, brightness and volume all show together. */
    private fun showControls() {
        if (locked) return
        controlsVisible = true
        controlsLayer.visibility = View.VISIBLE
        updateIcon()
        scheduleHide()
    }

    /** ...and all hide together. */
    private fun hideControls() {
        controlsVisible = false
        controlsLayer.visibility = View.GONE
        handler.removeCallbacks(hideControlsRunnable)
    }

    /** Auto-hide (same timing as every player), only while the stream is playing. */
    private fun scheduleHide() {
        handler.removeCallbacks(hideControlsRunnable)
        if (controlsVisible && !locked && !PlayerUi.keepControlsVisible(player)) {
            handler.postDelayed(hideControlsRunnable, PlayerUi.AUTO_HIDE_MS)
        }
    }

    private fun updateIcon() {
        val playing = player?.playWhenReady == true
        playPauseBtn.setImageResource(
            if (playing) R.drawable.ic_pl_pause else R.drawable.ic_pl_play
        )
    }

    // ------------------------------------------------------------ screen lock

    /** Locks the screen: everything disappears, a shield swallows every touch. */
    private fun lockScreen() {
        if (locked) return
        locked = true
        hideControls()
        handler.removeCallbacks(hideUnlockRunnable)
        lockShield.visibility = View.VISIBLE
        unlockBtn.visibility = View.GONE          // nothing on screen right after locking
        Toast.makeText(this, "Screen locked", Toast.LENGTH_SHORT).show()
    }

    /** Tap on the locked screen: unlock button hidden -> show it; shown -> hide it. */
    private fun toggleUnlock() {
        if (!locked) return
        if (unlockBtn.visibility == View.VISIBLE) {
            handler.removeCallbacks(hideUnlockRunnable)
            unlockBtn.visibility = View.GONE
        } else {
            revealUnlock()
        }
    }

    /** Shows the unlock button (it also hides by itself after 3 seconds). */
    private fun revealUnlock() {
        if (!locked) return
        unlockBtn.visibility = View.VISIBLE
        handler.removeCallbacks(hideUnlockRunnable)
        handler.postDelayed(hideUnlockRunnable, PlayerUi.UNLOCK_BTN_MS)
    }

    private fun unlockScreen() {
        handler.removeCallbacks(hideUnlockRunnable)
        unlockBtn.visibility = View.GONE
        lockShield.visibility = View.GONE
        locked = false
        showControls()
    }

    // ------------------------------------------------------------ lifecycle

    override fun onStop() {
        super.onStop()
        // Don't keep playing when the app goes to the background
        player?.pause()
    }

    override fun onDestroy() {
        livePulse?.cancel()
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        // Release player to prevent memory leaks
        player?.release()
        player = null
    }
}