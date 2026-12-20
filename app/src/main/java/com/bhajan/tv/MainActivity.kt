package com.bhajan.tv

import android.Manifest
import android.app.Activity
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView

/**
 * Plays every .mp4 on the TV in shuffled order, forever.
 * If a folder with "bhajan" in its name contains MP4s, only those are played;
 * otherwise all MP4 videos on the device are played.
 *
 * Remote control:
 *   Right / Channel Up / Next      -> next video
 *   Left / Channel Down / Previous -> previous video
 *   OK / Play-Pause                -> pause or resume
 */
class MainActivity : Activity() {

    private data class Video(val path: String, val uri: Uri, val name: String)

    private val handler = Handler(Looper.getMainLooper())
    private var player: ExoPlayer? = null
    private lateinit var playerView: PlayerView
    private lateinit var message: TextView
    private lateinit var label: TextView
    private val hideLabel = Runnable { label.visibility = View.GONE }

    private val watchdog = object : Runnable {
        override fun run() {
            val state = player?.playbackState
            if (player == null || state == Player.STATE_IDLE || state == Player.STATE_ENDED) {
                startPlayback()
            }
            handler.postDelayed(this, 30_000)
        }
    }

    private val permission: String
        get() = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        playerView = PlayerView(this).apply {
            useController = false
            setBackgroundColor(Color.BLACK)
            // Keep the last frame on screen while the next video loads.
            setKeepContentOnPlayerReset(true)
        }
        message = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 28f
            gravity = Gravity.CENTER
            setPadding(80, 80, 80, 80)
            visibility = View.GONE
        }
        label = TextView(this).apply {
            setTextColor(Color.WHITE)
            setBackgroundColor(0x99000000.toInt())
            textSize = 22f
            setPadding(32, 16, 32, 16)
            visibility = View.GONE
        }
        val root = FrameLayout(this)
        root.setBackgroundColor(Color.BLACK)
        root.addView(playerView, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        root.addView(message, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        val labelParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.START
        ).apply { setMargins(48, 0, 48, 48) }
        root.addView(label, labelParams)
        setContentView(root)
    }

    override fun onStart() {
        super.onStart()
        hideSystemUi()
        if (checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) {
            startPlayback()
            handler.postDelayed(watchdog, 30_000)
        } else {
            requestPermissions(arrayOf(permission), 1)
        }
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        if (results.isNotEmpty() && results[0] == PackageManager.PERMISSION_GRANTED) {
            startPlayback()
            handler.postDelayed(watchdog, 30_000)
        } else {
            showMessage("Please allow access to videos, then reopen the app.")
        }
    }

    override fun onStop() {
        super.onStop()
        handler.removeCallbacksAndMessages(null)
        releasePlayer()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        // Menu / Settings key opens the TV's settings (escape hatch when this app is the Home screen).
        if (keyCode == KeyEvent.KEYCODE_MENU || keyCode == KeyEvent.KEYCODE_SETTINGS) {
            try {
                startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: Exception) {
                showLabel("Could not open Settings")
            }
            return true
        }
        // Back does nothing, so the app never closes by accident.
        if (keyCode == KeyEvent.KEYCODE_BACK) return true
        val p = player ?: return super.onKeyDown(keyCode, event)
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_MEDIA_NEXT,
            KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD,
            KeyEvent.KEYCODE_CHANNEL_UP -> {
                p.seekToNextMediaItem()
                p.play()
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD,
            KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                p.seekToPreviousMediaItem()
                p.play()
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                if (p.isPlaying) {
                    p.pause()
                    showLabel("Paused")
                } else {
                    p.play()
                }
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun startPlayback() {
        val videos = findVideos()
        if (videos.isEmpty()) {
            releasePlayer()
            showMessage("No MP4 files found.\nCopy your bhajan videos into a folder named \"Bhajans\" on the TV, then reopen the app.")
            return
        }
        message.visibility = View.GONE
        releasePlayer()
        // Start playing after a very small buffer so skipping feels quicker.
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(2000, 10000, 500, 1000)
            .build()
        val p = ExoPlayer.Builder(this).setLoadControl(loadControl).build()
        p.repeatMode = Player.REPEAT_MODE_ALL
        p.shuffleModeEnabled = true
        p.setMediaItems(videos.map {
            MediaItem.Builder()
                .setUri(it.uri)
                .setMediaMetadata(MediaMetadata.Builder().setTitle(it.name).build())
                .build()
        })
        p.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                mediaItem?.mediaMetadata?.title?.let { showLabel("Loading... $it", 20_000) }
            }

            override fun onPlaybackStateChanged(state: Int) {
                val title = p.mediaMetadata.title?.toString() ?: return
                if (state == Player.STATE_BUFFERING) showLabel("Loading... $title", 20_000)
                else if (state == Player.STATE_READY) showLabel(title, 4000)
            }

            override fun onPlayerError(error: PlaybackException) {
                // Skip a bad file and carry on.
                handler.postDelayed({
                    if (player === p) {
                        p.seekToNextMediaItem()
                        p.prepare()
                        p.play()
                    }
                }, 2000)
            }
        })
        p.prepare()
        p.playWhenReady = true
        playerView.player = p
        player = p
    }

    private fun findVideos(): List<Video> {
        val collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DATA,
            MediaStore.Video.Media.DISPLAY_NAME
        )
        val found = mutableListOf<Video>()
        try {
            contentResolver.query(collection, projection, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val path = c.getString(1) ?: continue
                    if (path.endsWith(".mp4", ignoreCase = true)) {
                        val name = (c.getString(2) ?: path.substringAfterLast('/')).removeSuffix(".mp4")
                        found += Video(path, ContentUris.withAppendedId(collection, c.getLong(0)), name)
                    }
                }
            }
        } catch (e: Exception) {
            // fall through to empty list
        }
        val preferred = found.filter { it.path.contains("bhajan", ignoreCase = true) }
        return if (preferred.isNotEmpty()) preferred else found
    }

    private fun showLabel(text: String, durationMs: Long = 4000) {
        label.text = text
        label.visibility = View.VISIBLE
        handler.removeCallbacks(hideLabel)
        handler.postDelayed(hideLabel, durationMs)
    }

    private fun showMessage(text: String) {
        message.text = text
        message.visibility = View.VISIBLE
    }

    private fun releasePlayer() {
        playerView.player = null
        player?.release()
        player = null
    }

    @Suppress("DEPRECATION")
    private fun hideSystemUi() {
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE)
    }
}
