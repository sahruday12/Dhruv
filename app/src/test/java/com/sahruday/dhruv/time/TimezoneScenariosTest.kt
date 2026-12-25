package com.sahruday.dhruv.time

import com.sahruday.dhruv.data.Task
import com.sahruday.dhruv.data.TaskStatus
import com.sahruday.dhruv.data.TzPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/** Phase 2: timezone correctness across travel, DST and zone changes. */
class TimezoneScenariosTest {
    private val kolkata = ZoneId.of("Asia/Kolkata")
    private val newYork = ZoneId.of("America/New_York")
    private val london = ZoneId.of("Europe/London")

    private fun utc(s: String) = Instant.parse(s).toEpochMilli()

    private fun followUser(title: String, local: LocalDateTime, rrule: String? = null, createdIn: ZoneId = kolkata) = Task(
        id = 1,
        title = title,
        tzPolicy = TzPolicy.FOLLOW_USER,
        anchorTz = createdIn.id,
        localTime = local,
        utcEpoch = null,
        rrule = rrule,
        seriesStart = local.toLocalDate(),
        status = TaskStatus.PENDING,
        escalationMinutes = 5,
        dedupKey = "k",
        createdUtc = 0,
        updatedUtc = 0,
    )

    private fun fixedInstant(title: String, local: LocalDateTime, anchor: ZoneId, rrule: String? = null) =
        followUser(title, local, rrule, anchor).copy(
            tzPolicy = TzPolicy.FIXED_INSTANT,
            utcEpoch = TimeEngine.resolve(local, anchor).toEpochMilli(),
        )

    // --- follow_user vs fixed_instant across IST -> New York -> London -------------------------

    private val gym = followUser("Gym", LocalDateTime.of(2026, 12, 20, 7, 30))
    private val callMom = fixedInstant("Call Mom", LocalDateTime.of(2026, 12, 20, 21, 0), kolkata)

    @Test
    fun followUserRingsAtSameClockTimeInEachCity() {
        assertEquals(utc("2026-12-20T02:00:00Z"), TimeEngine.dueInstant(gym, kolkata).toEpochMilli()) // 07:30 IST
        assertEquals(utc("2026-12-20T12:30:00Z"), TimeEngine.dueInstant(gym, newYork).toEpochMilli()) // 07:30 EST
        assertEquals(utc("2026-12-20T07:30:00Z"), TimeEngine.dueInstant(gym, london).toEpochMilli())  // 07:30 GMT
    }

    @Test
    fun fixedInstantIsTheSameMomentInEachCity() {
        val moment = utc("2026-12-20T15:30:00Z") // 21:00 IST
        for (zone in listOf(kolkata, newYork, london)) {
            assertEquals(moment, TimeEngine.dueInstant(callMom, zone).toEpochMilli())
        }
    }

    @Test
    fun alertTextShowsBothZonesOnlyWhenAwayFromAnchor() {
        assertEquals("Dhruv · Call Mom — 9:00 PM IST", TimeEngine.alertLine(callMom, kolkata, is24h = false))
        assertEquals("Dhruv · Call Mom — 9:00 PM IST / 10:30 AM EST", TimeEngine.alertLine(callMom, newYork, is24h = false))
        assertEquals("Dhruv · Call Mom — 9:00 PM IST / 3:30 PM GMT", TimeEngine.alertLine(callMom, london, is24h = false))
        // Follow-me tasks are always at local clock time, so only one zone.
        assertEquals("Dhruv · Gym — 7:30 AM EST", TimeEngine.alertLine(gym, newYork, is24h = false))
        assertEquals("Dhruv · Call Mom — 21:00 IST / 10:30 EST", TimeEngine.alertLine(callMom, newYork, is24h = true))
    }

