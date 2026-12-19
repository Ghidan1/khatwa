package com.ahmed.khatwa.core

import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.sin

// ---------- Plain models (shared by Room mapping, JSON backup, tests) ----------

enum class Priority { LOW, NORMAL, HIGH }
enum class RepeatType { NONE, DAILY, WEEKDAYS, EVERY_N_DAYS }
enum class PrayerAnchor { NONE, FAJR, MAGHRIB }
enum class PlaceTag { NONE, HOME, WORK }

data class TaskItem(
    val id: Long = 0,
    val title: String,
    val dueAt: Long? = null,               // epoch millis of next occurrence
    val priority: Priority = Priority.NORMAL,
    val goalId: Long? = null,
    val repeat: RepeatType = RepeatType.NONE,
    val repeatDaysMask: Int = 0,           // bit0=Mon .. bit6=Sun for WEEKDAYS
    val repeatEveryDays: Int = 1,
    val paused: Boolean = false,
    val snoozeCount: Int = 0,
    val done: Boolean = false,
    val doneAt: Long? = null,
    val prayerAnchor: PrayerAnchor = PrayerAnchor.NONE,
    val placeTag: PlaceTag = PlaceTag.NONE,
    val createdAt: Long = System.currentTimeMillis()
)

data class GoalItem(val id: Long = 0, val title: String, val createdAt: Long = System.currentTimeMillis())
data class StepItem(
    val id: Long = 0, val goalId: Long, val title: String,
    val done: Boolean = false, val doneAt: Long? = null, val sortOrder: Int = 0
)

// ---------- Voice / quick-add parsing (Arabic first, English basics) ----------

data class ParsedTask(val title: String, val dueAt: Long?)

private val arabicDigits = mapOf('٠' to '0','١' to '1','٢' to '2','٣' to '3','٤' to '4','٥' to '5','٦' to '6','٧' to '7','٨' to '8','٩' to '9')
fun normalizeDigits(s: String) = s.map { arabicDigits[it] ?: it }.joinToString("")

/**
 * Parses phrases like: "فكرني بكرة 9 أكلم المدير", "بعد ساعة أشرب مية",
 * "النهاردة 6 مساء أروح الجيم", "tomorrow 9 call manager".
 * [now] injectable for tests. No time found -> due today end-of-day marker (null time, caller uses today).
 */
