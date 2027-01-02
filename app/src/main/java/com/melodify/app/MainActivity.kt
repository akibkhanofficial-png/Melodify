package com.melodify.app

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Movie
import android.graphics.PixelFormat
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.util.LruCache
import android.util.Base64
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.animation.AccelerateDecelerateInterpolator
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.media.MediaMetadataRetriever
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.media.audiofx.Virtualizer
import android.media.audiofx.PresetReverb
import android.media.audiofx.EnvironmentalReverb
import android.media.audiofx.Visualizer
import android.provider.MediaStore
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.ExoPlayer
import org.json.JSONObject
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.io.File
import java.io.FileOutputStream
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import java.security.KeyStore
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.MessageDigest
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

@UnstableApi
class MainActivity : Activity() {
    // Artwork is cached in memory and on disk so covers reappear immediately on later launches.
    private val artworkMemoryCache by lazy {
        // Keep cover art from consuming an unbounded share of the app heap on
        // devices with larger heap limits; the disk cache can refill evicted items.
        val cacheKilobytes = minOf(
            24 * 1024,
            (Runtime.getRuntime().maxMemory() / 1024L / 8L).toInt()
        ).coerceAtLeast(1024)
        object : LruCache<String, Bitmap>(cacheKilobytes) {
            override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
        }
    }
    private val animatedArtworkCache by lazy {
        object : LruCache<String, ByteArray>(8 * 1024) {
            override fun sizeOf(key: String, value: ByteArray): Int = (value.size / 1024).coerceAtLeast(1)
        }
    }
    private class AnimatedGifDrawable(private val movie: Movie) : Drawable(), Animatable {
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG)
        private var startedAt = 0L
        private var running = false
        private val frame = Runnable { invalidateSelf() }
        override fun draw(canvas: Canvas) {
            val b = bounds
            val w = movie.width().coerceAtLeast(1)
            val h = movie.height().coerceAtLeast(1)
            if (b.isEmpty) return
            val duration = movie.duration().takeIf { it > 0 } ?: 1000
            val elapsed = if (running) (android.os.SystemClock.uptimeMillis() - startedAt).coerceAtLeast(0L) else 0L
            movie.setTime((elapsed % duration).toInt())
            val scale = minOf(b.width().toFloat() / w, b.height().toFloat() / h)
            val save = canvas.save()
            canvas.translate(b.exactCenterX() - w * scale / 2f, b.exactCenterY() - h * scale / 2f)
            canvas.scale(scale, scale)
            movie.draw(canvas, 0f, 0f, paint)
            canvas.restoreToCount(save)
            if (running) scheduleSelf(frame, android.os.SystemClock.uptimeMillis() + 16L)
        }
        override fun start() { if (!running) { running = true; startedAt = android.os.SystemClock.uptimeMillis(); scheduleSelf(frame, startedAt) } }
        override fun stop() { running = false; unscheduleSelf(frame); invalidateSelf() }
        override fun isRunning(): Boolean = running
        override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) { paint.colorFilter = colorFilter; invalidateSelf() }
        @Deprecated("Deprecated in Android")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    private fun isGifArtwork(bytes: ByteArray): Boolean = bytes.size >= 6 &&
        bytes[0] == 0x47.toByte() && bytes[1] == 0x49.toByte() && bytes[2] == 0x46.toByte() &&
        bytes[3] == 0x38.toByte() && (bytes[4] == 0x37.toByte() || bytes[4] == 0x39.toByte()) && bytes[5] == 0x61.toByte()

    private fun setAnimatedArtwork(bytes: ByteArray, target: ImageView) {
        val movie = runCatching { Movie.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
        if (movie != null && movie.width() > 0 && movie.height() > 0) {
            (target.drawable as? Animatable)?.stop()
            val animated = AnimatedGifDrawable(movie)
            target.setImageDrawable(animated)
            target.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View) {
                    if (target.drawable === animated) animated.start()
                }
                override fun onViewDetachedFromWindow(view: View) { animated.stop() }
            })
            if (target.isAttachedToWindow) animated.start()
        } else decodeArtwork(bytes)?.let { target.setImageBitmap(it) }
    }

    private val artworkExecutor = Executors.newFixedThreadPool(4)
    private val artworkLoadsInFlight = ConcurrentHashMap.newKeySet<String>()
    // Every ImageView waiting for the same URL receives the completed bitmap.
    // Without this fan-out, only the first screen requesting a cover was updated.
    private val artworkPendingTargets = ConcurrentHashMap<String, CopyOnWriteArrayList<WeakReference<ImageView>>>()

    private var bg = Color.rgb(12, 14, 25)
    private var panel = Color.rgb(25, 29, 46)
    private var accent = Color.rgb(168, 117, 255)
    private var muted = Color.rgb(165, 170, 190)
    private var lightTheme = false
    private var themePreset = "Default"
    private var fontSizePreference = "Normal"
    private var uiFontScale = 1.0f
    private var accentIndex = 0
    private val accentChoices = intArrayOf(
        Color.rgb(168, 117, 255),
        Color.rgb(64, 190, 190),
        Color.rgb(255, 126, 164),
        Color.rgb(255, 177, 76)
    )
    private lateinit var page: LinearLayout
    private lateinit var content: LinearLayout
    private var currentTab = "HOME"
    private var homeCatalogRequested = false
    private var pendingHomeSearchQuery = ""
    private var playerReturnTab = "HOME"
    private var exoPlayer: ExoPlayer? = null
    private var currentStreamUrl: String? = null
    private var currentOriginalStreamUrl: String? = null
    private var fallbackRetryAttempted = false
    private var playbackRequestId = 0
    private var currentArtworkUrl: String? = null
    private var artworkLookupKey: String? = null
    private data class Track(val title: String, val artist: String, val streamUrl: String, val source: String, val artworkUrl: String? = null)
    private val queueTracks = mutableListOf<Track>()
    private val activeQueueTracks = mutableListOf<Track>()
    private var currentQueueIndex = -1
    private var nowPlayingLabel = "No stream playing"
    private var currentTrackTitle = "Online audio"
    private var videoModeEnabled = false
    private var playerVideoWebView: WebView? = null
    private var customVideoView: View? = null
    private var customVideoViewCallback: WebChromeClient.CustomViewCallback? = null
    private var previousSystemUiVisibility = 0
    private val uiHandler = Handler(Looper.getMainLooper())
    private var miniProgressSeekBar: SeekBar? = null
    private var miniProgressLabel: TextView? = null
    private var nowPlayingProgressSeekBar: SeekBar? = null
    private var nowPlayingProgressLabel: TextView? = null
    private var playPauseButton: TextView? = null
    private var shuffleEnabled = false
    private var repeatMode = Player.REPEAT_MODE_OFF
    private var bassBoost: BassBoost? = null
    private var equalizer: Equalizer? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var virtualizer: Virtualizer? = null
    private var presetReverb: PresetReverb? = null
    private var environmentalReverb: EnvironmentalReverb? = null
    private var audioEffectPage = false
    private var loudnessEnabled = false
    private var loudnessBoostDb = 2
    private var eightDAudioEnabled = false
    private var spatialAudioEnabled = false
    private var spatialDepth = 85
    private var reverbEnabled = false
    private var roomReverb = 40
    private var eightDSpeed = 15
    private var playbackPitch = 0
    private var preservePitch = true
    private var exponentialVolumeEnabled = false
    private var appVolume = 100
    private var monoAudioEnabled = false
    private var evenOutSongsEnabled = false
    private val monoChannelMixer = ChannelMixingAudioProcessor()
    private val trackLoudnessProcessor = TrackLoudnessProcessor()
    private val stereoRotationProcessor = StereoRotationProcessor()
    private val stereoEnhancementProcessor = StereoEnhancementProcessor()
    private var crossfeedEnabled = false
    private var crossfeedAmount = 35
    private var stageEnabled = false
    private var stageWidth = 120
    private var fadeOnPauseResume = true
    private var transitionFadeMs = 350
    private var volumeAnimator: ValueAnimator? = null
    private var audioVisualizer: Visualizer? = null
    private var visualizerView: MiniVisualizerView? = null
    private var visualizerSessionId = 0
    private var bassStrength = 0
    private var eqPreset = "Flat"
    private var playbackSpeed = 1.0f
    private var detailKind = "ARTIST"
    private var detailName = ""
    private var detailArtist = ""
    private var lyricsRequestId = 0
    private var lyricsOffsetMs = 0L
    private val syncedLyricViews = mutableListOf<TextView>()
    private val syncedLyricTimesMs = mutableListOf<Long>()
    private var syncedLyricsScrollView: ScrollView? = null
    private var activeSyncedLyricIndex = -1
    private var dynamicThemeEnabled = false
    private var gaplessEnabled = true
    private var showVisualizer = true
    private var playerLayoutPreference = "Classic"
    private var showLyrics = true
    private var keepScreenAwake = false
    private var openNowPlayingOnLaunch = false
    private var searchFilter = "All Music"
    private var librarySectionIndex = 0
    private var catalogSearchRequestId = 0
    private var customEqLevels = intArrayOf(0, 0, 0, 0, 0)
    private var eqEnabled = true
    private var audioPassPage = false
    private var transitionPage = false
    private var audioQualityPage = false
    private var audioQualityPreference = "Medium · 256 kbps"
    private var audioQualityJioSaavn = "Use global"
    private var audioQualityAudius = "Use global"
    private var activeSourceFormat = "Play a track to detect its source format."
    private var audioOutputCallback: android.media.AudioDeviceCallback? = null
    private var eqEditorTab = "Graph"
    private var eqPreamp = 0
    private var autoPreampEnabled = true
    private data class EqNode(var frequency: Int, var gain: Float, var q: Float, var filter: String, var enabled: Boolean = true)
    private val eqNodes = mutableListOf(
        EqNode(31, 5f, 1.4f, "Peak"), EqNode(62, 6f, 1.4f, "Peak"),
        EqNode(125, 5f, 1.4f, "Peak"), EqNode(250, 2f, 1.4f, "Peak"),
        EqNode(500, 0f, 1.4f, "Peak"), EqNode(1000, 0f, 1.4f, "Peak"),
        EqNode(2000, 1f, 1.4f, "Peak"), EqNode(4000, 2f, 1.4f, "Peak"),
        EqNode(8000, 2f, 1.4f, "Peak"), EqNode(16000, 1f, 1.4f, "Peak")
    )
    private var selectedEqNode = 0
    private fun weeklyTopTracks(limit: Int = 3): List<Pair<String, Int>> {
        val prefs = getSharedPreferences("melodify_listening_stats", MODE_PRIVATE)
        val dailyTracks = runCatching {
            JSONObject(prefs.getString("daily_track_seconds", "{}") ?: "{}")
        }.getOrDefault(JSONObject())
        val totals = linkedMapOf<String, Int>()
        val calendar = java.util.Calendar.getInstance()
        repeat(7) {
            val key = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).format(calendar.time)
            val tracks = dailyTracks.optJSONObject(key)
            if (tracks != null) {
                val names = tracks.keys()
                while (names.hasNext()) {
                    val name = names.next()
                    totals[name] = (totals[name] ?: 0) + tracks.optInt(name, 0)
                }
            }
            calendar.add(java.util.Calendar.DAY_OF_YEAR, -1)
        }
        return totals.entries.sortedByDescending { it.value }.take(limit).map { it.key to it.value }
    }

    private fun showWeeklyRecapStory(totalSeconds: Int, topTracks: List<Pair<String, Int>>) {
        val totalMinutes = totalSeconds.coerceAtLeast(0) / 60
        val durationLabel = if (totalMinutes >= 60) "${totalMinutes / 60}h ${totalMinutes % 60}m" else "${totalMinutes}m"
        fun trackDuration(seconds: Int): String {
            val minutes = seconds.coerceAtLeast(0) / 60
            return if (minutes >= 60) "${minutes / 60}h ${minutes % 60}m" else "${minutes}m"
        }
        val pages = listOf(
            "YOUR WEEK IN MUSIC" to "Seven days, your soundtrack.\n\nHere is what your listening looked like on Melodify.",
            "TIME WELL SPENT" to "You listened for\n\n$durationLabel\n\nin the last 7 days.",
            "YOUR TOP TRACK" to (topTracks.firstOrNull()?.let { "${it.first}\n\n${trackDuration(it.second)} of listening time" }
                ?: "Your top track will appear here as you listen more."),
            "YOUR TOP 3" to (topTracks.take(3).mapIndexed { index, track ->
                "${index + 1}. ${track.first}\n   ${trackDuration(track.second)}"
            }.joinToString("\n\n").ifBlank { "Keep listening to build your weekly chart." })
        )
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(24), dp(22), dp(18))
            background = rounded(Color.rgb(22, 21, 20), 24)
        }
        val eyebrow = text("MELODIFY RECAP  •  LAST 7 DAYS", 10f, Color.rgb(220, 184, 112), true)
        val headline = text("", 25f, Color.rgb(248, 245, 237), true)
        val body = text("", 16f, Color.rgb(207, 199, 184), false).apply {
            setPadding(0, dp(20), 0, dp(26))
            minHeight = dp(180)
            gravity = Gravity.CENTER_VERTICAL
        }
        val progress = text("", 11f, Color.rgb(160, 151, 135), true)
        root.addView(eyebrow)
        root.addView(headline, margin(0, 18, 0, 0))
        root.addView(body, margin(0, 0, 0, 0))
        root.addView(progress)
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(16), 0, 0)
        }
        val back = Button(this).apply { text = "Back"; isAllCaps = false }
        val next = Button(this).apply { text = "Next"; isAllCaps = false }
        val share = Button(this).apply { text = "Share"; isAllCaps = false }
        controls.addView(back, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(6) })
        controls.addView(next, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(6) })
        controls.addView(share, LinearLayout.LayoutParams(0, dp(48), 1f))
        root.addView(controls)
        val dialog = android.app.AlertDialog.Builder(this).setView(root).create()
        var pageIndex = 0
        fun showPage() {
            headline.text = pages[pageIndex].first
            body.text = pages[pageIndex].second
            progress.text = "STORY ${pageIndex + 1} / ${pages.size}"
            back.isEnabled = pageIndex > 0
            next.text = if (pageIndex == pages.lastIndex) "Done" else "Next"
        }
        back.setOnClickListener { pageIndex = (pageIndex - 1).coerceAtLeast(0); showPage() }
        next.setOnClickListener {
            if (pageIndex == pages.lastIndex) dialog.dismiss()
            else { pageIndex++; showPage() }
        }
        share.setOnClickListener {
            val topText = topTracks.take(3).mapIndexed { index, track ->
                "${index + 1}. ${track.first} — ${trackDuration(track.second)}"
            }.joinToString("\n")
            val shareText = buildString {
                append("My Melodify listening recap\n\nI listened for $durationLabel in the last 7 days.")
                if (topText.isNotBlank()) append("\n\nMy top tracks:\n$topText")
                append("\n\nMade with Melodify.")
            }
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "My weekly music recap")
                putExtra(Intent.EXTRA_TEXT, shareText)
            }, "Share listening recap"))
        }
        showPage()
        dialog.show()
    }

    private fun weeklyListeningSeconds(): Int {
        val prefs = getSharedPreferences("melodify_listening_stats", MODE_PRIVATE)
        val daily = runCatching { JSONObject(prefs.getString("daily_seconds", "{}") ?: "{}") }.getOrDefault(JSONObject())
        val calendar = java.util.Calendar.getInstance()
        var total = 0
        repeat(7) {
            val key = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).format(calendar.time)
            total += daily.optInt(key, 0)
            calendar.add(java.util.Calendar.DAY_OF_YEAR, -1)
        }
        return total
    }

    private val progressUpdater = object : Runnable {
        override fun run() {
            val player = exoPlayer
            if (player != null && player.mediaItemCount > 0) {
                // Keep both progress controls in sync with ExoPlayer, including after
                // returning from the background or when the stream duration arrives late.
                val duration = player.duration.takeIf { it > 0L } ?: 0L
                val safeDuration = duration.coerceAtMost(Int.MAX_VALUE.toLong()).toInt().coerceAtLeast(1)
                val safePosition = player.currentPosition.coerceAtLeast(0L)
                    .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                listOf(miniProgressSeekBar, nowPlayingProgressSeekBar).forEach { bar ->
                    bar?.let {
                        if (it.max != safeDuration) it.max = safeDuration
                        if (!it.isPressed) it.progress = safePosition.coerceAtMost(safeDuration)
                    }
                }
                val timeText = "${formatMillis(safePosition.toLong())} / ${if (duration > 0L) formatMillis(duration) else "--:--"}"
                miniProgressLabel?.text = timeText
                nowPlayingProgressLabel?.text = timeText
                updateSyncedLyricsHighlight(player.currentPosition)
                // Listening-time totals are recorded by PlaybackNotificationService
                // so background playback is counted without double-counting here.
                playPauseButton?.text = if (player.isPlaying) "Ⅱ" else "▶"
                uiHandler.postDelayed(this, 500L)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M && audioOutputCallback == null) {
            val audioManager = getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
            audioOutputCallback = object : android.media.AudioDeviceCallback() {
                override fun onAudioDevicesAdded(addedDevices: Array<out android.media.AudioDeviceInfo>) {
                    refreshAudioPassIfVisible()
                }
                override fun onAudioDevicesRemoved(removedDevices: Array<out android.media.AudioDeviceInfo>) {
                    refreshAudioPassIfVisible()
                }
            }
            audioManager.registerAudioDeviceCallback(audioOutputCallback, Handler(Looper.getMainLooper()))
        }
        // Resume UI progress polling only when a player control is actually on screen.
        val hasVisibleProgress = miniProgressSeekBar?.isAttachedToWindow == true ||
            nowPlayingProgressSeekBar?.isAttachedToWindow == true
        if (hasVisibleProgress && (exoPlayer?.mediaItemCount ?: 0) > 0) {
            uiHandler.removeCallbacks(progressUpdater)
            uiHandler.post(progressUpdater)
        }
    }

    override fun onStop() {
        // Playback continues in the foreground service; only stop Activity-side UI polling.
        uiHandler.removeCallbacks(progressUpdater)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
            audioOutputCallback?.let { callback ->
                val audioManager = getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
                audioManager.unregisterAudioDeviceCallback(callback)
            }
        }
        audioOutputCallback = null
        super.onStop()
    }

    private fun refreshAudioPassIfVisible() {
        if (audioPassPage && currentTab == "SETTINGS" && ::page.isInitialized) {
            render("SETTINGS")
        }
    }

    /** First-run welcome for fresh installs only; upgrades keep the existing experience. */
    private fun showFirstRunOnboardingIfNeeded() {
        val prefs = getSharedPreferences("melodify_settings", MODE_PRIVATE)
        if (prefs.getBoolean("onboarding_completed", false)) return
        val isFreshInstall = runCatching {
            val info = packageManager.getPackageInfo(packageName, 0)
            info.firstInstallTime == info.lastUpdateTime
        }.getOrDefault(false)
        if (!isFreshInstall) {
            // Do not surprise existing users with a new onboarding screen after an update.
            prefs.edit().putBoolean("onboarding_completed", true).apply()
            return
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(26), dp(24), dp(20))
            background = rounded(panel, 24)
        }
        root.addView(text("WELCOME TO MELODIFY", 11f, accent, true), margin(0, 0, 0, 10))
        root.addView(text("Your music. Your way.", 25f, Color.WHITE, true), margin(0, 0, 0, 8))
        root.addView(text(
            "A music space made for listening, discovering and shaping your own sound.",
            14f, muted, false
        ), margin(0, 0, 0, 18))
        root.addView(text("What should we call you?", 14f, Color.WHITE, true), margin(0, 0, 0, 8))
        val nameInput = EditText(this).apply {
            hint = "Your name (optional)"
            setSingleLine(true)
            textSize = 16f
            setTextColor(Color.WHITE)
            setHintTextColor(muted)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = rounded(Color.rgb(39, 42, 58), 14)
            setText(prefs.getString("display_name", "") ?: "")
        }
        root.addView(nameInput, LinearLayout.LayoutParams(-1, dp(52)))
        root.addView(text(
            "Your name and preferences stay on this device. No account or sign-up is needed.",
            12f, muted, false
        ), margin(0, 10, 0, 18))
        lateinit var dialog: android.app.AlertDialog
        val start = Button(this).apply {
            text = "Start listening"
            isAllCaps = false
            setOnClickListener {
                val displayName = nameInput.text?.toString()?.trim()?.take(32).orEmpty()
                prefs.edit()
                    .putString("display_name", displayName)
                    .putBoolean("onboarding_completed", true)
                    .apply()
                dialog.dismiss()
                render("HOME")
            }
        }
        val skip = TextView(this).apply {
            text = "Skip for now"
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(muted)
            setPadding(0, dp(14), 0, dp(4))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                prefs.edit().putBoolean("onboarding_completed", true).apply()
                dialog.dismiss()
            }
        }
        root.addView(start, LinearLayout.LayoutParams(-1, dp(48)))
        root.addView(skip, LinearLayout.LayoutParams(-1, dp(42)))
        dialog = android.app.AlertDialog.Builder(this)
            .setView(root)
            .setCancelable(false)
            .create()
        dialog.show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("melodify_settings", MODE_PRIVATE)
        lightTheme = prefs.getBoolean("light_theme", false)
        // Royal Touch is the default full-interface theme.
        themePreset = prefs.getString("theme_preset", "Royal Touch") ?: "Royal Touch"
        if (themePreset == "Default") themePreset = "Royal Touch"
        fontSizePreference = prefs.getString("font_size_preference", "Normal") ?: "Normal"
        if (prefs.getString("theme_preset", null) != themePreset) {
            prefs.edit().putString("theme_preset", themePreset)
                .putBoolean("light_theme", false)
                .putInt("accent_index", 3)
                .putBoolean("dynamic_theme", false)
                .apply()
            lightTheme = false
        }
        uiFontScale = when (fontSizePreference) { "Small" -> 0.90f; "Large" -> 1.12f; else -> 1.0f }
        accentIndex = prefs.getInt("accent_index", 3).coerceIn(0, accentChoices.lastIndex)
        if (themePreset == "Royal Touch") {
            accentIndex = 3
            accent = Color.rgb(220, 184, 112)
            muted = Color.rgb(190, 177, 148)
            lightTheme = false
        }
        bassStrength = prefs.getInt("bass_strength", 0).coerceIn(0, 700)
        eqPreset = prefs.getString("eq_preset", "Flat") ?: "Flat"
        playbackSpeed = prefs.getFloat("playback_speed", 1.0f).coerceIn(0.75f, 2.0f)
        shuffleEnabled = prefs.getBoolean("shuffle_enabled", false)
        repeatMode = prefs.getInt("repeat_mode", Player.REPEAT_MODE_OFF).coerceIn(Player.REPEAT_MODE_OFF, Player.REPEAT_MODE_ALL)
        dynamicThemeEnabled = prefs.getBoolean("dynamic_theme", false)
        gaplessEnabled = prefs.getBoolean("gapless_playback", true)
        audioQualityPreference = prefs.getString("audio_quality_preference", "Medium · 256 kbps") ?: "Medium · 256 kbps"
        audioQualityJioSaavn = prefs.getString("audio_quality_jiosaavn", "Use global") ?: "Use global"
        audioQualityAudius = prefs.getString("audio_quality_audius", "Use global") ?: "Use global"
        crossfeedEnabled = prefs.getBoolean("fx_crossfeed", false)
        crossfeedAmount = prefs.getInt("fx_crossfeed_amount", 35).coerceIn(0, 100)
        stageEnabled = prefs.getBoolean("fx_stage", false)
        stageWidth = prefs.getInt("fx_stage_width", 120).coerceIn(100, 160)
        stereoEnhancementProcessor.crossfeedEnabled = crossfeedEnabled
        stereoEnhancementProcessor.crossfeedAmount = crossfeedAmount
        stereoEnhancementProcessor.stageEnabled = stageEnabled
        stereoEnhancementProcessor.stageWidth = stageWidth
        fadeOnPauseResume = prefs.getBoolean("transition_fade_pause", true)
        transitionFadeMs = prefs.getInt("transition_fade_ms", 350).coerceIn(100, 1500)
        showVisualizer = prefs.getBoolean("show_visualizer", true)
        playerLayoutPreference = prefs.getString("player_layout", "Classic") ?: "Classic"
        showLyrics = prefs.getBoolean("show_lyrics", true)
        lyricsOffsetMs = prefs.getLong("lyrics_offset_ms", 0L).coerceIn(-10000L, 10000L)
        lyricsRomajiEnabled = prefs.getBoolean("lyrics_romaji_enabled", false)
        keepScreenAwake = prefs.getBoolean("keep_screen_awake", false)
        openNowPlayingOnLaunch = prefs.getBoolean("open_now_playing_on_launch", false)
        jioSaavnEnabled = prefs.getBoolean("integration_jiosaavn", true)
        audiusEnabled = prefs.getBoolean("integration_audius", true)
        lyricsServiceEnabled = prefs.getBoolean("integration_lrclib", true)
        listenBrainzEnabled = getSharedPreferences("melodify_secure_integrations", MODE_PRIVATE).getBoolean("listenbrainz_enabled", false)
        pauseOnHeadphoneDisconnect = prefs.getBoolean("device_pause_on_unplug", true)
        customEqLevels = (prefs.getString("eq_custom_levels", "0,0,0,0,0") ?: "0,0,0,0,0").split(",").mapNotNull { it.toIntOrNull() }.take(5).let { (it + List(5 - it.size) { 0 }).toIntArray() }
        eqEnabled = prefs.getBoolean("eq_enabled", true)
        eqPreamp = prefs.getInt("eq_preamp", 0).coerceIn(-12, 0)
        autoPreampEnabled = prefs.getBoolean("eq_auto_preamp", true)
        loudnessEnabled = prefs.getBoolean("fx_loudness", false)
        loudnessBoostDb = prefs.getInt("fx_loudness_boost", 2).coerceIn(0, 6)
        eightDAudioEnabled = prefs.getBoolean("fx_8d", false)
        spatialAudioEnabled = prefs.getBoolean("fx_spatial_audio", false)
        spatialDepth = prefs.getInt("fx_spatial_depth", 85).coerceIn(0, 100)
        reverbEnabled = prefs.getBoolean("fx_reverb", false)
        roomReverb = prefs.getInt("fx_room_reverb", 40).coerceIn(0, 100)
        eightDSpeed = prefs.getInt("fx_8d_speed", 15).coerceIn(5, 40)
        stereoRotationProcessor.enabled = eightDAudioEnabled
        stereoRotationProcessor.speed = eightDSpeed
        stereoRotationProcessor.depth = spatialDepth
        preservePitch = prefs.getBoolean("fx_preserve_pitch", true)
        playbackPitch = prefs.getInt("fx_pitch", 0).coerceIn(-12, 12)
        exponentialVolumeEnabled = prefs.getBoolean("fx_exp_volume", false)
        appVolume = prefs.getInt("fx_app_volume", 100).coerceIn(0, 100)
        monoAudioEnabled = prefs.getBoolean("fx_mono_audio", false)
        evenOutSongsEnabled = prefs.getBoolean("fx_even_out_songs", false)
        trackLoudnessProcessor.enabled = evenOutSongsEnabled
        stereoEnhancementProcessor.crossfeedEnabled = crossfeedEnabled
        stereoEnhancementProcessor.crossfeedAmount = crossfeedAmount
        stereoEnhancementProcessor.stageEnabled = stageEnabled
        stereoEnhancementProcessor.stageWidth = stageWidth
        stereoRotationProcessor.enabled = eightDAudioEnabled
        stereoRotationProcessor.speed = eightDSpeed
        stereoRotationProcessor.depth = spatialDepth
        runCatching {
            val savedNodes = JSONArray(prefs.getString("eq_parametric_nodes", "[]") ?: "[]")
            if (savedNodes.length() > 0) {
                eqNodes.clear()
                for (i in 0 until savedNodes.length()) {
                    val item = savedNodes.getJSONObject(i)
                    eqNodes.add(EqNode(item.optInt("frequency", 1000).coerceIn(20, 20000),
                        item.optDouble("gain", 0.0).toFloat().coerceIn(-12f, 12f),
                        item.optDouble("q", 1.4).toFloat().coerceIn(0.1f, 10f),
                        item.optString("filter", "Peak"), item.optBoolean("enabled", true)))
                }
            }
        }

        // Reconnect the Activity UI to playback that is still owned by the foreground service.
        PlaybackNotificationService.sharedPlayer?.let { shared ->
            if (shared.mediaItemCount > 0) {
                exoPlayer = shared
                shared.setPlaybackParameters(androidx.media3.common.PlaybackParameters(playbackSpeed, if (preservePitch) 1f else Math.pow(2.0, playbackPitch / 12.0).toFloat()))
                shared.shuffleModeEnabled = shuffleEnabled
                shared.repeatMode = repeatMode
                currentStreamUrl = shared.currentMediaItem?.localConfiguration?.uri?.toString()
                currentTrackTitle = PlaybackNotificationService.trackTitle
                currentArtworkUrl = PlaybackNotificationService.trackArtworkUrl
                nowPlayingLabel = if (shared.isPlaying) "Playing: $currentTrackTitle" else "Playback paused"
            }
        }

        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 4108)
        }
        applyPalette()
        if (keepScreenAwake) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            setPadding(dp(22), dp(26), dp(22), dp(14))
        }
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        render(if (openNowPlayingOnLaunch && exoPlayer?.isPlaying == true) "NOW_PLAYING" else "HOME")
        setContentView(page)
        showFirstRunOnboardingIfNeeded()
    }

    private fun openFullPlayer() {
        if (currentTab != "NOW_PLAYING") playerReturnTab = currentTab
        render("NOW_PLAYING")
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (customVideoView != null) {
            hideCustomVideoView()
            return
        }
        // Let users navigate back through YouTube results before collapsing the player.
        val videoView = playerVideoWebView
        if (currentTab == "NOW_PLAYING" && videoModeEnabled && videoView != null && videoView.canGoBack()) {
            videoView.goBack()
            return
        }
        if (currentTab == "NOW_PLAYING") {
            videoModeEnabled = false
            playerVideoWebView?.onPause()
            playerVideoWebView?.destroy()
            playerVideoWebView = null
            render(playerReturnTab.takeIf { it != "NOW_PLAYING" } ?: "HOME")
        } else {
            super.onBackPressed()
        }
    }

    @Suppress("DEPRECATION")
    private fun hideCustomVideoView() {
        val videoView = customVideoView ?: return
        (videoView.parent as? ViewGroup)?.removeView(videoView)
        customVideoView = null
        window.decorView.systemUiVisibility = previousSystemUiVisibility
        customVideoViewCallback?.onCustomViewHidden()
        customVideoViewCallback = null
        setContentView(page)
    }

    private fun hasMiniPlayerContent(): Boolean {
        val player = exoPlayer
        return (player != null && player.mediaItemCount > 0 && player.currentMediaItem != null) ||
            !currentStreamUrl.isNullOrBlank()
    }

    private fun render(tab: String) {
        val previousTab = currentTab
        currentTab = tab
        if (tab != "NOW_PLAYING") {
            stopAudioVisualizer()
            visualizerView = null
        }
        page.removeAllViews()
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this)
        scroll.addView(content)

        when (tab) {
            "HOME" -> renderHome()
            "SEARCH" -> renderSearch()
            "LIBRARY" -> renderLibrary()
            "SETTINGS" -> renderSettings()
            "PREMIUM" -> renderPremium()
            "NOW_PLAYING" -> renderNowPlaying()
            "DETAIL" -> renderDetailPage()
        }

        page.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        if (currentTab != "NOW_PLAYING" && hasMiniPlayerContent()) page.addView(miniPlayer(), margin(0, 8, 0, 4))
        page.addView(bottomNav())

        // Smooth Mochy-inspired vertical transition when opening or dismissing the full player.
        if (tab == "NOW_PLAYING" || previousTab == "NOW_PLAYING") {
            page.alpha = 0f
            page.translationY = if (tab == "NOW_PLAYING") dp(28).toFloat() else -dp(14).toFloat()
            page.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(220L)
                .setInterpolator(AccelerateDecelerateInterpolator())
                .start()
        }
    }

    private fun renderHome() {
        if (themePreset == "Royal Touch") {
            renderRoyalTouchHome()
        } else {
            renderDefaultHome()
        }
    }

    private fun renderRoyalTouchHome() {
        val gold = Color.rgb(220, 184, 112)
        val ivory = Color.rgb(245, 245, 245)
        val playing = hasMiniPlayerContent() && exoPlayer?.currentMediaItem != null
        // Keep the Home hero proportional: a compact discovery canvas when idle,
        // with a little more room when it is showing the active track.
        val homeHeroHeight = if (playing) 320 else 260

        // Compact Mochy-inspired top bar: app mark on the left, profile shortcut on the right.
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(2), dp(2), dp(8))
        }
        val brandMark = TextView(this).apply {
            contentDescription = "Melodify home"
            text = "M"
            isClickable = true
            isFocusable = true
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            textSize = 27f
            gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setOnClickListener { render("HOME") }
        }
        topBar.addView(brandMark, LinearLayout.LayoutParams(dp(52), dp(58)))
        val brandText = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(3), 0, 0, 0)
            setOnClickListener { render("HOME") }
        }
        brandText.isClickable = true
        brandText.isFocusable = true
        brandText.minimumHeight = dp(48)
        brandText.contentDescription = "Melodify home, open Home tab"
        brandText.addView(text("MELODIFY", 16f, ivory, true).apply {
            letterSpacing = 0.12f
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        })
        brandText.addView(text("MUSIC PLAYER", 9f, gold, true).apply {
            letterSpacing = 0.18f
        }, margin(0, 2, 0, 0))
        topBar.addView(brandText, LinearLayout.LayoutParams(-2, dp(50)))
        topBar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        val savedDisplayName = getSharedPreferences("melodify_settings", MODE_PRIVATE)
            .getString("display_name", "")?.trim().orEmpty()
        val profile = TextView(this).apply {
            contentDescription = if (savedDisplayName.isBlank()) "Open settings" else "Open settings for $savedDisplayName"
            text = savedDisplayName.firstOrNull()?.uppercaseChar()?.toString() ?: "♙"
            isClickable = true
            isFocusable = true
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            textSize = 27f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = rounded(Color.rgb(28, 28, 30), 50)
            setOnClickListener { render("SETTINGS") }
        }
        topBar.addView(profile, LinearLayout.LayoutParams(dp(54), dp(54)))
        content.addView(topBar, margin(0, 0, 0, 8))
        content.addView(speedDialHomeCard(), margin(0, 0, 0, 16))

        // Large artwork-led now-playing canvas. When idle, retain the same space
        // and show the empty-state message just like the supplied reference.
        val hero = android.widget.FrameLayout(this).apply {
            background = rounded(Color.rgb(8, 8, 9), 22)
            clipToOutline = true
            minimumHeight = dp(homeHeroHeight)
        }
        if (playing) {
            val artworkBackdrop = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                // Resolve missing provider covers through the shared fallback loader.
                alpha = 0.82f
                loadTrackArtwork(currentTrackForLibrary(), this)
                contentDescription = "Now playing background artwork"
            }
            hero.addView(artworkBackdrop, android.widget.FrameLayout.LayoutParams(-1, -1))
        }
        val shade = View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0x18000000, 0x38000000, 0xB8000000.toInt())
            )
        }
        hero.addView(shade, android.widget.FrameLayout.LayoutParams(-1, -1))
        val heroText = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.BOTTOM
            setPadding(dp(18), dp(18), dp(18), dp(20))
        }
        if (playing) {
            val homeNowLabel = text("NOW PLAYING", 13f, Color.LTGRAY, true)
            heroText.addView(homeNowLabel, margin(0, 0, 0, 6))
            animateTrackChange(homeNowLabel)
            heroText.addView(text(currentTrackTitle, 25f, Color.WHITE, true).apply {
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            }, margin(0, 0, 0, 12))
            val heroPause = TextView(this).apply {
                text = if (exoPlayer?.isPlaying == true) "Ⅱ  Pause" else "▶  Play"
                contentDescription = if (exoPlayer?.isPlaying == true) "Pause current track" else "Resume current track"
                isFocusable = true
                textSize = 16f
                gravity = Gravity.CENTER
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.rgb(35, 35, 35))
                background = rounded(Color.rgb(235, 235, 235), 28)
                setOnClickListener {
                    togglePlayback()
                    render("HOME")
                }
            }
            heroText.addView(heroPause, LinearLayout.LayoutParams(dp(142), dp(54)))
            hero.setOnClickListener { openFullPlayer() }
        } else {
            heroText.addView(text("Nothing here yet", 18f, Color.LTGRAY, true), margin(0, 0, 0, 7))
            heroText.addView(text("Play something and it shows up here", 27f, Color.WHITE, true).apply {
                maxLines = 2
            }, margin(0, 0, 0, 14))
            val exploreButton = TextView(this).apply {
                text = "⌕  Explore music"
                contentDescription = "Explore trending music"
                isFocusable = true
                textSize = 14f
                gravity = Gravity.CENTER
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.rgb(35, 35, 35))
                background = rounded(Color.rgb(235, 235, 235), 26)
                setOnClickListener {
                    pendingHomeSearchQuery = "trending Bollywood songs"
                    searchFilter = "All"
                    render("SEARCH")
                }
            }
            heroText.addView(exploreButton, LinearLayout.LayoutParams(dp(166), dp(48)))
        }
        hero.addView(heroText, android.widget.FrameLayout.LayoutParams(-1, -1, Gravity.BOTTOM))
        content.addView(hero, LinearLayout.LayoutParams(-1, dp(homeHeroHeight)).apply {
            bottomMargin = dp(20)
        })

        // Bring the existing listening recap onto Home, matching Mochy's Rewrap
        // entry point without inventing yearly data that this app does not collect.
        val homeWeekSeconds = weeklyListeningSeconds()
        val homeWeekTop = weeklyTopTracks(1).firstOrNull()
        if (homeWeekSeconds > 0 || homeWeekTop != null) {
            val weekMinutes = homeWeekSeconds / 60
            val weekSummary = if (weekMinutes >= 60) {
                "${weekMinutes / 60}h ${weekMinutes % 60}m listened"
            } else {
                "${weekMinutes}m listened"
            }
            val recapCard = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(14), dp(14), dp(14))
                background = GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    intArrayOf(Color.rgb(66, 48, 31), Color.rgb(29, 25, 23))
                ).apply { cornerRadius = dp(18).toFloat() }
                isClickable = true
                isFocusable = true
                contentDescription = "Your listening recap: $weekSummary. Open Library."
                setOnClickListener { render("LIBRARY") }
            }
            val recapCopy = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(text("YOUR WEEK IN MUSIC", 10f, gold, true))
                addView(text(weekSummary, 19f, Color.WHITE, true), margin(0, 4, 0, 2))
                addView(text(homeWeekTop?.let { "Top track: ${it.first}" } ?: "Keep listening to build your recap",
                    11f, Color.LTGRAY, false).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            }
            recapCard.addView(recapCopy, LinearLayout.LayoutParams(0, -2, 1f))
            recapCard.addView(text("VIEW  →", 10f, gold, true))
            content.addView(recapCard, margin(0, 0, 0, 20))
        }

        // Give listening history its own quick-resume shelf instead of mixing
        // recently played tracks into the recommendation carousel.
        val recent = collectionTracks("recent")
        if (recent.isNotEmpty()) {
            val recentHeader = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            recentHeader.addView(text("Recently played", 18f, Color.WHITE, true),
                LinearLayout.LayoutParams(0, -2, 1f))
            recentHeader.addView(text("YOUR HISTORY", 9f, gold, true).apply {
                letterSpacing = 0.12f
            })
            content.addView(recentHeader, margin(0, 0, 0, 10))

            val recentCards = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            recent.take(10).forEach { track ->
                val recentCard = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    isClickable = true
                    isFocusable = true
                    contentDescription = "Resume ${track.title} by ${track.artist}"
                    setOnClickListener {
                        queueTracks.clear()
                        queueTracks.addAll(recent)
                        playQueuedTrack(track)
                    }
                }
                val recentCover = ImageView(this).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    background = rounded(Color.rgb(30, 30, 32), 14)
                    clipToOutline = true
                    loadTrackArtwork(track, this)
                    contentDescription = "Album artwork for ${track.title}"
                }
                recentCard.addView(recentCover, LinearLayout.LayoutParams(dp(108), dp(108)))
                recentCard.addView(text(track.title, 11f, Color.WHITE, true).apply {
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }, margin(0, 6, 0, 0))
                recentCard.addView(text(track.artist, 10f, Color.GRAY, false).apply {
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }, margin(0, 2, 0, 0))
                recentCards.addView(recentCard, LinearLayout.LayoutParams(dp(108), -2).apply {
                    rightMargin = dp(12)
                })
            }
            content.addView(android.widget.HorizontalScrollView(this).apply {
                contentDescription = "Recently played tracks. Swipe horizontally to resume."
                isHorizontalScrollBarEnabled = false
                clipToPadding = false
                addView(recentCards)
            }, margin(0, 0, 0, 22))
        }

        val sectionHeader = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        sectionHeader.addView(text("FOR YOU", 13f, Color.GRAY, true))
        sectionHeader.addView(text("Recommended for you", 21f, Color.WHITE, true), margin(0, 2, 0, 12))
        content.addView(sectionHeader)

        // Build a real, de-duplicated recommendation pool from the user's available music.
        // Never repeat tracks just to fill the carousel.
        val recommendationPool = mutableListOf<Track>()
        fun addRecommendationTracks(items: List<Track>) {
            items.forEach { candidate ->
                if (recommendationPool.none { it.streamUrl == candidate.streamUrl }) {
                    recommendationPool.add(candidate)
                }
            }
        }
        addRecommendationTracks(queueTracks.toList())
        addRecommendationTracks(recent)
        addRecommendationTracks(collectionTracks("favourites"))
        addRecommendationTracks(collectionTracks("offline"))
        getPlaylistNames().forEach { playlistName ->
            addRecommendationTracks(collectionTracks(playlistStorageKey(playlistName)))
        }
        val recommendationTracks = recommendationPool.take(20)
        if (recommendationTracks.isNotEmpty()) {
            val screenWidthDp = (resources.displayMetrics.widthPixels / resources.displayMetrics.density).toInt()
            // Two larger artwork cards keep recommendations readable on phone screens
            // while preserving the horizontal swipe interaction for the full list.
            val cardWidthDp = ((screenWidthDp - 52) / 2).coerceAtLeast(148)
            val cards = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            recommendationTracks.forEach { track ->
                cards.addView(homeRecommendationCard(track, recommendationTracks, cardWidthDp),
                    LinearLayout.LayoutParams(dp(cardWidthDp), -2).apply { rightMargin = dp(10) })
            }
            val carousel = android.widget.HorizontalScrollView(this).apply {
                contentDescription = "Recommended for You. Swipe horizontally to browse up to twenty songs."
                isHorizontalScrollBarEnabled = false
                isVerticalScrollBarEnabled = false
                clipToPadding = false
                isFillViewport = false
                addView(cards)
            }
            content.addView(carousel, margin(0, 0, 0, 8))
            content.addView(text("Swipe to discover more songs", 10f, Color.GRAY, false), margin(0, 2, 0, 0))
        } else {
            val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            content.addView(results)
            if (!homeCatalogRequested) {
                homeCatalogRequested = true
                searchCatalog("trending Bollywood songs", results)
            } else {
                content.addView(text("Finding music for you…", 13f, Color.GRAY, false), margin(0, 4, 0, 12))
            }
        }

        content.addView(text("Try something new", 18f, Color.WHITE, true), margin(0, 22, 0, 10))
        val discover = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf(
            Triple("Bollywood", "Bollywood latest songs", 0xFF633C2E.toInt()),
            Triple("Punjabi", "Punjabi hits", 0xFF3D4C57.toInt()),
            Triple("Haryanvi", "Haryanvi songs", 0xFF5B4B2E.toInt()),
            Triple("Bhojpuri", "Bhojpuri hits", 0xFF65402F.toInt()),
            Triple("English", "Top English tracks", 0xFF344A56.toInt())
        ).forEachIndexed { index, item ->
            val tile = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.BOTTOM
                setPadding(dp(14), dp(13), dp(14), dp(13))
                background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    intArrayOf(item.third, Color.rgb(15, 15, 16))).apply { cornerRadius = dp(18).toFloat() }
                contentDescription = "Explore " + item.first + " music"
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    pendingHomeSearchQuery = item.second
                    searchFilter = "All"
                    render("SEARCH")
                }
            }
            tile.addView(text("GENRE  0${index + 1}", 9f, 0xFFD8C39E.toInt(), true).apply {
                letterSpacing = 0.16f
            }, LinearLayout.LayoutParams(-1, -2))
            tile.addView(text(item.first, 17f, Color.WHITE, true), margin(0, 5, 0, 4))
            tile.addView(text("Explore mix  →", 11f, 0xFFD0D0D0.toInt(), false))
            discover.addView(tile, LinearLayout.LayoutParams(dp(150), dp(116)).apply {
                rightMargin = dp(10)
            })
        }
        content.addView(android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            addView(discover)
        })
    }


    private fun speedDialTracks(): List<Track> {
        val combined = mutableListOf<Track>()
        listOf("recent", "favourites", "offline").forEach { key ->
            collectionTracks(key).forEach { track ->
                if (combined.none { it.streamUrl == track.streamUrl }) combined.add(track)
            }
        }
        getPlaylistNames().forEach { name ->
            collectionTracks(playlistStorageKey(name)).forEach { track ->
                if (combined.none { it.streamUrl == track.streamUrl }) combined.add(track)
            }
        }
        queueTracks.forEach { track ->
            if (combined.none { it.streamUrl == track.streamUrl }) combined.add(track)
        }
        return combined.take(9)
    }

    private fun speedDialHomeCard(): View {
        val gold = Color.rgb(220, 184, 112)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(14), dp(14))
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.rgb(43, 34, 22), Color.rgb(17, 17, 18))).apply {
                cornerRadius = dp(22).toFloat()
                setStroke(dp(1), Color.rgb(112, 86, 48))
            }
            isClickable = true
            isFocusable = true
            setOnClickListener { showSpeedDialGrid() }
        }
        val copy = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val dialTracks = speedDialTracks()
        copy.addView(text("SPEED DIAL", 10f, gold, true).apply { letterSpacing = 0.16f })
        copy.addView(text("Quick picks for you", 16f, Color.WHITE, true), margin(0, 5, 0, 4))
        val dialHint = if (dialTracks.isEmpty()) {
            "Play or save music to build your dial"
        } else {
            "${dialTracks.size} tracks ready • Tap to open"
        }
        copy.addView(text(dialHint, 11f, Color.rgb(185, 177, 160), false).apply {
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        card.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        val collage = android.widget.FrameLayout(this).apply { contentDescription = "Speed Dial album artwork collage" }
        val covers = dialTracks.take(3)
        listOf(0 to -dp(9), 1 to 0, 2 to dp(9)).forEach { (index, offset) ->
            val cover = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = rounded(Color.rgb(54, 47, 35), 10)
                clipToOutline = true
                rotation = when (index) { 0 -> -13f; 1 -> 0f; else -> 13f }
                covers.getOrNull(index)?.artworkUrl?.let { loadArtwork(it, this) }
                contentDescription = covers.getOrNull(index)?.let { "Cover art: ${it.title}" } ?: "Music artwork"
            }
            collage.addView(cover, android.widget.FrameLayout.LayoutParams(dp(48), dp(58), Gravity.CENTER).apply { leftMargin = offset })
        }
        card.addView(collage, LinearLayout.LayoutParams(dp(112), dp(66)))
        card.contentDescription = "Speed Dial. ${dialTracks.size} quick music picks. Open quick music shortcuts."
        return card
    }

    private fun showSpeedDialGrid() {
        val tracks = speedDialTracks()
        val gold = Color.rgb(220, 184, 112)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.rgb(17, 17, 19))
                cornerRadius = dp(22).toFloat()
            }
        }
        val heading = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val headingText = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        headingText.addView(text("SPEED DIAL", 11f, gold, true))
        headingText.addView(text("Your quick music picks", 19f, Color.WHITE, true), margin(0, 3, 0, 0))
        heading.addView(headingText, LinearLayout.LayoutParams(0, -2, 1f))
        val random = TextView(this).apply {
            text = "⤨  Random"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(25, 23, 19))
            background = rounded(gold, 20)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                if (tracks.isNotEmpty()) {
                    val chosen = tracks.random()
                    queueTracks.clear()
                    queueTracks.addAll(tracks)
                    playQueuedTrack(chosen)
                    speedDialog?.dismiss()
                } else Toast.makeText(this@MainActivity, "Play or save some music first", Toast.LENGTH_SHORT).show()
            }
        }
        heading.addView(random)
        root.addView(heading, margin(0, 0, 0, 14))
        val grid = android.widget.GridLayout(this).apply { columnCount = 3; rowCount = 3; alignmentMode = android.widget.GridLayout.ALIGN_BOUNDS; useDefaultMargins = false }
        if (tracks.isEmpty()) {
            root.addView(text("Your Speed Dial is waiting for music. Play a song or add tracks to Favourites and they will appear here.", 13f, Color.LTGRAY, false), margin(0, 12, 0, 16))
        } else {
            tracks.forEachIndexed { index, track ->
                val tile = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    setPadding(dp(5), dp(5), dp(5), dp(8))
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        queueTracks.clear()
                        queueTracks.addAll(tracks)
                        playQueuedTrack(track)
                        speedDialog?.dismiss()
                    }
                    setOnLongClickListener {
                        android.app.AlertDialog.Builder(this@MainActivity)
                            .setTitle(track.title)
                            .setItems(arrayOf("Play now", "Add to favourites", "Add to playlist", "View artist")) { _, which ->
                                when (which) {
                                    0 -> { queueTracks.clear(); queueTracks.addAll(tracks); playQueuedTrack(track); speedDialog?.dismiss() }
                                    1 -> {
                                        val added = toggleFavourite(track)
                                        Toast.makeText(this@MainActivity, if (added) "Added to favourites" else "Removed from favourites", Toast.LENGTH_SHORT).show()
                                    }
                                    2 -> showAddToPlaylistDialog(track)
                                    3 -> { speedDialog?.dismiss(); openDetailPage("ARTIST", track.artist) }
                                }
                            }.show()
                        true
                    }
                }
                val art = ImageView(this).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    background = rounded(Color.rgb(43, 39, 31), 14)
                    clipToOutline = true
                    loadTrackArtwork(track, this)
                    contentDescription = "Play ${track.title} by ${track.artist}"
                }
                tile.addView(art, LinearLayout.LayoutParams(dp(82), dp(82)))
                tile.addView(text(track.title, 11f, Color.WHITE, true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; gravity = Gravity.CENTER }, margin(0, 6, 0, 0))
                tile.addView(text(track.artist, 9f, Color.LTGRAY, false).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; gravity = Gravity.CENTER }, margin(0, 2, 0, 0))
                val params = android.widget.GridLayout.LayoutParams(
                    android.widget.GridLayout.spec(index / 3, 1f),
                    android.widget.GridLayout.spec(index % 3, 1f)
                ).apply { width = 0; height = -2; setMargins(dp(2), dp(2), dp(2), dp(2)) }
                grid.addView(tile, params)
            }
            root.addView(grid)
        }
        root.addView(text("Tap a cover to play • Long-press for more actions", 10f, Color.GRAY, false), margin(0, 10, 0, 0))
        val scroll = ScrollView(this).apply { isFillViewport = true; addView(root) }
        speedDialog = android.app.AlertDialog.Builder(this).setView(scroll).setNegativeButton("Close", null).create()
        speedDialog?.show()
        speedDialog?.window?.setBackgroundDrawableResource(android.R.color.transparent)
    }

    private var speedDialog: android.app.AlertDialog? = null

    private fun homeRecommendationCard(track: Track, tracks: List<Track>, cardWidthDp: Int): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            isFocusable = true
            setOnClickListener {
                queueTracks.clear()
                queueTracks.addAll(tracks)
                playQueuedTrack(track)
            }
            contentDescription = "Play ${track.title} by ${track.artist}"
        }
        val cover = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(Color.rgb(30, 30, 32), 16)
            clipToOutline = true
            loadTrackArtwork(track, this)
            contentDescription = "Album artwork for ${track.title}"
        }
        card.addView(cover, LinearLayout.LayoutParams(-1, dp(cardWidthDp)))
        card.addView(text(track.title, 13f, Color.WHITE, true).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, margin(0, 8, 0, 0))
        card.addView(text(track.artist, 11f, Color.GRAY, false).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, margin(0, 3, 0, 0))
        return card
    }

    private fun homeRecommendationRow(track: Track, tracks: List<Track>): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(3), dp(4), dp(3))
            setOnClickListener {
                queueTracks.clear()
                queueTracks.addAll(tracks)
                playQueuedTrack(track)
            }
        }
        val cover = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(Color.rgb(30, 30, 32), 15)
            clipToOutline = true
            loadTrackArtwork(track, this)
            contentDescription = "Song cover"
        }
        row.addView(cover, LinearLayout.LayoutParams(dp(68), dp(68)).apply {
            rightMargin = dp(13)
        })
        val labels = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        labels.addView(text(track.title, 16f, Color.WHITE, true).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        labels.addView(text(track.artist, 13f, Color.GRAY, false).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, margin(0, 3, 0, 0))
        row.addView(labels, LinearLayout.LayoutParams(0, -2, 1f))
        val more = TextView(this).apply {
            text = "•••"
            textSize = 17f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = rounded(Color.rgb(35, 35, 37), 40)
            setOnClickListener {
                android.app.AlertDialog.Builder(this@MainActivity)
                    .setItems(arrayOf("Play now", "Add to favourites", "Add to playlist")) { _, which ->
                        when (which) {
                            0 -> {
                                queueTracks.clear()
                                queueTracks.addAll(tracks)
                                playQueuedTrack(track)
                            }
                            1 -> {
                                val added = toggleFavourite(track)
                                Toast.makeText(this@MainActivity, if (added) "Added to favourites" else "Removed from favourites", Toast.LENGTH_SHORT).show()
                            }
                            2 -> showAddToPlaylistDialog(track)
                        }
                    }.show()
            }
        }
        row.addView(more, LinearLayout.LayoutParams(dp(44), dp(44)).apply {
            leftMargin = dp(7)
        })
        return row
    }

    private fun renderDefaultHome() {
        // Reference-inspired home: recent tracks first, curated mixes, then library.
        val homeRecent = collectionTracks("recent").take(3)
        if (homeRecent.isNotEmpty()) {
            val recentHeader = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            recentHeader.addView(text("Continue listening", 23f, Color.WHITE, true),
                LinearLayout.LayoutParams(0, -2, 1f))
            recentHeader.addView(text("YOUR RECENTS", 10f, accent, true))
            content.addView(recentHeader, margin(0, 12, 0, 14))

            homeRecent.forEach { track ->
                val recentCard = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = GradientDrawable(
                        GradientDrawable.Orientation.TL_BR,
                        intArrayOf(Color.rgb(35, 32, 57), Color.rgb(28, 25, 45))
                    ).apply {
                        cornerRadius = dp(20).toFloat()
                        setStroke(dp(1), Color.rgb(66, 58, 91))
                    }
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                }
                val cover = ImageView(this).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    background = roundedGradient()
                    clipToOutline = true
                    loadTrackArtwork(track, this)
                    contentDescription = "Album artwork"
                }
                recentCard.addView(cover, LinearLayout.LayoutParams(dp(66), dp(66)).apply {
                    rightMargin = dp(12)
                })
                val labels = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                labels.addView(text(track.title, 16f, Color.WHITE, true).apply {
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
                labels.addView(text("${track.artist} · Recently played · ${track.source}", 11f, muted, false).apply {
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }, margin(0, 4, 0, 0))
                recentCard.addView(labels, LinearLayout.LayoutParams(0, -2, 1f))
                val play = TextView(this).apply {
                    text = "▶"
                    textSize = 20f
                    gravity = Gravity.CENTER
                    setTextColor(Color.WHITE)
                    background = GradientDrawable(
                        GradientDrawable.Orientation.TL_BR,
                        intArrayOf(accent, Color.rgb(119, 65, 220))
                    ).apply { shape = GradientDrawable.OVAL }
                    setOnClickListener {
                        queueTracks.clear()
                        queueTracks.addAll(homeRecent)
                        playQueuedTrack(track)
                    }
                }
                recentCard.addView(play, LinearLayout.LayoutParams(dp(52), dp(52)).apply {
                    leftMargin = dp(10)
                })
                recentCard.setOnClickListener {
                    queueTracks.clear()
                    queueTracks.addAll(homeRecent)
                    playQueuedTrack(track)
                }
                content.addView(recentCard, margin(0, 0, 0, 9))
            }
            content.addView(View(this), LinearLayout.LayoutParams(1, dp(20)))
        } else {
            content.addView(text("Welcome to Melodify", 24f, Color.WHITE, true), margin(0, 12, 0, 6))
            content.addView(text("Find your next favourite song.", 13f, muted, false), margin(0, 0, 0, 18))
        }

        val madeHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        madeHeader.addView(text("Made for you", 23f, Color.WHITE, true),
            LinearLayout.LayoutParams(0, -2, 1f))
        madeHeader.addView(text("SEE ALL  →", 11f, accent, true).apply {
            contentDescription = "See all music recommendations"
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            minHeight = dp(48)
            setPadding(dp(10), 0, dp(10), 0)
            setOnClickListener { render("SEARCH") }
        })
        content.addView(madeHeader, margin(0, 0, 0, 14))

        val albums = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        albums.addView(artCard("Purple\nfrequency", "ELECTRONIC • MIX",
            intArrayOf(0xFF6E36C8.toInt(), 0xFF24123F.toInt()), "♫", "electronic dance music mix"),
            LinearLayout.LayoutParams(dp(154), dp(188)).apply { rightMargin = dp(12) })
        albums.addView(artCard("After\ndark", "NIGHT DRIVE",
            intArrayOf(0xFFDB5A86.toInt(), 0xFF4B1E58.toInt()), "☾", "late night drive synthwave songs"),
            LinearLayout.LayoutParams(dp(154), dp(188)).apply { rightMargin = dp(12) })
        albums.addView(artCard("Deep\nfocus", "CHILL • AMBIENT",
            intArrayOf(0xFF248D91.toInt(), 0xFF17334B.toInt()), "◉", "deep focus ambient instrumental music"),
            LinearLayout.LayoutParams(dp(154), dp(188)))
        val albumScroll = android.widget.HorizontalScrollView(this).apply {
            contentDescription = "Music recommendations. Swipe horizontally to browse."
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            isFocusable = true
            addView(albums)
        }
        content.addView(albumScroll)

        content.addView(text("Your listening space", 23f, Color.WHITE, true),
            margin(0, 26, 0, 14))
        val library = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.rgb(35, 32, 57), Color.rgb(28, 25, 45))
            ).apply {
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), Color.rgb(66, 58, 91))
            }
            contentDescription = "Open your music library and saved favourites"
            isClickable = true
            isFocusable = true
            minimumHeight = dp(64)
            setPadding(dp(15), dp(15), dp(15), dp(15))
            setOnClickListener { render("LIBRARY") }
        }
        library.addView(text("▣", 25f, accent, true), LinearLayout.LayoutParams(dp(44), -2))
        val libText = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        libText.addView(text("Your library", 16f, Color.WHITE, true))
        libText.addView(text("Keep your favourites close", 12f, muted, false),
            margin(0, 4, 0, 0))
        library.addView(libText, LinearLayout.LayoutParams(0, -2, 1f))
        library.addView(text("→", 24f, accent, true))
        content.addView(library, margin(0, 0, 0, 14))
    }

    private fun artCard(title: String, subtitle: String, colors: IntArray, symbol: String, searchQuery: String): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, colors).apply {
                cornerRadius = dp(20).toFloat()
            }
            contentDescription = "$title, $subtitle. Browse music."
            isClickable = true
            isFocusable = true
            minimumHeight = dp(160)
            setPadding(dp(13), dp(13), dp(12), dp(13))
            addView(text(symbol, 34f, Color.WHITE, true), LinearLayout.LayoutParams(-1, 0, 1f))
            addView(text(title, 19f, Color.WHITE, true))
            addView(text(subtitle, 9f, 0xFFE8E1F4.toInt(), true), margin(0, 5, 0, 0))
            setOnClickListener {
                pendingHomeSearchQuery = searchQuery
                searchFilter = "All"
                render("SEARCH")
            }
        }


    private inner class AnimeMascotView(context: android.content.Context) : View(context) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private var bob = 0f
        private var blink = 1f
        private val bobAnimator = ValueAnimator.ofFloat(-5f, 5f).apply {
            duration = 28800
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { bob = it.animatedValue as Float; invalidate() }
        }
        private val blinkAnimator = ValueAnimator.ofFloat(1f, 0.12f, 1f).apply {
            duration = 4160
            startDelay = 28800
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { blink = it.animatedValue as Float; invalidate() }
        }
        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            bobAnimator.start()
            blinkAnimator.start()
        }
        override fun onDetachedFromWindow() {
            bobAnimator.cancel()
            blinkAnimator.cancel()
            super.onDetachedFromWindow()
        }
        private fun fill(c: Int) { p.color = c; p.style = Paint.Style.FILL }
        private fun oval(c: Canvas, x: Float, y: Float, rx: Float, ry: Float, col: Int) {
            fill(col)
            c.drawOval(x-rx, y-ry, x+rx, y+ry, p)
        }
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val scale = minOf(width / 230f, height / 178f)
            canvas.save()
            canvas.translate(width / 2f, height / 2f + bob)
            canvas.scale(scale, scale)
            fill(0x557E57FF)
            canvas.drawCircle(0f, 0f, 76f, p)
            oval(canvas, 0f, 27f, 65f, 73f, 0xFF21152F.toInt())
            fill(0xFF171522.toInt())
            canvas.drawRoundRect(RectF(-49f, 44f, 49f, 104f), 24f, 24f, p)
            fill(0xFF8D45E8.toInt())
            canvas.drawRoundRect(RectF(-49f, 72f, -34f, 104f), 7f, 7f, p)
            canvas.drawRoundRect(RectF(34f, 72f, 49f, 104f), 7f, 7f, p)
            fill(0xFFFFD8D5.toInt())
            canvas.drawRoundRect(RectF(-13f, 33f, 13f, 57f), 8f, 8f, p)
            oval(canvas, 0f, -10f, 43f, 53f, 0xFFFFDCD8.toInt())
            p.style = Paint.Style.STROKE
            p.strokeWidth = 10f
            p.color = 0xFF9C58FF.toInt()
            canvas.drawArc(RectF(-49f, -64f, 49f, 38f), 185f, 170f, false, p)
            p.style = Paint.Style.FILL
            fill(0xFF34214E.toInt())
            canvas.drawRoundRect(RectF(-56f, -23f, -39f, 17f), 8f, 8f, p)
            canvas.drawRoundRect(RectF(39f, -23f, 56f, 17f), 8f, 8f, p)
            fill(0xFFC78AFF.toInt())
            canvas.drawCircle(-47f, -3f, 5f, p)
            canvas.drawCircle(47f, -3f, 5f, p)
            val fringe = Path().apply {
                moveTo(-43f, -20f); quadTo(-47f, -70f, -8f, -62f)
                quadTo(30f, -70f, 43f, -24f); quadTo(22f, -37f, 8f, -24f)
                quadTo(-8f, -42f, -22f, -20f); quadTo(-34f, -30f, -43f, -20f)
                close()
            }
            fill(0xFF21152F.toInt())
            canvas.drawPath(fringe, p)
            p.color = 0xFF9D55F4.toInt()
            p.strokeWidth = 3f
            p.style = Paint.Style.STROKE
            canvas.drawLine(20f, -55f, 32f, -34f, p)
            p.style = Paint.Style.FILL
            fill(0xFF38203F.toInt())
            canvas.drawOval(RectF(-27f, -13f, -12f, 12f * blink), p)
            canvas.drawOval(RectF(12f, -13f, 27f, 12f * blink), p)
            fill(Color.WHITE)
            canvas.drawCircle(-20f, -7f, 4f, p)
            canvas.drawCircle(19f, -7f, 4f, p)
            fill(0xFFFF8EAD.toInt())
            canvas.drawCircle(-34f, 15f, 5f, p)
            canvas.drawCircle(34f, 15f, 5f, p)
            p.color = 0xFF9C456B.toInt()
            p.style = Paint.Style.STROKE
            p.strokeWidth = 2f
            canvas.drawArc(RectF(-7f, 10f, 7f, 22f), 10f, 160f, false, p)
            p.style = Paint.Style.FILL
            fill(0xFFE1B7FF.toInt())
            canvas.drawCircle(0f, 48f, 4f, p)
            canvas.restore()
        }
    }

    private fun miniPlayer(): View {
        val miniContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Color.rgb(17, 17, 19), 22)
            clipToOutline = true
        }
        val glassBackground = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(Color.rgb(29, 29, 32), Color.rgb(12, 12, 14))
        ).apply {
            cornerRadius = dp(22).toFloat()
            setStroke(dp(1), Color.rgb(48, 48, 52))
        }
        val shell = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = glassBackground
            setPadding(dp(10), dp(8), dp(10), dp(8))
            elevation = dp(8).toFloat()
            setOnClickListener { openFullPlayer() }
        }

        val cover = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = roundedGradient()
            clipToOutline = true
            loadTrackArtwork(currentTrackForLibrary(), this)
            contentDescription = "Current song artwork"
            setOnClickListener { openFullPlayer() }
        }
        shell.addView(cover, LinearLayout.LayoutParams(dp(60), dp(60)).apply {
            rightMargin = dp(13)
        })
        animateTrackChange(cover)

        val details = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setOnClickListener { openFullPlayer() }
        }
        val miniTitle = text(currentTrackTitle.substringBefore(" — "), 15f, Color.WHITE, true).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        details.addView(miniTitle)
        animateTrackChange(miniTitle)
        val artist = currentTrackForLibrary().artist.ifBlank {
            currentTrackTitle.substringAfter(" — ", "Online audio")
        }
        val miniArtist = text(artist, 11f, Color.rgb(166, 166, 176), false).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        details.addView(miniArtist, margin(0, 3, 0, 0))
        animateTrackChange(miniArtist)
        shell.addView(details, LinearLayout.LayoutParams(0, -2, 1f))

        fun miniIcon(glyph: String, action: () -> Unit, primary: Boolean = false): TextView =
            TextView(this).apply {
                text = glyph
                textSize = if (primary) 22f else 20f
                gravity = Gravity.CENTER
                setTextColor(Color.rgb(246, 242, 250))
                if (primary) {
                    background = rounded(Color.rgb(42, 42, 47), 16)
                }
                setOnClickListener {
                    it.isPressed = false
                    action()
                }
            }

        playPauseButton = miniIcon(if (exoPlayer?.isPlaying == true) "Ⅱ" else "▶", {
            togglePlayback()
            playPauseButton?.text = if (exoPlayer?.isPlaying == true) "Ⅱ" else "▶"
        }, true).apply {
            contentDescription = if (exoPlayer?.isPlaying == true) "Pause" else "Play"
        }
        shell.addView(playPauseButton, LinearLayout.LayoutParams(dp(44), dp(44)).apply {
            leftMargin = dp(6)
        })
        shell.addView(miniIcon("»", { transitionSkip(true) }).apply {
            contentDescription = "Next track"
        }, LinearLayout.LayoutParams(dp(40), dp(44)).apply {
            leftMargin = dp(2)
        })

        miniContainer.addView(shell, LinearLayout.LayoutParams(-1, -2))
        miniProgressSeekBar = SeekBar(this).apply {
            max = (exoPlayer?.duration ?: 1L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt().coerceAtLeast(1)
            progress = (exoPlayer?.currentPosition ?: 0L).coerceAtMost(max.toLong()).toInt()
            setPadding(dp(10), 0, dp(10), 0)
            thumb = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
            progressTintList = android.content.res.ColorStateList.valueOf(accent)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(Color.rgb(66, 66, 72))
            splitTrack = false
            contentDescription = "Playback progress. Drag to seek within the current song."
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {}
                override fun onStartTrackingTouch(bar: SeekBar?) {}
                override fun onStopTrackingTouch(bar: SeekBar?) {
                    val player = exoPlayer ?: return
                    if (player.mediaItemCount > 0 && player.duration > 0L) {
                        player.seekTo(bar?.progress?.toLong() ?: 0L)
                    }
                }
            })
        }
        miniContainer.addView(miniProgressSeekBar, LinearLayout.LayoutParams(-1, dp(7)).apply {
            leftMargin = dp(7)
            rightMargin = dp(7)
            bottomMargin = dp(1)
        })
        miniProgressLabel = text(
            "${formatMillis((exoPlayer?.currentPosition ?: 0L).coerceAtLeast(0L))} / ${(exoPlayer?.duration ?: 0L).takeIf { it > 0L }?.let { formatMillis(it) } ?: "--:--"}",
            9f, Color.rgb(155, 155, 165), false
        ).apply {
            gravity = Gravity.END
            setPadding(0, 0, dp(10), 0)
            contentDescription = "Current playback time and track duration"
        }
        miniContainer.addView(miniProgressLabel, LinearLayout.LayoutParams(-1, dp(16)))
        uiHandler.removeCallbacks(progressUpdater)
        uiHandler.post(progressUpdater)
        return miniContainer
    }

    // Lightweight entrance motion for artwork and metadata whenever the active track changes.
    private fun animateTrackChange(view: View) {
        view.animate().cancel()
        view.alpha = 0f
        view.translationY = dp(12).toFloat()
        view.scaleX = 0.97f
        view.scaleY = 0.97f
        view.post {
            view.animate()
                .alpha(1f)
                .translationY(0f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(320L)
                .setInterpolator(AccelerateDecelerateInterpolator())
                .start()
        }
    }

    private fun renderNowPlaying() {
        val playerTop = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(4), dp(2), dp(10))
        }
        val collapsePlayer = TextView(this).apply {
            text = "⌄"
            contentDescription = "Close player and return to music"
            textSize = 28f
            gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(245, 245, 247))
            background = rounded(panel, 16)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                render(playerReturnTab.takeIf { it != "NOW_PLAYING" } ?: "HOME")
            }
        }
        playerTop.addView(collapsePlayer, LinearLayout.LayoutParams(dp(46), dp(46)))
        val playerHeading = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, 0, 0)
        }
        playerHeading.addView(text("MELODIFY", 10f, Color.rgb(157, 157, 165), true).apply {
            letterSpacing = 0.18f
        })
        playerHeading.addView(text("Now playing", 24f, Color.rgb(245, 245, 247), true), margin(0, 3, 0, 0))
        playerTop.addView(playerHeading, LinearLayout.LayoutParams(0, -2, 1f))
        val queueShortcut = TextView(this).apply {
            text = "☷"
            contentDescription = "Open Up Next queue"
            textSize = 24f
            gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(245, 245, 247))
            background = rounded(panel, 16)
            isClickable = true
            isFocusable = true
            setOnClickListener { showUpNextQueue() }
        }
        playerTop.addView(queueShortcut, LinearLayout.LayoutParams(dp(46), dp(46)))
        content.addView(playerTop, margin(0, 0, 0, 8))
        val nowHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val heading = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        heading.addView(text("LISTENING NOW", 10f, Color.rgb(157, 157, 165), true).apply { letterSpacing = 0.16f })
        heading.addView(text("Your current track", 17f, Color.rgb(245, 245, 247), true), margin(0, 4, 0, 0))
        nowHeader.addView(heading, LinearLayout.LayoutParams(0, -2, 1f))
        nowHeader.addView(text("♫", 25f, accent, true).apply {
            gravity = Gravity.CENTER
            background = rounded(panel, 16)
            setPadding(dp(12), dp(8), dp(12), dp(8))
        })
        content.addView(nowHeader, margin(0, 0, 0, 18))

        // A balanced default keeps artwork prominent without pushing controls far below the fold.
        // Immersive remains available as an explicit preference.
        val artworkHeight = when (playerLayoutPreference) {
            "Compact" -> 190
            "Immersive" -> 410
            else -> 310
        }
        val coverHeight = when (playerLayoutPreference) {
            "Compact" -> 130
            "Immersive" -> 320
            else -> 220
        }
        val artwork = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(
                    Color.argb(62, Color.red(accent), Color.green(accent), Color.blue(accent)),
                    Color.rgb(34, 32, 35),
                    Color.rgb(15, 15, 18)
                )
            ).apply {
                cornerRadius = dp(26).toFloat()
                setStroke(dp(1), Color.argb(105, Color.red(accent), Color.green(accent), Color.blue(accent)))
            }
            elevation = dp(10).toFloat()
            setPadding(dp(if (playerLayoutPreference == "Compact") 10 else 18), dp(12), dp(if (playerLayoutPreference == "Compact") 10 else 18), dp(12))
        }
        val cover = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(Color.rgb(36, 36, 42), 22)
            clipToOutline = true
            elevation = dp(10).toFloat()
            contentDescription = "Current song album artwork"
            visibility = View.VISIBLE
            loadTrackArtwork(currentTrackForLibrary(), this)
        }
        artwork.addView(cover, LinearLayout.LayoutParams(-1, dp(coverHeight)))
        animateTrackChange(cover)
        artwork.addView(text("♫", 92f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            visibility = View.GONE
        })
        // Mochy-inspired artwork gestures: swipe down to collapse, left/right to change track.
        var artworkDownX = 0f
        var artworkDownY = 0f
        artwork.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    artworkDownX = event.x
                    artworkDownY = event.y
                    true
                }
                android.view.MotionEvent.ACTION_UP -> {
                    val deltaX = event.x - artworkDownX
                    val deltaY = event.y - artworkDownY
                    val threshold = dp(64).toFloat()
                    if (kotlin.math.abs(deltaY) > kotlin.math.abs(deltaX) && deltaY > threshold) {
                        render(playerReturnTab.takeIf { it != "NOW_PLAYING" } ?: "HOME")
                    } else if (kotlin.math.abs(deltaX) > threshold && kotlin.math.abs(deltaX) > kotlin.math.abs(deltaY)) {
                        transitionSkip(deltaX < 0f)
                    }
                    view.performClick()
                    true
                }
                android.view.MotionEvent.ACTION_CANCEL -> true
                else -> true
            }
        }
        artwork.contentDescription = "Album artwork. Swipe left or right to change track, swipe down to close player."
        artwork.isFocusable = true
        artwork.isClickable = true
        artwork.setOnClickListener { /* Artwork tap intentionally leaves playback unchanged. */ }
        artwork.addView(text("MELODIFY  •  NOW PLAYING", 10f, Color.rgb(157, 157, 165), true).apply {
            letterSpacing = 0.2f
            gravity = Gravity.CENTER
        }, margin(0, 10, 0, 0))
        content.addView(artwork, LinearLayout.LayoutParams(-1, dp(artworkHeight)))

        // Music / Video switch with inline YouTube browsing in the player.
        val modeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = rounded(panel, 22)
            setPadding(dp(5), dp(5), dp(5), dp(5))
        }
        fun modeChip(label: String, selected: Boolean, action: () -> Unit): TextView =
            TextView(this).apply {
                text = label
                gravity = Gravity.CENTER
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(if (selected) Color.BLACK else Color.rgb(210, 207, 218))
                background = if (selected) rounded(accent, 18) else rounded(Color.TRANSPARENT, 18)
                isClickable = true
                isFocusable = true
                setOnClickListener { action() }
            }
        modeRow.addView(modeChip("♫  Music", !videoModeEnabled) {
            videoModeEnabled = false
            playerVideoWebView?.onPause()
            playerVideoWebView?.destroy()
            playerVideoWebView = null
            render("NOW_PLAYING")
        }, LinearLayout.LayoutParams(0, dp(42), 1f))
        modeRow.addView(modeChip("▶  Video", videoModeEnabled) {
            videoModeEnabled = true
            render("NOW_PLAYING")
        }, LinearLayout.LayoutParams(0, dp(42), 1f))
        content.addView(modeRow, margin(0, 14, 0, 10))
        if (videoModeEnabled) {
            val videoQuery = URLEncoder.encode(
                "$currentTrackTitle ${currentTrackForLibrary().artist}".trim(), "UTF-8"
            ).replace("+", "%20")
            val videoWebView = WebView(this).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.mediaPlaybackRequiresUserGesture = true
                settings.loadsImagesAutomatically = true
                settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                webChromeClient = object : WebChromeClient() {
                    @Suppress("DEPRECATION")
                    override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                        if (view == null) {
                            callback?.onCustomViewHidden()
                            return
                        }
                        if (customVideoView != null) {
                            callback?.onCustomViewHidden()
                            return
                        }
                        customVideoView = view
                        customVideoViewCallback = callback
                        previousSystemUiVisibility = window.decorView.systemUiVisibility
                        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_FULLSCREEN
                            or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
                        val fullScreenContainer = FrameLayout(this@MainActivity).apply {
                            setBackgroundColor(Color.BLACK)
                            addView(view, FrameLayout.LayoutParams(-1, -1))
                        }
                        setContentView(fullScreenContainer)
                    }

                    @Suppress("DEPRECATION")
                    override fun onHideCustomView() {
                        hideCustomVideoView()
                    }
                }
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                        val scheme = request?.url?.scheme ?: return true
                        return scheme != "https" && scheme != "http"
                    }
                }
                setBackgroundColor(Color.rgb(12, 14, 25))
                isNestedScrollingEnabled = true
                loadUrl("https://m.youtube.com/results?search_query=$videoQuery")
            }
            playerVideoWebView = videoWebView
            content.addView(videoWebView, LinearLayout.LayoutParams(-1, dp(270)))
            content.addView(text("Video results are provided by YouTube. Tap a result to play it here.", 11f, muted, false),
                margin(4, 6, 4, 8))
        } else {
            playerVideoWebView?.onPause()
            playerVideoWebView?.destroy()
            playerVideoWebView = null
        }

        val trackTitleView = text(currentTrackTitle, 21f, Color.rgb(245, 245, 247), true).apply {
            maxLines = 2
            gravity = Gravity.CENTER
        }
        content.addView(trackTitleView, margin(0, 20, 0, 5))
        animateTrackChange(trackTitleView)
        val trackArtistView = text(currentTrackForLibrary().artist.ifBlank { "Unknown artist" }, 14f, Color.rgb(157, 157, 165), false).apply {
            gravity = Gravity.CENTER
            maxLines = 1
        }
        content.addView(trackArtistView, margin(0, 0, 0, 7))
        animateTrackChange(trackArtistView)
        content.addView(text(nowPlayingLabel, 11f, Color.rgb(157, 157, 165), false).apply {
            gravity = Gravity.CENTER
            background = rounded(panel, 20)
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }, margin(0, 0, 0, 12))

        if (showVisualizer) {
            content.addView(text("LIVE AUDIO VISUALIZER", 10f, accent, true).apply {
                gravity = Gravity.CENTER
                letterSpacing = 0.14f
            }, margin(0, 0, 0, 4))
            visualizerView = MiniVisualizerView(this)
            content.addView(visualizerView, LinearLayout.LayoutParams(-1, dp(46)))
            val visualizerPermission = Button(this).apply {
                text = if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED)
                    "Live visualizer enabled" else "Enable live visualizer"
                textSize = 11f
                isAllCaps = false
                setTextColor(Color.WHITE)
                background = rounded(panel, 14)
                setOnClickListener {
                    if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                        startAudioVisualizer(exoPlayer?.audioSessionId ?: 0)
                        text = "Live visualizer enabled"
                    } else {
                        requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 4112)
                    }
                }
            }
            visualizerPermission.contentDescription = "Enable or confirm live audio visualizer permission"
            visualizerPermission.minimumHeight = dp(48)
            content.addView(visualizerPermission, margin(0, 2, 0, 12))
            if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                startAudioVisualizer(exoPlayer?.audioSessionId ?: 0)
                visualizerPermission.text = "Live visualizer enabled"
            }
        }


        val seek = SeekBar(this).apply {
            contentDescription = "Song playback position"
            max = (exoPlayer?.duration?.takeIf { it > 0L } ?: 1L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            progress = (exoPlayer?.currentPosition ?: 0L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            progressTintList = android.content.res.ColorStateList.valueOf(accent)
            thumbTintList = android.content.res.ColorStateList.valueOf(accent)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                    if (fromUser) nowPlayingProgressLabel?.text = "${formatMillis(value.toLong())} / ${(exoPlayer?.duration ?: 0L).takeIf { it > 0L }?.let { formatMillis(it) } ?: "--:--"}"
                }
                override fun onStartTrackingTouch(bar: SeekBar?) {}
                override fun onStopTrackingTouch(bar: SeekBar?) { bar?.let { exoPlayer?.seekTo(it.progress.toLong()) } }
            })
        }
        nowPlayingProgressSeekBar = seek
        content.addView(seek, margin(0, 8, 0, 0))
        nowPlayingProgressLabel = text("00:00 / --:--", 11f, muted, false).apply {
            gravity = Gravity.CENTER
            contentDescription = "Elapsed time and total track duration"
            isFocusable = true
        }
        content.addView(nowPlayingProgressLabel, margin(0, 0, 0, 14))

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(8), dp(4), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.rgb(25, 23, 20))
                cornerRadius = dp(28).toFloat()
                setStroke(dp(1), Color.rgb(91, 72, 43))
            }
        }
        fun playerControl(glyph: String, description: String, active: Boolean = false, onAction: () -> Unit): TextView =
            TextView(this).apply {
                text = glyph
                contentDescription = description
                gravity = Gravity.CENTER
                textSize = 23f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(if (active) accent else Color.rgb(226, 222, 214))
                background = if (active) rounded(Color.rgb(66, 52, 32), 18) else rounded(Color.TRANSPARENT, 18)
                isClickable = true
                isFocusable = true
                minimumWidth = dp(48)
                minimumHeight = dp(48)
                setOnClickListener { onAction() }
            }
        val shuffle = playerControl("⤨", "Shuffle", shuffleEnabled) {
            shuffleEnabled = !shuffleEnabled
            exoPlayer?.shuffleModeEnabled = shuffleEnabled
            getSharedPreferences("melodify_settings", MODE_PRIVATE).edit().putBoolean("shuffle_enabled", shuffleEnabled).apply()
            render("NOW_PLAYING")
        }
        controls.addView(playerControl("⏮", "Previous track") {
            val p = exoPlayer
            if (p != null && p.hasPreviousMediaItem()) p.seekToPreviousMediaItem()
            else Toast.makeText(this@MainActivity, "No previous track", Toast.LENGTH_SHORT).show()
        }, LinearLayout.LayoutParams(0, dp(52), 1f))
        controls.addView(shuffle, LinearLayout.LayoutParams(0, dp(52), 1f))
        val play = TextView(this).apply {
            text = if (exoPlayer?.isPlaying == true) "Ⅱ" else "▶"
            contentDescription = if (exoPlayer?.isPlaying == true) "Pause current song" else "Play current song"
            minimumWidth = dp(56)
            minimumHeight = dp(52)
            isFocusable = true
            textSize = 25f
            gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(28, 24, 18))
            background = GradientDrawable().apply {
                setColor(accent)
                cornerRadius = dp(24).toFloat()
                setStroke(dp(1), Color.rgb(245, 218, 166))
            }
            elevation = dp(5).toFloat()
            setOnClickListener { togglePlayback(); render("NOW_PLAYING") }
        }
        controls.addView(play, LinearLayout.LayoutParams(dp(66), dp(58)))
        controls.addView(playerControl("⏭", "Next track") {
            val p = exoPlayer
            if (p != null && p.hasNextMediaItem()) p.seekToNextMediaItem()
            else Toast.makeText(this@MainActivity, "No next track", Toast.LENGTH_SHORT).show()
        }, LinearLayout.LayoutParams(0, dp(52), 1f))
        val repeat = playerControl(if (repeatMode == Player.REPEAT_MODE_ONE) "↻¹" else "↻",
            when (repeatMode) {
                Player.REPEAT_MODE_ONE -> "Repeat one"
                Player.REPEAT_MODE_ALL -> "Repeat all"
                else -> "Repeat off"
            }, repeatMode != Player.REPEAT_MODE_OFF) {
            repeatMode = when (repeatMode) {
                Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                else -> Player.REPEAT_MODE_OFF
            }
            exoPlayer?.repeatMode = repeatMode
            getSharedPreferences("melodify_settings", MODE_PRIVATE).edit().putInt("repeat_mode", repeatMode).apply()
            render("NOW_PLAYING")
        }
        controls.addView(repeat, LinearLayout.LayoutParams(0, dp(52), 1f))
        content.addView(controls, margin(0, 8, 0, 16))

        val playingTrack = currentTrackForLibrary()
        content.addView(actionButton(if (isFavourite(playingTrack)) "♥  Remove from favourites" else "♡  Add to favourites").apply {
            setOnClickListener {
                val added = toggleFavourite(playingTrack)
                Toast.makeText(this@MainActivity, if (added) "Added to favourites" else "Removed from favourites", Toast.LENGTH_SHORT).show()
                render("NOW_PLAYING")
            }
        }, margin(0, 4, 0, 8))
        content.addView(actionButton("＋  Add to playlist").apply {
            setOnClickListener { showAddToPlaylistDialog(playingTrack) }
        }, margin(0, 4, 0, 8))
        if (playingTrack.artist.isNotBlank() && !playingTrack.artist.equals("Unknown artist", ignoreCase = true)) {
            content.addView(actionButton("⌕  More by ${playingTrack.artist}").apply {
                contentDescription = "Search for more songs by ${playingTrack.artist}"
                setOnClickListener {
                    pendingHomeSearchQuery = playingTrack.artist
                    searchFilter = "All"
                    render("SEARCH")
                }
            }, margin(0, 4, 0, 8))
        }
        content.addView(actionButton("☷  View Up Next  •  ${activeQueueTracks.size}").apply {
            setOnClickListener { showUpNextQueue() }
        }, margin(0, 4, 0, 8))
        content.addView(actionButton("◷  Speed  ${playbackSpeed}x").apply {
            setOnClickListener { showPlaybackSpeedOptions() }
        }, margin(0, 4, 0, 8))
        if (showLyrics) {
            val lyricsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = rounded(panel, 16); setPadding(dp(14), dp(14), dp(14), dp(14)) }
            lyricsBox.addView(text("LYRICS", 11f, accent, true))
            lyricsBox.addView(text("Loading lyrics…", 13f, muted, false).apply { tag = "lyrics_placeholder" }, margin(0, 8, 0, 0))
            content.addView(lyricsBox, margin(0, 10, 0, 0))
            if (lyricsServiceEnabled) loadLyrics(playingTrack.title, playingTrack.artist, lyricsBox)
            else lyricsBox.addView(text("Lyrics service is disabled. Enable LRCLIB in Settings → Integrations.", 13f, muted, false), margin(0, 8, 0, 0))
        }

        content.addView(actionButton("Back to music").apply { setOnClickListener { render("SEARCH") } }, margin(0, 16, 0, 20))
        uiHandler.removeCallbacks(progressUpdater)
        uiHandler.post(progressUpdater)
    }

    private fun formatMillis(ms: Long): String {
        val totalSeconds = (ms.coerceAtLeast(0L) / 1000L)
        return String.format(java.util.Locale.US, "%d:%02d", totalSeconds / 60L, totalSeconds % 60L)
    }

    private fun renderSearch() {
        if (themePreset == "Royal Touch") renderRoyalTouchSearch() else renderDefaultSearch()
    }

    private fun renderRoyalTouchSearch() {
        // Mochy-inspired Search layout: restrained dark surfaces, compact controls,
        // and real search actions while preserving Melodify's own identity.
        val primary = Color.rgb(245, 245, 247)
        val secondary = Color.rgb(157, 157, 165)
        val surface = Color.rgb(25, 25, 29)
        val line = Color.rgb(48, 48, 54)
        val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val searchLabel = text("SEARCH", 11f, secondary, true)
        content.addView(searchLabel, margin(0, 8, 0, 5))
        val searchHeading = text("Find your music", 27f, primary, true).apply {
            contentDescription = "Search music catalogue"
        }
        content.addView(searchHeading, margin(0, 0, 0, 14))
        animateTrackChange(searchHeading)

        val query = EditText(this).apply {
            hint = "Search songs, artists or albums..."
            contentDescription = "Search songs, artists or albums"
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            setHintTextColor(Color.rgb(130, 130, 138))
            setTextColor(primary)
            textSize = 15f
            setSingleLine(true)
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) {
                    val term = text.toString().trim()
                    if (term.isBlank()) error = "Enter a song or artist"
                    else {
                        results.removeAllViews()
                        searchCatalog(term, results, searchFilter)
                    }
                    true
                } else false
            }
            setPadding(dp(16), 0, dp(16), 0)
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(surface)
                setStroke(dp(1), line)
            }
        }
        val initialHomeQuery = pendingHomeSearchQuery
        pendingHomeSearchQuery = ""
        if (initialHomeQuery.isNotBlank()) query.setText(initialHomeQuery)
        query.setSelectAllOnFocus(false)
        query.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_YES
        content.addView(query, LinearLayout.LayoutParams(-1, dp(54)))

        val browseViews = mutableListOf<View>()
        lateinit var suggestionPanel: LinearLayout
        var hasActiveSearch = initialHomeQuery.isNotBlank()
        val runSearch = {
            val term = query.text.toString().trim()
            if (term.isBlank()) query.error = "Enter a song or artist"
            else {
                (getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager)
                    ?.hideSoftInputFromWindow(query.windowToken, 0)
                query.clearFocus()
                hasActiveSearch = true
                saveRecentSearch(term)
                suggestionPanel.visibility = View.GONE
                browseViews.forEach { it.visibility = View.GONE }
                results.removeAllViews()
                searchCatalog(term, results, searchFilter)
            }
        }
        val searchButton = TextView(this).apply {
            text = "Search"
            contentDescription = "Start music search"
            isClickable = true
            isFocusable = true
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Color.BLACK)
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(Color.rgb(235, 235, 239))
            }
            setOnClickListener { runSearch() }
        }
        searchButton.minHeight = dp(52)
        searchButton.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        searchButton.stateListAnimator = null
        content.addView(searchButton, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(9) })
        query.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) {
                runSearch()
                true
            } else false
        }

        val searchTabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val searchTabChips = mutableListOf<TextView>()
        listOf("All Music", "Artist", "Video", "Album", "Playlist", "Featured").forEach { tab ->
            val chip = TextView(this).apply {
                text = tab
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(if (searchFilter == tab) Color.BLACK else primary)
                setPadding(dp(13), dp(10), dp(13), dp(10))
                background = GradientDrawable().apply {
                    cornerRadius = dp(20).toFloat()
                    setColor(if (searchFilter == tab) Color.rgb(235, 235, 239) else surface)
                }
                setOnClickListener {
                    searchFilter = tab
                    searchTabChips.forEach { selected ->
                        val active = selected.text.toString() == searchFilter
                        selected.setTextColor(if (active) Color.BLACK else primary)
                        selected.background = GradientDrawable().apply {
                            cornerRadius = dp(20).toFloat()
                            setColor(if (active) Color.rgb(235, 235, 239) else surface)
                        }
                    }
                    val term = query.text.toString().trim()
                    if (term.isNotBlank()) {
                        results.removeAllViews()
                        hasActiveSearch = true
                        suggestionPanel.visibility = View.GONE
                        browseViews.forEach { it.visibility = View.GONE }
                        if (tab == "Video" || tab == "Playlist" || tab == "Featured") {
                            searchCatalog(term, results, tab)
                        } else searchCatalog(term, results, when (tab) {
                            "Artist" -> "Artists"
                            "Album" -> "Albums"
                            else -> "All"
                        })
                    }
                }
            }
            searchTabChips.add(chip)
            searchTabs.addView(chip, LinearLayout.LayoutParams(-2, dp(42)).apply { rightMargin = dp(5) })
        }
        val searchTabsContainer = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(searchTabs)
        }
        content.addView(searchTabsContainer, margin(0, 10, 0, 8))
        suggestionPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(15).toFloat()
                setColor(Color.rgb(20, 20, 24))
                setStroke(dp(1), line)
            }
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        var suggestionGeneration = 0
        var suggestionDebounce: Runnable? = null
        fun requestLiveSuggestions(raw: String) {
            val term = raw.trim()
            suggestionGeneration += 1
            val generation = suggestionGeneration
            suggestionDebounce?.let { uiHandler.removeCallbacks(it) }
            if (term.isBlank() || !jioSaavnEnabled) return
            val task = Runnable {
                Thread {
                    val matches = runCatching {
                        val encoded = URLEncoder.encode(term, "UTF-8").replace("+", "%20")
                        val endpoint = "https://www.jiosaavn.com/api.php?__call=search.getResults&_format=json&_marker=0&api_version=4&ctx=android&p=1&n=8&q=$encoded"
                        val connection = URL(endpoint).openConnection() as HttpURLConnection
                        try {
                            connection.connectTimeout = 7000
                            connection.readTimeout = 9000
                            connection.setRequestProperty("Accept", "application/json")
                            connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 16) AppleWebKit/537.36 Chrome/134.0.0.0 Mobile Safari/537.36")
                            val response = connection.inputStream.bufferedReader().use { it.readText() }
                            val array = JSONObject(response).optJSONArray("results") ?: JSONArray()
                            (0 until array.length()).mapNotNull { index ->
                                val item = array.optJSONObject(index) ?: return@mapNotNull null
                                val title = htmlUnescape(item.optString("title", "")).takeIf { it.isNotBlank() && it != "null" }
                                    ?: return@mapNotNull null
                                val more = item.optJSONObject("more_info")
                                val artist = htmlUnescape(more?.optString("singers", "")?.takeIf { it.isNotBlank() && it != "null" }
                                    ?: item.optString("subtitle", "Artist unavailable"))
                                val images = item.optJSONArray("image")
                                val artwork = images?.optJSONObject(images.length() - 1)?.optString("url")
                                    ?.takeIf { it.startsWith("http") }
                                Triple(title, artist, artwork)
                            }.distinctBy { it.first.lowercase(java.util.Locale.ROOT) + "|" + it.second.lowercase(java.util.Locale.ROOT) }.take(6)
                        } finally { connection.disconnect() }
                    }.getOrDefault(emptyList())
                    runOnUiThread {
                        if (isFinishing || isDestroyed || generation != suggestionGeneration ||
                            query.text.toString().trim() != term || !suggestionPanel.isAttachedToWindow) return@runOnUiThread
                        if (matches.isNotEmpty()) {
                            suggestionPanel.removeAllViews()
                            suggestionPanel.removeAllViews()
                            suggestionPanel.addView(text("SUGGESTIONS", 17f, primary, true), margin(0, 0, 0, 10))
                            matches.forEach { (title, artist, artwork) ->
                                suggestionPanel.addView(catalogEntityRow(title, artist, artwork, "♫") {
                                    query.setText(title)
                                    query.setSelection(query.text.length)
                                    runSearch()
                                }, margin(0, 0, 0, 5))
                            }
                        }
                    }
                }.start()
            }
            suggestionDebounce = task
            uiHandler.postDelayed(task, 320)
        }
        fun refreshSuggestions(raw: String) {
            suggestionPanel.removeAllViews()
            val term = raw.trim()
            if (term.isBlank()) {
                searchLabel.visibility = View.VISIBLE
                searchHeading.visibility = View.VISIBLE
                searchButton.visibility = View.VISIBLE
                searchTabsContainer.visibility = View.VISIBLE
                browseViews.forEach { it.visibility = View.VISIBLE }
                suggestionPanel.visibility = View.VISIBLE
                suggestionPanel.addView(text("TRY SEARCHING", 10f, secondary, true), margin(0, 0, 0, 8))
                val historyPrefs = getSharedPreferences("melodify_search_history", MODE_PRIVATE)
                val history = runCatching { JSONArray(historyPrefs.getString("recent_queries", "[]") ?: "[]") }.getOrDefault(JSONArray())
                for (index in 0 until history.length()) {
                    val recentTerm = history.optString(index).takeIf { it.isNotBlank() } ?: continue
                    suggestionPanel.addView(catalogEntityRow(recentTerm, "RECENT SEARCH", null, "◷") {
                        query.setText(recentTerm)
                        query.setSelection(query.text.length)
                        runSearch()
                    }, margin(0, 0, 0, 5))
                }
                return
            }

            // Match Mochy's dedicated type-ahead screen: keep only the search field
            // and real catalogue suggestions visible while the user is typing.
            searchLabel.visibility = View.GONE
            searchHeading.visibility = View.GONE
            searchButton.visibility = View.GONE
            searchTabsContainer.visibility = View.GONE
            browseViews.forEach { it.visibility = View.GONE }
            suggestionPanel.visibility = View.VISIBLE
            suggestionPanel.background = null
            suggestionPanel.setPadding(0, dp(12), 0, 0)
            suggestionPanel.addView(text("SUGGESTIONS", 17f, primary, true), margin(0, 0, 0, 10))
            suggestionPanel.addView(text("Songs matching \"$term\"", 11f, secondary, false), margin(0, 0, 0, 8))
            requestLiveSuggestions(term)
        }
        refreshSuggestions(query.text.toString())
        query.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) {
                val typed = text?.toString().orEmpty()
                refreshSuggestions(typed)
                if (typed.isBlank() && hasActiveSearch) {
                    hasActiveSearch = false
                    results.removeAllViews()
                    suggestionPanel.visibility = View.VISIBLE
                    browseViews.forEach { it.visibility = View.VISIBLE }
                }
            }
            override fun afterTextChanged(editable: android.text.Editable?) {}
        })
        content.addView(suggestionPanel, margin(0, 10, 0, 0))
        results.contentDescription = "Music search results"
        results.isFocusable = true
        results.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        content.addView(results, margin(0, 8, 0, 0))

        val moodHeading = text("BROWSE BY MOOD", 10f, secondary, true)
        content.addView(moodHeading, margin(0, 23, 0, 10))
        browseViews.add(moodHeading)
        val moodItems = listOf(
            Triple("Chill", "🌙", intArrayOf(Color.rgb(53, 70, 126), Color.rgb(35, 43, 82))),
            Triple("Commute", "🚗", intArrayOf(Color.rgb(34, 105, 117), Color.rgb(24, 66, 82))),
            Triple("Energize", "⚡", intArrayOf(Color.rgb(153, 83, 48), Color.rgb(92, 48, 45))),
            Triple("Feel Good", "☀️", intArrayOf(Color.rgb(151, 108, 40), Color.rgb(91, 67, 38))),
            Triple("Focus", "🎧", intArrayOf(Color.rgb(76, 79, 119), Color.rgb(43, 47, 78))),
            Triple("Gaming", "🎮", intArrayOf(Color.rgb(91, 57, 129), Color.rgb(54, 39, 88))),
            Triple("Party", "🎉", intArrayOf(Color.rgb(142, 54, 104), Color.rgb(85, 38, 79))),
            Triple("Romance", "❤️", intArrayOf(Color.rgb(151, 65, 82), Color.rgb(91, 39, 60))),
            Triple("Sad", "🌧️", intArrayOf(Color.rgb(62, 89, 119), Color.rgb(38, 54, 78))),
            Triple("Sleep", "💤", intArrayOf(Color.rgb(57, 65, 107), Color.rgb(34, 39, 73))),
            Triple("Workout", "💪", intArrayOf(Color.rgb(137, 75, 43), Color.rgb(83, 48, 37)))
        )
        moodItems.chunked(2).forEach { pair ->
            val moodRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            pair.forEach { (mood, emoji, colors) ->
                val card = TextView(this).apply {
                    text = "$emoji\n$mood"
                    contentDescription = "Search $mood music"
                    isFocusable = true
                    isClickable = true
                    textSize = 14f
                    gravity = Gravity.CENTER
                    setTextColor(Color.WHITE)
                    typeface = Typeface.DEFAULT_BOLD
                    background = GradientDrawable(GradientDrawable.Orientation.TL_BR, colors).apply {
                        cornerRadius = dp(16).toFloat()
                    }
                    setOnClickListener {
                        query.setText("$mood music")
                        runSearch()
                    }
                }
                moodRow.addView(card, LinearLayout.LayoutParams(0, dp(82), 1f).apply {
                    if (moodRow.childCount == 1) marginEnd = dp(9)
                })
            }
            if (pair.size == 1) moodRow.addView(View(this), LinearLayout.LayoutParams(0, dp(82), 1f))
            content.addView(moodRow, margin(0, 0, 0, 9))
            browseViews.add(moodRow)
        }

        val languagesHeading = text("LANGUAGES", 10f, secondary, true)
        content.addView(languagesHeading, margin(0, 22, 0, 10))
        browseViews.add(languagesHeading)
        val languages = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("Bollywood", "Haryanvi", "Punjabi", "Bhojpuri", "English").forEach { language ->
            val chip = TextView(this).apply {
                text = language
                contentDescription = "Browse $language music"
                isFocusable = true
                isClickable = true
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(primary)
                setPadding(dp(13), dp(9), dp(13), dp(9))
                background = GradientDrawable().apply {
                    cornerRadius = dp(20).toFloat()
                    setColor(Color.rgb(34, 34, 39))
                }
                setOnClickListener {
                    query.setText("$language songs")
                    runSearch()
                }
            }
            chip.minHeight = dp(48)
            chip.stateDescription = "Tap to browse $language songs"
            languages.addView(chip, LinearLayout.LayoutParams(-2, dp(48)).apply { rightMargin = dp(7) })
        }
        val languagesScroller = android.widget.HorizontalScrollView(this).apply {
            contentDescription = "Browse music by language"
            isFocusable = true
            isHorizontalScrollBarEnabled = false
            addView(languages)
        }
        content.addView(languagesScroller)
        browseViews.add(languagesScroller)

        if (initialHomeQuery.isNotBlank()) {
            suggestionPanel.visibility = View.GONE
            browseViews.forEach { it.visibility = View.GONE }
            runSearch()
        }
    }

    private fun renderDefaultSearch() {
        // Keep one consistent, redesigned search experience across theme presets.
        renderRoyalTouchSearch()
    }

    private fun renderSpecialSearch(filter: String, term: String, results: LinearLayout) {
        results.removeAllViews()
        val needle = term.trim().lowercase(java.util.Locale.ROOT)
        when (filter) {
            "Playlist" -> {
                val matches = getPlaylistNames().filter { name ->
                    name.lowercase(java.util.Locale.ROOT).contains(needle)
                }
                results.addView(text("YOUR PLAYLISTS", 11f, accent, true), margin(0, 0, 0, 9))
                if (matches.isEmpty()) {
                    results.addView(infoPanel("No matching playlists", "Create a playlist from Now Playing, then search for it here."))
                    return
                }
                matches.forEach { name ->
                    val count = collectionTracks(playlistStorageKey(name)).size
                    results.addView(catalogEntityRow(name, "PLAYLIST  •  $count songs", null, "♫") {
                        showLibraryPlaylistDetail(name)
                    }, margin(0, 0, 0, 8))
                }
            }
            "Featured" -> {
                val featured = (collectionTracks("favourites") + collectionTracks("recent"))
                    .distinctBy { it.streamUrl }
                    .filter { track ->
                        track.title.contains(term, true) || track.artist.contains(term, true)
                    }
                results.addView(text("FEATURED FOR YOU", 11f, accent, true), margin(0, 0, 0, 9))
                if (featured.isEmpty()) {
                    results.addView(infoPanel("Nothing featured yet", "Play or favourite a few songs and matching picks will appear here."))
                    return
                }
                featured.forEach { track ->
                    queueTracks.add(track)
                    results.addView(trackResultRow(track.title, track.artist, "", track.source, "", track.artworkUrl) {
                        playQueuedTrack(track)
                    }, margin(0, 0, 0, 8))
                }
            }
            else -> {
                val videoQuery = term.trim().ifBlank { "music videos" }
                results.addView(text("VIDEO DISCOVERY", 11f, accent, true), margin(0, 0, 0, 9))
                results.addView(infoPanel("Find music videos", "Search videos on YouTube. Video results open in the YouTube app if installed, otherwise in your browser. Video playback inside Melodify is not connected yet."), margin(0, 0, 0, 10))
                results.addView(actionButton("▶  Search YouTube videos").apply {
                    isAllCaps = false
                    setOnClickListener {
                        val encodedQuery = URLEncoder.encode(videoQuery, "UTF-8").replace("+", "%20")
                        try {
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=$encodedQuery")))
                        } catch (_: Exception) {
                            Toast.makeText(this@MainActivity, "No app available to open video search.", Toast.LENGTH_SHORT).show()
                        }
                    }
                }, margin(0, 0, 0, 8))
            }
        }
    }

    private fun saveRecentSearch(term: String) {
        val normalized = term.trim().take(80)
        if (normalized.isBlank()) return
        val prefs = getSharedPreferences("melodify_search_history", MODE_PRIVATE)
        val current = runCatching { JSONArray(prefs.getString("recent_queries", "[]") ?: "[]") }.getOrDefault(JSONArray())
        val updated = JSONArray()
        updated.put(normalized)
        for (index in 0 until current.length()) {
            val value = current.optString(index)
            if (value.isNotBlank() && !value.equals(normalized, ignoreCase = true) && updated.length() < 12) updated.put(value)
        }
        prefs.edit().putString("recent_queries", updated.toString()).apply()
    }

    // Mochy's 8.5.1 offline-search behavior: locally scanned songs remain searchable
    // and playable even when the online catalogues are disabled or unavailable.
    private fun appendOfflineSearchResults(term: String, results: LinearLayout, filter: String): Int {
        if (filter != "All" && filter != "Songs") return 0
        val needle = term.trim().lowercase(java.util.Locale.ROOT)
        if (needle.isBlank()) return 0
        val matches = collectionTracks("offline").filter { track ->
            track.title.contains(needle, ignoreCase = true) || track.artist.contains(needle, ignoreCase = true)
        }.distinctBy { it.streamUrl }
        if (matches.isEmpty()) return 0
        results.addView(text("ON THIS DEVICE  •  " + matches.size, 10f, accent, true), margin(0, 0, 0, 9))
        matches.forEach { track ->
            results.addView(trackResultRow(track.title, track.artist, "Offline", track.source, "", track.artworkUrl) {
                // Searching must not alter the current playback queue. Build the
                // offline queue only after the user explicitly chooses a result.
                queueTracks.clear()
                queueTracks.addAll(matches)
                playQueuedTrack(track)
            }, margin(0, 0, 0, 8))
        }
        return matches.size
    }

    private fun searchCatalog(term: String, results: LinearLayout, filter: String = "All") {
        val requestId = ++catalogSearchRequestId
        queueTracks.clear()
        results.removeAllViews()
        results.addView(text("Searching enabled music sources...", 14f, muted, false))
        if (filter == "Playlist" || filter == "Featured" || filter == "Video") {
            renderSpecialSearch(filter, term, results)
            return
        }
        val normalizedFilter = when (filter) {
            "Artist" -> "Artists"
            "Album" -> "Albums"
            "Music", "All Music" -> "All"
            else -> filter
        }
        if (!jioSaavnEnabled) {
            results.removeAllViews()
            val offlineCount = appendOfflineSearchResults(term, results, normalizedFilter)
            if (audiusEnabled && requestId == catalogSearchRequestId && results.isAttachedToWindow) {
                searchAudiusCatalog(term, results, normalizedFilter, requestId)
            } else if (offlineCount == 0) {
                results.addView(infoPanel("No music source enabled", "Scan music into your Offline library or enable an online catalogue."))
            }
            return
        }
        Thread {
            try {
                val encoded = URLEncoder.encode(term, "UTF-8").replace("+", "%20")
                val endpoint = "https://www.jiosaavn.com/api.php?__call=search.getResults&_format=json&_marker=0&api_version=4&ctx=android&p=1&n=25&q=$encoded"
                val connection = URL(endpoint).openConnection() as HttpURLConnection
                connection.requestMethod = "GET"
                connection.connectTimeout = 15000
                connection.readTimeout = 20000
                connection.setRequestProperty("Accept", "application/json")
                connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 16) AppleWebKit/537.36 Chrome/134.0.0.0 Mobile Safari/537.36")
                connection.setRequestProperty("Cookie", "explicit_content=1")
                val response = connection.inputStream.bufferedReader().use { it.readText() }
                connection.disconnect()
                val array = JSONObject(response).optJSONArray("results")
                // Parse and resolve stream renditions on this worker thread. CDN probes must
                // never run inside runOnUiThread, where a slow response could freeze the UI.
                val parsedTracks = mutableListOf<Triple<Track, String, Int>>()
                if (array != null) for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    val more = item.optJSONObject("more_info") ?: continue
                    val encrypted = more.optString("encrypted_media_url", "")
                    if (encrypted.isBlank() || encrypted == "null") continue
                    val title = htmlUnescape(item.optString("title", "Unknown track"))
                    val artistMap = more.optJSONObject("artistMap")
                    val primary = artistMap?.optJSONArray("primary_artists")
                    val primaryNames = if (primary != null) {
                        (0 until primary.length()).mapNotNull { index ->
                            primary.optJSONObject(index)?.optString("name")?.takeIf { it.isNotBlank() && it != "null" }
                        }.distinct()
                    } else emptyList()
                    val artistFallback = more.optString("singers", "")
                        .takeIf { it.isNotBlank() && it != "null" }
                        ?: item.optString("subtitle", "").takeIf { it.isNotBlank() && it != "null" }
                        ?: "Artist unavailable"
                    val artist = htmlUnescape(primaryNames.takeIf { it.isNotEmpty() }?.joinToString(", ") ?: artistFallback)
                    // Saavn responses can expose album as either a plain string or an
                    // object; normalize both shapes before showing it in search rows.
                    fun readAlbum(value: Any?): String = when (value) {
                        is String -> value.takeIf { it.isNotBlank() && it != "null" } ?: ""
                        is JSONObject -> value.optString("name", value.optString("title", ""))
                            .takeIf { it.isNotBlank() && it != "null" } ?: ""
                        else -> ""
                    }
                    val albumRaw = readAlbum(more.opt("album")).ifBlank { readAlbum(item.opt("album")) }
                    val album = htmlUnescape(albumRaw)
                    val duration = more.optString("duration", "0").toIntOrNull() ?: 0
                    val decryptedUrl = decryptSaavnUrl(encrypted) ?: continue
                    val has320 = more.optString("320kbps").equals("true", ignoreCase = true)
                    // Do not probe a separate CDN URL for every search result.
                    // That added one network round-trip per track before results appeared.
                    // Keep the provider's resolved URL; playback starts directly and avoids
                    // serial quality probes delaying the entire search response.
                    val streamUrl = decryptedUrl
                    val artworkUrl = extractSaavnArtworkUrl(item, more)
                    parsedTracks.add(Triple(Track(title, artist, streamUrl, "JioSaavn", artworkUrl), album, duration))
                }
                runOnUiThread {
                    if (requestId != catalogSearchRequestId || !results.isAttachedToWindow) return@runOnUiThread
                    results.removeAllViews()
                    var added = appendOfflineSearchResults(term, results, normalizedFilter)
                    val seenArtists = mutableSetOf<String>()
                    val seenAlbums = mutableSetOf<String>()
                    if (normalizedFilter == "Artists") {
                        val artistEntries = parsedTracks.distinctBy { it.first.artist.trim().lowercase() }
                            .filter { it.first.artist.isNotBlank() }
                        results.addView(text("TOP RESULTS", 11f, accent, true), margin(0, 0, 0, 9))
                        artistEntries.firstOrNull()?.let { (track, _, _) ->
                            results.addView(catalogEntityRow(track.artist, "ARTIST  •  Explore songs and releases",
                                track.artworkUrl, "♫") {
                                openDetailPage("ARTIST", track.artist)
                            }, margin(0, 0, 0, 10))
                            added++
                        }
                        results.addView(text("ARTISTS", 11f, accent, true), margin(0, 0, 0, 8))
                        artistEntries.drop(1).forEach { (track, _, _) ->
                            results.addView(catalogEntityRow(track.artist, "Artist • Open artist page",
                                track.artworkUrl, "♫") {
                                openDetailPage("ARTIST", track.artist)
                            }, margin(0, 0, 0, 8))
                            added++
                        }
                    } else if (normalizedFilter == "Albums") {
                        val albumEntries = parsedTracks.filter { it.second.isNotBlank() }
                            .distinctBy { it.second.trim().lowercase() }
                        results.addView(text("TOP RESULTS", 11f, accent, true), margin(0, 0, 0, 9))
                        albumEntries.firstOrNull()?.let { (track, album, _) ->
                            results.addView(catalogEntityRow(album, "ALBUM  •  " + track.artist,
                                track.artworkUrl, "▣") {
                                openDetailPage("ALBUM", album, track.artist)
                            }, margin(0, 0, 0, 10))
                            added++
                        }
                        results.addView(text("ALBUMS", 11f, accent, true), margin(0, 0, 0, 8))
                        albumEntries.drop(1).forEach { (track, album, _) ->
                            results.addView(catalogEntityRow(album, "Album • " + track.artist + " • Open album",
                                track.artworkUrl, "▣") {
                                openDetailPage("ALBUM", album, track.artist)
                            }, margin(0, 0, 0, 8))
                            added++
                        }
                    } else if (normalizedFilter == "ArtistDetail") {
                        val artistTracks = parsedTracks.filter { (track, _, _) ->
                            track.artist.contains(term, ignoreCase = true)
                        }.ifEmpty { parsedTracks }
                        results.addView(text("ALBUMS & RELEASES", 11f, accent, true), margin(0, 0, 0, 9))
                        artistTracks.map { it.second to it.first.artist }
                            .filter { it.first.isNotBlank() }
                            .distinctBy { it.first.trim().lowercase() }
                            .forEach { (album, albumArtist) ->
                                results.addView(infoPanel("▣  $album", "Album • $albumArtist • Tap to explore").apply {
                                    setOnClickListener { openDetailPage("ALBUM", album, albumArtist) }
                                }, margin(0, 0, 0, 8))
                                added++
                            }
                        results.addView(text("SONGS", 11f, accent, true), margin(0, 14, 0, 8))
                        artistTracks.distinctBy { it.first.title.lowercase() + "|" + it.first.artist.lowercase() }
                            .forEach { (track, album, duration) ->
                                queueTracks.add(track)
                                results.addView(trackResultRow(track.title, track.artist, formatDuration(duration),
                                    "JioSaavn", album, track.artworkUrl) { playQueuedTrack(track) },
                                    margin(0, 0, 0, 8))
                                added++
                            }
                    } else if (normalizedFilter == "AlbumDetail") {
                        val albumTracks = parsedTracks.filter { (_, album, _) ->
                            album.equals(term, ignoreCase = true) ||
                                album.contains(term, ignoreCase = true) ||
                                term.contains(album, ignoreCase = true)
                        }.ifEmpty { parsedTracks }
                        results.addView(text("ALBUM TRACKS", 11f, accent, true), margin(0, 0, 0, 9))
                        albumTracks.distinctBy { it.first.title.lowercase() + "|" + it.first.artist.lowercase() }
                            .forEach { (track, album, duration) ->
                                queueTracks.add(track)
                                results.addView(trackResultRow(track.title, track.artist, formatDuration(duration),
                                    "JioSaavn", album, track.artworkUrl) { playQueuedTrack(track) },
                                    margin(0, 0, 0, 8))
                                added++
                            }
                    } else {
                        // Rank song titles ahead of artist/album matches. A query that
                        // exactly matches an artist must not incorrectly promote an unrelated
                        // track as the exact song result.
                        fun normalizeMatch(value: String): String =
                            value.lowercase(java.util.Locale.ROOT)
                                .replace(Regex("[^\\p{L}\\p{N}]"), "")
                        val normalizedTerm = normalizeMatch(term)
                        val ordered = parsedTracks.sortedBy { (track, album, _) ->
                            val titleKey = normalizeMatch(track.title)
                            val artistKey = normalizeMatch(track.artist)
                            val albumKey = normalizeMatch(album)
                            when {
                                titleKey == normalizedTerm -> 0
                                titleKey.startsWith(normalizedTerm) -> 1
                                titleKey.contains(normalizedTerm) -> 2
                                artistKey == normalizedTerm -> 3
                                artistKey.startsWith(normalizedTerm) -> 4
                                artistKey.contains(normalizedTerm) -> 5
                                albumKey == normalizedTerm -> 6
                                albumKey.startsWith(normalizedTerm) -> 7
                                albumKey.contains(normalizedTerm) -> 8
                                else -> 9
                            }
                        }
                        // Ignore punctuation and spacing differences when identifying
                        // exact song-title matches (e.g. "Don't" vs "Dont").
                        val exact = ordered.filter { (track, _, _) ->
                            normalizeMatch(track.title) == normalizedTerm
                        }
                        val first = ordered.firstOrNull()
                        if (first != null) {
                            val (track, album, duration) = first
                            results.addView(text("TOP RESULTS", 11f, accent, true), margin(0, 0, 0, 8))
                            queueTracks.add(track)
                            results.addView(trackResultRow(track.title, track.artist, formatDuration(duration),
                                "JioSaavn", album, track.artworkUrl) { playQueuedTrack(track) }, margin(0, 0, 0, 12))
                            added++
                        }
                        val exactRows = exact.distinctBy { it.first.title.lowercase() + "|" + it.first.artist.lowercase() }
                            .filterNot { it.first == first?.first }
                        if (exactRows.isNotEmpty()) {
                            results.addView(text("EXACT MATCHES", 11f, accent, true), margin(0, 0, 0, 8))
                            exactRows.forEach { (track, album, duration) ->
                                queueTracks.add(track)
                                results.addView(trackResultRow(track.title, track.artist, formatDuration(duration),
                                    "JioSaavn", album, track.artworkUrl) { playQueuedTrack(track) }, margin(0, 0, 0, 8))
                                added++
                            }
                        }
                        val songs = ordered.filterNot { row ->
                            row.first == first?.first || exactRows.any { it.first == row.first } ||
                                exact.any { it.first == row.first }
                        }
                        if (songs.isNotEmpty()) {
                            results.addView(text("SONGS", 11f, accent, true), margin(0, 12, 0, 8))
                            songs.forEach { (track, album, duration) ->
                                queueTracks.add(track)
                                results.addView(trackResultRow(track.title, track.artist, formatDuration(duration),
                                    "JioSaavn", album, track.artworkUrl) { playQueuedTrack(track) }, margin(0, 0, 0, 8))
                                added++
                            }
                        }
                    }
                    if (added == 0) results.addView(infoPanel("No JioSaavn matches",
                        "Trying the English and independent music catalogue below. Tap to retry this search.").apply {
                        isClickable = true
                        isFocusable = true
                        setOnClickListener { searchCatalog(term, results, filter) }
                    }, margin(0, 0, 0, 10))
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (requestId != catalogSearchRequestId || !results.isAttachedToWindow) return@runOnUiThread
                    results.removeAllViews()
                    appendOfflineSearchResults(term, results, normalizedFilter)
                    results.addView(infoPanel("JioSaavn temporarily unavailable", "Showing saved phone music and checking the additional catalogue..."))
                }
            }
            if (audiusEnabled && requestId == catalogSearchRequestId) searchAudiusCatalog(term, results, filter, requestId)
        }.start()
    }

    private fun searchAudiusCatalog(term: String, results: LinearLayout, filter: String = "All", requestId: Int = catalogSearchRequestId) {
        // Keep each provider callback tied to the search that created it. A slow
        // Audius response must never append tracks to a newer query or detached page.
        if (requestId != catalogSearchRequestId || !results.isAttachedToWindow) return
        Thread {
            try {
                val encoded = URLEncoder.encode(term, "UTF-8").replace("+", "%20")
                val endpoint = "https://api.audius.co/v1/tracks/search?query=$encoded&limit=20&app_name=Melodify"
                val connection = URL(endpoint).openConnection() as HttpURLConnection
                connection.requestMethod = "GET"
                connection.connectTimeout = 12000
                connection.readTimeout = 15000
                connection.setRequestProperty("Accept", "application/json")
                connection.setRequestProperty("User-Agent", "Melodify Android Music Player")
                val responseCode = connection.responseCode
                if (responseCode !in 200..299) {
                    connection.disconnect()
                    throw IllegalStateException("Audius HTTP $responseCode")
                }
                val response = connection.inputStream.bufferedReader().use { it.readText() }
                connection.disconnect()
                val array = JSONObject(response).optJSONArray("data")
                val parsedTracks = mutableListOf<Pair<Track, Int>>()
                if (array != null) for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    val id = item.optString("id", "")
                    val streamable = item.optBoolean("isStreamable",
                        item.optBoolean("is_streamable", true))
                    if (id.isBlank() || !streamable) continue
                    val title = item.optString("title", "Unknown track")
                    val artist = item.optJSONObject("user")?.optString("name", "Independent artist")
                        ?.takeIf { it.isNotBlank() } ?: "Independent artist"
                    val duration = item.optInt("duration", 0)
                    val artwork = item.optJSONObject("artwork")
                    val artworkUrl = artwork?.optString("480x480")?.takeIf { it.startsWith("http") }
                        ?: artwork?.optString("150x150")?.takeIf { it.startsWith("http") }
                    val track = Track(title, artist,
                        "https://api.audius.co/v1/tracks/$id/stream?app_name=Melodify",
                        "Audius", artworkUrl)
                    if (filter == "All" || filter == "Songs") parsedTracks.add(track to duration)
                }
                runOnUiThread {
                    if (!isFinishing && !isDestroyed && requestId == catalogSearchRequestId && results.isAttachedToWindow) {
                        if (parsedTracks.isNotEmpty()) {
                            results.addView(text("AUDIUS • ENGLISH & INDEPENDENT ARTISTS", 10f, accent, true),
                                margin(0, 12, 0, 9))
                            for ((track, duration) in parsedTracks) {
                                queueTracks.add(track)
                                results.addView(trackResultRow(track.title, track.artist,
                                    formatDuration(duration), "Audius", "", track.artworkUrl) {
                                    playQueuedTrack(track)
                                }, margin(0, 0, 0, 9))
                            }
                        } else if (queueTracks.isEmpty()) {
                            results.addView(infoPanel("No playable tracks found",
                                "Try another spelling or artist name."))
                        } else {
                            results.addView(text("Audius: no matching tracks", 11f, muted, false),
                                margin(0, 8, 0, 4))
                        }
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed && requestId == catalogSearchRequestId && results.isAttachedToWindow) {
                        val detail = e.message?.take(90) ?: "Network or catalogue error"
                        results.addView(text("Audius unavailable • $detail", 11f, muted, false),
                            margin(0, 8, 0, 4))
                        if (queueTracks.isEmpty()) {
                            results.addView(infoPanel("Music sources unavailable",
                                "Check your internet and tap here to retry.").apply {
                                isClickable = true
                                isFocusable = true
                                setOnClickListener { searchCatalog(term, results, filter) }
                            })
                        }
                    }
                }
            }
        }.start()
    }

    private fun currentTrackStreamUrlForAction(source: String, title: String, artist: String, artworkUrl: String?): String {
        fun matches(track: Track): Boolean =
            track.title.equals(title, ignoreCase = true) &&
                track.artist.equals(artist, ignoreCase = true) &&
                track.source.equals(source, ignoreCase = true)
        queueTracks.firstOrNull(::matches)?.let { return it.streamUrl }
        activeQueueTracks.firstOrNull(::matches)?.let { return it.streamUrl }
        val libraryKeys = mutableListOf("favourites", "recent", "offline")
        getPlaylistNames().forEach { libraryKeys.add(playlistStorageKey(it)) }
        for (key in libraryKeys) {
            collectionTracks(key).firstOrNull(::matches)?.let { return it.streamUrl }
        }
        return if (currentTrackTitle.equals("$title — $artist", ignoreCase = true)) currentStreamUrl.orEmpty() else ""
    }

    private fun trackResultRow(title: String, artist: String, duration: String, source: String, album: String, artworkUrl: String? = null, onPlay: () -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(panel, 14)
            setPadding(dp(14), dp(12), dp(12), dp(12))
            minimumHeight = dp(80)
            isClickable = true
            isFocusable = true
            setOnClickListener { onPlay() }
        }
        val cover = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = roundedGradient()
            loadTrackArtwork(Track(title, artist,
                currentTrackStreamUrlForAction(source, title, artist, artworkUrl), source, artworkUrl), this)
        }
        cover.contentDescription = "Album artwork for $title by $artist"
        cover.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        row.contentDescription = buildString {
            append("$title by $artist, $duration, from $source")
            if (album.isNotBlank()) append(", album $album")
            append(". Activate to play.")
        }
        row.isFocusable = true
        row.isClickable = true
        row.minimumHeight = dp(80)
        row.setOnLongClickListener {
            val track = Track(title, artist, currentTrackStreamUrlForAction(source, title, artist, artworkUrl), source, artworkUrl)
            val actions = arrayOf("Play now", "Play next", "Add to favourites", "Add to playlist")
            android.app.AlertDialog.Builder(this)
                .setTitle(title)
                .setItems(actions) { _, which ->
                    when (which) {
                        0 -> onPlay()
                        1 -> {
                            val player = exoPlayer
                            if (track.streamUrl.isBlank()) {
                                Toast.makeText(this, "Stream unavailable for this track. Tap it to play first.", Toast.LENGTH_LONG).show()
                            } else if (player != null && player.mediaItemCount > 0) {
                                val insertAt = (player.currentMediaItemIndex + 1).coerceIn(0, player.mediaItemCount)
                                player.addMediaItem(insertAt, MediaItem.Builder().setUri(track.streamUrl).setMediaId("queued-${System.currentTimeMillis()}").build())
                                while (activeQueueTracks.size < player.mediaItemCount - 1) {
                                    if (activeQueueTracks.isEmpty()) activeQueueTracks.add(currentTrackForLibrary()) else break
                                }
                                activeQueueTracks.add(insertAt.coerceIn(0, activeQueueTracks.size), track)
                                Toast.makeText(this, "Added to play next", Toast.LENGTH_SHORT).show()
                            } else {
                                if (queueTracks.none { it.streamUrl == track.streamUrl }) queueTracks.add(track)
                                Toast.makeText(this, "Added to queue. Play a track to start.", Toast.LENGTH_SHORT).show()
                            }
                        }
                        2 -> {
                            val added = toggleFavourite(track)
                            Toast.makeText(this, if (added) "Added to favourites" else "Removed from favourites", Toast.LENGTH_SHORT).show()
                        }
                        3 -> showAddToPlaylistDialog(track)
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
            true
        }
        row.addView(cover, LinearLayout.LayoutParams(dp(54), dp(54)).apply { rightMargin = dp(12) })
        val details = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        details.addView(text(title, 15f, Color.WHITE, true).apply {
            contentDescription = "Track title: $title"
            maxLines = 2
        })
        details.addView(text("$artist • $duration • $source", 11f, muted, false).apply {
            contentDescription = "View artist $artist"
            isClickable = true
            isFocusable = true
            minHeight = dp(36)
            setOnClickListener { openDetailPage("ARTIST", artist) }
        }, margin(0, 5, 0, 0))
        if (album.isNotBlank()) details.addView(text("ALBUM  •  $album", 11f, accent, true).apply {
            contentDescription = "Open album $album by $artist"
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            isClickable = true
            isFocusable = true
            minHeight = dp(32)
            setOnClickListener { openDetailPage("ALBUM", album, artist) }
        }, margin(0, 4, 0, 0))
        row.addView(details, LinearLayout.LayoutParams(0, -2, 1f))
        val play = Button(this).apply {
            text = "▶"
            contentDescription = "Play $title by $artist"
            minWidth = dp(48)
            minHeight = dp(48)
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = rounded(accent, 30)
            setOnClickListener { onPlay() }
        }
        row.addView(play, LinearLayout.LayoutParams(dp(48), dp(48)))
        return row
    }


    // Retrieve embedded local artwork first, then look up missing online covers.
    private fun resolveCurrentTrackArtwork(track: Track) {
        val key = track.title + "|" + track.artist + "|" + track.streamUrl
        if (artworkLookupKey == key) return
        artworkLookupKey = key
        Thread {
            var localBitmap: Bitmap? = null
            var remoteUrl: String? = null
            if (track.streamUrl.startsWith("content://") || track.streamUrl.startsWith("file://")) {
                localBitmap = runCatching {
                    val retriever = MediaMetadataRetriever()
                    try {
                        retriever.setDataSource(this, android.net.Uri.parse(track.streamUrl))
                        retriever.embeddedPicture?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                    } finally { retriever.release() }
                }.getOrNull()
            }
            if (localBitmap == null) {
                val query = URLEncoder.encode((track.title + " " + track.artist).trim(), "UTF-8")
                remoteUrl = runCatching {
                    val connection = URL("https://itunes.apple.com/search?term=" + query + "&entity=song&limit=1").openConnection() as HttpURLConnection
                    connection.connectTimeout = 7000
                    connection.readTimeout = 7000
                    connection.setRequestProperty("User-Agent", "Melodify/1.0")
                    val json = connection.inputStream.bufferedReader().use { it.readText() }
                    connection.disconnect()
                    val item = JSONObject(json).optJSONArray("results")?.optJSONObject(0)
                    // Never downgrade the full player to a 100px thumbnail.
                    item?.optString("artworkUrl600")?.takeIf { it.startsWith("http") }
                }.getOrNull()
            }
            runOnUiThread {
                if (currentTrackTitle != (track.title + " — " + track.artist)) return@runOnUiThread
                if (localBitmap != null) {
                    if (::page.isInitialized) {
                        render(currentTab)
                        // Apply embedded artwork only to the active player's artwork views.
                        // The page also contains unrelated playlist/search cards; replacing
                        // every ImageView labelled "artwork" made all those cards show the
                        // currently playing local song's cover.
                        findArtworkViews(page).forEach { imageView ->
                            val description = imageView.contentDescription?.toString().orEmpty()
                            val isCurrentTrackArtwork =
                                description.startsWith("Now playing background", ignoreCase = true) ||
                                description.startsWith("Current song", ignoreCase = true) ||
                                description.startsWith("Album artwork. Swipe", ignoreCase = true)
                            if (isCurrentTrackArtwork) imageView.setImageBitmap(localBitmap)
                        }
                    }
                } else if (!remoteUrl.isNullOrBlank()) {
                    currentArtworkUrl = remoteUrl
                    PlaybackNotificationService.trackArtworkUrl = remoteUrl
                    if (::page.isInitialized) render(currentTab)
                    updatePlaybackNotification()
                }
            }
        }.start()
    }

    private fun findArtworkViews(root: View): List<ImageView> {
        val found = mutableListOf<ImageView>()
        if (root is ImageView && root.contentDescription?.toString()?.contains("artwork", true) == true) found.add(root)
        if (root is android.view.ViewGroup) {
            for (i in 0 until root.childCount) found.addAll(findArtworkViews(root.getChildAt(i)))
        }
        return found
    }

    private fun artworkCacheFile(url: String): File {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(url.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        val directory = File(cacheDir, "melodify_artwork").apply { mkdirs() }
        return File(directory, "$digest.img")
    }

    // Keep the disk artwork cache bounded; least-recently-used files are
    // removed first, while the in-memory cache remains independent.
    @Synchronized
    private fun trimArtworkDiskCache(directory: File) {
        val files = directory.listFiles()?.filter { it.isFile } ?: return
        var totalBytes = files.sumOf { it.length() }
        val maxBytes = 64L * 1024 * 1024
        if (totalBytes <= maxBytes) return
        for (file in files.sortedBy { it.lastModified() }) {
            if (totalBytes <= maxBytes) break
            val size = file.length()
            if (file.delete()) totalBytes -= size
        }
    }

    private fun decodeArtwork(bytes: ByteArray): Bitmap? {
        if (bytes.isEmpty() || bytes.size > 8 * 1024 * 1024) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > 1024 || bounds.outHeight / sample > 1024) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 })
    }

    // Resolve missing artwork for library/home cards as well as the active player.
    // Requests are deduplicated per title/artist and views are guarded against stale results.
    private val artworkUrlLookupCache = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val artworkUrlLookupsInFlight = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    // Several cards can request the same missing cover at once. Keep every waiting
    // ImageView so one lookup updates all of them instead of leaving later cards blank.
    private val artworkLookupPendingTargets = ConcurrentHashMap<String, CopyOnWriteArrayList<WeakReference<ImageView>>>()

    private fun loadTrackArtwork(track: Track, target: ImageView) {
        val directUrl = track.artworkUrl?.takeIf { it.startsWith("http") }
        if (directUrl != null) {
            loadArtwork(directUrl, target)
            return
        }
        val key = (track.title.trim() + "|" + track.artist.trim()).lowercase(java.util.Locale.ROOT)
        val lookupTag = "lookup:$key"
        if (target.tag != lookupTag) {
            (target.drawable as? Animatable)?.stop()
            target.setImageDrawable(null)
        }
        target.tag = lookupTag
        val persistedArtworkUrl = artworkUrlLookupCache[key]
            ?: getSharedPreferences("melodify_artwork_lookup", MODE_PRIVATE).getString(key, null)
        persistedArtworkUrl?.let { cachedUrl ->
            artworkUrlLookupCache[key] = cachedUrl
            loadArtwork(cachedUrl, target)
            return
        }
        val waiting = artworkLookupPendingTargets.computeIfAbsent(key) { CopyOnWriteArrayList<WeakReference<ImageView>>() }
        waiting.add(WeakReference(target))
        if (!artworkUrlLookupsInFlight.add(key)) return
        artworkExecutor.execute {
            val foundUrl = runCatching {
                val query = URLEncoder.encode((track.title + " " + track.artist).trim(), "UTF-8")
                val connection = URL("https://itunes.apple.com/search?term=$query&entity=song&limit=1")
                    .openConnection() as HttpURLConnection
                try {
                    connection.connectTimeout = 7000
                    connection.readTimeout = 7000
                    connection.setRequestProperty("User-Agent", "Melodify/1.0")
                    val json = connection.inputStream.bufferedReader().use { it.readText() }
                    JSONObject(json).optJSONArray("results")?.optJSONObject(0)
                        ?.optString("artworkUrl600")?.takeIf { it.startsWith("http") }
                } finally {
                    connection.disconnect()
                }
            }.getOrNull()
            artworkUrlLookupsInFlight.remove(key)
            val targets = artworkLookupPendingTargets.remove(key)?.mapNotNull { it.get() }.orEmpty()
            if (!foundUrl.isNullOrBlank()) {
                artworkUrlLookupCache[key] = foundUrl
                getSharedPreferences("melodify_artwork_lookup", MODE_PRIVATE).edit()
                    .putString(key, foundUrl).apply()
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) targets.forEach { imageView ->
                        if (imageView.tag == lookupTag) loadArtwork(foundUrl, imageView)
                    }
                }
            }
        }
    }

    private fun loadArtwork(url: String, target: ImageView) {
        if (target.tag != url) {
            (target.drawable as? Animatable)?.stop()
            target.setImageDrawable(null)
        }
        target.tag = url
        (target.drawable as? Animatable)?.stop()
        animatedArtworkCache.get(url)?.let { setAnimatedArtwork(it, target); return }
        artworkMemoryCache.get(url)?.let { target.setImageBitmap(it); return }
        val waiting = artworkPendingTargets.computeIfAbsent(url) { CopyOnWriteArrayList<WeakReference<ImageView>>() }
        waiting.add(WeakReference(target))
        if (!artworkLoadsInFlight.add(url)) {
            animatedArtworkCache.get(url)?.let { if (target.tag == url) setAnimatedArtwork(it, target) }
            artworkMemoryCache.get(url)?.let { if (target.tag == url) target.setImageBitmap(it) }
            return
        }
        artworkExecutor.execute {
            val imageBytes = runCatching {
                val cacheFile = artworkCacheFile(url)
                trimArtworkDiskCache(cacheFile.parentFile ?: cacheDir)
                if (cacheFile.exists() && cacheFile.length() in 1..(8L * 1024 * 1024)) {
                    cacheFile.setLastModified(System.currentTimeMillis())
                    cacheFile.readBytes()
                } else {
                    if (cacheFile.exists()) cacheFile.delete()
                    val connection = URL(url).openConnection() as HttpURLConnection
                    val downloaded = try {
                        connection.connectTimeout = 8000
                        connection.readTimeout = 10000
                        connection.setRequestProperty("User-Agent", "Mozilla/5.0")
                        connection.inputStream.use { input ->
                            val output = java.io.ByteArrayOutputStream()
                            val buffer = ByteArray(8192)
                            var total = 0
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                total += count
                                if (total > 8 * 1024 * 1024) throw java.io.IOException("Artwork image exceeds 8 MB")
                                output.write(buffer, 0, count)
                            }
                            output.toByteArray()
                        }
                    } finally { connection.disconnect() }
                    runCatching { FileOutputStream(cacheFile).use { it.write(downloaded) }; trimArtworkDiskCache(cacheFile.parentFile ?: cacheDir) }
                    downloaded
                }
            }.getOrNull()
            val gifBytes = imageBytes?.takeIf { isGifArtwork(it) && runCatching { Movie.decodeByteArray(it, 0, it.size) != null }.getOrDefault(false) }
            val bitmap = if (gifBytes == null && imageBytes != null) decodeArtwork(imageBytes) else null
            if (gifBytes != null) animatedArtworkCache.put(url, gifBytes)
            if (bitmap != null) artworkMemoryCache.put(url, bitmap)
            val targets = artworkPendingTargets.remove(url)?.mapNotNull { it.get() }.orEmpty()
            artworkLoadsInFlight.remove(url)
            if (gifBytes != null || bitmap != null) {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) targets.forEach { imageView ->
                        if (imageView.tag == url) {
                            if (gifBytes != null) setAnimatedArtwork(gifBytes, imageView)
                            else {
                                val previous = imageView.drawable ?: android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
                                val next = android.graphics.drawable.BitmapDrawable(resources, bitmap!!)
                                val crossfade = android.graphics.drawable.TransitionDrawable(arrayOf(previous, next)).apply { isCrossFadeEnabled = true }
                                imageView.setImageDrawable(crossfade)
                                crossfade.startTransition(140)
                            }
                        }
                    }
                    if (bitmap != null && dynamicThemeEnabled) applyDynamicAccent(bitmap)
                }
            }
        }
    }

    // JioSaavn has returned artwork in multiple JSON shapes over time.
    // Accept the common array/object/string variants so a schema change does not
    // leave every search result and player surface without cover art.
    private fun extractSaavnArtworkUrl(item: JSONObject, more: JSONObject): String? {
        fun candidate(value: Any?): String? = when (value) {
            is String -> value.trim().takeIf { it.startsWith("https://") || it.startsWith("http://") }
            is JSONObject -> sequenceOf("url", "link", "image", "src")
                .mapNotNull { key -> candidate(value.opt(key)) }.firstOrNull()
            is JSONArray -> (value.length() - 1 downTo 0)
                .mapNotNull { index -> candidate(value.opt(index)) }.firstOrNull()
            else -> null
        }
        val raw = sequenceOf("image", "artwork", "artwork_url", "image_url")
            .mapNotNull { key -> candidate(item.opt(key)) ?: candidate(more.opt(key)) }
            .firstOrNull() ?: return null
        return raw.replace(Regex("/\\d+x\\d+/"), "/500x500/")
    }

    private fun decryptSaavnUrl(encrypted: String): String? = runCatching {
        val cipher = javax.crypto.Cipher.getInstance("DES/ECB/PKCS5Padding")
        cipher.init(javax.crypto.Cipher.DECRYPT_MODE, javax.crypto.spec.SecretKeySpec("38346591".toByteArray(), "DES"))
        val decoded = android.util.Base64.decode(encrypted.trim(), android.util.Base64.DEFAULT)
        cipher.doFinal(decoded).toString(Charsets.UTF_8).trim()
    }.getOrNull()?.takeIf { it.startsWith("http") }

    private fun preferredSaavnKbps(has320: Boolean): Int {
        val selected = if (audioQualityJioSaavn == "Use global") audioQualityPreference else audioQualityJioSaavn
        return when {
            selected.startsWith("Low") -> 128
            selected.startsWith("Medium") -> 256
            selected.startsWith("High") || selected.startsWith("Lossless") ->
                if (has320) 320 else 160
            else -> if (has320) 320 else 160
        }
    }

    // JioSaavn exposes AAC renditions beside the decrypted file URL. Probe the
    // requested variant before queueing it so a missing CDN rendition falls back safely.
    private fun resolveSaavnRendition(given: String, requestedKbps: Int): String {
        val pattern = Regex("_(12|48|96|128|160|256|320)\\.(mp4|m4a|aac|mp3)(?=[?#]|$)", RegexOption.IGNORE_CASE)
        val match = pattern.find(given) ?: return given
        val offered = match.groupValues[1].toIntOrNull() ?: return given
        if (offered == requestedKbps) return given
        val candidate = given.replaceRange(match.range, "_$requestedKbps.${match.groupValues[2]}")
        val available = runCatching {
            val connection = URL(candidate).openConnection() as HttpURLConnection
            try {
                connection.requestMethod = "GET"
                connection.connectTimeout = 6000
                connection.readTimeout = 6000
                connection.setRequestProperty("Range", "bytes=0-1")
                connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 16) AppleWebKit/537.36 Chrome/134.0.0.0 Mobile Safari/537.36")
                connection.responseCode in 200..299
            } finally {
                // Always release the probe connection, including on CDN/network errors.
                connection.disconnect()
            }
        }.getOrDefault(false)
        return if (available) candidate else given
    }

    private fun htmlUnescape(value: String): String = value
        .replace("&quot;", "\"")
        .replace("&#039;", "'")
        .replace("&apos;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&amp;", "&")
        .trim()

    private fun formatDuration(seconds: Int): String {
        if (seconds <= 0) return "Full track"
        return String.format(java.util.Locale.US, "%d:%02d", seconds / 60, seconds % 60)
    }

    private fun getOrCreatePlayer(): ExoPlayer {
        exoPlayer?.let { return it }
        val passPrefs = getSharedPreferences("melodify_settings", MODE_PRIVATE)
        val enableFloatOutput = passPrefs.getBoolean("pass_hires_32", false) &&
            android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.LOLLIPOP
        // Use Media3's stock PCM sink while isolating silent playback.
        // Custom Audio Lab processors are temporarily bypassed because a faulty
        // processor configuration can silence every source (HTTP and local).
        // Platform audio effects remain attached to the ExoPlayer audio session.
        val appContext = applicationContext
        val renderersFactory = object : DefaultRenderersFactory(appContext) {
            override fun buildAudioSink(
                context: android.content.Context,
                enableFloatOutput: Boolean,
                enableAudioOutputPlaybackParams: Boolean
            ): androidx.media3.exoplayer.audio.AudioSink {
                return DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    // Use Media3's stock audio processing path until custom PCM processing is verified.
                    .build()
            }
        }
        val httpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent("Melodify Android Music Player")
            .setConnectTimeoutMs(15000)
            .setReadTimeoutMs(30000)
            .setAllowCrossProtocolRedirects(true)
            .setDefaultRequestProperties(mapOf("Accept" to "*/*"))
        // Route HTTP(S) streams through the configured HTTP source, while also
        // supporting content:// and file:// URIs used by on-device music.
        val dataSourceFactory = DefaultDataSource.Factory(appContext, httpFactory)
        val mediaSourceFactory = DefaultMediaSourceFactory(appContext)
            .setDataSourceFactory(dataSourceFactory)
        val created = ExoPlayer.Builder(appContext, renderersFactory)
            .setMediaSourceFactory(mediaSourceFactory)
            .build()
        val musicAudioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
        // Let ExoPlayer request/release audio focus and pause or duck appropriately.
        created.setAudioAttributes(musicAudioAttributes, true)
        created.setHandleAudioBecomingNoisy(pauseOnHeadphoneDisconnect)
        created.setPlaybackParameters(androidx.media3.common.PlaybackParameters(playbackSpeed, if (preservePitch) 1f else Math.pow(2.0, playbackPitch / 12.0).toFloat()))
        created.shuffleModeEnabled = shuffleEnabled
        created.repeatMode = repeatMode
        created.setPauseAtEndOfMediaItems(!gaplessEnabled)
        created.addListener(object : Player.Listener {
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                attachAudioEffects(audioSessionId)
                if (visualizerView != null &&
                    checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    startAudioVisualizer(audioSessionId)
                }
            }
            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                val audioFormats = tracks.groups
                    .filter { it.type == C.TRACK_TYPE_AUDIO }
                    .flatMap { group ->
                        (0 until group.length).filter { group.isTrackSelected(it) }
                            .map { group.getTrackFormat(it) }
                    }
                val format = audioFormats.firstOrNull()
                activeSourceFormat = if (format == null) {
                    "Audio format not reported yet."
                } else {
                    buildList {
                        if (format.sampleRate > 0) add("${format.sampleRate / 1000.0} kHz")
                        if (format.channelCount > 0) add(if (format.channelCount == 1) "Mono" else "${format.channelCount} channels")
                        if (format.bitrate > 0) add("${format.bitrate / 1000} kbps")
                        if (format.sampleMimeType != null) add(format.sampleMimeType!!)
                    }.joinToString(" · ").ifBlank { "Source format unavailable" }
                }
                if (audioPassPage && currentTab == "SETTINGS") runOnUiThread { render("SETTINGS") }
            }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                // Start each track's levelling envelope independently; never carry the previous song's gain into the next one.
                trackLoudnessProcessor.resetForTrack()
                // Use the transitioned MediaItem ID as the source of truth. The player index
                // can briefly be stale during notification/lock-screen skip actions.
                val playerIndex = exoPlayer?.currentMediaItemIndex ?: -1
                val mediaIdIndex = mediaItem?.mediaId?.toIntOrNull() ?: -1
                // Resolve by the active item's URI first. Notification/lock-screen
                // transitions can report a playlist index that differs from our queue
                // order (especially after shuffle or an external controller skip).
                val activeUri = mediaItem?.localConfiguration?.uri?.toString()
                val uriIndex = activeQueueTracks.indexOfFirst { queued ->
                    queued.streamUrl == activeUri ||
                        (queued.streamUrl.isNotBlank() && activeUri?.startsWith(queued.streamUrl.substringBefore("?")) == true)
                }
                val index = when {
                    uriIndex in activeQueueTracks.indices -> uriIndex
                    mediaIdIndex in activeQueueTracks.indices -> mediaIdIndex
                    playerIndex in activeQueueTracks.indices -> playerIndex
                    else -> -1
                }
                if (index in activeQueueTracks.indices) {
                    currentQueueIndex = index
                    val track = activeQueueTracks[index]
                    currentTrackTitle = "${track.title} — ${track.artist}"
                    currentStreamUrl = track.streamUrl
                    currentOriginalStreamUrl = track.streamUrl
                    fallbackRetryAttempted = false
                    currentArtworkUrl = track.artworkUrl
                    artworkLookupKey = null
                    PlaybackNotificationService.trackLyric = ""
                    PlaybackNotificationService.trackTitle = track.title
                    PlaybackNotificationService.trackArtist = track.artist
                    PlaybackNotificationService.trackArtworkUrl = track.artworkUrl
                    nowPlayingLabel = if (exoPlayer?.playWhenReady == true) "Playing: $currentTrackTitle" else "Paused: $currentTrackTitle"
                    if (track.artworkUrl.isNullOrBlank()) resolveCurrentTrackArtwork(track)
                    updatePlaybackNotification()
                    saveRecentlyPlayed(track)
                } else {
                    // For direct-stream/video items that are not in the music queue,
                    // still replace stale metadata with the active media item's title.
                    val activeTitle = mediaItem?.mediaMetadata?.title?.toString()
                        ?.takeIf { it.isNotBlank() }
                    if (activeTitle != null) {
                        currentTrackTitle = activeTitle
                        nowPlayingLabel = "Playing: $activeTitle"
                        PlaybackNotificationService.trackTitle = activeTitle.substringBefore(" — ")
                        PlaybackNotificationService.trackArtist = activeTitle.substringAfter(" — ", "Online stream")
                        PlaybackNotificationService.trackArtworkUrl = null
                        PlaybackNotificationService.trackLyric = ""
                        updatePlaybackNotification()
                    }
                }
                // Keep the inline YouTube results aligned with the newly active track.
                // The player WebView can remain alive while Music/Video mode stays open.
                if (videoModeEnabled) refreshVideoSearchForCurrentTrack()
                // Always redraw after a media transition so every visible title/artist
                // drops the previous track, even when the transition came from controls.
                if (::page.isInitialized) uiHandler.post {
                    if (!isFinishing && !isDestroyed) render(currentTab)
                }
            }
            override fun onPlayerError(error: PlaybackException) {
                // Retry once with the original provider URL if the preferred CDN
                // rendition fails. The one-shot guard prevents an endless retry loop.
                val player = exoPlayer
                val fallbackUrl = currentOriginalStreamUrl
                val activeUrl = currentStreamUrl
                val activeIndex = player?.currentMediaItemIndex ?: -1
                if (!fallbackRetryAttempted && player != null &&
                    !fallbackUrl.isNullOrBlank() && !activeUrl.isNullOrBlank() &&
                    fallbackUrl != activeUrl && activeIndex >= 0) {
                    fallbackRetryAttempted = true
                    currentStreamUrl = fallbackUrl
                    nowPlayingLabel = "Retrying original audio stream..."
                    val position = player.currentPosition.coerceAtLeast(0L)
                    player.replaceMediaItem(activeIndex, MediaItem.Builder()
                        .setUri(fallbackUrl)
                        .setMediaId(activeIndex.toString())
                        .build())
                    player.seekTo(activeIndex, position)
                    player.prepare()
                    player.play()
                    updatePlaybackNotification()
                    Toast.makeText(this@MainActivity, "Trying the original audio stream...", Toast.LENGTH_SHORT).show()
                    return
                }
                nowPlayingLabel = "Playback error"
                if (currentTab == "SEARCH") render("SEARCH")
                val cause = generateSequence<Throwable>(error) { it.cause }
                    .take(4).joinToString(" | ") { it.javaClass.simpleName + ": " + (it.message ?: "") }
                Toast.makeText(this@MainActivity, "Playback failed: ${error.errorCodeName} | $cause", Toast.LENGTH_LONG).show()
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                val player = exoPlayer
                when (playbackState) {
                    Player.STATE_READY -> {
                        // READY means the media is prepared, not necessarily audible.
                        // Respect playWhenReady/isPlaying so a paused or suppressed player
                        // is never reported as actively playing.
                        nowPlayingLabel = when {
                            player?.isPlaying == true -> "Playing: $currentTrackTitle"
                            player?.playWhenReady == false -> "Paused: $currentTrackTitle"
                            else -> "Ready: $currentTrackTitle"
                        }
                    }
                    Player.STATE_BUFFERING -> nowPlayingLabel = "Buffering: $currentTrackTitle"
                    Player.STATE_ENDED -> {
                        nowPlayingLabel = "Playback finished"
                        Toast.makeText(this@MainActivity, "Playback ended.", Toast.LENGTH_SHORT).show()
                    }
                    Player.STATE_IDLE -> {
                        if (player?.mediaItemCount == 0) nowPlayingLabel = "No stream playing"
                    }
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                // This callback also covers audio-focus suppression and play/pause
                // changes that happen without a playback-state transition.
                val player = exoPlayer
                nowPlayingLabel = when {
                    isPlaying -> "Playing: $currentTrackTitle"
                    player?.playbackState == Player.STATE_BUFFERING -> "Buffering: $currentTrackTitle"
                    player?.playbackState == Player.STATE_READY && player.playWhenReady -> "Ready: $currentTrackTitle"
                    (player?.mediaItemCount ?: 0) > 0 -> "Paused: $currentTrackTitle"
                    else -> "No stream playing"
                }
            }
        })
        exoPlayer = created
        PlaybackNotificationService.sharedPlayer = created
        return created
    }

    private fun refreshVideoSearchForCurrentTrack() {
        val videoView = playerVideoWebView ?: return
        val artist = currentTrackForLibrary().artist
        val query = URLEncoder.encode("$currentTrackTitle $artist".trim(), "UTF-8")
            .replace("+", "%20")
        videoView.post {
            if (playerVideoWebView === videoView && videoModeEnabled) {
                videoView.loadUrl("https://m.youtube.com/results?search_query=$query")
            }
        }
    }

    private fun updatePlaybackNotification() {
        val player = exoPlayer ?: return
        if (player.mediaItemCount == 0) return
        PlaybackNotificationService.sharedPlayer = player
        PlaybackNotificationService.trackTitle = currentTrackTitle
        val intent = Intent(this, PlaybackNotificationService::class.java).apply {
            action = PlaybackNotificationService.ACTION_UPDATE
        }
        if (android.os.Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
    }

    private fun playQueuedTrack(track: Track) {
        val index = queueTracks.indexOf(track)
        if (index < 0) return
        val requestId = ++playbackRequestId
        val player = getOrCreatePlayer()
        applyEqPreamp()
        player.setPauseAtEndOfMediaItems(!gaplessEnabled)
        if (player.audioSessionId != 0) attachAudioEffects(player.audioSessionId)
        activeQueueTracks.clear()
        activeQueueTracks.addAll(queueTracks)
        val selectedQueue = activeQueueTracks.toList()
        currentQueueIndex = index
        currentStreamUrl = track.streamUrl
        currentOriginalStreamUrl = track.streamUrl
        fallbackRetryAttempted = false
        currentTrackTitle = "${track.title} — ${track.artist}"
        currentArtworkUrl = track.artworkUrl
        PlaybackNotificationService.trackArtworkUrl = track.artworkUrl
        if (track.artworkUrl.isNullOrBlank()) resolveCurrentTrackArtwork(track)
        PlaybackNotificationService.trackLyric = ""
                    PlaybackNotificationService.trackTitle = track.title
        PlaybackNotificationService.trackArtist = track.artist
        saveRecentlyPlayed(track)
        nowPlayingLabel = "Preparing full track: $currentTrackTitle"
        render(currentTab)
        Toast.makeText(this, "Preparing full track...", Toast.LENGTH_SHORT).show()

        // Use the exact full-track URL returned by the provider.
        // Do not rewrite the bitrate suffix: some CDN variants can respond successfully
        // while serving a shorter/preview rendition, causing tracks to end prematurely.
        val selectedUrl = track.streamUrl
        if (requestId != playbackRequestId || isFinishing || isDestroyed) return
        currentStreamUrl = selectedUrl
        val items = selectedQueue.mapIndexed { i, item ->
            MediaItem.Builder()
                .setUri(if (i == index) selectedUrl else item.streamUrl)
                .setMediaId(i.toString())
                .setMediaMetadata(
                    androidx.media3.common.MediaMetadata.Builder()
                        .setTitle(item.title)
                        .setArtist(item.artist)
                        .setArtworkUri(item.artworkUrl?.let { android.net.Uri.parse(it) })
                        .build()
                )
                .build()
        }
        player.setMediaItems(items, index, 0L)
        player.shuffleModeEnabled = shuffleEnabled
        player.repeatMode = repeatMode
        // Promote playback to a foreground service before starting network playback.
        updatePlaybackNotification()
        player.prepare()
        player.play()
        render(currentTab)
    }

    private fun startStream(url: String, title: String = "Online audio") {
        val uri = android.net.Uri.parse(url)
        if ((uri.scheme != "https" && uri.scheme != "http") || uri.host.isNullOrBlank()) {
            Toast.makeText(this, "Enter a valid http or https audio URL.", Toast.LENGTH_LONG).show()
            return
        }
        try {
            val player = getOrCreatePlayer()
            applyEqPreamp()
            player.setPauseAtEndOfMediaItems(!gaplessEnabled)
            if (player.audioSessionId != 0) attachAudioEffects(player.audioSessionId)
            currentStreamUrl = url
            currentTrackTitle = title
            PlaybackNotificationService.trackTitle = title.substringBefore(" — ").ifBlank { title }
            PlaybackNotificationService.trackArtist = title.substringAfter(" — ", "Online stream").takeIf { it != title } ?: "Online stream"
            PlaybackNotificationService.trackArtworkUrl = null
            nowPlayingLabel = "Buffering: $title"
            player.setMediaItem(MediaItem.fromUri(uri))
            // Start the foreground playback service before preparing/playing the stream.
            updatePlaybackNotification()
            player.prepare()
            player.play()
            Toast.makeText(this, "Starting online stream...", Toast.LENGTH_SHORT).show()
            render(currentTab)
        } catch (e: Exception) {
            nowPlayingLabel = "Unable to start stream"
            Toast.makeText(this, "Unable to start player.", Toast.LENGTH_LONG).show()
        }
    }

    private fun attachAudioEffects(sessionId: Int) {
        runCatching {
            bassBoost?.release()
            equalizer?.release()
            loudnessEnhancer?.release()
            virtualizer?.release()
            presetReverb?.release()
            environmentalReverb?.release()
            // Avoid attaching a native BassBoost effect when its configured strength is zero.
            // This keeps the audio session free of inactive effects on devices with limited effect slots.
            bassBoost = if (bassStrength > 0) BassBoost(0, sessionId).apply {
                setStrength(bassStrength.coerceIn(0, 1000).toShort())
                enabled = true
            } else {
                null
            }
            // Do not reserve a native audio-effect slot while the Equalizer is off.
            // Recreate it when the user enables EQ; saved EQ nodes remain in app state.
            equalizer = if (eqEnabled) Equalizer(0, sessionId).apply {
                enabled = true
            } else {
                null
            }
            if (eqEnabled) {
                syncEqNodesToDevice()
                applyParametricEqToDevice()
            }
            // Avoid native effects that are toggled on but configured for zero processing.
            if (loudnessEnabled && loudnessBoostDb > 0 && android.os.Build.VERSION.SDK_INT >= 19) {
                loudnessEnhancer = LoudnessEnhancer(sessionId).apply {
                    setTargetGain(loudnessBoostDb * 100)
                    enabled = true
                }
            }
            if ((eightDAudioEnabled || spatialAudioEnabled) && spatialDepth > 0) {
                virtualizer = Virtualizer(0, sessionId).apply {
                    setStrength((spatialDepth * 10).coerceIn(0, 1000).toShort())
                    enabled = true
                }
            }
            if (reverbEnabled && roomReverb > 0) environmentalReverb = EnvironmentalReverb(0, sessionId).apply {
                val roomLevelMb = (-9000 + roomReverb * 90).toShort()
                setRoomLevel(roomLevelMb)
                setRoomHFLevel((roomLevelMb * 0.7f).toInt().toShort())
                setDecayTime(900 + roomReverb * 35)
                setDecayHFRatio(500.toShort())
                setReflectionsLevel((roomLevelMb / 2).toShort())
                setReverbLevel((roomLevelMb / 2).toShort())
                enabled = true
            }
            applyAdvancedPlayerVolume()
        }
    }

    private fun configureMonoChannelMixer() {
        // Downmix decoded PCM to one channel, or preserve the original channel layout.
        for (channels in 1..6) {
            val matrix = if (monoAudioEnabled) {
                ChannelMixingMatrix(channels, 1, FloatArray(channels) { 1f / kotlin.math.sqrt(channels.toFloat()) })
            } else if (channels == 1) {
                ChannelMixingMatrix(1, 1, floatArrayOf(1f))
            } else {
                val coefficients = FloatArray(channels * channels)
                for (i in 0 until channels) coefficients[i * channels + i] = 1f
                ChannelMixingMatrix(channels, channels, coefficients)
            }
            monoChannelMixer.putChannelMixingMatrix(matrix)
        }
    }

    private fun applyPlaybackParameters() {
        val pitch = if (preservePitch) 1f else Math.pow(2.0, playbackPitch / 12.0).toFloat()
        exoPlayer?.setPlaybackParameters(androidx.media3.common.PlaybackParameters(playbackSpeed, pitch))
    }

    private fun transitionSkip(forward: Boolean) {
        val player = exoPlayer ?: return
        val available = if (forward) player.hasNextMediaItem() else player.hasPreviousMediaItem()
        if (!available) {
            Toast.makeText(this, if (forward) "No next track in queue" else "No previous track in queue", Toast.LENGTH_SHORT).show()
            return
        }
        if (!fadeOnPauseResume || transitionFadeMs <= 0) {
            if (forward) player.seekToNextMediaItem() else player.seekToPreviousMediaItem()
            return
        }
        volumeAnimator?.cancel()
        val wasPlaying = player.playWhenReady
        var cancelled = false
        volumeAnimator = ValueAnimator.ofFloat(player.volume, 0f).apply {
            duration = (transitionFadeMs / 2L).coerceAtLeast(50L)
            addUpdateListener { if (exoPlayer === player) player.volume = it.animatedValue as Float }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: android.animation.Animator) { cancelled = true }
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (cancelled || exoPlayer !== player) return
                    if (forward) player.seekToNextMediaItem() else player.seekToPreviousMediaItem()
                    val target = advancedVolumeTarget()
                    if (wasPlaying) {
                        player.volume = 0f
                        volumeAnimator = ValueAnimator.ofFloat(0f, target).apply {
                            duration = (transitionFadeMs / 2L).coerceAtLeast(50L)
                            addUpdateListener { if (exoPlayer === player) player.volume = it.animatedValue as Float }
                            start()
                        }
                    } else {
                        player.volume = target
                    }
                }
            })
            start()
        }
    }

    private fun advancedVolumeTarget(): Float {
        val appGain = (appVolume / 100f).coerceIn(0f, 1f)
        val shapedAppGain = if (exponentialVolumeEnabled) appGain * appGain else appGain
        val peakEqBoost = if (eqEnabled && autoPreampEnabled) {
            eqNodes.filter { it.enabled }.maxOfOrNull { it.gain.coerceAtLeast(0f) } ?: 0f
        } else 0f
        val eqAttenuationDb = (eqPreamp - peakEqBoost).coerceIn(-24f, 0f)
        val eqGain = Math.pow(10.0, eqAttenuationDb.toDouble() / 20.0).toFloat()
        return (shapedAppGain * eqGain).coerceIn(0f, 1f)
    }

    private fun applyAdvancedPlayerVolume() {
        volumeAnimator?.cancel()
        exoPlayer?.volume = advancedVolumeTarget()
    }

    private fun saveAudioEffectSettings() {
        getSharedPreferences("melodify_settings", MODE_PRIVATE).edit()
            .putBoolean("fx_loudness", loudnessEnabled).putInt("fx_loudness_boost", loudnessBoostDb)
            .putBoolean("fx_8d", eightDAudioEnabled).putBoolean("fx_spatial_audio", spatialAudioEnabled).putInt("fx_spatial_depth", spatialDepth)
            .putBoolean("fx_reverb", reverbEnabled).putInt("fx_room_reverb", roomReverb)
            .putInt("fx_8d_speed", eightDSpeed).putBoolean("fx_preserve_pitch", preservePitch)
            .putInt("fx_pitch", playbackPitch).putBoolean("fx_exp_volume", exponentialVolumeEnabled)
            .putInt("fx_app_volume", appVolume)
            .putBoolean("fx_mono_audio", monoAudioEnabled)
            .putBoolean("fx_even_out_songs", evenOutSongsEnabled)
            .putBoolean("fx_crossfeed", crossfeedEnabled).putInt("fx_crossfeed_amount", crossfeedAmount)
            .putBoolean("fx_stage", stageEnabled).putInt("fx_stage_width", stageWidth).apply()
        // Volatile processor settings update the current PCM stream immediately.
        stereoRotationProcessor.enabled = eightDAudioEnabled
        stereoRotationProcessor.speed = eightDSpeed
        stereoRotationProcessor.depth = spatialDepth
        trackLoudnessProcessor.enabled = evenOutSongsEnabled
        val session = exoPlayer?.audioSessionId ?: 0
        if (session > 0) attachAudioEffects(session)
        applyPlaybackParameters()
        applyAdvancedPlayerVolume()
    }

    private fun renderAudioEffectSettings() {
        content.addView(actionButton("‹  Audio Lab").apply { setOnClickListener { audioEffectPage = false; render("SETTINGS") } }, margin(0, 0, 0, 14))
        content.addView(text("AUDIO EFFECT", 12f, accent, true))
        content.addView(text("Shape your sound", 26f, Color.WHITE, true), margin(0, 6, 0, 16))
        content.addView(infoPanel("Mono Audio", "Mixes decoded multi-channel PCM into a single mono channel in the player audio pipeline. 32-bit float output is disabled while mono processing is active."), margin(0, 0, 0, 8))
        content.addView(actionButton(if (monoAudioEnabled) "Mono Audio  ON" else "Mono Audio  OFF").apply {
            setOnClickListener {
                monoAudioEnabled = !monoAudioEnabled
                saveAudioEffectSettings()
                configureMonoChannelMixer()
                Toast.makeText(this@MainActivity, "Mono Audio applies when the next track starts.", Toast.LENGTH_LONG).show()
                render("SETTINGS")
            }
        }, margin(0, 0, 0, 14))
        content.addView(infoPanel("Loudness", "Android LoudnessEnhancer is used when supported by the device. The boost is capped at +6 dB to reduce the risk of clipping and harsh distortion; actual headroom still depends on the track and device."))
        content.addView(actionButton(if (loudnessEnabled) "Loudness  ON" else "Loudness  OFF").apply { setOnClickListener { loudnessEnabled = !loudnessEnabled; saveAudioEffectSettings(); render("SETTINGS") } }, margin(0, 8, 0, 4))
        content.addView(text("Boost: " + loudnessBoostDb + " dB", 14f, Color.WHITE, true), margin(0, 8, 0, 2))
        content.addView(SeekBar(this).apply { max = 6; progress = loudnessBoostDb; setOnSeekBarChangeListener(object: SeekBar.OnSeekBarChangeListener { override fun onProgressChanged(b: SeekBar?, v: Int, u: Boolean) { if(u) loudnessBoostDb = v }; override fun onStartTrackingTouch(b: SeekBar?) {}; override fun onStopTrackingTouch(b: SeekBar?) { saveAudioEffectSettings(); render("SETTINGS") } }) })
        content.addView(text("Presets", 14f, Color.WHITE, true), margin(0, 8, 0, 4))
        val loudPresets = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("Gentle", "Punchy", "Night", "Max").forEachIndexed { i, label -> loudPresets.addView(actionButton(label).apply { setOnClickListener { loudnessBoostDb = listOf(1, 4, 2, 6)[i]; saveAudioEffectSettings(); render("SETTINGS") } }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(4) }) }
        content.addView(loudPresets, margin(0, 0, 0, 14))
        content.addView(infoPanel("8D Audio", "Adds a gentle left-right stereo rotation in the decoded PCM pipeline, plus Android virtualizer depth when supported. Rotation works with stereo tracks; mono tracks are unchanged."), margin(0, 0, 0, 8))
        content.addView(actionButton(if (eightDAudioEnabled) "8D Audio  ON" else "8D Audio  OFF").apply { setOnClickListener { eightDAudioEnabled = !eightDAudioEnabled; saveAudioEffectSettings(); render("SETTINGS") } })
        content.addView(infoPanel("Spatial Audio", "Uses Android Virtualizer to widen the stereo image when the phone or audio route supports it. It is separate from 8D left-right rotation and does not provide head tracking or Dolby Atmos."), margin(0, 12, 0, 8))
        content.addView(actionButton(if (spatialAudioEnabled) "Spatial Audio  ON" else "Spatial Audio  OFF").apply { setOnClickListener { spatialAudioEnabled = !spatialAudioEnabled; saveAudioEffectSettings(); render("SETTINGS") } })
        content.addView(infoPanel("Crossfeed", "Blends a filtered amount of the opposite stereo channel to reduce hard left/right headphone separation. Works on stereo PCM output."), margin(0, 12, 0, 8))
        content.addView(actionButton(if (crossfeedEnabled) "Crossfeed  ON" else "Crossfeed  OFF").apply {
            setOnClickListener { crossfeedEnabled = !crossfeedEnabled; saveAudioEffectSettings(); render("SETTINGS") }
        })
        content.addView(text("Crossfeed amount: $crossfeedAmount%", 14f, Color.WHITE, true), margin(0, 8, 0, 2))
        content.addView(SeekBar(this).apply {
            max = 100; progress = crossfeedAmount
            setOnSeekBarChangeListener(object: SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(b: SeekBar?, v: Int, u: Boolean) { if (u) crossfeedAmount = v }
                override fun onStartTrackingTouch(b: SeekBar?) {}
                override fun onStopTrackingTouch(b: SeekBar?) { saveAudioEffectSettings(); render("SETTINGS") }
            })
        })
        content.addView(infoPanel("Stereo Stage", "Widens or narrows the stereo image using mid/side processing. Use moderate width to avoid phasey sound on some headphones."), margin(0, 12, 0, 8))
        content.addView(actionButton(if (stageEnabled) "Stereo Stage  ON" else "Stereo Stage  OFF").apply {
            setOnClickListener { stageEnabled = !stageEnabled; saveAudioEffectSettings(); render("SETTINGS") }
        })
        content.addView(text("Stage width: $stageWidth%", 14f, Color.WHITE, true), margin(0, 8, 0, 2))
        content.addView(SeekBar(this).apply {
            max = 60; progress = stageWidth - 100
            setOnSeekBarChangeListener(object: SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(b: SeekBar?, v: Int, u: Boolean) { if (u) stageWidth = v + 100 }
                override fun onStartTrackingTouch(b: SeekBar?) {}
                override fun onStopTrackingTouch(b: SeekBar?) { saveAudioEffectSettings(); render("SETTINGS") }
            })
        })
        content.addView(text("Rotation speed: $eightDSpeed", 14f, Color.WHITE, true), margin(0, 8, 0, 2))
        content.addView(SeekBar(this).apply { max = 40; progress = eightDSpeed; setOnSeekBarChangeListener(object: SeekBar.OnSeekBarChangeListener { override fun onProgressChanged(b: SeekBar?, v: Int, u: Boolean) { if(u) eightDSpeed = v.coerceAtLeast(5) }; override fun onStartTrackingTouch(b: SeekBar?) {}; override fun onStopTrackingTouch(b: SeekBar?) { saveAudioEffectSettings(); render("SETTINGS") } }) })
        content.addView(text("Spatial depth: " + spatialDepth + "%", 14f, Color.WHITE, true), margin(0, 8, 0, 2))
        content.addView(SeekBar(this).apply { max = 100; progress = spatialDepth; setOnSeekBarChangeListener(object: SeekBar.OnSeekBarChangeListener { override fun onProgressChanged(b: SeekBar?, v: Int, u: Boolean) { if(u) spatialDepth = v }; override fun onStartTrackingTouch(b: SeekBar?) {}; override fun onStopTrackingTouch(b: SeekBar?) { saveAudioEffectSettings(); render("SETTINGS") } }) })
        content.addView(infoPanel("Reverb", "Android PresetReverb medium-room preset is used where available."), margin(0, 14, 0, 8))
        content.addView(actionButton(if (reverbEnabled) "Reverb  ON" else "Reverb  OFF").apply { setOnClickListener { reverbEnabled = !reverbEnabled; saveAudioEffectSettings(); render("SETTINGS") } })
        content.addView(text("Room reverb: $roomReverb%", 14f, Color.WHITE, true), margin(0, 8, 0, 2))
        content.addView(SeekBar(this).apply { max = 100; progress = roomReverb; setOnSeekBarChangeListener(object: SeekBar.OnSeekBarChangeListener { override fun onProgressChanged(b: SeekBar?, v: Int, u: Boolean) { if(u) roomReverb = v }; override fun onStartTrackingTouch(b: SeekBar?) {}; override fun onStopTrackingTouch(b: SeekBar?) { saveAudioEffectSettings(); render("SETTINGS") } }) })
        content.addView(infoPanel("Playback speed & pitch", "Speed is applied by ExoPlayer. Preserve pitch keeps pitch unchanged; pitch shifting is available when disabled."), margin(0, 14, 0, 8))
        content.addView(actionButton(if (preservePitch) "Preserve pitch  ON" else "Preserve pitch  OFF").apply { setOnClickListener { preservePitch = !preservePitch; saveAudioEffectSettings(); render("SETTINGS") } })
        content.addView(text("Pitch: " + playbackPitch + " semitones", 14f, Color.WHITE, true), margin(0, 8, 0, 2))
        content.addView(SeekBar(this).apply { max = 24; progress = playbackPitch + 12; setOnSeekBarChangeListener(object: SeekBar.OnSeekBarChangeListener { override fun onProgressChanged(b: SeekBar?, v: Int, u: Boolean) { if(u) playbackPitch = v - 12 }; override fun onStartTrackingTouch(b: SeekBar?) {}; override fun onStopTrackingTouch(b: SeekBar?) { saveAudioEffectSettings(); render("SETTINGS") } }) })
        content.addView(infoPanel("Even Out Songs", "Balances track-to-track volume using live PCM loudness analysis in the player. It gently raises quieter passages and reduces louder ones; it is not studio LUFS mastering."), margin(0, 14, 0, 8))
        content.addView(actionButton(if (evenOutSongsEnabled) "Even Out Songs  ON" else "Even Out Songs  OFF").apply {
            setOnClickListener {
                evenOutSongsEnabled = !evenOutSongsEnabled
                saveAudioEffectSettings()
                Toast.makeText(this@MainActivity, "Volume balancing ${if (evenOutSongsEnabled) "enabled" else "disabled"} for playback.", Toast.LENGTH_SHORT).show()
                render("SETTINGS")
            }
        }, margin(0, 0, 0, 8))
        content.addView(infoPanel("Device-dependent effects", "Dolby Atmos passthrough and advanced spatial rendering still depend on Android and the connected device; this app does not claim to enable system Atmos."), margin(0, 14, 0, 8))
        content.addView(actionButton(if (exponentialVolumeEnabled) "Exponential volume  ON" else "Exponential volume  OFF").apply { setOnClickListener { exponentialVolumeEnabled = !exponentialVolumeEnabled; saveAudioEffectSettings(); render("SETTINGS") } }, margin(0, 4, 0, 8))
        content.addView(text("Player volume: " + appVolume + "%", 14f, Color.WHITE, true))
        content.addView(SeekBar(this).apply { max = 100; progress = appVolume; setOnSeekBarChangeListener(object: SeekBar.OnSeekBarChangeListener { override fun onProgressChanged(b: SeekBar?, v: Int, u: Boolean) { if(u) { appVolume = v; applyAdvancedPlayerVolume() } }; override fun onStartTrackingTouch(b: SeekBar?) {}; override fun onStopTrackingTouch(b: SeekBar?) { saveAudioEffectSettings(); render("SETTINGS") } }) })
    }

    private fun renderSavedEqPresets(prefs: android.content.SharedPreferences) {
        content.addView(text("MY SAVED PRESETS", 12f, muted, true), margin(0, 2, 0, 8))
        val saved = runCatching { JSONArray(prefs.getString("eq_saved_presets", "[]") ?: "[]") }.getOrDefault(JSONArray())
        if (saved.length() == 0) {
            content.addView(infoPanel("No custom presets yet", "Tune the EQ and tap + Save to keep your own sound profiles."), margin(0, 0, 0, 16))
            return
        }
        for (index in 0 until saved.length()) {
            val item = saved.optJSONObject(index) ?: continue
            val name = item.optString("name", "Custom preset").take(28)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = rounded(panel, 14)
                setPadding(dp(12), dp(7), dp(8), dp(7))
            }
            row.addView(text(name, 14f, Color.WHITE, true), LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(actionButton("Apply").apply {
                contentDescription = "Apply EQ preset $name"
                setOnClickListener {
                    val nodes = item.optJSONArray("nodes") ?: JSONArray()
                    if (nodes.length() == 0) {
                        Toast.makeText(this@MainActivity, "This preset has no EQ data", Toast.LENGTH_SHORT).show()
                    } else {
                        val restored = mutableListOf<EqNode>()
                        for (nodeIndex in 0 until nodes.length()) {
                            val node = nodes.optJSONObject(nodeIndex) ?: continue
                            restored.add(EqNode(
                                node.optInt("frequency", 1000).coerceIn(20, 20000),
                                node.optDouble("gain", 0.0).toFloat().coerceIn(-12f, 12f),
                                node.optDouble("q", 1.4).toFloat().coerceIn(0.1f, 10f),
                                node.optString("filter", "Peak"),
                                node.optBoolean("enabled", true)
                            ))
                        }
                        if (restored.isNotEmpty()) {
                            eqNodes.clear()
                            eqNodes.addAll(restored)
                            selectedEqNode = selectedEqNode.coerceIn(0, eqNodes.lastIndex)
                            eqPreset = name
                            saveEqNodes()
                            Toast.makeText(this@MainActivity, "$name applied", Toast.LENGTH_SHORT).show()
                            render("SETTINGS")
                        }
                    }
                }
            }, LinearLayout.LayoutParams(dp(76), dp(44)))
            row.addView(actionButton("×").apply {
                contentDescription = "Delete EQ preset $name"
                setOnClickListener {
                    android.app.AlertDialog.Builder(this@MainActivity)
                        .setTitle("Delete $name?")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Delete") { _, _ ->
                            val latest = JSONArray(prefs.getString("eq_saved_presets", "[]") ?: "[]")
                            val updated = JSONArray()
                            for (entry in 0 until latest.length()) {
                                val candidate = latest.optJSONObject(entry) ?: continue
                                if (entry != index) updated.put(candidate)
                            }
                            prefs.edit().putString("eq_saved_presets", updated.toString()).apply()
                            render("SETTINGS")
                        }.show()
                }
            }, LinearLayout.LayoutParams(dp(48), dp(44)).apply { leftMargin = dp(5) })
            content.addView(row, margin(0, 0, 0, 7))
        }
        content.addView(View(this), LinearLayout.LayoutParams(1, dp(8)))
    }

    private fun applyEqualizerPreset() {
        val eq = equalizer ?: return
        runCatching {
            val bands = eq.numberOfBands.toInt()
            val range = eq.bandLevelRange
            val levels = when (eqPreset) {
                "Bass", "Bass Booster" -> listOf(6, 5, 3, 1, 0)
                "Bass Reducer" -> listOf(-5, -4, -2, 0, 0)
                "Treble", "Bright" -> listOf(0, 1, 3, 5, 6)
                "Vocal", "Vocal Clarity" -> listOf(0, 3, 5, 4, 1)
                "Balanced", "Acoustic" -> listOf(2, 2, 2, 2, 2)
                "Custom" -> customEqLevels.toList()
                else -> listOf(0, 0, 0, 0, 0)
            }
            for (i in 0 until bands) {
                val normalized = levels[(i * levels.size / bands).coerceIn(0, levels.lastIndex)]
                val level = (normalized * 100).coerceIn(range[0].toInt(), range[1].toInt())
                eq.setBandLevel(i.toShort(), level.toShort())
            }
        }
    }

    private fun togglePlayback() {
        val player = exoPlayer
        if (player == null || currentStreamUrl == null) {
            render("SEARCH")
            Toast.makeText(this, "Paste an audio stream URL to start playing.", Toast.LENGTH_SHORT).show()
            return
        }
        volumeAnimator?.cancel()
        if (player.isPlaying) {
            if (fadeOnPauseResume && transitionFadeMs > 0) {
                val from = player.volume
                volumeAnimator = ValueAnimator.ofFloat(from, 0f).apply {
                    duration = transitionFadeMs.toLong()
                    addUpdateListener { player.volume = it.animatedValue as Float }
                    addListener(object : android.animation.AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: android.animation.Animator) {
                            if (exoPlayer === player && player.isPlaying && player.volume <= 0.001f) {
                                player.pause()
                                nowPlayingLabel = "Paused"
                                applyAdvancedPlayerVolume()
                                updatePlaybackNotification()
                            }
                        }
                    })
                    start()
                }
            } else { player.pause(); nowPlayingLabel = "Paused" }
        } else {
            if (fadeOnPauseResume && transitionFadeMs > 0) {
                val target = advancedVolumeTarget()
                player.volume = 0f
                player.play()
                nowPlayingLabel = "Playing: $currentTrackTitle"
                volumeAnimator = ValueAnimator.ofFloat(0f, target).apply {
                    duration = transitionFadeMs.toLong()
                    addUpdateListener { if (exoPlayer === player) player.volume = it.animatedValue as Float }
                    start()
                }
            } else { player.play(); nowPlayingLabel = "Playing: $currentTrackTitle" }
        }
        updatePlaybackNotification()
        if (currentTab == "SEARCH") render("SEARCH")
    }

    private fun stopPlayback() {
        stopService(Intent(this, PlaybackNotificationService::class.java).setAction(PlaybackNotificationService.ACTION_STOP))
        exoPlayer?.stop()
        currentStreamUrl = null
        nowPlayingLabel = "No stream playing"
        if (currentTab == "SEARCH") render("SEARCH")
        Toast.makeText(this, "Playback stopped.", Toast.LENGTH_SHORT).show()
    }

    override fun onPause() {
        playerVideoWebView?.onPause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        if (currentTab == "NOW_PLAYING" && videoModeEnabled) playerVideoWebView?.onResume()
    }

    override fun onDestroy() {
        if (customVideoView != null) {
            (customVideoView?.parent as? ViewGroup)?.removeView(customVideoView)
            customVideoView = null
            customVideoViewCallback?.onCustomViewHidden()
            customVideoViewCallback = null
            window.decorView.systemUiVisibility = previousSystemUiVisibility
        }
        uiHandler.removeCallbacks(progressUpdater)
        // This executor belongs to the Activity, unlike the foreground playback
        // service. Stop outstanding artwork lookups when the screen is destroyed
        // and drop weak view waiters so recreated Activities don't retain stale work.
        artworkExecutor.shutdownNow()
        artworkPendingTargets.clear()
        artworkLoadsInFlight.clear()
        artworkUrlLookupsInFlight.clear()
        volumeAnimator?.cancel()
        volumeAnimator = null
        playerVideoWebView?.let { view ->
            runCatching { view.stopLoading(); view.loadUrl("about:blank"); view.removeAllViews(); view.destroy() }
        }
        playerVideoWebView = null
        // Playback is owned by the foreground service and survives Activity destruction.
        // Release every Activity-owned native audio effect; leaving these attached can
        // retain the old audio session/effect slots after the screen is destroyed.
        runCatching {
            bassBoost?.release()
            equalizer?.release()
            loudnessEnhancer?.release()
            virtualizer?.release()
            presetReverb?.release()
            environmentalReverb?.release()
            audioVisualizer?.release()
        }
        bassBoost = null
        equalizer = null
        loudnessEnhancer = null
        virtualizer = null
        presetReverb = null
        environmentalReverb = null
        audioVisualizer = null
        visualizerSessionId = 0
        super.onDestroy()
    }

    private fun collectionTracks(key: String): MutableList<Track> {
        val stored = getSharedPreferences("melodify_library", MODE_PRIVATE).getString(key, "[]") ?: "[]"
        return runCatching {
            val array = JSONArray(stored)
            MutableList(array.length()) { index ->
                val item = array.getJSONObject(index)
                Track(item.optString("title"), item.optString("artist"), item.optString("url"),
                    item.optString("source", "Melodify"), item.optString("artwork").takeIf { it.isNotBlank() })
            }.filter { it.streamUrl.isNotBlank() }.toMutableList()
        }.getOrDefault(mutableListOf())
    }

    private fun saveCollection(key: String, tracks: List<Track>) {
        val array = JSONArray()
        tracks.forEach { track ->
            array.put(JSONObject().apply {
                put("title", track.title)
                put("artist", track.artist)
                put("url", track.streamUrl)
                put("source", track.source)
                put("artwork", track.artworkUrl ?: "")
            })
        }
        getSharedPreferences("melodify_library", MODE_PRIVATE).edit().putString(key, array.toString()).apply()
    }

    private fun currentTrackForLibrary(): Track {
        val queued = activeQueueTracks.getOrNull(currentQueueIndex)
        if (queued != null) return queued
        return Track(currentTrackTitle, "Online audio", currentStreamUrl ?: "", "Stream", currentArtworkUrl)
    }

    private fun isFavourite(track: Track): Boolean =
        track.streamUrl.isNotBlank() && collectionTracks("favourites").any { it.streamUrl == track.streamUrl }

    private fun toggleFavourite(track: Track): Boolean {
        if (track.streamUrl.isBlank()) return false
        val favourites = collectionTracks("favourites")
        val existing = favourites.indexOfFirst { it.streamUrl == track.streamUrl }
        val added = existing < 0
        if (added) favourites.add(0, track) else favourites.removeAt(existing)
        saveCollection("favourites", favourites)
        return added
    }

    private fun saveRecentlyPlayed(track: Track) {
        if (track.streamUrl.isBlank()) return
        val recent = collectionTracks("recent")
        recent.removeAll { it.streamUrl == track.streamUrl }
        recent.add(0, track)
        saveCollection("recent", recent.take(30))
    }

    private fun playlistStorageKey(name: String) = "playlist_" + name.trim().lowercase(java.util.Locale.ROOT)

    private fun getPlaylistCoverUrl(name: String): String? =
        getSharedPreferences("melodify_library", MODE_PRIVATE)
            .getString("playlist_cover_" + playlistStorageKey(name), null)
            ?.takeIf { it.isNotBlank() }

    private fun setPlaylistCoverUrl(name: String, url: String?) {
        val prefs = getSharedPreferences("melodify_library", MODE_PRIVATE)
        val key = "playlist_cover_" + playlistStorageKey(name)
        prefs.edit().apply {
            if (url.isNullOrBlank()) remove(key) else putString(key, url)
        }.apply()
    }

    private fun getPinnedPlaylistNames(): Set<String> =
        getSharedPreferences("melodify_library", MODE_PRIVATE).getStringSet("pinned_playlist_names", emptySet())?.toSet() ?: emptySet()

    private fun setPlaylistPinned(name: String, pinned: Boolean) {
        val prefs = getSharedPreferences("melodify_library", MODE_PRIVATE)
        val updated = getPinnedPlaylistNames().toMutableSet()
        updated.removeAll { it.equals(name, ignoreCase = true) }
        if (pinned) updated.add(name)
        prefs.edit().putStringSet("pinned_playlist_names", updated).apply()
    }

    private fun getPlaylistNames(): List<String> {
        val pinned = getPinnedPlaylistNames()
        return getSharedPreferences("melodify_library", MODE_PRIVATE)
            .getStringSet("playlist_names", emptySet())?.toList()
            ?.sortedWith(compareBy<String> { name -> if (pinned.any { it.equals(name, ignoreCase = true) }) 0 else 1 }
                .thenBy { it.lowercase(java.util.Locale.ROOT) }) ?: emptyList()
    }

    private fun savePlaylistNames(names: Collection<String>) {
        getSharedPreferences("melodify_library", MODE_PRIVATE).edit()
            .putStringSet("playlist_names", names.toSet()).apply()
    }

    private fun showLibraryPlaylistDetail(name: String) {
        val tracks = collectionTracks(playlistStorageKey(name))
        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(8), dp(18), dp(8)) }
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun playPlaylist(shuffle: Boolean) {
            if (tracks.isEmpty()) { Toast.makeText(this, "This playlist is empty", Toast.LENGTH_SHORT).show(); return }
            val ordered = if (shuffle) tracks.shuffled() else tracks
            queueTracks.clear(); queueTracks.addAll(ordered); shuffleEnabled = shuffle; playQueuedTrack(ordered.first())
        }
        actions.addView(actionButton("▶  Play all").apply { setOnClickListener { playPlaylist(false) } }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(8) })
        actions.addView(actionButton("⤨  Shuffle").apply { setOnClickListener { playPlaylist(true) } }, LinearLayout.LayoutParams(0, dp(48), 1f))
        panel.addView(actions)
        panel.addView(text(tracks.size.toString() + " songs  •  Long-press to reorder or remove", 11f, Color.LTGRAY, false), margin(0, 10, 0, 10))
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        var detailDialog: android.app.AlertDialog? = null
        if (tracks.isEmpty()) panel.addView(infoPanel("This playlist is empty", "Add songs from Now Playing using Add to playlist."), margin(0, 8, 0, 8))
        tracks.forEachIndexed { index, track ->
            val row = trackResultRow(track.title, track.artist, "", track.source, "", track.artworkUrl) { queueTracks.clear(); queueTracks.addAll(tracks); playQueuedTrack(track) }
            row.setOnLongClickListener {
                val options = buildList {
                    add("Set as playlist cover")
                    if (getPlaylistCoverUrl(name) != null) add("Reset playlist cover")
                    if (index > 0) add("Move up")
                    if (index < tracks.lastIndex) add("Move down")
                    add("Remove from playlist")
                }.toTypedArray()
                android.app.AlertDialog.Builder(this).setTitle(track.title).setItems(options) { _, which ->
                    val selected = options[which]
                    val updated = collectionTracks(playlistStorageKey(name)).toMutableList()
                    // Prefer the row's original position so duplicate copies of the same
                    // stream URL can still be reordered or removed independently.
                    val currentIndex = if (index in updated.indices &&
                        updated[index].streamUrl == track.streamUrl &&
                        updated[index].title == track.title &&
                        updated[index].artist == track.artist) {
                        index
                    } else {
                        updated.indexOfFirst {
                            it.streamUrl == track.streamUrl &&
                                it.title == track.title && it.artist == track.artist
                        }
                    }
                    if (currentIndex < 0) return@setItems
                    when (selected) {
                        "Set as playlist cover" -> {
                            setPlaylistCoverUrl(name, track.artworkUrl)
                            Toast.makeText(this, if (track.artworkUrl.isNullOrBlank()) "This song has no cover artwork" else "Playlist cover updated", Toast.LENGTH_SHORT).show()
                            detailDialog?.dismiss()
                            showLibraryPlaylistDetail(name)
                        }
                        "Reset playlist cover" -> {
                            setPlaylistCoverUrl(name, null)
                            Toast.makeText(this, "Playlist cover reset to default", Toast.LENGTH_SHORT).show()
                            detailDialog?.dismiss()
                            showLibraryPlaylistDetail(name)
                        }
                        "Move up" -> if (currentIndex > 0) {
                            val item = updated.removeAt(currentIndex)
                            updated.add(currentIndex - 1, item)
                            saveCollection(playlistStorageKey(name), updated)
                            detailDialog?.dismiss()
                            showLibraryPlaylistDetail(name)
                        }
                        "Move down" -> if (currentIndex < updated.lastIndex) {
                            val item = updated.removeAt(currentIndex)
                            updated.add(currentIndex + 1, item)
                            saveCollection(playlistStorageKey(name), updated)
                            detailDialog?.dismiss()
                            showLibraryPlaylistDetail(name)
                        }
                        "Remove from playlist" -> android.app.AlertDialog.Builder(this)
                            .setTitle("Remove song?")
                            .setMessage("Remove " + track.title + " from " + name + "?")
                            .setNegativeButton("Cancel", null)
                            .setPositiveButton("Remove") { _, _ ->
                                // Remove only the selected row, not every duplicate URL.
                                if (currentIndex in updated.indices) updated.removeAt(currentIndex)
                                saveCollection(playlistStorageKey(name), updated)
                                Toast.makeText(this, "Removed from " + name, Toast.LENGTH_SHORT).show()
                                detailDialog?.dismiss()
                                showLibraryPlaylistDetail(name)
                            }.show()
                    }
                }.show()
                true
            }
            list.addView(row, margin(0, 0, 0, 7))
        }
        val scroll = android.widget.ScrollView(this).apply { isFillViewport = true; addView(list) }
        panel.addView(scroll, LinearLayout.LayoutParams(-1, dp(390)))
        detailDialog = android.app.AlertDialog.Builder(this).setTitle(name).setView(panel).setNegativeButton("Close", null).create()
        detailDialog?.show()
        detailDialog?.window?.setLayout((resources.displayMetrics.widthPixels * 0.92f).toInt(), -2)
    }
    private fun showLibraryPlaylistActions(name: String, tracks: List<Track>) {
        val pinned = getPinnedPlaylistNames().any { it.equals(name, ignoreCase = true) }
        val actions = arrayOf("Play all", "Shuffle", if (pinned) "Unpin playlist" else "Pin to top", "Rename playlist", "Delete playlist")
        android.app.AlertDialog.Builder(this).setTitle(name).setItems(actions) { _, which ->
            when (actions[which]) {
                "Play all" -> if (tracks.isNotEmpty()) { queueTracks.clear(); queueTracks.addAll(tracks); shuffleEnabled = false; playQueuedTrack(tracks.first()) } else Toast.makeText(this, "This playlist is empty", Toast.LENGTH_SHORT).show()
                "Shuffle" -> if (tracks.isNotEmpty()) { queueTracks.clear(); queueTracks.addAll(tracks.shuffled()); shuffleEnabled = true; playQueuedTrack(queueTracks.first()) } else Toast.makeText(this, "This playlist is empty", Toast.LENGTH_SHORT).show()
                "Pin to top", "Unpin playlist" -> {
                    setPlaylistPinned(name, !pinned)
                    Toast.makeText(this, if (pinned) "Playlist unpinned" else "Playlist pinned to top", Toast.LENGTH_SHORT).show()
                    if (currentTab == "LIBRARY") render("LIBRARY")
                }
                "Rename playlist" -> {
                    val field = EditText(this).apply { setText(name); setSingleLine(true); setPadding(dp(16), dp(10), dp(16), dp(10)) }
                    android.app.AlertDialog.Builder(this).setTitle("Rename playlist").setView(field).setNegativeButton("Cancel", null).setPositiveButton("Save") { _, _ ->
                        val newName = field.text.toString().trim()
                        if (newName.isBlank()) Toast.makeText(this, "Enter a playlist name", Toast.LENGTH_SHORT).show()
                        else if (newName != name && getPlaylistNames().any { it.equals(newName, ignoreCase = true) }) Toast.makeText(this, "Playlist already exists", Toast.LENGTH_SHORT).show()
                        else if (newName != name) {
                            val wasPinned = getPinnedPlaylistNames().any { it.equals(name, ignoreCase = true) }
                            val previousCover = getPlaylistCoverUrl(name)
                            saveCollection(playlistStorageKey(newName), tracks)
                            if (!previousCover.isNullOrBlank()) setPlaylistCoverUrl(newName, previousCover)
                            deletePlaylist(name)
                            savePlaylistNames(getPlaylistNames() + newName)
                            if (wasPinned) setPlaylistPinned(newName, true)
                            if (currentTab == "LIBRARY") render("LIBRARY")
                            Toast.makeText(this, "Playlist renamed", Toast.LENGTH_SHORT).show()
                        }
                    }.show()
                }
                "Delete playlist" -> android.app.AlertDialog.Builder(this).setTitle("Delete " + name + "?").setMessage("This removes the playlist from your library.").setNegativeButton("Cancel", null).setPositiveButton("Delete") { _, _ -> deletePlaylist(name); if (currentTab == "LIBRARY") render("LIBRARY"); Toast.makeText(this, "Playlist deleted", Toast.LENGTH_SHORT).show() }.show()
            }
        }.setNegativeButton("Cancel", null).show()
    }
    private fun deletePlaylist(name: String) {
        val prefs = getSharedPreferences("melodify_library", MODE_PRIVATE)
        val names = getPlaylistNames().filterNot { it.equals(name, ignoreCase = true) }
        prefs.edit()
            .remove(playlistStorageKey(name))
            .remove("playlist_cover_" + playlistStorageKey(name))
            .apply()
        setPlaylistPinned(name, false)
        savePlaylistNames(names)
    }

    private fun showAddToPlaylistDialog(track: Track) {
        if (track.streamUrl.isBlank()) {
            Toast.makeText(this, "Play a song first", Toast.LENGTH_SHORT).show()
            return
        }
        val names = getPlaylistNames()
        val choices = names + "＋  Create new playlist"
        android.app.AlertDialog.Builder(this)
            .setTitle("Add to playlist")
            .setItems(choices.toTypedArray()) { _, which ->
                if (which == names.size) createPlaylistForTrack(track)
                else {
                    val name = names[which]
                    val tracks = collectionTracks(playlistStorageKey(name))
                    if (tracks.none { it.streamUrl == track.streamUrl }) tracks.add(track)
                    saveCollection(playlistStorageKey(name), tracks)
                    Toast.makeText(this, "Added to $name", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun createPlaylistForTrack(track: Track) {
        val field = EditText(this).apply {
            hint = "Playlist name"
            setSingleLine(true)
            setPadding(dp(16), dp(10), dp(16), dp(10))
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Create playlist")
            .setView(field)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Create") { _, _ ->
                val name = field.text.toString().trim()
                if (name.isBlank()) {
                    Toast.makeText(this, "Enter a playlist name", Toast.LENGTH_SHORT).show()
                } else if (getPlaylistNames().any { it.equals(name, ignoreCase = true) }) {
                    Toast.makeText(this, "Playlist already exists", Toast.LENGTH_SHORT).show()
                } else {
                    saveCollection(playlistStorageKey(name), listOf(track))
                    savePlaylistNames(getPlaylistNames() + name)
                    Toast.makeText(this, "Playlist created", Toast.LENGTH_SHORT).show()
                    if (currentTab == "LIBRARY") render("LIBRARY")
                }
            }
            .show()
    }

    private fun renderLibrary() {
        if (themePreset == "Royal Touch") renderRoyalTouchLibrary() else renderDefaultLibrary()
    }

    private fun renderRoyalTouchLibrary() {
        // Mochy-inspired library: clean dark surfaces, compact tabs and functional collections.
        val primary = Color.rgb(245, 245, 247)
        val secondary = Color.rgb(157, 157, 165)
        val surface = Color.rgb(25, 25, 29)
        val line = Color.rgb(48, 48, 54)
        val playlists = getPlaylistNames()
        val favourites = collectionTracks("favourites")
        val recent = collectionTracks("recent")
        val offline = runCatching { collectionTracks("offline") }.getOrDefault(emptyList())
        var selected = librarySectionIndex.coerceIn(0, 3)

        content.addView(text("YOUR MUSIC", 11f, secondary, true), margin(0, 8, 0, 5))
        val libraryHeading = text("Library", 28f, primary, true).apply {
            contentDescription = "Your music library"
        }
        content.addView(libraryHeading, margin(0, 0, 0, 5))
        animateTrackChange(libraryHeading)
        val overview = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        listOf(
            Triple("PLAYLISTS", playlists.size, "Your collections"),
            Triple("LIKED", favourites.size, "Favourite songs"),
            Triple("RECENT", recent.size, "Recently played"),
            Triple("OFFLINE", offline.size, "On this phone")
        ).forEachIndexed { index, item ->
            val stat = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(11), dp(8), dp(10))
                background = rounded(Color.rgb(25, 25, 29), 13)
                contentDescription = item.first + ": " + item.second + ", " + item.third
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            }
            stat.addView(text(item.second.toString(), 19f, primary, true))
            stat.addView(text(item.first, 9f, secondary, true), margin(0, 3, 0, 0))
            overview.addView(stat, LinearLayout.LayoutParams(0, dp(62), 1f).apply {
                if (index < 3) marginEnd = dp(7)
            })
        }
        content.addView(overview, margin(0, 0, 0, 10))
        val weeklySeconds = weeklyListeningSeconds()
        val weeklyMinutes = weeklySeconds / 60
        val weeklyHours = weeklyMinutes / 60
        val weeklyRemainder = weeklyMinutes % 60
        val listeningSummary = if (weeklyHours > 0) weeklyHours.toString() + "h " + weeklyRemainder + "m" else weeklyMinutes.toString() + "m"
        val topWeeklyTracks = weeklyTopTracks()
        fun recapTrackDuration(seconds: Int): String {
            val minutes = seconds.coerceAtLeast(0) / 60
            return if (minutes >= 60) "${minutes / 60}h ${minutes % 60}m" else "${minutes}m"
        }
        val topTrackLine = topWeeklyTracks.firstOrNull()?.let {
            "Top track: ${it.first}  •  ${recapTrackDuration(it.second)}"
        } ?: "Your top tracks will appear as you listen"
        content.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Color.rgb(25, 25, 29), 13)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(text("LISTENING THIS WEEK", 10f, secondary, true))
                    addView(text(listeningSummary, 21f, primary, true), margin(0, 3, 0, 0))
                }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(text("↗  Share recap", 11f, accent, true).apply {
                    isClickable = true
                    isFocusable = true
                    contentDescription = "Share your weekly listening recap"
                    setPadding(dp(8), dp(8), dp(2), dp(8))
                    setOnClickListener {
                        val topTracksText = topWeeklyTracks.take(3).mapIndexed { index, entry ->
                            "${index + 1}. ${entry.first} — ${recapTrackDuration(entry.second)}"
                        }.joinToString("\n")
                        val shareText = buildString {
                            append("My Melodify listening recap\n\nI listened for $listeningSummary in the last 7 days.")
                            if (topTracksText.isNotBlank()) append("\n\nMy top tracks:\n$topTracksText")
                            append("\n\nMade with Melodify.")
                        }
                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, "My weekly music recap")
                            putExtra(Intent.EXTRA_TEXT, shareText)
                        }
                        startActivity(Intent.createChooser(shareIntent, "Share listening recap"))
                    }
                })
            })
            addView(text(topTrackLine, 12f, secondary, false), margin(0, 9, 0, 0))
            topWeeklyTracks.drop(1).forEachIndexed { index, entry ->
                addView(text("${index + 2}. ${entry.first}  •  ${recapTrackDuration(entry.second)}", 11f, secondary, false), margin(0, 4, 0, 0))
            }
            addView(actionButton("▶  View your weekly story").apply {
                minHeight = dp(46)
                setOnClickListener { showWeeklyRecapStory(weeklySeconds, topWeeklyTracks) }
            }, margin(0, 12, 0, 0))
        }, margin(0, 0, 0, 14))
        content.addView(text("Playlists, favourites and listening history.", 13f, secondary, false).apply {
            contentDescription = "Your library: playlists, favourites and listening history"
        }, margin(0, 0, 0, 18))

        val tabScroll = android.widget.HorizontalScrollView(this).apply {
            contentDescription = "Library sections: playlists, favourites, recently played and offline"
            isFocusable = true
            isHorizontalScrollBarEnabled = false
        }
        val tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val section = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val labels = listOf("Playlists", "Favourites", "Recently played", "Offline")
        val counts = listOf(playlists.size, favourites.size, recent.size, offline.size)
        val tabViews = mutableListOf<TextView>()

        fun addTrackRows(tracks: List<Track>, subtitle: String) {
            if (tracks.isNotEmpty()) {
                val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                actions.addView(actionButton("▶  Play all").apply {
                    contentDescription = "Play all ${tracks.size} songs in $subtitle"
                    minHeight = dp(48)
                    setOnClickListener {
                        queueTracks.clear()
                        queueTracks.addAll(tracks)
                        shuffleEnabled = false
                        playQueuedTrack(tracks.first())
                    }
                }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(7) })
                actions.addView(actionButton("⤨  Shuffle").apply {
                    contentDescription = "Shuffle all ${tracks.size} songs in $subtitle"
                    minHeight = dp(48)
                    setOnClickListener {
                        val shuffled = tracks.shuffled()
                        queueTracks.clear()
                        queueTracks.addAll(shuffled)
                        shuffleEnabled = true
                        playQueuedTrack(shuffled.first())
                    }
                }, LinearLayout.LayoutParams(0, dp(48), 1f))
                section.addView(actions, margin(0, 0, 0, 10))
            }
            if (tracks.isEmpty()) {
                section.addView(infoPanel("Nothing here yet", when (subtitle) {
                    "Favourites" -> "Tap Add to favourites while a song is playing."
                    "Recently played" -> "Songs you play will appear here."
                    else -> "Songs saved on your phone will appear here."
                }), margin(0, 4, 0, 12))
            } else tracks.take(40).forEach { track ->
                section.addView(trackResultRow(track.title, track.artist, subtitle, track.source, "", track.artworkUrl) {
                    queueTracks.clear()
                    queueTracks.addAll(tracks)
                    playQueuedTrack(track)
                }, margin(0, 0, 0, 8))
            }
        }

        fun showSection(index: Int) {
            selected = index.coerceIn(0, 3)
            librarySectionIndex = selected
            tabViews.forEachIndexed { i, tab ->
                val active = i == index
                tab.isSelected = active
                tab.stateDescription = if (active) "Selected" else "Not selected"
                tab.contentDescription = "${labels[i]}, ${counts[i]} items${if (active) ", selected" else ""}"
                tab.setTextColor(if (active) Color.BLACK else primary)
                tab.background = GradientDrawable().apply {
                    cornerRadius = dp(20).toFloat()
                    setColor(if (active) Color.rgb(238, 238, 242) else surface)
                    if (!active) setStroke(dp(1), line)
                }
            }
            section.removeAllViews()
            when (index) {
                0 -> {
                    section.addView(text("YOUR PLAYLISTS", 10f, secondary, true), margin(0, 5, 0, 10))
                    if (playlists.isEmpty()) {
                        section.addView(infoPanel("No playlists yet", "Create a playlist from Now Playing using Add to playlist."), margin(0, 0, 0, 12))
                    } else playlists.forEach { name ->
                        val tracks = collectionTracks(playlistStorageKey(name))
                        val row = LinearLayout(this).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            contentDescription = "Playlist $name, ${tracks.size} songs. Tap to play from this playlist"
                            stateDescription = if (tracks.isEmpty()) "Empty playlist" else "Contains ${tracks.size} songs"
                            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                            isFocusable = true
                            isClickable = true
                            minimumHeight = dp(72)
                            setPadding(dp(12), dp(11), dp(14), dp(11))
                            background = rounded(surface, 15)
                            setOnClickListener { showLibraryPlaylistDetail(name) }
                            setOnLongClickListener {
                                showLibraryPlaylistActions(name, tracks)
                                true
                            }
                        }
                        val cover = android.widget.FrameLayout(this).apply {
                            background = rounded(Color.rgb(43, 43, 49), 12)
                            clipToOutline = true
                            contentDescription = "Artwork collage for playlist $name"
                        }
                        val customPlaylistCover = getPlaylistCoverUrl(name)
                        if (!customPlaylistCover.isNullOrBlank()) {
                            val image = ImageView(this).apply {
                                scaleType = ImageView.ScaleType.CENTER_CROP
                                loadArtwork(customPlaylistCover, this)
                                contentDescription = "Custom cover for playlist $name"
                            }
                            cover.addView(image, android.widget.FrameLayout.LayoutParams(-1, -1))
                        } else {
                            val playlistCovers = tracks.mapNotNull { it.artworkUrl?.takeIf(String::isNotBlank) }.distinct().take(3)
                            if (playlistCovers.isEmpty()) {
                                cover.addView(TextView(this).apply {
                                    text = "♫"; textSize = 25f; gravity = Gravity.CENTER
                                    setTextColor(primary)
                                }, android.widget.FrameLayout.LayoutParams(-1, -1))
                            } else {
                                playlistCovers.forEachIndexed { coverIndex, artworkUrl ->
                                val image = ImageView(this).apply {
                                    scaleType = ImageView.ScaleType.CENTER_CROP
                                    clipToOutline = true
                                    rotation = when (coverIndex) { 0 -> -9f; 1 -> 0f; else -> 9f }
                                    loadArtwork(artworkUrl, this)
                                    contentDescription = "Playlist song artwork ${coverIndex + 1}"
                                }
                                val coverSize = if (playlistCovers.size == 1) 52 else 39
                                val params = android.widget.FrameLayout.LayoutParams(dp(coverSize), dp(coverSize), Gravity.CENTER).apply {
                                    leftMargin = when (coverIndex) { 0 -> -dp(10); 1 -> 0; else -> dp(10) }
                                }
                                cover.addView(image, params)
                                }
                            }
                        }
                        row.addView(cover, LinearLayout.LayoutParams(dp(52), dp(52)).apply { rightMargin = dp(12) })
                        val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                        info.addView(text(name, 14f, primary, true))
                        info.addView(text("${tracks.size} songs", 11f, secondary, false), margin(0, 4, 0, 0))
                        row.addView(info, LinearLayout.LayoutParams(0, -2, 1f))
                        row.addView(text("›", 24f, secondary, true))
                        section.addView(row, margin(0, 0, 0, 8))
                    }
                }
                1 -> { section.addView(text("FAVOURITES  •  ${favourites.size}", 10f, secondary, true), margin(0, 5, 0, 10)); addTrackRows(favourites, "Favourite") }
                2 -> { section.addView(text("LISTENING HISTORY  •  ${recent.size}", 10f, secondary, true), margin(0, 5, 0, 10)); addTrackRows(recent, "Recently played") }
                3 -> {
                    section.addView(text("ON THIS DEVICE  •  ${offline.size}", 10f, secondary, true), margin(0, 5, 0, 10))
                    section.addView(actionButton("♫  Scan phone for music").apply {
                        contentDescription = "Scan this phone for offline music"
                        minHeight = dp(56)
                        setOnClickListener { loadOfflineMusic() }
                    }, margin(0, 0, 0, 10))
                    addTrackRows(offline, "Offline")
                }
            }
        }

        labels.forEachIndexed { index, label ->
            val tab = TextView(this).apply {
                text = "$label  ${counts[index]}"
                contentDescription = "$label, ${counts[index]} items"
                isFocusable = true
                isSelected = index == selected
                textSize = 12f
                gravity = Gravity.CENTER
                setPadding(dp(15), dp(10), dp(15), dp(10))
                minimumHeight = dp(48)
                isClickable = true
                contentDescription = label + ", " + counts[index] + " items"
                setOnClickListener { showSection(index) }
            }
            tab.isFocusable = true
            tab.isClickable = true
            tab.minWidth = dp(88)
            tab.minimumHeight = dp(48)
            tabViews.add(tab)
            tabs.addView(tab, LinearLayout.LayoutParams(-2, dp(48)).apply { marginEnd = dp(8) })
        }
        tabScroll.addView(tabs)
        content.addView(tabScroll, margin(0, 0, 0, 14))
        section.contentDescription = "Selected library collection contents"
        section.isFocusable = true
        section.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        content.addView(section)
        showSection(0)

        content.addView(text("LIBRARY TOOLS", 10f, secondary, true).apply { contentDescription = "Library backup and restore tools" }, margin(0, 22, 0, 9))
        content.addView(text("Keep a backup of your playlists and saved music before changing phones.", 12f, secondary, false).apply {
            contentDescription = "Backup information: save playlists and saved music before changing phones"
        }, margin(0, 0, 0, 9))
        content.addView(actionButton("Backup library to a file").apply {
            contentDescription = "Create a backup file of playlists and saved music"
            minHeight = dp(56)
            setOnClickListener { createBackupFile() }
        }, margin(0, 0, 0, 8))
        content.addView(actionButton("Restore library from a backup").apply {
            contentDescription = "Restore playlists and saved music from a backup file"
            minHeight = dp(56)
            setOnClickListener { chooseBackupFile() }
        }, margin(0, 0, 0, 8))
    }

    private fun renderDefaultLibrary() {
        content.addView(text("YOUR LIBRARY", 14f, accent, true))
        content.addView(actionButton("♫  Play music stored on this phone").apply {
            contentDescription = "Scan and play music stored on this phone"
            minimumHeight = dp(56)
            isFocusable = true
            setOnClickListener { loadOfflineMusic() }
        }, margin(0, 10, 0, 16))
        content.addView(text("Your music, collected.", 27f, Color.WHITE, true), margin(0, 10, 0, 8))
        content.addView(text("Favourites and your recent listening, saved on this phone.", 14f, muted, false), margin(0, 0, 0, 22))

        val favourites = collectionTracks("favourites")
        content.addView(text("FAVOURITES  •  ${favourites.size}", 12f, accent, true), margin(0, 0, 0, 10))
        if (favourites.isEmpty()) {
            content.addView(infoPanel("No favourites yet", "Open a song in Now Playing and tap Add to favourites."), margin(0, 0, 0, 20))
        } else {
            favourites.forEach { track ->
                content.addView(trackResultRow(track.title, track.artist, "Saved", track.source, "", track.artworkUrl) {
                    queueTracks.clear()
                    queueTracks.addAll(favourites)
                    playQueuedTrack(track)
                }, margin(0, 0, 0, 8))
            }
        }

        val playlistNames = getPlaylistNames()
        content.addView(text("MY PLAYLISTS  •  ${playlistNames.size}", 12f, accent, true), margin(0, 22, 0, 10))
        if (playlistNames.isEmpty()) {
            content.addView(infoPanel("No playlists yet", "Play a song, open Now Playing and tap Add to playlist."), margin(0, 0, 0, 18))
        } else {
            playlistNames.forEach { name ->
                val tracks = collectionTracks(playlistStorageKey(name))
                val playlistCard = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = rounded(panel, 14)
                    setPadding(dp(14), dp(12), dp(14), dp(12))
                }
                val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                top.addView(text(name, 15f, Color.WHITE, true), LinearLayout.LayoutParams(0, -2, 1f))
                top.addView(text("${tracks.size} songs", 11f, muted, false))
                playlistCard.addView(top)
                playlistCard.addView(actionButton("▶  Play playlist").apply {
                    contentDescription = "Play playlist ${name}, ${tracks.size} songs"
                    minimumHeight = dp(52)
                    isFocusable = true
                    setOnClickListener {
                        if (tracks.isNotEmpty()) {
                            queueTracks.clear()
                            queueTracks.addAll(tracks)
                            playQueuedTrack(tracks.first())
                        } else Toast.makeText(this@MainActivity, "This playlist is empty", Toast.LENGTH_SHORT).show()
                    }
                }, margin(0, 8, 0, 0))
                playlistCard.addView(actionButton("Delete playlist").apply {
                    contentDescription = "Delete playlist ${name}"
                    minimumHeight = dp(52)
                    isFocusable = true
                    setOnClickListener {
                        android.app.AlertDialog.Builder(this@MainActivity)
                            .setTitle("Delete $name?")
                            .setMessage("This removes the playlist from this phone.")
                            .setNegativeButton("Cancel", null)
                            .setPositiveButton("Delete") { _, _ ->
                                deletePlaylist(name)
                                render("LIBRARY")
                            }.show()
                    }
                }, margin(0, 6, 0, 0))
                content.addView(playlistCard, margin(0, 0, 0, 8))
            }
        }

        val recent = collectionTracks("recent")
        content.addView(text("RECENTLY PLAYED  •  ${recent.size}", 12f, accent, true), margin(0, 18, 0, 10))
        if (recent.isEmpty()) {
            content.addView(infoPanel("Nothing played yet", "Songs you start playing will appear here."), margin(0, 0, 0, 18))
        } else {
            recent.forEach { track ->
                content.addView(trackResultRow(track.title, track.artist, "Recently played", track.source, "", track.artworkUrl) {
                    queueTracks.clear()
                    queueTracks.addAll(recent)
                    playQueuedTrack(track)
                }, margin(0, 0, 0, 8))
            }
        }
        content.addView(actionButton("Backup library to a file").apply { setOnClickListener { createBackupFile() } }, margin(0, 16, 0, 0))
        content.addView(actionButton("Restore library from a backup").apply { setOnClickListener { chooseBackupFile() } }, margin(0, 8, 0, 0))
        content.addView(actionButton("Explore more music").apply { setOnClickListener { render("SEARCH") } }, margin(0, 16, 0, 0))
    }

    private var settingsSection = ""
    private var jioSaavnEnabled = true
    private var audiusEnabled = true
    private var lyricsServiceEnabled = true
    private var listenBrainzEnabled = false
    private var lyricsRomajiEnabled = false
    private var pauseOnHeadphoneDisconnect = true

    private fun renderSettings() {
        val settingsIntro = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Color.rgb(24, 24, 27), 20)
            setPadding(dp(16), dp(15), dp(16), dp(15))
        }
        settingsIntro.contentDescription = "Melodify settings control centre"
        settingsIntro.isFocusable = true
        settingsIntro.addView(text("MELODIFY  •  CONTROL CENTRE", 10f, Color.rgb(157, 157, 165), true).apply { letterSpacing = 0.16f })
        settingsIntro.addView(text(if (settingsSection.isBlank()) "Your sound, your rules." else "Fine-tune your experience.", 21f, Color.WHITE, true), margin(0, 7, 0, 4))
        settingsIntro.addView(text("Music, playback and app preferences in one place.", 12f, Color.rgb(165, 165, 174), false))
        content.addView(settingsIntro, margin(0, 0, 0, 16))
        animateTrackChange(settingsIntro)
        if (settingsSection.isBlank()) {
            content.addView(text("SETTINGS", 14f, accent, true))
            content.addView(text("Make it yours.", 27f, Color.WHITE, true), margin(0, 10, 0, 8))
            content.addView(text("Eight focused spaces to tune your music experience.", 14f, muted, false), margin(0, 0, 0, 20))
            val sections = listOf(
                Triple("AUDIO_LAB", "♫  Audio Lab", "Bass boost, equalizer and sound effects"),
                Triple("PLAYBACK", "▶  Playback", "Playback behaviour, gapless and sleep timer"),
                Triple("NOW_PLAYING", "▣  Now Playing", "Player layout, lyrics and visualizer"),
                Triple("APP_BEHAVIOUR", "⚙  App Behaviour", "Startup, background playback and notifications"),
                Triple("CUSTOMISATION", "✦  Customisation", "Themes, accent colour and visual style"),
                Triple("STORAGE", "▤  Storage", "Cache, offline files and storage tools"),
                Triple("INTEGRATIONS", "⌁  Integrations", "Music sources and lyrics services"),
                Triple("DEVICE_INTEGRATION", "▣  Device Integration", "Lock screen, headset and Bluetooth controls")
            )
            sections.forEach { item ->
                content.addView(actionButton(item.second + "   ›").apply {
                    contentDescription = item.second + ", " + item.third + ". Open settings section"
                    minHeight = dp(58)
                    setOnClickListener {
                        settingsSection = item.first
                        audioPassPage = false
                        audioQualityPage = false
                        transitionPage = false
                        audioEffectPage = false
                        render("SETTINGS")
                    }
                }, margin(0, 0, 0, 10))
            }
            return
        }

        content.addView(actionButton("‹  All Settings").apply {
            contentDescription = "Return to all settings sections"
            isFocusable = true
            minimumHeight = dp(56)
            setOnClickListener {
                settingsSection = ""
                audioPassPage = false
                audioQualityPage = false
                transitionPage = false
                audioEffectPage = false
                render("SETTINGS")
            }
        }, margin(0, 0, 0, 16))

        val title = when (settingsSection) {
            "AUDIO_LAB" -> "Audio Lab"
            "PLAYBACK" -> "Playback"
            "NOW_PLAYING" -> "Now Playing"
            "APP_BEHAVIOUR" -> "App Behaviour"
            "CUSTOMISATION" -> "Customisation"
            "STORAGE" -> "Storage"
            "INTEGRATIONS" -> "Integrations"
            "DEVICE_INTEGRATION" -> "Device Integration"
            else -> "Settings"
        }
        content.addView(text(title.uppercase(), 13f, accent, true).apply {
            contentDescription = "$title settings section"
        })
        content.addView(text(title, 27f, Color.WHITE, true).apply {
            contentDescription = "$title settings"
        }, margin(0, 7, 0, 18))

        when (settingsSection) {
            "AUDIO_LAB" -> renderAudioLabSettings()
            "PLAYBACK" -> renderPlaybackSettings()
            "CUSTOMISATION" -> renderCustomisationSettings()
            "NOW_PLAYING" -> renderNowPlayingSettings()
            "APP_BEHAVIOUR" -> renderAppBehaviourSettings()
            "STORAGE" -> renderStorageSettings()
            "INTEGRATIONS" -> renderIntegrationsSettings()
            "DEVICE_INTEGRATION" -> renderDeviceIntegrationSettings()
        }
    }


    private fun renderDeviceIntegrationSettings() {
        content.addView(infoPanel("Headphones and Bluetooth", "Choose how playback responds when your audio device disconnects. Android controls the actual Bluetooth routing and connected-device permissions."))
        content.addView(actionButton(if (pauseOnHeadphoneDisconnect) "✓  Pause when headphones disconnect: ON" else "Pause when headphones disconnect: OFF").apply {
            contentDescription = "Pause playback when headphones disconnect, currently ${if (pauseOnHeadphoneDisconnect) "on" else "off"}"
            minimumHeight = dp(56)
            isFocusable = true
            setOnClickListener {
                pauseOnHeadphoneDisconnect = !pauseOnHeadphoneDisconnect
                getSharedPreferences("melodify_settings", MODE_PRIVATE).edit().putBoolean("device_pause_on_unplug", pauseOnHeadphoneDisconnect).apply()
                exoPlayer?.setHandleAudioBecomingNoisy(pauseOnHeadphoneDisconnect)
                render("SETTINGS")
            }
        }, margin(0, 12, 0, 0))
        content.addView(infoPanel("Bluetooth media controls", "Play, pause, next, previous and track progress are exposed through Android MediaSession for supported Bluetooth headsets and car systems."), margin(0, 12, 0, 0))
        content.addView(infoPanel("Lock screen and notification", "The playback service publishes track details and media controls to the Android lock screen. Notification visibility can also depend on your phone's system notification and lock-screen settings."), margin(0, 12, 0, 0))
        content.addView(infoPanel("Audio focus", "Melodify requests Android media audio focus so playback can respond to calls and other apps that need sound."), margin(0, 12, 0, 0))
    }

    private fun renderIntegrationsSettings() {
        content.addView(infoPanel("Connected music services", "Choose which catalogues Melodify can search. These switches are saved on this phone."))
        content.addView(actionButton(if (jioSaavnEnabled) "✓  JioSaavn catalogue: ON" else "JioSaavn catalogue: OFF").apply {
            contentDescription = "JioSaavn music catalogue, currently ${if (jioSaavnEnabled) "enabled" else "disabled"}"
            minimumHeight = dp(56)
            isFocusable = true
            setOnClickListener { jioSaavnEnabled = !jioSaavnEnabled; getSharedPreferences("melodify_settings", MODE_PRIVATE).edit().putBoolean("integration_jiosaavn", jioSaavnEnabled).apply(); render("SETTINGS") }
        }, margin(0, 12, 0, 0))
        content.addView(text("Indian and regional music search.", 12f, muted, false), margin(4, 4, 0, 8))
        content.addView(actionButton(if (audiusEnabled) "✓  Audius catalogue: ON" else "Audius catalogue: OFF").apply {
            contentDescription = "Audius music catalogue, currently ${if (audiusEnabled) "enabled" else "disabled"}"
            minimumHeight = dp(56)
            isFocusable = true
            setOnClickListener { audiusEnabled = !audiusEnabled; getSharedPreferences("melodify_settings", MODE_PRIVATE).edit().putBoolean("integration_audius", audiusEnabled).apply(); render("SETTINGS") }
        }, margin(0, 4, 0, 0))
        content.addView(text("Independent and international music catalogue.", 12f, muted, false), margin(4, 4, 0, 8))
        content.addView(actionButton(if (lyricsServiceEnabled) "✓  LRCLIB lyrics: ON" else "LRCLIB lyrics: OFF").apply {
            contentDescription = "LRCLIB lyrics service, currently ${if (lyricsServiceEnabled) "enabled" else "disabled"}"
            minimumHeight = dp(56)
            isFocusable = true
            setOnClickListener { lyricsServiceEnabled = !lyricsServiceEnabled; getSharedPreferences("melodify_settings", MODE_PRIVATE).edit().putBoolean("integration_lrclib", lyricsServiceEnabled).apply(); render("SETTINGS") }
        }, margin(0, 4, 0, 0))
        content.addView(text("Fetch synced or plain lyrics when available.", 12f, muted, false), margin(4, 4, 0, 8))
        content.addView(text("LISTENBRAINZ SCROBBLING", 12f, accent, true), margin(0, 22, 0, 8))
        content.addView(infoPanel("ListenBrainz", "Optionally send your listening history to your free ListenBrainz account. Your token is encrypted with Android Keystore and stays on this device."), margin(0, 0, 0, 8))
        val listenBrainzTokenInput = EditText(this).apply {
            hint = "Paste your ListenBrainz user token"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
            setTextColor(Color.WHITE)
            setHintTextColor(muted)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = rounded(Color.rgb(35, 35, 40), 12)
        }
        content.addView(listenBrainzTokenInput, margin(0, 4, 0, 8))
        content.addView(actionButton("Save ListenBrainz token").apply {
            setOnClickListener {
                val token = listenBrainzTokenInput.text?.toString()?.trim().orEmpty()
                if (token.length < 16) {
                    Toast.makeText(this@MainActivity, "Paste a valid ListenBrainz user token", Toast.LENGTH_SHORT).show()
                } else if (saveListenBrainzToken(token)) {
                    listenBrainzTokenInput.setText("")
                    Toast.makeText(this@MainActivity, "ListenBrainz token saved securely", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this@MainActivity, "Could not secure the token on this device", Toast.LENGTH_LONG).show()
                }
            }
        }, margin(0, 0, 0, 8))
        content.addView(actionButton(if (listenBrainzEnabled) "✓  ListenBrainz scrobbling: ON" else "ListenBrainz scrobbling: OFF").apply {
            setOnClickListener {
                val hasToken = !readListenBrainzToken().isNullOrBlank()
                if (!listenBrainzEnabled && !hasToken) {
                    Toast.makeText(this@MainActivity, "Save your ListenBrainz token first", Toast.LENGTH_SHORT).show()
                } else {
                    listenBrainzEnabled = !listenBrainzEnabled
                    getSharedPreferences("melodify_secure_integrations", MODE_PRIVATE).edit().putBoolean("listenbrainz_enabled", listenBrainzEnabled).apply()
                    render("SETTINGS")
                }
            }
        }, margin(0, 0, 0, 8))
        content.addView(text("Tracks are submitted after at least half the track or four minutes, whichever comes first. Nothing is uploaded until you enable it.", 12f, muted, false), margin(4, 0, 0, 8))
        if (!jioSaavnEnabled && !audiusEnabled) content.addView(infoPanel("No active music source", "Enable at least one catalogue to search and play tracks."), margin(0, 12, 0, 0))
        content.addView(infoPanel("Privacy", "Search and lyric queries are sent to the selected services. Availability depends on each provider."), margin(0, 12, 0, 0))
    }

    private fun renderStorageSettings() {
        val cacheBytes = directorySize(cacheDir) + (externalCacheDir?.let { directorySize(it) } ?: 0L)
        val appFilesBytes = directorySize(filesDir)
        content.addView(infoPanel("Storage overview", "Melodify keeps your favourites, recent tracks, playlists and settings on this phone. Clearing cache will not delete your library or settings."))
        content.addView(infoPanel("App cache", formatStorageSize(cacheBytes)), margin(0, 12, 0, 0))
        content.addView(infoPanel("Saved app data", formatStorageSize(appFilesBytes)), margin(0, 8, 0, 0))
        content.addView(actionButton("Clear temporary cache").apply {
            contentDescription = "Clear temporary cached files. Library and settings are kept."
            minimumHeight = dp(56)
            isFocusable = true
            setOnClickListener {
                android.app.AlertDialog.Builder(this@MainActivity)
                    .setTitle("Clear temporary cache?")
                    .setMessage("This removes temporary cached files only. Your favourites, playlists, settings and phone music will remain safe.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Clear cache") { _, _ ->
                        val cleared = runCatching {
                            cacheDir.listFiles()?.forEach { it.deleteRecursively() }
                            externalCacheDir?.listFiles()?.forEach { it.deleteRecursively() }
                            true
                        }.getOrDefault(false)
                        Toast.makeText(this@MainActivity, if (cleared) "Temporary cache cleared" else "Some cache files could not be removed", Toast.LENGTH_SHORT).show()
                        render("SETTINGS")
                    }.show()
            }
        }, margin(0, 12, 0, 0))
        content.addView(actionButton("Create library backup").apply {
            contentDescription = "Create a backup of favourites, playlists and settings"
            minimumHeight = dp(56)
            isFocusable = true
            setOnClickListener { createBackupFile() }
        }, margin(0, 10, 0, 0))
        content.addView(actionButton("Restore library backup").apply {
            contentDescription = "Restore favourites, playlists and settings from a backup file"
            minimumHeight = dp(56)
            isFocusable = true
            setOnClickListener { chooseBackupFile() }
        }, margin(0, 8, 0, 0))
        content.addView(infoPanel("Offline music", "Play music stored on your phone from Library. Melodify does not currently manage downloaded offline copies of streamed songs."), margin(0, 14, 0, 0))
    }

    private fun directorySize(directory: java.io.File?): Long {
        if (directory == null || !directory.exists()) return 0L
        return if (directory.isFile) directory.length() else directory.listFiles()?.sumOf { directorySize(it) } ?: 0L
    }

    private fun formatStorageSize(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(java.util.Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(java.util.Locale.US, "%.1f MB", mb)
        return String.format(java.util.Locale.US, "%.2f GB", mb / 1024.0)
    }

    private fun renderAppBehaviourSettings() {
        content.addView(infoPanel("App experience", "Control how Melodify opens and whether your screen stays awake while you use the app. Background music playback continues through the Android media service."))
        content.addView(actionButton(if (keepScreenAwake) "✓  Keep screen awake: ON" else "Keep screen awake: OFF").apply {
            contentDescription = "Keep screen awake, currently ${if (keepScreenAwake) "on" else "off"}"
            minimumHeight = dp(56)
            isFocusable = true
            setOnClickListener {
                keepScreenAwake = !keepScreenAwake
                getSharedPreferences("melodify_settings", MODE_PRIVATE).edit().putBoolean("keep_screen_awake", keepScreenAwake).apply()
                if (keepScreenAwake) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                render("SETTINGS")
            }
        }, margin(0, 12, 0, 0))
        content.addView(actionButton(if (openNowPlayingOnLaunch) "✓  Open player on launch: ON" else "Open player on launch: OFF").apply {
            contentDescription = "Open Now Playing when app launches, currently ${if (openNowPlayingOnLaunch) "on" else "off"}"
            minimumHeight = dp(56)
            isFocusable = true
            setOnClickListener {
                openNowPlayingOnLaunch = !openNowPlayingOnLaunch
                getSharedPreferences("melodify_settings", MODE_PRIVATE).edit().putBoolean("open_now_playing_on_launch", openNowPlayingOnLaunch).apply()
                render("SETTINGS")
            }
        }, margin(0, 10, 0, 0))
        val notificationsEnabled = getSystemService(android.app.NotificationManager::class.java).areNotificationsEnabled()
        content.addView(text("NOTIFICATIONS", 12f, accent, true), margin(0, 22, 0, 8))
        content.addView(infoPanel(
            if (notificationsEnabled) "Notifications enabled" else "Notifications blocked",
            if (notificationsEnabled) "Android currently allows Melodify notifications. Lock-screen visibility can still be controlled separately in system settings."
            else "Android currently blocks Melodify notifications. Enable them in system settings to see playback controls and track information."
        ))
        content.addView(actionButton("Open notification settings").apply {
            contentDescription = "Open Android notification settings for Melodify"
            minimumHeight = dp(56)
            isFocusable = true
            setOnClickListener {
                val settingsIntent = if (android.os.Build.VERSION.SDK_INT >= 26) {
                    Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName)
                } else {
                    Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.parse("package:$packageName"))
                }
                runCatching { startActivity(settingsIntent) }
                    .onFailure { Toast.makeText(this@MainActivity, "Unable to open notification settings", Toast.LENGTH_SHORT).show() }
            }
        }, margin(0, 10, 0, 0))
        content.addView(infoPanel("Background playback", "Music playback and lock-screen media controls remain managed by the foreground playback service. Android notification permission and lock-screen privacy settings can affect what is shown."), margin(0, 12, 0, 0))
    }

    private fun renderNowPlayingSettings() {
        content.addView(infoPanel("Player display", "Choose which live elements appear on the Now Playing screen. These preferences are saved on this device."))
        content.addView(actionButton(if (showVisualizer) "✓  Live frequency visualizer: ON" else "Live frequency visualizer: OFF").apply {
            setOnClickListener {
                showVisualizer = !showVisualizer
                getSharedPreferences("melodify_settings", MODE_PRIVATE).edit().putBoolean("show_visualizer", showVisualizer).apply()
                if (!showVisualizer) {
                    stopAudioVisualizer()
                    visualizerView = null
                }
                render("SETTINGS")
            }
        }, margin(0, 12, 0, 0))
        content.addView(actionButton(if (showLyrics) "✓  Lyrics panel: ON" else "Lyrics panel: OFF").apply {
            setOnClickListener {
                showLyrics = !showLyrics
                getSharedPreferences("melodify_settings", MODE_PRIVATE).edit().putBoolean("show_lyrics", showLyrics).apply()
                render("SETTINGS")
            }
        }, margin(0, 10, 0, 0))
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
            content.addView(actionButton(if (lyricsRomajiEnabled) "✓  Japanese kana to Romaji: ON" else "Japanese kana to Romaji: OFF").apply {
                contentDescription = "Transliterate Japanese hiragana and katakana lyrics into Romaji"
                setOnClickListener {
                    lyricsRomajiEnabled = !lyricsRomajiEnabled
                    getSharedPreferences("melodify_settings", MODE_PRIVATE).edit().putBoolean("lyrics_romaji_enabled", lyricsRomajiEnabled).apply()
                    render("SETTINGS")
                }
            }, margin(0, 12, 0, 0))
            content.addView(text("Converts kana in lyrics to Romaji; kanji readings may remain unchanged.", 12f, muted, false), margin(4, 4, 0, 8))
        }
        content.addView(text("LYRICS TIMING", 11f, accent, true), margin(0, 18, 0, 8))
        content.addView(text("Adjust synced lyrics if they appear early or late. Current offset: ${if (lyricsOffsetMs > 0) "+" else ""}${lyricsOffsetMs} ms", 13f, muted, false))
        val lyricsTimingRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        fun lyricsOffsetButton(label: String, delta: Long?, description: String) = actionButton(label).apply {
            contentDescription = description
            setOnClickListener {
                lyricsOffsetMs = if (delta == null) 0L else (lyricsOffsetMs + delta).coerceIn(-10000L, 10000L)
                getSharedPreferences("melodify_settings", MODE_PRIVATE).edit().putLong("lyrics_offset_ms", lyricsOffsetMs).apply()
                render("SETTINGS")
            }
        }
        lyricsTimingRow.addView(lyricsOffsetButton("−250 ms", -250L, "Move synced lyrics 250 milliseconds earlier"), LinearLayout.LayoutParams(0, dp(48), 1f).apply { rightMargin = dp(5) })
        lyricsTimingRow.addView(lyricsOffsetButton("Reset", null, "Reset lyrics timing offset"), LinearLayout.LayoutParams(0, dp(48), 0.8f))
        lyricsTimingRow.addView(lyricsOffsetButton("+250 ms", 250L, "Move synced lyrics 250 milliseconds later"), LinearLayout.LayoutParams(0, dp(48), 1f).apply { leftMargin = dp(5) })
        content.addView(lyricsTimingRow, margin(0, 8, 0, 0))
        content.addView(infoPanel("Progress and controls", "Track progress stays synchronised with playback. Transport controls remain icon-only, as requested."), margin(0, 16, 0, 0))
    }

    private fun saveEqNodes() {
        val array = JSONArray()
        eqNodes.forEach { node ->
            array.put(JSONObject().apply {
                put("frequency", node.frequency); put("gain", node.gain.toDouble())
                put("q", node.q.toDouble()); put("filter", node.filter); put("enabled", node.enabled)
            })
        }
        getSharedPreferences("melodify_settings", MODE_PRIVATE).edit()
            .putString("eq_parametric_nodes", array.toString()).apply()
        applyParametricEqToDevice()
        applyEqPreamp()
    }

    /**
     * ExoPlayer's app-volume stage can attenuate the signal but cannot provide
     * positive gain above 0 dB. Auto preamp therefore cuts by the largest
     * enabled EQ boost to leave headroom and avoid digital clipping.
     */
    private fun applyEqPreamp() {
        // Keep EQ headroom attenuation in the same output-gain calculation as app volume.
        // A separate player.volume assignment would be overwritten by applyAdvancedPlayerVolume().
        applyAdvancedPlayerVolume()
    }

    private fun syncEqNodesToDevice() {
        val eq = equalizer ?: return
        runCatching {
            val count = eq.numberOfBands.toInt().coerceIn(1, 32)
            val range = eq.bandLevelRange
            val oldNodes = eqNodes.toList()
            val detected = (0 until count).map { index ->
                val hz = (eq.getCenterFreq(index.toShort()).toInt() / 1000).coerceAtLeast(20)
                val existing = oldNodes.minByOrNull { kotlin.math.abs(kotlin.math.ln(it.frequency.toDouble() / hz.toDouble())) }
                EqNode(
                    frequency = hz,
                    gain = (existing?.gain ?: 0f).coerceIn(range[0] / 100f, range[1] / 100f),
                    q = existing?.q ?: 1.4f,
                    filter = "Peak",
                    enabled = existing?.enabled ?: true
                )
            }
            eqNodes.clear()
            eqNodes.addAll(detected)
            selectedEqNode = selectedEqNode.coerceIn(0, eqNodes.lastIndex)
            saveEqNodes()
        }.onFailure {
            Toast.makeText(this, "This device's equalizer is not available.", Toast.LENGTH_LONG).show()
        }
    }

    private fun applyParametricEqToDevice() {
        val eq = equalizer ?: return
        runCatching {
            val bandCount = eq.numberOfBands.toInt().coerceAtMost(eqNodes.size)
            val range = eq.bandLevelRange
            for (band in 0 until bandCount) {
                val node = eqNodes.getOrNull(band)
                val db = if (node != null && node.enabled) node.gain else 0f
                val level = (db * 100f).toInt().coerceIn(range[0].toInt(), range[1].toInt())
                eq.setBandLevel(band.toShort(), level.toShort())
            }
            eq.enabled = eqEnabled
        }
    }

    private fun renderAudioQualitySettings() {
        content.addView(actionButton("‹  Audio Lab").apply {
            setOnClickListener { audioQualityPage = false; render("SETTINGS") }
        }, margin(0, 0, 0, 14))
        content.addView(text("AUDIO QUALITY", 12f, accent, true))
        content.addView(text("Streaming & download preference", 26f, Color.WHITE, true), margin(0, 6, 0, 12))
        content.addView(infoPanel("Choose a target quality", "These are source-quality preferences, not an audio upscaler. A provider may offer a different bitrate or ignore the target; Melodify uses the best matching stream it actually provides. The Lossless option means highest available rendition and does not guarantee lossless audio."), margin(0, 0, 0, 12))
        val options = listOf("Auto · Best available", "Low · 128 kbps", "Medium · 256 kbps", "High · 320 kbps", "Lossless · If available")
        options.forEach { option ->
            content.addView(actionButton((if (audioQualityPreference == option) "✓  " else "") + option).apply {
                setOnClickListener {
                    audioQualityPreference = option
                    getSharedPreferences("melodify_settings", MODE_PRIVATE).edit()
                        .putString("audio_quality_preference", audioQualityPreference).apply()
                    render("SETTINGS")
                }
            }, margin(0, 0, 0, 8))
        }
        content.addView(infoPanel("Current global preference", audioQualityPreference), margin(0, 8, 0, 12))
        content.addView(text("PROVIDER OVERRIDES", 12f, muted, true), margin(0, 10, 0, 8))
        fun providerQuality(title: String, key: String, selected: String, save: (String) -> Unit) {
            content.addView(text(title, 15f, Color.WHITE, true), margin(0, 0, 0, 6))
            listOf("Use global", "Auto · Best available", "Low · 128 kbps", "Medium · 256 kbps", "High · 320 kbps", "Lossless · If available").forEach { value ->
                content.addView(actionButton((if (selected == value) "✓  " else "") + value).apply {
                    setOnClickListener {
                        save(value)
                        getSharedPreferences("melodify_settings", MODE_PRIVATE).edit().putString(key, value).apply()
                        render("SETTINGS")
                    }
                }, margin(0, 0, 0, 6))
            }
        }
        providerQuality("JioSaavn", "audio_quality_jiosaavn", audioQualityJioSaavn) { audioQualityJioSaavn = it }
        providerQuality("Audius", "audio_quality_audius", audioQualityAudius) { audioQualityAudius = it }
        content.addView(infoPanel("Provider limitation", "Provider-specific selection is saved separately for future source adapters. Current catalogue APIs may return only one stream URL; when they do, the provider's returned stream takes priority over this preference. No fake 320 kbps or lossless guarantee."), margin(0, 12, 0, 0))
    }

    private fun renderTransitionSettings() {
        content.addView(actionButton("‹  Audio Lab").apply {
            setOnClickListener { transitionPage = false; render("SETTINGS") }
        }, margin(0, 0, 0, 14))
        content.addView(text("TRANSITION", 12f, accent, true))
        content.addView(text("Smooth track changes", 26f, Color.WHITE, true), margin(0, 6, 0, 12))
        content.addView(infoPanel("Gapless playback", "When enabled, Melodify does not intentionally pause between queued tracks. Actual silence at track boundaries can still depend on the source files and streaming buffer."), margin(0, 0, 0, 12))
        content.addView(actionButton(if (gaplessEnabled) "Gapless playback  ·  ON" else "Gapless playback  ·  OFF").apply {
            setOnClickListener {
                gaplessEnabled = !gaplessEnabled
                exoPlayer?.setPauseAtEndOfMediaItems(!gaplessEnabled)
                getSharedPreferences("melodify_settings", MODE_PRIVATE).edit().putBoolean("gapless_playback", gaplessEnabled).apply()
                render("SETTINGS")
            }
        }, margin(0, 0, 0, 12))
        content.addView(infoPanel("Fade on pause / resume", "Smoothly fades the current player volume down before pausing and fades up after resuming. This is a transport fade, not a two-track crossfade."))
        content.addView(actionButton(if (fadeOnPauseResume) "Fade on pause / resume  ON" else "Fade on pause / resume  OFF").apply {
            setOnClickListener {
                fadeOnPauseResume = !fadeOnPauseResume
                getSharedPreferences("melodify_settings", MODE_PRIVATE).edit().putBoolean("transition_fade_pause", fadeOnPauseResume).apply()
                render("SETTINGS")
            }
        }, margin(0, 0, 0, 10))
        content.addView(text("Fade duration: $transitionFadeMs ms", 14f, Color.WHITE, true), margin(0, 4, 0, 2))
        content.addView(SeekBar(this).apply {
            max = 1400; progress = transitionFadeMs - 100
            setOnSeekBarChangeListener(object: SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(b: SeekBar?, v: Int, u: Boolean) { if (u) transitionFadeMs = v + 100 }
                override fun onStartTrackingTouch(b: SeekBar?) {}
                override fun onStopTrackingTouch(b: SeekBar?) {
                    getSharedPreferences("melodify_settings", MODE_PRIVATE).edit().putInt("transition_fade_ms", transitionFadeMs).apply()
                    render("SETTINGS")
                }
            })
        })
        content.addView(infoPanel("Track-to-track Crossfade", "Not active yet. True crossfade requires two overlapping player instances and stream preloading. Melodify will not show it as enabled until that playback path is implemented."))
    }

    private fun renderAudioLabSettings() {
        if (audioPassPage) {
            renderAudioPassSettings()
            return
        }
        if (audioQualityPage) { renderAudioQualitySettings(); return }
        if (transitionPage) { renderTransitionSettings(); return }
        if (audioEffectPage) { renderAudioEffectSettings(); return }
        content.addView(actionButton("Audio Quality  ›").apply {
            setOnClickListener { audioQualityPage = true; render("SETTINGS") }
        }, margin(0, 0, 0, 10))
        content.addView(actionButton("Transition  ›").apply {
            setOnClickListener { transitionPage = true; render("SETTINGS") }
        }, margin(0, 0, 0, 10))
        content.addView(actionButton("Audio Effect  ›").apply {
            setOnClickListener { audioEffectPage = true; render("SETTINGS") }
        }, margin(0, 0, 0, 10))
        content.addView(actionButton("Audio Pass  ›").apply {
            setOnClickListener { audioPassPage = true; render("SETTINGS") }
        }, margin(0, 0, 0, 14))
        val prefs = getSharedPreferences("melodify_settings", MODE_PRIVATE)
        content.addView(text("Equalizer", 27f, Color.WHITE, true), margin(0, 0, 0, 18))
        val toggle = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = rounded(panel, 24); setPadding(dp(18), dp(16), dp(16), dp(16))
        }
        toggle.addView(text("●", 20f, Color.WHITE, true), margin(0, 0, 14, 0))
        toggle.addView(text("Equalizer", 17f, Color.WHITE, true), LinearLayout.LayoutParams(0, -2, 1f))
        toggle.addView(actionButton(if (eqEnabled) "ON" else "OFF").apply {
            setOnClickListener {
                eqEnabled = !eqEnabled
                prefs.edit().putBoolean("eq_enabled", eqEnabled).apply()
                val sessionId = exoPlayer?.audioSessionId ?: 0
                if (sessionId > 0) attachAudioEffects(sessionId)
                applyEqPreamp()
                render("SETTINGS")
            }
        }, LinearLayout.LayoutParams(dp(82), dp(48)))
        content.addView(toggle, margin(0, 0, 0, 14))

        val tabStrip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; background = rounded(panel, 30)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        listOf("Graph", "Bands", "AutoEQ").forEach { name ->
            tabStrip.addView(actionButton(name).apply {
                background = rounded(if (eqEditorTab == name) Color.WHITE else panel, 26)
                setTextColor(if (eqEditorTab == name) Color.BLACK else Color.WHITE)
                setOnClickListener { eqEditorTab = name; render("SETTINGS") }
            }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(4) })
        }
        content.addView(tabStrip, margin(0, 0, 0, 24))

        val presetHeader = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        presetHeader.addView(text("PRESETS", 12f, muted, true), LinearLayout.LayoutParams(0, -2, 1f))
        presetHeader.addView(actionButton("↻ Reset").apply { setOnClickListener {
            eqNodes.forEach { it.gain = 0f; it.enabled = true; it.filter = "Peak"; it.q = 1.4f }
            eqPreset = "Flat"; saveEqNodes(); render("SETTINGS")
        } }, LinearLayout.LayoutParams(-2, dp(40)))
        presetHeader.addView(actionButton("+ Save").apply { setOnClickListener {
            val name = EditText(this@MainActivity).apply { hint = "Preset name"; setSingleLine(); setPadding(dp(14), dp(8), dp(14), dp(8)) }
            android.app.AlertDialog.Builder(this@MainActivity).setTitle("Save EQ preset").setView(name)
                .setNegativeButton("Cancel", null).setPositiveButton("Save") { _, _ ->
                    val n = name.text.toString().trim().take(28)
                    if (n.isBlank()) {
                        Toast.makeText(this@MainActivity, "Enter a preset name", Toast.LENGTH_SHORT).show()
                    } else {
                        val json = JSONArray(prefs.getString("eq_saved_presets", "[]") ?: "[]")
                        val updated = JSONArray()
                        for (index in 0 until json.length()) {
                            val item = json.optJSONObject(index) ?: continue
                            if (!item.optString("name").equals(n, ignoreCase = true)) updated.put(item)
                        }
                        if (updated.length() >= 20) {
                            Toast.makeText(this@MainActivity, "You can save up to 20 custom presets", Toast.LENGTH_LONG).show()
                        } else {
                            updated.put(JSONObject().put("name", n).put("nodes", JSONArray(prefs.getString("eq_parametric_nodes", "[]") ?: "[]")))
                            prefs.edit().putString("eq_saved_presets", updated.toString()).apply()
                            Toast.makeText(this@MainActivity, "Preset saved", Toast.LENGTH_SHORT).show()
                            render("SETTINGS")
                        }
                    }
                }.show()
        } }, LinearLayout.LayoutParams(-2, dp(40)))
        content.addView(presetHeader)
        val presetNames = listOf("Flat", "Acoustic", "Bass Booster", "Bass Reducer")
        val presetStrip = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        presetNames.forEach { name ->
            presetStrip.addView(actionButton(name).apply {
                setOnClickListener {
                    val gains = when(name) {
                        "Acoustic" -> listOf(2f, 1f, 1f, 2f, 3f, 2f, 1f, 2f, 2f, 1f)
                        "Bass Booster" -> listOf(5f, 6f, 5f, 3f, 1f, 0f, 0f, 0f, 0f, 0f)
                        "Bass Reducer" -> listOf(-5f, -5f, -3f, -1f, 0f, 0f, 0f, 0f, 0f, 0f)
                        else -> List(10) { 0f }
                    }
                    eqNodes.forEachIndexed { i, node -> node.gain = gains[i] }
                    eqPreset = name; saveEqNodes(); render("SETTINGS")
                }
            }, LinearLayout.LayoutParams(-2, dp(42)).apply { marginEnd = dp(8) })
        }
        content.addView(android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false; addView(presetStrip)
        }, margin(0, 4, 0, 14))
        renderSavedEqPresets(prefs)

        when (eqEditorTab) {
            "Graph" -> {
                content.addView(text("GRAPH EDITOR", 12f, muted, true), margin(0, 0, 0, 10))
                val graphCard = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; background = rounded(panel, 24)
                    setPadding(dp(16), dp(16), dp(16), dp(16))
                }
                val graphTitle = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                graphTitle.addView(text("FREQUENCY RESPONSE", 12f, muted, true), LinearLayout.LayoutParams(0, -2, 1f))
                graphTitle.addView(text("${eqNodes[selectedEqNode].frequency}Hz ${if(eqNodes[selectedEqNode].gain>=0) "+" else ""}${"%.1f".format(eqNodes[selectedEqNode].gain)} dB", 12f, 0xFFFF80A8.toInt(), true))
                graphCard.addView(graphTitle)
                graphCard.addView(EqGraphView(this), LinearLayout.LayoutParams(-1, dp(300)))
                content.addView(graphCard, margin(0, 0, 0, 18))
                renderSelectedEqNode()
            }
            "Bands" -> {
                content.addView(text("FREQUENCY BANDS", 12f, muted, true), margin(0, 0, 0, 10))
                val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                eqNodes.forEachIndexed { i, node ->
                    chips.addView(actionButton("${node.frequency}Hz").apply {
                        setOnClickListener { selectedEqNode = i; render("SETTINGS") }
                    }, LinearLayout.LayoutParams(-2, dp(42)).apply { marginEnd = dp(6) })
                }
                content.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chips) })
                renderSelectedEqNode()
            }
            "AutoEQ" -> {
                content.addView(infoPanel("AutoEQ", "Select a built-in sound profile. Headphone-model measurements and automatic device matching are not yet connected."))
                listOf("Balanced", "Bass Focus", "Vocal Clarity", "Bright").forEach { profile ->
                    content.addView(actionButton(profile).apply { setOnClickListener {
                        val gains = when(profile) {
                            "Bass Focus" -> listOf(5f, 5f, 4f, 2f, 0f, 0f, 0f, 0f, 0f, 0f)
                            "Vocal Clarity" -> listOf(-1f, 0f, 1f, 2f, 4f, 4f, 2f, 1f, 0f, 0f)
                            "Bright" -> listOf(0f, 0f, 0f, 0f, 0f, 1f, 2f, 4f, 5f, 4f)
                            else -> List(10) { 0f }
                        }
                        eqNodes.forEachIndexed { i, node -> node.gain = gains[i] }
                        saveEqNodes(); render("SETTINGS")
                    } }, margin(0, 8, 0, 0))
                }
            }
        }
        content.addView(text("OUTPUT", 12f, muted, true), margin(0, 20, 0, 8))
        content.addView(text("Preamp attenuation  ${eqPreamp} dB", 15f, Color.WHITE, true))
        content.addView(SeekBar(this).apply {
            max = 120; progress = (eqPreamp + 12) * 10
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                    if (fromUser) eqPreamp = (value / 10 - 12).coerceIn(-12, 0)
                }
                override fun onStartTrackingTouch(bar: SeekBar?) {}
                override fun onStopTrackingTouch(bar: SeekBar?) {
                    prefs.edit().putInt("eq_preamp", eqPreamp).apply()
                    applyEqPreamp()
                    render("SETTINGS")
                }
            })
        }, LinearLayout.LayoutParams(-1, dp(40)))
        content.addView(text("Auto preamp reduces output by the strongest active EQ boost. Manual attenuation is applied in the player; positive gain is not offered because the Android player volume stage cannot amplify above 0 dB.", 11f, muted, false), margin(0, 0, 0, 8))
        content.addView(actionButton(if (autoPreampEnabled) "Auto preamp  ON" else "Auto preamp  OFF").apply {
            setOnClickListener {
                autoPreampEnabled = !autoPreampEnabled
                prefs.edit().putBoolean("eq_auto_preamp", autoPreampEnabled).apply()
                applyEqPreamp()
                render("SETTINGS")
            }
        })
    }

    private fun renderSelectedEqNode() {
        val node = eqNodes[selectedEqNode.coerceIn(0, eqNodes.lastIndex)]
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = rounded(panel, 24)
            setPadding(dp(18), dp(18), dp(18), dp(18))
        }
        val heading = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        heading.addView(text("${node.frequency}Hz node\n${node.filter} · Q ${"%.2f".format(node.q)} · ${"%.1f".format(node.gain)} dB", 16f, Color.WHITE, true),
            LinearLayout.LayoutParams(0, -2, 1f))
        heading.addView(actionButton(if(node.enabled) "ON" else "OFF").apply {
            setOnClickListener { node.enabled = !node.enabled; saveEqNodes(); render("SETTINGS") }
        })
        card.addView(heading)
        val filterRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("Low shelf", "Peak", "High shelf").forEach { type ->
            filterRow.addView(actionButton(type).apply {
                isEnabled = type == "Peak"
                alpha = if (isEnabled) 1f else 0.38f
                background = rounded(if(node.filter.equals(type, true)) Color.LTGRAY else Color.BLACK, 12)
                setTextColor(Color.WHITE)
                setOnClickListener { node.filter = type; saveEqNodes(); render("SETTINGS") }
            }, LinearLayout.LayoutParams(0, dp(54), 1f).apply { marginEnd = dp(5) })
        }
        card.addView(filterRow, margin(0, 16, 0, 8))
        card.addView(text("This Android audio effect supports Peak gain bands only. Shelf filters and Q control need a compatible parametric DSP engine.", 11f, muted, false), margin(0, 0, 0, 10))
        fun addNodeSlider(title: String, valueText: String, max: Int, progress: Int, update: (Int) -> Unit) {
            card.addView(text("$title                                      $valueText", 13f, Color.WHITE, true), margin(0, 10, 0, 3))
            card.addView(SeekBar(this).apply {
                this.max = max; this.progress = progress
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) { if(fromUser) { update(value); saveEqNodes() } }
                    override fun onStartTrackingTouch(bar: SeekBar?) {}
                    override fun onStopTrackingTouch(bar: SeekBar?) { render("SETTINGS") }
                })
            }, LinearLayout.LayoutParams(-1, dp(38)))
        }
        addNodeSlider("GAIN", "${"%.1f".format(node.gain)} dB", 240, ((node.gain + 12f) * 10).toInt()) { node.gain = it / 10f - 12f }
        addNodeSlider("FREQUENCY", "${node.frequency} Hz", 1998, node.frequency - 20) { node.frequency = it + 20 }
        card.addView(text("Q  •  Not supported by this device's Android Equalizer", 12f, muted, false), margin(0, 10, 0, 3))
        card.addView(actionButton("Remove node").apply {
            setTextColor(0xFFFF807A.toInt())
            setOnClickListener {
                if (eqNodes.size > 1) { eqNodes.removeAt(selectedEqNode); selectedEqNode = (selectedEqNode - 1).coerceAtLeast(0); saveEqNodes(); render("SETTINGS") }
            }
        }, margin(0, 16, 0, 0))
        content.addView(card)
    }

    private inner class EqGraphView(context: android.content.Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private fun xFor(freq: Int, left: Float, right: Float): Float {
            val fraction = (kotlin.math.ln(freq.toDouble() / 20.0) / kotlin.math.ln(20000.0 / 20.0)).toFloat()
            return left + fraction * (right - left)
        }
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val left = dp(34).toFloat(); val right = width - dp(12).toFloat()
            val top = dp(24).toFloat(); val bottom = height - dp(34).toFloat()
            paint.color = 0xFF303036.toInt(); paint.strokeWidth = dp(1).toFloat()
            val ticks = intArrayOf(20, 50, 100, 200, 500, 1000, 2000, 5000, 10000, 20000)
            ticks.forEach { hz ->
                val x = xFor(hz, left, right); canvas.drawLine(x, top, x, bottom, paint)
                paint.color = 0xFF8C8994.toInt(); paint.textSize = sp(10f); canvas.drawText(if(hz>=1000) "${hz/1000}k" else "$hz", x-dp(8), height-dp(10).toFloat(), paint); paint.color = 0xFF303036.toInt()
            }
            for (db in -12..12 step 6) {
                val y = bottom - (db + 12) / 24f * (bottom - top)
                canvas.drawLine(left, y, right, y, paint)
                paint.color = 0xFF8C8994.toInt(); paint.textSize = sp(10f); canvas.drawText(if(db>0) "+$db" else "$db", 0f, y+dp(4), paint); paint.color = 0xFF303036.toInt()
            }
            val path = Path()
            val samples = 160
            for (step in 0..samples) {
                val x = left + (right-left)*step/samples
                val freq = 20.0 * Math.pow(1000.0, step.toDouble()/samples)
                var response = 0.0
                eqNodes.filter { it.enabled }.forEach { node ->
                    val distance = kotlin.math.ln(freq / node.frequency.toDouble())
                    val widthFactor = (1.0 / node.q.coerceAtLeast(0.1f)).coerceIn(0.1, 5.0)
                    val influence = Math.exp(-(distance*distance)/(2.0*widthFactor*widthFactor))
                    response += node.gain * influence
                }
                val y = bottom - ((response.coerceIn(-12.0,12.0)+12.0)/24.0).toFloat()*(bottom-top)
                if(step==0) path.moveTo(x,y) else path.lineTo(x,y)
            }
            paint.color = 0xFFFFFFFF.toInt(); paint.style = Paint.Style.STROKE; paint.strokeWidth = dp(3).toFloat(); canvas.drawPath(path,paint); paint.style=Paint.Style.FILL
            eqNodes.forEachIndexed { i,node ->
                val x=xFor(node.frequency,left,right); val y=bottom-(node.gain.coerceIn(-12f,12f)+12f)/24f*(bottom-top)
                paint.color=if(i==selectedEqNode) 0xFFFF80A8.toInt() else intArrayOf(0xFFFF80A8.toInt(),0xFFFFAA69.toInt(),0xFFF4D45D.toInt(),0xFF83D88C.toInt(),0xFF5AD3C2.toInt(),0xFF65B8F2.toInt(),0xFF8297F7.toInt(),0xFFB58AF2.toInt(),0xFFD47BE8.toInt(),0xFFF16D73.toInt())[i%10]
                canvas.drawCircle(x,y,dp(if(i==selectedEqNode) 10 else 7).toFloat(),paint)
                paint.color=Color.BLACK; canvas.drawCircle(x,y,dp(3).toFloat(),paint)
            }
        }
        override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
            val left=dp(34).toFloat(); val right=width-dp(12).toFloat(); val top=dp(24).toFloat(); val bottom=height-dp(34).toFloat()
            when(event.action) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    selectedEqNode=eqNodes.indices.minByOrNull { i ->
                        val x=xFor(eqNodes[i].frequency,left,right); val y=bottom-(eqNodes[i].gain+12f)/24f*(bottom-top)
                        kotlin.math.hypot((event.x-x).toDouble(),(event.y-y).toDouble())
                    } ?: 0
                    parent?.requestDisallowInterceptTouchEvent(true); invalidate(); return true
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val node=eqNodes[selectedEqNode]
                    node.gain=((bottom-event.y)/(bottom-top)*24f-12f).coerceIn(-12f,12f)
                    val fraction=((event.x-left)/(right-left)).coerceIn(0f,1f)
                    node.frequency=(20.0*Math.pow(1000.0,fraction.toDouble())).toInt().coerceIn(20,20000)
                    invalidate(); return true
                }
                android.view.MotionEvent.ACTION_UP -> { saveEqNodes(); render("SETTINGS"); return true }
            }
            return true
        }
        private fun sp(value: Float) = value * resources.displayMetrics.scaledDensity
    }

    private fun renderAudioPassSettings() {
        content.addView(actionButton("‹  Back to Audio Lab").apply {
            setOnClickListener { audioPassPage = false; render("SETTINGS") }
        }, margin(0, 0, 0, 14))
        content.addView(text("AUDIO PASS", 13f, accent, true))
        content.addView(text("Hi-Res Audio Output", 25f, Color.WHITE, true), margin(0, 6, 0, 18))

        val audioManager = getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
        val outputs = runCatching {
            audioManager.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS).filter { it.isSink }
        }.getOrDefault(emptyList())
        val usbDac = outputs.firstOrNull {
            it.type == android.media.AudioDeviceInfo.TYPE_USB_DEVICE ||
            it.type == android.media.AudioDeviceInfo.TYPE_USB_HEADSET
        }
        val wired = outputs.firstOrNull {
            it.type == android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
            it.type == android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET
        }
        val activeCandidate = usbDac ?: wired ?: outputs.firstOrNull()
        val rates = activeCandidate?.sampleRates?.filter { it > 0 }?.distinct()?.sorted().orEmpty()
        val encodings = activeCandidate?.encodings?.toSet().orEmpty()
        val outputSummary = outputs.map { device ->
            val kind = when (device.type) {
                android.media.AudioDeviceInfo.TYPE_USB_DEVICE, android.media.AudioDeviceInfo.TYPE_USB_HEADSET -> "USB"
                android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES, android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired"
                android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, android.media.AudioDeviceInfo.TYPE_BLE_HEADSET, android.media.AudioDeviceInfo.TYPE_BLE_SPEAKER -> "Bluetooth"
                android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Phone speaker"
                android.media.AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "Earpiece"
                else -> "Audio output"
            }
            val name = device.productName?.toString()?.takeIf { it.isNotBlank() } ?: kind
            val deviceRates = device.sampleRates?.filter { it > 0 }?.distinct()?.sorted().orEmpty()
            "$kind · $name" + if (deviceRates.isNotEmpty()) " · " + deviceRates.joinToString("/") { "${it / 1000} kHz" } else ""
        }.distinct()
        val supportsPcm32 = android.media.AudioFormat.ENCODING_PCM_32BIT in encodings ||
            android.media.AudioFormat.ENCODING_PCM_FLOAT in encodings
        val rateText = if (rates.isNotEmpty()) rates.joinToString(" / ") { "${it / 1000} kHz" } else "Not reported by Android"
        val encodingText = encodings.mapNotNull { encoding ->
            when (encoding) {
                android.media.AudioFormat.ENCODING_PCM_8BIT -> "PCM 8-bit"
                android.media.AudioFormat.ENCODING_PCM_16BIT -> "PCM 16-bit"
                android.media.AudioFormat.ENCODING_PCM_24BIT_PACKED -> "PCM 24-bit"
                android.media.AudioFormat.ENCODING_PCM_32BIT -> "PCM 32-bit"
                android.media.AudioFormat.ENCODING_PCM_FLOAT -> "32-bit float"
                else -> null
            }
        }.distinct().joinToString(" / ").ifBlank { "Not reported by Android" }
        val deviceName = activeCandidate?.productName?.toString()?.takeIf { it.isNotBlank() }
        val deviceText = when {
            usbDac != null -> "USB audio device detected" + (deviceName?.let { " · $it" } ?: "")
            wired != null -> "Wired headphones detected · DAC capability not confirmed" + (deviceName?.let { " · $it" } ?: "")
            else -> "Not connected\nPlug in a USB DAC / connect your headphones."
        }
        content.addView(infoPanel("STATUS", deviceText))
        content.addView(infoPanel("Connected outputs", outputSummary.takeIf { it.isNotEmpty() }?.joinToString("\n") ?: "No external audio output reported by Android."), margin(0, 8, 0, 0))
        content.addView(actionButton("↻ Refresh output detection").apply {
            setOnClickListener { render("SETTINGS") }
        }, margin(0, 8, 0, 0))
        content.addView(text("OUTPUT CAPABILITIES", 12f, muted, true), margin(0, 20, 0, 8))
        content.addView(infoPanel("Currently playing source format", activeSourceFormat), margin(0, 0, 0, 8))
        content.addView(infoPanel("Reported sample rates", rateText), margin(0, 0, 0, 8))
        content.addView(infoPanel("Reported PCM formats", encodingText), margin(0, 0, 0, 8))
        content.addView(infoPanel("32-bit PCM support", if (supportsPcm32) "Device reports PCM 32-bit / float support" else "Not reported by the connected output"), margin(0, 0, 0, 8))
        content.addView(text("OPTIONS", 12f, muted, true), margin(0, 18, 0, 8))

        fun option(label: String, key: String, defaultValue: Boolean, detail: String, supported: Boolean) {
            val prefs = getSharedPreferences("melodify_settings", MODE_PRIVATE)
            val enabled = prefs.getBoolean(key, defaultValue) && supported
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded(panel, 16)
                setPadding(dp(14), dp(12), dp(14), dp(12))
                alpha = if (supported) 1f else 0.55f
            }
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            line.addView(text(label, 15f, Color.WHITE, true), LinearLayout.LayoutParams(0, -2, 1f))
            line.addView(android.widget.Switch(this).apply {
                isChecked = enabled
                isEnabled = supported
                setOnCheckedChangeListener { _, checked ->
                    prefs.edit().putBoolean(key, checked).apply()
                }
            })
            row.addView(line)
            row.addView(text(detail, 11f, muted, false), margin(0, 5, 0, 0))
            content.addView(row, margin(0, 6, 0, 0))
        }

        // Android routes media automatically. The switch records the user's preference;
        // it cannot force a route outside the platform's audio policy.
        option("Prefer USB DAC when connected", "pass_use_dac", true,
            if (usbDac != null) "USB output detected. Android manages the actual media route; this preference is saved by Melodify." else "Connect a USB audio device. This page refreshes automatically when an output is connected.", usbDac != null)
        option("32-bit float output", "pass_hires_32", false,
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.LOLLIPOP)
                "Requests ExoPlayer 32-bit float PCM output where possible. Takes effect when the player is created again; Android may fall back if unsupported."
            else "Unavailable on this Android version.", android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.LOLLIPOP)
        option("Exclusive mode", "pass_exclusive", false,
            "Disabled: this player uses Android's shared ExoPlayer audio output; exclusive USB output is not implemented.", false)
        option("Melodify own Hi-Fi resampler", "pass_hifi_resampler", false,
            "Disabled until a dedicated resampling audio processor is integrated into the playback pipeline.", false)
        option("Bit-perfect passthrough", "pass_bitperfect", false,
            "Disabled: shared Android mixer processing prevents a bit-perfect guarantee.", false)
        content.addView(infoPanel("Android-managed routing", "The app can inspect output capabilities, but Android AudioPolicy chooses the active route. This page does not claim to force a DAC or bypass the shared mixer."))
        content.addView(infoPanel("Current playback path", "Melodify currently plays through ExoPlayer and Android's shared audio path. Output capabilities refresh when a device is connected or removed. USB routing remains controlled by Android; unsupported exclusive and bit-perfect modes are not active."), margin(0, 14, 0, 0))
    }

    private fun renderPlaybackSettings() {
        content.addView(infoPanel("Audio quality", "The stream plays at the quality supplied by its music source."))
        content.addView(text(if (gaplessEnabled) "Gapless playback: ON" else "Gapless playback: OFF", 12f, accent, true), margin(0, 18, 0, 6))
        content.addView(actionButton(if (gaplessEnabled) "Turn gapless playback off" else "Turn gapless playback on").apply {
            setOnClickListener {
                gaplessEnabled = !gaplessEnabled
                exoPlayer?.setPauseAtEndOfMediaItems(!gaplessEnabled)
                getSharedPreferences("melodify_settings", MODE_PRIVATE).edit().putBoolean("gapless_playback", gaplessEnabled).apply()
                render("SETTINGS")
            }
        })
        val sleepEnd = PlaybackNotificationService.sleepTimerEndAtMillis
        val sleepEndOfTrack = PlaybackNotificationService.sleepTimerEndOfTrack
        val sleepActive = sleepEndOfTrack || sleepEnd > System.currentTimeMillis()
        val sleepRemaining = if (sleepEnd > System.currentTimeMillis()) ((sleepEnd - System.currentTimeMillis() + 59_999L) / 60_000L).toInt() else 0
        content.addView(text("SLEEP TIMER", 12f, accent, true), margin(0, 22, 0, 8))
        content.addView(infoPanel(if (sleepEndOfTrack) "End-of-track timer active" else if (sleepActive) "Timer active" else "Music stops automatically", if (sleepEndOfTrack) "Playback will stop when the current track finishes." else if (sleepActive) "Playback will pause in about $sleepRemaining minute(s)." else "Choose a duration or stop at the end of the current track."))
        content.addView(actionButton("Set sleep timer").apply { setOnClickListener { showSleepTimerOptions() } }, margin(0, 10, 0, 0))
        if (sleepActive) content.addView(actionButton("Cancel sleep timer").apply {
            setOnClickListener {
                startService(Intent(this@MainActivity, PlaybackNotificationService::class.java).setAction(PlaybackNotificationService.ACTION_CANCEL_SLEEP_TIMER))
                render("SETTINGS")
            }
        }, margin(0, 8, 0, 0))
        content.addView(text("PLAYBACK CONTROLS", 12f, accent, true), margin(0, 22, 0, 8))
        content.addView(actionButton("Playback speed  ·  ${playbackSpeed}x").apply {
            setOnClickListener { showPlaybackSpeedOptions() }
        }, margin(0, 0, 0, 8))
        content.addView(actionButton(if (shuffleEnabled) "✓  Shuffle: ON" else "Shuffle: OFF").apply {
            setOnClickListener {
                shuffleEnabled = !shuffleEnabled
                exoPlayer?.shuffleModeEnabled = shuffleEnabled
                getSharedPreferences("melodify_settings", MODE_PRIVATE).edit().putBoolean("shuffle_enabled", shuffleEnabled).apply()
                render("SETTINGS")
            }
        }, margin(0, 0, 0, 8))
        content.addView(actionButton("Repeat  ·  ${when (repeatMode) { Player.REPEAT_MODE_ONE -> "One"; Player.REPEAT_MODE_ALL -> "All"; else -> "Off" }}").apply {
            setOnClickListener {
                repeatMode = when (repeatMode) {
                    Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                    Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                    else -> Player.REPEAT_MODE_OFF
                }
                exoPlayer?.repeatMode = repeatMode
                getSharedPreferences("melodify_settings", MODE_PRIVATE).edit().putInt("repeat_mode", repeatMode).apply()
                render("SETTINGS")
            }
        }, margin(0, 0, 0, 8))
    }

    private fun renderCustomisationSettings() {
        content.addView(text("THEMES & COLOURS", 12f, accent, true))
        content.addView(infoPanel("Personalise Melodify", "Choose the look, colours and text size that feel right. Your appearance preferences stay saved on this device."), margin(0, 0, 0, 12))
        content.addView(infoPanel("Royal Touch", "Black surfaces with warm antique-gold highlights and elegant player details. Apply it across the Melodify interface whenever you want."), margin(0, 0, 0, 10))
        content.addView(actionButton(if (themePreset == "Royal Touch") "✓  Royal Touch · Applied" else "Apply Royal Touch Theme").apply {
            setOnClickListener {
                themePreset = "Royal Touch"
                lightTheme = false
                accentIndex = 3
                dynamicThemeEnabled = false
                getSharedPreferences("melodify_settings", MODE_PRIVATE).edit()
                    .putString("theme_preset", themePreset)
                    .putBoolean("light_theme", false)
                    .putInt("accent_index", 3)
                    .putBoolean("dynamic_theme", false)
                    .apply()
                applyPalette()
                Toast.makeText(this@MainActivity, "Royal Touch theme applied", Toast.LENGTH_SHORT).show()
                render("SETTINGS")
            }
        }, margin(0, 0, 0, 16))
        content.addView(infoPanel("Appearance controls", "Switch between light and dark mode, use album-matched colours or choose a manual accent."))
        content.addView(actionButton(if (lightTheme) "Switch to Dark Theme" else "Switch to Light Theme").apply {
            setOnClickListener {
                lightTheme = !lightTheme
                getSharedPreferences("melodify_settings", MODE_PRIVATE).edit().putBoolean("light_theme", lightTheme).apply()
                applyPalette()
                render("SETTINGS")
            }
        }, margin(0, 12, 0, 0))
        content.addView(actionButton(if (dynamicThemeEnabled) "✓ Dynamic album-colour theme" else "Dynamic album-colour theme").apply {
            setOnClickListener {
                dynamicThemeEnabled = !dynamicThemeEnabled
                getSharedPreferences("melodify_settings", MODE_PRIVATE).edit().putBoolean("dynamic_theme", dynamicThemeEnabled).apply()
                Toast.makeText(this@MainActivity, if (dynamicThemeEnabled) "Album colour theme enabled" else "Manual accent theme enabled", Toast.LENGTH_SHORT).show()
                render("SETTINGS")
            }
        }, margin(0, 10, 0, 0))
        content.addView(actionButton("Choose Accent Colour").apply {
            setOnClickListener {
                val names = arrayOf("Violet", "Teal", "Rose", "Amber")
                android.app.AlertDialog.Builder(this@MainActivity)
                    .setTitle("Accent colour")
                    .setSingleChoiceItems(names, accentIndex) { dialog, which ->
                        accentIndex = which
                        getSharedPreferences("melodify_settings", MODE_PRIVATE).edit().putInt("accent_index", accentIndex).apply()
                        applyPalette()
                        dialog.dismiss()
                        render("SETTINGS")
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }, margin(0, 10, 0, 0))
        content.addView(actionButton("Reset appearance").apply {
            setOnClickListener {
                android.app.AlertDialog.Builder(this@MainActivity)
                    .setTitle("Reset appearance?")
                    .setMessage("Restore Dark theme, Violet accent, Normal text size and turn off dynamic album colours?")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Reset") { _, _ ->
                        lightTheme = false
                        themePreset = "Royal Touch"
                        dynamicThemeEnabled = false
                        accentIndex = 3
                        fontSizePreference = "Normal"
                        uiFontScale = 1.0f
                        getSharedPreferences("melodify_settings", MODE_PRIVATE).edit()
                            .putBoolean("light_theme", false)
                            .putString("theme_preset", "Royal Touch")
                            .putBoolean("dynamic_theme", false)
                            .putInt("accent_index", 3)
                            .putString("font_size_preference", "Normal")
                            .apply()
                        applyPalette()
                        render("SETTINGS")
                    }
                    .show()
            }
        }, margin(0, 10, 0, 0))
        content.addView(text("FONT SIZE", 12f, accent, true), margin(0, 22, 0, 8))
        content.addView(infoPanel("Text appearance", "Change the size of most Melodify headings, descriptions and buttons. This setting is saved on this phone."), margin(0, 0, 0, 10))
        listOf("Small", "Normal", "Large").forEach { option ->
            content.addView(actionButton((if (fontSizePreference == option) "✓  " else "") + option).apply {
                setOnClickListener {
                    fontSizePreference = option
                    uiFontScale = when (option) { "Small" -> 0.90f; "Large" -> 1.12f; else -> 1.0f }
                    getSharedPreferences("melodify_settings", MODE_PRIVATE).edit().putString("font_size_preference", option).apply()
                    render("SETTINGS")
                }
            }, margin(0, 0, 0, 8))
        }
        content.addView(text("Preview · Feel every beat.", 16f, Color.WHITE, true), margin(0, 8, 0, 0))
        content.addView(text("NOW PLAYING PLAYER", 12f, accent, true), margin(0, 22, 0, 8))
        content.addView(infoPanel("Player layout", "Choose how large the album artwork appears on the Now Playing screen."), margin(0, 0, 0, 8))
        listOf("Compact", "Classic", "Immersive").forEach { option ->
            content.addView(actionButton((if (playerLayoutPreference == option) "✓  " else "") + option).apply {
                setOnClickListener {
                    playerLayoutPreference = option
                    getSharedPreferences("melodify_settings", MODE_PRIVATE).edit().putString("player_layout", option).apply()
                    Toast.makeText(this@MainActivity, "$option player layout saved", Toast.LENGTH_SHORT).show()
                    render("SETTINGS")
                }
            }, margin(0, 0, 0, 7))
        }
        content.addView(text("PLAYER ANIMATION", 12f, accent, true), margin(0, 18, 0, 8))
        content.addView(actionButton(if (showVisualizer) "✓  Audio visualizer animation: ON" else "Audio visualizer animation: OFF").apply {
            setOnClickListener {
                showVisualizer = !showVisualizer
                getSharedPreferences("melodify_settings", MODE_PRIVATE).edit().putBoolean("show_visualizer", showVisualizer).apply()
                if (!showVisualizer) stopAudioVisualizer()
                Toast.makeText(this@MainActivity, if (showVisualizer) "Visualizer animation enabled" else "Visualizer animation disabled", Toast.LENGTH_SHORT).show()
                render("SETTINGS")
            }
        }, margin(0, 0, 0, 8))
        content.addView(infoPanel("Changes are saved", "Your player layout and visualizer choice are included in device settings and backup."), margin(0, 8, 0, 0))
    }

    private fun applyDynamicAccent(bitmap: Bitmap) {
        if (!dynamicThemeEnabled || bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return
        val sample = bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)
        val red = (Color.red(sample) * 0.82f + 168f * 0.18f).toInt().coerceIn(0, 255)
        val green = (Color.green(sample) * 0.82f + 117f * 0.18f).toInt().coerceIn(0, 255)
        val blue = (Color.blue(sample) * 0.82f + 255f * 0.18f).toInt().coerceIn(0, 255)
        accent = Color.rgb(red, green, blue)
        if (::page.isInitialized) {
            window.statusBarColor = bg
            window.navigationBarColor = bg
        }
    }

    private fun showCustomEqualizer() {
        val names = arrayOf("Sub bass", "Bass", "Mid", "Presence", "Treble")
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), dp(8))
        }
        names.forEachIndexed { index, name ->
            val label = text("$name  ${customEqLevels[index]} dB", 12f, muted, true)
            controls.addView(label, margin(0, 8, 0, 2))
            controls.addView(SeekBar(this).apply {
                max = 12
                progress = (customEqLevels[index] + 6).coerceIn(0, 12)
                progressTintList = android.content.res.ColorStateList.valueOf(accent)
                thumbTintList = android.content.res.ColorStateList.valueOf(accent)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                        if (fromUser) {
                            customEqLevels[index] = value - 6
                            label.text = "$name  ${customEqLevels[index]} dB"
                        }
                    }
                    override fun onStartTrackingTouch(bar: SeekBar?) {}
                    override fun onStopTrackingTouch(bar: SeekBar?) {}
                })
            }, LinearLayout.LayoutParams(-1, dp(38)))
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Custom equalizer")
            .setView(controls)
            .setNegativeButton("Cancel", null)
            .setNeutralButton("Reset") { _, _ ->
                customEqLevels = intArrayOf(0, 0, 0, 0, 0)
                eqPreset = "Flat"
                applyEqualizerPreset()
                getSharedPreferences("melodify_settings", MODE_PRIVATE).edit().putString("eq_custom_levels", "0,0,0,0,0").putString("eq_preset", eqPreset).apply()
                render("SETTINGS")
            }
            .setPositiveButton("Apply") { _, _ ->
                eqPreset = "Custom"
                applyEqualizerPreset()
                getSharedPreferences("melodify_settings", MODE_PRIVATE).edit()
                    .putString("eq_custom_levels", customEqLevels.joinToString(","))
                    .putString("eq_preset", eqPreset).apply()
                render("SETTINGS")
            }.show()
    }

    private fun createBackupFile() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            putExtra(Intent.EXTRA_TITLE, "Melodify-backup.json")
        }
        startActivityForResult(intent, 4201)
    }

    private fun chooseBackupFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
        }
        startActivityForResult(intent, 4202)
    }

    private fun writeBackup(uri: android.net.Uri) {
        val root = JSONObject()
        val library = JSONObject()
        val names = getPlaylistNames()
        library.put("favourites", JSONArray(getSharedPreferences("melodify_library", MODE_PRIVATE).getString("favourites", "[]")))
        library.put("recent", JSONArray(getSharedPreferences("melodify_library", MODE_PRIVATE).getString("recent", "[]")))
        library.put("playlist_names", JSONArray(names))
        names.forEach { name -> library.put(playlistStorageKey(name), JSONArray(getSharedPreferences("melodify_library", MODE_PRIVATE).getString(playlistStorageKey(name), "[]"))) }
        val settings = JSONObject()
        getSharedPreferences("melodify_settings", MODE_PRIVATE).all.forEach { (key, value) -> settings.put(key, value) }
        root.put("format", "melodify-backup-v1")
        root.put("library", library)
        root.put("settings", settings)
        contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(root.toString(2)) }
            ?: throw IllegalStateException("Could not open backup file")
        Toast.makeText(this, "Melodify backup saved", Toast.LENGTH_LONG).show()
    }

    private fun readBackup(uri: android.net.Uri) {
        val raw = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            ?: throw IllegalStateException("Could not read backup file")
        val json = JSONObject(raw)
        require(json.optString("format") == "melodify-backup-v1") { "This is not a Melodify backup" }
        val library = json.getJSONObject("library")
        val libraryEditor = getSharedPreferences("melodify_library", MODE_PRIVATE).edit()
        libraryEditor.putString("favourites", library.optJSONArray("favourites")?.toString() ?: "[]")
        libraryEditor.putString("recent", library.optJSONArray("recent")?.toString() ?: "[]")
        val namesArray = library.optJSONArray("playlist_names") ?: JSONArray()
        val names = (0 until namesArray.length()).map { namesArray.optString(it) }.filter { it.isNotBlank() }
        libraryEditor.putStringSet("playlist_names", names.toSet())
        names.forEach { name -> libraryEditor.putString(playlistStorageKey(name), library.optJSONArray(playlistStorageKey(name))?.toString() ?: "[]") }
        libraryEditor.apply()
        val settings = json.optJSONObject("settings") ?: JSONObject()
        val settingsEditor = getSharedPreferences("melodify_settings", MODE_PRIVATE).edit().clear()
        settings.keys().forEach { key ->
            when (val value = settings.opt(key)) {
                is Boolean -> settingsEditor.putBoolean(key, value)
                is Int -> settingsEditor.putInt(key, value)
                is Long -> settingsEditor.putLong(key, value)
                is Float -> settingsEditor.putFloat(key, value)
                is Double -> settingsEditor.putFloat(key, value.toFloat())
                is String -> settingsEditor.putString(key, value)
            }
        }
        settingsEditor.apply()
        Toast.makeText(this, "Backup restored. Applying settings…", Toast.LENGTH_SHORT).show()
        // Reload restored preferences while reconnecting to the foreground playback service.
        recreate()
    }

    @Deprecated("Deprecated in Android API; retained for broad device compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        runCatching {
            when (requestCode) {
                4201 -> writeBackup(uri)
                4202 -> readBackup(uri)
            }
        }.onFailure { Toast.makeText(this, "Backup error: ${it.message}", Toast.LENGTH_LONG).show() }
    }

    private fun showUpNextQueue() {
        val player = exoPlayer
        if (player == null || activeQueueTracks.isEmpty()) {
            Toast.makeText(this, "Your queue is empty. Play songs from Search first.", Toast.LENGTH_SHORT).show()
            return
        }
        val dialogContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        val scroll = ScrollView(this)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(list)
        dialogContent.addView(scroll, LinearLayout.LayoutParams(-1, dp(420)))
        lateinit var dialog: android.app.AlertDialog
        fun refreshQueue() {
            list.removeAllViews()
            val currentIndex = player.currentMediaItemIndex
            activeQueueTracks.forEachIndexed { index, track ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(8), dp(8), dp(4), dp(8))
                    background = rounded(if (index == currentIndex) panel else bg, 12)
                }
                val details = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                details.addView(text(if (index == currentIndex) "▶  ${track.title}" else track.title, 13f,
                    if (index == currentIndex) accent else Color.WHITE, true))
                details.addView(text(track.artist, 11f, muted, false), margin(0, 3, 0, 0))
                row.contentDescription = "${if (index == currentIndex) "Now playing" else "Queued track"}: ${track.title} by ${track.artist}"
                row.isFocusable = true
                row.isClickable = true
                row.minimumHeight = dp(68)
                row.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                row.addView(details, LinearLayout.LayoutParams(0, -2, 1f))
                row.addView(actionButton("↑").apply {
                    contentDescription = "Move ${track.title} up in queue"
                    isEnabled = index > currentIndex && index > 0
                    setOnClickListener {
                        if (index > currentIndex) {
                            player.moveMediaItem(index, index - 1)
                            val moved = activeQueueTracks.removeAt(index)
                            activeQueueTracks.add(index - 1, moved)
                            refreshQueue()
                        }
                    }
                }, LinearLayout.LayoutParams(dp(48), dp(48)))
                row.addView(actionButton("↓").apply {
                    contentDescription = "Move ${track.title} down in queue"
                    isEnabled = index > currentIndex && index < activeQueueTracks.lastIndex
                    setOnClickListener {
                        if (index > currentIndex && index < activeQueueTracks.lastIndex) {
                            player.moveMediaItem(index, index + 1)
                            val moved = activeQueueTracks.removeAt(index)
                            activeQueueTracks.add(index + 1, moved)
                            refreshQueue()
                        }
                    }
                }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(4) })
                row.addView(actionButton("×").apply {
                    contentDescription = "Remove ${track.title} from queue"
                    isEnabled = index > currentIndex
                    minimumWidth = dp(48)
                    minimumHeight = dp(48)
                    setOnClickListener {
                        if (index > currentIndex) {
                            player.removeMediaItem(index)
                            activeQueueTracks.removeAt(index)
                            refreshQueue()
                            Toast.makeText(this@MainActivity, "Removed ${track.title}", Toast.LENGTH_SHORT).show()
                        }
                    }
                }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(4) })
                row.setOnClickListener {
                    if (index < player.mediaItemCount) {
                        player.seekTo(index, 0L)
                        player.play()
                        dialog.dismiss()
                        render("NOW_PLAYING")
                    }
                }
                list.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
            }
            if (activeQueueTracks.isEmpty()) list.addView(infoPanel("Queue empty", "Search and play songs to add them to Up Next."))
        }
        refreshQueue()
        val clearUpcoming = actionButton("Clear upcoming songs").apply {
            contentDescription = "Remove every song after the currently playing track from the queue"
            minHeight = dp(52)
            isEnabled = activeQueueTracks.size > player.currentMediaItemIndex + 1
            setOnClickListener {
                val keepThrough = player.currentMediaItemIndex.coerceIn(-1, activeQueueTracks.lastIndex)
                for (index in activeQueueTracks.lastIndex downTo (keepThrough + 1)) {
                    if (index < player.mediaItemCount) player.removeMediaItem(index)
                    activeQueueTracks.removeAt(index)
                }
                refreshQueue()
                isEnabled = activeQueueTracks.size > player.currentMediaItemIndex + 1
                Toast.makeText(this@MainActivity, "Upcoming songs cleared", Toast.LENGTH_SHORT).show()
            }
        }
        dialogContent.addView(clearUpcoming, LinearLayout.LayoutParams(-1, dp(52)).apply { bottomMargin = dp(8) })
        dialogContent.addView(actionButton("＋  Save queue as playlist").apply {
            contentDescription = "Save all queued tracks as a new playlist"
            minHeight = dp(52)
            isEnabled = activeQueueTracks.isNotEmpty()
            setOnClickListener {
                val nameField = EditText(this@MainActivity).apply {
                    hint = "Playlist name"
                    setSingleLine(true)
                    setPadding(dp(16), dp(10), dp(16), dp(10))
                }
                android.app.AlertDialog.Builder(this@MainActivity)
                    .setTitle("Save queue as playlist")
                    .setView(nameField)
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Save") { _, _ ->
                        val name = nameField.text.toString().trim().take(40)
                        if (name.isBlank()) {
                            Toast.makeText(this@MainActivity, "Enter a playlist name", Toast.LENGTH_SHORT).show()
                        } else if (getPlaylistNames().any { it.equals(name, ignoreCase = true) }) {
                            Toast.makeText(this@MainActivity, "A playlist with that name already exists", Toast.LENGTH_SHORT).show()
                        } else {
                            saveCollection(playlistStorageKey(name), activeQueueTracks.toList())
                            savePlaylistNames(getPlaylistNames() + name)
                            Toast.makeText(this@MainActivity, "Queue saved as $name", Toast.LENGTH_SHORT).show()
                        }
                    }.show()
            }
        }, LinearLayout.LayoutParams(-1, dp(52)))
        dialog = android.app.AlertDialog.Builder(this)
            .setTitle("UP NEXT · ${activeQueueTracks.size} TRACKS")
            .setView(dialogContent)
            .setPositiveButton("Done", null)
            .create()
        dialog.show()
    }

    private fun showPlaybackSpeedOptions() {
        val speeds = floatArrayOf(0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f)
        val labels = speeds.map { "${it}x" }.toTypedArray()
        val selected = speeds.indexOfFirst { kotlin.math.abs(it - playbackSpeed) < 0.001f }.coerceAtLeast(0)
        android.app.AlertDialog.Builder(this)
            .setTitle("Playback speed")
            .setSingleChoiceItems(labels, selected) { dialog, which ->
                playbackSpeed = speeds[which]
                applyPlaybackParameters()
                getSharedPreferences("melodify_settings", MODE_PRIVATE).edit().putFloat("playback_speed", playbackSpeed).apply()
                dialog.dismiss()
                render(if (currentTab == "SETTINGS") "SETTINGS" else "NOW_PLAYING")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun openDetailPage(kind: String, name: String, artist: String = "") {
        detailKind = kind
        detailName = name
        detailArtist = artist
        render("DETAIL")
    }

    private fun renderDetailPage() {
        content.addView(text(if (detailKind == "ARTIST") "ARTIST" else "ALBUM", 12f, accent, true))
        content.addView(text(detailName, 26f, Color.WHITE, true), margin(0, 8, 0, 4))
        if (detailArtist.isNotBlank()) content.addView(text("by $detailArtist", 13f, muted, false), margin(0, 0, 0, 12))
        content.addView(infoPanel("Explore ${detailKind.lowercase()}", "Finding playable tracks related to this ${detailKind.lowercase()}. Search results depend on the music catalogue."), margin(0, 8, 0, 12))
        val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(results)
        val query = if (detailKind == "ALBUM") "$detailName $detailArtist" else detailName
        // Artist pages show releases first, followed by playable songs.
        searchCatalog(query, results, if (detailKind == "ARTIST") "ArtistDetail" else "AlbumDetail")
    }

    private fun loadOfflineMusic() {
        val permission = if (android.os.Build.VERSION.SDK_INT >= 33) "android.permission.READ_MEDIA_AUDIO" else "android.permission.READ_EXTERNAL_STORAGE"
        if (checkSelfPermission(permission) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(permission), 4110)
            Toast.makeText(this, "Allow music access, then tap the button again.", Toast.LENGTH_LONG).show()
            return
        }
        val tracks = mutableListOf<Track>()
        val collection = if (android.os.Build.VERSION.SDK_INT >= 29) MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL) else MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.ALBUM_ID)
        val sort = "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC"
        runCatching {
            // Include audio files in Downloads as well as tracks tagged as music.
            // Android does not consistently set IS_MUSIC for files saved by browsers
            // or other download apps.
            val selection = "(${MediaStore.Audio.Media.IS_MUSIC}!=0) OR (${MediaStore.Audio.Media.MIME_TYPE} LIKE 'audio/%')"
            contentResolver.query(collection, projection, selection, null, sort)?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val uri = android.content.ContentUris.withAppendedId(collection, id).toString()
                    val title = cursor.getString(titleCol) ?: "Unknown track"
                    val artist = cursor.getString(artistCol) ?: "Unknown artist"
                    val albumId = cursor.getLong(albumCol)
                    val art = android.content.ContentUris.withAppendedId(android.net.Uri.parse("content://media/external/audio/albumart"), albumId).toString()
                    tracks.add(Track(title, artist, uri, "On this device", art))
                }
            }
        }.onFailure { Toast.makeText(this, "Could not read local music: ${it.message}", Toast.LENGTH_LONG).show() }
        // Scanning the device should populate the Offline library, not start playback.
        saveCollection("offline", tracks)
        librarySectionIndex = 3
        render("LIBRARY")
        if (tracks.isEmpty()) {
            Toast.makeText(this, "Scan complete. No local music found.", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "Added ${tracks.size} local songs to Offline", Toast.LENGTH_SHORT).show()
        }
    }

    private fun transliterateLyricsLine(value: String): String {
        if (!lyricsRomajiEnabled || android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.N) return value
        return runCatching { android.icu.text.Transliterator.getInstance("Hiragana-Latin; Katakana-Latin").transliterate(value) }.getOrDefault(value)
    }

    private fun listenBrainzKey(): SecretKey {
        val alias = "melodify_listenbrainz_token_key"
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true).build())
        return generator.generateKey()
    }

    private fun saveListenBrainzToken(token: String): Boolean = runCatching {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, listenBrainzKey())
        val payload = cipher.iv + cipher.doFinal(token.toByteArray(Charsets.UTF_8))
        getSharedPreferences("melodify_secure_integrations", MODE_PRIVATE).edit()
            .putString("listenbrainz_token_encrypted", Base64.encodeToString(payload, Base64.NO_WRAP)).apply()
        true
    }.getOrDefault(false)

    private fun readListenBrainzToken(): String? = runCatching {
        val encoded = getSharedPreferences("melodify_secure_integrations", MODE_PRIVATE).getString("listenbrainz_token_encrypted", null) ?: return null
        val payload = Base64.decode(encoded, Base64.NO_WRAP)
        if (payload.size <= 12) return null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, listenBrainzKey(), GCMParameterSpec(128, payload.copyOfRange(0, 12)))
        String(cipher.doFinal(payload.copyOfRange(12, payload.size)), Charsets.UTF_8)
    }.getOrNull()

    private fun updateSyncedLyricsHighlight(positionMs: Long) {
        if (syncedLyricViews.isEmpty() || syncedLyricTimesMs.isEmpty()) return
        val lyricPosition = (positionMs + lyricsOffsetMs).coerceAtLeast(0L)
        var active = -1
        for (index in syncedLyricTimesMs.indices) {
            if (syncedLyricTimesMs[index] <= lyricPosition) active = index else break
        }
        if (active == activeSyncedLyricIndex) return
        activeSyncedLyricIndex = active
        val notificationLyric = syncedLyricViews.getOrNull(active)?.text?.toString().orEmpty()
        if (PlaybackNotificationService.trackLyric != notificationLyric) {
            PlaybackNotificationService.trackLyric = notificationLyric
            updatePlaybackNotification()
        }
        syncedLyricViews.forEachIndexed { index, line ->
            val selected = index == active
            line.setTextColor(if (selected) accent else muted)
            line.setTypeface(Typeface.DEFAULT, if (selected) Typeface.BOLD else Typeface.NORMAL)
            // Keep a stable text size while highlighting: resizing every active line
            // forces repeated layout passes and can make lyric scrolling look soft.
            line.alpha = if (selected) 1f else 0.72f
        }
        if (active >= 0) {
            val line = syncedLyricViews[active]
            syncedLyricsScrollView?.post {
                val parent = line.parent as? View
                if (parent != null) {
                    val top = line.top + (parent as? ViewGroup)?.top.orZero()
                    syncedLyricsScrollView?.smoothScrollTo(0, (top - dp(90)).coerceAtLeast(0))
                }
            }
        }
    }

    private fun Int?.orZero(): Int = this ?: 0

    private fun loadLyrics(title: String, artist: String, target: LinearLayout) {
        val request = ++lyricsRequestId
        syncedLyricViews.clear()
        syncedLyricTimesMs.clear()
        syncedLyricsScrollView = null
        activeSyncedLyricIndex = -1
        Thread {
            val cachePrefs = getSharedPreferences("melodify_lyrics_cache", MODE_PRIVATE)
            val cacheKey = "lrc_" + MessageDigest.getInstance("SHA-256")
                .digest((title.trim().lowercase(java.util.Locale.ROOT) + "|" + artist.trim().lowercase(java.util.Locale.ROOT)).toByteArray())
                .joinToString("") { "%02x".format(it) }
            val cachedLyrics = cachePrefs.getString(cacheKey, null)?.takeIf { it.isNotBlank() }
            val lyrics = cachedLyrics ?: runCatching {
                fun fetchJson(endpoint: String): String? {
                    val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 9000
                        readTimeout = 9000
                        requestMethod = "GET"
                        setRequestProperty("User-Agent", "Melodify Android Music Player")
                        setRequestProperty("Accept", "application/json")
                    }
                    return try {
                        if (connection.responseCode !in 200..299) null
                        else connection.inputStream.bufferedReader().use { it.readText() }
                    } finally {
                        connection.disconnect()
                    }
                }
                fun extractLyrics(json: JSONObject): String? =
                    json.optString("syncedLyrics").takeIf { it.isNotBlank() && it != "null" }
                        ?: json.optString("plainLyrics").takeIf { it.isNotBlank() && it != "null" }

                val encodedTitle = URLEncoder.encode(title.trim(), "UTF-8")
                val encodedArtist = URLEncoder.encode(artist.trim(), "UTF-8")
                val exactUrl = "https://lrclib.net/api/get?track_name=$encodedTitle&artist_name=$encodedArtist"
                val exactLyrics = fetchJson(exactUrl)?.let { extractLyrics(JSONObject(it)) }
                if (!exactLyrics.isNullOrBlank()) {
                    exactLyrics
                } else {
                    // Exact metadata lookup can miss tracks with alternate punctuation or credits.
                    val searchUrl = "https://lrclib.net/api/search?track_name=$encodedTitle&artist_name=$encodedArtist"
                    val matches = fetchJson(searchUrl)?.let { JSONArray(it) }
                    val candidates = mutableListOf<JSONObject>()
                    if (matches != null) {
                        for (index in 0 until matches.length()) {
                            matches.optJSONObject(index)?.let { candidates.add(it) }
                        }
                    }
                    candidates
                        .sortedByDescending { candidate ->
                            val candidateTitle = candidate.optString("trackName").trim()
                            val candidateArtist = candidate.optString("artistName").trim()
                            (if (candidateTitle.equals(title.trim(), ignoreCase = true)) 2 else 0) +
                                (if (candidateArtist.equals(artist.trim(), ignoreCase = true)) 1 else 0)
                        }
                        .firstNotNullOfOrNull { candidate -> extractLyrics(candidate) }
                }
            }.getOrNull()
            if (!lyrics.isNullOrBlank() && cachedLyrics == null) {
                runCatching {
                    val entries = cachePrefs.all.keys.filter { it.startsWith("lrc_") }
                    if (entries.size >= 60) cachePrefs.edit().remove(entries.first()).apply()
                    cachePrefs.edit().putString(cacheKey, lyrics).apply()
                }
            }
            runOnUiThread {
                if (request != lyricsRequestId || !target.isAttachedToWindow) return@runOnUiThread
                target.removeViews(1, (target.childCount - 1).coerceAtLeast(0))
                if (lyrics.isNullOrBlank()) {
                    target.addView(text("Lyrics not found for this track.", 13f, muted, false), margin(0, 8, 0, 0))
                } else {
                    val timestampPattern = Regex("\\[(\\d{1,2}):(\\d{2})(?:\\.(\\d{1,3}))?\\]")
                    val syncedEntries = mutableListOf<Pair<Long, String>>()
                    val plainLines = mutableListOf<String>()
                    lyrics.lines().forEach { rawLine ->
                        val stamps = timestampPattern.findAll(rawLine).toList()
                        val lyricText = timestampPattern.replace(rawLine, "").trim()
                        if (lyricText.isNotBlank()) {
                            if (stamps.isEmpty()) plainLines.add(lyricText)
                            else stamps.forEach { stamp ->
                                val minute = stamp.groupValues[1].toLongOrNull() ?: 0L
                                val second = stamp.groupValues[2].toLongOrNull() ?: 0L
                                val fraction = stamp.groupValues[3].padEnd(3, '0').take(3).toLongOrNull() ?: 0L
                                syncedEntries.add((minute * 60000L + second * 1000L + fraction) to lyricText)
                            }
                        }
                    }
                    if (syncedEntries.isNotEmpty()) {
                        val scroll = ScrollView(this).apply { isFillViewport = true }
                        val lyricColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                        syncedEntries.sortedBy { it.first }.forEach { (time, lyric) ->
                            syncedLyricTimesMs.add(time)
                            val lineView = TextView(this).apply {
                                text = transliterateLyricsLine(lyric)
                                textSize = 14f
                                gravity = Gravity.CENTER
                                setTextColor(muted)
                                setPadding(dp(8), dp(7), dp(8), dp(7))
                                setLineSpacing(dp(3).toFloat(), 1f)
                            }
                            syncedLyricViews.add(lineView)
                            lyricColumn.addView(lineView, LinearLayout.LayoutParams(-1, -2))
                        }
                        scroll.addView(lyricColumn)
                        syncedLyricsScrollView = scroll
                        target.addView(scroll, LinearLayout.LayoutParams(-1, dp(260)).apply { topMargin = dp(8) })
                        updateSyncedLyricsHighlight(exoPlayer?.currentPosition ?: 0L)
                    } else {
                        val lyricsText = TextView(this).apply {
                            text = plainLines.joinToString("\n") { transliterateLyricsLine(it) }.ifBlank { transliterateLyricsLine(lyrics.trim()) }
                            textSize = 14f
                            setTextColor(if (lightTheme) Color.DKGRAY else Color.WHITE)
                            setLineSpacing(dp(5).toFloat(), 1f)
                        }
                        target.addView(lyricsText, margin(0, 8, 0, 0))
                    }
                }
            }
        }.start()
    }

    private fun stopAudioVisualizer() {
        runCatching { audioVisualizer?.enabled = false }
        runCatching { audioVisualizer?.release() }
        audioVisualizer = null
        visualizerSessionId = 0
    }

    private fun startAudioVisualizer(sessionId: Int) {
        if (sessionId <= 0 || checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        if (visualizerSessionId == sessionId && audioVisualizer != null) return
        runCatching {
            audioVisualizer?.release()
            audioVisualizer = Visualizer(sessionId).apply {
                captureSize = Visualizer.getCaptureSizeRange()[1]
                setDataCaptureListener(object : Visualizer.OnDataCaptureListener {
                    override fun onWaveFormDataCapture(visualizer: Visualizer, waveform: ByteArray, samplingRate: Int) {}

                    override fun onFftDataCapture(visualizer: Visualizer, fft: ByteArray, samplingRate: Int) {
                        val bandCount = 19
                        val bins = fft.size / 2
                        val levels = FloatArray(bandCount)
                        for (band in 0 until bandCount) {
                            val start = (1.0 * Math.pow((bins - 1).toDouble(), band.toDouble() / bandCount)).toInt().coerceIn(1, bins - 1)
                            val end = (1.0 * Math.pow((bins - 1).toDouble(), (band + 1).toDouble() / bandCount)).toInt().coerceIn(start + 1, bins)
                            var energy = 0.0
                            var samples = 0
                            for (bin in start until end) {
                                val real = fft[bin * 2].toInt()
                                val imaginary = fft[bin * 2 + 1].toInt()
                                energy += kotlin.math.sqrt((real * real + imaginary * imaginary).toDouble())
                                samples++
                            }
                            val magnitude = if (samples > 0) energy / samples else 0.0
                            levels[band] = (kotlin.math.sqrt(magnitude / 128.0) * 1.8).toFloat().coerceIn(0f, 1f)
                        }
                        runOnUiThread { visualizerView?.setSpectrum(levels) }
                    }
                }, 0, false, true)
                enabled = true
            }
            visualizerSessionId = sessionId
        }.onFailure {
            audioVisualizer?.release()
            audioVisualizer = null
            visualizerSessionId = 0
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 4108 && grantResults.firstOrNull() != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "Notifications are off. Playback can continue, but lock-screen media controls may be limited. Enable notifications for Melodify in Android Settings.", Toast.LENGTH_LONG).show()
        } else if (requestCode == 4110 && grantResults.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            loadOfflineMusic()
        } else if (requestCode == 4110) {
            Toast.makeText(this, "Music access is needed to scan songs on this phone.", Toast.LENGTH_LONG).show()
        } else if (requestCode == 4112 && grantResults.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            startAudioVisualizer(exoPlayer?.audioSessionId ?: 0)
            Toast.makeText(this, "Live playback visualizer enabled", Toast.LENGTH_SHORT).show()
        }
    }

    private inner class MiniVisualizerView(context: android.content.Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val levels = FloatArray(19)
        fun setSpectrum(values: FloatArray) {
            for (i in levels.indices) {
                val target = values.getOrElse(i) { 0f }.coerceIn(0f, 1f)
                levels[i] = if (target > levels[i]) levels[i] * 0.28f + target * 0.72f
                    else levels[i] * 0.78f + target * 0.22f
            }
            invalidate()
        }
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val count = levels.size
            val gap = width / (count * 1.7f)
            val barWidth = gap * 0.62f
            for (i in 0 until count) {
                val h = dp(3) + dp(38) * levels[i]
                val left = i * gap + (gap - barWidth) / 2f
                paint.color = accent
                paint.style = Paint.Style.FILL
                canvas.drawRoundRect(left, (height - h) / 2f, left + barWidth, (height + h) / 2f, barWidth / 2f, barWidth / 2f, paint)
            }
        }
    }

    private fun showSleepTimerOptions() {
        val options = arrayOf("End of current track", "15 minutes", "30 minutes", "45 minutes", "60 minutes", "90 minutes", "120 minutes")
        val minutes = intArrayOf(0, 15, 30, 45, 60, 90, 120)
        android.app.AlertDialog.Builder(this)
            .setTitle("Stop playback after")
            .setItems(options) { _, which ->
                val intent = Intent(this, PlaybackNotificationService::class.java)
                if (which == 0) {
                    intent.setAction(PlaybackNotificationService.ACTION_SET_SLEEP_TIMER_END_OF_TRACK)
                } else {
                    intent.setAction(PlaybackNotificationService.ACTION_SET_SLEEP_TIMER)
                        .putExtra(PlaybackNotificationService.EXTRA_SLEEP_TIMER_MINUTES, minutes[which])
                }
                startService(intent)
                Toast.makeText(this, if (which == 0) "Playback will stop after this track" else "Sleep timer set for ${minutes[which]} minutes", Toast.LENGTH_SHORT).show()
                render("SETTINGS")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun applyPalette() {
        if (themePreset == "Royal Touch") {
            bg = Color.rgb(13, 12, 10)
            panel = Color.rgb(34, 30, 23)
            muted = Color.rgb(190, 177, 148)
            accent = Color.rgb(220, 184, 112)
        } else {
            if (lightTheme) {
                bg = Color.rgb(245, 243, 250)
                panel = Color.rgb(230, 225, 241)
                muted = Color.rgb(93, 88, 110)
            } else {
                bg = Color.rgb(12, 14, 25)
                panel = Color.rgb(25, 29, 46)
                muted = Color.rgb(165, 170, 190)
            }
            accent = accentChoices[accentIndex]
        }
        if (::page.isInitialized) {
            page.setBackgroundColor(bg)
            window.statusBarColor = bg
            window.navigationBarColor = bg
        }
    }

    private fun renderPremium() {
        val gold = Color.rgb(232, 194, 112)
        val ivory = Color.rgb(248, 245, 237)
        val surface = Color.rgb(27, 27, 32)
        val prefs = getSharedPreferences("melodify_settings", MODE_PRIVATE)
        val reminderSaved = prefs.getBoolean("premium_interest_saved", false)

        content.addView(text("MELODIFY PLUS", 12f, gold, true), margin(0, 8, 0, 6))
        content.addView(text("Your music.\nWithout limits.", 32f, ivory, true), margin(0, 0, 0, 8))
        content.addView(text("A cleaner, richer listening experience is on the way.", 14f, muted, false), margin(0, 0, 0, 20))
        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(Color.rgb(75, 55, 34), Color.rgb(31, 27, 25), Color.rgb(20, 20, 24))).apply { cornerRadius = dp(24).toFloat(); setStroke(dp(1), Color.rgb(133, 103, 58)) }
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }
        hero.addView(text("✦  PREMIUM EXPERIENCE", 11f, gold, true))
        hero.addView(text("Made for the way\nyou listen.", 27f, ivory, true), margin(0, 12, 0, 8))
        hero.addView(text("Explore the features planned for Melodify Plus. Existing music playback and library features stay free.", 13f, Color.rgb(211, 205, 194), false), margin(0, 0, 0, 16))
        val status = TextView(this).apply { text = "COMING SOON"; textSize = 12f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER; setTextColor(Color.rgb(34, 29, 21)); background = rounded(gold, 30); setPadding(dp(18), dp(12), dp(18), dp(12)) }
        hero.addView(status, LinearLayout.LayoutParams(-2, dp(42)))
        content.addView(hero, margin(0, 0, 0, 20))
        content.addView(text("FEATURES IN DEVELOPMENT", 11f, gold, true), margin(0, 0, 0, 10))
        val benefits = listOf(Triple("Ad-free listening", "Uninterrupted listening experience.", "✦"), Triple("Premium themes", "Exclusive colours and player styles.", "◈"), Triple("Enhanced audio options", "More control over supported audio settings.", "♫"), Triple("Listening insights", "Your listening trends and favourites.", "▥"), Triple("Priority feature access", "Early access to selected new features.", "⌁"))
        benefits.forEach { item ->
            val card = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; background = rounded(surface, 16); setPadding(dp(14), dp(13), dp(14), dp(13)) }
            val glyph = TextView(this).apply { text = item.third; textSize = 22f; gravity = Gravity.CENTER; setTextColor(gold); background = rounded(Color.rgb(48, 40, 31), 13) }
            card.addView(glyph, LinearLayout.LayoutParams(dp(44), dp(44)))
            val labels = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            labels.addView(text(item.first, 15f, ivory, true))
            labels.addView(text(item.second, 12f, muted, false), margin(0, 4, 0, 0))
            card.addView(labels, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(12) })
            content.addView(card, margin(0, 0, 0, 9))
        }
        content.addView(infoPanel("Pricing not announced", "No subscription price or payment is being collected yet. Final plans will appear here before purchases are enabled."), margin(0, 14, 0, 14))
        content.addView(actionButton(if (reminderSaved) "✓  Interest saved on this device" else "♡  Save my interest in Premium").apply {
            minimumHeight = dp(56)
            setOnClickListener { prefs.edit().putBoolean("premium_interest_saved", !reminderSaved).apply(); Toast.makeText(this@MainActivity, if (!reminderSaved) "Preference saved on this device" else "Preference removed", Toast.LENGTH_SHORT).show(); render("PREMIUM") }
        }, margin(0, 0, 0, 12))
        content.addView(text("This is a local preference only. It does not start a subscription or send a notification.", 11f, muted, false), margin(2, 0, 0, 20))
    }
    private fun bottomNav(): LinearLayout {
        val shell = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(7), dp(8), dp(7))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xEE29292B.toInt(), 0xF00F1012.toInt())
            ).apply {
                cornerRadius = dp(36).toFloat()
                setStroke(dp(1), 0x553F3F42)
            }
            elevation = dp(14).toFloat()
        }
        val items = listOf(
            Triple("HOME", "⌂", "Home"),
            Triple("SEARCH", "⌕", "Search"),
            Triple("LIBRARY", "▣", "Library"),
            Triple("PREMIUM", "✦", "Premium"),
            Triple("SETTINGS", "⚙", "Settings")
        )
        items.forEach { (tab, glyph, label) ->
            val selected = currentTab == tab
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    cornerRadius = dp(24).toFloat()
                    setColor(if (selected) Color.rgb(65, 65, 70) else Color.TRANSPARENT)
                    if (selected) setStroke(dp(1), Color.rgb(94, 94, 101))
                }
                setPadding(dp(2), dp(5), dp(2), dp(4))
                isClickable = true
                isFocusable = true
                contentDescription = "Open $label tab"
                isSelected = selected
                minimumWidth = dp(48)
                minimumHeight = dp(48)
                setOnClickListener { render(tab) }
            }
            val icon = TextView(this).apply {
                text = glyph
                textSize = 24f
                gravity = Gravity.CENTER
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(if (selected) Color.WHITE else 0xFFB8B8BC.toInt())
                contentDescription = label
            }
            val caption = TextView(this).apply {
                contentDescription = "$label tab"
                text = label
                textSize = 10f
                gravity = Gravity.CENTER
                maxLines = 1
                setTextColor(if (selected) Color.WHITE else 0xFF99999F.toInt())
                typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            }
            item.addView(icon)
            item.addView(caption, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(1) })
            item.stateDescription = if (selected) "Selected" else "Not selected"
            if (selected) {
                val indicator = View(this).apply {
                    background = rounded(Color.WHITE, 4)
                }
                item.addView(indicator, LinearLayout.LayoutParams(dp(16), dp(3)).apply {
                    topMargin = dp(3)
                })
            } else {
                item.addView(View(this), LinearLayout.LayoutParams(dp(16), dp(3)).apply {
                    topMargin = dp(3)
                })
            }
            shell.addView(item, LinearLayout.LayoutParams(0, dp(66), 1f).apply {
                leftMargin = dp(3)
                rightMargin = dp(3)
            })
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(2), dp(7), dp(2), dp(2))
            addView(shell, LinearLayout.LayoutParams(-1, -2))
        }
    }

    private fun feature(title: String, subtitle: String): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(panel, 16)
        setPadding(dp(14), dp(16), dp(10), dp(12))
        addView(text(title, 15f, Color.WHITE, true))
        addView(text(subtitle, 11f, muted, false), margin(0, 8, 0, 0))
    }

    private fun catalogEntityRow(title: String, subtitle: String, artworkUrl: String?, symbol: String, onClick: () -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(panel, 15)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            minimumHeight = dp(76)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
        val cover = FrameLayout(this).apply {
            background = roundedGradient()
            clipToOutline = true
        }
        val image = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            artworkUrl?.let { loadArtwork(it, this) }
        }
        cover.addView(image, FrameLayout.LayoutParams(-1, -1))
        if (artworkUrl.isNullOrBlank()) {
            cover.addView(text(symbol, 25f, Color.WHITE, true).apply {
                gravity = Gravity.CENTER
            }, FrameLayout.LayoutParams(-1, -1))
        }
        row.addView(cover, LinearLayout.LayoutParams(dp(56), dp(56)).apply { rightMargin = dp(12) })
        val details = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        details.addView(text(title, 15f, Color.WHITE, true).apply {
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        details.addView(text(subtitle, 11f, muted, false).apply {
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, margin(0, 5, 0, 0))
        row.addView(details, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(text("›", 27f, accent, true).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(dp(28), dp(48)))
        row.contentDescription = "$title. $subtitle. Open."
        return row
    }

    private fun infoPanel(title: String, subtitle: String): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(panel, 16)
        setPadding(dp(16), dp(16), dp(16), dp(16))
        addView(text(title, 16f, Color.WHITE, true))
        addView(text(subtitle, 13f, muted, false), margin(0, 7, 0, 0))
    }

    private fun actionButton(label: String) = Button(this).apply {
        text = label
        textSize = (if (currentTab == "SETTINGS") 20f else 14f) * uiFontScale
        val settingsButton = currentTab == "SETTINGS"
        setTextColor(
            if (settingsButton) Color.rgb(239, 239, 243)
            else if (themePreset == "Royal Touch") Color.rgb(239, 225, 194)
            else Color.WHITE
        )
        background = if (settingsButton) {
            GradientDrawable().apply {
                setColor(Color.rgb(29, 29, 33))
                cornerRadius = dp(15).toFloat()
                setStroke(dp(1), Color.rgb(55, 55, 61))
            }
        } else if (themePreset == "Royal Touch") royalSurface(16) else rounded(accent, 16)
        isAllCaps = false
        minHeight = dp(52)
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        if (settingsButton || themePreset == "Royal Touch") setPadding(dp(16), dp(8), dp(16), dp(8))
    }

    private fun text(value: String, size: Float, color: Int, bold: Boolean) =
        TextView(this).apply {
            text = value
            textSize = size * uiFontScale
            setTextColor(if (lightTheme && color == Color.WHITE) Color.rgb(25, 24, 35) else color)
            typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }

    private fun rounded(color: Int, radius: Int = 16): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
        }

    private fun royalSurface(radius: Int = 18): GradientDrawable = GradientDrawable().apply {
        setColor(Color.rgb(34, 30, 23))
        cornerRadius = dp(radius).toFloat()
        setStroke(dp(1), Color.rgb(132, 104, 60))
    }

    private fun roundedGradient(): GradientDrawable =
        GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            if (themePreset == "Royal Touch") intArrayOf(Color.rgb(75, 59, 34), Color.rgb(25, 23, 19))
            else intArrayOf(Color.rgb(105, 66, 185), Color.rgb(45, 54, 112))
        ).apply { cornerRadius = dp(22).toFloat() }

    private fun margin(l: Int, t: Int, r: Int, b: Int) =
        LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(l), dp(t), dp(r), dp(b)) }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
