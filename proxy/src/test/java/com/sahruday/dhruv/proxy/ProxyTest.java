package com.sahruday.dhruv.proxy;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class ProxyTest {
    static final ObjectMapper JSON = new ObjectMapper();
    static final String CONVERSATION = """
        {"mode":"fast","system":"You are Dhruv.",
         "contents":[
          {"role":"user","parts":[{"text":"Call Mom"}]},
          {"role":"model","parts":[{"functionCall":{"name":"call_contact","args":{"name":"Mom"}},"thoughtSignature":"sig123"}]},
          {"role":"user","parts":[{"functionResponse":{"name":"call_contact","response":{"status":"waiting_for_confirmation"}}}]}],
         "functions":[{"name":"call_contact","description":"Call a contact",
            "parameters":{"type":"object","properties":{"name":{"type":"string"}},"required":["name"]}}]}
        """;

    private ProxySettings settings(Path dir) {
        return new ProxySettings("x".repeat(32), "", "gemini-3.5-flash-lite", "gemini-3.8-flash", dir.resolve("t.sqlite3").toString(), "0");
    }

    private AgentController controller(Path dir) throws Exception {
        ProxySettings s = settings(dir);
        DeviceRegistry reg = new DeviceRegistry(s);
        return new AgentController(new Guard(s, reg), s, reg, new Gemini(s, JSON), new FreeSearch(JSON), JSON);
    }

    @Test
    void conversationPassesThroughUnchanged() throws Exception {
        AgentController c = controller(Files.createTempDirectory("dhruv"));
        var req = c.parse(CONVERSATION.getBytes(StandardCharsets.UTF_8));
        JsonNode in = JSON.readTree(CONVERSATION);
        assertEquals(in.get("contents"), req.body().get("contents"), "thought signatures must survive");
        assertEquals("You are Dhruv.", req.body().at("/systemInstruction/parts/0/text").asText());
        assertEquals(in.get("functions"), req.body().at("/tools/0/functionDeclarations"));
        assertEquals(List.of("gemini-3.5-flash-lite", "gemini-3.8-flash"), req.models());
        var smart = c.parse(CONVERSATION.replace("\"fast\"", "\"smart\"").getBytes(StandardCharsets.UTF_8));
        assertEquals(List.of("gemini-3.8-flash", "gemini-3.5-flash-lite"), smart.models());
    }

    @Test
    void badRequestsAreRefused() throws Exception {
        AgentController c = controller(Files.createTempDirectory("dhruv"));
        assertThrows(ResponseStatusException.class, () -> c.parse("{\"contents\":[]}".getBytes()));
        assertThrows(ResponseStatusException.class, () -> c.parse(CONVERSATION.replace("\"fast\"", "\"pro\"").getBytes()));
        assertThrows(ResponseStatusException.class, () -> c.parse(CONVERSATION.replace("\"role\":\"model\"", "\"role\":\"system\"").getBytes()));
        assertThrows(ResponseStatusException.class, () -> c.parse("not json".getBytes()));
    }

    @Test
    void streamedChunksAssembleIntoOneTurn() throws Exception {
        Gemini g = new Gemini(settings(Files.createTempDirectory("dhruv")), JSON);
        String sse = """
            data: {"candidates":[{"content":{"role":"model","parts":[{"text":"It's "}]}}]}

            data: {"candidates":[{"content":{"role":"model","parts":[{"text":"sunny."}]}}]}

            data: {"candidates":[{"content":{"role":"model","parts":[{"functionCall":{"name":"get_weather","args":{}},"thoughtSignature":"abc"}]},"finishReason":"STOP"}]}
            """;
        List<String> deltas = new ArrayList<>();
        Gemini.Turn turn = g.assemble("m", new BufferedReader(new StringReader(sse)), deltas::add);
        assertEquals(List.of("It's ", "sunny."), deltas);
        JsonNode parts = turn.content().get("parts");
        assertEquals(2, parts.size());
        assertEquals("It's sunny.", parts.get(0).get("text").asText());
        assertEquals("abc", parts.get(1).get("thoughtSignature").asText());
        assertEquals("STOP", turn.finishReason());
    }

    @Test
    void blockedPromptsBecomeErrors() throws Exception {
        Gemini g = new Gemini(settings(Files.createTempDirectory("dhruv")), JSON);
        String sse = "data: {\"promptFeedback\":{\"blockReason\":\"SAFETY\"}}\n";
        assertThrows(Gemini.GeminiException.class, () -> g.assemble("m", new BufferedReader(new StringReader(sse)), t -> {}));
    }

    @Test
    void freeSearchParsesEachSource() {
        FreeSearch f = new FreeSearch(JSON);
        var wiki = f.wikipedia("{\"query\":{\"search\":[{\"title\":\"Charminar\",\"snippet\":\"A <span>monument</span> in Hyderabad\"}]}}");
        assertEquals("A monument in Hyderabad", wiki.get(0).snippet());
        assertEquals("https://en.wikipedia.org/wiki/Charminar", wiki.get(0).url());
        var ddg = f.duckDuckGo("{\"Heading\":\"Charminar\",\"AbstractText\":\"Built in 1591.\",\"AbstractURL\":\"https://x.org\",\"AbstractSource\":\"Wikipedia\"}");
        assertEquals("Built in 1591.", ddg.get(0).snippet());
        var news = f.news("<rss><channel><item><title>India win final</title><link>https://n.example/1</link>"
                + "<pubDate>Fri, 18 Dec 2026 10:00:00 GMT</pubDate><source url=\"https://s\">The Hindu</source></item></channel></rss>");
        assertEquals("India win final", news.get(0).title());
        assertEquals("The Hindu", news.get(0).source());
        assertTrue(f.news("<!DOCTYPE x [<!ENTITY e SYSTEM \"file:///c:/windows/win.ini\">]><rss>&e;</rss>").isEmpty(), "no external entities");
        assertTrue(f.wikipedia("not json").isEmpty());
    }

    @Test
    void signedRequestsVerifyOnceAndRejectReplays() throws Exception {
        Path dir = Files.createTempDirectory("dhruv");
        DeviceRegistry reg = new DeviceRegistry(dir.resolve("d.sqlite3").toString());
        KeyPairGenerator gen = KeyPairGenerator.getInstance("EC");
        gen.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = gen.generateKeyPair();
        reg.register("device-1234", Base64.getEncoder().encodeToString(kp.getPublic().getEncoded()), "test");
        byte[] body = "{\"x\":1}".getBytes(StandardCharsets.UTF_8);
        long now = System.currentTimeMillis();
        String ts = Long.toString(now), nonce = "abcdefghijklmnop";
        Signature s = Signature.getInstance("SHA256withECDSA");
        s.initSign(kp.getPrivate());
        s.update(DeviceRegistry.canonical("POST", "/agent", ts, nonce, body));
        String sig = Base64.getEncoder().encodeToString(s.sign());
        reg.verify("device-1234", ts, nonce, sig, "POST", "/agent", body, now);
        var replay = assertThrows(DeviceRegistry.SignatureException.class,
                () -> reg.verify("device-1234", ts, nonce, sig, "POST", "/agent", body, now));
        assertTrue(replay.getMessage().contains("Replayed"));
        assertThrows(DeviceRegistry.SignatureException.class,
                () -> reg.verify("device-1234", ts, "qrstuvwxyzabcdef", sig, "POST", "/agent", "{\"x\":2}".getBytes(), now));
        assertThrows(DeviceRegistry.SignatureException.class,
                () -> reg.verify("device-1234", Long.toString(now - 600_000), "zzzzzzzzzzzzzzzz", sig, "POST", "/agent", body, now));
    }
}
