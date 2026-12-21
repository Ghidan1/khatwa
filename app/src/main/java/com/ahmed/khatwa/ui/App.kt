package com.ahmed.khatwa.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ahmed.khatwa.KhatwaWidget
import com.ahmed.khatwa.core.*
import com.ahmed.khatwa.data.*
import com.ahmed.khatwa.notify.Notify
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.io.File
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale

val Green = Color(0xFFD97706)

/** Incoming ACTION_SEND payloads, consumed once by the confirmation screen. */
object ShareInbox {
    val pendingText = MutableStateFlow<String?>(null)
    val pendingAudioPath = MutableStateFlow<String?>(null)
}

data class PendingConfirm(val parsed: ParsedTask, val audioPath: String? = null)
val GreenLight = Color(0xFFFFF0D6)

data class KhatwaTheme(val id: String, val ar: String, val en: String, val primary: Color, val bright: Color, val soft: Color)
val KhatwaThemes = listOf(
    KhatwaTheme("khatwa", "خطوة", "Khatwa", Color(0xFFD97706), Color(0xFFF59E0B), Color(0xFFFFF0D6)),
    KhatwaTheme("ocean", "المحيطي", "Ocean", Color(0xFF0A4D7A), Color(0xFF1283C4), Color(0xFFE1F0F8)),
    KhatwaTheme("serenity", "سكينة", "Serenity", Color(0xFF0A6E4E), Color(0xFF3ECF9B), Color(0xFFDFF0E8)),
    KhatwaTheme("rose", "الورد والصنوبر", "Rosé Pine", Color(0xFF9D4E6B), Color(0xFFE08CAE), Color(0xFFF8E7EE)),
    KhatwaTheme("violet", "صباح بنفسجي", "Violet Morning", Color(0xFF6D4AC8), Color(0xFFA78BFA), Color(0xFFECE6FB)),
    KhatwaTheme("buddy", "رفيق", "Buddy", Color(0xFFC2510C), Color(0xFFF08A3C), Color(0xFFFDEBDD)),
    KhatwaTheme("night", "ليل فلكي", "Night Sky", Color(0xFF2B3A67), Color(0xFF7C9BF5), Color(0xFFE3E9F8)),
    KhatwaTheme("candy", "حلوى", "Candy", Color(0xFFC23B7A), Color(0xFFF27DB1), Color(0xFFFBE4EF)),
    KhatwaTheme("breathe", "تنفّس", "Breathe", Color(0xFF12836F), Color(0xFF4CC9B0), Color(0xFFDFF5F0))
)
fun khatwaTheme(id: String) = KhatwaThemes.firstOrNull { it.id == id } ?: KhatwaThemes.first()

class KhatwaViewModel : ViewModel() {
    private lateinit var dao: KhatwaDao
    private lateinit var appCtx: android.content.Context
    val tasks = MutableStateFlow<List<TaskItem>>(emptyList())
    val goals = MutableStateFlow<List<GoalItem>>(emptyList())
    val steps = MutableStateFlow<List<StepItem>>(emptyList())

    fun init(ctx: android.content.Context) {
        if (::dao.isInitialized) return
        appCtx = ctx.applicationContext
        dao = KhatwaDb.get(ctx).dao()
        viewModelScope.launch { dao.tasksFlow().collect { tasks.value = it.map { e -> e.toItem() } } }
        viewModelScope.launch { dao.goalsFlow().collect { goals.value = it.map { e -> e.toItem() } } }
        viewModelScope.launch { dao.stepsFlow().collect { steps.value = it.map { e -> e.toItem() } } }
        viewModelScope.launch { seedIfFirst() }
    }

    private suspend fun seedIfFirst() {
        val prefs = Prefs(appCtx)
        if (prefs.seeded) return
        prefs.seeded = true
        val samples = listOf(
            "شهادة الآيلتس" to listOf("مفردات أساسية", "قواعد", "محادثة 20 دقيقة", "اختبار تجريبي"),
            "اللياقة والجري" to listOf("مشي يومي", "جري 3 كم", "سباق 5 كم"),
            "مشروع جانبي" to listOf("الفكرة", "أول نسخة", "أول مستخدم")
        )
        samples.forEach { (title, stepTitles) ->
            val gid = dao.upsertGoal(GoalEntity(title = title, createdAt = System.currentTimeMillis()))
            stepTitles.forEachIndexed { i, s -> dao.upsertStep(StepEntity(goalId = gid, title = s, done = false, doneAt = null, sortOrder = i)) }
        }
    }

    fun saveTask(task: TaskItem) = viewModelScope.launch {
        val id = dao.upsertTask(TaskEntity.of(task))
        Notify.schedule(appCtx, task.copy(id = if (task.id == 0L) id else task.id))
        KhatwaWidget.refresh(appCtx)
    }
    fun deleteTask(task: TaskItem) = viewModelScope.launch {
        Notify.cancel(appCtx, task.id); dao.deleteTask(task.id)
        task.audioPath?.let { runCatching { File(it).delete() } }
        KhatwaWidget.refresh(appCtx)
    }
    fun toggleTask(task: TaskItem) {
        val now = System.currentTimeMillis()
        if (!task.done) {
            val next = nextOccurrence(task, now)
            if (next != null && task.prayerAnchor == PrayerAnchor.NONE)
                saveTask(task.copy(dueAt = next, done = false, doneAt = now))
            else saveTask(task.copy(done = true, doneAt = now))
        } else saveTask(task.copy(done = false, doneAt = null))
    }
    fun snoozeTomorrow(task: TaskItem) = saveTask(snoozeToTomorrow(task.copy(prayerAnchor = PrayerAnchor.NONE)))

    fun addGoal(title: String) = viewModelScope.launch {
        dao.upsertGoal(GoalEntity(title = title, createdAt = System.currentTimeMillis()))
    }
    fun deleteGoal(goal: GoalItem) = viewModelScope.launch {
        dao.deleteStepsOfGoal(goal.id); dao.deleteGoal(goal.id)
    }
    fun addStep(goalId: Long, title: String) = viewModelScope.launch {
        val order = steps.value.count { it.goalId == goalId }
        dao.upsertStep(StepEntity(goalId = goalId, title = title, done = false, doneAt = null, sortOrder = order))
    }
    fun toggleStep(step: StepItem) = viewModelScope.launch {
        dao.upsertStep(StepEntity(step.id, step.goalId, step.title, !step.done,
            if (!step.done) System.currentTimeMillis() else null, step.sortOrder))
    }
    fun deleteStep(step: StepItem) = viewModelScope.launch { dao.deleteStep(step.id) }

    fun stepToTask(step: StepItem, goalTitle: String) {
        val due = LocalDateTime.of(LocalDate.now(), LocalTime.of(9, 0))
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        saveTask(TaskItem(title = step.title, dueAt = due, goalId = step.goalId))
    }

    suspend fun exportText(): String = exportJson(
        dao.allTasks().map { it.toItem() }, dao.allGoals().map { it.toItem() }, dao.allSteps().map { it.toItem() })

    fun importBackup(backup: Backup, done: () -> Unit) = viewModelScope.launch {
        dao.allTasks().forEach { it.audioPath?.let { path -> runCatching { File(path).delete() } } }
        dao.clearTasks(); dao.clearGoals(); dao.clearSteps()
        backup.goals.forEach { dao.upsertGoal(GoalEntity(it.id, it.title, it.createdAt)) }
        backup.steps.forEach { dao.upsertStep(StepEntity(it.id, it.goalId, it.title, it.done, it.doneAt, it.sortOrder)) }
        backup.tasks.forEach { dao.upsertTask(TaskEntity.of(it)) }
        Notify.rescheduleAll(appCtx); KhatwaWidget.refresh(appCtx); done()
    }
}

data class L(val ar: Boolean) {
    fun t(a: String, e: String) = if (ar) a else e
}

