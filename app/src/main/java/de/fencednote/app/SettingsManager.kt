package de.fencednote.app

import android.content.Context
import android.content.SharedPreferences

class SettingsManager(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("fenced_note_settings", Context.MODE_PRIVATE)

    var defaultRadius: Int
        get() = prefs.getInt("default_radius", 150)
        set(value) = prefs.edit().putInt("default_radius", value).apply()

    var cooldownMinutes: Int
        get() = prefs.getInt("cooldown_minutes", 15)
        set(value) = prefs.edit().putInt("cooldown_minutes", value).apply()
}
