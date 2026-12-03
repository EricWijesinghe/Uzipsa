package malkkeum.contract;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.bouncycastle.crypto.generators.Argon2BytesGenerator;
import org.bouncycastle.crypto.params.Argon2Parameters;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.NullNode;

/**
 * The Rust integration tests' {@code tests/common} over HTTP: the same helper names (call, call_owner, staff_token,
 * stepup_token, login, required_consents), the server reached by URL and its database by CONTRACT_DATABASE_URL.
 * {@link #reset()} stands in for sqlx::test's fresh database: it empties the account tables. Tokens are minted with
 * CONTRACT_JWT_SECRET exactly as auth.rs mints them (HS256, kid = first 16 hex of SHA-256(secret)).
 */
final class Common {
    static final JsonMapper JSON = JsonMapper.builder().build();
    static final String CONSENT_VERSION = "2026-11-17";
    private static final SecureRandom RANDOM = new SecureRandom();
    /** Tables a test can write; emptied before each test (session_replication_role lets the append-only ones go too). */
    private static final String TABLES = "staff, users, pros, team_members, partner_prefs, refresh_tokens, otp_codes, realtime_tickets, "
            + "owner_reset_codes, staff_sms_codes, auth_lockouts, rate_limits, audit_log, ops_failures, ops_health, notification_outbox, "
            + "social_tokens, apple_notifications, user_identities, user_consents, idempotency_keys, notifications, key_bundle_checks";
    private static Connection conn;

    private Common() {}

    static boolean enabled() {
        return notBlank(System.getenv("CONTRACT_DATABASE_URL")) && notBlank(System.getenv("CONTRACT_JWT_SECRET"));
    }

    private static boolean notBlank(String s) { return s != null && !s.isBlank(); }

    static byte[] secret() { return System.getenv("CONTRACT_JWT_SECRET").getBytes(StandardCharsets.UTF_8); }

    // ------------------------------------------------------------------ database