@Composable
fun KhatwaApp(vm: KhatwaViewModel = viewModel()) {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { vm.init(ctx) }
    val prefs = remember { Prefs(ctx) }
    var lang by remember { mutableStateOf(prefs.lang) }
    var dark by remember { mutableStateOf(prefs.dark) }
    var themeId by remember { mutableStateOf(prefs.themeId) }
    val theme = khatwaTheme(themeId)
    val l = L(lang == "ar")
    val scheme = if (dark) darkColorScheme(primary = theme.bright, background = Color(0xFF171310), surface = Color(0xFF241D17))
        else lightColorScheme(primary = theme.primary, background = Color(0xFFFAF4EA), surface = Color.White)
    CompositionLocalProvider(LocalLayoutDirection provides if (l.ar) LayoutDirection.Rtl else LayoutDirection.Ltr) {
        MaterialTheme(colorScheme = scheme) {
            var tab by remember { mutableIntStateOf(0) }
            var pendingConfirm by remember { mutableStateOf<PendingConfirm?>(null) }
            val sharedText by ShareInbox.pendingText.collectAsState()
            val sharedAudio by ShareInbox.pendingAudioPath.collectAsState()
            LaunchedEffect(sharedText) {
                sharedText?.let { pendingConfirm = PendingConfirm(parseSpokenTask(it)); ShareInbox.pendingText.value = null }
            }
            LaunchedEffect(sharedAudio) {
                sharedAudio?.let { path ->
                    pendingConfirm = PendingConfirm(
                        ParsedTask(title = "", dueAt = null,
                            assumption = "الصوت اتحفظ عندك. التحويل التلقائي من ملف صوتي مش متاح أوفلاين بموثوقية، فاسمعه واملِ أو اكتب المهمة بنفسك قبل الحفظ.",
                            needsConfirmation = true),
                        audioPath = path)
                    ShareInbox.pendingAudioPath.value = null
                }
            }
            val tasks by vm.tasks.collectAsState()
            val goals by vm.goals.collectAsState()
            val steps by vm.steps.collectAsState()
            var showSettings by remember { mutableStateOf(false) }
            BackHandler(enabled = showSettings || tab != 0) {
                if (showSettings) showSettings = false else tab = 0
            }
            var updateRelease by remember { mutableStateOf<com.ahmed.khatwa.Update.Release?>(null) }
            var updateProgress by remember { mutableStateOf<Int?>(null) }
            val updateScope = rememberCoroutineScope()
            LaunchedEffect(Unit) {
                if (com.ahmed.khatwa.Update.isAutoUpdateEnabled(ctx)) {
                    val result = com.ahmed.khatwa.Update.check(ctx)
                    if (result is com.ahmed.khatwa.Update.CheckResult.Available) updateRelease = result.release
                }
            }
            Scaffold(
                bottomBar = {
                    NavigationBar {
                        listOf(l.t("النهاردة", "Today"), l.t("قولها", "Voice"), l.t("تركيز", "Focus"), l.t("أسبوعي", "Week"))
                            .forEachIndexed { i, label ->
                                NavigationBarItem(selected = tab == i && !showSettings, onClick = { tab = i; showSettings = false },
                                    icon = { Text(listOf("☀", "🎙", "◎", "▦")[i]) }, label = { Text(label) })
                            }
                    }
                }
            ) { pad ->
                Column(Modifier.padding(pad).fillMaxSize()) {
                    Row(
                        Modifier.fillMaxWidth()
                            .background(Brush.horizontalGradient(listOf(theme.primary, theme.bright)))
                            .padding(horizontal = 18.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(l.t("خطوة", "Khatwa"), color = Color.White, fontSize = 27.sp, fontWeight = FontWeight.Bold)
                            Text(l.t("يوم هادي، خطوة بخطوة", "A calm day, step by step"), color = Color.White.copy(alpha = .88f), fontSize = 13.sp)
                        }
                        IconButton(onClick = { showSettings = true }) { Text("⚙", color = Color.White, fontSize = 24.sp) }
                    }
                    if (showSettings) SettingsTab(vm, prefs, l, theme,
                        onLang = { lang = it; prefs.lang = it },
                        onDark = { dark = it; prefs.dark = it },
                        onTheme = { themeId = it; prefs.themeId = it },
                        onUpdateFound = { updateRelease = it })
                    else when (tab) {
                        0 -> TodayTab(vm, tasks, goals, l, theme) { parsed, audio -> pendingConfirm = PendingConfirm(parsed, audio) }
                        1 -> VoiceTab(l, theme) { parsed, audio -> pendingConfirm = PendingConfirm(parsed, audio) }
                        2 -> FocusTab(tasks, prefs, l, theme)
                        else -> WeekTab(vm, tasks, goals, steps, prefs, l, theme)
                    }
                }
            }
            updateRelease?.let { release ->
                AlertDialog(onDismissRequest = { if (updateProgress == null) updateRelease = null },
                    title = { Text(l.t("في تحديث جديد لخطوة ${release.version}", "Khatwa ${release.version} is available")) },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(l.t("هيتنزل جوه التطبيق وبعدها هيفتح التثبيت. بياناتك هتفضل زي ما هي.",
                                "It downloads inside the app, then opens the installer. Your data stays."))
                            updateProgress?.let { pct ->
                                LinearProgressIndicator(progress = { pct / 100f }, Modifier.fillMaxWidth())
                                Text(l.t("بينزّل التحديث… $pct%", "Downloading update… $pct%"))
                            }
                        }
                    },
                    confirmButton = {
                        Button(enabled = updateProgress == null, onClick = {
                            updateProgress = 0
                            updateScope.launch {
                                val ok = com.ahmed.khatwa.Update.downloadAndInstall(ctx, release) { updateProgress = it }
                                updateProgress = null
                                if (ok) updateRelease = null
                                else Toast.makeText(ctx, l.t("التحميل مكملش، جرب تاني", "Download failed, try again"), Toast.LENGTH_LONG).show()
                            }
                        }) { Text(l.t("نزّل وثبّت", "Download and install")) }
                    },
                    dismissButton = {
                        TextButton(enabled = updateProgress == null, onClick = { updateRelease = null }) {
                            Text(l.t("بعدين", "Later"))
                        }
                    })
            }
            pendingConfirm?.let { pending ->
                ConfirmParsedDialog(pending, l,
                    onDismiss = {
                        // unsaved shared/recorded audio does not linger
                        pending.audioPath?.let { runCatching { File(it).delete() } }
                        pendingConfirm = null
                    },
                    onSave = { task -> vm.saveTask(task); pendingConfirm = null })
            }
        }
    }
}

fun fmtDue(millis: Long?, l: L): String {
    if (millis == null) return l.t("النهاردة", "Today")
    val dt = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).toLocalDateTime()
    val today = LocalDate.now()
    val day = when (dt.toLocalDate()) {
        today -> l.t("النهاردة", "Today")
        today.plusDays(1) -> l.t("بكرة", "Tomorrow")
        else -> dt.format(DateTimeFormatter.ofPattern("d MMM", if (l.ar) Locale("ar") else Locale.ENGLISH))
    }
    return "$day ${dt.format(DateTimeFormatter.ofPattern("h:mm a", if (l.ar) Locale("ar") else Locale.ENGLISH))}"
}

