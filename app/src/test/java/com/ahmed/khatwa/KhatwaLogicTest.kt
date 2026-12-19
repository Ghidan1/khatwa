package com.ahmed.khatwa

import com.ahmed.khatwa.core.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

class KhatwaLogicTest {
    private val zone = ZoneId.of("Africa/Cairo")
    private val now = LocalDateTime.of(2026, 12, 19, 8, 0) // Saturday

    @Test fun voiceTomorrowWithHour() {
        val p = parseSpokenTask("فكرني بكرة 9 أكلم المدير", now, zone)
        assertEquals("أكلم المدير", p.title)
        val due = java.time.Instant.ofEpochMilli(p.dueAt!!).atZone(zone).toLocalDateTime()
        assertEquals(LocalDateTime.of(2026, 12, 20, 9, 0), due)
    }
    @Test fun voiceAfterOneHour() {
        val p = parseSpokenTask("بعد ساعة أشرب مية", now, zone)
        assertEquals("أشرب مية", p.title)
        val due = java.time.Instant.ofEpochMilli(p.dueAt!!).atZone(zone).toLocalDateTime()
        assertEquals(now.plusHours(1), due)
    }
    @Test fun voiceEveningAndArabicDigits() {
        val p = parseSpokenTask("النهاردة ٦ مساء أروح الجيم", now, zone)
        assertEquals("أروح الجيم", p.title)
        val due = java.time.Instant.ofEpochMilli(p.dueAt!!).atZone(zone).toLocalDateTime()
        assertEquals(LocalTime.of(18, 0), due.toLocalTime())
    }
    @Test fun voiceNoTimeIsTodayTask() {
        val p = parseSpokenTask("أشتري طلبات البيت", now, zone)
        assertEquals("أشتري طلبات البيت", p.title)
        assertNull(p.dueAt)
    }
    @Test fun recurrenceDailyAndEveryN() {
        val due = now.atZone(zone).toInstant().toEpochMilli()
        val daily = TaskItem(title = "x", dueAt = due, repeat = RepeatType.DAILY)
        val next = nextOccurrence(daily, due, zone)!!
        assertEquals(now.plusDays(1), java.time.Instant.ofEpochMilli(next).atZone(zone).toLocalDateTime())
        val every3 = TaskItem(title = "x", dueAt = due, repeat = RepeatType.EVERY_N_DAYS, repeatEveryDays = 3)
        val n3 = nextOccurrence(every3, due, zone)!!
        assertEquals(now.plusDays(3), java.time.Instant.ofEpochMilli(n3).atZone(zone).toLocalDateTime())
    }
    @Test fun recurrenceWeekdaysMask() {
        // 2026-12-19 is Saturday; mask Mon+Wed -> next is Monday 21st
        val mask = (1 shl 0) or (1 shl 2)
        val due = now.atZone(zone).toInstant().toEpochMilli()
        val t = TaskItem(title = "x", dueAt = due, repeat = RepeatType.WEEKDAYS, repeatDaysMask = mask)
        val next = nextOccurrence(t, due, zone)!!
        assertEquals(LocalDate.of(2026, 12, 21),
            java.time.Instant.ofEpochMilli(next).atZone(zone).toLocalDate())
    }
    @Test fun snoozeKeepsRuleAndCounts() {
        val t = TaskItem(title = "x", dueAt = 1000, repeat = RepeatType.DAILY, snoozeCount = 2)
        val s = snoozed(t, 60, now = 10_000)
        assertEquals(RepeatType.DAILY, s.repeat)
        assertEquals(3, s.snoozeCount)
        assertEquals(10_000 + 3_600_000, s.dueAt)
        val tom = snoozeToTomorrow(t, now, zone)
        assertEquals(LocalDate.of(2026, 12, 20),
            java.time.Instant.ofEpochMilli(tom.dueAt!!).atZone(zone).toLocalDate())
    }
    @Test fun progressAndStreak() {
        val steps = listOf(StepItem(1, 1, "a", true), StepItem(2, 1, "b", true), StepItem(3, 1, "c", false), StepItem(4, 1, "d", false))
        assertEquals(50, goalProgress(steps))
        assertEquals(0, goalProgress(emptyList()))
        fun ms(d: LocalDate) = d.atTime(10, 0).atZone(zone).toInstant().toEpochMilli()
        val today = LocalDate.of(2026, 12, 19)
        assertEquals(3, streakDays(listOf(ms(today), ms(today.minusDays(1)), ms(today.minusDays(2)), ms(today.minusDays(5))), today, zone))
        assertEquals(0, streakDays(listOf(ms(today.minusDays(3))), today, zone))
    }
    @Test fun prayerTimesGizaReasonable() {
        // Giza mid-December: Fajr ~05:15-05:45, Maghrib ~16:55-17:25 (approx)
        val (fajr, maghrib) = prayerTimes(LocalDate.of(2026, 12, 19), 30.0131, 31.2089, zone)
        assertTrue("fajr=$fajr", fajr.isAfter(LocalTime.of(4, 45)) && fajr.isBefore(LocalTime.of(6, 15)))
        assertTrue("maghrib=$maghrib", maghrib.isAfter(LocalTime.of(16, 30)) && maghrib.isBefore(LocalTime.of(17, 45)))
        // June: Fajr much earlier, Maghrib much later
        val (f2, m2) = prayerTimes(LocalDate.of(2026, 6, 21), 30.0131, 31.2089, zone)
        assertTrue("fajrJune=$f2", f2.isBefore(fajr))
        assertTrue("maghribJune=$m2", m2.isAfter(maghrib))
    }
    @Test fun jsonRoundTripAndValidation() {
        val tasks = listOf(TaskItem(5, "مكالمة المدير", 123456L, Priority.HIGH, 2, RepeatType.WEEKDAYS, 21, 1, false, 3, false, null, PrayerAnchor.FAJR, PlaceTag.HOME, 999))
        val goals = listOf(GoalItem(2, "شهادة", 111))
        val steps = listOf(StepItem(7, 2, "محادثة", true, 555, 0))
        val back = importJson(exportJson(tasks, goals, steps))
        assertEquals(tasks, back.tasks); assertEquals(goals, back.goals); assertEquals(steps, back.steps)
        assertThrows(IllegalArgumentException::class.java) { importJson("{\"app\":\"other\"}") }
        assertThrows(IllegalArgumentException::class.java) { importJson("not json") }
    }
}
