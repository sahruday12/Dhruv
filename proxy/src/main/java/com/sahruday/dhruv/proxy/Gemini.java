package com.sahruday.dhruv.proxy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import org.springframework.stereotype.Component;

/** Gemini REST client (free tier). The API key stays here; the phone never sees it. */
@Component
public class Gemini {
    static final String BASE = "https://generativelanguage.googleapis.com/v1beta/models/";
    static final Set<Integer> RETRYABLE = Set.of(408, 429, 500, 502, 503, 504);

    public static class GeminiException extends Exception {
        final boolean retryable;

        GeminiException(String message, boolean retryable) {
            super(message);
            this.retryable = retryable;
        }
    }

    /** The assembled model turn: append {@code content} to the conversation unchanged (it carries thought signatures). */
    public record Turn(String model, ObjectNode content, String finishReason) {}

    private final ProxySettings settings;
    private final ObjectMapper json;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    public Gemini(ProxySettings settings, ObjectMapper json) {
        this.settings = settings;
        this.json = json;
    }

    boolean ready() {
        return !settings.geminiApiKey.isEmpty();
    }

    private HttpRequest request(String model, String method, ObjectNode body, Duration timeout) throws IOException {
        return HttpRequest.newBuilder(URI.create(BASE + model + ":" + method))
                .timeout(timeout)
                .header("x-goog-api-key", settings.geminiApiKey)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                .build();
    }

    static String errorMessage(ObjectMapper json, String text) {
        String fallback = text.length() > 300 ? text.substring(0, 300) : text;
        try {
            return json.readTree(text).path("error").path("message").asText(fallback);
        } catch (Exception e) {
            return fallback;
        }
    }

    /** One non-streaming call, trying each model in turn while the failure is temporary (quota, overload). */
    public JsonNode generate(List<String> models, ObjectNode body, Duration timeout) throws GeminiException {
        List<String> errors = new ArrayList<>();
        for (String model : models) {
            try {
                HttpResponse<String> resp = http.send(request(model, "generateContent", body, timeout), HttpResponse.BodyHandlers.ofString());
                if (resp.statusCode() == 200) return json.readTree(resp.body());
                errors.add(model + ": HTTP " + resp.statusCode() + " " + errorMessage(json, resp.body()));
                if (!RETRYABLE.contains(resp.statusCode())) throw new GeminiException(String.join("; ", errors), false);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new GeminiException("Interrupted", false);
            } catch (IOException e) {
                errors.add(model + ": " + e.getClass().getSimpleName());
            }
        }
        throw new GeminiException(String.join("; ", errors), true);
    }

    /**
     * Streams one model turn. Text deltas go to {@code onText} as they arrive. Falls back to the next model only
     * before anything was streamed, so the phone never sees two half-answers.
     */
    public Turn stream(List<String> models, ObjectNode body, Consumer<String> onText) throws GeminiException {
        List<String> errors = new ArrayList<>();
        for (String model : models) {
            HttpResponse<InputStream> resp;
            try {
                resp = http.send(request(model, "streamGenerateContent?alt=sse", body, Duration.ofSeconds(120)),
                        HttpResponse.BodyHandlers.ofInputStream());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new GeminiException("Interrupted", false);
            } catch (IOException e) {
                errors.add(model + ": " + e.getClass().getSimpleName());
                continue;
            }
            if (resp.statusCode() != 200) {
                String text;
                try (InputStream in = resp.body()) {
                    text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                } catch (IOException e) {
                    text = "";
                }
                errors.add(model + ": HTTP " + resp.statusCode() + " " + errorMessage(json, text));
                if (RETRYABLE.contains(resp.statusCode())) continue;
                throw new GeminiException(String.join("; ", errors), false);
            }
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(resp.body(), StandardCharsets.UTF_8))) {
                return assemble(model, reader, onText);
            } catch (IOException e) {
                throw new GeminiException("The Gemini stream broke off (" + e.getClass().getSimpleName() + ")", true);
            }
        }
        throw new GeminiException(String.join("; ", errors), true);
    }

    /** Joins streamed chunks into one model turn, merging plain text parts and keeping every other part as is. */
    Turn assemble(String model, BufferedReader reader, Consumer<String> onText) throws IOException, GeminiException {
        ArrayNode parts = json.createArrayNode();
        String finish = null;
        String line;
        while ((line = reader.readLine()) != null) {
            if (!line.startsWith("data:")) continue;
            JsonNode chunk = json.readTree(line.substring(5).trim());
            String blocked = chunk.path("promptFeedback").path("blockReason").asText("");
            if (!blocked.isEmpty()) throw new GeminiException("Gemini blocked the request (" + blocked + ")", false);
            JsonNode cand = chunk.path("candidates").path(0);
            if (cand.hasNonNull("finishReason")) finish = cand.get("finishReason").asText();
            for (JsonNode part : cand.path("content").path("parts")) {
                if (!(part instanceof ObjectNode p)) continue;
                boolean thought = p.path("thought").asBoolean(false);
                if (p.has("text") && !thought) {
                    String t = p.get("text").asText();
                    if (!t.isEmpty()) onText.accept(t);
                }
                boolean plainText = p.size() == 1 && p.has("text");
                JsonNode last = parts.isEmpty() ? null : parts.get(parts.size() - 1);
                if (plainText && last instanceof ObjectNode l && l.has("text") && !l.path("thought").asBoolean(false)) {
                    l.put("text", l.get("text").asText() + p.get("text").asText());
                } else {
                    parts.add(p);
                }
            }
        }
        ObjectNode content = json.createObjectNode();
        content.put("role", "model");
        content.set("parts", parts);
        return new Turn(model, content, finish == null ? "STOP" : finish);
    }
}