@Composable
fun TodayTab(vm: KhatwaViewModel, tasks: List<TaskItem>, goals: List<GoalItem>, l: L, theme: KhatwaTheme, onConfirm: (ParsedTask, String?) -> Unit) {
    val ctx = LocalContext.current
    var showAdd by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<TaskItem?>(null) }
    var quick by remember { mutableStateOf("") }
    val zone = ZoneId.systemDefault()
    val endToday = LocalDate.now().plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    val todayTasks = tasks.filter { !it.done && (it.dueAt == null || it.dueAt < endToday || it.prayerAnchor != PrayerAnchor.NONE) }
    val upcoming = tasks.filter { !it.done && it.dueAt != null && it.dueAt >= endToday && it.prayerAnchor == PrayerAnchor.NONE }
    val doneToday = tasks.filter { it.done && (it.doneAt ?: 0) >= LocalDate.now().atStartOfDay(zone).toInstant().toEpochMilli() }

    val voiceLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            val spoken = res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (!spoken.isNullOrBlank()) onConfirm(parseSpokenTask(spoken), null)
        }
    }
    fun startVoice() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, if (l.ar) "ar-EG" else "en-US")
            putExtra(RecognizerIntent.EXTRA_PROMPT, l.t("قول المهمة… مثال: فكرني بكرة 9 أكلم المدير", "Say the task… e.g. tomorrow 9 call manager"))
        }
        try { voiceLauncher.launch(intent) } catch (e: Exception) {
            Toast.makeText(ctx, l.t("التعرف على الصوت مش متاح على الجهاز ده، اكتبها يدوي", "Speech recognition unavailable, type it instead"), Toast.LENGTH_LONG).show()
        }
    }

    // Optional in-app recording: the audio file stays attached to the task.
    var recorder by remember { mutableStateOf<MediaRecorder?>(null) }
    var recordingPath by remember { mutableStateOf<String?>(null) }
    fun stopRecording() {
        val rec = recorder ?: return
        val path = recordingPath
        runCatching { rec.stop() }
        runCatching { rec.release() }
        recorder = null; recordingPath = null
        if (path != null && File(path).length() > 0) {
            onConfirm(ParsedTask(title = "", dueAt = null,
                assumption = "سجلت صوتك واتحفظ. اسمعه واملِ أو اكتب المهمة وميعادها قبل الحفظ.",
                needsConfirmation = true), path)
        } else Toast.makeText(ctx, l.t("التسجيل طلع فاضي، جرب تاني", "Recording was empty, try again"), Toast.LENGTH_SHORT).show()
    }
    fun startRecording() {
        runCatching {
            val dir = File(ctx.filesDir, "audio").apply { mkdirs() }
            val file = File(dir, "rec_${System.currentTimeMillis()}.m4a")
            val rec = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(ctx) else @Suppress("DEPRECATION") MediaRecorder()
            rec.setAudioSource(MediaRecorder.AudioSource.MIC)
            rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            rec.setOutputFile(file.absolutePath)
            rec.prepare(); rec.start()
            recorder = rec; recordingPath = file.absolutePath
        }.onFailure {
            Toast.makeText(ctx, l.t("مش قادر أبدأ التسجيل على الجهاز ده", "Cannot start recording on this device"), Toast.LENGTH_LONG).show()
        }
    }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startRecording()
        else Toast.makeText(ctx, l.t("لازم إذن الميكروفون للتسجيل", "Microphone permission is needed to record"), Toast.LENGTH_LONG).show()
    }
    DisposableEffect(Unit) { onDispose { runCatching { recorder?.release() } } }

    LazyColumn(Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            val totalToday = todayTasks.size + doneToday.size
            Card(colors = CardDefaults.cardColors(containerColor = theme.soft), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (totalToday == 0) l.t("يومك فاضي وهادي", "Your day is clear and calm")
                        else l.t("خلصت ${doneToday.size} من $totalToday النهاردة", "Done ${doneToday.size} of $totalToday today"),
                        fontWeight = FontWeight.Bold, fontSize = 19.sp, color = theme.primary)
                    LinearProgressIndicator(
                        progress = { if (totalToday == 0) 0f else doneToday.size.toFloat() / totalToday },
                        Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(999.dp)),
                        color = theme.primary, trackColor = Color.White.copy(alpha = .65f))
                    Text(l.t("خطوة واحدة كمان وتقفل اليوم", "One more step and the day is yours"), color = Color.Gray, fontSize = 13.sp)
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                listOf(l.t("طلبات البيت", "Groceries"), l.t("تحضير الشغل", "Work prep"), l.t("مكالمة مهمة", "Important call")).forEach { tpl ->
                    AssistChip(onClick = { quick = tpl }, label = { Text(tpl) })
                }
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(quick, { quick = it }, Modifier.weight(1f),
                    label = { Text(l.t("مهمة سريعة…", "Quick task…")) }, singleLine = true)
                Spacer(Modifier.width(8.dp))
                Button(onClick = {
                    if (quick.isNotBlank()) {
                        val parsed = parseSpokenTask(quick)
                        vm.saveTask(TaskItem(title = parsed.title, dueAt = parsed.dueAt)); quick = ""
                    }
                }) { Text(l.t("ضيف", "Add")) }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(onClick = { editing = null; showAdd = true }) { Text(l.t("تفاصيل", "Details")) }
            }
        }
        item { Text(l.t("مهام النهاردة (${todayTasks.size})", "Today (${todayTasks.size})"), fontWeight = FontWeight.Bold, fontSize = 18.sp) }
        if (todayTasks.isEmpty()) item { Text(l.t("مفيش مهام متبقية النهاردة ✓", "Nothing left today ✓")) }
        items(todayTasks, key = { it.id }) { task ->
            TaskRow(task, goals, l, onToggle = { vm.toggleTask(task) }, onDelete = { vm.deleteTask(task) },
                onSnooze = { vm.snoozeTomorrow(task) }, onEdit = { editing = task; showAdd = true })
        }
        if (upcoming.isNotEmpty()) {
            item { Text(l.t("جاية بعد كده", "Upcoming"), fontWeight = FontWeight.Bold, fontSize = 18.sp) }
            items(upcoming, key = { it.id }) { task ->
                TaskRow(task, goals, l, onToggle = { vm.toggleTask(task) }, onDelete = { vm.deleteTask(task) },
                    onSnooze = { vm.snoozeTomorrow(task) }, onEdit = { editing = task; showAdd = true })
            }
        }
        if (doneToday.isNotEmpty()) {
            item { Text(l.t("خلصت النهاردة (${doneToday.size})", "Done today (${doneToday.size})"), fontWeight = FontWeight.Bold, fontSize = 18.sp) }
            items(doneToday, key = { it.id }) { task ->
                TaskRow(task, goals, l, onToggle = { vm.toggleTask(task) }, onDelete = { vm.deleteTask(task) },
                    onSnooze = { }, onEdit = { editing = task; showAdd = true })
            }
        }
    }
    if (showAdd) TaskDialog(editing, goals, l, onDismiss = { showAdd = false }) { vm.saveTask(it); showAdd = false }
}

