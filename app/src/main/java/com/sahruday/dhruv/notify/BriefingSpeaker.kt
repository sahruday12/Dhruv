package com.sahruday.dhruv.notify

import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.sahruday.dhruv.R
import java.util.Locale

/**
 * Reads the morning briefing aloud with Android's text-to-speech, as a short foreground service so it
 * finishes even with the screen off. Its own small, silent "Reading…" notification has a Stop button.
 */
class BriefingSpeaker : Service(), TextToSpeech.OnInitListener {
    private var tts: TextToSpeech? = null
    private var text: String? = null
    private val handler = Handler(Looper.getMainLooper())
    private val giveUp = Runnable { finish() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            finish()
            return START_NOT_STICKY
        }
        val stop = PendingIntent.getService(
            this, 0, Intent(this, BriefingSpeaker::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(this, Notifier.CHANNEL_SPEAKING)
            .setSmallIcon(R.drawable.ic_stat_dhruv)
            .setContentTitle("Dhruv")
            .setContentText("Reading your briefing…")
            .setOngoing(true)
            .setSilent(true)
            .addAction(0, "Stop", stop)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        text = intent?.getStringExtra(EXTRA_TEXT)
        if (text.isNullOrBlank()) {
            finish()
            return START_NOT_STICKY
        }
        handler.removeCallbacks(giveUp)
        handler.postDelayed(giveUp, MAX_MS)
        val existing = tts
        if (existing == null) tts = TextToSpeech(this, this) else speak(existing)
        return START_NOT_STICKY
    }

    override fun onInit(status: Int) {
        val t = tts
        if (status != TextToSpeech.SUCCESS || t == null) {
            finish()
            return
        }
        // Indian English if installed, else any English voice.
        val india = Locale("en", "IN")
        if (t.isLanguageAvailable(india) >= TextToSpeech.LANG_AVAILABLE) t.language = india else t.language = Locale.ENGLISH
        t.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
        )
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) {
                handler.post { finish() }
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                handler.post { finish() }
            }
        })
        speak(t)
    }

    private fun speak(t: TextToSpeech) {
        val params = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1f) }
        t.speak(text, TextToSpeech.QUEUE_FLUSH, params, UTTERANCE)
    }

    private fun finish() {
        handler.removeCallbacks(giveUp)
        tts?.runCatching { stop(); shutdown() }
        tts = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        handler.removeCallbacks(giveUp)
        tts?.runCatching { stop(); shutdown() }
        tts = null
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_TEXT = "text"
        private const val ACTION_STOP = "com.sahruday.dhruv.STOP_BRIEFING"
        private const val UTTERANCE = "dhruv_briefing"
        private const val NOTIFICATION_ID = 3
        private const val MAX_MS = 2 * 60_000L

        /** True when the phone is on silent/vibrate or Do Not Disturb: the scheduled briefing then stays quiet. */
        fun phoneIsQuiet(context: Context): Boolean {
            val am = context.getSystemService(AudioManager::class.java)
            val nm = context.getSystemService(NotificationManager::class.java)
            return am.ringerMode != AudioManager.RINGER_MODE_NORMAL ||
                nm.currentInterruptionFilter > NotificationManager.INTERRUPTION_FILTER_ALL
        }

        /** Returns false if Android wouldn't start the speaker (the notification is still shown). */
        fun speak(context: Context, text: String): Boolean = try {
            ContextCompat.startForegroundService(context, Intent(context, BriefingSpeaker::class.java).putExtra(EXTRA_TEXT, text))
            true
        } catch (e: IllegalStateException) {
            false
        } catch (e: SecurityException) {
            false
        }
    }
}
