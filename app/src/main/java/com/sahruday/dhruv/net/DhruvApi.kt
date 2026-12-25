package com.sahruday.dhruv.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.sahruday.dhruv.security.RequestSigning
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL

open class ApiException(message: String) : Exception(message) {
    /** The Keystore key needs a fresh fingerprint (or device unlock) before it can sign. */
    class NeedsAuth : ApiException("Confirm it's you with your fingerprint first.")
    /** No usable device key / not registered with the server: run owner setup. */
    class NeedsSetup(message: String = "Set up this phone as the owner device first.") : ApiException(message)
}

/**
 * Minimal HTTP client for the Dhruv server. Only Dhruv's own bearer token is sent; the Gemini key never
 * exists on the phone.
 */
class DhruvApi(
    private val baseUrl: String,
    private val token: String,
    /** Phase 4: requests are signed with the Keystore device key; null only for health/registration. */
    private val deviceId: String? = null,
) {

    suspend fun health(): JSONObject = JSONObject(request("GET", "/health", null, timeoutMs = 8_000))

    /** First launch: tell the server this phone's Keystore public key (bearer token only, not signed). */
    suspend fun register(deviceId: String, publicKey: String, label: String) {
        request("POST", "/devices/register", JSONObject().put("device_id", deviceId).put("public_key", publicKey).put("label", label), 15_000, sign = false)
    }

    /** Server-side fallback transcription of a recorded voice clip (Gemini via your server). */
    suspend fun transcribe(wav: ByteArray): String {
        val b64 = android.util.Base64.encodeToString(wav, android.util.Base64.NO_WRAP)
        return try {
            JSONObject(request("POST", "/transcribe", JSONObject().put("audio_wav_b64", b64), 40_000)).getString("text")
        } catch (e: org.json.JSONException) {
            throw ApiException("The server sent a transcription the app couldn't read.")
        }
    }

    private suspend fun request(method: String, path: String, body: JSONObject?, timeoutMs: Int, sign: Boolean = path != "/health"): String =
        withContext(Dispatchers.IO) {
            val bytes = body?.toString()?.toByteArray(Charsets.UTF_8) ?: ByteArray(0)
            val signature: Map<String, String> = if (!sign) emptyMap() else {
                val id = deviceId ?: throw ApiException.NeedsSetup()
                when (val h = RequestSigning.headers(id, method, path, bytes)) {
                    is RequestSigning.Headers.Ok -> h.values
                    RequestSigning.Headers.NeedsAuth -> throw ApiException.NeedsAuth()
                    RequestSigning.Headers.NeedsSetup -> throw ApiException.NeedsSetup("This phone's owner key is missing or was reset. Set up the owner again.")
                }
            }
            val url = try {
                URL(baseUrl.trimEnd('/') + path)
            } catch (e: Exception) {
                throw ApiException("Server address \"$baseUrl\" isn't a valid URL.")
            }
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 8_000
                readTimeout = timeoutMs
                setRequestProperty("Accept", "application/json")
                if (token.isNotEmpty()) setRequestProperty("Authorization", "Bearer $token")
                signature.forEach { (k, v) -> setRequestProperty(k, v) }
                if (body != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                }
            }
            try {
                if (body != null) conn.outputStream.use { it.write(bytes) }
                val code = conn.responseCode
                val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                if (code in 200..299) return@withContext text
                throw ApiException(
                    when (code) {
                        401 -> if (detail(text).startsWith("Signature")) {
                            throw ApiException.NeedsSetup("The server doesn't accept this phone's key (${detail(text).removePrefix("Signature: ")}). Set up the owner again.")
                        } else {
                            "The server rejected the token. Check it in Setup."
                        }
                        else -> "Server error $code: ${detail(text)}"
                    },
                )
            } catch (e: SocketTimeoutException) {
                throw ApiException("The server took too long to answer.")
            } catch (e: IOException) {
                throw ApiException("Can't reach the server at $baseUrl (${e.message ?: e.javaClass.simpleName}).")
            } finally {
                conn.disconnect()
            }
        }

    private fun detail(text: String): String = runCatching {
        val o = JSONObject(text)
        val d = o.opt("message") ?: o.get("detail")
        if (d is String) d else d.toString().take(200)
    }.getOrDefault(text.take(200))
}
