package site.tslweb.aegis.client.core

import android.content.Context
import android.content.SharedPreferences

class AegisPrefs(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("tsl_aegis_client_prefs", Context.MODE_PRIVATE)

    var serverUrl: String
        get() = prefs.getString("server_url", "")?.trimEnd('/') ?: ""
        set(v) = prefs.edit().putString("server_url", v.trim().trimEnd('/')).apply()

    var deviceId: String
        get() = prefs.getString("device_id", "") ?: ""
        set(v) = prefs.edit().putString("device_id", v).apply()

    var deviceSecret: String
        get() = prefs.getString("device_secret", "") ?: ""
        set(v) = prefs.edit().putString("device_secret", v).apply()

    var deviceName: String
        get() = prefs.getString("device_name", android.os.Build.MODEL) ?: android.os.Build.MODEL
        set(v) = prefs.edit().putString("device_name", v).apply()

    var locationEnabled: Boolean
        get() = prefs.getBoolean("location_enabled", true)
        set(v) = prefs.edit().putBoolean("location_enabled", v).apply()

    var rootShellAuthorized: Boolean
        get() = prefs.getBoolean("root_shell_authorized", false)
        set(v) = prefs.edit().putBoolean("root_shell_authorized", v).apply()

    var lostMode: Boolean
        get() = prefs.getBoolean("lost_mode", false)
        set(v) = prefs.edit().putBoolean("lost_mode", v).apply()

    var lostMessage: String
        get() = prefs.getString("lost_message", "") ?: ""
        set(v) = prefs.edit().putString("lost_message", v).apply()

    val isEnrolled: Boolean
        get() = serverUrl.isNotEmpty() && deviceId.isNotEmpty() && deviceSecret.isNotEmpty()

    fun clearEnrollment() {
        prefs.edit().remove("device_id").remove("device_secret").apply()
    }
}
