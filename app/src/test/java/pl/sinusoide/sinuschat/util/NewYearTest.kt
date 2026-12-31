package pl.sinusoide.sinuschat.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class NewYearTest {

    private val zone = ZoneId.of("Europe/Warsaw")
    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int = 0) = ZonedDateTime.of(y, mo, d, h, mi, s, 0, zone)

    @Test
    fun showsOnlyInTheFirstHourOfTheYear() {
        assertNull(NewYear.yearNow(at(2026, 12, 31, 23, 59, 59)))
        assertEquals(2027, NewYear.yearNow(at(2027, 1, 1, 0, 0)))
        assertEquals(2027, NewYear.yearNow(at(2027, 1, 1, 0, 59, 59)))
        assertNull(NewYear.yearNow(at(2027, 1, 1, 1, 0)))
        assertNull(NewYear.yearNow(at(2027, 1, 2, 0, 5)))
        assertNull(NewYear.yearNow(at(2027, 2, 1, 0, 5)))
    }

    @Test
    fun comesBackEveryYear() {
        for (y in 2027..2040) assertEquals(y, NewYear.yearNow(at(y, 1, 1, 0, 10)))
    }

    @Test
    fun openAppWaitsForMidnight() {
        assertEquals(1_000L, NewYear.untilMidnight(at(2026, 12, 31, 23, 59, 59)))
        assertEquals(3_600_000L, NewYear.untilMidnight(at(2028, 12, 31, 23, 0)))
        assertNull(NewYear.untilMidnight(at(2026, 12, 30, 12, 0)))
        assertNull(NewYear.untilMidnight(at(2027, 6, 1, 0, 0)))
    }
}
