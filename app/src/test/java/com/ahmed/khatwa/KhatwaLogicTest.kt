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
        assertEquals(3_610_000L, s.dueAt)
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

    // ---------- v1.1.0: filtering, deeper dates, confirmation assumptions ----------

    private fun dueOf(p: ParsedTask) =
        java.time.Instant.ofEpochMilli(p.dueAt!!).atZone(zone).toLocalDateTime()

    @Test fun filterFillerAndRepeats() {
        assertEquals("أكلم المدير بكرة", cleanSpokenText("طيب يعني اه أكلم أكلم المدير بكرة"))
        assertEquals("ابعت التقرير", cleanSpokenText("بص امم ابعت ابعت التقرير"))
        // meaningful words survive: طيب inside a sentence is kept
        assertEquals("الجو طيب النهاردة", cleanSpokenText("الجو طيب النهاردة"))
        assertEquals("أشتري طلبات البيت", cleanSpokenText("  أشتري   طلبات  البيت . "))
    }

    @Test fun extractShortTitleFromLongSentence() {
        val p = parseSpokenTask("طيب يعني بكرة آخر اليوم ابعت على الثريد الأجهزة اللي لسه أوفلاين، وقول للي بعت الميل إن فيه تلاتة مش ظاهرين", now, zone)
        assertEquals("ابعت على الثريد الأجهزة اللي لسه أوفلاين", p.title)
        assertEquals(LocalDateTime.of(2026, 12, 20, 17, 0), dueOf(p))
        assertNotNull(p.assumption)
        assertTrue(p.originalText.contains("أوفلاين"))
    }

    @Test fun tomorrowMorningAndTonight() {
        val morning = parseSpokenTask("بكرة الصبح أراجع الخطة", now, zone)
        assertEquals(LocalDateTime.of(2026, 12, 20, 9, 0), dueOf(morning))
        assertEquals("أراجع الخطة", morning.title)
        val night = parseSpokenTask("النهاردة بالليل أقرأ عشر صفحات", now, zone)
        assertEquals(LocalDateTime.of(2026, 12, 19, 20, 0), dueOf(night))
        assertEquals("أقرأ عشر صفحات", night.title)
    }

    @Test fun weekdayNextAndInTwoDaysAndNextWeek() {
        // now = Saturday 2026-12-19
        val sunday = parseSpokenTask("الأحد الجاي أزور أهلي", now, zone)
        assertEquals(LocalDate.of(2026, 12, 20), dueOf(sunday).toLocalDate())
        assertEquals("أزور أهلي", sunday.title)
        val saturdayNext = parseSpokenTask("السبت الجاي ألعب كورة", now, zone)
        assertEquals(LocalDate.of(2026, 12, 26), dueOf(saturdayNext).toLocalDate())
        val twoDays = parseSpokenTask("كمان يومين أستلم الطلب", now, zone)
        assertEquals(LocalDate.of(2026, 12, 21), dueOf(twoDays).toLocalDate())
        val nextWeek = parseSpokenTask("الأسبوع الجاي أبدأ الكورس", now, zone)
        assertEquals(LocalDate.of(2026, 12, 26), dueOf(nextWeek).toLocalDate())
        assertNotNull(nextWeek.assumption)
    }

    @Test fun afterMeetingNeedsConfirmation() {
        val p = parseSpokenTask("بعد الاجتماع ابعت الملخص للفريق", now, zone)
        assertTrue(p.needsConfirmation)
        assertNotNull(p.assumption)
        assertEquals("ابعت الملخص للفريق", p.title)
        assertEquals(now.plusHours(2), dueOf(p))
    }

    @Test fun bareNumberInMiddleIsCountNotTime() {
        val p = parseSpokenTask("بكرة ابعت 3 أجهزة للصيانة", now, zone)
        assertEquals("ابعت 3 أجهزة للصيانة", p.title)
        assertEquals(LocalDateTime.of(2026, 12, 20, 9, 0), dueOf(p)) // date-only default, confirmed in UI
    }

    @Test fun priorityKeywordAndOriginalKept() {
        val p = parseSpokenTask("يعني فكرني بكرة 9 أكلم المدير ضروري", now, zone)
        assertEquals(Priority.HIGH, p.priority)
        assertEquals("أكلم المدير", p.title)
        assertTrue(p.originalText.startsWith("يعني"))
    }

    @Test fun jsonBackupKeepsOriginalTextAndReadsV1() {
        val tasks = listOf(TaskItem(title = "ابعت التقرير", dueAt = 42L, originalText = "طيب يعني ابعت التقرير بكرة"))
        val back = importJson(exportJson(tasks, emptyList(), emptyList()))
        assertEquals("طيب يعني ابعت التقرير بكرة", back.tasks[0].originalText)
        assertNull(back.tasks[0].audioPath) // audio files are not carried in JSON
        val v1 = """{"app":"khatwa","version":1,"tasks":[{"id":1,"title":"قديمة","createdAt":5}],"goals":[],"steps":[]}"""
        val old = importJson(v1)
        assertEquals("قديمة", old.tasks[0].title)
        assertNull(old.tasks[0].originalText)
    }

    @Test fun explicitClockBeatsPartOfDayDefault() {
        val p = parseSpokenTask("بكرة 9 بالليل أكلم المدير", now, zone)
        assertEquals(LocalDateTime.of(2026, 12, 20, 21, 0), dueOf(p))
        val nightCount = parseSpokenTask("النهاردة بالليل ابعت 3 أجهزة", now, zone)
        assertEquals(LocalDateTime.of(2026, 12, 19, 20, 0), dueOf(nightCount))
        assertEquals("ابعت 3 أجهزة", nightCount.title)
    }

    @Test fun weekdayNameNotMatchedInsideWord() {
        val p = parseSpokenTask("أكلم واحد من الفريق", now, zone)
        assertNull(p.dueAt)
        assertEquals("أكلم واحد من الفريق", p.title)
    }

    @Test fun prayerTimesHandlesExtremeCoordsAndTomorrow() {
        val (f, m) = prayerTimes(LocalDate.of(2026, 12, 19), 90.0, 200.0, zone)
        assertNotNull(f); assertNotNull(m)
        val tomorrowFajr = nextPrayerTomorrow(PrayerAnchor.FAJR, now, 30.0131, 31.2089, zone)!!
        val dt = java.time.Instant.ofEpochMilli(tomorrowFajr).atZone(zone).toLocalDate()
        assertEquals(LocalDate.of(2026, 12, 20), dt)
    }

    @Test fun importJsonRejectsBadVersionAndBlankGoalOrStep() {
        assertThrows(IllegalArgumentException::class.java) {
            importJson("""{"app":"khatwa","version":99,"tasks":[],"goals":[],"steps":[]}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            importJson("""{"app":"khatwa","version":2,"tasks":[],"goals":[{"id":1,"title":"  "}],"steps":[]}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            importJson("""{"app":"khatwa","version":2,"tasks":[],"goals":[],"steps":[{"id":1,"goalId":1,"title":""}]}""")
        }
    }
}