fun parseSpokenTask(raw: String, now: LocalDateTime = LocalDateTime.now(), zone: ZoneId = ZoneId.systemDefault()): ParsedTask {
    var text = normalizeDigits(raw).trim()
    var date: LocalDate? = null
    var time: LocalTime? = null
    var relativeMinutes: Long? = null

    fun strip(vararg phrases: String) {
        for (p in phrases) text = text.replace(p, " ", ignoreCase = true)
    }
    strip("فكرني", "ذكرني", "remind me to", "remind me")

    when {
        text.contains("بعد بكرة") || text.contains("بعد غد") -> { date = now.toLocalDate().plusDays(2); strip("بعد بكرة", "بعد غد") }
        text.contains("بكرة") || text.contains("بكره") || text.contains("غدا") || text.contains("غدًا") || text.contains("tomorrow", true) -> {
            date = now.toLocalDate().plusDays(1); strip("بكرة", "بكره", "غدا", "غدًا", "tomorrow")
        }
        text.contains("النهاردة") || text.contains("النهارده") || text.contains("اليوم") || text.contains("today", true) -> {
            date = now.toLocalDate(); strip("النهاردة", "النهارده", "اليوم", "today")
        }
    }
    // relative: بعد ساعة / بعد ساعتين / بعد N ساعة / بعد N دقيقة / in N hours
    val relHour = Regex("""بعد\s+(\d+)\s*(ساعة|ساعات|ساعه)""").find(text)
    val relMin = Regex("""بعد\s+(\d+)\s*(دقيقة|دقائق|دقيقه)""").find(text)
    when {
        text.contains("بعد ساعتين") -> { relativeMinutes = 120; strip("بعد ساعتين") }
        text.contains("بعد ساعة") || text.contains("بعد ساعه") -> { relativeMinutes = 60; strip("بعد ساعة", "بعد ساعه") }
        text.contains("بعد نص ساعة") -> { relativeMinutes = 30; strip("بعد نص ساعة") }
        relHour != null -> { relativeMinutes = relHour.groupValues[1].toLong() * 60; text = text.replace(relHour.value, " ") }
        relMin != null -> { relativeMinutes = relMin.groupValues[1].toLong(); text = text.replace(relMin.value, " ") }
    }
    if (relativeMinutes != null) {
        val due = now.plusMinutes(relativeMinutes)
        return ParsedTask(cleanTitle(text), due.atZone(zone).toInstant().toEpochMilli())
    }
    // clock time: الساعة 9 / 9 صباحا / 6 مساء / 18:30 / 9:30
    val clock = Regex("""(?:الساعة|الساعه)?\s*(\d{1,2})(?::(\d{2}))?\s*(صباحا|صباحًا|الصبح|مساء|مساءً|بالليل|ظهرا|العصر|am|pm)?""")
    val m = clock.find(text)
    if (m != null && (m.value.contains("الساع") || m.groupValues[2].isNotEmpty() || m.groupValues[3].isNotEmpty() || date != null)) {
        var h = m.groupValues[1].toInt()
        val min = m.groupValues[2].toIntOrNull() ?: 0
        val suffix = m.groupValues[3]
        if (h in 0..23 && min in 0..59) {
            if ((suffix in listOf("مساء", "مساءً", "بالليل", "العصر", "pm")) && h < 12) h += 12
            if (suffix == "ظهرا" && h < 12) h = 12
            if ((suffix in listOf("صباحا", "صباحًا", "الصبح", "am")) && h == 12) h = 0
            time = LocalTime.of(h % 24, min)
            text = text.replace(m.value, " ")
        }
    }
    val title = cleanTitle(text).ifBlank { cleanTitle(raw) }
    val dueDate = date ?: now.toLocalDate()
    val due = if (time != null) {
        var dt = LocalDateTime.of(dueDate, time)
        if (date == null && dt.isBefore(now)) dt = dt.plusDays(1)
        dt.atZone(zone).toInstant().toEpochMilli()
    } else if (date != null) {
        LocalDateTime.of(dueDate, LocalTime.of(9, 0)).atZone(zone).toInstant().toEpochMilli()
    } else null // no time mentioned: today's task, no alarm time
    return ParsedTask(title, due)
}

private fun cleanTitle(s: String) = s.replace(Regex("\\s+"), " ").trim().trim('-', '،', ',', '.').trim()

// ---------- Recurrence & snooze ----------

/** Next occurrence strictly after [afterMillis], keeping time-of-day of [currentDue]. Null if not repeating. */
fun nextOccurrence(task: TaskItem, afterMillis: Long, zone: ZoneId = ZoneId.systemDefault()): Long? {
    if (task.repeat == RepeatType.NONE || task.dueAt == null) return null
    val base = Instant.ofEpochMilli(task.dueAt).atZone(zone).toLocalDateTime()
    var candidate = base
    var guard = 0
    while (candidate.atZone(zone).toInstant().toEpochMilli() <= afterMillis && guard++ < 400) {
        candidate = when (task.repeat) {
            RepeatType.DAILY -> candidate.plusDays(1)
            RepeatType.EVERY_N_DAYS -> candidate.plusDays(task.repeatEveryDays.coerceAtLeast(1).toLong())
            RepeatType.WEEKDAYS -> {
                var c = candidate.plusDays(1)
                var g2 = 0
                while (!maskHas(task.repeatDaysMask, c.dayOfWeek) && g2++ < 8) c = c.plusDays(1)
                c
            }
            RepeatType.NONE -> return null
        }
    }
    return candidate.atZone(zone).toInstant().toEpochMilli()
}

fun maskHas(mask: Int, day: DayOfWeek): Boolean {
    if (mask == 0) return true
    val bit = day.value - 1 // Mon=0
    return (mask shr bit) and 1 == 1
}

/** Snooze does not change the recurrence rule; it only moves the next fire time. */
fun snoozed(task: TaskItem, minutes: Long, now: Long = System.currentTimeMillis()): TaskItem =
    task.copy(dueAt = now + minutes * 60_000, snoozeCount = task.snoozeCount + 1, done = false, doneAt = null)

fun snoozeToTomorrow(task: TaskItem, now: LocalDateTime = LocalDateTime.now(), zone: ZoneId = ZoneId.systemDefault()): TaskItem {
    val t = task.dueAt?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalTime() } ?: LocalTime.of(9, 0)
    val due = LocalDateTime.of(now.toLocalDate().plusDays(1), t)
    return task.copy(dueAt = due.atZone(zone).toInstant().toEpochMilli(), snoozeCount = task.snoozeCount + 1, done = false, doneAt = null)
}

