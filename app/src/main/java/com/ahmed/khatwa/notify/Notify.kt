package com.ahmed.khatwa.notify

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.ahmed.khatwa.MainActivity
import com.ahmed.khatwa.R
import com.ahmed.khatwa.core.PrayerAnchor
import com.ahmed.khatwa.core.TaskItem
import com.ahmed.khatwa.core.nextOccurrence
import com.ahmed.khatwa.core.nextPrayerFire
import com.ahmed.khatwa.core.snoozeToTomorrow
import com.ahmed.khatwa.core.snoozed
import com.ahmed.khatwa.data.KhatwaDb
import com.ahmed.khatwa.data.Prefs
import com.ahmed.khatwa.data.TaskEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.LocalDateTime
import java.time.ZoneId

object Notify {
    const val CHANNEL = "khatwa_tasks"
    const val ACTION_FIRE = "com.ahmed.khatwa.FIRE"
    const val ACTION_DONE = "com.ahmed.khatwa.DONE"
    const val ACTION_SNOOZE_1H = "com.ahmed.khatwa.SNOOZE1H"
    const val ACTION_SNOOZE_TOMORROW = "com.ahmed.khatwa.SNOOZE_TOMORROW"
    const val ACTION_FOCUS_DONE = "com.ahmed.khatwa.FOCUS_DONE"
    const val EXTRA_ID = "task_id"

    fun ensureChannel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "خطوة — المهام", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Task reminders"
                })
        }
    }

    private fun pending(ctx: Context, action: String, taskId: Long, slot: Int): PendingIntent {
        val intent = Intent(ctx, AlarmReceiver::class.java).setAction(action).putExtra(EXTRA_ID, taskId)
        // Unique request code per task+action (Nemotron advice) to avoid PendingIntent collisions.
        val code = (taskId * 10 + slot).toInt()
        return PendingIntent.getBroadcast(ctx, code, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    /** Effective fire time: prayer anchor wins over stored dueAt; paused/done -> none. */
    fun fireTime(ctx: Context, task: TaskItem): Long? {
        if (task.done || task.paused) return null
        if (task.prayerAnchor != PrayerAnchor.NONE) {
            val prefs = Prefs(ctx)
            return nextPrayerFire(task.prayerAnchor, LocalDateTime.now(), prefs.lat, prefs.lon, ZoneId.systemDefault())
        }
        return task.dueAt
    }

    fun schedule(ctx: Context, task: TaskItem) {
        ensureChannel(ctx)
        cancel(ctx, task.id)
        val fire = fireTime(ctx, task) ?: return
        val lead = Prefs(ctx).leadMinutes.coerceAtLeast(0) * 60_000L
        val at = fire - lead
        if (at <= System.currentTimeMillis()) {
            // Already due (or lead window passed): fire now if the task itself is still ahead/just due.
            if (fire >= System.currentTimeMillis() - 60_000) showNotification(ctx, task)
            return
        }
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pi = pending(ctx, ACTION_FIRE, task.id, 0)
        try {
            if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            }
        } catch (e: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }

    fun cancel(ctx: Context, taskId: Long) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        am.cancel(pending(ctx, ACTION_FIRE, taskId, 0))
    }

    suspend fun rescheduleAll(ctx: Context) {
        KhatwaDb.get(ctx).dao().allTasks().forEach { schedule(ctx, it.toItem()) }
    }

    fun showNotification(ctx: Context, task: TaskItem) {
        ensureChannel(ctx)
        val ar = Prefs(ctx).lang == "ar"
        val open = PendingIntent.getActivity(ctx, (task.id * 10 + 9).toInt(),
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(task.title)
            .setContentText(if (ar) "ميعاد المهمة قرب — خطوة بخطوة" else "Task time is near — one step at a time")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(open)
            .addAction(0, if (ar) "تم ✓" else "Done", pending(ctx, ACTION_DONE, task.id, 1))
            .addAction(0, if (ar) "أجّل ساعة" else "Snooze 1h", pending(ctx, ACTION_SNOOZE_1H, task.id, 2))
            .addAction(0, if (ar) "أجّل لبكرة" else "Tomorrow", pending(ctx, ACTION_SNOOZE_TOMORROW, task.id, 3))
            .build()
        try { NotificationManagerCompat.from(ctx).notify(task.id.toInt(), n) } catch (e: SecurityException) { }
    }

    fun scheduleFocusEnd(ctx: Context, endAt: Long) {
        ensureChannel(ctx)
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pi = pending(ctx, ACTION_FOCUS_DONE, -1, 5)
        try {
            if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms())
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, endAt, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, endAt, pi)
        } catch (e: SecurityException) { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, endAt, pi) }
    }

    fun showFocusDone(ctx: Context) {
        ensureChannel(ctx)
        val ar = Prefs(ctx).lang == "ar"
        val title = Prefs(ctx).focusTaskTitle
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(if (ar) "خلص وقت التركيز" else "Focus time finished")
            .setContentText(title.ifBlank { if (ar) "خد نفس، وبعدين خطوة جديدة" else "Take a breath, then a new step" })
            .setPriority(NotificationCompat.PRIORITY_HIGH).setAutoCancel(true).build()
        try { NotificationManagerCompat.from(ctx).notify(-100, n) } catch (e: SecurityException) { }
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action == Notify.ACTION_FOCUS_DONE) { Notify.showFocusDone(context); return }
        val id = intent.getLongExtra(Notify.EXTRA_ID, -1)
        if (id < 0) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val dao = KhatwaDb.get(context).dao()
                val entity = dao.task(id) ?: return@launch
                val task = entity.toItem()
                when (action) {
                    Notify.ACTION_FIRE -> Notify.showNotification(context, task)
                    Notify.ACTION_DONE -> {
                        val now = System.currentTimeMillis()
                        val next = nextOccurrence(task, now)
                        val updated = if (next != null && task.prayerAnchor == PrayerAnchor.NONE)
                            task.copy(dueAt = next, done = false, doneAt = now)
                        else task.copy(done = true, doneAt = now)
                        dao.updateTask(TaskEntity.of(updated))
                        if (!updated.done) Notify.schedule(context, updated)
                        NotificationManagerCompat.from(context).cancel(id.toInt())
                    }
                    Notify.ACTION_SNOOZE_1H -> {
                        // Snooze moves fire time only; recurrence rule untouched.
                        val updated = snoozed(task.copy(prayerAnchor = PrayerAnchor.NONE), 60)
                        dao.updateTask(TaskEntity.of(updated)); Notify.schedule(context, updated)
                        NotificationManagerCompat.from(context).cancel(id.toInt())
                    }
                    Notify.ACTION_SNOOZE_TOMORROW -> {
                        val updated = snoozeToTomorrow(task.copy(prayerAnchor = PrayerAnchor.NONE))
                        dao.updateTask(TaskEntity.of(updated)); Notify.schedule(context, updated)
                        NotificationManagerCompat.from(context).cancel(id.toInt())
                    }
                }
            } finally { pending.finish() }
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try { Notify.rescheduleAll(context) } finally { pending.finish() }
        }
    }
}