@Composable
fun TaskRow(task: TaskItem, goals: List<GoalItem>, l: L, onToggle: () -> Unit, onDelete: () -> Unit, onSnooze: () -> Unit, onEdit: () -> Unit) {
    Card(Modifier.fillMaxWidth().clickable { onEdit() }) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(34.dp).clip(CircleShape)
                    .background(if (task.done) Color(0xFF16A34A) else Color.Transparent)
                    .border(2.5.dp, if (task.done) Color(0xFF16A34A) else MaterialTheme.colorScheme.primary, CircleShape)
                    .clickable { onToggle() },
                contentAlignment = Alignment.Center
            ) { if (task.done) Text("✓", color = Color.White, fontWeight = FontWeight.Bold) }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(task.title, fontWeight = FontWeight.Bold,
                    color = if (task.done) Color.Gray else MaterialTheme.colorScheme.onSurface)
                val bits = mutableListOf<String>()
                bits += when (task.prayerAnchor) {
                    PrayerAnchor.FAJR -> l.t("بعد الفجر (تقريبي)", "At Fajr (approx.)")
                    PrayerAnchor.MAGHRIB -> l.t("عند المغرب (تقريبي)", "At Maghrib (approx.)")
                    PrayerAnchor.NONE -> fmtDue(task.dueAt, l)
                }
                if (task.priority == Priority.HIGH) bits += l.t("أولوية عالية", "High priority")
                if (task.repeat != RepeatType.NONE) bits += l.t("متكررة", "Repeating") + if (task.paused) l.t(" (موقوفة)", " (paused)") else ""
                if (task.snoozeCount > 0) bits += l.t("اتأجلت ${task.snoozeCount} مرة", "Snoozed ${task.snoozeCount}x")
                when (task.placeTag) {
                    PlaceTag.HOME -> bits += l.t("عند الوصول للبيت", "On arriving home")
                    PlaceTag.WORK -> bits += l.t("عند الوصول للشغل", "On arriving at work")
                    PlaceTag.NONE -> {}
                }
                goals.firstOrNull { it.id == task.goalId }?.let { bits += it.title }
                Text(bits.joinToString(" • "), fontSize = 13.sp, color = Color.Gray)
            }
            if (!task.done) TextButton(onClick = onSnooze) { Text(l.t("بكرة", "Tmrw")) }
            TextButton(onClick = onDelete) { Text("🗑") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TaskDialog(existing: TaskItem?, goals: List<GoalItem>, l: L, onDismiss: () -> Unit, onSave: (TaskItem) -> Unit) {
    var title by remember { mutableStateOf(existing?.title ?: "") }
    var dayOffset by remember { mutableIntStateOf(0) }
    var timeText by remember {
        mutableStateOf(existing?.dueAt?.let {
            Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalTime()
                .format(DateTimeFormatter.ofPattern("HH:mm"))
        } ?: "09:00")
    }
    var priority by remember { mutableStateOf(existing?.priority ?: Priority.NORMAL) }
    var repeat by remember { mutableStateOf(existing?.repeat ?: RepeatType.NONE) }
    var everyDays by remember { mutableStateOf((existing?.repeatEveryDays ?: 2).toString()) }
    var daysMask by remember { mutableIntStateOf(existing?.repeatDaysMask ?: 0) }
    var paused by remember { mutableStateOf(existing?.paused ?: false) }
    var prayer by remember { mutableStateOf(existing?.prayerAnchor ?: PrayerAnchor.NONE) }
    var place by remember { mutableStateOf(existing?.placeTag ?: PlaceTag.NONE) }
    var goalId by remember { mutableStateOf(existing?.goalId) }

    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(if (existing == null) l.t("مهمة جديدة", "New task") else l.t("تعديل المهمة", "Edit task")) },
        text = {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item { OutlinedTextField(title, { title = it }, label = { Text(l.t("المهمة", "Task")) }, modifier = Modifier.fillMaxWidth()) }
                if (!existing?.originalText.isNullOrBlank()) item {
                    Text(l.t("النص الأصلي:", "Original text:"), fontWeight = FontWeight.Bold)
                    Text(existing!!.originalText!!, color = Color.Gray, fontSize = 13.sp)
                }
                existing?.audioPath?.let { path -> item { AudioPlayButton(path, l) } }
                item {
                    Text(l.t("اليوم والوقت", "Day and time"), fontWeight = FontWeight.Bold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(0 to l.t("النهاردة", "Today"), 1 to l.t("بكرة", "Tomorrow"), 2 to l.t("بعد بكرة", "In 2 days")).forEach { (off, label) ->
                            FilterChip(dayOffset == off, { dayOffset = off }, label = { Text(label) })
                        }
                    }
                    OutlinedTextField(timeText, { timeText = it }, label = { Text(l.t("الوقت HH:mm", "Time HH:mm")) }, singleLine = true)
                }
                item {
                    Text(l.t("الأولوية", "Priority"), fontWeight = FontWeight.Bold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Priority.entries.forEach { p ->
                            FilterChip(priority == p, { priority = p }, label = {
                                Text(when (p) { Priority.LOW -> l.t("منخفضة", "Low"); Priority.NORMAL -> l.t("عادية", "Normal"); Priority.HIGH -> l.t("عالية", "High") })
                            })
                        }
                    }
                }
                item {
                    Text(l.t("التكرار", "Repeat"), fontWeight = FontWeight.Bold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        RepeatType.entries.forEach { r ->
                            FilterChip(repeat == r, { repeat = r }, label = {
                                Text(when (r) {
                                    RepeatType.NONE -> l.t("مرة واحدة", "Once"); RepeatType.DAILY -> l.t("يومي", "Daily")
                                    RepeatType.WEEKDAYS -> l.t("أيام معينة", "Weekdays"); RepeatType.EVERY_N_DAYS -> l.t("كل عدد أيام", "Every N days")
                                })
                            })
                        }
                    }
                    if (repeat == RepeatType.WEEKDAYS) {
                        val names = if (l.ar) listOf("اتنين", "تلات", "أربع", "خميس", "جمعة", "سبت", "حد")
                            else listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            names.forEachIndexed { i, n ->
                                FilterChip((daysMask shr i) and 1 == 1, { daysMask = daysMask xor (1 shl i) }, label = { Text(n) })
                            }
                        }
                    }
                    if (repeat == RepeatType.EVERY_N_DAYS)
                        OutlinedTextField(everyDays, { everyDays = it.filter { c -> c.isDigit() } },
                            label = { Text(l.t("كل كام يوم؟", "Every how many days?")) }, singleLine = true)
                    if (repeat != RepeatType.NONE)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Switch(paused, { paused = it }); Spacer(Modifier.width(8.dp))
                            Text(l.t("إيقاف مؤقت للتكرار", "Pause repeating"))
                        }
                }
                item {
                    Text(l.t("ربط بوقت صلاة (تقريبي)", "Anchor to prayer (approx.)"), fontWeight = FontWeight.Bold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        PrayerAnchor.entries.forEach { p ->
                            FilterChip(prayer == p, { prayer = p }, label = {
                                Text(when (p) { PrayerAnchor.NONE -> l.t("بدون", "None"); PrayerAnchor.FAJR -> l.t("الفجر", "Fajr"); PrayerAnchor.MAGHRIB -> l.t("المغرب", "Maghrib") })
                            })
                        }
                    }
                    Text(l.t("وقت الصلاة محسوب محليًا للجيزة وتقريبي في حدود دقائق.",
                        "Prayer time computed locally for Giza, approximate within minutes."), fontSize = 12.sp, color = Color.Gray)
                }
                item {
                    Text(l.t("المكان", "Place"), fontWeight = FontWeight.Bold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        PlaceTag.entries.forEach { p ->
                            FilterChip(place == p, { place = p }, label = {
                                Text(when (p) { PlaceTag.NONE -> l.t("بدون", "None"); PlaceTag.HOME -> l.t("البيت", "Home"); PlaceTag.WORK -> l.t("الشغل", "Work") })
                            })
                        }
                    }
                    if (place != PlaceTag.NONE)
                        Text(l.t("ملحوظة صادقة: اختيار المكان محفوظ وبيظهر مع المهمة، لكن التنبيه التلقائي عند الوصول لسه جاي في تحديث — دلوقتي التنبيه بالوقت بس.",
                            "Honest note: place is saved and shown, but automatic arrival alerts come in an update — for now reminders are time-based."),
                            fontSize = 12.sp, color = Color(0xFFB45A1B))
                }
                if (goals.isNotEmpty()) item {
                    Text(l.t("ربط بهدف", "Link to goal"), fontWeight = FontWeight.Bold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(goalId == null, { goalId = null }, label = { Text(l.t("بدون", "None")) })
                        goals.forEach { g -> FilterChip(goalId == g.id, { goalId = g.id }, label = { Text(g.title) }) }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                if (title.isBlank()) return@Button
                val time = runCatching { LocalTime.parse(timeText.trim()) }.getOrDefault(LocalTime.of(9, 0))
                val due = LocalDateTime.of(LocalDate.now().plusDays(dayOffset.toLong()), time)
                    .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                onSave((existing ?: TaskItem(title = title.trim())).copy(
                    title = title.trim(), dueAt = due, priority = priority, goalId = goalId,
                    repeat = repeat, repeatDaysMask = daysMask,
                    repeatEveryDays = everyDays.toIntOrNull()?.coerceAtLeast(1) ?: 1,
                    paused = paused, prayerAnchor = prayer, placeTag = place, done = false))
            }) { Text(l.t("حفظ", "Save")) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(l.t("إلغاء", "Cancel")) } })
}


