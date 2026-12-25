package com.sahruday.dhruv.time

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.LocalDate

class RruleTest {
    // 2026-12-18 is a Friday.
    private val fri = LocalDate.of(2026, 12, 18)

    @Test
    fun parsesAndCanonicalises() {
        val r = Rrule.parse("RRULE:freq=weekly;byday=th,mo;interval=2")!!
        assertEquals("FREQ=WEEKLY;INTERVAL=2;BYDAY=MO,TH", r.toString())
        assertNull(Rrule.parse("  "))
    }

    @Test
    fun rejectsUnsupportedParts() {
        assertThrows(IllegalArgumentException::class.java) { Rrule.parse("FREQ=DAILY;COUNT=3") }
        assertThrows(IllegalArgumentException::class.java) { Rrule.parse("FREQ=YEARLY") }
        assertThrows(IllegalArgumentException::class.java) { Rrule.parse("INTERVAL=2") }
    }

    @Test
    fun dailyWithInterval() {
        val r = Rrule.parse("FREQ=DAILY;INTERVAL=3")!!
        assertEquals(LocalDate.of(2026, 12, 21), r.nextDate(fri, fri))
        assertEquals(LocalDate.of(2026, 12, 21), r.nextDate(LocalDate.of(2026, 12, 19), fri))
    }

    @Test
    fun weekdaysSkipWeekend() {
        assertEquals(LocalDate.of(2026, 12, 21), Rrule.WEEKDAYS.nextDate(fri, fri))
        // A weekdays series starting on Saturday first occurs on Monday.
        val sat = fri.plusDays(1)
        assertEquals(LocalDate.of(2026, 12, 21), Rrule.WEEKDAYS.nextDate(sat.minusDays(1), sat))
    }

    @Test
    fun biweeklyKeepsAlignment() {
        val r = Rrule.parse("FREQ=WEEKLY;INTERVAL=2;BYDAY=MO,TH")!!
        // Series starts in the week of Mon 14 Dec; the next active week is the week of Mon 28 Dec.
        assertEquals(LocalDate.of(2026, 12, 28), r.nextDate(fri, fri))
        assertEquals(LocalDate.of(2026, 12, 31), r.nextDate(LocalDate.of(2026, 12, 28), fri))
    }

    @Test
    fun monthlySkipsShortMonths() {
        val jan31 = LocalDate.of(2027, 1, 31)
        assertEquals(LocalDate.of(2027, 3, 31), Rrule.monthly().nextDate(jan31, jan31))
    }

    @Test
    fun untilEndsSeries() {
        val r = Rrule.parse("FREQ=DAILY;UNTIL=20261219")!!
        assertEquals(LocalDate.of(2026, 12, 19), r.nextDate(fri, fri))
        assertNull(r.nextDate(LocalDate.of(2026, 12, 19), fri))
    }
}
