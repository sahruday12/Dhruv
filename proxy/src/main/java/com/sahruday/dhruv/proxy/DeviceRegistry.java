package com.sahruday.dhruv.proxy;

import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Phone keys and request signatures. Each phone holds an EC P-256 key in the Android Keystore, usable only after
 * the owner's fingerprint. It registers the public key once (with the bearer token), then signs every request:
 * METHOD \n PATH_WITH_QUERY \n TIMESTAMP_MS \n NONCE \n SHA256_HEX(BODY). A stolen token alone is useless, and a
 * captured request can't be replayed (timestamp window + one-time nonce).
 */
@Component
public class DeviceRegistry {
    static final long MAX_SKEW_MS = 5 * 60_000L;
    static final long NONCE_TTL_MS = 2 * MAX_SKEW_MS;

    public static class SignatureException extends Exception {
        public SignatureException(String message) { super(message); }
    }

    public record Device(String deviceId, String label, long registeredAt, Long lastSeen, boolean revoked) {}

    private final Connection db;

    @org.springframework.beans.factory.annotation.Autowired
    public DeviceRegistry(ProxySettings settings) throws SQLException {
        this(settings.dbPath);
    }

    DeviceRegistry(String path) throws SQLException {
        db = DriverManager.getConnection("jdbc:sqlite:" + path);
        try (var st = db.createStatement()) {
            st.execute("PRAGMA journal_mode=WAL");
            st.execute("""
                CREATE TABLE IF NOT EXISTS devices (
                    device_id TEXT PRIMARY KEY, public_key TEXT NOT NULL, label TEXT NOT NULL,
                    registered_at INTEGER NOT NULL, last_seen INTEGER, revoked INTEGER NOT NULL DEFAULT 0)""");
            st.execute("CREATE TABLE IF NOT EXISTS nonces (nonce TEXT PRIMARY KEY, seen_at INTEGER NOT NULL)");
        }
    }

    static byte[] canonical(String method, String path, String timestamp, String nonce, byte[] body) {
        try {
            String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));
            return String.join("\n", method.toUpperCase(), path, timestamp, nonce, hash).getBytes(StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static PublicKey loadPublicKey(String b64) throws SignatureException {
        try {
            PublicKey key = KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(b64)));
            if (!(key instanceof ECPublicKey ec) || ec.getParams().getCurve().getField().getFieldSize() != 256) {
                throw new SignatureException("public_key must be an EC P-256 key");
            }
            return key;
        } catch (SignatureException e) {
            throw e;
        } catch (Exception e) {
            throw new SignatureException("public_key must be base64 DER (X.509 SubjectPublicKeyInfo)");
        }
    }

    public synchronized void register(String deviceId, String publicKeyB64, String label) throws SignatureException, SQLException {
        if (deviceId == null || deviceId.length() < 8 || deviceId.length() > 64) throw new SignatureException("Bad device_id");
        if (publicKeyB64 == null || publicKeyB64.length() > 400) throw new SignatureException("Bad public_key");
        loadPublicKey(publicKeyB64);
        String safeLabel = label == null || label.isBlank() ? "phone" : label.substring(0, Math.min(80, label.length()));
        try (var ps = db.prepareStatement("""
                INSERT INTO devices(device_id, public_key, label, registered_at, revoked) VALUES (?,?,?,?,0)
                ON CONFLICT(device_id) DO UPDATE SET public_key=excluded.public_key, label=excluded.label,
                registered_at=excluded.registered_at, revoked=0""")) {
            ps.setString(1, deviceId);
            ps.setString(2, publicKeyB64);
            ps.setString(3, safeLabel);
            ps.setLong(4, System.currentTimeMillis());
            ps.executeUpdate();
        }
    }

    public synchronized List<Device> list() throws SQLException {
        List<Device> out = new ArrayList<>();
        try (var st = db.createStatement();
             var rs = st.executeQuery("SELECT device_id, label, registered_at, last_seen, revoked FROM devices ORDER BY registered_at")) {
            while (rs.next()) {
                long seen = rs.getLong(4);
                out.add(new Device(rs.getString(1), rs.getString(2), rs.getLong(3), rs.wasNull() ? null : seen, rs.getInt(5) != 0));
            }
        }
        return out;
    }

    /** Throws unless the request is signed by a registered, non-revoked device and its nonce is new. */
    public synchronized void verify(String deviceId, String timestamp, String nonce, String signatureB64,
                                    String method, String path, byte[] body, long nowMs) throws SignatureException, SQLException {
        if (isBlank(deviceId) || isBlank(timestamp) || isBlank(nonce) || isBlank(signatureB64)) {
            throw new SignatureException("Missing signature headers");
        }
        long ts;
        try {
            ts = Long.parseLong(timestamp);
        } catch (NumberFormatException e) {
            throw new SignatureException("Bad timestamp");
        }
        if (Math.abs(nowMs - ts) > MAX_SKEW_MS) throw new SignatureException("Request timestamp is too far from the server clock");
        if (nonce.length() < 16 || nonce.length() > 64) throw new SignatureException("Bad nonce");

        String publicKey;
        boolean revoked;
        try (var ps = db.prepareStatement("SELECT public_key, revoked FROM devices WHERE device_id=?")) {
            ps.setString(1, deviceId);
            try (var rs = ps.executeQuery()) {
                if (!rs.next()) throw new SignatureException("Unknown device: register this phone first");
                publicKey = rs.getString(1);
                revoked = rs.getInt(2) != 0;
            }
        }
        if (revoked) throw new SignatureException("This device was revoked");
        try {
            Signature verifier = Signature.getInstance("SHA256withECDSA");
            verifier.initVerify(loadPublicKey(publicKey));
            verifier.update(canonical(method, path, timestamp, nonce, body));
            if (!verifier.verify(Base64.getDecoder().decode(signatureB64))) throw new SignatureException("Bad signature");
        } catch (SignatureException e) {
            throw e;
        } catch (Exception e) {
            throw new SignatureException("Bad signature");
        }
        try (var del = db.prepareStatement("DELETE FROM nonces WHERE seen_at < ?")) {
            del.setLong(1, nowMs - NONCE_TTL_MS);
            del.executeUpdate();
        }
        try (var ins = db.prepareStatement("INSERT INTO nonces(nonce, seen_at) VALUES (?,?)")) {
            ins.setString(1, deviceId + ":" + nonce);
            ins.setLong(2, nowMs);
            ins.executeUpdate();
        } catch (SQLException e) {
            throw new SignatureException("Replayed request (nonce already used)");
        }
        try (var up = db.prepareStatement("UPDATE devices SET last_seen=? WHERE device_id=?")) {
            up.setLong(1, nowMs);
            up.setString(2, deviceId);
            up.executeUpdate();
        }
    }

    private static boolean isBlank(String s) { return s == null || s.isBlank(); }
}
