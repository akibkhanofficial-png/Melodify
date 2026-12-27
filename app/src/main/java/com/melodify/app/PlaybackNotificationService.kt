package com.melodify.app

import android.app.Notification
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.net.HttpURLConnection
import java.net.URL
import android.os.IBinder
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer

class PlaybackNotificationService : Service() {
    companion object {
        const val ACTION_START = "com.melodify.app.action.START"
        const val ACTION_UPDATE = "com.melodify.app.action.UPDATE"
        const val ACTION_PLAY_PAUSE = "com.melodify.app.action.PLAY_PAUSE"
        const val ACTION_NEXT = "com.melodify.app.action.NEXT"
        const val ACTION_PREVIOUS = "com.melodify.app.action.PREVIOUS"
        const val ACTION_STOP = "com.melodify.app.action.STOP"
        const val ACTION_SET_SLEEP_TIMER = "com.melodify.app.action.SET_SLEEP_TIMER"
        const val ACTION_CANCEL_SLEEP_TIMER = "com.melodify.app.action.CANCEL_SLEEP_TIMER"
        const val ACTION_SET_SLEEP_TIMER_END_OF_TRACK = "com.melodify.app.action.SLEEP_TIMER_END_OF_TRACK"
        const val EXTRA_SLEEP_TIMER_MINUTES = "sleep_timer_minutes"
        @Volatile var sleepTimerEndAtMillis: Long = 0L
        @Volatile var sleepTimerEndOfTrack: Boolean = false
        @Volatile var sharedPlayer: ExoPlayer? = null
        @Volatile var trackTitle: String = "Melodify"
        @Volatile var trackArtist: String = "Unknown artist"
        @Volatile var trackLyric: String = ""
        @Volatile var trackArtworkUrl: String? = null
        private const val CHANNEL_ID = "melodify_playback"
        private const val NOTIFICATION_ID = 4107
    }

    private var playerListener: Player.Listener? = null
    private var skipFadeAnimator: ValueAnimator? = null
    private var attachedPlayer: ExoPlayer? = null
    private var mediaSession: MediaSession? = null
    private var notificationArtwork: Bitmap? = null
    private var artworkUrlLoading: String? = null
    private val timerHandler = Handler(Looper.getMainLooper())
    private var lastListeningStatsTickMs = 0L
    private var listeningRemainderMs = 0L
    private val mediaProgressRunnable = object : Runnable {
        override fun run() {
            val player = sharedPlayer
            if (player?.isPlaying == true) {
                recordBackgroundListeningTime()
                updateMediaSession()
                timerHandler.postDelayed(this, 1000L)
            } else {
                lastListeningStatsTickMs = 0L
                listeningRemainderMs = 0L
            }
        }
    }

    // Keep listening-time and per-track recap totals accurate while the Activity is
    // stopped. The notification service remains active for background playback.
    private fun recordBackgroundListeningTime() {
        // Use a monotonic clock for elapsed playback time so manual clock or
        // network time adjustments cannot distort listening-duration totals.
        val elapsedRealtimeNow = SystemClock.elapsedRealtime()
        val wallClockNow = System.currentTimeMillis()
        val previous = lastListeningStatsTickMs
        lastListeningStatsTickMs = elapsedRealtimeNow
        if (previous <= 0L) return
        val elapsedMs = (elapsedRealtimeNow - previous).coerceIn(0L, 2500L)
        val accumulatedMs = listeningRemainderMs + elapsedMs
        val elapsedSeconds = (accumulatedMs / 1000L).toInt()
        listeningRemainderMs = accumulatedMs % 1000L
        if (elapsedSeconds <= 0) return

        val prefs = getSharedPreferences("melodify_listening_stats", MODE_PRIVATE)
        val dayKey = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT)
            .format(java.util.Date(wallClockNow))
        val daily = runCatching {
            org.json.JSONObject(prefs.getString("daily_seconds", "{}") ?: "{}")
        }.getOrDefault(org.json.JSONObject())
        daily.put(dayKey, (daily.optInt(dayKey, 0) + elapsedSeconds).coerceAtMost(24 * 60 * 60))

