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
    val createdAt: Long = System.currentTimeMillis(),
    val originalText: String? = null,      // raw spoken/shared text, kept for reference
    val audioPath: String? = null          // app-private audio file, if any
)

data class GoalItem(val id: Long = 0, val title: String, val createdAt: Long = System.currentTimeMillis())
data class StepItem(
    val id: Long = 0, val goalId: Long, val title: String,
    val done: Boolean = false, val doneAt: Long? = null, val sortOrder: Int = 0
)

// ---------- Voice / quick-add parsing (Arabic first, English basics) ----------

data class ParsedTask(
    val title: String,
    val dueAt: Long?,
    val originalText: String = "",
    val cleanedText: String = "",
    val assumption: String? = null,        // human-readable guess the user must confirm
    val needsConfirmation: Boolean = false,
    val priority: Priority = Priority.NORMAL
)

private val arabicDigits = mapOf('٠' to '0','١' to '1','٢' to '2','٣' to '3','٤' to '4','٥' to '5','٦' to '6','٧' to '7','٨' to '8','٩' to '9')
fun normalizeDigits(s: String) = s.map { arabicDigits[it] ?: it }.joinToString("")

// Filler that is safe to drop anywhere as a standalone token. Deliberately small:
// words that can carry meaning (زي "طيب" بمعنى جيد، "بص" كفعل) only drop at the start.
private val fillerAnywhere = setOf("يعني", "امم", "اممم", "ممم", "اه", "آه", "إمم")
private val fillerLeading = setOf("طيب", "بص", "بصي", "اسمع", "يعني", "اه", "آه", "امم", "ممم", "هو", "هي", "بقولك", "بقول لك")

/**
 * Conservative cleanup of spoken/shared text: drops hesitation filler and
 * immediately repeated words, normalizes spacing/punctuation. Never removes
 * content words; the raw text is kept separately on the task.
 */
fun cleanSpokenText(raw: String): String {
    var text = normalizeDigits(raw).replace(Regex("[\\r\\n\\t]+"), " ")
    text = text.replace(Regex("\\s+([،,.؟?!:؛])"), "$1")
    text = text.replace(Regex("([،,.؟?!:؛])\\1+"), "$1")
    val tokens = text.split(Regex("\\s+")).filter { it.isNotBlank() }
    val out = mutableListOf<String>()
    for ((i, tok) in tokens.withIndex()) {
        val bare = tok.trim('،', ',', '.', '؟', '?', '!', ':', '؛')
        if (bare in fillerAnywhere) continue
        if (out.isEmpty() && bare in fillerLeading) continue
        // drop immediately repeated word (أكلم أكلم المدير)
        val prevBare = out.lastOrNull()?.trim('،', ',', '.', '؟', '?', '!', ':', '؛')
        if (prevBare != null && prevBare.equals(bare, ignoreCase = true) && bare.isNotEmpty()) continue
        out += tok
    }
    // a leading filler may only become leading after earlier drops; loop once more
    while (out.isNotEmpty() && out.first().trim('،', ',', '.', '؟', '?', '!', ':', '؛') in fillerLeading) out.removeAt(0)
    return out.joinToString(" ").replace(Regex("\\s+"), " ").trim().trim('-', '،', ',', '.').trim()
}

/** Short clean title: first meaningful clause, capped, from an already date/time-stripped text. */
fun extractTitle(cleaned: String): String {
    var t = cleaned.replace(Regex("\\s+"), " ").trim().trim('-', '،', ',', '.').trim()
    // first clause only when the sentence is long and clearly continues
    val clauseSplit = Regex("""[،.؛]\s+|\s+وبعدين\s+|\s+بعدين\s+""").split(t)
    if (clauseSplit.size > 1 && clauseSplit[0].split(" ").size >= 3) t = clauseSplit[0].trim()
    val words = t.split(" ").filter { it.isNotBlank() }
    if (words.size > 10) t = words.take(10).joinToString(" ")
    if (t.length > 70) t = t.take(70).substringBeforeLast(" ").ifBlank { t.take(70) }
    return t.trim()
}

