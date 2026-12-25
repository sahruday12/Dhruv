package com.sahruday.dhruv.agent

import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject

/**
 * One thing Dhruv can do on the phone. Gemini sees [name], [description] and [parameters] (a strict JSON
 * schema); the app runs the tool locally and sends the result back. Tools never run on the server.
 */
interface Tool {
    val name: String
    val description: String
    val parameters: JSONObject

    suspend fun run(args: JSONObject, ctx: ToolContext): ToolOutcome

    fun declaration(): JSONObject = JSONObject()
        .put("name", name)
        .put("description", description)
        .put("parameters", parameters)
}

/** How the owner must approve an action before it runs. */
enum class Approval { TAP, FINGERPRINT }

/** What the confirmation card shows. */
data class ConfirmCard(
    val title: String,
    val detail: String,
    val confirmLabel: String,
    val approval: Approval,
)

sealed interface ToolOutcome {
    /** Finished: [result] goes back to the model. */
    data class Done(val result: JSONObject) : ToolOutcome

    /** Needs the owner's approval first; [perform] runs only if they approve. */
    class NeedsApproval(val card: ConfirmCard, val perform: suspend () -> JSONObject) : ToolOutcome
}

/** What a tool may ask of the app while it runs. */
interface ToolContext {
    val context: Context

    /** Asks for runtime permissions (shows the system dialog); true if all were granted. */
    suspend fun requestPermissions(permissions: List<String>): Boolean

    /** Starts another app's screen (dialer, maps, WhatsApp...). */
    fun startActivity(intent: Intent)

    /** The proxy's web search. */
    suspend fun webSearch(query: String): JSONObject
}

fun ok(message: String? = null, vararg extra: Pair<String, Any?>): ToolOutcome.Done =
    ToolOutcome.Done(result("ok", message, *extra))

fun failed(message: String, vararg extra: Pair<String, Any?>): ToolOutcome.Done =
    ToolOutcome.Done(result("error", message, *extra))

fun result(status: String, message: String?, vararg extra: Pair<String, Any?>): JSONObject {
    val o = JSONObject().put("status", status)
    if (message != null) o.put("message", message)
    extra.forEach { (k, v) -> o.put(k, v ?: JSONObject.NULL) }
    return o
}

/** Small builder for the OpenAPI-style schemas Gemini's function declarations take. */
object Schema {
    fun obj(vararg props: Pair<String, JSONObject>, required: List<String> = props.map { it.first }): JSONObject {
        val p = JSONObject()
        props.forEach { (k, v) -> p.put(k, v) }
        val o = JSONObject().put("type", "object").put("properties", p)
        if (required.isNotEmpty()) o.put("required", JSONArray(required))
        return o
    }

    fun string(description: String, enum: List<String>? = null): JSONObject {
        val o = JSONObject().put("type", "string").put("description", description)
        if (enum != null) o.put("enum", JSONArray(enum))
        return o
    }

    fun integer(description: String, min: Int? = null, max: Int? = null): JSONObject {
        val o = JSONObject().put("type", "integer").put("description", description)
        if (min != null) o.put("minimum", min)
        if (max != null) o.put("maximum", max)
        return o
    }

    fun boolean(description: String): JSONObject = JSONObject().put("type", "boolean").put("description", description)

    fun stringArray(description: String, enum: List<String>? = null): JSONObject =
        JSONObject().put("type", "array").put("description", description).put("items", string("item", enum))
}

/** Reads and checks arguments, so a bad or missing value becomes a clear error for the model. */
class Args(private val o: JSONObject) {
    class Invalid(message: String) : Exception(message)

    fun string(key: String): String =
        o.optString(key, "").trim().ifEmpty { throw Invalid("Missing \"$key\".") }

    fun optString(key: String): String? = o.optString(key, "").trim().ifEmpty { null }

    fun int(key: String, range: IntRange): Int {
        if (!o.has(key)) throw Invalid("Missing \"$key\".")
        val v = o.optDouble(key, Double.NaN)
        if (v.isNaN()) throw Invalid("\"$key\" must be a number.")
        val i = v.toInt()
        if (i !in range) throw Invalid("\"$key\" must be between ${range.first} and ${range.last}.")
        return i
    }

    fun optInt(key: String, range: IntRange): Int? = if (o.has(key) && !o.isNull(key)) int(key, range) else null

    fun bool(key: String): Boolean {
        if (!o.has(key)) throw Invalid("Missing \"$key\".")
        return o.optBoolean(key)
    }

    fun stringList(key: String): List<String> {
        val a = o.optJSONArray(key) ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optString(it).trim().ifEmpty { null } }
    }
}
