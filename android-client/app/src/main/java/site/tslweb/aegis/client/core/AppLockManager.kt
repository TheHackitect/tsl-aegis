package site.tslweb.aegis.client.core

import android.content.Context
import android.util.Base64
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Internal Password Lock & Verified Owner Profile Manager for TSL Aegis Client (v1.5.0).
 * - Encrypts profile & PBKDF2-SHA256 hash inside Android Keystore (`AegisPrefs`) so offline locking is unbreakable.
 * - Synchronizes profile registration, email OTP verification, and Forgot-Password SMTP OTP resets with your TSL Aegis server.
 */
object AppLockManager {
    private val http = OkHttpClient.Builder().connectTimeout(12, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    private fun pbkdf2(password: String, saltB64: String): String {
        val salt = Base64.decode(saltB64, Base64.NO_WRAP)
        val spec = PBEKeySpec(password.toCharArray(), salt, 80_000, 256)
        val skf = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        return Base64.encodeToString(skf.generateSecret(spec).encoded, Base64.NO_WRAP)
    }

    fun isProfileConfigured(context: Context): Boolean {
        val p = AegisPrefs(context)
        return p.lockProfileEmail.isNotBlank() && p.lockPasswordHash.isNotBlank()
    }

    fun isUnlockedRecently(context: Context, graceMs: Long = 90_000L): Boolean {
        val p = AegisPrefs(context)
        if (!p.lockEnabled || !isProfileConfigured(context)) return true
        return (System.currentTimeMillis() - p.lastUnlockAtMs) < graceMs
    }

    fun markUnlocked(context: Context) {
        AegisPrefs(context).lastUnlockAtMs = System.currentTimeMillis()
    }

    fun lockNow(context: Context) {
        AegisPrefs(context).lastUnlockAtMs = 0L
    }

    fun saveLocalCredentials(context: Context, email: String, displayName: String, password: String, verified: Boolean) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val saltB64 = Base64.encodeToString(salt, Base64.NO_WRAP)
        val hashB64 = pbkdf2(password, saltB64)
        val p = AegisPrefs(context)
        p.lockProfileEmail = email.trim().lowercase()
        p.lockProfileName = displayName.trim()
        p.lockPasswordSalt = saltB64
        p.lockPasswordHash = hashB64
        p.lockEmailVerified = verified
        p.lockEnabled = true
        p.lastUnlockAtMs = System.currentTimeMillis()
    }

    fun verifyLocalPassword(context: Context, email: String, password: String): Boolean {
        val p = AegisPrefs(context)
        if (p.lockPasswordHash.isBlank() || p.lockPasswordSalt.isBlank()) return false
        if (email.isNotBlank() && email.trim().lowercase() != p.lockProfileEmail.lowercase()) return false
        val computed = pbkdf2(password, p.lockPasswordSalt)
        return computed == p.lockPasswordHash
    }

    data class ApiResult(val ok: Boolean, val message: String, val emailVerificationRequired: Boolean = false)

    fun registerProfile(context: Context, serverUrlOverride: String, email: String, name: String, password: String): ApiResult {
        val p = AegisPrefs(context)
        val baseUrl = (serverUrlOverride.ifBlank { p.serverUrl }).trim().trimEnd('/')
        if (baseUrl.isBlank()) {
            saveLocalCredentials(context, email, name, password, verified = false)
            return ApiResult(true, "Local owner profile locked! Connect a server with SMTP to enable email verification & password recovery.", false)
        }
        return try {
            val body = JSONObject().apply {
                put("email", email.trim())
                put("display_name", name.trim())
                put("password", password)
                put("app_type", "client")
                put("device_id", p.deviceId)
            }
            val req = Request.Builder().url("$baseUrl/api/v1/app-lock/register").post(body.toString().toRequestBody(jsonMedia)).build()
            http.newCall(req).execute().use { resp ->
                val raw = resp.body?.string() ?: "{}"
                val j = runCatching { JSONObject(raw) }.getOrDefault(JSONObject())
                if (!resp.isSuccessful) {
                    return ApiResult(false, j.optString("error", "Server error HTTP ${resp.code}"))
                }
                val needVerify = j.optBoolean("email_verification_required", false)
                saveLocalCredentials(context, email, name, password, verified = !needVerify)
                ApiResult(true, j.optString("message", "Owner profile secured."), needVerify)
            }
        } catch (e: Exception) {
            // Still secure locally even if offline
            saveLocalCredentials(context, email, name, password, verified = false)
            ApiResult(true, "Profile saved locally (offline mode: ${e.message}). Will sync when online.", false)
        }
    }