private val weekdayNames: List<Pair<List<String>, DayOfWeek>> = listOf(
    listOf("الأحد", "الاحد", "حد") to DayOfWeek.SUNDAY,
    listOf("الاتنين", "الاثنين", "الإثنين") to DayOfWeek.MONDAY,
    listOf("التلات", "الثلاثاء", "التلاتاء") to DayOfWeek.TUESDAY,
    listOf("الأربعاء", "الاربعاء", "الأربع", "الاربع") to DayOfWeek.WEDNESDAY,
    listOf("الخميس") to DayOfWeek.THURSDAY,
    listOf("الجمعة", "الجمعه") to DayOfWeek.FRIDAY,
    listOf("السبت") to DayOfWeek.SATURDAY
)

/**
 * Parses phrases like: "فكرني بكرة 9 أكلم المدير", "بعد ساعة أشرب مية",
 * "بكرة آخر اليوم ابعت التقرير", "الأحد الجاي أراجع الخطة", "كمان يومين أزور أهلي",
 * "النهاردة بالليل أقرأ", "بعد الاجتماع أبعت الملخص" (suggestion, needs confirmation).
 * [now] injectable for tests. Every guessed time is reported in [ParsedTask.assumption]
 * and the UI always shows a confirmation screen before saving voice/shared input.
 */
