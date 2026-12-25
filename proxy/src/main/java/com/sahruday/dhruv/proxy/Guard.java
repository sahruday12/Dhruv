package com.sahruday.dhruv.proxy;

import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/** Bearer token + device signature checks, with a per-address lockout after repeated bad tokens. */
@Component
public class Guard {
    static final int LIMIT = 10;
    static final long WINDOW_MS = 600_000L;

    private final ProxySettings settings;
    private final DeviceRegistry devices;
    private final Map<String, List<Long>> failures = new HashMap<>();

    public Guard(ProxySettings settings, DeviceRegistry devices) {
        this.settings = settings;
        this.devices = devices;
    }

    /** Cloudflare adds CF-Connecting-IP to every request it forwards; local/USB requests don't have it. */
    static boolean viaTunnel(HttpServletRequest request) {
        String h = request.getHeader("CF-Connecting-IP");
        return h != null && !h.isBlank();
    }

    static String clientIp(HttpServletRequest request) {
        return viaTunnel(request) ? request.getHeader("CF-Connecting-IP") : request.getRemoteAddr();
    }

    boolean tokenOk(String authorization) {
        if (authorization == null) return false;
        String[] parts = authorization.trim().split("\\s+", 2);
        if (parts.length != 2 || !parts[0].equalsIgnoreCase("bearer")) return false;
        return MessageDigest.isEqual(parts[1].trim().getBytes(StandardCharsets.UTF_8), settings.token.getBytes(StandardCharsets.UTF_8));
    }

    private synchronized List<Long> recent(String who) {
        long now = System.currentTimeMillis();
        List<Long> hits = new ArrayList<>(failures.getOrDefault(who, List.of()));
        hits.removeIf(t -> now - t >= WINDOW_MS);
        failures.put(who, hits);
        return hits;
    }

    /** Token only (registration). */
    public void requireToken(HttpServletRequest request) {
        String who = clientIp(request);
        if (recent(who).size() >= LIMIT) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many bad tokens. Try again later.");
        }
        if (!tokenOk(request.getHeader("Authorization"))) {
            synchronized (this) { recent(who).add(System.currentTimeMillis()); }
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Bad or missing token");
        }
    }

    /** Token + signature by a registered phone key. */
    public void requireSigned(HttpServletRequest request, byte[] body) {
        requireToken(request);
        String query = request.getQueryString();
        String path = request.getRequestURI() + (query == null || query.isEmpty() ? "" : "?" + query);
        try {
            devices.verify(
                    request.getHeader("X-Dhruv-Device"), request.getHeader("X-Dhruv-Time"),
                    request.getHeader("X-Dhruv-Nonce"), request.getHeader("X-Dhruv-Signature"),
                    request.getMethod(), path, body == null ? new byte[0] : body, System.currentTimeMillis());
        } catch (DeviceRegistry.SignatureException e) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Signature: " + e.getMessage());
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Device check failed");
        }
    }
}
