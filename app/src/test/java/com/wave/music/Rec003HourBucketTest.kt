package com.wave.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import java.time.DayOfWeek
import java.time.ZonedDateTime

class Rec003HourBucketTest {
    private val zone = ZoneId.of("America/Fortaleza")

    private fun at(day: DayOfWeek, hour: Int): Long {
        val monday = LocalDate.of(2026, 12, 14).with(TemporalAdjusters.nextOrSame(day))
        return ZonedDateTime.of(LocalDateTime.of(monday, java.time.LocalTime.of(hour, 0)), zone)
            .toInstant().toEpochMilli()
    }

    @Test fun eighteenHundredIsBucketSixOnWeekdaysAndWeekends() {
        assertEquals(6, hourBucketAt(at(DayOfWeek.MONDAY, 18), zone))
        assertEquals(6, hourBucketAt(at(DayOfWeek.SATURDAY, 18), zone))
        assertEquals(5, hourBucketAt(at(DayOfWeek.MONDAY, 15), zone))
        assertEquals(7, hourBucketAt(at(DayOfWeek.SATURDAY, 23), zone))
    }

    @Test fun bucketCoversEveryThreeHourBlockForAllSevenDays() {
        for (day in DayOfWeek.entries) {
            for (hour in 0..23) {
                val expected = hour / 3
                assertEquals("$day $hour", expected, hourBucketAt(at(day, hour), zone))
                assertTrue(expected in 0..7)
            }
        }
    }

    @Test fun readTimeZoneIsExplicitAndChangesTheBucket() {
        val utcMidnight = ZonedDateTime.of(LocalDate.of(2026, 12, 15), java.time.LocalTime.MIDNIGHT, ZoneId.of("UTC"))
            .toInstant().toEpochMilli()
        assertEquals(0, hourBucketAt(utcMidnight, ZoneId.of("UTC")))
        assertEquals(7, hourBucketAt(utcMidnight, zone))
    }
}