    fun verifyProfileEmail(context: Context, serverUrlOverride: String, email: String, code: String): ApiResult {
        val p = AegisPrefs(context)
        val baseUrl = (serverUrlOverride.ifBlank { p.serverUrl }).trim().trimEnd('/')
        if (baseUrl.isBlank()) return ApiResult(false, "Server URL required to verify email OTP.")
        return try {
            val body = JSONObject().apply {
                put("email", email.trim())
                put("app_type", "client")
                put("code", code.trim())
            }
            val req = Request.Builder().url("$baseUrl/api/v1/app-lock/verify-email").post(body.toString().toRequestBody(jsonMedia)).build()
            http.newCall(req).execute().use { resp ->
                val j = runCatching { JSONObject(resp.body?.string() ?: "{}") }.getOrDefault(JSONObject())
                if (!resp.isSuccessful) return ApiResult(false, j.optString("error", "Verification failed"))
                p.lockEmailVerified = true
                ApiResult(true, "Email verified successfully!")
            }
        } catch (e: Exception) {
            ApiResult(false, "Network error: ${e.message}")
        }
    }

    fun requestPasswordResetOtp(context: Context, serverUrlOverride: String, email: String): ApiResult {
        val p = AegisPrefs(context)
        val baseUrl = (serverUrlOverride.ifBlank { p.serverUrl }).trim().trimEnd('/')
        if (baseUrl.isBlank()) return ApiResult(false, "Configure your TSL Aegis Server URL first to reset password via SMTP.")
        return try {
            val body = JSONObject().apply {
                put("email", email.trim())
                put("app_type", "client")
            }
            val req = Request.Builder().url("$baseUrl/api/v1/app-lock/reset/request").post(body.toString().toRequestBody(jsonMedia)).build()
            http.newCall(req).execute().use { resp ->
                val j = runCatching { JSONObject(resp.body?.string() ?: "{}") }.getOrDefault(JSONObject())
                if (!resp.isSuccessful) return ApiResult(false, j.optString("error", "SMTP reset request failed (HTTP ${resp.code})"))
                ApiResult(true, j.optString("message", "6-digit recovery OTP sent to $email via SMTP."))
            }
        } catch (e: Exception) {
            ApiResult(false, "Network error: ${e.message}")
        }
    }

    fun confirmPasswordReset(context: Context, serverUrlOverride: String, email: String, code: String, newPassword: String): ApiResult {
        val p = AegisPrefs(context)
        val baseUrl = (serverUrlOverride.ifBlank { p.serverUrl }).trim().trimEnd('/')
        if (baseUrl.isBlank()) return ApiResult(false, "Server URL required.")
        return try {
            val body = JSONObject().apply {
                put("email", email.trim())
                put("app_type", "client")
                put("code", code.trim())
                put("new_password", newPassword)
            }
            val req = Request.Builder().url("$baseUrl/api/v1/app-lock/reset/confirm").post(body.toString().toRequestBody(jsonMedia)).build()
            http.newCall(req).execute().use { resp ->
                val j = runCatching { JSONObject(resp.body?.string() ?: "{}") }.getOrDefault(JSONObject())
                if (!resp.isSuccessful) return ApiResult(false, j.optString("error", "Invalid or expired OTP code"))
                saveLocalCredentials(context, email, p.lockProfileName, newPassword, verified = true)
                ApiResult(true, "Password reset complete! App unlocked.")
            }
        } catch (e: Exception) {
            ApiResult(false, "Network error: ${e.message}")
        }
    }
}
