package com.sahruday.dhruv.agent

import android.content.Context
import android.content.Intent
import com.sahruday.dhruv.net.AgentApi
import com.sahruday.dhruv.net.ApiException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.ZonedDateTime
import java.time.ZoneId
import java.util.Locale

class AgentTest {
    private val ctx = object : ToolContext {
        override val context: Context get() = error("no Context in unit tests")
        override suspend fun requestPermissions(permissions: List<String>) = true
        override fun startActivity(intent: Intent) = Unit
        override suspend fun webSearch(query: String) = JSONObject()
    }

    private class Recorder(private val approve: Boolean = true) : Agent.Listener {
        val cards = mutableListOf<ConfirmCard>()
        val results = mutableListOf<JSONObject>()
        override fun onText(delta: String) = Unit
        override fun onTool(name: String, args: JSONObject) = Unit
        override suspend fun approve(card: ConfirmCard): Boolean = approve.also { cards += card }
        override fun onToolResult(name: String, result: JSONObject) { results += result }
    }

    private class FakeTool(override val name: String, private val body: (JSONObject) -> ToolOutcome) : Tool {
        override val description = "test"
        override val parameters = Schema.obj()
        override suspend fun run(args: JSONObject, ctx: ToolContext) = body(args)
    }

    private fun model(vararg parts: String, finish: String = "STOP") = AgentApi.Turn(
        JSONObject().put("role", "model").put("parts", JSONArray("[${parts.joinToString(",")}]")), finish, "test",
    )

    private fun call(name: String, id: String) =
        """{"functionCall":{"name":"$name","id":"$id","args":{}},"thoughtSignature":"sig-$id"}"""

    private fun agent(turns: List<AgentApi.Turn>, vararg tools: Tool): Agent {
        val queue = ArrayDeque(turns)
        return Agent({ _, _, _, _ -> queue.removeFirst() }, tools.toList())
    }

    @Test fun `runs the tool, echoes id and signature, then answers`() = runBlocking {
        val conversation = JSONArray()
        val battery = FakeTool("battery") { ok("64%") }
        val r = agent(listOf(model(call("battery", "a1")), model("""{"text":"It's at 64%."}""")), battery)
            .run(conversation, "battery?", "", ctx, Recorder())
        assertEquals("It's at 64%.", r.text)
        assertEquals(4, conversation.length())
        assertEquals("sig-a1", conversation.getJSONObject(1).getJSONArray("parts").getJSONObject(0).getString("thoughtSignature"))
        val response = conversation.getJSONObject(2).getJSONArray("parts").getJSONObject(0).getJSONObject("functionResponse")
        assertEquals("a1", response.getString("id"))
        assertEquals("ok", response.getJSONObject("response").getString("status"))
    }

    @Test fun `a call only happens after the owner approves`() = runBlocking {
        var performed = 0
        val tool = FakeTool("call_contact") {
            ToolOutcome.NeedsApproval(ConfirmCard("Call Mom?", "", "Call", Approval.TAP)) { performed++; result("ok", "Calling") }
        }
        val turns = listOf(model(call("call_contact", "c")), model("""{"text":"done"}"""))
        val no = Recorder(approve = false)
        agent(turns, tool).run(JSONArray(), "call mom", "", ctx, no)
        assertEquals(0, performed)
        assertEquals("cancelled", no.results.single().getString("status"))
        agent(turns, tool).run(JSONArray(), "call mom", "", ctx, Recorder(approve = true))
        assertEquals(1, performed)
    }

    @Test fun `bad arguments, crashes and unknown tools become error results`() = runBlocking {
        val rec = Recorder()
        agent(
            listOf(model(call("bad", "1"), call("crash", "2"), call("nope", "3")), model("""{"text":"sorry"}""")),
            FakeTool("bad") { throw Args.Invalid("Missing \"x\".") },
            FakeTool("crash") { throw IllegalStateException("boom") },
        ).run(JSONArray(), "go", "", ctx, rec)
        assertEquals(listOf("error", "error", "error"), rec.results.map { it.getString("status") })
    }

    @Test fun `a blocked answer never leaves an empty turn behind`() = runBlocking {
        val conversation = JSONArray()
        val r = agent(listOf(model(finish = "SAFETY"))).run(conversation, "hi", "", ctx, Recorder())
        assertEquals("Gemini declined to answer that.", r.text)
        assertEquals(2, conversation.length())
        for (i in 0 until conversation.length()) assertTrue(conversation.getJSONObject(i).getJSONArray("parts").length() > 0)
    }

