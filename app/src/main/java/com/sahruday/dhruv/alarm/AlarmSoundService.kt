package com.sahruday.dhruv.alarm

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.content.ContextCompat

/**
 * Plays the alarm sound itself (looping, alarm volume) while a task rings, as a foreground service whose
 * notification is the alarm notification. Measured on the OnePlus: a channel sound is played by SystemUI's
 * single notification player, so the very next notification from any app (even Dhruv's own)
 * cut the alarm off after ~1 s. A MediaPlayer owned by Dhruv can't be interrupted that way.
 */
class AlarmSoundService : Service() {
    private val ringing = LinkedHashMap<Long, Int>() // taskId -> notification id
    private var player: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private var focus: AudioFocusRequest? = null
    private val handler = Handler(Looper.getMainLooper())
    private val safetyStop = Runnable { silence() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = pendingNotification
        val taskId = intent?.getLongExtra(EXTRA_TASK, -1L) ?: -1L
        val nid = intent?.getIntExtra(EXTRA_NID, 0) ?: 0
        if (notification == null || taskId < 0) {
            if (ringing.isEmpty()) stopSelf()
            return START_NOT_STICKY
        }
        pendingNotification = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(nid, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(nid, notification)
        }
        ringing[taskId] = nid
        play()
        return START_NOT_STICKY
    }

    private fun play() {
        handler.removeCallbacks(safetyStop)
        handler.postDelayed(safetyStop, MAX_RING_MS)
        if (player?.isPlaying == true) return
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val am = getSystemService(AudioManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(attrs).build()
                .also { am.requestAudioFocus(it) }
        }
        val uri = RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        player = runCatching {
            MediaPlayer().apply {
                setAudioAttributes(attrs)
                setDataSource(this@AlarmSoundService, uri)
                isLooping = true
                prepare()
                start()
            }
        }.getOrNull()
        startVibration()
    }

    private fun startVibration() {
        val v = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            getSystemService(VibratorManager::class.java).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Vibrator::class.java)
        }
        vibrator = v
        val effect = VibrationEffect.createWaveform(longArrayOf(0, 700, 500), 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            v.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
        } else {
            @Suppress("DEPRECATION")
            v.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
        }
    }

    /** Stops the sound but keeps the notification (the escalation re-fire rings again). */
    private fun silence() {
        player?.runCatching { stop(); release() }
        player = null
        vibrator?.cancel()
        focus?.let { getSystemService(AudioManager::class.java).abandonAudioFocusRequest(it) }
        focus = null
    }

    private fun stopTask(taskId: Long) {
        if (ringing.remove(taskId) == null) return
        if (ringing.isEmpty()) {
            silence()
            handler.removeCallbacks(safetyStop)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onDestroy() {
        silence()
        handler.removeCallbacks(safetyStop)
        if (instance === this) instance = null
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_TASK = "task_id"
        private const val EXTRA_NID = "nid"
        /** A ring stops sounding after this; the escalation re-fire (if not acknowledged) rings again. */
        private const val MAX_RING_MS = 3 * 60_000L

        @Volatile private var instance: AlarmSoundService? = null
        @Volatile private var pendingNotification: Notification? = null

        /**
         * Shows [notification] as id [nid] and plays the alarm until [stop]. Returns false if Android refused
         * to start the service (the caller then posts the notification with a channel sound instead).
         */
        fun ring(context: Context, taskId: Long, nid: Int, notification: Notification): Boolean {
            pendingNotification = notification
            val intent = Intent(context, AlarmSoundService::class.java).putExtra(EXTRA_TASK, taskId).putExtra(EXTRA_NID, nid)
            return try {
                ContextCompat.startForegroundService(context, intent)
                true
            } catch (e: IllegalStateException) {
                pendingNotification = null
                false
            } catch (e: SecurityException) {
                pendingNotification = null
                false
            }
        }

        /** Done / snooze / missed / deleted: stop ringing for this task. */
        fun stop(taskId: Long) {
            val s = instance ?: return
            Handler(Looper.getMainLooper()).post { s.stopTask(taskId) }
        }
    }
}