    @Test
    fun sameOffsetDifferentZoneIdShowsOneLabel() {
        // Android devices sometimes report the legacy ID Asia/Calcutta for India.
        val calcutta = ZoneId.of("Asia/Calcutta")
        assertEquals("Dhruv · Call Mom — 9:00 PM IST", TimeEngine.alertLine(callMom, calcutta, is24h = false))
    }

    // --- US spring-forward gap and fall-back fold ----------------------------------------------

    @Test
    fun springForwardGapShiftsForward() {
        // 2026-03-08: New York clocks jump 02:00 -> 03:00, so 02:30 doesn't exist.
        val task = followUser("Pills", LocalDateTime.of(2026, 3, 8, 2, 30), createdIn = newYork)
        val at = TimeEngine.dueInstant(task, newYork)
        assertEquals(utc("2026-03-08T07:30:00Z"), at.toEpochMilli())
        assertEquals("03:30", TimeEngine.timeFormatter(true).format(at.atZone(newYork)))
    }

    @Test
    fun fallBackFoldTakesFirstOccurrence() {
        // 2026-11-01: New York clocks go 02:00 -> 01:00, so 01:30 happens twice. First = EDT.
        val task = followUser("Pills", LocalDateTime.of(2026, 11, 1, 1, 30), createdIn = newYork)
        val at = TimeEngine.dueInstant(task, newYork)
        assertEquals(utc("2026-11-01T05:30:00Z"), at.toEpochMilli())
        assertEquals("EDT", ZoneLabels.label(newYork, at))
    }

    // --- daily rrule across a DST change --------------------------------------------------------

    private val daily = Rrule.DAILY.toString()

    @Test
    fun dailyFollowUserKeepsWallClockAcrossSpringForward() {
        val sat = followUser("Run", LocalDateTime.of(2026, 3, 7, 7, 0), daily, newYork)
        val satAt = utc("2026-03-07T12:00:00Z") // 07:00 EST
        assertEquals(satAt, TimeEngine.dueInstant(sat, newYork).toEpochMilli())

        val sun = Schedule.advance(sat, newYork, satAt + 60_000)!!
        assertEquals(LocalDateTime.of(2026, 3, 8, 7, 0), sun.localTime)
        assertEquals(utc("2026-03-08T11:00:00Z"), sun.nextFireUtc) // still 07:00, now EDT: one hour earlier in UTC
    }

    @Test
    fun dailyThroughTheGapReturnsToNormalTimeNextDay() {
        val sat = followUser("Pills", LocalDateTime.of(2026, 3, 7, 2, 30), daily, newYork)
        val sun = Schedule.advance(sat, newYork, utc("2026-03-07T07:31:00Z"))!!
        assertEquals(utc("2026-03-08T07:30:00Z"), sun.nextFireUtc) // 02:30 doesn't exist -> 03:30 EDT
        assertEquals(LocalDateTime.of(2026, 3, 8, 2, 30), sun.localTime) // the stored wall clock doesn't drift
        val mon = Schedule.advance(sun, newYork, sun.nextFireUtc!! + 60_000)!!
        assertEquals(utc("2026-03-09T06:30:00Z"), mon.nextFireUtc) // back to 02:30 (EDT)
    }

    @Test
    fun dailyAcrossFallBackUsesFirstFoldThenStandardTime() {
        val sat = followUser("Pills", LocalDateTime.of(2026, 10, 31, 1, 30), daily, newYork)
        val sun = Schedule.advance(sat, newYork, utc("2026-10-31T05:31:00Z"))!!
        assertEquals(utc("2026-11-01T05:30:00Z"), sun.nextFireUtc) // first 01:30 (EDT)
        val mon = Schedule.advance(sun, newYork, sun.nextFireUtc!! + 60_000)!!
        assertEquals(utc("2026-11-02T06:30:00Z"), mon.nextFireUtc) // 01:30 EST
    }

