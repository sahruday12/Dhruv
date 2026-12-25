package com.sahruday.dhruv.security

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Tracks when the owner must prove themselves with a fingerprint again:
 *  - first launch / reinstall: no Keystore key (allowBackup=false, so a reinstall also wipes app data);
 *  - force-stop: detected on the next process start from ApplicationExitInfo (Android 11+);
 *  - new fingerprint enrolled: the Keystore key is invalidated;
 *  - borderline voice score: decided per request by [GatePolicy].
 * A successful BiometricPrompt clears the recheck and opens a short owner session for typed requests.
 */
object OwnerState {
    const val SESSION_MS = 5 * 60_000L
    private const val PREFS = "dhruv_owner"
    private const val KEY_RECHECK = "recheck_reason"
    private const val KEY_EXIT_CHECKED = "exit_checked_utc"
    private const val KEY_REGISTERED_KEY = "registered_public_key"

    @Volatile private var lastBiometricUtc = 0L

    private val _recheck = MutableStateFlow<String?>(null)
    /** Non-null = a fingerprint is required before anything else, with the reason to show. */
    val recheck: StateFlow<String?> = _recheck.asStateFlow()

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Called once per process start (DhruvApp.onCreate). */
    fun onProcessStart(context: Context) {
        val p = prefs(context)
        var reason = p.getString(KEY_RECHECK, null)
        if (!DeviceKey.exists()) reason = "First launch or reinstall: confirm it's you"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val since = p.getLong(KEY_EXIT_CHECKED, 0L)
            val am = context.getSystemService(ActivityManager::class.java)
            val exits = runCatching { am.getHistoricalProcessExitReasons(context.packageName, 0, 10) }.getOrDefault(emptyList())
            if (exits.any { it.timestamp > since && it.reason == ApplicationExitInfo.REASON_USER_REQUESTED }) {
                reason = "Dhruv was force-stopped: confirm it's you"
            }
            p.edit().putLong(KEY_EXIT_CHECKED, System.currentTimeMillis()).apply()
        }
        p.edit().putString(KEY_RECHECK, reason).apply()
        _recheck.value = reason
    }

    fun requireRecheck(context: Context, reason: String) {
        prefs(context).edit().putString(KEY_RECHECK, reason).apply()
        _recheck.value = reason
    }

    fun biometricPassed(context: Context) {
        lastBiometricUtc = System.currentTimeMillis()
        prefs(context).edit().remove(KEY_RECHECK).apply()
        _recheck.value = null
    }

    val sessionFresh: Boolean get() = System.currentTimeMillis() - lastBiometricUtc < SESSION_MS

    /** The public key the server has on file (to know whether registration is needed). */
    fun registeredKey(context: Context): String? = prefs(context).getString(KEY_REGISTERED_KEY, null)

    fun setRegisteredKey(context: Context, key: String?) {
        prefs(context).edit().putString(KEY_REGISTERED_KEY, key).apply()
    }
}
