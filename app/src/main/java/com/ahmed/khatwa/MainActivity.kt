package com.ahmed.khatwa

import android.Manifest
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.RemoteViews
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.ahmed.khatwa.core.PrayerAnchor
import com.ahmed.khatwa.data.KhatwaDb
import com.ahmed.khatwa.notify.Notify
import com.ahmed.khatwa.ui.KhatwaApp
import com.ahmed.khatwa.ui.ShareInbox
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Notify.ensureChannel(this)
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7)
        }
        CoroutineScope(Dispatchers.IO).launch { Notify.rescheduleAll(applicationContext) }
        handleShareIntent(intent)
        setContent { KhatwaApp() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
    }

    /** ACTION_SEND text/audio from WhatsApp etc. Text goes to parse+confirm;
     *  audio is copied into app-private storage for playback + manual dictation.
     *  There is no reliable offline file transcription on Android, so we never claim one. */
    private fun handleShareIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val type = intent.type ?: return
        when {
            type.startsWith("text/") -> {
                val text = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
                if (text.isNotEmpty()) ShareInbox.pendingText.value = text
            }
            type.startsWith("audio/") -> {
                val uri = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                if (uri == null) {
                    ShareInbox.pendingError.value = true
                    intent.action = Intent.ACTION_MAIN
                    return
                }
                CoroutineScope(Dispatchers.IO).launch {
                    val result = runCatching {
                        val ext = when {
                            type.contains("ogg") -> "ogg"; type.contains("mpeg") || type.contains("mp3") -> "mp3"
                            type.contains("mp4") || type.contains("m4a") -> "m4a"; type.contains("wav") -> "wav"
                            type.contains("aac") -> "aac"; else -> "audio"
                        }
                        val dir = File(filesDir, "audio").apply { mkdirs() }
                        val dest = File(dir, "shared_${System.currentTimeMillis()}.$ext")
                        val copied = contentResolver.openInputStream(uri)?.use { input ->
                            dest.outputStream().use { input.copyTo(it) }
                        } ?: error("cannot read shared audio")
                        if (copied <= 0L) {
                            runCatching { dest.delete() }
                            error("empty shared audio")
                        }
                        dest.absolutePath
                    }
                    result.onSuccess { newPath ->
                        ShareInbox.pendingAudioPath.value?.let { old ->
                            if (old != newPath) runCatching { File(old).delete() }
                        }
                        ShareInbox.pendingAudioPath.value = newPath
                    }.onFailure {
                        ShareInbox.pendingError.value = true
                    }
                }
            }
        }
        // consume so a config change / relaunch does not re-open the same share
        intent.action = Intent.ACTION_MAIN
    }
}

class KhatwaWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val zone = ZoneId.systemDefault()
                val endToday = LocalDate.now().plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                val tasks = KhatwaDb.get(context).dao().allTasks().map { it.toItem() }
                    .filter { !it.done && (it.dueAt == null || it.dueAt < endToday || it.prayerAnchor != PrayerAnchor.NONE) }
                    .sortedBy { it.dueAt ?: Long.MAX_VALUE }
                val body = if (tasks.isEmpty()) "لا مهام متبقية النهاردة ✓"
                    else "${tasks.size} مهمة متبقية:\n" + tasks.take(4).joinToString("\n") { "• ${it.title}" }
                ids.forEach { id ->
                    val views = RemoteViews(context.packageName, R.layout.widget_layout)
                    views.setTextViewText(R.id.widget_body, body)
                    val open = android.app.PendingIntent.getActivity(context, id,
                        Intent(context, MainActivity::class.java),
                        android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE)
                    views.setOnClickPendingIntent(R.id.widget_root, open)
                    manager.updateAppWidget(id, views)
                }
            } finally { pending.finish() }
        }
    }
    companion object {
        fun refresh(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx)
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, KhatwaWidget::class.java))
            if (ids.isNotEmpty()) ctx.sendBroadcast(
                Intent(ctx, KhatwaWidget::class.java).setAction(AppWidgetManager.ACTION_APPWIDGET_UPDATE)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids))
        }
    }
}
