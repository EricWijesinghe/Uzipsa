package malkkeum.api.security;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.Sql;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;

/** Tokens, roles, OTP hashing and phone rules. rust: auth.rs (passwords: {@link Passwords}). */
public final class Auth {
    public static final long ACCESS_TTL_MIN = 15;
    public static final long REFRESH_TTL_DAYS = 30;
    public static final String JWT_ISS = "malkkeum-api";
    public static final String JWT_AUD = "malkkeum-api";
    /**
     * Audience of the short-lived step-up token a staff member gets by entering the password again. Access verification
     * requires JWT_AUD and the step-up verifier only its own, so neither passes as the other.
     */
    public static final String STEPUP_AUD = "malkkeum-stepup";
    public static final long STEPUP_TTL_MIN = 5;
    /** Audience of the token a password sign-in answers while a second factor (or its set-up) is still due. */
    public static final String MFA_AUD = "malkkeum-mfa";
    /** Audience of the step-up a recovery-code sign-in answers: own sign-in factor changes only (StepUp.requireOwnStepup). */
    public static final String STEPUP_RECOVERY_AUD = "malkkeum-stepup-mfa";
    /** Audience of the token a temporary-password sign-in answers: setting the account's own password only. */
    public static final String PWCHANGE_AUD = "malkkeum-pwchange";
    public static final long PWCHANGE_TTL_MIN = 10;
    /** Tolerated clock drift between the signer and the verifier. */
    static final long CLOCK_SKEW_SECS = 30;
    private static final int KID_CHARS = 16;
    private static final int TOKEN_BYTES = 32;
    private static final int OTP_RANGE = 1_000_000;
    private static final long SECS_PER_MIN = 60;

    private Auth() {}

    public enum Role {
        CUSTOMER("customer"), PRO("pro"), MEMBER("member"), STAFF_ADMIN("staff_admin"), STAFF_CONSULTANT("staff_consultant");

        private final String text;

        Role(String text) { this.text = text; }

        public String asStr() { return text; }

        public static Optional<Role> parse(String s) {
            for (Role r : values()) if (r.text.equals(s)) return Optional.of(r);
            return Optional.empty();
        }

        public boolean isStaff() { return this == STAFF_ADMIN || this == STAFF_CONSULTANT; }
    }

    /** Authenticated caller (rust: auth::Auth). */
    public record Caller(UUID id, Role role) {}

    /** A caller and the session epoch its token carries (rust: AuthEpoch). */
    public record CallerEpoch(Caller caller, int epoch) {}

    /** Public fingerprint of a signing key, carried in the token header so verifiers pick the right key during rotation. */
    public static String keyId(byte[] secret) { return Codec.sha256Hex(secret).substring(0, KID_CHARS); }

    /** The current secret plus, during rotation, the previous one (rust: Config::jwt_keys). */
    public static List<byte[]> jwtKeys(Config cfg) {
        return cfg.jwtPreviousSecret().map(prev -> List.of(cfg.jwtSecret(), prev)).orElse(List.of(cfg.jwtSecret()));
    }

    public static String issueAccess(byte[] secret, UUID id, Role role) { return issueAccessEpoch(secret, id, role, 0); }

    public static String issueAccessEpoch(byte[] secret, UUID id, Role role, int epoch) { return issueAccessEpoch(secret, id, role, epoch, null); }

    /** {@code site}: the edge site the token is issued on ({@link Edge}); null leaves the claim out (no work host). */
    public static String issueAccessEpoch(byte[] secret, UUID id, Role role, int epoch, String site) {
        return issueAccessAt(secret, id, role, epoch, Instant.now().getEpochSecond(), site);
    }

    static String issueAccessAt(byte[] secret, UUID id, Role role, int epoch, long now) { return issueAccessAt(secret, id, role, epoch, now, null); }

    static String issueAccessAt(byte[] secret, UUID id, Role role, int epoch, long now, String site) {
        String claims = "{\"sub\":\"" + id + "\",\"role\":\"" + role.asStr() + "\",\"exp\":" + (now + ACCESS_TTL_MIN * SECS_PER_MIN)
                + ",\"iat\":" + now + ",\"iss\":\"" + JWT_ISS + "\",\"aud\":\"" + JWT_AUD + "\",\"ep\":" + epoch
                + (site == null ? "" : ",\"site\":" + Jwt.jsonString(site)) + "}";
        return Jwt.sign(secret, keyId(secret), claims);
    }

