package com.sahruday.dhruv.time

import com.sahruday.dhruv.data.OccurrenceLog
import com.sahruday.dhruv.data.Outcome
import com.sahruday.dhruv.data.Task
import com.sahruday.dhruv.data.TaskStatus
import com.sahruday.dhruv.data.TzPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/** Phase 5: the briefing arrives at the set time in the user's current zone, at home (IST) and travelling. */
class BriefingTest {
    private val ist = ZoneId.of("Asia/Kolkata")
    private val newYork = ZoneId.of("America/New_York")
    private val london = ZoneId.of("Europe/London")
    private val at730 = LocalTime.of(7, 30)

    private fun utc(s: String) = Instant.parse(s).toEpochMilli()

    // --- When it arrives ---

    @Test fun `IST - arrives at 7-30 IST, not before, once`() {
        val before = Briefing.decide(utc("2026-12-20T01:59:00Z"), ist, at730, lastUtc = null) // 07:29 IST
        assertFalse(before.post)
        assertEquals(utc("2026-12-20T02:00:00Z"), before.nextAtUtc) // 07:30 IST

        val due = Briefing.decide(utc("2026-12-20T02:00:05Z"), ist, at730, lastUtc = null)
        assertTrue(due.post)
        assertEquals(utc("2026-12-21T02:00:00Z"), due.nextAtUtc) // tomorrow 07:30 IST

        val again = Briefing.decide(utc("2026-12-20T02:30:00Z"), ist, at730, lastUtc = utc("2026-12-20T02:00:05Z"))
        assertFalse(again.post)
    }

    @Test fun `travel west - New York gets its own 7-30 briefing the same date`() {
        val lastInIndia = utc("2026-12-20T02:00:00Z") // Sun 07:30 IST
        // In New York. Sun 07:30 EST = 12:30 UTC, 10.5 h later: a new morning there.
        val beforeNy = Briefing.decide(utc("2026-12-20T12:00:00Z"), newYork, at730, lastInIndia)
        assertFalse(beforeNy.post)
        assertEquals(utc("2026-12-20T12:30:00Z"), beforeNy.nextAtUtc)
        assertTrue(Briefing.decide(utc("2026-12-20T12:30:01Z"), newYork, at730, lastInIndia).post)
    }

    @Test fun `travel east - back in India the next 7-30 IST briefing arrives`() {
        val lastInNy = utc("2026-12-20T12:30:00Z") // Sun 07:30 EST
        // Mon 07:30 IST = Mon 02:00 UTC, 13.5 h later.
        val d = Briefing.decide(utc("2026-12-21T02:00:01Z"), ist, at730, lastInNy)
        assertTrue(d.post)
        assertEquals(utc("2026-12-22T02:00:00Z"), d.nextAtUtc)
    }

    @Test fun `short hop the same morning does not brief twice`() {
        val lastInIndia = utc("2026-12-20T02:00:00Z") // 07:30 IST = 02:00 UTC
        // 07:30 in London = 07:30 UTC, only 5.5 h later.
        val d = Briefing.decide(utc("2026-12-20T07:30:01Z"), london, at730, lastInIndia)
        assertFalse(d.post)
        assertEquals(utc("2026-12-21T07:30:00Z"), d.nextAtUtc)
    }

    @Test fun `phone off all morning - skipped, next one tomorrow`() {
        val d = Briefing.decide(utc("2026-12-20T05:31:00Z"), ist, at730, lastUtc = null) // 11:01 IST
        assertFalse(d.post)
        assertEquals(utc("2026-12-21T02:00:00Z"), d.nextAtUtc)
    }

    @Test fun `DST gap - a 2-30 briefing on spring-forward day arrives at 3-30 EDT`() {
        val d = Briefing.decide(utc("2026-03-08T06:00:00Z"), newYork, LocalTime.of(2, 30), lastUtc = null) // 01:00 EST
        assertEquals(utc("2026-03-08T07:30:00Z"), d.nextAtUtc) // 03:30 EDT
    }

    // --- What it says ---