        val dailyTracks = runCatching {
            org.json.JSONObject(prefs.getString("daily_track_seconds", "{}") ?: "{}")
        }.getOrDefault(org.json.JSONObject())
        val tracksForDay = runCatching { dailyTracks.optJSONObject(dayKey) ?: org.json.JSONObject() }
            .getOrDefault(org.json.JSONObject())
        // Include artist in the recap key so identically titled songs stay distinct.
        val title = trackTitle.trim().takeIf { it.isNotBlank() && it != "Melodify" }
        val artist = trackArtist.trim().takeIf { it.isNotBlank() && it != "Unknown artist" }
        val trackKey = when {
            title == null -> null
            artist == null -> title
            else -> "$title — $artist"
        }
        if (trackKey != null) {
            tracksForDay.put(trackKey, (tracksForDay.optInt(trackKey, 0) + elapsedSeconds).coerceAtMost(24 * 60 * 60))
            // Keep the per-day recap compact on devices with very large libraries.
            // The recap only displays the most-listened tracks, so retain the top 100.
            if (tracksForDay.length() > 100) {
                val rankedKeys = mutableListOf<Pair<String, Int>>()
                val trackIterator = tracksForDay.keys()
                while (trackIterator.hasNext()) {
                    val key = trackIterator.next()
                    rankedKeys.add(key to tracksForDay.optInt(key, 0))
                }
                rankedKeys.sortedBy { it.second }
                    .take(rankedKeys.size - 100)
                    .forEach { (key, _) -> tracksForDay.remove(key) }
            }
            dailyTracks.put(dayKey, tracksForDay)
        }
        val statsEditor = prefs.edit()
            .putString("daily_seconds", daily.toString())
            .putString("daily_track_seconds", dailyTracks.toString())
        // Keep the local recap store bounded. Weekly summaries only need recent
        // entries, while a 30-day window leaves room for useful history extensions.
        if (prefs.getString("last_stats_prune_day", null) != dayKey) {
            val cutoffCalendar = java.util.Calendar.getInstance().apply {
                timeInMillis = wallClockNow
                add(java.util.Calendar.DAY_OF_YEAR, -30)
            }
            val cutoffKey = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT)
                .format(cutoffCalendar.time)
            fun removeOldDays(json: org.json.JSONObject) {
                val iterator = json.keys()
                val expired = mutableListOf<String>()
                while (iterator.hasNext()) {
                    val storedDay = iterator.next()
                    if (storedDay.length == 10 && storedDay < cutoffKey) expired.add(storedDay)
                }
                expired.forEach(json::remove)
            }
            removeOldDays(daily)
            removeOldDays(dailyTracks)
            statsEditor
                .putString("daily_seconds", daily.toString())
                .putString("daily_track_seconds", dailyTracks.toString())
                .putString("last_stats_prune_day", dayKey)
        }
        statsEditor.apply()
    }
    private val sleepTimerRunnable = Runnable {
        sleepTimerEndAtMillis = 0L
        sleepTimerEndOfTrack = false
        sharedPlayer?.pause()
        refreshNotification()
    }

    override fun onCreate() {
        super.onCreate()
        mediaSession = MediaSession(this, "MelodifyPlayback").apply {
            setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS)
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() { sharedPlayer?.play(); refreshNotification(); scheduleMediaProgress() }
                override fun onPause() { sharedPlayer?.pause(); timerHandler.removeCallbacks(mediaProgressRunnable); refreshNotification() }
                override fun onSeekTo(pos: Long) {
                    sharedPlayer?.let { player ->
                        val duration = player.duration
                        if (duration > 0L) player.seekTo(pos.coerceIn(0L, duration))
                    }
                    updateMediaSession()
                    refreshNotification()
                }
                override fun onSkipToNext() { skipWithFade(true) }
                override fun onSkipToPrevious() { skipWithFade(false) }
                override fun onStop() {
                    sharedPlayer?.pause()
                    refreshNotification()
                }
            })
            isActive = true
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "Music playback", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Playback controls for Melodify"
                setShowBadge(false)
                // Allow the music controls to appear on the lock screen.
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY_PAUSE -> {
                sharedPlayer?.let { if (it.isPlaying) it.pause() else it.play() }
                if (sharedPlayer?.isPlaying == true) scheduleMediaProgress()
                else timerHandler.removeCallbacks(mediaProgressRunnable)
                refreshNotification()
            }
            ACTION_NEXT -> skipWithFade(true)
            ACTION_PREVIOUS -> skipWithFade(false)
            ACTION_STOP -> {
                timerHandler.removeCallbacks(sleepTimerRunnable)
                sleepTimerEndAtMillis = 0L
                sleepTimerEndOfTrack = false
                sharedPlayer?.stop()
                stopForeground(true)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_SET_SLEEP_TIMER -> {
                val minutes = intent.getIntExtra(EXTRA_SLEEP_TIMER_MINUTES, 0).coerceIn(1, 240)
                timerHandler.removeCallbacks(sleepTimerRunnable)
                sleepTimerEndOfTrack = false
                sharedPlayer?.setPauseAtEndOfMediaItems(!getSharedPreferences("melodify_settings", MODE_PRIVATE).getBoolean("gapless_playback", true))
                sleepTimerEndAtMillis = System.currentTimeMillis() + minutes * 60_000L
                timerHandler.postDelayed(sleepTimerRunnable, minutes * 60_000L)
                refreshNotification()
            }
            ACTION_CANCEL_SLEEP_TIMER -> {
                timerHandler.removeCallbacks(sleepTimerRunnable)
                sleepTimerEndAtMillis = 0L
                sleepTimerEndOfTrack = false
                sharedPlayer?.setPauseAtEndOfMediaItems(!getSharedPreferences("melodify_settings", MODE_PRIVATE).getBoolean("gapless_playback", true))
                refreshNotification()
            }
            ACTION_SET_SLEEP_TIMER_END_OF_TRACK -> {
                timerHandler.removeCallbacks(sleepTimerRunnable)
                sleepTimerEndAtMillis = 0L
                sleepTimerEndOfTrack = true
                sharedPlayer?.setPauseAtEndOfMediaItems(true)
                refreshNotification()
            }
            ACTION_START, ACTION_UPDATE, null -> {
                attachPlayerListener()
                // Publish fresh title/artist/duration/position before the notification
                // and lock-screen session are displayed for this track.
                updateMediaSession()
                startForeground(NOTIFICATION_ID, buildNotification())
                if (sharedPlayer?.isPlaying == true) scheduleMediaProgress()
                else timerHandler.removeCallbacks(mediaProgressRunnable)
            }
        }
        return START_STICKY
    }

    /** Keep notification/lock-screen skips consistent with the in-app transition fade. */
    private fun skipWithFade(forward: Boolean) {
        val player = sharedPlayer ?: return
        val hasTarget = if (forward) player.hasNextMediaItem() else player.hasPreviousMediaItem()
        if (!hasTarget) { refreshNotification(); return }
        skipFadeAnimator?.cancel()
        val prefs = getSharedPreferences("melodify_settings", MODE_PRIVATE)
        val fadeEnabled = prefs.getBoolean("transition_fade_pause", true)
        val fadeMs = prefs.getInt("transition_fade_ms", 350).coerceIn(0, 1500)
        val appVolume = prefs.getInt("fx_app_volume", 100).coerceIn(0, 100) / 100f
        val targetVolume = if (prefs.getBoolean("fx_exp_volume", false)) appVolume * appVolume else appVolume
        val wasPlaying = player.playWhenReady
        fun seekAndRestore() {
            if (forward) player.seekToNextMediaItem() else player.seekToPreviousMediaItem()
            player.volume = targetVolume
            refreshNotification()
        }
        if (!fadeEnabled || fadeMs <= 0 || !wasPlaying) { seekAndRestore(); return }
        val startVolume = player.volume
        skipFadeAnimator = ValueAnimator.ofFloat(startVolume, 0f).apply {
            duration = (fadeMs / 2L).coerceAtLeast(50L)
            addUpdateListener { if (sharedPlayer === player) player.volume = it.animatedValue as Float }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) { cancelled = true }
                override fun onAnimationEnd(animation: Animator) {
                    if (cancelled || sharedPlayer !== player) return
                    if (forward) player.seekToNextMediaItem() else player.seekToPreviousMediaItem()
                    skipFadeAnimator = ValueAnimator.ofFloat(0f, targetVolume).apply {
                        duration = (fadeMs / 2L).coerceAtLeast(50L)
                        addUpdateListener { if (sharedPlayer === player) player.volume = it.animatedValue as Float }
                        addListener(object : AnimatorListenerAdapter() {
                            override fun onAnimationEnd(animation: Animator) { refreshNotification() }
                        })
                        start()
                    }
                }
            })
            start()
        }
    }

    private fun attachPlayerListener() {
        val player = sharedPlayer ?: return
        if (attachedPlayer === player && playerListener != null) return
        attachedPlayer?.let { oldPlayer -> playerListener?.let { oldPlayer.removeListener(it) } }
        playerListener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) {
                    scheduleMediaProgress()
                } else {
                    timerHandler.removeCallbacks(mediaProgressRunnable)
                    // Do not count time spent paused when playback resumes.
                    lastListeningStatsTickMs = 0L
                    listeningRemainderMs = 0L
                }
                completeEndOfTrackSleepTimerIfReady()
                refreshNotification()
            }
            override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                // MainActivity updates shared track metadata on the same player transition.
                // Defer one main-loop turn so the lock-screen session sees the new title/artwork.
                timerHandler.post {
                    updateMediaSession()
                    refreshNotification()
                }
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) sharedPlayer?.pause()
                completeEndOfTrackSleepTimerIfReady()
                refreshNotification()
            }
        }
        player.addListener(playerListener!!)
        attachedPlayer = player
    }

    private fun completeEndOfTrackSleepTimerIfReady() {
        if (!sleepTimerEndOfTrack) return
        val player = sharedPlayer ?: return
        val duration = player.duration
        if (!player.isPlaying && duration > 0L && player.currentPosition >= duration - 500L) {
            sleepTimerEndOfTrack = false
            player.setPauseAtEndOfMediaItems(!getSharedPreferences("melodify_settings", MODE_PRIVATE).getBoolean("gapless_playback", true))
        }
    }

    private fun refreshNotification() {
        updateMediaSession()
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val player = sharedPlayer
        val playing = player?.isPlaying == true
        val openApp = PendingIntent.getActivity(
            this, 100, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        mediaSession?.setSessionActivity(openApp)
        loadNotificationArtworkIfNeeded()
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            Notification.Builder(this).setPriority(Notification.PRIORITY_LOW)
        }
        return builder
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(trackTitle.substringBefore(" — ").ifBlank { trackTitle })
            .setLargeIcon(notificationArtwork)
            .setContentText(
                listOf(
                    trackArtist.takeIf { it.isNotBlank() && it != "Unknown artist" },
                    trackLyric.takeIf { it.isNotBlank() } ?: if (playing) "Playing" else "Paused"
                ).filterNotNull().joinToString(" • ")
            )
            .setContentIntent(openApp)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setOngoing(playing)
            .addAction(android.R.drawable.ic_media_previous, "Previous", actionPendingIntent(ACTION_PREVIOUS, 101))
            .addAction(if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (playing) "Pause" else "Play", actionPendingIntent(ACTION_PLAY_PAUSE, 102))
            .addAction(android.R.drawable.ic_media_next, "Next", actionPendingIntent(ACTION_NEXT, 103))
            .setStyle(Notification.MediaStyle().setMediaSession(mediaSession?.sessionToken).setShowActionsInCompactView(0, 1, 2))
            .build()
    }

    private fun loadNotificationArtworkIfNeeded() {
        val imageUrl = trackArtworkUrl?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
        if (imageUrl == artworkUrlLoading) return
        artworkUrlLoading = imageUrl
        notificationArtwork = null
        if (imageUrl == null) return
        Thread {
            val bitmap = runCatching {
                val connection = (URL(imageUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 5000
                    readTimeout = 5000
                    instanceFollowRedirects = true
                }
                try {
                    connection.inputStream.use { input ->
                        // Notification artwork is displayed as a small square. Bound the
                        // download and decode near its display size instead of retaining
                        // a potentially huge provider image in memory.
                        val output = java.io.ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        var totalBytes = 0
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            totalBytes += count
                            if (totalBytes > 8 * 1024 * 1024) throw java.io.IOException("Artwork image exceeds 8 MB")
                            output.write(buffer, 0, count)
                        }
                        val imageBytes = output.toByteArray()
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, bounds)
                        var sampleSize = 1
                        while (bounds.outWidth / sampleSize > 512 || bounds.outHeight / sampleSize > 512) {
                            sampleSize *= 2
                        }
                        val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
                        BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, options)
                    }
                } finally {
                    connection.disconnect()
                }
            }.getOrNull()
            timerHandler.post {
                if (trackArtworkUrl == imageUrl && artworkUrlLoading == imageUrl && bitmap != null) {
                    notificationArtwork = bitmap
                    refreshNotification()
                } else {
                    // A track may change (or the service may stop) while the image
                    // is downloading. Discard decoded bitmaps that can no longer be used.
                    bitmap?.takeIf { !it.isRecycled }?.recycle()
                }
            }
        }.start()
    }

    private fun updateMediaSession() {
        val session = mediaSession ?: return
        val player = sharedPlayer
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, trackTitle.substringBefore(" — ").ifBlank { trackTitle })
                .putString(MediaMetadata.METADATA_KEY_ARTIST, trackArtist)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, player?.duration?.takeIf { it > 0L } ?: 0L)
                .apply { notificationArtwork?.let { putBitmap(MediaMetadata.METADATA_KEY_ART, it) } }
                .build()
        )
        val state = when {
            player == null -> PlaybackState.STATE_NONE
            player.isPlaying -> PlaybackState.STATE_PLAYING
            player.playbackState == Player.STATE_BUFFERING -> PlaybackState.STATE_BUFFERING
            player.playbackState == Player.STATE_READY -> PlaybackState.STATE_PAUSED
            else -> PlaybackState.STATE_STOPPED
        }
        val actions = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT or
            PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_STOP
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(actions)
                .setState(state, player?.currentPosition ?: 0L, if (player?.isPlaying == true) (player.playbackParameters.speed) else 0f, SystemClock.elapsedRealtime())
                .build()
        )
        if (!session.isActive) session.isActive = true
    }

    private fun scheduleMediaProgress() {
        timerHandler.removeCallbacks(mediaProgressRunnable)
        if (sharedPlayer?.isPlaying == true) timerHandler.postDelayed(mediaProgressRunnable, 1000L)
    }

    private fun actionPendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, PlaybackNotificationService::class.java).setAction(action)
        return PendingIntent.getService(
            this, requestCode, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // Swiping the app task away must not interrupt active music. If playback is
    // already paused/stopped, remove the foreground notification and shut down.
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (sharedPlayer?.isPlaying != true) {
            stopForeground(true)
            stopSelf()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        timerHandler.removeCallbacks(sleepTimerRunnable)
        timerHandler.removeCallbacks(mediaProgressRunnable)
        skipFadeAnimator?.cancel()
        skipFadeAnimator = null
        sleepTimerEndAtMillis = 0L
        sleepTimerEndOfTrack = false
        attachedPlayer?.let { player -> playerListener?.let { player.removeListener(it) } }
        playerListener = null
        attachedPlayer = null
        mediaSession?.isActive = false
        notificationArtwork = null
        artworkUrlLoading = null
        mediaSession?.release()
        mediaSession = null
        super.onDestroy()
    }
}
