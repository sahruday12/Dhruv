package com.sahruday.dhruv.proxy;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Settings from server/.env, proxy/.env or real environment variables (real ones win). */
@Component
public class ProxySettings {
    final String token;
    final String geminiApiKey;
    /** "fast" mode: the primary model first, then the fallbacks. */
    final List<String> fastModels;
    /** "smart" mode (Settings switch for harder requests): the fallback (bigger) model first, then the primary. */
    final List<String> smartModels;
    final String dbPath;
    final boolean allowRemoteRegister;

    public ProxySettings(
            @Value("${DHRUV_TOKEN:}") String token,
            @Value("${GEMINI_API_KEY:}") String geminiApiKey,
            @Value("${GEMINI_MODEL:gemini-3.5-flash-lite}") String primary,
            @Value("${GEMINI_FALLBACK_MODELS:gemini-3.8-flash}") String fallbacks,
            @Value("${DHRUV_DB:../server/dhruv.sqlite3}") String dbPath,
            @Value("${DHRUV_ALLOW_REMOTE_REGISTER:0}") String allowRemoteRegister) {
        this.token = token.trim();
        if (this.token.length() < 24) {
            throw new IllegalStateException("Set DHRUV_TOKEN (at least 24 characters) in server/.env before starting the proxy.");
        }
        this.geminiApiKey = geminiApiKey.trim();
        List<String> rest = Arrays.stream(fallbacks.split(",")).map(String::trim).filter(m -> !m.isEmpty()).toList();
        LinkedHashSet<String> fast = new LinkedHashSet<>();
        fast.add(primary.trim());
        fast.addAll(rest);
        this.fastModels = List.copyOf(fast);
        LinkedHashSet<String> smart = new LinkedHashSet<>(rest);
        smart.add(primary.trim());
        this.smartModels = List.copyOf(smart);
        this.dbPath = dbPath;
        this.allowRemoteRegister = switch (allowRemoteRegister.trim().toLowerCase()) {
            case "1", "true", "yes" -> true;
            default -> false;
        };
    }
}
