package com.sahruday.dhruv.ui

import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.core.app.NotificationManagerCompat
import com.sahruday.dhruv.alarm.AlarmScheduler
import com.sahruday.dhruv.notify.Notifier
import com.sahruday.dhruv.security.BiometricGate

/** Everything that must be true for Dhruv to ring reliably with the screen off on a OnePlus/Oppo/Realme phone. */
data class SetupHealth(
    val notificationsOn: Boolean,
    val alarmChannelOn: Boolean,
    val exactAlarms: Boolean,
    val batteryUnrestricted: Boolean,
    val fullScreenAllowed: Boolean,
    val strongBiometric: Boolean,
) {
    val allGood: Boolean
        get() = notificationsOn && alarmChannelOn && exactAlarms && batteryUnrestricted && fullScreenAllowed && strongBiometric

    companion object {
        fun check(context: Context): SetupHealth {
            val nm = context.getSystemService(NotificationManager::class.java)
            val channel = nm.getNotificationChannel(Notifier.CHANNEL_ALARM)
            val power = context.getSystemService(PowerManager::class.java)
            return SetupHealth(
                notificationsOn = Notifier.canPost(context) && NotificationManagerCompat.from(context).areNotificationsEnabled(),
                alarmChannelOn = channel == null || channel.importance >= NotificationManager.IMPORTANCE_HIGH,
                exactAlarms = AlarmScheduler.canScheduleExact(context),
                batteryUnrestricted = power.isIgnoringBatteryOptimizations(context.packageName),
                fullScreenAllowed = Build.VERSION.SDK_INT < 34 || nm.canUseFullScreenIntent(),
                strongBiometric = BiometricGate.isReady(context),
            )
        }
    }
}

object SettingsIntents {
    private fun pkg(context: Context) = Uri.parse("package:${context.packageName}")

    fun appInfo(context: Context) =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg(context))

    fun notifications(context: Context) =
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)

    fun alarmChannel(context: Context) =
        Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            .putExtra(Settings.EXTRA_CHANNEL_ID, Notifier.CHANNEL_ALARM)

    fun exactAlarms(context: Context): Intent =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, pkg(context))
        } else {
            appInfo(context)
        }

    @SuppressLint("BatteryLife")
    fun ignoreBatteryOptimizations(context: Context) =
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkg(context))

    fun fullScreen(context: Context): Intent =
        if (Build.VERSION.SDK_INT >= 34) {
            Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, pkg(context))
        } else {
            appInfo(context)
        }

    fun enrolBiometric(): Intent =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Intent(Settings.ACTION_BIOMETRIC_ENROLL).putExtra(Settings.EXTRA_BIOMETRIC_AUTHENTICATORS_ALLOWED, BIOMETRIC_STRONG)
        } else {
            Intent(Settings.ACTION_SECURITY_SETTINGS)
        }

    /**
     * OnePlus / Oppo / Realme auto-launch ("autostart") screens. These are private OEM screens with no
     * public API: component names change between ColorOS/OxygenOS versions and some builds don't export
     * them. Each is tried in turn; if none opens, [openAutostart] falls back to Dhruv's App info page,
     * where "Battery usage → Allow background activity / Allow auto launch" lives on current versions.
     */
    private val AUTOSTART_COMPONENTS = listOf(
        "com.coloros.safecenter" to "com.coloros.safecenter.permission.startup.StartupAppListActivity",
        "com.coloros.safecenter" to "com.coloros.safecenter.startupapp.StartupAppListActivity",
        "com.oplus.safecenter" to "com.oplus.safecenter.permission.startup.StartupAppListActivity",
        "com.oppo.safe" to "com.oppo.safe.permission.startup.StartupAppListActivity",
        "com.oneplus.security" to "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity",
    )

    val isOplusFamily: Boolean
        get() = Build.MANUFACTURER.lowercase() in setOf("oneplus", "oppo", "realme")

    /** Returns true if an OEM auto-launch screen opened, false if it fell back to App info. */
    fun openAutostart(context: Context): Boolean {
        for ((pkg, cls) in AUTOSTART_COMPONENTS) {
            val intent = Intent().setClassName(pkg, cls).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(intent)
                return true
            } catch (e: ActivityNotFoundException) {
                // Try the next known location.
            } catch (e: SecurityException) {
                // Present but not exported on this build.
            }
        }
        context.startActivity(appInfo(context))
        return false
    }

    /** Opens [intent]; falls back to Dhruv's App info page if this ROM doesn't have that screen. */
    fun open(context: Context, intent: Intent) {
        try {
            context.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            context.startActivity(appInfo(context))
        } catch (e: SecurityException) {
            context.startActivity(appInfo(context))
        }
    }
}