    /** Subject, role and edge site ({@code site} claim, null when absent) of an access token that verifies; empty otherwise. */
    public record Stamped(UUID sub, Role role, String site) {}

    public static Optional<Stamped> stamped(List<byte[]> keys, String token) { return stampedAt(keys, token, Instant.now().getEpochSecond()); }

    static Optional<Stamped> stampedAt(List<byte[]> keys, String token, long now) {
        Optional<JsonNode> c = Jwt.verify(keys, token, JWT_ISS, JWT_AUD, now, CLOCK_SKEW_SECS);
        if (c.isEmpty()) return Optional.empty();
        JsonNode role = c.get().get("role");
        Optional<Role> r = role != null && role.isString() ? Role.parse(role.stringValue()) : Optional.empty();
        JsonNode site = c.get().get("site");
        Optional<UUID> sub = Optional.ofNullable(c.get().get("sub")).filter(JsonNode::isString).flatMap(s -> parseUuid(s.stringValue()));
        return r.flatMap(x -> sub.map(id -> new Stamped(id, x, site != null && site.isString() ? site.stringValue() : null)));
    }

    public static String issueStepup(byte[] secret, UUID staff, int epoch) { return issueStepupAt(secret, staff, epoch, Instant.now().getEpochSecond()); }

    static String issueStepupAt(byte[] secret, UUID staff, int epoch, long now) { return issueStepupAt(secret, staff, epoch, now, malkkeum.api.core.RequestId.uuidV7()); }

    static String issueStepupAt(byte[] secret, UUID staff, int epoch, long now, UUID jti) { return issueShort(secret, staff, epoch, now, jti, STEPUP_AUD); }

    /** Sign-in token for the second step (5 minutes, single use: its id is burned when the sign-in finishes). */
    public static String issueMfa(byte[] secret, UUID staff, int epoch) {
        return issueShort(secret, staff, epoch, Instant.now().getEpochSecond(), malkkeum.api.core.RequestId.uuidV7(), MFA_AUD);
    }

    /** Step-up for a recovery-code sign-in, so a lost authenticator can be replaced at once (5 minutes, own factors only). */
    public static String issueRecoveryStepup(byte[] secret, UUID staff, int epoch) {
        return issueShort(secret, staff, epoch, Instant.now().getEpochSecond(), malkkeum.api.core.RequestId.uuidV7(), STEPUP_RECOVERY_AUD);
    }

    public static StepUp verifyRecoveryStepup(List<byte[]> keys, String token) { return verifyShortAt(keys, token, Instant.now().getEpochSecond(), STEPUP_RECOVERY_AUD); }

    /** Change token after a temporary-password sign-in (10 minutes; dies when the epoch moves, as the change does). */
    public static String issuePwChange(byte[] secret, UUID staff, int epoch) {
        return issueShort(secret, staff, epoch, Instant.now().getEpochSecond(), malkkeum.api.core.RequestId.uuidV7(), PWCHANGE_AUD, PWCHANGE_TTL_MIN);
    }

    public static StepUp verifyPwChange(List<byte[]> keys, String token) { return verifyShortAt(keys, token, Instant.now().getEpochSecond(), PWCHANGE_AUD); }

    /** A sign-in token's staff id, epoch and id; any failure is 401. */
    public static StepUp verifyMfa(List<byte[]> keys, String token) { return verifyShortAt(keys, token, Instant.now().getEpochSecond(), MFA_AUD); }

    private static String issueShort(byte[] secret, UUID staff, int epoch, long now, UUID jti, String aud) {
        return issueShort(secret, staff, epoch, now, jti, aud, STEPUP_TTL_MIN);
    }

    private static String issueShort(byte[] secret, UUID staff, int epoch, long now, UUID jti, String aud, long ttlMin) {
        String claims = "{\"sub\":\"" + staff + "\",\"exp\":" + (now + ttlMin * SECS_PER_MIN) + ",\"iat\":" + now
                + ",\"iss\":\"" + JWT_ISS + "\",\"aud\":\"" + aud + "\",\"ep\":" + epoch
                + ",\"jti\":\"" + jti + "\"}";
        return Jwt.sign(secret, keyId(secret), claims);
    }

