package com.sahruday.dhruv.time

import com.sahruday.dhruv.data.Task
import com.sahruday.dhruv.data.TaskStatus
import com.sahruday.dhruv.data.TzPolicy
import java.time.LocalDate
import java.time.ZoneId

/**
 * Pure scheduling decisions (no Android types), shared by AlarmEngine and the unit tests.
 * Everything takes the user's current zone and "now" explicitly, so travel and DST can be tested.
 */
object Schedule {
    /** A due alarm found up to this late (e.g. phone was off) still rings; later than this it's MISSED. */
    const val LATE_GRACE_MS = 15 * 60_000L
    private const val MAX_ADVANCE_STEPS = 5_000

    sealed interface Decision {
        /** Not due yet: arm the system alarm for this UTC instant. */
        data class Arm(val atUtc: Long) : Decision
        /** Due now (or within the late grace): ring. */
        data object Ring : Decision
        /** Too late to ring meaningfully: mark missed (never done). */
        data object Miss : Decision
    }

    /** What to do with a PENDING/SNOOZED, not-yet-ringing task, given where the user is now. */
    fun decide(task: Task, userZone: ZoneId, nowUtc: Long): Decision {
        val fire = TimeEngine.fireInstant(task, userZone).toEpochMilli()
        return when {
            fire > nowUtc -> Decision.Arm(fire)
            nowUtc - fire <= LATE_GRACE_MS -> Decision.Ring
            else -> Decision.Miss
        }
    }

    /**
     * Debounce for TIMEZONE_CHANGED: Android can send it without the zone actually changing
     * (boot, network time updates). Only a different zone than the persisted one needs a recompute.
     */
    fun zoneChanged(persistedZoneId: String?, currentZoneId: String): Boolean = persistedZoneId != currentZoneId

    /**
     * Moves a recurring task to its first occurrence strictly after [nowUtc]; null if one-off or the series ended.
     * FOLLOW_USER steps wall-clock dates in the user's current zone; FIXED_INSTANT steps them in anchor_tz,
     * so "07:00 New York daily" stays 07:00 in New York across DST, wherever the user is.
     */
    fun advance(task: Task, userZone: ZoneId, nowUtc: Long): Task? {
        val rule = runCatching { Rrule.parse(task.rrule) }.getOrNull() ?: return null
        val zone = TimeEngine.occurrenceZone(task, userZone)
        val time = task.localTime.toLocalTime()
        var date: LocalDate = task.localTime.toLocalDate()
        var instant: Long
        var steps = 0
        do {
            date = rule.nextDate(date, task.seriesStart) ?: return null
            instant = TimeEngine.resolve(date.atTime(time), zone).toEpochMilli()
            steps++
        } while (instant <= nowUtc && steps < MAX_ADVANCE_STEPS)
        if (instant <= nowUtc) return null
        return task.copy(
            localTime = date.atTime(time),
            utcEpoch = if (task.tzPolicy == TzPolicy.FIXED_INSTANT) instant else null,
            status = TaskStatus.PENDING,
            snoozeUntilUtc = null,
            ringingSinceUtc = null,
            fireCount = 0,
            watchBuzzCount = 0,
            nextFireUtc = instant,
            updatedUtc = nowUtc,
        )
    }
}
