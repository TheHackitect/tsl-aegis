package site.tslweb.aegis.client.core

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

/**
 * Dynamic Rooted-Device Power Controls & Security Hardening Engine (TSL Aegis v1.5.0).
 * Runs exclusively inside the persistent zero-toast `su` shell (`RootInspector`).
 */
object RootHardeningManager {

    fun buildRootCatalog(context: Context): JSONObject {
        val status = RootInspector.detectRootStatus(allowSuProbe = false)
        val isRooted = status == "rooted" || RootInspector.hasSuBinary()
        val items = JSONArray()

        fun addItem(
            id: String,
            category: String,
            label: String,
            desc: String,
            kind: String = "action",
            risk: String = "normal",
            requiresOtp: Boolean = false,
            fields: List<JSONObject> = emptyList()
        ) {
            items.put(JSONObject().apply {
                put("id", id)
                put("category", category)
                put("label", label)
                put("description", desc)
                put("kind", kind)
                put("supported", isRooted)
                put("risk", risk)
                put("requires_otp", requiresOtp)
                val fArr = JSONArray()
                fields.forEach { fArr.put(it) }
                put("fields", fArr)
            })
        }

        fun field(name: String, label: String, type: String = "text", placeholder: String = "", defaultVal: Any = "", options: List<String>? = null): JSONObject {
            return JSONObject().apply {
                put("name", name)
                put("label", label)
                put("type", type)
                put("placeholder", placeholder)
                put("default", defaultVal)
                if (options != null) {
                    val oArr = JSONArray()
                    options.forEach { oArr.put(it) }
                    put("options", oArr)
                }
            }
        }

        // Network & Anti-Theft Root Hardening
        addItem("iptables_lockdown", "network_firewall", "Lost-Mode Firewall Lockdown (iptables)",
            "Restricts outbound network traffic to ONLY your TSL Aegis management server + DNS so a thief cannot sign into accounts or wipe externally while you track the device.",
            "action", "sensitive")
        addItem("iptables_restore", "network_firewall", "Restore Full Internet (Flush Lockdown)",
            "Removes the TSL Aegis iptables lockdown rules and restores normal network access.",
            "action", "normal")
        addItem("force_radios_recovery", "radios_hardware", "Recovery Radio Boost (GPS + Wi-Fi + Data ON, Airplane OFF)",
            "Forces GPS High Accuracy ON, Wi-Fi ON, Mobile Data ON, and disables Airplane Mode in one command.",
            "action", "normal")
        addItem("bluetooth_toggle", "radios_hardware", "Toggle Bluetooth Radio",
            "Force Bluetooth ON or OFF via root service call.",
            "form", "normal", false, listOf(field("enabled", "Enable Bluetooth", "boolean", "", false)))
        addItem("nfc_toggle", "radios_hardware", "Toggle NFC Radio",
            "Force NFC ON or OFF via root svc nfc.",
            "form", "normal", false, listOf(field("enabled", "Enable NFC", "boolean", "", false)))
        addItem("keep_awake_charging", "radios_hardware", "Keep Screen Awake While Charging",
            "Prevents deep sleep while plugged in (`stay_on_while_plugged_in`).",
            "form", "normal", false, listOf(field("enabled", "Keep Awake", "boolean", "", true)))
        addItem("set_brightness", "radios_hardware", "Set Screen Brightness (0–255)",
            "Remotely overrides display brightness level.",
            "form", "normal", false, listOf(field("level", "Brightness (10–255)", "number", "180", 180)))

        // ADB, Persistence & Kernel Security Audit
        addItem("usb_adb_toggle", "security_audit", "Toggle USB Debugging (ADB)",
            "Remotely turn USB ADB ON or OFF.",
            "form", "sensitive", false, listOf(field("enabled", "Enable USB ADB", "boolean", "", false)))
        addItem("wireless_adb_toggle", "security_audit", "Toggle Wireless ADB (TCP 5555)",
            "Start or stop `adbd` listening on TCP port 5555.",
            "form", "sensitive", false, listOf(field("enabled", "Enable TCP 5555 ADB", "boolean", "", false)))
        addItem("doze_oom_harden", "security_audit", "Harden Aegis Persistence (Doze Whitelist + High Priority)",
            "Exempts TSL Aegis from Doze/App Standby, grants usage/all-files appops, and raises process priority so Android never kills it.",
            "action", "normal")
        addItem("selinux_kernel_audit", "security_audit", "Kernel, SELinux, Verified Boot & Magisk Audit",
            "Inspects SELinux status, kernel version, verified boot state, Magisk modules, and mount table.",
            "action", "normal")
        addItem("open_ports_audit", "security_audit", "Inspect Active Network Connections & Open Ports",
            "Lists all listening TCP/UDP sockets and established connections on the device.",
            "action", "normal")
        addItem("top_processes", "security_audit", "Inspect Running Processes (Top CPU/RAM)",
            "Lists top active Android & Linux processes with PIDs and resource usage.",
            "action", "normal")
        addItem("dump_logcat", "security_audit", "Capture Live System Logcat (Last 120 Lines)",
            "Pulls recent Android system logs for remote troubleshooting.",
            "action", "normal")

        // Deep App & Process Control
        addItem("pm_freeze", "apps_processes", "Freeze / Disable Package (Root pm)",
            "Disables any user or preinstalled package (`pm disable-user`).",
            "form", "sensitive", false, listOf(field("package", "Package Name", "text", "com.example.app")))
        addItem("pm_unfreeze", "apps_processes", "Unfreeze / Enable Package (Root pm)",
            "Re-enables a previously frozen package (`pm enable`).",
            "form", "normal", false, listOf(field("package", "Package Name", "text", "com.example.app")))
        addItem("am_force_stop", "apps_processes", "Force-Stop Running App",
            "Immediately terminates all processes of a package (`am force-stop`).",
            "form", "normal", false, listOf(field("package", "Package Name", "text", "com.example.app")))
        addItem("kill_pid", "apps_processes", "Kill Process by PID",
            "Sends SIGKILL (`kill -9`) to a specific process ID.",
            "form", "sensitive", false, listOf(field("pid", "PID", "number", "1234", "")))
        addItem("appops_set", "apps_processes", "Set Granular AppOps Permission",
            "Directly control Android `appops` (CAMERA, RECORD_AUDIO, FINE_LOCATION, GET_USAGE_STATS, RUN_IN_BACKGROUND).",
            "form", "normal", false, listOf(
                field("package", "Package Name", "text", context.packageName, context.packageName),
                field("op", "AppOp Name", "text", "GET_USAGE_STATS"),
                field("mode", "Mode", "select", "", "allow", listOf("allow", "deny", "ignore", "default"))
            ))

        // Power & Destructive Root Actions
        addItem("soft_reboot", "power_destructive", "Soft Reboot (Restart Android Framework)",
            "Restarts Android `zygote` / UI framework quickly without full kernel reboot.",
            "action", "sensitive")
        addItem("pm_clear", "power_destructive", "Wipe App Data via Root (`pm clear`)",
            "Permanently clears all local data of a package. Requires confirmation + OTP.",
            "form", "destructive", true, listOf(field("package", "Package Name", "text", "com.target.app")))
        addItem("pm_uninstall", "power_destructive", "Force Uninstall Package (`pm uninstall`)",
            "Silently uninstalls a package with root privilege. Requires confirmation + OTP.",
            "form", "destructive", true, listOf(field("package", "Package Name", "text", "com.target.app")))
        addItem("reboot_recovery", "power_destructive", "Reboot into Recovery Mode",
            "Reboots device into Recovery partition. Requires confirmation + OTP.",
            "action", "destructive", true)
        addItem("reboot_bootloader", "power_destructive", "Reboot into Fastboot / Bootloader",
            "Reboots device into Bootloader. Requires confirmation + OTP.",
            "action", "destructive", true)
        addItem("power_off", "power_destructive", "Remote Power Off Device",
            "Shuts down the device completely. Requires confirmation + OTP.",
            "action", "destructive", true)

        return JSONObject().apply {
            put("root_status", status)
            put("su_available", isRooted)
            put("total_controls", items.length())
            put("controls", items)
        }
    }