    /** A step-up token's staff id, the session epoch it was issued at, and its id (owner-only routes burn it). */
    public record StepUp(UUID staff, int epoch, UUID jti) {}

    /** Staff id and session epoch from a step-up token, checked against the same key set as access tokens. Any failure is 401. */
    public static StepUp verifyStepup(List<byte[]> keys, String token) { return verifyStepupAt(keys, token, Instant.now().getEpochSecond()); }

    static StepUp verifyStepupAt(List<byte[]> keys, String token, long now) { return verifyShortAt(keys, token, now, STEPUP_AUD); }

    private static StepUp verifyShortAt(List<byte[]> keys, String token, long now, String aud) {
        JsonNode c = Jwt.verify(keys, token, JWT_ISS, aud, now, CLOCK_SKEW_SECS).orElseThrow(ApiError::unauthorized);
        // serde's StepUpClaims: every field required and typed; ep is an i32 with no default.
        if (!i64(c.get("exp")) || !i64(c.get("iat"))) throw ApiError.unauthorized();
        JsonNode ep = c.get("ep");
        if (ep == null || !ep.isIntegralNumber() || !ep.canConvertToInt()) throw ApiError.unauthorized();
        UUID sub = parseUuid(c.get("sub").stringValue()).orElseThrow(ApiError::unauthorized);
        // jti is a required Uuid in serde's StepUpClaims: a token without one does not decode.
        JsonNode jti = c.get("jti");
        if (jti == null || !jti.isString()) throw ApiError.unauthorized();
        return new StepUp(sub, ep.intValue(), parseUuid(jti.stringValue()).orElseThrow(ApiError::unauthorized));
    }

    /** Verifies against the key named by the token's kid. Any failure is 401. */
    public static Caller verifyAccess(List<byte[]> keys, String token) { return decodeClaims(keys, token, Instant.now().getEpochSecond()).caller(); }

    /** Session epoch carried by an access token (0 for tokens minted before the field existed). */
    public static int tokenEpoch(List<byte[]> keys, String token) { return decodeClaims(keys, token, Instant.now().getEpochSecond()).epoch(); }

    /** The access claims as serde decodes {@code Claims} (sub uuid, role, exp/iat i64, iss/aud strings, ep i32 default 0). */
    static CallerEpoch decodeClaims(List<byte[]> keys, String token, long now) {
        JsonNode c = Jwt.verify(keys, token, JWT_ISS, JWT_AUD, now, CLOCK_SKEW_SECS).orElseThrow(ApiError::unauthorized);
        if (!i64(c.get("exp")) || !i64(c.get("iat"))) throw ApiError.unauthorized();
        JsonNode role = c.get("role");
        if (role == null || !role.isString()) throw ApiError.unauthorized();
        Role r = Role.parse(role.stringValue()).orElseThrow(ApiError::unauthorized);
        UUID sub = parseUuid(c.get("sub").stringValue()).orElseThrow(ApiError::unauthorized);
        JsonNode ep = c.get("ep");
        if (ep != null && !(ep.isIntegralNumber() && ep.canConvertToInt())) throw ApiError.unauthorized();
        return new CallerEpoch(new Caller(sub, r), ep == null ? 0 : ep.intValue());
    }

    private static boolean i64(JsonNode n) { return n != null && n.isIntegralNumber() && n.canConvertToLong(); }

    /** uuid::Uuid::parse_str: hyphenated, simple, braced or urn form, either case. */
    public static Optional<UUID> parseUuid(String s) {
        boolean wrapped = (s.length() == 45 && s.startsWith("urn:uuid:")) || (s.length() == 38 && s.startsWith("{") && s.endsWith("}"));
        String body = !wrapped ? s : s.length() == 45 ? s.substring(9) : s.substring(1, 37);
        String hex;
        if (body.length() == 36) {
            for (int i : new int[] {8, 13, 18, 23}) if (body.charAt(i) != '-') return Optional.empty();
            hex = body.substring(0, 8) + body.substring(9, 13) + body.substring(14, 18) + body.substring(19, 23) + body.substring(24);
        } else if (body.length() == 32 && !wrapped) {
            hex = body;
        } else {
            return Optional.empty();
        }
        Optional<byte[]> b = Codec.unhex(hex);
        if (b.isEmpty()) return Optional.empty();
        java.nio.ByteBuffer bb = java.nio.ByteBuffer.wrap(b.get());
        return Optional.of(new UUID(bb.getLong(), bb.getLong()));
    }

