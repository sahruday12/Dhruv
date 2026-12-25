package com.sahruday.dhruv.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.sahruday.dhruv.ui.MainActivity

/**
 * Dhruv keeps exactly two system alarms, both pointing at [AlarmReceiver]:
 *  - ALARM: the next task ring.
 *  - HOUSEKEEPING: the next escalation re-fire / miss deadline / morning briefing.
 * Both use setAlarmClock. Measured on a OnePlus Nord CE 2 (OxygenOS 13): setExactAndAllowWhileIdle
 * alarms were registered with a flexible window (+1m30s for a 2-minute escalation, +1h for the
 * briefing), while setAlarmClock alarms stayed at window=0. Escalations are user-facing alarms, so
 * they get the alarm-clock guarantee too.
 * Whichever fires, the receiver re-runs [AlarmEngine.reconcile], which handles everything due and re-arms both.
 */
object AlarmScheduler {
    const val ACTION_FIRE = "com.sahruday.dhruv.action.FIRE"
    private const val RC_ALARM = 1
    private const val RC_HOUSEKEEPING = 2

    fun canScheduleExact(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
    }

    fun apply(context: Context, nextAlarmUtc: Long?, nextHousekeepingUtc: Long?) {
        val am = context.getSystemService(AlarmManager::class.java)
        val alarmPi = firePendingIntent(context, RC_ALARM)
        val housePi = firePendingIntent(context, RC_HOUSEKEEPING)

        arm(context, am, nextAlarmUtc, alarmPi)
        arm(context, am, nextHousekeepingUtc, housePi)
    }

    private fun arm(context: Context, am: AlarmManager, atUtc: Long?, pi: PendingIntent) {
        if (atUtc == null) {
            am.cancel(pi)
            return
        }
        try {
            if (canScheduleExact(context)) {
                am.setAlarmClock(AlarmManager.AlarmClockInfo(atUtc, showPendingIntent(context)), pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atUtc, pi)
            }
        } catch (e: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atUtc, pi)
        }
    }

    private fun firePendingIntent(context: Context, requestCode: Int): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            requestCode,
            Intent(context, AlarmReceiver::class.java).setAction(ACTION_FIRE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun showPendingIntent(context: Context): PendingIntent =
        PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
}
