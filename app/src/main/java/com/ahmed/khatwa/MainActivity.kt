package com.ahmed.khatwa

import android.Manifest
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.RemoteViews
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.ahmed.khatwa.data.KhatwaDb
import com.ahmed.khatwa.notify.Notify
import com.ahmed.khatwa.ui.KhatwaApp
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
        setContent { KhatwaApp() }
    }
}

class KhatwaWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val zone = ZoneId.systemDefault()
                val start = LocalDate.now().atStartOfDay(zone).toInstant().toEpochMilli()
                val end = start + 24L * 3600 * 1000
                val tasks = KhatwaDb.get(context).dao().allTasks().map { it.toItem() }
                    .filter { !it.done && (it.dueAt == null || it.dueAt in start until end || (it.dueAt ?: Long.MAX_VALUE) < start) }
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