    fun executeAction(context: Context, action: String, params: JSONObject): Pair<Boolean, String> {
        val pkgRegex = Regex("^[a-zA-Z0-9._-]+$")
        val prefs = AegisPrefs(context)

        fun run(cmd: String, timeout: Long = 20): Pair<Boolean, String> {
            val res = RootInspector.runCommand(cmd, asRoot = true, timeoutSec = timeout)
            val text = (res.stdout + (if (res.stderr.isNotBlank()) "\nERR: ${res.stderr}" else "")).trim()
            return (res.exitCode == 0) to text.ifEmpty { if (res.exitCode == 0) "OK" else "Exit ${res.exitCode}" }
        }

        return when (action) {
            "iptables_lockdown" -> {
                val host = runCatching { Uri.parse(prefs.serverUrl).host ?: "" }.getOrDefault("")
                if (host.isEmpty()) return false to "Server URL host not configured."
                val uid = context.applicationInfo.uid
                val script = """
                    iptables -N AEGIS_LOCK 2>/dev/null || iptables -F AEGIS_LOCK
                    iptables -D OUTPUT -j AEGIS_LOCK 2>/dev/null || true
                    iptables -A AEGIS_LOCK -o lo -j ACCEPT
                    iptables -A AEGIS_LOCK -m owner --uid-owner $uid -j ACCEPT
                    iptables -A AEGIS_LOCK -p udp --dport 53 -j ACCEPT
                    iptables -A AEGIS_LOCK -p tcp --dport 53 -j ACCEPT
                    iptables -A AEGIS_LOCK -d $host -j ACCEPT
                    iptables -A AEGIS_LOCK -j REJECT
                    iptables -I OUTPUT 1 -j AEGIS_LOCK
                    echo "Lost-Mode Firewall Lockdown ACTIVE (only Aegis UID $uid & $host allowed)."
                """.trimIndent()
                run(script)
            }
            "iptables_restore" -> run("""
                iptables -D OUTPUT -j AEGIS_LOCK 2>/dev/null || true
                iptables -F AEGIS_LOCK 2>/dev/null || true
                iptables -X AEGIS_LOCK 2>/dev/null || true
                echo "Full outbound internet access restored (AEGIS_LOCK flushed)."
            """.trimIndent())
            "force_radios_recovery" -> run("""
                settings put global airplane_mode_on 0
                am broadcast -a android.intent.action.AIRPLANE_MODE --ez state false >/dev/null 2>&1 || true
                settings put secure location_mode 3
                svc wifi enable
                svc data enable
                echo "Recovery Radio Boost complete: Airplane OFF, GPS High Accuracy ON, Wi-Fi ON, Mobile Data ON."
            """.trimIndent())
            "bluetooth_toggle" -> {
                val en = params.optBoolean("enabled", false)
                run("svc bluetooth ${if (en) "enable" else "disable"} && echo 'Bluetooth ${if (en) "ENABLED" else "DISABLED"}'")
            }
            "nfc_toggle" -> {
                val en = params.optBoolean("enabled", false)
                run("svc nfc ${if (en) "enable" else "disable"} && echo 'NFC ${if (en) "ENABLED" else "DISABLED"}'")
            }
            "keep_awake_charging" -> {
                val en = params.optBoolean("enabled", true)
                run("settings put global stay_on_while_plugged_in ${if (en) 7 else 0} && echo 'Keep-awake while charging = $en'")
            }
            "set_brightness" -> {
                val lvl = params.optInt("level", 180).coerceIn(10, 255)
                run("settings put system screen_brightness_mode 0; settings put system screen_brightness $lvl && echo 'Brightness set to $lvl/255'")
            }
            "usb_adb_toggle" -> {
                val en = params.optBoolean("enabled", false)
                run("settings put global adb_enabled ${if (en) 1 else 0} && echo 'USB ADB ${if (en) "ENABLED" else "DISABLED"}'")
            }
            "wireless_adb_toggle" -> {
                val en = params.optBoolean("enabled", false)
                if (en) run("setprop service.adb.tcp.port 5555 && stop adbd && start adbd && echo 'Wireless ADB ENABLED on TCP 5555'")
                else run("setprop service.adb.tcp.port -1 && stop adbd && start adbd && echo 'Wireless ADB DISABLED'")
            }
            "doze_oom_harden" -> {
                val pkg = context.packageName
                val pid = android.os.Process.myPid()
                run("""
                    dumpsys deviceidle whitelist +$pkg
                    appops set $pkg RUN_IN_BACKGROUND allow 2>/dev/null || true
                    appops set $pkg RUN_ANY_IN_BACKGROUND allow 2>/dev/null || true
                    appops set $pkg GET_USAGE_STATS allow 2>/dev/null || true
                    appops set $pkg MANAGE_EXTERNAL_STORAGE allow 2>/dev/null || true
                    echo -900 > /proc/$pid/oom_score_adj 2>/dev/null || true
                    echo "Persistence hardened for $pkg (PID $pid whitelisted from Doze + OOM protected)."
                """.trimIndent())
            }
            "selinux_kernel_audit" -> run("""
                echo "=== KERNEL & OS ==="
                uname -a
                echo "SELinux: $(getenforce 2>/dev/null || echo unknown)"
                echo "Verified Boot: $(getprop ro.boot.verifiedbootstate) / Flash Locked: $(getprop ro.boot.flash.locked)"
                echo "=== MAGISK / SU ==="
                magisk -v 2>/dev/null || which su
                ls -1 /data/adb/modules 2>/dev/null || echo "(no modules dir)"
            """.trimIndent())
            "open_ports_audit" -> run("(ss -tulnp 2>/dev/null || netstat -tulnp 2>/dev/null || cat /proc/net/tcp) | head -n 60")
            "top_processes" -> run("ps -A -o PID,USER,%CPU,%MEM,NAME 2>/dev/null | head -n 45 || ps | head -n 45")
            "dump_logcat" -> run("logcat -d -t 120")
            "pm_freeze" -> {
                val pkg = params.optString("package", "").trim()
                if (!pkgRegex.matches(pkg) || pkg == context.packageName) return false to "Invalid package"
                run("pm disable-user --user 0 $pkg")
            }
            "pm_unfreeze" -> {
                val pkg = params.optString("package", "").trim()
                if (!pkgRegex.matches(pkg)) return false to "Invalid package"
                run("pm enable $pkg")
            }
            "am_force_stop" -> {
                val pkg = params.optString("package", "").trim()
                if (!pkgRegex.matches(pkg) || pkg == context.packageName) return false to "Invalid package"
                run("am force-stop $pkg && echo 'Force-stopped $pkg'")
            }
            "kill_pid" -> {
                val pid = params.optInt("pid", -1)
                if (pid <= 1 || pid == android.os.Process.myPid()) return false to "Invalid PID"
                run("kill -9 $pid && echo 'Killed PID $pid'")
            }
            "appops_set" -> {
                val pkg = params.optString("package", "").trim()
                val op = params.optString("op", "").trim()
                val mode = params.optString("mode", "allow").trim()
                if (!pkgRegex.matches(pkg) || !Regex("^[A-Z0-9_]+$").matches(op) || mode !in listOf("allow", "deny", "ignore", "default")) {
                    return false to "Invalid package/op/mode"
                }
                run("appops set $pkg $op $mode && echo 'appops $pkg $op = $mode'")
            }
            "soft_reboot" -> run("setprop ctl.restart zygote && echo 'Soft rebooting Android framework...'")
            "pm_clear" -> {
                val pkg = params.optString("package", "").trim()
                if (!pkgRegex.matches(pkg) || pkg == context.packageName) return false to "Invalid package"
                run("pm clear $pkg")
            }
            "pm_uninstall" -> {
                val pkg = params.optString("package", "").trim()
                if (!pkgRegex.matches(pkg) || pkg == context.packageName) return false to "Invalid package"
                run("pm uninstall $pkg")
            }
            "reboot_recovery" -> run("reboot recovery")
            "reboot_bootloader" -> run("reboot bootloader")
            "power_off" -> run("svc power shutdown || reboot -p")
            else -> false to "Unknown root action: $action"
        }
    }
}
