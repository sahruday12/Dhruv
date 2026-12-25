package com.sahruday.dhruv.proxy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/**
 * The proxy's one job: hold the Gemini API key and forward each step of the phone's agent loop.
 * The phone owns the loop: it sends the conversation and its function declarations, runs every function call
 * on the device, and sends the results back. Only web search runs here (free, keyless sources).
 */
@RestController
public class AgentController {
    static final int MAX_BODY_BYTES = 4 * 1024 * 1024;
    static final int MAX_CONTENTS = 200;
    static final int MAX_FUNCTIONS = 40;
    static final String TRANSCRIBE_PROMPT = "Transcribe the speech in this audio exactly, in the language spoken. "
            + "Reply with the transcript only, no quotes or notes. If there is no speech, reply with an empty string.";

    private final Guard guard;
    private final ProxySettings settings;
    private final DeviceRegistry devices;
    private final Gemini gemini;
    private final FreeSearch freeSearch;
    private final ObjectMapper json;

    public AgentController(Guard guard, ProxySettings settings, DeviceRegistry devices, Gemini gemini, FreeSearch freeSearch, ObjectMapper json) {
        this.guard = guard;
        this.settings = settings;
        this.devices = devices;
        this.gemini = gemini;
        this.freeSearch = freeSearch;
        this.json = json;
    }