// ---------- Prayer times (approximate, local, no internet) ----------

/**
 * Approximate Fajr/Maghrib for given coordinates using standard solar equations
 * (Egyptian convention: Fajr angle 19.5°, Maghrib = sunset 0.833°).
 * Result is approximate within a few minutes; the UI says so.
 */
fun prayerTimes(date: LocalDate, lat: Double, lon: Double, zone: ZoneId): Pair<LocalTime, LocalTime> {
    val tzHours = zone.rules.getOffset(date.atTime(12, 0)).totalSeconds / 3600.0
    val jd = date.toEpochDay() + 2440587.5 + 0.5 // julian day at noon-ish
    val d = jd - 2451545.0
    val g = Math.toRadians((357.529 + 0.98560028 * d) % 360)
    val q = (280.459 + 0.98564736 * d) % 360
    val l = Math.toRadians((q + 1.915 * sin(g) + 0.020 * sin(2 * g)) % 360)
    val e = Math.toRadians(23.439 - 0.00000036 * d)
    val decl = kotlin.math.asin(sin(e) * sin(l))
    val raHours = ((Math.toDegrees(kotlin.math.atan2(cos(e) * sin(l), cos(l))) / 15.0) + 24) % 24
    val eqT = q / 15.0 - raHours
    val noon = 12.0 + tzHours - lon / 15.0 - eqT
    fun hourAngle(angleDeg: Double): Double {
        val latR = Math.toRadians(lat)
        val cosH = (sin(Math.toRadians(-angleDeg)) - sin(latR) * sin(decl)) / (cos(latR) * cos(decl))
        return Math.toDegrees(acos(cosH.coerceIn(-1.0, 1.0))) / 15.0
    }
    fun toTime(hours: Double): LocalTime {
        val h = ((hours % 24) + 24) % 24
        val totalMin = Math.round(h * 60).toInt() % (24 * 60)
        return LocalTime.of(totalMin / 60, totalMin % 60)
    }
    val fajr = toTime(noon - hourAngle(19.5))
    val maghrib = toTime(noon + hourAngle(0.833))
    return fajr to maghrib
}

/** Next fire time for a prayer-anchored task: today's prayer if still ahead, else tomorrow's. */
fun nextPrayerFire(anchor: PrayerAnchor, now: LocalDateTime, lat: Double, lon: Double, zone: ZoneId): Long? {
    if (anchor == PrayerAnchor.NONE) return null
    for (offset in 0..1) {
        val date = now.toLocalDate().plusDays(offset.toLong())
        val (fajr, maghrib) = prayerTimes(date, lat, lon, zone)
        val t = if (anchor == PrayerAnchor.FAJR) fajr else maghrib
        val dt = LocalDateTime.of(date, t)
        if (dt.isAfter(now)) return dt.atZone(zone).toInstant().toEpochMilli()
    }
    return null
}

// ---------- Progress, streak, weekly review ----------

fun goalProgress(steps: List<StepItem>): Int =
    if (steps.isEmpty()) 0 else (steps.count { it.done } * 100 / steps.size)

/** Consecutive days (ending today or yesterday) with at least one completed task/step. */
fun streakDays(completionMillis: List<Long>, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): Int {
    if (completionMillis.isEmpty()) return 0
    val days = completionMillis.map { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }.toSet()
    var cursor = when {
        days.contains(today) -> today
        days.contains(today.minusDays(1)) -> today.minusDays(1)
        else -> return 0
    }
    var streak = 0
    while (days.contains(cursor)) { streak++; cursor = cursor.minusDays(1) }
    return streak
}

data class WeekReview(val done: Int, val total: Int, val percent: Int, val mostSnoozed: TaskItem?)

fun weekReview(tasks: List<TaskItem>, now: Long = System.currentTimeMillis()): WeekReview {
    val weekAgo = now - 7L * 24 * 3600 * 1000
    val inWeek = tasks.filter { it.createdAt >= weekAgo || (it.doneAt ?: 0) >= weekAgo || (it.dueAt ?: Long.MAX_VALUE) <= now }
    val done = inWeek.count { it.done }
    val total = inWeek.size
    return WeekReview(done, total, if (total == 0) 0 else done * 100 / total,
        tasks.filter { !it.done && it.snoozeCount > 0 }.maxByOrNull { it.snoozeCount })
}

