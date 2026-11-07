package de.fencednote.app

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class GeofenceReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val event = GeofencingEvent.fromIntent(intent) ?: return pending.finish()

        if (event.hasError() || event.geofenceTransition != Geofence.GEOFENCE_TRANSITION_ENTER) {
            pending.finish()
            return
        }

        val ids = event.triggeringGeofences?.map { it.requestId } ?: emptyList()
        val db = NoteDatabase.getDatabase(context)
        val prefs = context.getSharedPreferences("fenced_note_settings", Context.MODE_PRIVATE)
        val cooldownMin = prefs.getInt("cooldown_minutes", 15)

        CoroutineScope(Dispatchers.IO).launch {
            try {
                for (idStr in ids) {
                    val id = idStr.toLongOrNull() ?: continue
                    
                    val lastTriggerKey = "last_trigger_$id"
                    val lastTriggerTime = prefs.getLong(lastTriggerKey, 0L)
                    val now = System.currentTimeMillis()
                    
                    if (now - lastTriggerTime < cooldownMin * 60 * 1000L) continue
                    
                    val note = db.noteDao().getNoteById(id) ?: continue
                    
                    prefs.edit().putLong(lastTriggerKey, now).apply()
                    notify(context, note.title, note.content, id.toInt())
                }
            } catch (e: Exception) {
                Log.e("GeofenceReceiver", "Error processing event", e)
            } finally {
                pending.finish()
            }
        }
    }

    private fun notify(context: Context, title: String, body: String, id: Int) {
        val open = PendingIntent.getActivity(
            context, id,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(context, App.CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_map)
            .setContentTitle("FencedNote: $title")
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        context.getSystemService(NotificationManager::class.java).notify(id, n)
    }
}
