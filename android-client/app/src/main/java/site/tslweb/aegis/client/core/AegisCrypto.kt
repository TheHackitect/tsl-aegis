package site.tslweb.aegis.client.core

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

object AegisCrypto {
    private val random = SecureRandom()

    fun randomNonce(bytes: Int = 12): String {
        val buf = ByteArray(bytes)
        random.nextBytes(buf)
        return buf.joinToString("") { "%02x".format(it) }
    }

    fun sha256Hex(data: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(data)
        return digest.joinToString("") { "%02x".format(it) }
    }

    /**
     * Canonical HMAC-SHA256 signature matching the TSL Aegis Go server:
     * UPPER(METHOD) + "\n" + PATH + "\n" + TIMESTAMP + "\n" + NONCE + "\n" + SHA256(BODY)
     */
    fun computeSignature(
        secret: String,
        method: String,
        path: String,
        timestamp: String,
        nonce: String,
        body: ByteArray
    ): String {
        val payload = listOf(
            method.uppercase(),
            path,
            timestamp,
            nonce,
            sha256Hex(body)
        ).joinToString("\n")
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(payload.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}
