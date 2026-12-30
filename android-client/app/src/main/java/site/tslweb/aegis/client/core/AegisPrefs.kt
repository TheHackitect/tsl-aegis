package site.tslweb.aegis.client.core

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class AegisPrefs(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("tsl_aegis_client_prefs", Context.MODE_PRIVATE)

    companion object {
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEY_ALIAS = "tsl_aegis_device_secret_key_v1"
        private const val ENC_PREFIX = "enc:v1:"
    }

    var serverUrl: String
        get() = prefs.getString("server_url", "")?.trimEnd('/') ?: ""
        set(v) = prefs.edit().putString("server_url", v.trim().trimEnd('/')).apply()

    var deviceId: String
        get() = prefs.getString("device_id", "") ?: ""
        set(v) = prefs.edit().putString("device_id", v).apply()

    var deviceSecret: String
        get() {
            val raw = prefs.getString("device_secret", "") ?: ""
            if (raw.isEmpty()) return ""
            if (raw.startsWith(ENC_PREFIX)) {
                return decryptSecret(raw.removePrefix(ENC_PREFIX)) ?: ""
            }
            encryptSecret(raw)?.let { enc ->
                prefs.edit().putString("device_secret", ENC_PREFIX + enc).apply()
            }
            return raw
        }
        set(v) {
            if (v.isEmpty()) {
                prefs.edit().remove("device_secret").apply()
                return
            }
            val stored = encryptSecret(v)?.let { ENC_PREFIX + it } ?: v
            prefs.edit().putString("device_secret", stored).apply()
        }

    var deviceName: String
        get() = prefs.getString("device_name", android.os.Build.MODEL) ?: android.os.Build.MODEL
        set(v) = prefs.edit().putString("device_name", v).apply()

    var locationEnabled: Boolean
        get() = prefs.getBoolean("location_enabled", true)
        set(v) = prefs.edit().putBoolean("location_enabled", v).apply()

    var rootShellAuthorized: Boolean
        get() = prefs.getBoolean("root_shell_authorized", false)
        set(v) = prefs.edit().putBoolean("root_shell_authorized", v).apply()

    /**
     * Explicit on-device owner opt-in for unattended lost-device access (live screen, camera, audio,
     * GPS activation, and system control) on rooted / Device Owner devices.
     */
    var unattendedOwnerAccess: Boolean
        get() = prefs.getBoolean("unattended_owner_access", false)
        set(v) = prefs.edit().putBoolean("unattended_owner_access", v).apply()

    var lostMode: Boolean
        get() = prefs.getBoolean("lost_mode", false)
        set(v) = prefs.edit().putBoolean("lost_mode", v).apply()

    var lostMessage: String
        get() = prefs.getString("lost_message", "") ?: ""
        set(v) = prefs.edit().putString("lost_message", v).apply()

    // Unrestricted interval from 1 second (real-time live tracking) up to 3600 seconds
    var telemetryIntervalSec: Int
        get() = prefs.getInt("telemetry_interval_sec", 5).coerceIn(1, 3600)
        set(v) = prefs.edit().putInt("telemetry_interval_sec", v.coerceIn(1, 3600)).apply()

    var locationIntervalSec: Int
        get() = prefs.getInt("location_interval_sec", 15).coerceIn(1, 3600)
        set(v) = prefs.edit().putInt("location_interval_sec", v.coerceIn(1, 3600)).apply()

    var sipConfigJson: String
        get() {
            val raw = prefs.getString("sip_config_enc", "") ?: ""
            if (raw.isEmpty()) return ""
            return if (raw.startsWith(ENC_PREFIX)) decryptSecret(raw.removePrefix(ENC_PREFIX)) ?: "" else raw
        }
        set(v) {
            if (v.isEmpty()) {
                prefs.edit().remove("sip_config_enc").apply()
                return
            }
            val stored = encryptSecret(v)?.let { ENC_PREFIX + it } ?: v
            prefs.edit().putString("sip_config_enc", stored).apply()
        }

    var resetPasswordTokenB64: String
        get() {
            val raw = prefs.getString("dpm_reset_tok_enc", "") ?: ""
            if (raw.isEmpty()) return ""
            return if (raw.startsWith(ENC_PREFIX)) decryptSecret(raw.removePrefix(ENC_PREFIX)) ?: "" else raw
        }
        set(v) {
            if (v.isEmpty()) {
                prefs.edit().remove("dpm_reset_tok_enc").apply()
                return
            }
            val stored = encryptSecret(v)?.let { ENC_PREFIX + it } ?: v
            prefs.edit().putString("dpm_reset_tok_enc", stored).apply()
        }

    var lockProfileEmail: String
        get() = prefs.getString("lock_profile_email", "") ?: ""
        set(v) = prefs.edit().putString("lock_profile_email", v.trim().lowercase()).apply()

    var lockProfileName: String
        get() = prefs.getString("lock_profile_name", "") ?: ""
        set(v) = prefs.edit().putString("lock_profile_name", v.trim()).apply()

    var lockPasswordSalt: String
        get() = prefs.getString("lock_pw_salt", "") ?: ""
        set(v) = prefs.edit().putString("lock_pw_salt", v).apply()

    var lockPasswordHash: String
        get() {
            val raw = prefs.getString("lock_pw_hash_enc", "") ?: ""
            if (raw.isEmpty()) return ""
            return if (raw.startsWith(ENC_PREFIX)) decryptSecret(raw.removePrefix(ENC_PREFIX)) ?: "" else raw
        }
        set(v) {
            if (v.isEmpty()) {
                prefs.edit().remove("lock_pw_hash_enc").apply()
                return
            }
            val stored = encryptSecret(v)?.let { ENC_PREFIX + it } ?: v
            prefs.edit().putString("lock_pw_hash_enc", stored).apply()
        }

    var lockEmailVerified: Boolean
        get() = prefs.getBoolean("lock_email_verified", false)
        set(v) = prefs.edit().putBoolean("lock_email_verified", v).apply()

    var lockEnabled: Boolean
        get() = prefs.getBoolean("lock_enabled", false)
        set(v) = prefs.edit().putBoolean("lock_enabled", v).apply()

    var lastUnlockAtMs: Long
        get() = prefs.getLong("lock_last_unlock_ms", 0L)
        set(v) = prefs.edit().putLong("lock_last_unlock_ms", v).apply()

    var dpmStatusBarDisabled: Boolean
        get() = prefs.getBoolean("dpm_status_bar_disabled", false)
        set(v) = prefs.edit().putBoolean("dpm_status_bar_disabled", v).apply()

    var dpmKeyguardDisabled: Boolean
        get() = prefs.getBoolean("dpm_keyguard_disabled", false)
        set(v) = prefs.edit().putBoolean("dpm_keyguard_disabled", v).apply()

    val isEnrolled: Boolean
        get() = serverUrl.isNotEmpty() && deviceId.isNotEmpty() && deviceSecret.isNotEmpty()

    fun clearEnrollment() {
        prefs.edit().remove("device_id").remove("device_secret").apply()
    }

    private fun getOrCreateKey(): SecretKey? {
        return try {
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            (ks.getKey(KEY_ALIAS, null) as? SecretKey) ?: run {
                val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
                val spec = KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
                kg.init(spec)
                kg.generateKey()
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun encryptSecret(plain: String): String? {
        return try {
            val key = getOrCreateKey() ?: return null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            val combined = ByteArray(iv.size + ct.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(ct, 0, combined, iv.size, ct.size)
            Base64.encodeToString(combined, Base64.NO_WRAP)
        } catch (_: Exception) {
            null
        }
    }

    private fun decryptSecret(encoded: String): String? {
        return try {
            val key = getOrCreateKey() ?: return null
            val combined = Base64.decode(encoded, Base64.NO_WRAP)
            if (combined.size <= 12) return null
            val iv = combined.copyOfRange(0, 12)
            val ct = combined.copyOfRange(12, combined.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }
}
