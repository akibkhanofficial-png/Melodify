package com.melodify.app

import android.app.Activity
import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.animation.AccelerateDecelerateInterpolator
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer

class MainActivity : Activity() {
    private var bg = Color.rgb(12, 14, 25)
    private var panel = Color.rgb(25, 29, 46)
    private var accent = Color.rgb(168, 117, 255)
    private var muted = Color.rgb(165, 170, 190)
    private var lightTheme = false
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
    private var exoPlayer: ExoPlayer? = null
    private var currentStreamUrl: String? = null
    private var nowPlayingLabel = "No stream playing"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("melodify_settings", MODE_PRIVATE)
        lightTheme = prefs.getBoolean("light_theme", false)
        accentIndex = prefs.getInt("accent_index", 0).coerceIn(0, accentChoices.lastIndex)
        applyPalette()
        window.statusBarColor = bg
        window.navigationBarColor = bg
        page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            setPadding(dp(22), dp(26), dp(22), dp(14))
        }
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        render("HOME")
        setContentView(page)
    }

    private fun render(tab: String) {
        currentTab = tab
        page.removeAllViews()
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this)
        scroll.addView(content)

        when (tab) {
            "HOME" -> renderHome()
            "SEARCH" -> renderSearch()
            "LIBRARY" -> renderLibrary()
            "SETTINGS" -> renderSettings()
        }

        page.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        page.addView(bottomNav())
    }

    private fun renderHome() {
        content.addView(text("MELODIFY", 14f, accent, true).apply { letterSpacing = 0.22f })
        content.addView(text("Music, your way.", 30f, Color.WHITE, true), margin(0, 8, 0, 4))
        content.addView(text("Discover a sound that feels like you.", 14f, muted, false), margin(0, 0, 0, 22))

        val search = EditText(this).apply {
            hint = "Search songs, artists and albums"
            setHintTextColor(muted)
            setTextColor(Color.WHITE)
            textSize = 14f
            setSingleLine(true)
            setPadding(dp(16), 0, dp(16), 0)
            background = rounded(panel, 16)
            isFocusable = false
            setOnClickListener { render("SEARCH") }
        }
        content.addView(search, LinearLayout.LayoutParams(-1, dp(54)))

        content.addView(text("Made for your mood", 20f, Color.WHITE, true), margin(0, 28, 0, 12))
        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedGradient()
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }
        hero.gravity = Gravity.CENTER_HORIZONTAL
        hero.addView(AnimeMascotView(this), LinearLayout.LayoutParams(-1, dp(178)))
        hero.addView(text("YOUR SOUND. YOUR SPACE.", 11f, Color.WHITE, true))
        hero.addView(text("Turn up the\nfeeling.", 28f, Color.WHITE, true), margin(0, 12, 0, 8))
        hero.addView(text("A fresh music experience is taking shape.", 13f, Color.WHITE, false))
        content.addView(hero, margin(0, 0, 0, 24))

        content.addView(text("Explore", 20f, Color.WHITE, true), margin(0, 0, 0, 12))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(feature("Discover", "Explore music"), LinearLayout.LayoutParams(0, dp(112), 1f))
        row.addView(View(this), LinearLayout.LayoutParams(dp(10), 1))
        row.addView(feature("Your library", "Your saved music"), LinearLayout.LayoutParams(0, dp(112), 1f).apply {
            // Keep the two cards visually balanced.
        })
        row.getChildAt(0).setOnClickListener { render("SEARCH") }
        row.getChildAt(2).setOnClickListener { render("LIBRARY") }
        content.addView(row)

        content.addView(text("PLAYER PREVIEW", 11f, accent, true), margin(0, 28, 0, 8))
        val player = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(panel, 18)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        val trackInfo = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        trackInfo.addView(text("Your music player", 15f, Color.WHITE, true))
        trackInfo.addView(text(nowPlayingLabel, 12f, muted, false), margin(0, 4, 0, 0))
        player.addView(trackInfo, LinearLayout.LayoutParams(0, -2, 1f))
        val play = Button(this).apply {
            text = "▶"
            textSize = 18f
            setTextColor(Color.WHITE)
            background = rounded(accent, 50)
            setOnClickListener {
                Toast.makeText(this@MainActivity, "Music playback is coming in the next update.", Toast.LENGTH_SHORT).show()
            }
        }
        player.addView(play, LinearLayout.LayoutParams(dp(48), dp(48)))
        content.addView(player)
        content.addView(text("Equalizer • Bass Boost • Themes", 12f, muted, false), margin(0, 14, 0, 8))
    }


    private inner class AnimeMascotView(context: android.content.Context) : View(context) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private var bob = 0f
        private var blink = 1f
        private val bobAnimator = ValueAnimator.ofFloat(-5f, 5f).apply {
            duration = 7200
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { bob = it.animatedValue as Float; invalidate() }
        }
        private val blinkAnimator = ValueAnimator.ofFloat(1f, 0.12f, 1f).apply {
            duration = 1040
            startDelay = 7200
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

    private fun renderSearch() {
        content.addView(text("ONLINE PLAYER", 14f, accent, true))
        content.addView(text("Play music from a stream link.", 27f, Color.WHITE, true), margin(0, 10, 0, 8))
        content.addView(text("Paste a direct audio URL (.mp3, .m4a or supported HLS stream).", 14f, muted, false), margin(0, 0, 0, 20))
        val urlInput = EditText(this).apply {
            hint = "https://example.com/audio.mp3"
            setHintTextColor(muted)
            setTextColor(if (lightTheme) Color.BLACK else Color.WHITE)
            textSize = 14f
            setSingleLine(true)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            setPadding(dp(16), 0, dp(16), 0)
            background = rounded(panel, 16)
        }
        content.addView(urlInput, LinearLayout.LayoutParams(-1, dp(54)))
        content.addView(actionButton("Play stream").apply {
            setOnClickListener {
                val url = urlInput.text.toString().trim()
                if (url.isBlank()) urlInput.error = "Paste a direct audio URL" else startStream(url)
            }
        }, margin(0, 14, 0, 0))
        content.addView(infoPanel("Now playing", nowPlayingLabel), margin(0, 22, 0, 0))
        val controls = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        controls.addView(actionButton("Pause / Resume").apply { setOnClickListener { togglePlayback() } }, LinearLayout.LayoutParams(0, dp(52), 1f))
        controls.addView(View(this), LinearLayout.LayoutParams(dp(10), 1))
        controls.addView(actionButton("Stop").apply { setOnClickListener { stopPlayback() } }, LinearLayout.LayoutParams(0, dp(52), 1f))
        content.addView(controls, margin(0, 12, 0, 0))
        content.addView(infoPanel("Supported sources", "This first player build plays direct audio URLs that permit streaming. It does not search YouTube or bypass provider restrictions. A licensed music catalogue connection is a separate next step."), margin(0, 22, 0, 0))
    }

    private fun startStream(url: String) {
        val uri = android.net.Uri.parse(url)
        if ((uri.scheme != "https" && uri.scheme != "http") || uri.host.isNullOrBlank()) {
            Toast.makeText(this, "Enter a valid http or https audio URL.", Toast.LENGTH_LONG).show()
            return
        }
        try {
            val player = exoPlayer ?: ExoPlayer.Builder(this).build().also { created ->
                created.addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) {
                        nowPlayingLabel = "Playback error: check the stream URL"
                        if (currentTab == "SEARCH") render("SEARCH")
                        Toast.makeText(this@MainActivity, "Could not play this stream. Check that it is a direct audio link.", Toast.LENGTH_LONG).show()
                    }
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_READY) nowPlayingLabel = "Playing online audio"
                        else if (playbackState == Player.STATE_BUFFERING) nowPlayingLabel = "Buffering..."
                        else if (playbackState == Player.STATE_ENDED) nowPlayingLabel = "Playback finished"
                    }
                })
            }
            exoPlayer = player
            currentStreamUrl = url
            nowPlayingLabel = "Buffering..."
            player.setMediaItem(MediaItem.fromUri(uri))
            player.prepare()
            player.play()
            Toast.makeText(this, "Starting online stream...", Toast.LENGTH_SHORT).show()
            if (currentTab == "SEARCH") render("SEARCH")
        } catch (e: Exception) {
            nowPlayingLabel = "Unable to start stream"
            Toast.makeText(this, "Unable to start player.", Toast.LENGTH_LONG).show()
        }
    }

    private fun togglePlayback() {
        val player = exoPlayer
        if (player == null || currentStreamUrl == null) {
            render("SEARCH")
            Toast.makeText(this, "Paste an audio stream URL to start playing.", Toast.LENGTH_SHORT).show()
            return
        }
        if (player.isPlaying) { player.pause(); nowPlayingLabel = "Paused" }
        else { player.play(); nowPlayingLabel = "Playing online audio" }
        if (currentTab == "SEARCH") render("SEARCH")
    }

    private fun stopPlayback() {
        exoPlayer?.stop()
        currentStreamUrl = null
        nowPlayingLabel = "No stream playing"
        if (currentTab == "SEARCH") render("SEARCH")
        Toast.makeText(this, "Playback stopped.", Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        exoPlayer?.release()
        exoPlayer = null
        super.onDestroy()
    }

    private fun renderLibrary() {
        content.addView(text("YOUR LIBRARY", 14f, accent, true))
        content.addView(text("Your music, collected.", 27f, Color.WHITE, true), margin(0, 10, 0, 8))
        content.addView(text("Your saved tracks and playlists will live here.", 14f, muted, false), margin(0, 0, 0, 22))
        content.addView(infoPanel("Nothing here yet", "When music saving and playlists are connected, your collection will appear here."))
        content.addView(actionButton("Explore music").apply { setOnClickListener { render("SEARCH") } }, margin(0, 16, 0, 0))
    }

    private fun renderSettings() {
        content.addView(text("SETTINGS", 14f, accent, true))
        content.addView(text("Make it yours.", 27f, Color.WHITE, true), margin(0, 10, 0, 8))
        content.addView(text("Personalise your Melodify experience.", 14f, muted, false), margin(0, 0, 0, 22))
        content.addView(infoPanel("Appearance", "Choose a theme and accent colour. Your choices are saved on this device."))
        content.addView(actionButton(if (lightTheme) "Switch to Dark Theme" else "Switch to Light Theme").apply {
            setOnClickListener {
                lightTheme = !lightTheme
                getSharedPreferences("melodify_settings", MODE_PRIVATE).edit().putBoolean("light_theme", lightTheme).apply()
                applyPalette()
                render("SETTINGS")
            }
        }, margin(0, 12, 0, 0))
        content.addView(actionButton("Change Accent Colour").apply {
            setOnClickListener {
                accentIndex = (accentIndex + 1) % accentChoices.size
                getSharedPreferences("melodify_settings", MODE_PRIVATE).edit().putInt("accent_index", accentIndex).apply()
                applyPalette()
                render("SETTINGS")
            }
        }, margin(0, 10, 0, 0))
        content.addView(infoPanel("Audio quality", "Streaming quality choices will appear after the online player is connected."), margin(0, 22, 0, 0))
        content.addView(infoPanel("Sound effects", "Equalizer and Bass Boost will be added with the audio engine."), margin(0, 12, 0, 0))
        content.addView(infoPanel("About Melodify", "Version 1.0.0 • Music, your way."), margin(0, 12, 0, 0))
    }

    private fun applyPalette() {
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
        if (::page.isInitialized) {
            page.setBackgroundColor(bg)
            window.statusBarColor = bg
            window.navigationBarColor = bg
        }
    }

    private fun bottomNav(): LinearLayout {
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(4))
        }
        listOf("HOME", "SEARCH", "LIBRARY", "SETTINGS").forEach { label ->
            val selected = currentTab == label
            val item = TextView(this).apply {
                text = label
                textSize = 10f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setTextColor(if (selected) accent else muted)
                setPadding(dp(5), dp(8), dp(5), dp(8))
                setOnClickListener { render(label) }
            }
            nav.addView(item, LinearLayout.LayoutParams(0, -2, 1f))
        }
        return nav
    }

    private fun feature(title: String, subtitle: String): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(panel, 16)
        setPadding(dp(14), dp(16), dp(10), dp(12))
        addView(text(title, 15f, Color.WHITE, true))
        addView(text(subtitle, 11f, muted, false), margin(0, 8, 0, 0))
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
        textSize = 14f
        setTextColor(Color.WHITE)
        background = rounded(accent, 16)
        isAllCaps = false
    }

    private fun text(value: String, size: Float, color: Int, bold: Boolean) =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(if (lightTheme && color == Color.WHITE) Color.rgb(25, 24, 35) else color)
            typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }

    private fun rounded(color: Int, radius: Int = 16): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
        }

    private fun roundedGradient(): GradientDrawable =
        GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(Color.rgb(105, 66, 185), Color.rgb(45, 54, 112))
        ).apply { cornerRadius = dp(22).toFloat() }

    private fun margin(l: Int, t: Int, r: Int, b: Int) =
        LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(l), dp(t), dp(r), dp(b)) }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
