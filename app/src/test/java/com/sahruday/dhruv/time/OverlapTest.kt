package com.sahruday.dhruv.time

import com.sahruday.dhruv.data.Task
import com.sahruday.dhruv.data.TaskStatus
import com.sahruday.dhruv.data.TzPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** Clashes between tasks and listing a date range. */
class OverlapTest {
    private val kolkata = ZoneId.of("Asia/Kolkata")
    private val newYork = ZoneId.of("America/New_York")
    private fun utc(s: String) = Instant.parse(s).toEpochMilli()
    private val now = utc("2026-12-19T02:10:00Z") // Sat 19 Dec 07:40 IST

    private fun task(uid: String, title: String, local: LocalDateTime, rrule: String? = null, policy: TzPolicy = TzPolicy.FOLLOW_USER) =
        Task(
            uid = uid, title = title, tzPolicy = policy, anchorTz = "Asia/Kolkata", localTime = local,
            utcEpoch = if (policy == TzPolicy.FIXED_INSTANT) TimeEngine.resolve(local, kolkata).toEpochMilli() else null,
            rrule = rrule, seriesStart = local.toLocalDate(), status = TaskStatus.PENDING, escalationMinutes = 5,
            dedupKey = uid, createdUtc = 0, updatedUtc = 0,
        )

    @Test
    fun overlapFindsRecurringClashWithinFifteenMinutes() {
        val callMom = task("a", "Call Mom", LocalDateTime.of(2026, 12, 20, 21, 0), "FREQ=WEEKLY;BYDAY=SU")
        val dinner = task("b", "Dinner out", LocalDateTime.of(2026, 12, 27, 21, 10)) // a later Sunday, 10 min apart
        val gym = task("c", "Gym", LocalDateTime.of(2026, 12, 20, 21, 30)) // 30 min apart: fine
        val hits = Overlap.find(callMom, listOf(dinner, gym), kolkata, now)
        assertEquals(listOf("Dinner out"), hits.map { it.other.title })
        assertEquals(utc("2026-12-27T15:30:00Z"), hits[0].candidateAtUtc)
    }

    @Test
    fun overlapIgnoresTheTaskBeingEditedAndInactiveTasks() {
        val callMom = task("a", "Call Mom", LocalDateTime.of(2026, 12, 20, 21, 0), "FREQ=WEEKLY;BYDAY=SU")
        val done = task("d", "Old", LocalDateTime.of(2026, 12, 20, 21, 0)).copy(status = TaskStatus.DONE)
        assertTrue(Overlap.find(callMom, listOf(callMom.copy(title = "old version"), done), kolkata, now).isEmpty())
    }

    @Test
    fun overlapComparesRealMomentsAcrossPolicies() {
        // In New York: a follow-me 10:30 AM task and Call Mom at 21:00 IST (= 10:30 AM EST) clash.
        val callMom = task("a", "Call Mom", LocalDateTime.of(2026, 12, 20, 21, 0), "FREQ=WEEKLY;BYDAY=SU", TzPolicy.FIXED_INSTANT)
        val standup = task("s", "Standup", LocalDateTime.of(2026, 12, 20, 10, 30))
        assertEquals(1, Overlap.find(callMom, listOf(standup), newYork, utc("2026-12-19T12:00:00Z")).size)
        assertTrue(Overlap.find(callMom, listOf(standup), kolkata, now).isEmpty())
    }

    @Test
    fun listRangeUsesFirstOccurrenceInRange() {
        val callMom = task("a", "Call Mom", LocalDateTime.of(2026, 12, 20, 21, 0), "FREQ=WEEKLY;BYDAY=SU")
        val items = Overlap.inRange(listOf(callMom), LocalDate.of(2026, 12, 26), LocalDate.of(2026, 12, 31), kolkata, now)
        assertEquals(listOf(utc("2026-12-27T15:30:00Z")), items.map { it.second })
    }
}
