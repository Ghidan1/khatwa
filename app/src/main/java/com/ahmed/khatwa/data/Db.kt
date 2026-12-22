package com.ahmed.khatwa.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.room.Update
import com.ahmed.khatwa.core.GoalItem
import com.ahmed.khatwa.core.PlaceTag
import com.ahmed.khatwa.core.PrayerAnchor
import com.ahmed.khatwa.core.Priority
import com.ahmed.khatwa.core.RepeatType
import com.ahmed.khatwa.core.StepItem
import com.ahmed.khatwa.core.TaskItem
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "tasks")
data class TaskEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String, val dueAt: Long?, val priority: String, val goalId: Long?,
    val repeat: String, val repeatDaysMask: Int, val repeatEveryDays: Int,
    val paused: Boolean, val snoozeCount: Int, val done: Boolean, val doneAt: Long?,
    val prayerAnchor: String, val placeTag: String, val createdAt: Long,
    val originalText: String? = null, val audioPath: String? = null
) {
    fun toItem() = TaskItem(id, title, dueAt,
        runCatching { Priority.valueOf(priority) }.getOrDefault(Priority.NORMAL), goalId,
        runCatching { RepeatType.valueOf(repeat) }.getOrDefault(RepeatType.NONE),
        repeatDaysMask, repeatEveryDays, paused, snoozeCount, done, doneAt,
        runCatching { PrayerAnchor.valueOf(prayerAnchor) }.getOrDefault(PrayerAnchor.NONE),
        runCatching { PlaceTag.valueOf(placeTag) }.getOrDefault(PlaceTag.NONE), createdAt,
        originalText, audioPath)
    companion object {
        fun of(t: TaskItem) = TaskEntity(t.id, t.title, t.dueAt, t.priority.name, t.goalId,
            t.repeat.name, t.repeatDaysMask, t.repeatEveryDays, t.paused, t.snoozeCount,
            t.done, t.doneAt, t.prayerAnchor.name, t.placeTag.name, t.createdAt,
            t.originalText, t.audioPath)
    }
}

@Entity(tableName = "goals")
data class GoalEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val title: String, val createdAt: Long) {
    fun toItem() = GoalItem(id, title, createdAt)
}

@Entity(tableName = "steps")
data class StepEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0, val goalId: Long, val title: String,
    val done: Boolean, val doneAt: Long?, val sortOrder: Int
) {
    fun toItem() = StepItem(id, goalId, title, done, doneAt, sortOrder)
}

@Dao
interface KhatwaDao {
    @Query("SELECT * FROM tasks ORDER BY done ASC, dueAt IS NULL, dueAt ASC, id DESC")
    fun tasksFlow(): Flow<List<TaskEntity>>
    @Query("SELECT * FROM goals ORDER BY id ASC") fun goalsFlow(): Flow<List<GoalEntity>>
    @Query("SELECT * FROM steps ORDER BY goalId ASC, sortOrder ASC, id ASC") fun stepsFlow(): Flow<List<StepEntity>>

    @Query("SELECT * FROM tasks") suspend fun allTasks(): List<TaskEntity>
    @Query("SELECT * FROM goals") suspend fun allGoals(): List<GoalEntity>
    @Query("SELECT * FROM steps") suspend fun allSteps(): List<StepEntity>
    @Query("SELECT * FROM tasks WHERE id = :id") suspend fun task(id: Long): TaskEntity?
    @Query("SELECT COUNT(*) FROM tasks") suspend fun taskCount(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertTask(t: TaskEntity): Long
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertGoal(g: GoalEntity): Long
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertStep(s: StepEntity): Long
    @Update suspend fun updateTask(t: TaskEntity)
    @Query("DELETE FROM tasks WHERE id = :id") suspend fun deleteTask(id: Long)
    @Query("DELETE FROM goals WHERE id = :id") suspend fun deleteGoal(id: Long)
    @Query("UPDATE tasks SET goalId = NULL WHERE goalId = :goalId") suspend fun unlinkTasksFromGoal(goalId: Long)
    @Query("DELETE FROM steps WHERE goalId = :goalId") suspend fun deleteStepsOfGoal(goalId: Long)
    @Query("DELETE FROM steps WHERE id = :id") suspend fun deleteStep(id: Long)
    @Query("DELETE FROM tasks") suspend fun clearTasks()
    @Query("DELETE FROM goals") suspend fun clearGoals()
    @Query("DELETE FROM steps") suspend fun clearSteps()
}

@Database(entities = [TaskEntity::class, GoalEntity::class, StepEntity::class], version = 2, exportSchema = false)
abstract class KhatwaDb : RoomDatabase() {
    abstract fun dao(): KhatwaDao
    companion object {
        @Volatile private var instance: KhatwaDb? = null
        // v1 -> v2: original spoken text + optional audio file path. Additive only, data preserved.
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE tasks ADD COLUMN originalText TEXT")
                db.execSQL("ALTER TABLE tasks ADD COLUMN audioPath TEXT")
            }
        }
        fun get(ctx: Context): KhatwaDb = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(ctx.applicationContext, KhatwaDb::class.java, "khatwa.db")
                .addMigrations(MIGRATION_1_2).build().also { instance = it }
        }
    }
}