    @Test fun `stops after six model calls`() = runBlocking {
        val conversation = JSONArray()
        val r = agent(List(10) { model(call("loop", "$it")) }, FakeTool("loop") { ok() }).run(conversation, "go", "", ctx, Recorder())
        assertTrue(r.stoppedEarly)
        assertEquals(6, r.steps)
        assertEquals("model", conversation.getJSONObject(conversation.length() - 1).getString("role"))
    }

    @Test fun `a failed request leaves the earlier conversation as it was`() = runBlocking {
        val conversation = JSONArray()
        agent(listOf(model("""{"text":"hi"}"""))).run(conversation, "hello", "", ctx, Recorder())
        var step = 0
        val failing = Agent({ _, _, _, _ -> if (step++ == 0) model(call("t", "1")) else throw ApiException("offline") }, listOf(FakeTool("t") { ok() }))
        try {
            failing.run(conversation, "do it", "", ctx, Recorder())
            fail("expected ApiException")
        } catch (e: ApiException) {
            assertEquals(2, conversation.length())
        }
    }

    @Test fun `trimming never separates a function call from its response`() {
        val c = JSONArray()
        repeat(20) {
            c.put(JSONObject("""{"role":"user","parts":[{"text":"q$it"}]}"""))
            c.put(JSONObject("""{"role":"model","parts":[${call("t", "$it")}]}"""))
            c.put(JSONObject("""{"role":"user","parts":[{"functionResponse":{"name":"t","response":{}}}]}"""))
            c.put(JSONObject("""{"role":"model","parts":[{"text":"a$it"}]}"""))
        }
        Agent.trim(c, 38)
        assertEquals(36, c.length())
        assertTrue(c.getJSONObject(0).getJSONArray("parts").getJSONObject(0).has("text"))
    }

    @Test fun `system prompt carries time, zone, locale and facts`() {
        val now = ZonedDateTime.of(2026, 12, 21, 10, 30, 0, 0, ZoneId.of("Asia/Kolkata"))
        val p = Agent.systemPrompt(now, Locale.forLanguageTag("en-IN"), "Asia/Kolkata", "Hyderabad", listOf("Amma = Mom"))
        listOf("2026-12-21T10:30:00+05:30", "Monday", "Asia/Kolkata", "en-IN", "Hyderabad", "Amma = Mom").forEach { assertTrue(it, it in p) }
    }

    @Test fun `location message has a map link and admits when it is rough`() {
        assertEquals("My current location: https://maps.google.com/?q=17.385000,78.486700", ShareLocationTool.messageFor(17.385, 78.4867, 15f))
        assertTrue("within 850 m" in ShareLocationTool.messageFor(17.385, 78.4867, 850f))
        assertTrue("within 2.0 km" in ShareLocationTool.messageFor(-17.385, -78.4867, 2000f))
    }

    @Test fun `live location only acts in the right chat`() {
        assertTrue(LiveLocationService.titleMatches("Dad", "dad", "919876543210"))
        assertTrue(LiveLocationService.titleMatches("+91 98765 43210", "+919876543210", "919876543210"))
        assertFalse(LiveLocationService.titleMatches("Dad Office", "Dad", "919876543210"))
        assertFalse(LiveLocationService.titleMatches("+91 98765 43211", "Dad", "919876543210"))
        assertFalse(LiveLocationService.titleMatches("", "Dad", "919876543210"))
    }

    // --- Contacts ---

    private fun person(id: Long, name: String) = Contacts.Person(id, name, emptyList())

    @Test fun `contact matching prefers exact names and reports ties`() {
        val people = listOf(person(1, "Ravi Kumar"), person(2, "Ravi Teja"), person(3, "Mom"), person(4, "Mom Office"))
        assertEquals(3L, (Contacts.find("mom", people) as Contacts.Match.One).person.id)
        assertEquals(2, (Contacts.find("Ravi", people) as Contacts.Match.Several).people.size)
        assertEquals(2L, (Contacts.find("teja ravi", people) as Contacts.Match.One).person.id)
        assertTrue(Contacts.find("Zoya", people) is Contacts.Match.None)
        assertFalse(Contacts.find("", people) is Contacts.Match.One)
    }
}
