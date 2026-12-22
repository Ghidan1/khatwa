package com.ahmed.khatwa.notify

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.ahmed.khatwa.core.PlaceTag
import com.ahmed.khatwa.data.KhatwaDb
import com.ahmed.khatwa.data.Prefs
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingEvent
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * ColorOS-safe on-device arrival alerts using Play Services GeofencingClient:
 * - At most 2 geofences ("HOME", "WORK"), 175m radius, ENTER-only, initialTrigger = 0.
 * - Explicit BroadcastReceiver intent with FLAG_MUTABLE (required on Android 12-14).
 * - Per-task 4-hour cooldown so GPS drift never spams.
 */
object ArrivalGeofence {
    const val ID_HOME = "HOME"
    const val ID_WORK = "WORK"
    const val RADIUS_METERS = 175f
    const val COOLDOWN_MS = 4L * 60 * 60 * 1000
    private const val REQUEST_CODE = 7741

    fun hasForegroundLocation(ctx: Context): Boolean =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun hasBackgroundLocation(ctx: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 29) {
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED
        } else true

    fun hasNotifications(ctx: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 33) {
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else true

    fun isBatteryUnrestricted(ctx: Context): Boolean {
        val pm = ctx.getSystemService(PowerManager::class.java)
        return pm?.isIgnoringBatteryOptimizations(ctx.packageName) == true
    }

    private fun pendingIntent(ctx: Context): PendingIntent {
        val intent = Intent(ctx, GeofenceReceiver::class.java)
        val flags = if (Build.VERSION.SDK_INT >= 31) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        return PendingIntent.getBroadcast(ctx, REQUEST_CODE, intent, flags)
    }

    @SuppressLint("MissingPermission")
    suspend fun sync(ctx: Context) {
        val appCtx = ctx.applicationContext
        val client = runCatching { LocationServices.getGeofencingClient(appCtx) }.getOrNull() ?: return
        val pi = pendingIntent(appCtx)
        if (!hasForegroundLocation(appCtx) || !hasBackgroundLocation(appCtx)) {
            runCatching { client.removeGeofences(pi) }
            return
        }
        val prefs = Prefs(appCtx)
        val tasks = runCatching { KhatwaDb.get(appCtx).dao().allTasks().map { it.toItem() } }.getOrDefault(emptyList())
        val active = tasks.filter { !it.done && !it.paused }
        val needHome = active.any { it.placeTag == PlaceTag.HOME } && prefs.hasHome()
        val needWork = active.any { it.placeTag == PlaceTag.WORK } && prefs.hasWork()

        val geofences = mutableListOf<Geofence>()
        if (needHome) {
            geofences += Geofence.Builder()
                .setRequestId(ID_HOME)
                .setCircularRegion(prefs.homeLat!!, prefs.homeLon!!, RADIUS_METERS)
                .setExpirationDuration(Geofence.NEVER_EXPIRE)
                .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_ENTER)
                .build()
        }
        if (needWork) {
            geofences += Geofence.Builder()
                .setRequestId(ID_WORK)
                .setCircularRegion(prefs.workLat!!, prefs.workLon!!, RADIUS_METERS)
                .setExpirationDuration(Geofence.NEVER_EXPIRE)
                .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_ENTER)
                .build()
        }

        runCatching {
            client.removeGeofences(pi).addOnCompleteListener {
                if (geofences.isNotEmpty()) {
                    val req = GeofencingRequest.Builder()
                        .setInitialTrigger(0)
                        .addGeofences(geofences)
                        .build()
                    runCatching { client.addGeofences(req, pi) }
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun captureCurrentLocation(ctx: Context, onResult: (Double?, Double?) -> Unit) {
        if (!hasForegroundLocation(ctx)) {
            onResult(null, null)
            return
        }
        val client = LocationServices.getFusedLocationProviderClient(ctx)
        val cts = CancellationTokenSource()
        runCatching {
            client.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, cts.token)
                .addOnSuccessListener { loc ->
                    if (loc != null) {
                        onResult(loc.latitude, loc.longitude)
                    } else {
                        client.lastLocation
                            .addOnSuccessListener { last ->
                                if (last != null) onResult(last.latitude, last.longitude)
                                else onResult(null, null)
                            }
                            .addOnFailureListener { onResult(null, null) }
                    }
                }
                .addOnFailureListener {
                    client.lastLocation
                        .addOnSuccessListener { last ->
                            if (last != null) onResult(last.latitude, last.longitude)
                            else onResult(null, null)
                        }
                        .addOnFailureListener { onResult(null, null) }
                }
        }.onFailure { onResult(null, null) }
    }
}

class GeofenceReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val event = GeofencingEvent.fromIntent(intent) ?: return
        if (event.hasError()) return
        if (event.geofenceTransition != Geofence.GEOFENCE_TRANSITION_ENTER) return
        val places = event.triggeringGeofences.orEmpty().mapNotNull {
            when (it.requestId) {
                ArrivalGeofence.ID_HOME -> PlaceTag.HOME
                ArrivalGeofence.ID_WORK -> PlaceTag.WORK
                else -> null
            }
        }.toSet()
        if (places.isEmpty()) return

        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val prefs = Prefs(context)
                val now = System.currentTimeMillis()
                val tasks = KhatwaDb.get(context).dao().allTasks().map { it.toItem() }
                tasks.filter { !it.done && !it.paused && it.placeTag in places }.forEach { task ->
                    if (now - prefs.lastPlaceNotifiedAt(task.id) >= ArrivalGeofence.COOLDOWN_MS) {
                        prefs.setLastPlaceNotifiedAt(task.id, now)
                        Notify.showArrivalNotification(context, task)
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }
}
