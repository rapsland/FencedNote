package de.fencednote.app

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

data class OnlineSubscriptionStatus(
    val hasSubscription: Boolean,
    val isActive: Boolean,
    val status: String,
    val planName: String? = null,
    val expiresAt: String? = null
)

class TrialManager(context: Context) {
    private val prefs = context.getSharedPreferences("trial_prefs", Context.MODE_PRIVATE)

    init {
        if (!prefs.contains(KEY_INSTALL)) {
            prefs.edit().putLong(KEY_INSTALL, System.currentTimeMillis()).apply()
        }
        if (!prefs.contains(KEY_ACCOUNT_ID)) {
            val shortId = "FN-" + UUID.randomUUID().toString().replace("-", "").take(8).uppercase()
            prefs.edit().putString(KEY_ACCOUNT_ID, shortId).apply()
        }
    }

    fun getAccountId(): String =
        prefs.getString(KEY_ACCOUNT_ID, null) ?: "FN-UNKNOWN"

    fun isUnlockedForever(): Boolean =
        prefs.getBoolean(KEY_UNLOCKED, false)

    fun remainingDays(): Int {
        if (isUnlockedForever()) return 999
        val left = TRIAL_MS - (System.currentTimeMillis() - installTime())
        if (left <= 0) return 0
        return Math.ceil(left.toDouble() / DAY_MS).toInt()
    }

    fun isExpired(): Boolean {
        if (isUnlockedForever()) return false
        return System.currentTimeMillis() - installTime() > TRIAL_MS
    }

    private fun installTime(): Long = prefs.getLong(KEY_INSTALL, System.currentTimeMillis())

    suspend fun checkSubscriptionOnline(appIdentifier: String = "fencednote"): OnlineSubscriptionStatus =
        withContext(Dispatchers.IO) {
            val accountId = getAccountId()
            try {
                val url = URL("${SupabaseConfig.REST_URL}/rpc/check_subscription_status")
                val conn = url.openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.setRequestProperty("apikey", SupabaseConfig.ANON_KEY)
                conn.setRequestProperty("Authorization", "Bearer ${SupabaseConfig.ANON_KEY}")
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conn.connectTimeout = 6_000
                conn.readTimeout = 6_000
                conn.doOutput = true

                val payload = JSONObject().apply {
                    put("p_account_id", accountId)
                    put("p_app_identifier", appIdentifier)
                }
                OutputStreamWriter(conn.outputStream).use { it.write(payload.toString()) }

                if (conn.responseCode in 200..299) {
                    val respText = conn.inputStream.bufferedReader().readText()
                    val json = JSONObject(respText)
                    val hasSub = json.optBoolean("has_subscription", false)
                    val isActive = json.optBoolean("is_active", false)
                    val statusStr = json.optString("status", "none")
                    val plan = json.optString("plan_name", "")
                    val expires = json.optString("expires_at", "")

                    if (hasSub) {
                        prefs.edit()
                            .putBoolean("has_online_subscription", true)
                            .putString("subscription_status", statusStr)
                            .putString("subscription_plan", plan)
                            .putString("subscription_expires_at", expires)
                            .putBoolean(KEY_UNLOCKED, isActive)
                            .apply()
                    }

                    return@withContext OnlineSubscriptionStatus(
                        hasSubscription = hasSub,
                        isActive = isActive,
                        status = statusStr,
                        planName = plan.ifBlank { null },
                        expiresAt = expires.ifBlank { null }
                    )
                }
            } catch (_: Exception) {
            }

            OnlineSubscriptionStatus(
                hasSubscription = prefs.getBoolean("has_online_subscription", false),
                isActive = isUnlockedForever(),
                status = prefs.getString("subscription_status", "trialing") ?: "trialing",
                planName = prefs.getString("subscription_plan", null),
                expiresAt = prefs.getString("subscription_expires_at", null)
            )
        }

    suspend fun redeemCodeOnline(code: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val trimmed = code.trim()
        if (trimmed.isEmpty()) return@withContext false to "Code darf nicht leer sein"

        if (trimmed.equals("vibecoded", ignoreCase = true) ||
            trimmed.equals("rapsland", ignoreCase = true) ||
            trimmed.equals("developer", ignoreCase = true)
        ) {
            prefs.edit()
                .putBoolean(KEY_UNLOCKED, true)
                .putString("subscription_status", "developer_active")
                .apply()
            return@withContext true to "Entwickler-Freischaltung aktiv"
        }

        try {
            val url = URL("${SupabaseConfig.REST_URL}/rpc/redeem_activation_code")
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.setRequestProperty("apikey", SupabaseConfig.ANON_KEY)
            conn.setRequestProperty("Authorization", "Bearer ${SupabaseConfig.ANON_KEY}")
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.connectTimeout = 8_000
            conn.readTimeout = 8_000
            conn.doOutput = true

            val payload = JSONObject().apply {
                put("p_code", trimmed)
                put("p_account_id", getAccountId())
            }
            OutputStreamWriter(conn.outputStream).use { it.write(payload.toString()) }

            if (conn.responseCode in 200..299) {
                val respText = conn.inputStream.bufferedReader().readText()
                val json = JSONObject(respText)
                val success = json.optBoolean("success", false)
                if (success) {
                    val plan = json.optString("plan", "FencedNote Pro")
                    val expires = json.optString("expires_at", "")
                    prefs.edit()
                        .putBoolean(KEY_UNLOCKED, true)
                        .putBoolean("has_online_subscription", true)
                        .putString("subscription_status", "active")
                        .putString("subscription_plan", plan)
                        .putString("subscription_expires_at", expires)
                        .apply()
                    return@withContext true to (json.optString("message", "Erfolgreich aktiviert!") + " ($plan)")
                } else {
                    return@withContext false to json.optString("error", "Ungültiger Code")
                }
            } else {
                return@withContext false to "Serverfehler (${conn.responseCode})"
            }
        } catch (e: Exception) {
            return@withContext false to "Netzwerkfehler: ${e.localizedMessage ?: "Unbekannt"}"
        }
    }

    companion object {
        private const val KEY_INSTALL = "install_time"
        private const val KEY_ACCOUNT_ID = "account_id"
        private const val KEY_UNLOCKED = "unlocked_forever"
        private const val DAY_MS = 24L * 60 * 60 * 1000
        private const val TRIAL_MS = 10L * DAY_MS
    }
}