    private fun task(title: String, local: LocalDateTime, policy: TzPolicy, anchor: ZoneId) = Task(
        id = title.hashCode().toLong(),
        title = title,
        tzPolicy = policy,
        anchorTz = anchor.id,
        localTime = local,
        utcEpoch = if (policy == TzPolicy.FIXED_INSTANT) TimeEngine.resolve(local, anchor).toEpochMilli() else null,
        rrule = null,
        seriesStart = local.toLocalDate(),
        status = TaskStatus.PENDING,
        escalationMinutes = 5,
        dedupKey = title,
        createdUtc = 0,
        updatedUtc = 0,
    )

    private val gym = task("Gym", LocalDateTime.of(2026, 12, 20, 18, 0), TzPolicy.FOLLOW_USER, ist)
    private val callMom = task("Call Mom", LocalDateTime.of(2026, 12, 20, 21, 0), TzPolicy.FIXED_INSTANT, ist)
    private val tomorrow = task("Dentist", LocalDateTime.of(2026, 12, 21, 10, 0), TzPolicy.FOLLOW_USER, ist)
    private val missedWater = OccurrenceLog(
        id = 1, taskId = 9, title = "Drink water", dueUtc = utc("2026-12-19T04:30:00Z"), // Sat 10:00 IST
        zoneId = ist.id, outcome = Outcome.MISSED, recordedUtc = 0,
    )

    @Test fun `IST content - pending today and missed, in IST`() {
        val now = Instant.parse("2026-12-20T02:00:00Z")
        val items = Briefing.todays(listOf(callMom, tomorrow, gym), ist, LocalDate.of(2026, 12, 20))
        assertEquals(listOf("Gym", "Call Mom"), items.map { it.task.title })
        val c = Briefing.content(listOf(missedWater), items, ist, now, is24h = false)
        assertEquals("Dhruv · Briefing: 2 today, 1 missed · next 6:00 PM Gym", c.summary)
        assertEquals(
            listOf("Missed: Drink water — Sat 10:00 AM IST", "Today: Gym — 6:00 PM IST", "Today: Call Mom — 9:00 PM IST"),
            c.lines,
        )
        assertEquals(
            "Good morning. Here's your Dhruv briefing. You missed 1 item: Drink water, yesterday at 10 AM. " +
                "Today you have 2 items: Gym at 6 PM; Call Mom at 9 PM.",
            c.speech,
        )
    }

    @Test fun `travel content - New York times, fixed task shows both zones`() {
        // Sun 07:30 EST. Call Mom is fixed at 9 PM IST = 10:30 AM EST today; Gym follows me to 6 PM EST.
        val now = Instant.parse("2026-12-20T12:30:00Z")
        val items = Briefing.todays(listOf(callMom, gym, tomorrow), newYork, LocalDate.of(2026, 12, 20))
        assertEquals(listOf("Call Mom", "Gym"), items.map { it.task.title })
        val c = Briefing.content(emptyList(), items, newYork, now, is24h = false)
        assertEquals("Dhruv · Briefing: 2 today · next 10:30 AM Call Mom", c.summary)
        assertEquals(listOf("Today: Call Mom — 9:00 PM IST / 10:30 AM EST", "Today: Gym — 6:00 PM EST"), c.lines)
        assertTrue(c.speech, c.speech.contains("Call Mom at 10:30 AM; Gym at 6 PM"))
    }

    @Test fun `empty day and long titles stay short`() {
        val now = Instant.parse("2026-12-20T02:00:00Z")
        assertEquals("Dhruv · Briefing: nothing missed, nothing today", Briefing.content(emptyList(), emptyList(), ist, now, false).summary)
        val long = task("Submit the quarterly tax documents to the accountant before the office closes", LocalDateTime.of(2026, 12, 20, 9, 0), TzPolicy.FOLLOW_USER, ist)
        val line = Briefing.content(emptyList(), Briefing.todays(listOf(long), ist, LocalDate.of(2026, 12, 20)), ist, now, false).summary
        assertTrue(line, line.length <= Briefing.SUMMARY_MAX)
        assertTrue(line, line.endsWith("…"))
        assertTrue(Briefing.content(emptyList(), emptyList(), ist, now, false).speech.endsWith("Nothing is scheduled for today."))
    }
}
