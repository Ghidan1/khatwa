package com.ahmed.khatwa.notify

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.location.LocationManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.ahmed.khatwa.KhatwaWidget
import com.ahmed.khatwa.MainActivity
import com.ahmed.khatwa.R
import com.ahmed.khatwa.core.PlaceTag
import com.ahmed.khatwa.core.PrayerAnchor
import com.ahmed.khatwa.core.RepeatType
import com.ahmed.khatwa.core.TaskItem
import com.ahmed.khatwa.core.nextOccurrence
import com.ahmed.khatwa.core.nextPrayerFire
import com.ahmed.khatwa.core.nextPrayerTomorrow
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
        val code = (taskId * 10 + slot).toInt()
        return PendingIntent.getBroadcast(ctx, code, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    /** Effective fire time: active prayer-snooze override > prayer anchor > stored dueAt; paused/done -> none. */
    fun fireTime(ctx: Context, task: TaskItem): Long? {
        if (task.done || task.paused) return null
        val prefs = Prefs(ctx)
        if (task.prayerAnchor != PrayerAnchor.NONE) {
            val snoozeOverride = prefs.prayerSnoozeUntil(task.id)
            if (snoozeOverride > 0L) return snoozeOverride
            return nextPrayerFire(task.prayerAnchor, LocalDateTime.now(), prefs.lat, prefs.lon, ZoneId.systemDefault())
        }
        return task.dueAt
    }

    fun schedule(ctx: Context, task: TaskItem, allowImmediate: Boolean = true, overrideFireAt: Long? = null) {
        ensureChannel(ctx)
        cancel(ctx, task.id)
        if (task.done || task.paused) return
        val fire = overrideFireAt ?: fireTime(ctx, task) ?: return
        val prefs = Prefs(ctx)
        val lead = prefs.leadMinutes.coerceAtLeast(0) * 60_000L
        val at = fire - lead
        val now = System.currentTimeMillis()
        if (at <= now) {
            // Only fire immediately when explicitly allowed (e.g. just saved) and not already notified for this fire time.
            if (allowImmediate && fire >= now - 60_000 && prefs.lastNotifiedFire(task.id) != fire) {
                prefs.setLastNotifiedFire(task.id, fire)
                showNotification(ctx, task)
            }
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

    suspend fun cancelAllTasks(ctx: Context) {
        KhatwaDb.get(ctx).dao().allTasks().forEach { cancel(ctx, it.id) }
    }

    suspend fun rescheduleAll(ctx: Context) {
        KhatwaDb.get(ctx).dao().allTasks().forEach {
            schedule(ctx, it.toItem(), allowImmediate = false)
        }
        val focusEnd = Prefs(ctx).focusEndAt
        if (focusEnd > System.currentTimeMillis()) {
            scheduleFocusEnd(ctx, focusEnd)
        }
        ArrivalGeofence.sync(ctx)
    }

    fun showNotification(ctx: Context, task: TaskItem) {
        val ar = Prefs(ctx).lang == "ar"
        val body = if (ar) "ميعاد المهمة قرب — خطوة بخطوة" else "Task time is near — one step at a time"
        postTaskNotification(ctx, task, body, task.id.toInt())
    }

    fun showArrivalNotification(ctx: Context, task: TaskItem) {
        val ar = Prefs(ctx).lang == "ar"
        val body = when (task.placeTag) {
            PlaceTag.HOME -> if (ar) "وصلت البيت — خطوة بخطوة" else "Arrived home — one step at a time"
            PlaceTag.WORK -> if (ar) "وصلت الشغل — خطوة بخطوة" else "Arrived at work — one step at a time"
            PlaceTag.NONE -> if (ar) "مهمة عند الوصول — خطوة بخطوة" else "Arrival reminder — one step at a time"
        }
        postTaskNotification(ctx, task, body, task.id.toInt())
    }

    private fun postTaskNotification(ctx: Context, task: TaskItem, body: String, notifId: Int) {
        ensureChannel(ctx)
        val ar = Prefs(ctx).lang == "ar"
        val open = PendingIntent.getActivity(ctx, (task.id * 10 + 9).toInt(),
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_khatwa)
            .setContentTitle(task.title)
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(open)
            .addAction(0, if (ar) "تم ✓" else "Done", pending(ctx, ACTION_DONE, task.id, 1))
            .addAction(0, if (ar) "أجّل ساعة" else "Snooze 1h", pending(ctx, ACTION_SNOOZE_1H, task.id, 2))
            .addAction(0, if (ar) "أجّل لبكرة" else "Tomorrow", pending(ctx, ACTION_SNOOZE_TOMORROW, task.id, 3))
            .build()
        try { NotificationManagerCompat.from(ctx).notify(notifId, n) } catch (e: SecurityException) { }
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

    fun cancelFocusEnd(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        am.cancel(pending(ctx, ACTION_FOCUS_DONE, -1, 5))
        NotificationManagerCompat.from(ctx).cancel(-100)
    }

    fun showFocusDone(ctx: Context) {
        ensureChannel(ctx)
        val ar = Prefs(ctx).lang == "ar"
        val title = Prefs(ctx).focusTaskTitle
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_khatwa)
            .setContentTitle(if (ar) "خلص وقت التركيز" else "Focus time finished")
            .setContentText(title.ifBlank { if (ar) "خد نفس، وبعدين خطوة جديدة" else "Take a breath, then a new step" })
            .setPriority(NotificationCompat.PRIORITY_HIGH).setAutoCancel(true).build()
        try { NotificationManagerCompat.from(ctx).notify(-100, n) } catch (e: SecurityException) { }
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action == Notify.ACTION_FOCUS_DONE) {
            val prefs = Prefs(context)
            val endAt = prefs.focusEndAt
            if (endAt > 0L && System.currentTimeMillis() + 5_000 >= endAt) {
                prefs.focusEndAt = 0L
                Notify.showFocusDone(context)
            }
            return
        }
        val id = intent.getLongExtra(Notify.EXTRA_ID, -1)
        if (id < 0) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val dao = KhatwaDb.get(context).dao()
                val entity = dao.task(id) ?: return@launch
                val task = entity.toItem()
                val prefs = Prefs(context)
                when (action) {
                    Notify.ACTION_FIRE -> {
                        if (task.done || task.paused) return@launch
                        val fire = Notify.fireTime(context, task) ?: System.currentTimeMillis()
                        prefs.setLastNotifiedFire(task.id, fire)
                        prefs.setPrayerSnoozeUntil(task.id, 0L)
                        Notify.showNotification(context, task)
                        // For repeating prayer-anchored tasks, schedule tomorrow's prayer immediately so dismissing never drops future alerts.
                        if (task.prayerAnchor != PrayerAnchor.NONE && task.repeat != RepeatType.NONE) {
                            val nextP = nextPrayerTomorrow(task.prayerAnchor, LocalDateTime.now(), prefs.lat, prefs.lon, ZoneId.systemDefault())
                            if (nextP != null) Notify.schedule(context, task, allowImmediate = false, overrideFireAt = nextP)
                        }
                    }
                    Notify.ACTION_DONE -> {
                        val now = System.currentTimeMillis()
                        prefs.setPrayerSnoozeUntil(task.id, 0L)
                        val updated = if (task.prayerAnchor != PrayerAnchor.NONE) {
                            if (task.repeat != RepeatType.NONE) {
                                val nextP = nextPrayerTomorrow(task.prayerAnchor, LocalDateTime.now(), prefs.lat, prefs.lon, ZoneId.systemDefault())
                                task.copy(dueAt = nextP ?: task.dueAt, done = false, doneAt = now)
                            } else {
                                task.copy(done = true, doneAt = now)
                            }
                        } else {
                            val next = nextOccurrence(task, now)
                            if (next != null) task.copy(dueAt = next, done = false, doneAt = now)
                            else task.copy(done = true, doneAt = now)
                        }
                        dao.updateTask(TaskEntity.of(updated))
                        if (!updated.done) {
                            val override = if (updated.prayerAnchor != PrayerAnchor.NONE) updated.dueAt else null
                            Notify.schedule(context, updated, allowImmediate = false, overrideFireAt = override)
                        } else {
                            Notify.cancel(context, updated.id)
                        }
                        NotificationManagerCompat.from(context).cancel(id.toInt())
                        KhatwaWidget.refresh(context)
                        ArrivalGeofence.sync(context)
                    }
                    Notify.ACTION_SNOOZE_1H -> {
                        // Snooze moves fire time only; recurrence rule AND prayerAnchor stay intact.
                        val updated = snoozed(task, 60)
                        if (task.prayerAnchor != PrayerAnchor.NONE && updated.dueAt != null) {
                            prefs.setPrayerSnoozeUntil(task.id, updated.dueAt)
                        }
                        dao.updateTask(TaskEntity.of(updated))
                        Notify.schedule(context, updated, allowImmediate = false)
                        NotificationManagerCompat.from(context).cancel(id.toInt())
                        KhatwaWidget.refresh(context)
                    }
                    Notify.ACTION_SNOOZE_TOMORROW -> {
                        val updated = snoozeToTomorrow(task)
                        if (task.prayerAnchor != PrayerAnchor.NONE && updated.dueAt != null) {
                            prefs.setPrayerSnoozeUntil(task.id, updated.dueAt)
                        }
                        dao.updateTask(TaskEntity.of(updated))
                        Notify.schedule(context, updated, allowImmediate = false)
                        NotificationManagerCompat.from(context).cancel(id.toInt())
                        KhatwaWidget.refresh(context)
                    }
                }
            } finally { pending.finish() }
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val allowed = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_TIME_CHANGED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED,
            LocationManager.MODE_CHANGED_ACTION
        )
        if (intent.action !in allowed) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                Notify.rescheduleAll(context)
                KhatwaWidget.refresh(context)
            } finally { pending.finish() }
        }
    }
}
