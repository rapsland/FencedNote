package de.fencednote.app

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices

class FenceRegistrar(private val context: Context) {
    private val client = LocationServices.getGeofencingClient(context)

    fun canRegister(): Boolean {
        val fine = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (!fine) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val bg = context.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
            if (!bg) return false
        }
        return true
    }

    fun addGeofence(note: Note, onDone: (Boolean, String) -> Unit) {
        if (!canRegister()) {
            onDone(false, "Berechtigungen fehlen")
            return
        }
        val fence = Geofence.Builder()
            .setRequestId(note.id.toString())
            .setCircularRegion(note.lat, note.lon, note.radius.toFloat().coerceIn(50f, 2000f))
            .setExpirationDuration(Geofence.NEVER_EXPIRE)
            .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_ENTER)
            .setNotificationResponsiveness(0)
            .build()

        val request = GeofencingRequest.Builder()
            .setInitialTrigger(GeofencingRequest.INITIAL_TRIGGER_ENTER)
            .addGeofence(fence)
            .build()

        try {
            client.addGeofences(request, pendingIntent())
                .addOnSuccessListener { onDone(true, "OK") }
                .addOnFailureListener { e -> onDone(false, e.message ?: "Error") }
        } catch (se: SecurityException) {
            onDone(false, se.message ?: "SecurityException")
        }
    }

    fun removeGeofence(id: Long, onDone: (Boolean) -> Unit) {
        client.removeGeofences(listOf(id.toString()))
            .addOnSuccessListener { onDone(true) }
            .addOnFailureListener { onDone(false) }
    }

    private fun pendingIntent(): PendingIntent {
        val intent = Intent(context, GeofenceReceiver::class.java)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        return PendingIntent.getBroadcast(context, 42, intent, flags)
    }
}