    static synchronized Connection db() {
        try {
            if (conn == null || conn.isClosed()) {
                conn = connect();
                // The reference refunds a customer's cancel at once; Java does so only with k08d's switch on.
                try (Statement st = conn.createStatement()) {
                    st.execute("INSERT INTO settings (key, value) VALUES ('feature.auto_refund', 'true') ON CONFLICT (key) DO UPDATE SET value = 'true'");
                }
            }
            return conn;
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A new connection of its own (autocommit), e.g. to hold a row lock while the server works. The caller closes it. */
    static Connection connect() throws SQLException {
        URI u = URI.create(System.getenv("CONTRACT_DATABASE_URL"));
        String[] user = u.getUserInfo().split(":", 2);
        java.util.Properties p = new java.util.Properties();
        p.setProperty("user", user[0]);
        if (user.length > 1) p.setProperty("password", java.net.URLDecoder.decode(user[1], StandardCharsets.UTF_8));
        Connection c = DriverManager.getConnection("jdbc:postgresql://" + u.getHost() + ":" + (u.getPort() < 0 ? 5432 : u.getPort()) + u.getPath(), p);
        c.setAutoCommit(true);
        return c;
    }

    /** Waits until some backend of this database is blocked on a lock (rust: until_lock_waiter). */
    static void untilLockWaiter() {
        for (int i = 0; i < 200; i++) {
            if (count("SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() AND wait_event_type = 'Lock'") > 0) return;
            try {
                Thread.sleep(25);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
        throw new AssertionError("no request reached the lock");
    }

    /** A fresh start for one test: the account, code, lockout, audit and outbox tables emptied; review and setup settings gone. */
    static void reset() {
        try (Statement st = db().createStatement()) {
            // DELETE, not TRUNCATE: a truncate swaps every table file (and its cascade's), seconds per test on a slow disk.
            // Replica role skips the append-only triggers; every table a test writes is listed, so no row is left dangling.
            st.execute("SET session_replication_role = replica");
            for (String t : TABLES.split(",")) st.execute("DELETE FROM " + t.strip());
            st.execute("SET session_replication_role = DEFAULT");
            st.execute("DELETE FROM settings WHERE key IN ('review_account', 'setup_code')");
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private static PreparedStatement prepare(String sql, Object... args) throws SQLException {
        // Rust SQL binds by number: each $n occurrence becomes a JDBC ? bound to argument n, in any order or repeated.
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\$(\\d+)").matcher(sql);
        List<Integer> order = new ArrayList<>();
        while (m.find()) order.add(Integer.parseInt(m.group(1)));
        PreparedStatement ps = db().prepareStatement(sql.replaceAll("\\$\\d+", "?"));
        for (int i = 0; i < order.size(); i++) ps.setObject(i + 1, args[order.get(i) - 1]);
        return ps;
    }

    static int exec(String sql, Object... args) {
        try (PreparedStatement ps = prepare(sql, args)) {
            return ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException(sql + ": " + e.getMessage(), e);
        }
    }

    /** First column of the first row, or null when there is none. */
    @SuppressWarnings("unchecked")
    static <T> T one(String sql, Object... args) {
        try (PreparedStatement ps = prepare(sql, args); ResultSet rs = ps.executeQuery()) {
            return rs.next() ? (T) rs.getObject(1) : null;
        } catch (SQLException e) {
            throw new IllegalStateException(sql + ": " + e.getMessage(), e);
        }
    }

    static List<List<Object>> rows(String sql, Object... args) {
        try (PreparedStatement ps = prepare(sql, args); ResultSet rs = ps.executeQuery()) {
            List<List<Object>> out = new ArrayList<>();
            int n = rs.getMetaData().getColumnCount();
            while (rs.next()) {
                List<Object> r = new ArrayList<>();
                for (int i = 1; i <= n; i++) r.add(rs.getObject(i));
                out.add(r);
            }
            return out;
        } catch (SQLException e) {
            throw new IllegalStateException(sql + ": " + e.getMessage(), e);
        }
    }

    static long count(String sql, Object... args) { return ((Number) one(sql, args)).longValue(); }

    // ------------------------------------------------------------------ crypto as auth.rs does it

    static String sha256Hex(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String sha256Hex(String s) { return sha256Hex(s.getBytes(StandardCharsets.UTF_8)); }

    /** SHA-256(secret || phone || code) as hex (auth::otp_hash). */
    static String otpHash(byte[] secret, String phone, String code) {
        try {
            MessageDigest d = MessageDigest.getInstance("SHA-256");
            d.update(secret);
            d.update(phone.getBytes(StandardCharsets.UTF_8));
            d.update(code.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(d.digest());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Argon2id PHC with the argon2 crate's defaults (m=19456, t=2, p=1, 16-byte salt, 32-byte hash): auth::hash_password. */
    static String hashPassword(String password) {
        byte[] salt = new byte[16];
        RANDOM.nextBytes(salt);
        Argon2BytesGenerator g = new Argon2BytesGenerator();
        g.init(new Argon2Parameters.Builder(Argon2Parameters.ARGON2_id).withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withMemoryAsKB(19456).withIterations(2).withParallelism(1).withSalt(salt).build());
        byte[] out = new byte[32];
        g.generateBytes(password.getBytes(StandardCharsets.UTF_8), out);
        Base64.Encoder b64 = Base64.getEncoder().withoutPadding();
        return "$argon2id$v=19$m=19456,t=2,p=1$" + b64.encodeToString(salt) + "$" + b64.encodeToString(out);
    }

    private static String b64url(byte[] b) { return Base64.getUrlEncoder().withoutPadding().encodeToString(b); }

    private static String sign(byte[] key, String claims) {
        String header = "{\"typ\":\"JWT\",\"alg\":\"HS256\",\"kid\":\"" + sha256Hex(key).substring(0, 16) + "\"}";
        String msg = b64url(header.getBytes(StandardCharsets.UTF_8)) + "." + b64url(claims.getBytes(StandardCharsets.UTF_8));
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return msg + "." + b64url(mac.doFinal(msg.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** auth::issue_access_epoch. */
    static String issueAccess(UUID id, String role, int epoch) {
        long now = Instant.now().getEpochSecond();
        return sign(secret(), "{\"sub\":\"" + id + "\",\"role\":\"" + role + "\",\"exp\":" + (now + 15 * 60) + ",\"iat\":" + now
                + ",\"iss\":\"malkkeum-api\",\"aud\":\"malkkeum-api\",\"ep\":" + epoch + "}");
    }

    /** auth::issue_stepup. */
    static String issueStepup(UUID id, int epoch) {
        long now = Instant.now().getEpochSecond();
        return sign(secret(), "{\"sub\":\"" + id + "\",\"exp\":" + (now + 5 * 60) + ",\"iat\":" + now
                + ",\"iss\":\"malkkeum-api\",\"aud\":\"malkkeum-stepup\",\"ep\":" + epoch + ",\"jti\":\"" + UUID.randomUUID() + "\"}");
    }

    /**
     * The headers with each valid step-up token (signed with the shared secret) replaced by a new one for the same staff
     * member and epoch. Owner routes spend a step-up on first use, and both servers of a parity run share one database,
     * so a parity case gives each server its own token. Invalid or foreign values pass unchanged.
     */
    static String[] freshStepups(String... headers) {
        String[] out = headers.clone();
        for (int i = 0; i + 1 < out.length; i += 2) {
            if (!out[i].equalsIgnoreCase("x-step-up") || out[i + 1] == null) continue;
            JsonNode c = payload(out[i + 1]);
            if (c.path("aud").asString("").equals("malkkeum-stepup") && out[i + 1].equals(sign(secret(), new String(
                    Base64.getUrlDecoder().decode(out[i + 1].split("\\.")[1]), StandardCharsets.UTF_8)))) {
                out[i + 1] = issueStepup(UUID.fromString(c.get("sub").asString()), c.path("ep").asInt(0));
            }
        }
        return out;
    }

    static JsonNode payload(String token) {
        String[] p = token.split("\\.");
        return p.length == 3 ? JSON.readTree(Base64.getUrlDecoder().decode(p[1])) : NullNode.getInstance();
    }

    /** What POST /auth/staff/step-up returns for id at its first session epoch. */
    static String stepupToken(UUID id) { return issueStepup(id, 0); }

    /** A step-up token for the staff member a staff access token belongs to, at that token's epoch; null for other tokens. */
    static String stepupFor(String token) {
        JsonNode c = payload(token);
        String role = c.path("role").asString("");
        if (!c.path("aud").asString("").equals("malkkeum-api") || !role.startsWith("staff_")) return null;
        return issueStepup(UUID.fromString(c.get("sub").asString()), c.path("ep").asInt(0));
    }

    // ------------------------------------------------------------------ requests

    record Res(int status, JsonNode body) {
        String code() { return body.path("error").path("code").asString(null); }
        String str(String field) { return body.path(field).asString(null); }
        @Override public String toString() { return status + " " + body; }
    }

    static String json(Object v) { return JSON.writeValueAsString(v); }

    private static Res send(Target t, String method, String uri, String token, String stepup, Object body, String key) {
        Target.Response r = raw(t, method, uri, token, stepup, body, key);
        JsonNode parsed;
        try {
            parsed = r.body().length == 0 ? NullNode.getInstance() : JSON.readTree(r.body());
        } catch (RuntimeException e) {
            parsed = NullNode.getInstance();
        }
        return new Res(r.status(), parsed);
    }

    private static Target.Response raw(Target t, String method, String uri, String token, String stepup, Object body, String key) {
        List<String> h = new ArrayList<>();
        if (key != null) h.addAll(List.of("idempotency-key", key));
        if (token != null) h.addAll(List.of("authorization", "Bearer " + token));
        if (stepup != null) h.addAll(List.of("x-step-up", stepup));
        String text = body == null || body instanceof NullNode ? null : body instanceof String s ? s : json(body);
        if (text != null) h.addAll(List.of("content-type", "application/json"));
        return t.send(method, uri, text, h.toArray(String[]::new));
    }

    /** common::call_keyed: {@link #call} with an Idempotency-Key header. */
    static Res callKeyed(Target t, String method, String uri, String token, Object body, String key) {
        return send(t, method, uri, token, token == null ? null : stepupFor(token), body, key);
    }

    /** {@link #callKeyed} with the whole response (headers and raw body). */
    static Target.Response rawKeyed(Target t, String method, String uri, String token, Object body, String key) {
        return raw(t, method, uri, token, token == null ? null : stepupFor(token), body, key);
    }

    /** common::call: a staff token goes with a fresh step-up (X-Step-Up), as after the console's password prompt. */
    static Res call(Target t, String method, String uri, String token, Object body) {
        return send(t, method, uri, token, token == null ? null : stepupFor(token), body, null);
    }

    /** common::call_owner: the X-Step-Up header chosen by the test (none when stepup is null). */
    static Res callOwner(Target t, String method, String uri, String token, String stepup, Object body) {
        return send(t, method, uri, token, stepup, body, null);
    }

    /** A live staff row plus a token for it. Returns (token, staff id). */
    static Object[] staffToken(String role) {
        UUID id = UUID.randomUUID();
        exec("INSERT INTO staff (id, email, name, password_hash, role) VALUES ($1, $2, 'tester', 'x', $3)", id, id + "@test.local",
                role.equals("staff_admin") ? "admin" : "consultant");
        return new Object[] {issueAccess(id, role, 0), id};
    }

    static void makeOwner(UUID id) { exec("UPDATE staff SET is_owner = true WHERE id = $1", id); }

    static List<Map<String, Object>> requiredConsents() {
        return List.of(grant("terms", true), grant("privacy", true), grant("overseas_transfer", true));
    }

    static Map<String, Object> grant(String kind, boolean granted) { return Map.of("kind", kind, "granted", granted, "version", CONSENT_VERSION); }

    /** Signs in through the OTP flow (dev mode echoes the code). Returns (access token, subject id). */
    static String[] login(Target t, String phone, String audience) {
        Res sent = call(t, "POST", "/v1/auth/otp", null, Map.of("phone", phone));
        assertEquals(200, sent.status(), "otp request: " + sent);
        Map<String, Object> body = new java.util.HashMap<>(Map.of("phone", phone, "code", sent.str("dev_code"), "audience", audience));
        body.put("consents", audience.equals("customer") ? requiredConsents() : List.of());
        Res tokens = call(t, "POST", "/v1/auth/verify", null, body);
        assertEquals(200, tokens.status(), "verify: " + tokens);
        return new String[] {tokens.str("access_token"), tokens.str("subject")};
    }

    /** Korean mobile numbers only: 010-1234-5678 -> 01012345678 (auth::normalize_phone for the valid test numbers). */
    static String digits(String phone) {
        String d = phone.replaceAll("[^0-9]", "");
        return d.startsWith("82") ? "0" + d.substring(2) : d;
    }
}