@Composable
fun AudioPlayButton(path: String, l: L) {
    var player by remember(path) { mutableStateOf<MediaPlayer?>(null) }
    var playing by remember(path) { mutableStateOf(false) }
    val exists = remember(path) { File(path).exists() }
    DisposableEffect(path) { onDispose { runCatching { player?.release() } } }
    if (!exists) {
        Text(l.t("ملف الصوت مش موجود على الجهاز ده.", "Audio file is not on this device."), color = Color.Gray, fontSize = 13.sp)
        return
    }
    OutlinedButton(onClick = {
        if (playing) {
            runCatching { player?.pause() }; playing = false
        } else {
            runCatching {
                val mp = player ?: MediaPlayer().apply {
                    setDataSource(path); prepare()
                    setOnCompletionListener { playing = false }
                }
                player = mp; mp.start(); playing = true
            }
        }
    }) { Text(if (playing) l.t("⏸ وقف الصوت", "⏸ Pause audio") else l.t("▶ اسمع الصوت الأصلي", "▶ Play original audio")) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ConfirmParsedDialog(pending: PendingConfirm, l: L, onDismiss: () -> Unit, onSave: (TaskItem) -> Unit) {
    val ctx = LocalContext.current
    val zone = ZoneId.systemDefault()
    var title by remember(pending) { mutableStateOf(pending.parsed.title) }
    var original by remember(pending) { mutableStateOf(pending.parsed.originalText) }
    var assumption by remember(pending) { mutableStateOf(pending.parsed.assumption) }
    var priority by remember(pending) { mutableStateOf(pending.parsed.priority) }
    var hasTime by remember(pending) { mutableStateOf(pending.parsed.dueAt != null) }
    val initialDt = pending.parsed.dueAt?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDateTime() }
        ?: LocalDateTime.of(LocalDate.now(), LocalTime.of(9, 0))
    var dateText by remember(pending) { mutableStateOf(initialDt.toLocalDate().toString()) }
    var timeText by remember(pending) { mutableStateOf(initialDt.toLocalTime().format(DateTimeFormatter.ofPattern("HH:mm"))) }

    val dictation = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            val spoken = res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (!spoken.isNullOrBlank()) {
                val parsed = parseSpokenTask(spoken)
                title = parsed.title; original = parsed.originalText
                assumption = parsed.assumption; priority = parsed.priority
                parsed.dueAt?.let { due ->
                    val dt = Instant.ofEpochMilli(due).atZone(zone).toLocalDateTime()
                    dateText = dt.toLocalDate().toString()
                    timeText = dt.toLocalTime().format(DateTimeFormatter.ofPattern("HH:mm"))
                    hasTime = true
                }
            }
        }
    }
    fun startDictation() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, if (l.ar) "ar-EG" else "en-US")
            putExtra(RecognizerIntent.EXTRA_PROMPT, l.t("املِ المهمة وميعادها…", "Dictate the task and its time…"))
        }
        try { dictation.launch(intent) } catch (e: Exception) {
            Toast.makeText(ctx, l.t("التعرف على الصوت مش متاح، اكتبها يدوي", "Speech recognition unavailable, type it"), Toast.LENGTH_LONG).show()
        }
    }

    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(l.t("راجع المهمة قبل الحفظ", "Review before saving")) },
        text = {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                pending.audioPath?.let { path -> item { AudioPlayButton(path, l) } }
                assumption?.let { note ->
                    item {
                        Card(colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF4E0)), modifier = Modifier.fillMaxWidth()) {
                            Text(note, Modifier.padding(12.dp), fontSize = 13.sp, color = Color(0xFF7A4A12))
                        }
                    }
                }
                item {
                    OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(),
                        label = { Text(l.t("عنوان المهمة", "Task title")) })
                }
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(hasTime, { hasTime = it }); Spacer(Modifier.width(8.dp))
                        Text(l.t("ليها ميعاد وتنبيه", "Has a time and reminder"))
                    }
                    if (hasTime) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(dateText, { dateText = it }, Modifier.weight(1.2f),
                                label = { Text(l.t("التاريخ yyyy-MM-dd", "Date yyyy-MM-dd")) }, singleLine = true)
                            OutlinedTextField(timeText, { timeText = it }, Modifier.weight(1f),
                                label = { Text(l.t("الوقت HH:mm", "Time HH:mm")) }, singleLine = true)
                        }
                    }
                }
                item {
                    Text(l.t("الأولوية", "Priority"), fontWeight = FontWeight.Bold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Priority.entries.forEach { p ->
                            FilterChip(priority == p, { priority = p }, label = {
                                Text(when (p) { Priority.LOW -> l.t("منخفضة", "Low"); Priority.NORMAL -> l.t("عادية", "Normal"); Priority.HIGH -> l.t("عالية", "High") })
                            })
                        }
                    }
                }
                if (original.isNotBlank()) item {
                    Text(l.t("النص الأصلي زي ما اتقال:", "Original text as spoken:"), fontWeight = FontWeight.Bold)
                    Text(original, color = Color.Gray, fontSize = 13.sp)
                }
                item {
                    OutlinedButton(onClick = { startDictation() }) {
                        Text(l.t("🎙 املِ أو صحح بصوتك", "🎙 Dictate or correct by voice"))
                    }
                }
            }
        },
        confirmButton = {
            Button(enabled = title.isNotBlank(), onClick = {
                val due = if (!hasTime) null else runCatching {
                    LocalDateTime.of(LocalDate.parse(dateText.trim()), LocalTime.parse(timeText.trim()))
                        .atZone(zone).toInstant().toEpochMilli()
                }.getOrNull()
                onSave(TaskItem(title = title.trim(), dueAt = due, priority = priority,
                    originalText = original.ifBlank { null }, audioPath = pending.audioPath))
            }) { Text(l.t("حفظ المهمة", "Save task")) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(l.t("إلغاء", "Cancel")) } })
}

@Composable
fun VoiceTab(l: L, theme: KhatwaTheme, onConfirm: (ParsedTask, String?) -> Unit) {
    val ctx = LocalContext.current
    val voiceLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            val spoken = res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (!spoken.isNullOrBlank()) onConfirm(parseSpokenTask(spoken), null)
        }
    }
    fun startVoice() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, if (l.ar) "ar-EG" else "en-US")
            putExtra(RecognizerIntent.EXTRA_PROMPT, l.t("قول المهمة… مثال: فكرني بكرة بعد الفجر أكلم المدير", "Say the task… e.g. tomorrow at Fajr call manager"))
        }
        try { voiceLauncher.launch(intent) } catch (e: Exception) {
            Toast.makeText(ctx, l.t("التعرف على الصوت مش متاح على الجهاز ده، اكتبها من شاشة النهاردة", "Speech recognition unavailable, type it on Today"), Toast.LENGTH_LONG).show()
        }
    }
    var recorder by remember { mutableStateOf<MediaRecorder?>(null) }
    var recordingPath by remember { mutableStateOf<String?>(null) }
    fun stopRecording() {
        val rec = recorder ?: return
        val path = recordingPath
        runCatching { rec.stop() }
        runCatching { rec.release() }
        recorder = null; recordingPath = null
        if (path != null && File(path).length() > 0) {
            onConfirm(ParsedTask(title = "", dueAt = null,
                assumption = "سجلت صوتك واتحفظ. اسمعه واملِ أو اكتب المهمة وميعادها قبل الحفظ.",
                needsConfirmation = true), path)
        } else Toast.makeText(ctx, l.t("التسجيل طلع فاضي، جرب تاني", "Recording was empty, try again"), Toast.LENGTH_SHORT).show()
    }
    fun startRecording() {
        runCatching {
            val dir = File(ctx.filesDir, "audio").apply { mkdirs() }
            val file = File(dir, "rec_${System.currentTimeMillis()}.m4a")
            val rec = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(ctx) else @Suppress("DEPRECATION") MediaRecorder()
            rec.setAudioSource(MediaRecorder.AudioSource.MIC)
            rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            rec.setOutputFile(file.absolutePath)
            rec.prepare(); rec.start()
            recorder = rec; recordingPath = file.absolutePath
        }.onFailure {
            Toast.makeText(ctx, l.t("مش قادر أبدأ التسجيل على الجهاز ده", "Cannot start recording on this device"), Toast.LENGTH_LONG).show()
        }
    }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startRecording()
        else Toast.makeText(ctx, l.t("لازم إذن الميكروفون للتسجيل", "Microphone permission is needed to record"), Toast.LENGTH_LONG).show()
    }
    DisposableEffect(Unit) { onDispose { runCatching { recorder?.release() } } }

    Column(
        Modifier.fillMaxSize().padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Spacer(Modifier.height(18.dp))
        Box(
            Modifier.size(168.dp).clip(CircleShape)
                .background(Brush.radialGradient(listOf(theme.bright, theme.primary)))
                .clickable { startVoice() },
            contentAlignment = Alignment.Center
        ) { Text("🎙", fontSize = 64.sp) }
        Text(l.t("قولها بصوتك", "Say it out loud"), fontWeight = FontWeight.Bold, fontSize = 26.sp, color = theme.primary)
        Text(
            l.t("«فكرني بكرة بعد الفجر أكلم المدير»\nهفهم المهمة والميعاد، وتراجع قبل الحفظ.",
                "\"Remind me tomorrow at Fajr to call the manager\"\nI understand the task and time, you review before saving."),
            color = Color.Gray, fontSize = 15.sp
        )
        if (recorder == null) {
            OutlinedButton(onClick = {
                if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
                    startRecording() else micPermission.launch(Manifest.permission.RECORD_AUDIO)
            }) { Text(l.t("● سجل فويس واحفظه مع المهمة", "● Record a voice note with the task")) }
        } else {
            Button(onClick = { stopRecording() }, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB3261E))) {
                Text(l.t("■ وقف التسجيل وراجع المهمة", "■ Stop and review the task"))
            }
        }
        Card(colors = CardDefaults.cardColors(containerColor = theme.soft), modifier = Modifier.fillMaxWidth()) {
            Text(
                l.t("أو شارك نص أو فويس نوت من واتساب لخطوة، وهيتحول لمهمة بعد مراجعتك. مفيش حفظ صامت أبدًا.",
                    "Or share text or a voice note from WhatsApp into Khatwa; it becomes a task only after your review. Never saved silently."),
                Modifier.padding(14.dp), fontSize = 13.sp, color = Color.Gray
            )
        }
    }
}

