package com.sahruday.dhruv.data

import android.content.Context
import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID

/** Small settings that don't need a table. */
class Prefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("dhruv_prefs", Context.MODE_PRIVATE)

    var lastZoneId: String?
        get() = sp.getString(KEY_ZONE, null)
        set(value) = sp.edit().putString(KEY_ZONE, value).apply()

    /** Wall-clock briefing time; follows the user's current zone. */
    var briefingTime: LocalTime
        get() = LocalTime.of(sp.getInt(KEY_BRIEF_H, 7), sp.getInt(KEY_BRIEF_M, 0))
        set(value) = sp.edit().putInt(KEY_BRIEF_H, value.hour).putInt(KEY_BRIEF_M, value.minute).apply()

    /** When the last briefing was posted (Phase 5 uses instants so travel in either direction works). */
    var lastBriefingUtc: Long?
        get() = sp.getLong(KEY_BRIEF_UTC, 0L).takeIf { it > 0L }
        set(value) = sp.edit().putLong(KEY_BRIEF_UTC, value ?: 0L).apply()

    /** Read the briefing aloud (text-to-speech). */
    var briefingSpeak: Boolean
        get() = sp.getBoolean(KEY_BRIEF_SPEAK, true)
        set(value) = sp.edit().putBoolean(KEY_BRIEF_SPEAK, value).apply()

    /** Before Phase 5 (date-based); read once to seed [lastBriefingUtc]. */
    var lastBriefingDate: LocalDate?
        get() = sp.getString(KEY_BRIEF_DATE, null)?.let(LocalDate::parse)
        set(value) = sp.edit().putString(KEY_BRIEF_DATE, value?.toString()).apply()

    // --- Assistant server (Phase 3) ---

    /** e.g. http://127.0.0.1:8787 with `adb reverse tcp:8787 tcp:8787`. */
    var serverUrl: String
        get() = sp.getString(KEY_SERVER_URL, null) ?: DEFAULT_SERVER_URL
        set(value) = sp.edit().putString(KEY_SERVER_URL, value.trim().trimEnd('/')).apply()

    /** Dhruv's own bearer token (DHRUV_TOKEN on the server). Not the Gemini key, which never leaves the server. */
    var serverToken: String
        get() = sp.getString(KEY_SERVER_TOKEN, null).orEmpty()
        set(value) = sp.edit().putString(KEY_SERVER_TOKEN, value.trim()).apply()

    /** Home zone ("origin_tz"): where the people you call live. Fixed-time tasks default to it. */
    var homeZone: String
        get() = sp.getString(KEY_HOME_ZONE, null) ?: DEFAULT_HOME_ZONE
        set(value) = sp.edit().putString(KEY_HOME_ZONE, value.trim()).apply()

    /** Stable per-install id for last-write-wins tie breaks and the conflict log. */
    val deviceId: String
        get() = sp.getString(KEY_DEVICE_ID, null) ?: UUID.randomUUID().toString().also {
            sp.edit().putString(KEY_DEVICE_ID, it).apply()
        }

    /** Server sequence number from the last successful sync. */
    var syncCursor: Long
        get() = sp.getLong(KEY_SYNC_CURSOR, 0L)
        set(value) = sp.edit().putLong(KEY_SYNC_CURSOR, value).apply()

    /** Highest updated_utc already pushed; newer local rows are pushed on the next sync. */
    var lastPushedUtc: Long
        get() = sp.getLong(KEY_LAST_PUSHED, 0L)
        set(value) = sp.edit().putLong(KEY_LAST_PUSHED, value).apply()

    var lastSyncUtc: Long
        get() = sp.getLong(KEY_LAST_SYNC, 0L)
        set(value) = sp.edit().putLong(KEY_LAST_SYNC, value).apply()

    val isServerConfigured: Boolean get() = serverToken.isNotEmpty() && serverUrl.isNotEmpty()

    companion object {
        const val DEFAULT_SERVER_URL = "http://127.0.0.1:8787"
        const val DEFAULT_HOME_ZONE = "Asia/Kolkata"
        private const val KEY_ZONE = "last_zone_id"
        private const val KEY_BRIEF_H = "briefing_hour"
        private const val KEY_BRIEF_M = "briefing_minute"
        private const val KEY_BRIEF_DATE = "last_briefing_date"
        private const val KEY_BRIEF_UTC = "last_briefing_utc"
        private const val KEY_BRIEF_SPEAK = "briefing_speak"
        private const val KEY_SERVER_URL = "server_url"
        private const val KEY_SERVER_TOKEN = "server_token"
        private const val KEY_HOME_ZONE = "home_zone"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_SYNC_CURSOR = "sync_cursor"
        private const val KEY_LAST_PUSHED = "last_pushed_utc"
        private const val KEY_LAST_SYNC = "last_sync_utc"
    }
}