    private void requireLlm() {
        if (!gemini.ready()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "The proxy has no GEMINI_API_KEY. Add it to server/.env and restart.");
        }
    }

    @GetMapping("/health")
    public Map<String, Object> health(HttpServletRequest request) {
        if (!guard.tokenOk(request.getHeader("Authorization"))) return Map.of("ok", true);
        return Map.of("ok", true, "llm_ready", gemini.ready(), "fast", settings.fastModels, "smart", settings.smartModels, "proxy", "spring");
    }

    @PostMapping(value = "/devices/register", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, Object> register(HttpServletRequest request, @RequestBody byte[] body) {
        guard.requireToken(request);
        if (Guard.viaTunnel(request) && !settings.allowRemoteRegister) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Register this phone over USB (adb reverse), not the public address.");
        }
        try {
            JsonNode node = json.readTree(body);
            devices.register(node.path("device_id").asText(null), node.path("public_key").asText(null), node.path("label").asText("phone"));
            return Map.of("ok", true);
        } catch (DeviceRegistry.SignatureException e) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, e.getMessage());
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Bad registration request");
        }
    }

    @GetMapping("/devices")
    public List<DeviceRegistry.Device> list(HttpServletRequest request) throws Exception {
        guard.requireSigned(request, new byte[0]);
        return devices.list();
    }

    record AgentRequest(List<String> models, ObjectNode body) {}

    /** Checks the phone's request and builds the Gemini body. Only function declarations are accepted as tools. */
    AgentRequest parse(byte[] raw) {
        if (raw == null || raw.length == 0 || raw.length > MAX_BODY_BYTES) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Request body is empty or too large");
        }
        JsonNode node;
        try {
            node = json.readTree(raw);
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The request isn't JSON");
        }
        List<String> models = switch (node.path("mode").asText("fast")) {
            case "fast" -> settings.fastModels;
            case "smart" -> settings.smartModels;
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "mode must be fast or smart");
        };
        JsonNode contents = node.path("contents");
        if (!contents.isArray() || contents.isEmpty() || contents.size() > MAX_CONTENTS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "contents must be a non-empty array of at most " + MAX_CONTENTS);
        }
        for (JsonNode c : contents) {
            String role = c.path("role").asText("");
            if (!(role.equals("user") || role.equals("model")) || !c.path("parts").isArray()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Each content needs role user/model and parts");
            }
        }
        JsonNode functions = node.path("functions");
        if (!functions.isMissingNode() && (!functions.isArray() || functions.size() > MAX_FUNCTIONS)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "functions must be an array of at most " + MAX_FUNCTIONS);
        }
        ObjectNode body = json.createObjectNode();
        String system = node.path("system").asText("");
        if (!system.isBlank()) body.putObject("systemInstruction").putArray("parts").addObject().put("text", system);
        body.set("contents", contents);
        if (functions.isArray() && !functions.isEmpty()) {
            body.putArray("tools").addObject().set("functionDeclarations", functions);
            body.putObject("toolConfig").putObject("functionCallingConfig").put("mode", "AUTO");
        }
        return new AgentRequest(models, body);
    }

    /** One step of the agent loop as Server-Sent Events: "text" deltas, then "message" (the whole turn) or "error". */
    @PostMapping(value = "/agent", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<StreamingResponseBody> agent(HttpServletRequest request, @RequestBody byte[] body) {
        guard.requireSigned(request, body);
        requireLlm();
        AgentRequest req = parse(body);
        StreamingResponseBody stream = out -> {
            try {
                Gemini.Turn turn = gemini.stream(req.models(), req.body(), t -> send(out, "text", Map.of("t", t)));
                Map<String, Object> done = new LinkedHashMap<>();
                done.put("model", turn.model());
                done.put("finishReason", turn.finishReason());
                done.put("content", turn.content());
                send(out, "message", done);
            } catch (Gemini.GeminiException e) {
                send(out, "error", Map.of("error", e.getMessage(), "retryable", e.retryable));
            } catch (UncheckedIOException e) {
                // The phone went away mid-stream; nothing more to send.
            } catch (RuntimeException e) {
                send(out, "error", Map.of("error", "Proxy error: " + e.getClass().getSimpleName(), "retryable", false));
            }
        };
        return ResponseEntity.ok()
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .header("Cache-Control", "no-cache")
                .header("X-Accel-Buffering", "no")
                .body(stream);
    }

    /** web_search: free, keyless sources (news headlines, Wikipedia, DuckDuckGo); the phone's model summarizes. */
    @PostMapping(value = "/search", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, Object> search(HttpServletRequest request, @RequestBody byte[] raw) {
        guard.requireSigned(request, raw);
        String query;
        try {
            query = json.readTree(raw).path("query").asText("").trim();
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The request isn't JSON");
        }
        if (query.isEmpty() || query.length() > 500) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "query must be 1-500 characters");
        return FreeSearch.asResponse(query, freeSearch.search(query));
    }

    /** Fallback speech-to-text for recorded voice clips, when the phone's recognizer can't read them. */
    @PostMapping(value = "/transcribe", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, Object> transcribe(HttpServletRequest request, @RequestBody byte[] raw) {
        guard.requireSigned(request, raw);
        requireLlm();
        String b64;
        try {
            b64 = json.readTree(raw).path("audio_wav_b64").asText("");
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The request isn't JSON");
        }
        if (b64.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "audio_wav_b64 is missing");
        ObjectNode body = json.createObjectNode();
        ArrayNode parts = body.putArray("contents").addObject().put("role", "user").putArray("parts");
        parts.addObject().putObject("inlineData").put("mimeType", "audio/wav").put("data", b64);
        parts.addObject().put("text", TRANSCRIBE_PROMPT);
        try {
            JsonNode resp = gemini.generate(settings.fastModels, body, Duration.ofSeconds(30));
            StringBuilder text = new StringBuilder();
            for (JsonNode p : resp.path("candidates").path(0).path("content").path("parts")) {
                if (!p.path("thought").asBoolean(false)) text.append(p.path("text").asText(""));
            }
            return Map.of("text", text.toString().trim());
        } catch (Gemini.GeminiException e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Transcription failed: " + e.getMessage());
        }
    }

    private void send(OutputStream out, String event, Object data) {
        try {
            String line = "event: " + event + "\ndata: " + json.writeValueAsString(data) + "\n\n";
            out.write(line.getBytes(StandardCharsets.UTF_8));
            out.flush();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