@Composable
fun FocusTab(tasks: List<TaskItem>, prefs: Prefs, l: L, theme: KhatwaTheme) {
    val ctx = LocalContext.current
    var focusTitle by remember { mutableStateOf(prefs.focusTaskTitle) }
    var remaining by remember { mutableLongStateOf(0L) }
    var running by remember { mutableStateOf(prefs.focusEndAt > System.currentTimeMillis()) }
    LaunchedEffect(running) {
        while (running) {
            remaining = (prefs.focusEndAt - System.currentTimeMillis()).coerceAtLeast(0)
            if (remaining == 0L) { running = false; break }
            delay(500)
        }
    }
    val totalMs = prefs.focusMinutes * 60_000L
    val fraction = if (running && totalMs > 0) remaining.toFloat() / totalMs else 1f
    Column(
        Modifier.fillMaxSize().padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Card(colors = CardDefaults.cardColors(containerColor = theme.soft), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(l.t("مهمة التركيز", "Focus task"), color = Color.Gray, fontSize = 13.sp)
                OutlinedTextField(focusTitle, { focusTitle = it }, Modifier.fillMaxWidth(),
                    label = { Text(l.t("المهمة الحالية", "Current task")) }, singleLine = true)
                val next = tasks.firstOrNull { !it.done }
                if (next != null && focusTitle.isBlank()) {
                    TextButton(onClick = { focusTitle = next.title }) {
                        Text(l.t("استخدم مهمة النهاردة: ${next.title}", "Use today's task: ${next.title}"))
                    }
                }
            }
        }
        Box(Modifier.size(270.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val stroke = 20.dp.toPx()
                drawArc(color = theme.soft, startAngle = -90f, sweepAngle = 360f, useCenter = false,
                    topLeft = Offset(stroke / 2, stroke / 2),
                    size = Size(size.width - stroke, size.height - stroke),
                    style = Stroke(width = stroke, cap = StrokeCap.Round))
                drawArc(color = theme.primary, startAngle = -90f, sweepAngle = 360f * fraction, useCenter = false,
                    topLeft = Offset(stroke / 2, stroke / 2),
                    size = Size(size.width - stroke, size.height - stroke),
                    style = Stroke(width = stroke, cap = StrokeCap.Round))
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                val showMs = if (running) remaining else totalMs
                Text(
                    String.format(Locale.US, "%02d:%02d", showMs / 60000, (showMs / 1000) % 60),
                    fontSize = 54.sp, fontWeight = FontWeight.Bold, color = theme.primary
                )
                Text(
                    if (running) l.t("متبقي من ${prefs.focusMinutes} دقيقة", "left of ${prefs.focusMinutes} minutes")
                    else l.t("جلسة واحدة لمهمة واحدة", "One session, one task"),
                    color = Color.Gray, fontSize = 14.sp
                )
            }
        }
        if (running) {
            OutlinedButton(onClick = { prefs.focusEndAt = 0; running = false }) {
                Text(l.t("إيقاف الجلسة", "Stop session"))
            }
        } else {
            Button(onClick = {
                prefs.focusTaskTitle = focusTitle
                prefs.focusEndAt = System.currentTimeMillis() + totalMs
                Notify.scheduleFocusEnd(ctx, prefs.focusEndAt)
                running = true
            }, colors = ButtonDefaults.buttonColors(containerColor = theme.primary)) {
                Text(l.t("ابدأ ${prefs.focusMinutes} دقيقة تركيز", "Start ${prefs.focusMinutes} min focus"), fontSize = 17.sp)
            }
        }
        Text(l.t("من غير إشعارات مزعجة أثناء الجلسة", "No noisy notifications during the session"), color = Color.Gray, fontSize = 13.sp)
    }
}

@Composable
fun WeekTab(vm: KhatwaViewModel, tasks: List<TaskItem>, goals: List<GoalItem>, steps: List<StepItem>, prefs: Prefs, l: L, theme: KhatwaTheme) {
    val review = remember(tasks) { weekReview(tasks) }
    val completions = remember(tasks, steps) { tasks.mapNotNull { it.doneAt } + steps.mapNotNull { it.doneAt } }
    val streak = remember(completions) { streakDays(completions, LocalDate.now()) }
    Column(Modifier.fillMaxSize()) {
        Card(
            colors = CardDefaults.cardColors(containerColor = theme.soft),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(l.t("أسبوعك لحد دلوقتي", "Your week so far"), color = Color.Gray, fontSize = 13.sp)
                Text(
                    l.t("خلصت ${review.done} من ${review.total} مهمة (${review.percent}%)",
                        "Finished ${review.done} of ${review.total} tasks (${review.percent}%)"),
                    fontWeight = FontWeight.Bold, fontSize = 20.sp, color = theme.primary
                )
                LinearProgressIndicator(
                    progress = { review.percent / 100f },
                    Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(999.dp)),
                    color = theme.primary, trackColor = Color.White.copy(alpha = .65f)
                )
                Text(l.t("سلسلة إنجاز $streak يوم، كمل خطوة صغيرة كل يوم",
                    "$streak-day streak, keep one small step a day"), fontSize = 14.sp)
                review.mostSnoozed?.let { t ->
                    Text(
                        l.t("«${t.title}» اتأجلت ${t.snoozeCount} مرة. صغّرها لعشر دقايق أو قسمها خطوتين.",
                            "\"${t.title}\" snoozed ${t.snoozeCount} times. Shrink it to ten minutes or split it."),
                        color = Color(0xFFB45A1B), fontSize = 13.sp
                    )
                }
            }
        }
        GoalsTab(vm, goals, steps, l)
    }
}