    /** Current session epoch of a staff row; empty when no such staff row exists. */
    public static Optional<Integer> staffEpoch(JdbcClient db, UUID id) {
        return Sql.on(db, "SELECT session_epoch FROM staff WHERE id = $1", id).query(Integer.class).optional();
    }

    /** verifyAccess plus, for staff, the live session epoch check. Every long-lived connection must use this. */
    public static Caller verifyAccessLive(JdbcClient db, List<byte[]> keys, String token) { return verifyAccessLiveEpoch(db, keys, token).caller(); }

    public static CallerEpoch verifyAccessLiveEpoch(JdbcClient db, List<byte[]> keys, String token) {
        CallerEpoch c = decodeClaims(keys, token, Instant.now().getEpochSecond());
        // Staff tokens die when the owner ends sessions (epoch bump). A missing staff row keeps the old behaviour.
        if (c.caller().role().isStaff() && staffEpoch(db, c.caller().id()).filter(cur -> cur != c.epoch()).isPresent()) {
            throw ApiError.unauthorized();
        }
        return c;
    }

    /** The staff member's role as stored now; missing or deactivated is 401. Use it for money decisions. */
    public static Role liveStaffRole(JdbcClient db, UUID id) {
        Optional<String> role = Sql.on(db, "SELECT role FROM staff WHERE id = $1 AND active", id).query(String.class).optional();
        return role.map(r -> r.equals("admin") ? Role.STAFF_ADMIN : Role.STAFF_CONSULTANT).orElseThrow(ApiError::unauthorized);
    }

    /** Money and privacy actions check the admin role stored now, not the token claim. */
    public static void liveAdmin(JdbcClient db, UUID id) {
        if (liveStaffRole(db, id) != Role.STAFF_ADMIN) throw ApiError.forbidden();
    }

    /** {@code Authorization: Bearer <token>} value, if present in that exact form. */
    public static Optional<String> bearer(String authorization) {
        return authorization != null && authorization.startsWith("Bearer ") ? Optional.of(authorization.substring(7)) : Optional.empty();
    }

    public record OpaqueToken(String token, String hash) {}

    /** Opaque refresh token (also socket tickets): 32 random bytes as hex; only its SHA-256 hex is stored. */
    public static OpaqueToken newRefreshToken() {
        String token = Codec.hex(Codec.random(TOKEN_BYTES));
        return new OpaqueToken(token, Codec.sha256Hex(Codec.utf8(token)));
    }

    public static String sha256Hex(byte[] data) { return Codec.sha256Hex(data); }

    public static String otpCode() { return String.format("%06d", Codec.below(OTP_RANGE)); }

    /** SHA-256(secret || phone || code) as hex: plain concatenation, not HMAC. */
    public static String otpHash(byte[] secret, String phone, String code) { return Codec.hex(Codec.sha256(secret, Codec.utf8(phone), Codec.utf8(code))); }

    /** Korean mobile numbers only: 010-1234-5678 -> 01012345678. */
    public static Optional<String> normalizePhone(String raw) {
        StringBuilder d = new StringBuilder();
        for (char c : raw.toCharArray()) if (RustStr.isAsciiDigit(c)) d.append(c);
        String digits = d.toString().startsWith("82") ? "0" + d.substring(2) : d.toString();
        boolean valid = digits.length() >= 10 && digits.length() <= 11 && digits.startsWith("01") && "016789".indexOf(digits.charAt(2)) >= 0;
        return valid ? Optional.of(digits) : Optional.empty();
    }

    /** Show only the family name: 김지은 -> 김*은 (2 chars: 김*). Counts Unicode scalars, as Rust chars. */
    public static String maskName(String name) {
        int[] cps = name.codePoints().toArray();
        return switch (cps.length) {
            case 0 -> "";
            case 1 -> "*";
            case 2 -> new String(cps, 0, 1) + "*";
            default -> new String(cps, 0, 1) + "*".repeat(cps.length - 2) + new String(cps, cps.length - 1, 1);
        };
    }
}