/** Small settings in SharedPreferences (language, theme, reminder lead, coordinates, focus minutes, places). */
class Prefs(ctx: Context) {
    private val p = ctx.getSharedPreferences("khatwa_prefs", Context.MODE_PRIVATE)
    var lang: String get() = p.getString("lang", "ar") ?: "ar"; set(v) = p.edit().putString("lang", v).apply()
    var dark: Boolean get() = p.getBoolean("dark", false); set(v) = p.edit().putBoolean("dark", v).apply()
    var leadMinutes: Int get() = p.getInt("lead", 15); set(v) = p.edit().putInt("lead", v).apply()
    var lat: Double get() = p.getFloat("lat", 30.0131f).toDouble(); set(v) = p.edit().putFloat("lat", v.toFloat()).apply()
    var lon: Double get() = p.getFloat("lon", 31.2089f).toDouble(); set(v) = p.edit().putFloat("lon", v.toFloat()).apply()
    var focusMinutes: Int get() = p.getInt("focus", 25); set(v) = p.edit().putInt("focus", v).apply()
    var seeded: Boolean get() = p.getBoolean("seeded", false); set(v) = p.edit().putBoolean("seeded", v).apply()
    var focusEndAt: Long get() = p.getLong("focusEnd", 0); set(v) = p.edit().putLong("focusEnd", v).apply()
    var focusTaskTitle: String get() = p.getString("focusTitle", "") ?: ""; set(v) = p.edit().putString("focusTitle", v).apply()
    var themeId: String get() = p.getString("khatwa_theme", "khatwa") ?: "khatwa"; set(v) = p.edit().putString("khatwa_theme", v).apply()

    // Home / Work saved coordinates for arrival geofences (on-device only)
    var homeLat: Double?
        get() = if (p.contains("home_lat")) p.getFloat("home_lat", 0f).toDouble() else null
        set(v) = p.edit().apply { if (v == null) remove("home_lat") else putFloat("home_lat", v.toFloat()) }.apply()
    var homeLon: Double?
        get() = if (p.contains("home_lon")) p.getFloat("home_lon", 0f).toDouble() else null
        set(v) = p.edit().apply { if (v == null) remove("home_lon") else putFloat("home_lon", v.toFloat()) }.apply()
    var workLat: Double?
        get() = if (p.contains("work_lat")) p.getFloat("work_lat", 0f).toDouble() else null
        set(v) = p.edit().apply { if (v == null) remove("work_lat") else putFloat("work_lat", v.toFloat()) }.apply()
    var workLon: Double?
        get() = if (p.contains("work_lon")) p.getFloat("work_lon", 0f).toDouble() else null
        set(v) = p.edit().apply { if (v == null) remove("work_lon") else putFloat("work_lon", v.toFloat()) }.apply()

    fun hasHome(): Boolean = homeLat != null && homeLon != null
    fun hasWork(): Boolean = workLat != null && workLon != null

    // Per-task deduplication / cooldown / prayer-snooze override
    fun lastNotifiedFire(taskId: Long): Long = p.getLong("notified_fire_$taskId", 0L)
    fun setLastNotifiedFire(taskId: Long, fireAt: Long) = p.edit().putLong("notified_fire_$taskId", fireAt).apply()

    fun prayerSnoozeUntil(taskId: Long): Long = p.getLong("prayer_snooze_$taskId", 0L)
    fun setPrayerSnoozeUntil(taskId: Long, millis: Long) =
        p.edit().apply { if (millis <= 0L) remove("prayer_snooze_$taskId") else putLong("prayer_snooze_$taskId", millis) }.apply()

    fun lastPlaceNotifiedAt(taskId: Long): Long = p.getLong("place_notified_$taskId", 0L)
    fun setLastPlaceNotifiedAt(taskId: Long, millis: Long) = p.edit().putLong("place_notified_$taskId", millis).apply()
}
