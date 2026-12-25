package com.sahruday.dhruv.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.sahruday.dhruv.notify.Notifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

/** Runs suspend work from a receiver, keeping the process alive until it finishes. */
private fun BroadcastReceiver.runAsync(block: suspend () -> Unit) {
    val pending = goAsync()
    receiverScope.launch {
        try {
            block()
            // Notifier spaces alerting posts ~1.3 s apart (so the alarm's sound isn't muted); stay alive until they're out.
            delay(Notifier.msUntilPostsDone() + 300)
        } finally {
            pending.finish()
        }
    }
}

/** Fired by both of Dhruv's system alarms (task ring and housekeeping/escalation). */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        runAsync { AlarmEngine.reconcile(context) }
    }
}

/** Done / Snooze 10m / Snooze 1h, from the notification or ring screen. Writes straight to Room. */
class ActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val taskId = intent.getLongExtra(EXTRA_TASK_ID, -1L)
        if (taskId < 0) return
        runAsync {
            when (intent.action) {
                ACTION_DONE -> AlarmEngine.markDone(context, taskId)
                ACTION_SNOOZE_10 -> AlarmEngine.snooze(context, taskId, 10)
                ACTION_SNOOZE_60 -> AlarmEngine.snooze(context, taskId, 60)
            }
        }
    }

    companion object {
        const val ACTION_DONE = "com.sahruday.dhruv.action.DONE"
        const val ACTION_SNOOZE_10 = "com.sahruday.dhruv.action.SNOOZE_10"
        const val ACTION_SNOOZE_60 = "com.sahruday.dhruv.action.SNOOZE_60"
        const val EXTRA_TASK_ID = "task_id"

        private fun code(action: String): Int = when (action) {
            ACTION_DONE -> 0
            ACTION_SNOOZE_10 -> 1
            else -> 2
        }

        fun pendingIntent(context: Context, taskId: Long, action: String): PendingIntent =
            PendingIntent.getBroadcast(
                context,
                Notifier.taskNotificationId(taskId) * 4 + code(action),
                Intent(context, ActionReceiver::class.java)
                    .setAction(action)
                    .putExtra(EXTRA_TASK_ID, taskId),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
    }
}

/**
 * Reboot (incl. OEM quick-boot), app update, and exact-alarm permission changes:
 * AlarmManager forgets alarms on reboot, so recompute every ring time and re-arm.
 * After a boot or app update, still-ringing alarms are re-posted (their notifications don't survive either).
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            ACTION_QUICKBOOT_POWERON,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            -> runAsync { AlarmEngine.reconcile(context, repostRinging = true) }

            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED,
            -> runAsync { AlarmEngine.reconcile(context) }
        }
    }

    private companion object {
        const val ACTION_QUICKBOOT_POWERON = "android.intent.action.QUICKBOOT_POWERON"
    }
}

/**
 * TIMEZONE_CHANGED is debounced against the persisted ZoneId: only a real change recomputes
 * FOLLOW_USER tasks into the new zone and re-arms all alarms. TIME_SET (manual clock change)
 * always re-arms, since every pending instant may now be in the past or far future.
 */
class TimeZoneChangeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_TIMEZONE_CHANGED -> runAsync { AlarmEngine.onTimeZoneBroadcast(context) }
            Intent.ACTION_TIME_CHANGED -> runAsync { AlarmEngine.reconcile(context) }
        }
    }
}
