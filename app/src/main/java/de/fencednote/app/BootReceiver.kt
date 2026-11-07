package de.fencednote.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action.orEmpty()
        if (action != Intent.ACTION_BOOT_COMPLETED && action != "android.intent.action.QUICKBOOT_POWERON") return
        val pending = goAsync()

        val db = NoteDatabase.getDatabase(context)
        val registrar = FenceRegistrar(context)

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val activeNotes = db.noteDao().getActiveNotes()
                for (note in activeNotes) {
                    registrar.addGeofence(note) { _, _ -> }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            } finally {
                pending.finish()
            }
        }
    }
}