// ---------- JSON backup ----------

fun exportJson(tasks: List<TaskItem>, goals: List<GoalItem>, steps: List<StepItem>): String {
    val root = JSONObject()
    root.put("app", "khatwa"); root.put("version", 1)
    root.put("exportedAt", System.currentTimeMillis())
    root.put("tasks", JSONArray().apply { tasks.forEach { t ->
        put(JSONObject().apply {
            put("id", t.id); put("title", t.title); put("dueAt", t.dueAt ?: JSONObject.NULL)
            put("priority", t.priority.name); put("goalId", t.goalId ?: JSONObject.NULL)
            put("repeat", t.repeat.name); put("repeatDaysMask", t.repeatDaysMask)
            put("repeatEveryDays", t.repeatEveryDays); put("paused", t.paused)
            put("snoozeCount", t.snoozeCount); put("done", t.done)
            put("doneAt", t.doneAt ?: JSONObject.NULL); put("prayerAnchor", t.prayerAnchor.name)
            put("placeTag", t.placeTag.name); put("createdAt", t.createdAt)
        })
    }})
    root.put("goals", JSONArray().apply { goals.forEach { g ->
        put(JSONObject().apply { put("id", g.id); put("title", g.title); put("createdAt", g.createdAt) })
    }})
    root.put("steps", JSONArray().apply { steps.forEach { s ->
        put(JSONObject().apply {
            put("id", s.id); put("goalId", s.goalId); put("title", s.title)
            put("done", s.done); put("doneAt", s.doneAt ?: JSONObject.NULL); put("sortOrder", s.sortOrder)
        })
    }})
    return root.toString(2)
}

data class Backup(val tasks: List<TaskItem>, val goals: List<GoalItem>, val steps: List<StepItem>)

/** Throws IllegalArgumentException on anything that is not a valid Khatwa backup. */
fun importJson(text: String): Backup {
    val root = try { JSONObject(text) } catch (e: Exception) { throw IllegalArgumentException("not json") }
    if (root.optString("app") != "khatwa") throw IllegalArgumentException("not khatwa backup")
    val tasksArr = root.optJSONArray("tasks") ?: throw IllegalArgumentException("no tasks")
    val goalsArr = root.optJSONArray("goals") ?: JSONArray()
    val stepsArr = root.optJSONArray("steps") ?: JSONArray()
    fun JSONObject.optLongOrNull(k: String): Long? = if (isNull(k)) null else optLong(k).takeIf { has(k) }
    val tasks = (0 until tasksArr.length()).map { i ->
        val o = tasksArr.getJSONObject(i)
        val title = o.optString("title").trim()
        if (title.isEmpty()) throw IllegalArgumentException("task without title")
        TaskItem(
            id = o.optLong("id"), title = title, dueAt = o.optLongOrNull("dueAt"),
            priority = runCatching { Priority.valueOf(o.optString("priority")) }.getOrDefault(Priority.NORMAL),
            goalId = o.optLongOrNull("goalId"),
            repeat = runCatching { RepeatType.valueOf(o.optString("repeat")) }.getOrDefault(RepeatType.NONE),
            repeatDaysMask = o.optInt("repeatDaysMask"), repeatEveryDays = o.optInt("repeatEveryDays", 1),
            paused = o.optBoolean("paused"), snoozeCount = o.optInt("snoozeCount"),
            done = o.optBoolean("done"), doneAt = o.optLongOrNull("doneAt"),
            prayerAnchor = runCatching { PrayerAnchor.valueOf(o.optString("prayerAnchor")) }.getOrDefault(PrayerAnchor.NONE),
            placeTag = runCatching { PlaceTag.valueOf(o.optString("placeTag")) }.getOrDefault(PlaceTag.NONE),
            createdAt = o.optLong("createdAt", System.currentTimeMillis())
        )
    }
    val goals = (0 until goalsArr.length()).map { i ->
        val o = goalsArr.getJSONObject(i)
        GoalItem(o.optLong("id"), o.optString("title"), o.optLong("createdAt", System.currentTimeMillis()))
    }
    val steps = (0 until stepsArr.length()).map { i ->
        val o = stepsArr.getJSONObject(i)
        StepItem(o.optLong("id"), o.optLong("goalId"), o.optString("title"), o.optBoolean("done"), o.optLongOrNull("doneAt"), o.optInt("sortOrder"))
    }
    return Backup(tasks, goals, steps)
}
