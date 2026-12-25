package com.sahruday.dhruv.time

import com.sahruday.dhruv.data.Task
import com.sahruday.dhruv.data.TaskStatus
import com.sahruday.dhruv.data.TzPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

class TimeEngineTest {
    private val newYork = ZoneId.of("America/New_York")
    private val kolkata = ZoneId.of("Asia/Kolkata")
    private val london = ZoneId.of("Europe/London")

    @Test
    fun gapShiftsForward() {
        // 2026-03-08 02:30 doesn't exist in New York (02:00 -> 03:00). Policy: ring at 03:30 EDT.
        val at = TimeEngine.resolve(LocalDateTime.of(2026, 3, 8, 2, 30), newYork)
        assertEquals(Instant.parse("2026-03-08T07:30:00Z"), at)
        assertEquals(LocalTime.of(3, 30), at.atZone(newYork).toLocalTime())
    }

    @Test
    fun foldTakesFirstOccurrence() {
        // 2026-11-01 01:30 happens twice in New York. Policy: the first one (EDT, UTC-4).
        val at = TimeEngine.resolve(LocalDateTime.of(2026, 11, 1, 1, 30), newYork)
        assertEquals(Instant.parse("2026-11-01T05:30:00Z"), at)
    }

    @Test
    fun normalTimeIsUnambiguous() {
        val at = TimeEngine.resolve(LocalDateTime.of(2026, 12, 18, 7, 30), kolkata)
        assertEquals(Instant.parse("2026-12-18T02:00:00Z"), at)
    }

    private fun task(policy: TzPolicy, utc: Long? = null) = Task(
        id = 1,
        title = "Gym",
        tzPolicy = policy,
        anchorTz = kolkata.id,
        localTime = LocalDateTime.of(2026, 12, 18, 7, 30),
        utcEpoch = utc,
        rrule = null,
        seriesStart = LocalDate.of(2026, 12, 18),
        status = TaskStatus.PENDING,
        escalationMinutes = 5,
        dedupKey = "k",
        createdUtc = 0,
        updatedUtc = 0,
    )

    @Test
    fun followUserMovesWithZoneButFixedDoesNot() {
        val follow = task(TzPolicy.FOLLOW_USER)
        assertEquals(LocalTime.of(7, 30), TimeEngine.dueInstant(follow, london).atZone(london).toLocalTime())

        val utc = TimeEngine.resolve(follow.localTime, kolkata).toEpochMilli()
        val fixed = task(TzPolicy.FIXED_INSTANT, utc)
        assertEquals(LocalTime.of(2, 0), TimeEngine.dueInstant(fixed, london).atZone(london).toLocalTime())
    }

    @Test
    fun alertLineFormat() {
        val at = Instant.parse("2026-12-18T02:00:00Z")
        assertEquals("Dhruv · Gym — 07:30 IST", "Dhruv · Gym — ${TimeEngine.timeWithLabel(at, kolkata, is24h = true)}")
        assertEquals("GMT+5:30", ZoneLabels.gmtOffset(ZoneOffset.ofHoursMinutes(5, 30)))
    }

    @Test
    fun dedupKeyIgnoresCaseAndSpacing() {
        val t = LocalDateTime.of(2026, 12, 18, 7, 30)
        val a = TimeEngine.dedupKey("Gym  session", TzPolicy.FOLLOW_USER, t, null, kolkata.id, null)
        val b = TimeEngine.dedupKey(" gym session", TzPolicy.FOLLOW_USER, t, null, kolkata.id, null)
        val c = TimeEngine.dedupKey("Gym session", TzPolicy.FOLLOW_USER, t.plusMinutes(1), null, kolkata.id, null)
        assertEquals(a, b)
        assertNotEquals(a, c)
    }

    @Test
    fun recurringDedupKeyStableAcrossOccurrences() {
        val rule = Rrule.DAILY.toString()
        val a = TimeEngine.dedupKey("Gym", TzPolicy.FOLLOW_USER, LocalDateTime.of(2026, 12, 18, 7, 30), null, kolkata.id, rule)
        val b = TimeEngine.dedupKey("Gym", TzPolicy.FOLLOW_USER, LocalDateTime.of(2026, 12, 19, 7, 30), null, kolkata.id, rule)
        assertEquals(a, b)
    }
}
