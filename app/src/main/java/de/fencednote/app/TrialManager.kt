package de.fencednote.app

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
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

    fun getSubscriptionStatus(): String =
        prefs.getString(KEY_STATUS, "trialing") ?: "trialing"

    fun getSubscriptionPlan(): String? =
        prefs.getString(KEY_PLAN, null)?.takeIf { it.isNotBlank() }

    fun getRawExpiresAt(): String? =
        prefs.getString(KEY_EXPIRES_AT, null)?.takeIf { it.isNotBlank() }

    fun parseIsoTimestampMillis(isoDate: String?): Long? {
        if (isoDate.isNullOrBlank()) return null
        return try {
            val cleaned = isoDate.trim().replace("Z", "+00:00")
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                java.time.OffsetDateTime.parse(cleaned).toInstant().toEpochMilli()
            } else {
                SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
                    .parse(cleaned.substring(0, minOf(19, cleaned.length)))?.time
            }
        } catch (_: Exception) {
            null
        }
    }

    fun getFormattedExpirationDate(): String? {
        val parsed = parseIsoTimestampMillis(getRawExpiresAt())
        if (parsed != null) {
            return SimpleDateFormat("dd.MM.yyyy", Locale.getDefault()).format(Date(parsed))
        }
        val raw = getRawExpiresAt()
        if (!raw.isNullOrBlank() && raw.length >= 10) return raw.substring(0, 10)
        val localEnd = installTime() + TRIAL_MS
        return SimpleDateFormat("dd.MM.yyyy", Locale.getDefault()).format(Date(localEnd))
    }

    fun isPaidActive(nowMillis: Long = System.currentTimeMillis()): Boolean {
        val status = getSubscriptionStatus()
        if (!status.equals("active", ignoreCase = true)) return false
        val endMillis = parseIsoTimestampMillis(getRawExpiresAt())
        return endMillis == null || endMillis > nowMillis
    }

    fun isUnlockedForever(): Boolean = isPaidActive()

    fun remainingDays(nowMillis: Long = System.currentTimeMillis()): Int {
        return computeRemainingDays(
            status = getSubscriptionStatus(),
            onlineEndMillis = parseIsoTimestampMillis(getRawExpiresAt()),
            installTimeMillis = installTime(),
            nowMillis = nowMillis
        )
    }

    fun isExpired(nowMillis: Long = System.currentTimeMillis()): Boolean {
        return evaluateExpired(
            status = getSubscriptionStatus(),
            onlineEndMillis = parseIsoTimestampMillis(getRawExpiresAt()),
            installTimeMillis = installTime(),
            nowMillis = nowMillis
        )
    }

    private fun installTime(): Long = prefs.getLong(KEY_INSTALL, System.currentTimeMillis())

    suspend fun checkSubscriptionOnline(appIdentifier: String = APP_ID): OnlineSubscriptionStatus =
        withContext(Dispatchers.IO) {
            val accountId = getAccountId()
            var conn: HttpURLConnection? = null
            try {
                val url = URL("${SupabaseConfig.REST_URL}/rpc/check_subscription_status")
                conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    setRequestProperty("apikey", SupabaseConfig.ANON_KEY)
                    setRequestProperty("Authorization", "Bearer ${SupabaseConfig.ANON_KEY}")
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    connectTimeout = 6_000
                    readTimeout = 6_000
                    doOutput = true
                }

                val payload = JSONObject().apply {
                    put("p_account_id", accountId)
                    put("p_app_identifier", appIdentifier)
                }
                OutputStreamWriter(conn.outputStream).use { it.write(payload.toString()) }

                if (conn.responseCode in 200..299) {
                    val respText = conn.inputStream.bufferedReader().use { it.readText() }
                    val json = JSONObject(respText)
                    val hasSub = json.optBoolean("has_subscription", false)
                    val isActive = json.optBoolean("is_active", false)
                    val statusStr = json.optString("status", "none")
                    val plan = json.optString("plan_name", "")
                    val expires = json.optString("expires_at", "")

                    if (hasSub) {
                        prefs.edit()
                            .putBoolean(KEY_HAS_ONLINE, true)
                            .putString(KEY_STATUS, statusStr)
                            .putString(KEY_PLAN, plan)
                            .putString(KEY_EXPIRES_AT, expires)
                            .putBoolean(KEY_UNLOCKED, isActive && statusStr.equals("active", ignoreCase = true))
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
                // Offline fallback below
            } finally {
                conn?.disconnect()
            }

            OnlineSubscriptionStatus(
                hasSubscription = prefs.getBoolean(KEY_HAS_ONLINE, false),
                isActive = !isExpired(),
                status = getSubscriptionStatus(),
                planName = getSubscriptionPlan(),
                expiresAt = getRawExpiresAt()
            )
        }

    suspend fun redeemCodeOnline(code: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val trimmed = code.trim()
        if (trimmed.isEmpty()) return@withContext false to "Code darf nicht leer sein"

        var conn: HttpURLConnection? = null
        try {
            val url = URL("${SupabaseConfig.REST_URL}/rpc/redeem_activation_code")
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                setRequestProperty("apikey", SupabaseConfig.ANON_KEY)
                setRequestProperty("Authorization", "Bearer ${SupabaseConfig.ANON_KEY}")
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connectTimeout = 8_000
                readTimeout = 8_000
                doOutput = true
            }

            val payload = JSONObject().apply {
                put("p_code", trimmed)
                put("p_account_id", getAccountId())
                put("p_app_identifier", APP_ID)
            }
            OutputStreamWriter(conn.outputStream).use { it.write(payload.toString()) }

            if (conn.responseCode in 200..299) {
                val respText = conn.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(respText)
                val success = json.optBoolean("success", false)
                if (success) {
                    val plan = json.optString("plan", "FencedNote Pro")
                    val expires = json.optString("expires_at", "")
                    prefs.edit()
                        .putBoolean(KEY_UNLOCKED, true)
                        .putBoolean(KEY_HAS_ONLINE, true)
                        .putString(KEY_STATUS, "active")
                        .putString(KEY_PLAN, plan)
                        .putString(KEY_EXPIRES_AT, expires)
                        .apply()
                    return@withContext true to (json.optString("message", "Erfolgreich aktiviert!") + " ($plan)")
                } else {
                    return@withContext false to json.optString("error", "Ungültiger Code")
                }
            } else {
                val errText = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                return@withContext false to "Serverfehler (${conn.responseCode}): $errText"
            }
        } catch (e: Exception) {
            return@withContext false to "Netzwerkfehler: ${e.localizedMessage ?: "Unbekannt"}"
        } finally {
            conn?.disconnect()
        }
    }

    companion object {
        const val APP_ID = "fencednote"
        private const val KEY_INSTALL = "install_time"
        private const val KEY_ACCOUNT_ID = "account_id"
        private const val KEY_UNLOCKED = "unlocked_forever"
        private const val KEY_HAS_ONLINE = "has_online_subscription"
        private const val KEY_STATUS = "subscription_status"
        private const val KEY_PLAN = "subscription_plan"
        private const val KEY_EXPIRES_AT = "subscription_expires_at"
        const val DAY_MS = 24L * 60 * 60 * 1000
        const val TRIAL_MS = 10L * DAY_MS

        fun evaluateExpired(
            status: String?,
            onlineEndMillis: Long?,
            installTimeMillis: Long,
            nowMillis: Long = System.currentTimeMillis()
        ): Boolean {
            if (status.equals("expired", ignoreCase = true) || status.equals("canceled", ignoreCase = true)) {
                return true
            }
            if (onlineEndMillis != null) {
                return nowMillis >= onlineEndMillis
            }
            return nowMillis - installTimeMillis > TRIAL_MS
        }

        fun computeRemainingDays(
            status: String?,
            onlineEndMillis: Long?,
            installTimeMillis: Long,
            nowMillis: Long = System.currentTimeMillis()
        ): Int {
            if (status.equals("expired", ignoreCase = true) || status.equals("canceled", ignoreCase = true)) {
                return 0
            }
            val left = if (onlineEndMillis != null) {
                onlineEndMillis - nowMillis
            } else {
                TRIAL_MS - (nowMillis - installTimeMillis)
            }
            if (left <= 0L) return 0
            return Math.ceil(left.toDouble() / DAY_MS).toInt()
        }
    }
}
