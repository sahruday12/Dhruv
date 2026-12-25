package com.sahruday.dhruv.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID

/**
 * FOLLOW_USER: wall-clock local_time, interpreted in whatever zone the phone is in now (moves with you).
 * FIXED_INSTANT: a real moment, utc_epoch; local_time + anchor_tz record how it was entered.
 */
enum class TzPolicy { FOLLOW_USER, FIXED_INSTANT }

/** Spec statuses. "Ringing" isn't a status: it's PENDING/SNOOZED with ringing_since_utc set. */
enum class TaskStatus { PENDING, SNOOZED, DONE, MISSED }

@Entity(
    tableName = "tasks",
    indices = [Index("status"), Index("dedup_key")],
)
data class Task(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** Stable id for future server sync. */
    val uid: String = UUID.randomUUID().toString(),
    val title: String,
    @ColumnInfo(name = "tz_policy") val tzPolicy: TzPolicy,
    /** IANA zone ID. FIXED_INSTANT: zone the time belongs to. FOLLOW_USER: zone it was created in (informational). */
    @ColumnInfo(name = "anchor_tz") val anchorTz: String,
    /** Wall-clock date-time of the current occurrence (in anchor_tz for FIXED_INSTANT). */
    @ColumnInfo(name = "local_time") val localTime: LocalDateTime,
    /** UTC epoch millis of the current occurrence; FIXED_INSTANT only. */
    @ColumnInfo(name = "utc_epoch") val utcEpoch: Long?,
    /** RFC 5545 RRULE (Dhruv subset, see Rrule); null = one-off. */
    val rrule: String?,
    /** DTSTART date of the series, used to keep INTERVAL steps aligned. */
    @ColumnInfo(name = "series_start") val seriesStart: LocalDate,
    val status: TaskStatus,
    /** Re-fire every N minutes until acknowledged (max AlarmEngine.MAX_REFIRES times); 0 = ring once. */
    @ColumnInfo(name = "escalation_minutes") val escalationMinutes: Int,
    /** Normalised title + time + policy + rrule; blocks creating the same active task twice. */
    @ColumnInfo(name = "dedup_key") val dedupKey: String,
    @ColumnInfo(name = "snooze_until_utc") val snoozeUntilUtc: Long? = null,
    /** Set while ringing (first fire of this occurrence); null otherwise. */
    @ColumnInfo(name = "ringing_since_utc") val ringingSinceUtc: Long? = null,
    /** How many times this occurrence has fired (first ring + escalations). */
    @ColumnInfo(name = "fire_count") val fireCount: Int = 0,
    /** Unused; kept so the database keeps its shape. */
    @ColumnInfo(name = "watch_buzz_count", defaultValue = "0") val watchBuzzCount: Int = 0,
    /** Denormalised next ring time, recomputed on every reconcile (UI sorting). */
    @ColumnInfo(name = "next_fire_utc") val nextFireUtc: Long? = null,
    @ColumnInfo(name = "created_utc") val createdUtc: Long,
    @ColumnInfo(name = "updated_utc") val updatedUtc: Long,
) {
    val isRinging: Boolean get() = ringingSinceUtc != null && isActive
    val isActive: Boolean get() = status == TaskStatus.PENDING || status == TaskStatus.SNOOZED
}