@Composable
fun GoalsTab(vm: KhatwaViewModel, goals: List<GoalItem>, steps: List<StepItem>, l: L) {
    var newGoal by remember { mutableStateOf("") }
    val ctx = LocalContext.current
    LazyColumn(Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(newGoal, { newGoal = it }, Modifier.weight(1f),
                    label = { Text(l.t("هدف جديد…", "New goal…")) }, singleLine = true)
                Spacer(Modifier.width(8.dp))
                Button(onClick = { if (newGoal.isNotBlank()) { vm.addGoal(newGoal.trim()); newGoal = "" } }) {
                    Text(l.t("ضيف هدف", "Add goal"))
                }
            }
        }
        if (goals.isEmpty()) item { Text(l.t("لسه مفيش أهداف — ضيف أول هدف فوق.", "No goals yet — add your first above.")) }
        items(goals, key = { it.id }) { goal ->
            val gSteps = steps.filter { it.goalId == goal.id }
            val progress = goalProgress(gSteps)
            val next = gSteps.firstOrNull { !it.done }
            var newStep by remember(goal.id) { mutableStateOf("") }
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(goal.title, fontWeight = FontWeight.Bold, fontSize = 18.sp, modifier = Modifier.weight(1f))
                        Text("$progress%", color = Green, fontWeight = FontWeight.Bold)
                        TextButton(onClick = { vm.deleteGoal(goal) }) { Text("🗑") }
                    }
                    LinearProgressIndicator(progress = { progress / 100f }, Modifier.fillMaxWidth(), color = Green)
                    if (next != null) Text(l.t("الخطوة الجاية: ", "Next step: ") + next.title, color = Green, fontWeight = FontWeight.Bold)
                    else if (gSteps.isNotEmpty()) Text(l.t("الهدف خلص ✓", "Goal complete ✓"), color = Green, fontWeight = FontWeight.Bold)
                    gSteps.forEach { step ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(step.done, { vm.toggleStep(step) })
                            Text(step.title, Modifier.weight(1f), color = if (step.done) Color.Gray else MaterialTheme.colorScheme.onSurface)
                            if (!step.done) TextButton(onClick = {
                                vm.stepToTask(step, goal.title)
                                Toast.makeText(ctx, l.t("بقت مهمة النهاردة", "Added as today's task"), Toast.LENGTH_SHORT).show()
                            }) { Text(l.t("مهمة اليوم", "To today")) }
                            TextButton(onClick = { vm.deleteStep(step) }) { Text("✕") }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(newStep, { newStep = it }, Modifier.weight(1f),
                            label = { Text(l.t("خطوة أسبوعية…", "Weekly step…")) }, singleLine = true)
                        Spacer(Modifier.width(8.dp))
                        OutlinedButton(onClick = {
                            if (newStep.isNotBlank()) { vm.addStep(goal.id, newStep.trim()); newStep = "" }
                        }) { Text(l.t("ضيف", "Add")) }
                    }
                }
            }
        }
    }
}