    @Test
    fun dailyFixedInstantFollowsAnchorDstNotUsers() {
        // 07:00 New York standup, while the user is in Kolkata (no DST there).
        val standup = fixedInstant("Standup", LocalDateTime.of(2026, 3, 7, 7, 0), newYork, daily)
        assertEquals("Dhruv · Standup — 7:00 AM EST / 5:30 PM IST", TimeEngine.alertLine(standup, kolkata, false))
        val next = Schedule.advance(standup, kolkata, standup.utcEpoch!! + 60_000)!!
        assertEquals(utc("2026-03-08T11:00:00Z"), next.utcEpoch)
        assertEquals("Dhruv · Standup — 7:00 AM EDT / 4:30 PM IST", TimeEngine.alertLine(next, kolkata, false))
    }

    // --- timezone change while an alarm is pending ----------------------------------------------

    @Test
    fun zoneChangeWhilePendingReArmsFollowUserButNotFixed() {
        val now = utc("2026-12-19T16:30:00Z") // 22:00 IST on the 19th
        assertEquals(Schedule.Decision.Arm(utc("2026-12-20T02:00:00Z")), Schedule.decide(gym, kolkata, now))
        assertEquals(Schedule.Decision.Arm(utc("2026-12-20T15:30:00Z")), Schedule.decide(callMom, kolkata, now))

        // Device zone switches to New York before either fires.
        assertEquals(Schedule.Decision.Arm(utc("2026-12-20T12:30:00Z")), Schedule.decide(gym, newYork, now))
        assertEquals(Schedule.Decision.Arm(utc("2026-12-20T15:30:00Z")), Schedule.decide(callMom, newYork, now))
    }

    @Test
    fun zoneChangeThatSkipsPastTheAlarmRingsIfJustLateOrMissesIfLongPast() {
        // In New York, 07:30 is still ahead.
        assertTrue(Schedule.decide(gym, newYork, utc("2026-12-20T09:45:00Z")) is Schedule.Decision.Arm)
        // Land in London at 07:40 GMT: 07:30 just passed, within the 15-minute grace -> ring now.
        assertEquals(Schedule.Decision.Ring, Schedule.decide(gym, london, utc("2026-12-20T07:40:00Z")))
        // Land in London at 09:45 GMT: 07:30 is long past -> missed (never auto-done).
        assertEquals(Schedule.Decision.Miss, Schedule.decide(gym, london, utc("2026-12-20T09:45:00Z")))
    }

    @Test
    fun flyingWestDoesNotRepeatTodaysDoneOccurrence() {
        val dailyGym = followUser("Gym", LocalDateTime.of(2026, 12, 20, 7, 30), daily)
        // Done in Kolkata at 07:31 IST -> advanced to tomorrow.
        val next = Schedule.advance(dailyGym, kolkata, utc("2026-12-20T02:01:00Z"))!!
        assertEquals(LocalDateTime.of(2026, 12, 21, 7, 30), next.localTime)
        // That evening in New York it's still the 20th there, but 07:30 on the 20th is not re-rung.
        assertEquals(
            Schedule.Decision.Arm(utc("2026-12-21T12:30:00Z")),
            Schedule.decide(next, newYork, utc("2026-12-20T23:00:00Z")),
        )
    }

    @Test
    fun snoozeIsAFixedMomentRegardlessOfZone() {
        val snoozed = gym.copy(status = TaskStatus.SNOOZED, snoozeUntilUtc = utc("2026-12-20T02:10:00Z"))
        assertEquals(Schedule.Decision.Arm(utc("2026-12-20T02:10:00Z")), Schedule.decide(snoozed, newYork, utc("2026-12-20T02:05:00Z")))
    }

    @Test
    fun timezoneBroadcastIsDebouncedAgainstPersistedZone() {
        assertFalse(Schedule.zoneChanged("Asia/Kolkata", "Asia/Kolkata"))
        assertTrue(Schedule.zoneChanged("Asia/Kolkata", "America/New_York"))
        assertTrue(Schedule.zoneChanged(null, "Asia/Kolkata"))
    }
}
