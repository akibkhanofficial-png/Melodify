package com.melodify.app

import android.app.Activity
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

class MainActivity : Activity() {
    private val bg = Color.rgb(12, 14, 25)
    private val panel = Color.rgb(25, 29, 46)
    private val accent = Color.rgb(168, 117, 255)
    private val muted = Color.rgb(165, 170, 190)
    private lateinit var page: LinearLayout
    private lateinit var content: LinearLayout
    private var currentTab = "HOME"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
        trackInfo.addView(text("Online playback is the next step", 12f, muted, false), margin(0, 4, 0, 0))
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

    private fun renderSearch() {
        content.addView(text("SEARCH", 14f, accent, true))
        content.addView(text("Find your next favourite.", 27f, Color.WHITE, true), margin(0, 10, 0, 8))
        content.addView(text("Search songs, artists and albums", 14f, muted, false), margin(0, 0, 0, 20))
        val query = EditText(this).apply {
            hint = "What do you want to hear?"
            setHintTextColor(muted)
            setTextColor(Color.WHITE)
            textSize = 15f
            setSingleLine(true)
            setPadding(dp(16), 0, dp(16), 0)
            background = rounded(panel, 16)
        }
        content.addView(query, LinearLayout.LayoutParams(-1, dp(54)))
        val searchButton = actionButton("Search music")
        searchButton.setOnClickListener {
            val term = query.text.toString().trim()
            if (term.isEmpty()) {
                query.error = "Enter a song or artist"
            } else {
                Toast.makeText(this, "Online music search will be connected next. Search: $term", Toast.LENGTH_LONG).show()
            }
        }
        content.addView(searchButton, margin(0, 14, 0, 0))
        content.addView(infoPanel("Online music search", "The search screen is ready. A supported music catalogue connection is still needed before real results can appear."), margin(0, 26, 0, 0))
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
        content.addView(infoPanel("Appearance", "Theme and accent colour controls will be added in a later update."))
        content.addView(infoPanel("Audio quality", "Streaming quality choices will appear after the online player is connected."), margin(0, 12, 0, 0))
        content.addView(infoPanel("Sound effects", "Equalizer and Bass Boost will be added with the audio engine."), margin(0, 12, 0, 0))
        content.addView(infoPanel("About Melodify", "Version 1.0.0 • Music, your way."), margin(0, 12, 0, 0))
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
            setTextColor(color)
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
