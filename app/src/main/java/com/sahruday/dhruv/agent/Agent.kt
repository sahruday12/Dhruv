package com.sahruday.dhruv.agent

import com.sahruday.dhruv.net.AgentApi
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The agent loop. The phone sends the conversation and the tool declarations to the proxy, the model answers
 * with text and/or function calls, the phone runs each call locally (asking the owner first where a tool
 * needs it) and sends the results back, until the model gives a final answer or [MAX_STEPS] model calls.
 */
class Agent(
    private val step: suspend (system: String, contents: JSONArray, functions: JSONArray, onText: (String) -> Unit) -> AgentApi.Turn,
    tools: List<Tool>,
) {
    private val byName = tools.associateBy { it.name }
    private val functions = JSONArray().apply { tools.forEach { put(it.declaration()) } }

    interface Listener {
        fun onText(delta: String)
        fun onTool(name: String, args: JSONObject)
        /** Shows the card and waits for the owner. True = approved (tap or fingerprint as the card asks). */
        suspend fun approve(card: ConfirmCard): Boolean
        fun onToolResult(name: String, result: JSONObject)
    }

    data class Result(val text: String, val steps: Int, val stoppedEarly: Boolean)

    /** Runs one owner request. [conversation] is updated in place and keeps the history for follow-ups. */
    suspend fun run(conversation: JSONArray, userText: String, system: String, ctx: ToolContext, listener: Listener): Result {
        trim(conversation, MAX_HISTORY)
        val before = conversation.length()
        try {
            return loop(conversation, userText, system, ctx, listener)
        } catch (e: Throwable) {
            // Failed or stopped: drop this request, so no function call is left without its response.
            while (conversation.length() > before) conversation.remove(conversation.length() - 1)
            throw e
        }
    }

    private suspend fun loop(conversation: JSONArray, userText: String, system: String, ctx: ToolContext, listener: Listener): Result {
        conversation.put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", userText))))
        var finalText = ""
        for (stepNo in 1..MAX_STEPS) {
            val turn = step(system, conversation, functions, listener::onText)
            val parts = turn.content.optJSONArray("parts") ?: JSONArray()
            // A blocked or malformed answer has no parts. Gemini rejects empty turns, so one must never enter the history.
            if (parts.length() > 0) conversation.put(turn.content)
            val text = buildString {
                for (i in 0 until parts.length()) {
                    val p = parts.optJSONObject(i) ?: continue
                    if (!p.optBoolean("thought")) append(p.optString("text"))
                }
            }.trim()
            if (text.isNotEmpty()) finalText = text
            val calls = (0 until parts.length()).mapNotNull { parts.optJSONObject(it)?.optJSONObject("functionCall") }

            if (calls.isEmpty()) {
                val reason = turn.finishReason
                val note = when {
                    reason == "STOP" || reason == "MAX_TOKENS" -> null
                    reason == "MALFORMED_FUNCTION_CALL" -> "I got mixed up doing that. Try saying it another way."
                    reason in setOf("SAFETY", "PROHIBITED_CONTENT", "BLOCKLIST", "SPII", "RECITATION") -> "Gemini declined to answer that."
                    else -> null
                }
                val answer = note ?: finalText.ifEmpty { "Done." }
                if (parts.length() == 0) conversation.put(JSONObject().put("role", "model").put("parts", JSONArray().put(JSONObject().put("text", answer))))
                return Result(answer, stepNo, stoppedEarly = false)
            }

            val responses = JSONArray()
            for (call in calls) {
                val name = call.optString("name")
                val args = call.optJSONObject("args") ?: JSONObject()
                listener.onTool(name, args)
                val outcome = runTool(name, args, ctx, listener)
                listener.onToolResult(name, outcome)
                val response = JSONObject().put("name", name).put("response", outcome)
                if (call.has("id")) response.put("id", call.optString("id"))
                responses.put(JSONObject().put("functionResponse", response))
            }
            conversation.put(JSONObject().put("role", "user").put("parts", responses))
        }
        val sorry = "That took more steps than I'm allowed ($MAX_STEPS). Try a simpler request."
        conversation.put(JSONObject().put("role", "model").put("parts", JSONArray().put(JSONObject().put("text", sorry))))
        return Result(
            sorry,
            MAX_STEPS,
            stoppedEarly = true,
        )
    }

    private suspend fun runTool(name: String, args: JSONObject, ctx: ToolContext, listener: Listener): JSONObject {
        val tool = byName[name] ?: return result("error", "Unknown tool \"$name\".")
        return try {
            when (val o = tool.run(args, ctx)) {
                is ToolOutcome.Done -> o.result
                is ToolOutcome.NeedsApproval -> if (listener.approve(o.card)) {
                    o.perform()
                } else {
                    result("cancelled", "The owner said no, so nothing was done. Don't retry unless they ask.")
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Args.Invalid) {
            result("error", "Bad arguments: ${e.message}")
        } catch (e: Exception) {
            result("error", "${e.javaClass.simpleName}: ${e.message ?: "failed"}")
        }
    }

    companion object {
        const val MAX_STEPS = 6
        const val MAX_HISTORY = 40

        /**
         * Keeps the last [max] contents, cutting only where an owner's typed/spoken message starts, so a function
         * call is never separated from its response.
         */
        fun trim(conversation: JSONArray, max: Int) {
            if (conversation.length() <= max) return
            var cut = conversation.length() - max
            while (cut < conversation.length() && !isOwnerText(conversation.optJSONObject(cut))) cut++
            if (cut >= conversation.length()) cut = conversation.length()
            repeat(cut) { conversation.remove(0) }
        }

        private fun isOwnerText(c: JSONObject?): Boolean {
            if (c == null || c.optString("role") != "user") return false
            val parts = c.optJSONArray("parts") ?: return false
            return (0 until parts.length()).any { parts.optJSONObject(it)?.has("text") == true }
        }

        fun systemPrompt(now: ZonedDateTime, locale: Locale, homeZone: String, homeCity: String, facts: List<String>): String = buildString {
            appendLine("You are Dhruv, the personal phone assistant of Sahruday (owner, based in Hyderabad, India).")
            appendLine("Reply in the language the owner used. Keep replies short and natural: they are read aloud. Plain text only: no markdown, asterisks or tables.")
            appendLine("Use the tools to act on the phone and to look up live facts; never claim you did something unless a tool returned status ok.")
            appendLine("If no tool does exactly what was asked, say plainly that you can't do it, then offer the closest thing you can do and wait for a yes. Never swap in a different action.")
            appendLine("\"Live location\" means share_live_location; \"my location\" or \"where I am\" means share_location. You can't send photos, files, voice notes or email. Messages are plain text only: never write one that pretends to contain any of these.")
            appendLine("Calls, SMS, marking done and deletions show the owner a confirmation on screen, and WhatsApp waits for the owner to press send: call the tool directly, don't ask \"are you sure\" in text first.")
            appendLine("If a tool returns \"ambiguous\", ask which one. If it returns \"cancelled\", accept it.")
            appendLine("\"Wake me\"/alarm requests use set_alarm; \"remind me\" uses create_reminder. Missed reminders stay missed; only complete one when the owner says it's done.")
            appendLine("Times without a zone mean the phone's current zone; pass a timezone only when the owner names one.")
            appendLine("For news, scores, prices or anything recent, use web_search and mention the sources briefly.")
            appendLine("When the owner tells you something worth keeping (a nickname, preference), offer to remember it with remember_fact.")
            appendLine()
            appendLine("Context:")
            appendLine("- Now: ${now.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)} (${now.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH)})")
            appendLine("- Phone time zone: ${now.zone.id}")
            appendLine("- Home time zone: $homeZone; home city for weather: $homeCity")
            appendLine("- Locale: ${locale.toLanguageTag()}")
            if (facts.isEmpty()) {
                appendLine("- Saved facts: none yet")
            } else {
                appendLine("- Saved facts:")
                facts.forEach { appendLine("  * $it") }
            }
        }
    }
}
