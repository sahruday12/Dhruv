package com.sahruday.dhruv.security

import java.security.MessageDigest
import java.security.SecureRandom
import android.util.Base64 as AndroidBase64

/**
 * Canonical request string (must match server/dhruv_server/devices.py):
 *   METHOD \n PATH_WITH_QUERY \n TIMESTAMP_MS \n NONCE \n SHA256_HEX(BODY)
 */
object RequestSigning {
    fun canonical(method: String, path: String, timestampMs: Long, nonce: String, body: ByteArray): ByteArray {
        val hash = MessageDigest.getInstance("SHA-256").digest(body).joinToString("") { "%02x".format(it) }
        return listOf(method.uppercase(), path, timestampMs.toString(), nonce, hash).joinToString("\n").toByteArray(Charsets.UTF_8)
    }

    private val random = SecureRandom()

    fun newNonce(): String {
        val bytes = ByteArray(18)
        random.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    sealed interface Headers {
        data class Ok(val values: Map<String, String>) : Headers
        data object NeedsAuth : Headers
        data object NeedsSetup : Headers
    }

    /** Signs with the Keystore [DeviceKey]. */
    fun headers(deviceId: String, method: String, path: String, body: ByteArray, nowMs: Long = System.currentTimeMillis()): Headers {
        val nonce = newNonce()
        return when (val r = DeviceKey.sign(canonical(method, path, nowMs, nonce, body))) {
            is DeviceKey.SignResult.Ok -> Headers.Ok(
                mapOf(
                    "X-Dhruv-Device" to deviceId,
                    "X-Dhruv-Time" to nowMs.toString(),
                    "X-Dhruv-Nonce" to nonce,
                    "X-Dhruv-Signature" to AndroidBase64.encodeToString(r.signature, AndroidBase64.NO_WRAP),
                ),
            )
            DeviceKey.SignResult.NeedsAuth -> Headers.NeedsAuth
            DeviceKey.SignResult.NeedsSetup -> Headers.NeedsSetup
        }
    }
}
