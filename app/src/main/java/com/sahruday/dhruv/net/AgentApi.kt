package com.sahruday.dhruv.net

import com.sahruday.dhruv.security.RequestSigning
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import kotlin.coroutines.coroutineContext

/**
 * Talks to the Dhruv proxy for the assistant. Every request is signed with the Keystore device key, so the
 * bearer token alone is useless; the Gemini key never exists on the phone.
 */
class AgentApi(
    private val baseUrl: String,
    private val token: String,
    private val deviceId: String,
) {
    /** One model turn, assembled by the proxy. Append [content] to the conversation unchanged. */
    data class Turn(val content: JSONObject, val finishReason: String, val model: String)

    /** One step of the agent loop. [onText] receives text as it streams in. */
    suspend fun step(
        mode: String,
        system: String,
        contents: JSONArray,
        functions: JSONArray,
        onText: (String) -> Unit,
    ): Turn = withContext(Dispatchers.IO) {
        val body = JSONObject()
            .put("mode", mode)
            .put("system", system)
            .put("contents", contents)
            .put("functions", functions)
        val conn = open("POST", "/agent", body, readTimeoutMs = 120_000, accept = "text/event-stream")
        // A blocked read doesn't notice cancellation: closing the connection makes Stop take effect at once.
        val closer = launch(start = CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { conn.disconnect() } }
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw httpError(code, readError(conn))
            var event = ""
            var turn: Turn? = null
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                while (true) {
                    coroutineContext.ensureActive()
                    val line = reader.readLine() ?: break
                    when {
                        line.startsWith("event:") -> event = line.substring(6).trim()
                        line.startsWith("data:") -> {
                            val data = JSONObject(line.substring(5).trim())
                            when (event) {
                                "text" -> onText(data.optString("t"))
                                "message" -> turn = Turn(
                                    content = data.getJSONObject("content"),
                                    finishReason = data.optString("finishReason", "STOP"),
                                    model = data.optString("model"),
                                )
                                "error" -> throw ApiException(friendlyModelError(data.optString("error")))
                            }
                        }
                    }
                }
            }
            turn ?: throw ApiException("The answer was cut off. Try again.")
        } catch (e: SocketTimeoutException) {
            throw ApiException("Dhruv's server took too long to answer.")
        } catch (e: org.json.JSONException) {
            throw ApiException("The server sent an answer the app couldn't read.")
        } catch (e: IOException) {
            coroutineContext.ensureActive()
            throw ApiException("Can't reach Dhruv's server (${e.message ?: e.javaClass.simpleName}).")
        } finally {
            closer.cancel()
            conn.disconnect()
        }
    }

    /** web_search, run by the proxy against free sources. Returns the proxy's JSON (query, results, note). */
    suspend fun search(query: String): JSONObject = withContext(Dispatchers.IO) {
        val conn = open("POST", "/search", JSONObject().put("query", query), readTimeoutMs = 30_000, accept = "application/json")
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw httpError(code, readError(conn))
            JSONObject(conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() })
        } catch (e: SocketTimeoutException) {
            throw ApiException("Search took too long.")
        } catch (e: org.json.JSONException) {
            throw ApiException("The search answer couldn't be read.")
        } catch (e: IOException) {
            throw ApiException("Can't reach Dhruv's server (${e.message ?: e.javaClass.simpleName}).")
        } finally {
            conn.disconnect()
        }
    }

    private fun open(method: String, path: String, body: JSONObject, readTimeoutMs: Int, accept: String): HttpURLConnection {
        val bytes = body.toString().toByteArray(Charsets.UTF_8)
        val signature = when (val h = RequestSigning.headers(deviceId, method, path, bytes)) {
            is RequestSigning.Headers.Ok -> h.values
            RequestSigning.Headers.NeedsAuth -> throw ApiException.NeedsAuth()
            RequestSigning.Headers.NeedsSetup -> throw ApiException.NeedsSetup("This phone's owner key is missing or was reset. Set up the owner again.")
        }
        val url = try {
            URL(baseUrl.trimEnd('/') + path)
        } catch (e: Exception) {
            throw ApiException("Server address \"$baseUrl\" isn't a valid URL.")
        }
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 10_000
            readTimeout = readTimeoutMs
            doOutput = true
            setRequestProperty("Accept", accept)
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Authorization", "Bearer $token")
            signature.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        try {
            conn.outputStream.use { it.write(bytes) }
        } catch (e: IOException) {
            conn.disconnect()
            throw ApiException("Can't reach Dhruv's server at $baseUrl (${e.message ?: e.javaClass.simpleName}).")
        }
        return conn
    }

    private fun readError(conn: HttpURLConnection): String =
        conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()

    private fun httpError(code: Int, text: String): ApiException {
        val message = runCatching {
            val o = JSONObject(text)
            o.optString("message").ifEmpty { o.optString("detail") }
        }.getOrDefault("").ifEmpty { text.take(200) }
        return when {
            code == 401 && message.startsWith("Signature") ->
                ApiException.NeedsSetup("The server doesn't accept this phone's key (${message.removePrefix("Signature: ")}). Set up the owner again.")
            code == 401 -> ApiException("The server rejected the token. Check it in Settings.")
            code == 429 -> ApiException("Too many wrong tokens from this network. Wait 10 minutes.")
            code == 503 -> ApiException(message.ifEmpty { "The server isn't ready." })
            else -> ApiException("Server error $code: $message")
        }
    }

    companion object {
        /** Free-tier limits show up as 429 "quota" errors; say so plainly. */
        fun friendlyModelError(raw: String): String = when {
            "429" in raw || "quota" in raw.lowercase() ->
                "Gemini's free daily limit is used up for now. Try again later, or switch the model in Settings."
            "blocked" in raw.lowercase() -> "Gemini declined to answer that."
            else -> "Gemini error: ${raw.take(200)}"
        }
    }
}