@Composable
fun ReviewTab(vm: KhatwaViewModel, tasks: List<TaskItem>, steps: List<StepItem>, prefs: Prefs, l: L) {
    val ctx = LocalContext.current
    val review = remember(tasks) { weekReview(tasks) }
    val completions = remember(tasks, steps) {
        tasks.mapNotNull { it.doneAt } + steps.mapNotNull { it.doneAt }
    }
    val streak = remember(completions) { streakDays(completions, LocalDate.now()) }
    var focusTitle by remember { mutableStateOf(prefs.focusTaskTitle) }
    var remaining by remember { mutableLongStateOf(0L) }
    var running by remember { mutableStateOf(prefs.focusEndAt > System.currentTimeMillis()) }
    LaunchedEffect(running) {
        while (running) {
            remaining = (prefs.focusEndAt - System.currentTimeMillis()).coerceAtLeast(0)
            if (remaining == 0L) { running = false; break }
            delay(1000)
        }
    }
    LazyColumn(Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Card(colors = CardDefaults.cardColors(containerColor = GreenLight), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(l.t("خلصت ${review.done} من ${review.total} مهمة", "Finished ${review.done} of ${review.total} tasks"),
                        fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Green)
                    Text(l.t("${review.percent}% من أسبوعك", "${review.percent}% of your week"), fontSize = 16.sp)
                    Text(l.t("سلسلة التزام: $streak يوم 🔥", "Streak: $streak days 🔥"), fontSize = 15.sp)
                }
            }
        }
        review.mostSnoozed?.let { t ->
            item {
                Card(colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF4E0)), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp)) {
                        Text(l.t("⚠ بيتأجل كتير:", "⚠ Keeps getting snoozed:"), color = Color(0xFFB45A1B), fontWeight = FontWeight.Bold)
                        Text(l.t("«${t.title}» اتأجلت ${t.snoozeCount} مرة", "\"${t.title}\" snoozed ${t.snoozeCount} times"))
                        Text(l.t("اقتراح: صغّرها — خليها 10 دقايق بس، أو قسمها خطوتين.",
                            "Suggestion: shrink it — make it 10 minutes, or split it in two."), color = Color.Gray)
                    }
                }
            }
        }
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(l.t("وضع التركيز", "Focus mode"), fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    OutlinedTextField(focusTitle, { focusTitle = it }, Modifier.fillMaxWidth(),
                        label = { Text(l.t("المهمة الحالية", "Current task")) }, singleLine = true)
                    if (running) {
                        val mm = remaining / 60000; val ss = (remaining / 1000) % 60
                        Text(String.format(Locale.US, "%02d:%02d", mm, ss), fontSize = 42.sp, fontWeight = FontWeight.Bold, color = Green)
                        OutlinedButton(onClick = { prefs.focusEndAt = 0; running = false }) { Text(l.t("وقف", "Stop")) }
                    } else {
                        Button(onClick = {
                            prefs.focusTaskTitle = focusTitle
                            prefs.focusEndAt = System.currentTimeMillis() + prefs.focusMinutes * 60_000L
                            Notify.scheduleFocusEnd(ctx, prefs.focusEndAt)
                            running = true
                        }, colors = ButtonDefaults.buttonColors(containerColor = Green)) {
                            Text(l.t("ابدأ ${prefs.focusMinutes} دقيقة تركيز", "Start ${prefs.focusMinutes} min focus"))
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SettingsTab(vm: KhatwaViewModel, prefs: Prefs, l: L, theme: KhatwaTheme,
                onLang: (String) -> Unit, onDark: (Boolean) -> Unit, onTheme: (String) -> Unit,
                onUpdateFound: (com.ahmed.khatwa.Update.Release) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var lead by remember { mutableStateOf(prefs.leadMinutes.toString()) }
    var lat by remember { mutableStateOf(prefs.lat.toString()) }
    var lon by remember { mutableStateOf(prefs.lon.toString()) }
    var focusMin by remember { mutableStateOf(prefs.focusMinutes.toString()) }
    var pendingImport by remember { mutableStateOf<Backup?>(null) }

    val createDoc = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
        if (uri != null) scope.launch {
            runCatching { ctx.contentResolver.openOutputStream(uri)?.use { it.write(vm.exportText().toByteArray()) } }
            Toast.makeText(ctx, l.t("اتحفظت النسخة الاحتياطية", "Backup saved"), Toast.LENGTH_SHORT).show()
        }
    }
    val openDoc = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) scope.launch {
            val text = runCatching { ctx.contentResolver.openInputStream(uri)?.bufferedReader()?.readText() }.getOrNull()
            val backup = text?.let { runCatching { importJson(it) }.getOrNull() }
            if (backup == null) Toast.makeText(ctx,
                l.t("الملف ده مش نسخة خطوة صالحة، مفيش حاجة اتغيرت", "Not a valid Khatwa backup, nothing changed"), Toast.LENGTH_LONG).show()
            else pendingImport = backup
        }
    }

    var showThemes by remember { mutableStateOf(false) }
    var autoUpdate by remember { mutableStateOf(com.ahmed.khatwa.Update.isAutoUpdateEnabled(ctx)) }
    var updateMsg by remember { mutableStateOf("") }
    LazyColumn(Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            Card(Modifier.fillMaxWidth().clickable { showThemes = true }) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("🎨", fontSize = 22.sp); Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(l.t("السمة", "Theme"), fontWeight = FontWeight.Bold, fontSize = 17.sp)
                        Text(if (l.ar) theme.ar else theme.en, color = Color.Gray, fontSize = 13.sp)
                    }
                    Row {
                        listOf(theme.primary, theme.bright, theme.soft).forEach { c ->
                            Box(Modifier.size(24.dp).clip(CircleShape).background(c).border(1.dp, Color.White, CircleShape))
                            Spacer(Modifier.width((-8).dp))
                        }
                    }
                    Spacer(Modifier.width(14.dp)); Text("›", fontSize = 24.sp, color = Color.Gray)
                }
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(autoUpdate, { autoUpdate = it; com.ahmed.khatwa.Update.setAutoUpdateEnabled(ctx, it) })
                Spacer(Modifier.width(8.dp))
                Column {
                    Text(l.t("التحديث التلقائي", "Auto-update"), fontWeight = FontWeight.Bold)
                    Text(l.t("الإنترنت لفحص وتنزيل التحديث بس، بياناتك على موبايلك",
                        "Internet only to check and download updates; your data stays on your phone"),
                        color = Color.Gray, fontSize = 12.sp)
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(com.ahmed.khatwa.Update.WEBPAGE_URL)))
                }) { Text(l.t("🌐 صفحة التطبيق", "🌐 App page")) }
                OutlinedButton(onClick = {
                    updateMsg = l.t("بفحص التحديث…", "Checking…")
                    scope.launch {
                        when (val r = com.ahmed.khatwa.Update.check(ctx)) {
                            is com.ahmed.khatwa.Update.CheckResult.Available -> { updateMsg = ""; onUpdateFound(r.release) }
                            is com.ahmed.khatwa.Update.CheckResult.UpToDate ->
                                updateMsg = l.t("انت على أحدث نسخة ✓", "You are on the latest version ✓")
                            is com.ahmed.khatwa.Update.CheckResult.Failed ->
                                updateMsg = l.t("الفحص مكملش، جرب تاني", "Check failed, try again")
                        }
                    }
                }) { Text(l.t("🔄 تحقق من تحديث", "🔄 Check update")) }
            }
            if (updateMsg.isNotBlank()) Text(updateMsg, color = Color.Gray, fontSize = 13.sp)
        }
        item {
            Text(l.t("اللغة والمظهر", "Language and theme"), fontWeight = FontWeight.Bold, fontSize = 17.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(l.ar, { onLang("ar") }, label = { Text("العربية") })
                FilterChip(!l.ar, { onLang("en") }, label = { Text("English") })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(prefs.dark, { onDark(it) }); Spacer(Modifier.width(8.dp))
                Text(l.t("وضع ليلي", "Dark mode"))
            }
        }
        item {
            Text(l.t("التنبيهات", "Reminders"), fontWeight = FontWeight.Bold, fontSize = 17.sp)
            OutlinedTextField(lead, { lead = it.filter { c -> c.isDigit() }; prefs.leadMinutes = lead.toIntOrNull() ?: 15 },
                label = { Text(l.t("تنبيه قبل الميعاد بكام دقيقة؟", "Remind how many minutes before?")) }, singleLine = true)
            OutlinedTextField(focusMin, { focusMin = it.filter { c -> c.isDigit() }; prefs.focusMinutes = focusMin.toIntOrNull()?.coerceAtLeast(1) ?: 25 },
                label = { Text(l.t("مدة التركيز بالدقائق", "Focus minutes")) }, singleLine = true)
        }
        item {
            Text(l.t("إحداثيات وقت الصلاة (الجيزة افتراضيًا، تقريبي)", "Prayer coordinates (Giza default, approx.)"),
                fontWeight = FontWeight.Bold, fontSize = 17.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(lat, { lat = it; it.toDoubleOrNull()?.let { v -> prefs.lat = v } },
                    Modifier.weight(1f), label = { Text(l.t("خط العرض", "Latitude")) }, singleLine = true)
                OutlinedTextField(lon, { lon = it; it.toDoubleOrNull()?.let { v -> prefs.lon = v } },
                    Modifier.weight(1f), label = { Text(l.t("خط الطول", "Longitude")) }, singleLine = true)
            }
            val (fajr, maghrib) = remember(lat, lon) {
                prayerTimes(LocalDate.now(), prefs.lat, prefs.lon, ZoneId.systemDefault())
            }
            Text(l.t("النهاردة تقريبًا: الفجر $fajr • المغرب $maghrib",
                "Today approx: Fajr $fajr • Maghrib $maghrib"), color = Color.Gray, fontSize = 13.sp)
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF4E0)), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(l.t("عشان التنبيهات توصلك على ColorOS (OPPO)", "So reminders reach you on ColorOS (OPPO)"),
                        fontWeight = FontWeight.Bold)
                    Text(l.t("1) اسمح بالإشعارات لخطوة.\n2) فعّل «التشغيل التلقائي» Auto-launch لخطوة من إعدادات التطبيقات.\n3) خلي البطارية «بدون قيود» لخطوة.\n4) اسمح بالمنبهات الدقيقة لو النظام طلب.",
                        "1) Allow notifications.\n2) Enable Auto-launch for Khatwa.\n3) Set battery to unrestricted.\n4) Allow exact alarms if asked."), fontSize = 14.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:" + ctx.packageName)))
                        }) { Text(l.t("إعدادات التطبيق", "App settings")) }
                        if (Build.VERSION.SDK_INT >= 31) OutlinedButton(onClick = {
                            runCatching { ctx.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                Uri.parse("package:" + ctx.packageName))) }
                        }) { Text(l.t("المنبهات الدقيقة", "Exact alarms")) }
                    }
                }
            }
        }
        item {
            Text(l.t("النسخ الاحتياطي", "Backup"), fontWeight = FontWeight.Bold, fontSize = 17.sp)
            Text(l.t("كل بياناتك على موبايلك بس، من غير حسابات. صدّر ملف JSON واحد واحتفظ بيه.",
                "All data stays on your phone, no accounts. Export one JSON file and keep it safe."),
                color = Color.Gray, fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { createDoc.launch("khatwa-backup.json") }) { Text(l.t("تصدير وحفظ", "Export")) }
                OutlinedButton(onClick = {
                    scope.launch {
                        val dir = File(ctx.cacheDir, "shared").apply { mkdirs() }
                        val file = File(dir, "khatwa-backup.json")
                        file.writeText(vm.exportText())
                        val uri = FileProvider.getUriForFile(ctx, "com.ahmed.khatwa.files", file)
                        ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                            type = "application/json"; putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }, l.t("شارك النسخة الاحتياطية", "Share backup")))
                    }
                }) { Text(l.t("مشاركة", "Share")) }
                OutlinedButton(onClick = { openDoc.launch(arrayOf("application/json", "*/*")) }) {
                    Text(l.t("استيراد", "Import"))
                }
            }
        }
        item {
            Text(l.t("خطوة v2.0.0 — بياناتك على موبايلك، والإنترنت للتحديث بس. شارك نص أو فويس من واتساب وهيتراجع كمهمة قبل الحفظ.",
                "Khatwa v2.0.0 — your data stays on your phone, internet only for updates. Share text or a voice note and review it as a task before saving."), color = Color.Gray, fontSize = 13.sp)
        }
    }

    if (showThemes) {
        AlertDialog(onDismissRequest = { showThemes = false },
            title = { Text(l.t("اختار السمة", "Choose a theme")) },
            text = {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(KhatwaThemes, key = { it.id }) { t ->
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                                .background(if (t.id == theme.id) t.soft else Color.Transparent)
                                .clickable { onTheme(t.id); showThemes = false }
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row {
                                listOf(t.primary, t.bright, t.soft).forEach { c ->
                                    Box(Modifier.size(26.dp).clip(CircleShape).background(c).border(1.dp, Color.White, CircleShape))
                                    Spacer(Modifier.width((-8).dp))
                                }
                            }
                            Spacer(Modifier.width(18.dp))
                            Column(Modifier.weight(1f)) {
                                Text(if (l.ar) t.ar else t.en, fontWeight = FontWeight.Bold)
                                Text(if (l.ar) t.en else t.ar, color = Color.Gray, fontSize = 12.sp)
                            }
                            if (t.id == theme.id) Text("✓", color = t.primary, fontWeight = FontWeight.Bold, fontSize = 20.sp)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showThemes = false }) { Text(l.t("تمام", "Done")) } })
    }
    pendingImport?.let { backup ->
        AlertDialog(onDismissRequest = { pendingImport = null },
            title = { Text(l.t("استبدال البيانات؟", "Replace data?")) },
            text = { Text(l.t("الملف فيه ${backup.tasks.size} مهمة و${backup.goals.size} هدف. الاستيراد هيستبدل بياناتك الحالية كلها.",
                "File has ${backup.tasks.size} tasks and ${backup.goals.size} goals. Import replaces all current data.")) },
            confirmButton = {
                Button(onClick = {
                    vm.importBackup(backup) {
                        Toast.makeText(ctx, l.t("تمت الاستعادة", "Restored"), Toast.LENGTH_SHORT).show()
                    }
                    pendingImport = null
                }) { Text(l.t("استبدل", "Replace")) }
            },
            dismissButton = { TextButton(onClick = { pendingImport = null }) { Text(l.t("إلغاء", "Cancel")) } })
    }
}