fun parseSpokenTask(raw: String, now: LocalDateTime = LocalDateTime.now(), zone: ZoneId = ZoneId.systemDefault()): ParsedTask {
    val original = raw.trim()
    var text = cleanSpokenText(raw)
    val cleaned = text
    var date: LocalDate? = null
    var time: LocalTime? = null
    var relativeMinutes: Long? = null
    var assumption: String? = null
    var needsConfirmation = false
    var priority = Priority.NORMAL

    fun strip(vararg phrases: String) {
        for (p in phrases) text = text.replace(p, " ", ignoreCase = true)
    }
    strip("فكرني", "ذكرني", "remind me to", "remind me")

    // priority keywords (kept out of the title)
    if (listOf("عاجل", "ضروري", "مهم جدا", "مهم جدًا", "أولوية عالية").any { text.contains(it) }) {
        priority = Priority.HIGH
        strip("عاجل", "ضروري", "مهم جدا", "مهم جدًا", "أولوية عالية")
    }

    // "after the meeting" style: no clock time exists, propose one for confirmation
    val afterEvent = listOf("بعد الاجتماع", "بعد ما أخلص الاجتماع", "بعد ما اخلص الاجتماع", "بعد الشغل", "لما أرجع", "لما ارجع")
        .firstOrNull { text.contains(it) }
    if (afterEvent != null) {
        strip(afterEvent)
        needsConfirmation = true
        assumption = "«$afterEvent» من غير ساعة مؤكدة — اقترحنا ميعاد تقريبي، عدّله لو مش مناسب"
        val due = now.plusHours(2)
        return ParsedTask(extractTitle(cleanSpokenText(text)).ifBlank { extractTitle(cleaned) },
            due.atZone(zone).toInstant().toEpochMilli(), original, cleaned, assumption, true, priority)
    }

    // relative days first (كمان يومين / بعد 3 أيام) — before generic بعد/بكرة handling
    val relDays = Regex("""(?:كمان|بعد)\s+(\d+)\s*(يوم|أيام|ايام)""").find(text)
    when {
        text.contains("كمان يومين") || text.contains("بعد يومين") -> {
            date = now.toLocalDate().plusDays(2); strip("كمان يومين", "بعد يومين")
        }
        relDays != null -> {
            date = now.toLocalDate().plusDays(relDays.groupValues[1].toLong())
            text = text.replace(relDays.value, " ")
        }
        text.contains("الأسبوع الجاي") || text.contains("الاسبوع الجاي") || text.contains("الأسبوع القادم") -> {
            date = now.toLocalDate().plusDays(7)
            strip("الأسبوع الجاي", "الاسبوع الجاي", "الأسبوع القادم")
            assumption = "الأسبوع الجاي اتحسبت نفس اليوم بعد 7 أيام — عدّل التاريخ لو قصدك يوم تاني"
        }
        text.contains("بعد بكرة") || text.contains("بعد غد") -> { date = now.toLocalDate().plusDays(2); strip("بعد بكرة", "بعد غد") }
        text.contains("بكرة") || text.contains("بكره") || text.contains("غدا") || text.contains("غدًا") || text.contains("tomorrow", true) -> {
            date = now.toLocalDate().plusDays(1); strip("بكرة", "بكره", "غدا", "غدًا", "tomorrow")
        }
        text.contains("النهاردة") || text.contains("النهارده") || text.contains("اليوم") || text.contains("today", true) -> {
            date = now.toLocalDate(); strip("النهاردة", "النهارده", "اليوم", "today")
        }
    }
    // weekday names (الأحد الجاي / يوم الخميس / الجمعة)
    if (date == null) {
        for ((names, dow) in weekdayNames) {
            val hit = names.firstOrNull { name ->
                Regex("""(?<![\p{L}\p{N}])(?:يوم\s+)?${Regex.escape(name)}(?:\s+(الجاي|القادم|اللي جاي))?(?![\p{L}\p{N}])""").containsMatchIn(text)
            } ?: continue
            val m = Regex("""(?<![\p{L}\p{N}])(?:يوم\s+)?${Regex.escape(hit)}(?:\s+(الجاي|القادم|اللي جاي))?(?![\p{L}\p{N}])""").find(text)!!
            val explicitNext = m.groupValues[1].isNotEmpty()
            var delta = (dow.value - now.dayOfWeek.value + 7) % 7
            if (delta == 0 && explicitNext) delta = 7
            date = now.toLocalDate().plusDays(delta.toLong())
            text = text.replace(m.value, " ")
            break
        }
    }
    // part-of-day defaults, only when no explicit clock time is present
    // ("9 بالليل" must stay 21:00, not become the 20:00 default)
    val hasExplicitClock = Regex("""(?:الساعة|الساعه)\s*\d|\d{1,2}:\d{2}|\d{1,2}\s*(صباحا|صباحًا|الصبح|مساء|مساءً|بالليل|ظهرا|العصر|am|pm)""")
        .containsMatchIn(text)
    if (!hasExplicitClock) when {
        text.contains("آخر اليوم") || text.contains("اخر اليوم") -> {
            time = LocalTime.of(17, 0); strip("آخر اليوم", "اخر اليوم")
            assumption = "آخر اليوم اتحسبت 5:00 مساءً — تقدر تعدلها"
            if (date == null) date = now.toLocalDate()
        }
        text.contains("بالليل") -> {
            time = LocalTime.of(20, 0); strip("بالليل")
            assumption = "بالليل اتحسبت 8:00 مساءً — تقدر تعدلها"
            if (date == null) date = now.toLocalDate()
        }
        (text.contains("الصبح") || text.contains("صباحا") || text.contains("صباحًا")) -> {
            time = LocalTime.of(9, 0); strip("الصبح", "صباحا", "صباحًا")
            assumption = "الصبح اتحسبت 9:00 صباحًا — تقدر تعدلها"
            if (date == null) date = now.toLocalDate()
        }
    }
    // relative: بعد ساعة / بعد ساعتين / بعد N ساعة / بعد N دقيقة
    val relHour = Regex("""بعد\s+(\d+)\s*(ساعة|ساعات|ساعه)""").find(text)
    val relMin = Regex("""بعد\s+(\d+)\s*(دقيقة|دقائق|دقيقه)""").find(text)
    when {
        text.contains("بعد ساعتين") -> { relativeMinutes = 120; strip("بعد ساعتين") }
        text.contains("بعد نص ساعة") -> { relativeMinutes = 30; strip("بعد نص ساعة") }
        text.contains("بعد ساعة") || text.contains("بعد ساعه") -> { relativeMinutes = 60; strip("بعد ساعة", "بعد ساعه") }
        relHour != null -> { relativeMinutes = relHour.groupValues[1].toLong() * 60; text = text.replace(relHour.value, " ") }
        relMin != null -> { relativeMinutes = relMin.groupValues[1].toLong(); text = text.replace(relMin.value, " ") }
    }
    if (relativeMinutes != null) {
        val due = now.plusMinutes(relativeMinutes)
        return ParsedTask(extractTitle(cleanSpokenText(text)).ifBlank { extractTitle(cleaned) },
            due.atZone(zone).toInstant().toEpochMilli(), original, cleaned, assumption, needsConfirmation, priority)
    }
    // clock time: الساعة 9 / 9 صباحا / 6 مساء / 18:30 / bare 9 at start or end.
    // A bare number in the middle ("ابعت 3 أجهزة بكرة") is a count, not a time.
    val clock = Regex("""(?:الساعة|الساعه)?\s*(\d{1,2})(?::(\d{2}))?\s*(صباحا|صباحًا|الصبح|مساء|مساءً|بالليل|ظهرا|العصر|am|pm)?""")
    val m = clock.findAll(text).firstOrNull { cand ->
        val hasMarker = cand.value.contains("الساع") || cand.groupValues[2].isNotEmpty() || cand.groupValues[3].isNotEmpty()
        val atEdge = text.substring(0, cand.range.first).isBlank() || text.substring(cand.range.last + 1).isBlank()
        (hasMarker || (date != null && atEdge)) && cand.groupValues[1].toInt() in 0..23
    }
    if (m != null) {
        var h = m.groupValues[1].toInt()
        val min = m.groupValues[2].toIntOrNull() ?: 0
        val suffix = m.groupValues[3]
        if (min in 0..59) {
            if ((suffix in listOf("مساء", "مساءً", "بالليل", "العصر", "pm")) && h < 12) h += 12
            if (suffix == "ظهرا" && h < 12) h = 12
            if ((suffix in listOf("صباحا", "صباحًا", "الصبح", "am")) && h == 12) h = 0
            time = LocalTime.of(h % 24, min)
            assumption = null // explicit clock time wins over part-of-day guess
            text = text.replace(m.value, " ")
        }
    }
    val title = extractTitle(cleanSpokenText(text)).ifBlank { extractTitle(cleaned) }
    val dueDate = date ?: now.toLocalDate()
    val due = if (time != null) {
        var dt = LocalDateTime.of(dueDate, time)
        if (date == null && dt.isBefore(now)) dt = dt.plusDays(1)
        dt.atZone(zone).toInstant().toEpochMilli()
    } else if (date != null) {
        assumption = assumption ?: "مفيش ساعة مذكورة — اتحطت 9:00 صباحًا، تقدر تعدلها"
        LocalDateTime.of(dueDate, LocalTime.of(9, 0)).atZone(zone).toInstant().toEpochMilli()
    } else null // no time mentioned: today's task, no alarm time
    return ParsedTask(title, due, original, cleaned, assumption, needsConfirmation, priority)
}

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
    val safeLat = if (lat.isFinite()) lat.coerceIn(-89.9, 89.9) else 30.0131
    val safeLon = if (lon.isFinite()) lon.coerceIn(-180.0, 180.0) else 31.2089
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
    val noon = 12.0 + tzHours - safeLon / 15.0 - eqT
    fun hourAngle(angleDeg: Double): Double {
        val latR = Math.toRadians(safeLat)
        val denom = cos(latR) * cos(decl)
        if (denom == 0.0) return 6.0
        val cosH = (sin(Math.toRadians(-angleDeg)) - sin(latR) * sin(decl)) / denom
        return Math.toDegrees(acos(cosH.coerceIn(-1.0, 1.0))) / 15.0
    }
    fun toTime(hours: Double): LocalTime {
        if (!hours.isFinite()) return LocalTime.of(5, 0)
        val h = ((hours % 24) + 24) % 24
        val totalMin = Math.round(h * 60).toInt().mod(24 * 60)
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

/** Next prayer fire strictly on a future day (used when completing or auto-advancing a repeating prayer task). */
fun nextPrayerTomorrow(anchor: PrayerAnchor, now: LocalDateTime, lat: Double, lon: Double, zone: ZoneId): Long? {
    if (anchor == PrayerAnchor.NONE) return null
    val tomorrow = now.toLocalDate().plusDays(1)
    val (fajr, maghrib) = prayerTimes(tomorrow, lat, lon, zone)
    val t = if (anchor == PrayerAnchor.FAJR) fajr else maghrib
    return LocalDateTime.of(tomorrow, t).atZone(zone).toInstant().toEpochMilli()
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

const val BACKUP_VERSION = 2

fun exportJson(tasks: List<TaskItem>, goals: List<GoalItem>, steps: List<StepItem>): String {
    val root = JSONObject()
    root.put("app", "khatwa"); root.put("version", BACKUP_VERSION)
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
            put("originalText", t.originalText ?: JSONObject.NULL)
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
    val version = root.optInt("version", 1)
    if (version < 1 || version > BACKUP_VERSION) throw IllegalArgumentException("unsupported backup version: $version")
    val tasksArr = root.optJSONArray("tasks") ?: throw IllegalArgumentException("no tasks")
    val goalsArr = root.optJSONArray("goals") ?: JSONArray()
    val stepsArr = root.optJSONArray("steps") ?: JSONArray()
    fun JSONObject.optLongOrNull(k: String): Long? = if (isNull(k)) null else optLong(k).takeIf { has(k) }
    val tasks = (0 until tasksArr.length()).map { i ->
        val o = tasksArr.optJSONObject(i) ?: throw IllegalArgumentException("invalid task entry")
        val title = o.optString("title").trim()
        if (title.isEmpty()) throw IllegalArgumentException("task without title")
        TaskItem(
            id = o.optLong("id"), title = title, dueAt = o.optLongOrNull("dueAt"),
            priority = runCatching { Priority.valueOf(o.optString("priority")) }.getOrDefault(Priority.NORMAL),
            goalId = o.optLongOrNull("goalId"),
            repeat = runCatching { RepeatType.valueOf(o.optString("repeat")) }.getOrDefault(RepeatType.NONE),
            repeatDaysMask = o.optInt("repeatDaysMask"), repeatEveryDays = o.optInt("repeatEveryDays", 1).coerceAtLeast(1),
            paused = o.optBoolean("paused"), snoozeCount = o.optInt("snoozeCount").coerceAtLeast(0),
            done = o.optBoolean("done"), doneAt = o.optLongOrNull("doneAt"),
            prayerAnchor = runCatching { PrayerAnchor.valueOf(o.optString("prayerAnchor")) }.getOrDefault(PrayerAnchor.NONE),
            placeTag = runCatching { PlaceTag.valueOf(o.optString("placeTag")) }.getOrDefault(PlaceTag.NONE),
            createdAt = o.optLong("createdAt", System.currentTimeMillis()),
            originalText = if (o.isNull("originalText")) null else o.optString("originalText").ifBlank { null }
            // audioPath intentionally not restored: the JSON backup does not carry audio files
        )
    }
    val goals = (0 until goalsArr.length()).map { i ->
        val o = goalsArr.optJSONObject(i) ?: throw IllegalArgumentException("invalid goal entry")
        val title = o.optString("title").trim()
        if (title.isEmpty()) throw IllegalArgumentException("goal without title")
        GoalItem(o.optLong("id"), title, o.optLong("createdAt", System.currentTimeMillis()))
    }
    val steps = (0 until stepsArr.length()).map { i ->
        val o = stepsArr.optJSONObject(i) ?: throw IllegalArgumentException("invalid step entry")
        val title = o.optString("title").trim()
        if (title.isEmpty()) throw IllegalArgumentException("step without title")
        StepItem(o.optLong("id"), o.optLong("goalId"), title, o.optBoolean("done"), o.optLongOrNull("doneAt"), o.optInt("sortOrder"))
    }
    return Backup(tasks, goals, steps)
}
