package com.sahruday.dhruv.notify

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.text.format.DateFormat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.sahruday.dhruv.R
import com.sahruday.dhruv.alarm.ActionReceiver
import com.sahruday.dhruv.alarm.AlarmEngine
import com.sahruday.dhruv.alarm.AlarmSoundService
import com.sahruday.dhruv.data.Task
import com.sahruday.dhruv.time.Briefing
import com.sahruday.dhruv.time.TimeEngine
import com.sahruday.dhruv.ui.MainActivity
import com.sahruday.dhruv.ui.AlarmActivity
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.time.ZoneId

/**
 * All of Dhruv's notifications. An alarm's text is always "Dhruv · <task> — <time> <zone label>".
 */
object Notifier {
    /** Fallback only: used if Android won't start AlarmSoundService (channel sound, can be cut off). */
    const val CHANNEL_ALARM = "dhruv_alarm_v1"
    /** Normal ringing: silent channel, AlarmSoundService plays the sound and vibration itself. */
    const val CHANNEL_ALARM_SILENT = "dhruv_alarm_v2"
    const val CHANNEL_BRIEFING = "dhruv_briefing_v1"
    /** Channel of older versions, removed on start. */
    private const val OLD_CHANNEL = "dhruv_watch_v1"
    /** Silent "Reading your briefing…" notification of BriefingSpeaker. */
    const val CHANNEL_SPEAKING = "dhruv_speaking_v1"
    private const val BRIEFING_ID = 1
    private const val TITLE = "Dhruv"

    fun createChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        val sound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val alarm = NotificationChannel(CHANNEL_ALARM, "Alarms and tasks", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Rings for tasks."
            setSound(sound, attrs)
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 600, 400, 600, 400, 600)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        val briefing = NotificationChannel(CHANNEL_BRIEFING, "Morning briefing", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "Daily summary of missed items and today's tasks."
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        val ringing = NotificationChannel(CHANNEL_ALARM_SILENT, "Ringing alarms", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Shown while a task rings. Dhruv plays the alarm sound itself, on the alarm volume."
            setSound(null, null)
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        val speaking = NotificationChannel(CHANNEL_SPEAKING, "Reading the briefing aloud", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Shown while Dhruv reads your briefing, with a Stop button."
            setSound(null, null)
        }
        nm.createNotificationChannels(listOf(alarm, ringing, briefing, speaking))
        nm.deleteNotificationChannel(OLD_CHANNEL)
    }

    fun canPost(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun taskNotificationId(taskId: Long): Int = (taskId % 1_000_000L).toInt() + 100

    /**
     * Android mutes an app's notification if another of its notifications alerted less than ~1 s before
     * ("Muting recently noisy" in NotificationManagerService). Every alerting post goes through here,
     * at least [ALERT_GAP_MS] apart, in the order requested.
     */
    private const val ALERT_GAP_MS = 1_300L
    private val alertHandler = Handler(Looper.getMainLooper())
    private var nextAlertSlotUtc = 0L

    /**
     * Runs [block] at the next free slot, [extraGapMs] beyond the usual gap. Also used to start reading the
     * briefing aloud ~3 s after its notification, once the notification sound is over.
     */
    fun postSpaced(extraGapMs: Long = 0L, block: () -> Unit) {
        val delay = synchronized(this) {
            val now = SystemClock.elapsedRealtime()
            val at = maxOf(now, nextAlertSlotUtc + extraGapMs)
            nextAlertSlotUtc = at + ALERT_GAP_MS
            at - now
        }
        if (delay == 0L && Looper.myLooper() == Looper.getMainLooper()) block() else alertHandler.postDelayed(block, delay)
    }

    /** How long until every spaced post queued so far has been made (receivers wait this long before finishing). */
    fun msUntilPostsDone(): Long = synchronized(this) {
        maxOf(0L, nextAlertSlotUtc - ALERT_GAP_MS - SystemClock.elapsedRealtime())
    }

    /**
     * Posts (or re-posts, for an escalation) the ringing alarm: insistent alarm sound and the full-screen
     * ring screen.
     */
    fun showRinging(context: Context, task: Task, userZone: ZoneId) {
        if (!canPost(context)) return
        val is24h = DateFormat.is24HourFormat(context)
        val due = TimeEngine.dueInstant(task, userZone)
        val line = TimeEngine.alertLine(task, userZone, is24h)
        val nid = taskNotificationId(task.id)


        val ringScreen = PendingIntent.getActivity(
            context,
            nid,
            AlarmActivity.intent(context, task.id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_ALARM)
            .setSmallIcon(R.drawable.ic_stat_dhruv)
            .setContentTitle(TITLE)
            .setContentText(line)
            .setTicker(line)
            .setStyle(NotificationCompat.BigTextStyle().bigText(line))
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setWhen(due.toEpochMilli())
            .setShowWhen(true)
            .setAutoCancel(false)
            .setContentIntent(ringScreen)
            .setFullScreenIntent(ringScreen, true)
            .addAction(0, "Done", ActionReceiver.pendingIntent(context, task.id, ActionReceiver.ACTION_DONE))
            .addAction(0, "Snooze 10m", ActionReceiver.pendingIntent(context, task.id, ActionReceiver.ACTION_SNOOZE_10))
            .addAction(0, "Snooze 1h", ActionReceiver.pendingIntent(context, task.id, ActionReceiver.ACTION_SNOOZE_60))

        if (task.fireCount > 1) {
            builder.setSubText("Reminder ${task.fireCount} of ${AlarmEngine.MAX_REFIRES + 1}")
        }

        val silent = builder.setChannelId(CHANNEL_ALARM_SILENT).build()
        val loud = builder.setChannelId(CHANNEL_ALARM).build().apply { flags = flags or Notification.FLAG_INSISTENT }
        postSpaced {
            // Dhruv plays the alarm itself so no other notification can cut the sound off.
            if (!AlarmSoundService.ring(context, task.id, nid, silent)) {
                try {
                    val nm = NotificationManagerCompat.from(context)
                    nm.cancel(nid)
                    nm.notify(nid, loud)
                } catch (e: SecurityException) {
                    // Notification permission revoked between the check and the post; the setup screen shows it.
                }
            }
        }
    }

    fun cancelTask(context: Context, taskId: Long) {
        AlarmSoundService.stop(taskId)
        val nm = NotificationManagerCompat.from(context)
        nm.cancel(taskNotificationId(taskId))
    }

    /**
     * The briefing notification: the content text is a short summary,
     * the expanded view lists every missed and pending item.
     */
    fun showBriefing(context: Context, content: Briefing.Content) {
        if (!canPost(context)) return
        val details = content.lines.ifEmpty { listOf("Nothing missed, nothing scheduled today.") }.joinToString("\n")
        val style = NotificationCompat.BigTextStyle().bigText(content.summary + "\n\n" + details)
        val open = PendingIntent.getActivity(
            context,
            BRIEFING_ID,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_BRIEFING)
            .setSmallIcon(R.drawable.ic_stat_dhruv)
            .setContentTitle(TITLE)
            .setContentText(content.summary)
            .setTicker(content.summary)
            .setStyle(style)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        postSpaced {
            try {
                // Fresh post, not an update: yesterday's briefing is often still in the shade.
                val nm = NotificationManagerCompat.from(context)
                nm.cancel(BRIEFING_ID)
                nm.notify(BRIEFING_ID, notification)
            } catch (e: SecurityException) {
                // See showRinging.
            }
        }
    }
}
