package site.tslweb.aegis.client.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AegisCryptoTest {
    @Test
    fun hmacSignatureMatchesGoServerCanonicalFormat() {
        val sig1 = AegisCrypto.computeSignature(
            "secret123", "post", "/api/v1/device/telemetry", "1700000000", "abc",
            """{"ok":true}""".toByteArray(Charsets.UTF_8)
        )
        val sig2 = AegisCrypto.computeSignature(
            "secret123", "POST", "/api/v1/device/telemetry", "1700000000", "abc",
            """{"ok":true}""".toByteArray(Charsets.UTF_8)
        )
        assertEquals(64, sig1.length)
        assertEquals(sig1, sig2)

        val sigWrong = AegisCrypto.computeSignature(
            "wrong", "POST", "/api/v1/device/telemetry", "1700000000", "abc",
            """{"ok":true}""".toByteArray(Charsets.UTF_8)
        )
        assertNotEquals(sig1, sigWrong)
    }

    @Test
    fun passiveRootDetectionDoesNotSpawnSu() {
        RootInspector.clearCache()
        val st = RootInspector.detectRootStatus(allowSuProbe = false)
        assertTrue(st == "unrooted" || st == "su_available")
    }

    @Test
    fun adbShellPrefixNormalizationWorks() {
        assertEquals("dumpsys battery", RootInspector.normalizeAdbCommand("adb shell dumpsys battery"))
        assertEquals("pm list packages -3", RootInspector.normalizeAdbCommand("ADB SHELL pm list packages -3"))
        assertEquals("reboot", RootInspector.normalizeAdbCommand("adb reboot"))
        assertEquals("id", RootInspector.normalizeAdbCommand("id"))
    }
}
