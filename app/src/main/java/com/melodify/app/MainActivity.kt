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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        window.decorView.systemUiVisibility = 0

        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            setPadding(dp(22), dp(26), dp(22), dp(14))
        }

        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll.addView(content)

        content.addView(text("MELODIFY", 14f, accent, true).apply {
            letterSpacing = 0.22f
        })
        content.addView(text("Music, your way.", 30f, Color.WHITE, true), margin(0, 8, 0, 4))
        content.addView(text("Discover a sound that feels like you.", 14f, muted, false), margin(0, 0, 0, 22))

        val search = EditText(this).apply {
            hint = "Search songs, artists and albums"
            setHintTextColor(muted)
            setTextColor(Color.WHITE)
            textSize = 14f
            singleLine = true
            setPadding(dp(16), 0, dp(16), 0)
            background = rounded(panel, 16)
        }
        content.addView(search, LinearLayout.LayoutParams(-1, dp(54)))

        content.addView(text("Made for your mood", 20f, Color.WHITE, true), margin(0, 28, 0, 12))
        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedGradient()
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }
        hero.addView(text("YOUR SOUND. YOUR SPACE.", 11f, Color.WHITE, true))
        hero.addView(text("Turn up the
feeling.", 28f, Color.WHITE, true), margin(0, 12, 0, 8))
        hero.addView(text("A fresh music experience is taking shape.", 13f, Color.WHITE, false))
        content.addView(hero, margin(0, 0, 0, 24))

        content.addView(text("Explore", 20f, Color.WHITE, true), margin(0, 0, 0, 12))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(feature("Discover", "Find your next favourite"), LinearLayout.LayoutParams(0, dp(112), 1f))
        row.addView(space(10), LinearLayout.LayoutParams(dp(10), 1))
        row.addView(feature("Your library", "Keep music organised"), LinearLayout.LayoutParams(0, dp(112), 1f))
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
        trackInfo.addView(text("Streaming sources coming next", 12f, muted, false), margin(0, 4, 0, 0))
        player.addView(trackInfo, LinearLayout.LayoutParams(0, -2, 1f))
        val play = Button(this).apply {
            text = "▶"
            textSize = 18f
            setTextColor(Color.WHITE)
            background = rounded(accent, 50)
            setOnClickListener {
                Toast.makeText(this@MainActivity, "Player engine is the next development step.", Toast.LENGTH_SHORT).show()
            }
        }
        player.addView(play, LinearLayout.LayoutParams(dp(48), dp(48)))
        content.addView(player)

        content.addView(text("Equalizer • Bass Boost • Themes", 12f, muted, false), margin(0, 14, 0, 8))
        page.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        page.addView(text("HOME        SEARCH        LIBRARY        SETTINGS", 11f, muted, true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, dp(6))
        })
        setContentView(page)
    }

    private fun feature(title: String, subtitle: String): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(panel, 16)
        setPadding(dp(14), dp(16), dp(10), dp(12))
        addView(text(title, 15f, Color.WHITE, true))
        addView(text(subtitle, 11f, muted, false), margin(0, 8, 0, 0))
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
        LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(l), dp(t), dp(r), dp(b))
        }

    private fun space(width: Int): View = View(this)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
