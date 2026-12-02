package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.nio.ByteBuffer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Json;
import malkkeum.api.core.RequestId;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Codec;
import malkkeum.api.security.Crypto;
import malkkeum.api.security.Features;
import malkkeum.api.security.Owner;
import malkkeum.api.security.Totp;
import malkkeum.api.security.WebAuthn;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Staff second factors (M1.2): TOTP, one-time recovery codes and web passkeys (developer and admins), the single-use
 * passkey challenges, and the rule of {@code feature.staff_mfa} (off by default): when on, the developer and every admin
 * must hold a factor to sign in; consultants may add TOTP but are never forced.
 */
final class StaffMfa {
    static final int RECOVERY_CODES = 10;
    static final int CHALLENGE_TTL_MIN = 5;
    static final long PASSKEY_TIMEOUT_MS = 300_000;
    static final int MAX_PASSKEY_NAME = 60;
    static final int MAX_PROOF_BYTES = 16 * 1024;

    private StaffMfa() {}

    /**
     * What a staff member holds now. {@code passkeys} counts every host; {@code passkeysHere} only the host of the request
     * (a passkey answers only on the host it was made on).
     */
    record Factors(boolean totp, long passkeys, long passkeysHere, long recoveryLeft) {
        /** The account has a factor somewhere: a sign-in needs a second step. */
        boolean any() { return totp || passkeys > 0; }

        /** A factor that can answer on this host. */
        boolean usableHere() { return totp || passkeysHere > 0; }

        /** Ways to finish a sign-in on this host, in the order the console offers them. */
        List<String> methods() {
            List<String> m = new ArrayList<>();
            if (passkeysHere > 0) m.add("passkey");
            if (totp) m.add("totp");
            if (any() && recoveryLeft > 0) m.add("recovery");
            return m;
        }
    }

    /** A passkey assertion as the browser gives it, every binary field base64url. */
    @JsonNaming(SnakeCaseStrategy.class)
    record PasskeyProof(String challengeId, String credentialId, String clientDataJson, String authenticatorData, String signature) {}

    /** A new passkey: {@code public_key} is the SubjectPublicKeyInfo from {@code getPublicKey()}. */
    @JsonNaming(SnakeCaseStrategy.class)
    record PasskeyRegistration(String challengeId, String credentialId, String clientDataJson, String authenticatorData, String publicKey,
            Integer publicKeyAlgorithm, List<String> transports, String name) {}

    /** Factors with no host in view: {@code passkeysHere} is 0, so only {@code any()} and {@code totp} mean anything. */
    static Factors factors(JdbcClient db, UUID id) { return factors(db, id, ""); }

    static Factors factors(JdbcClient db, HttpServletRequest req, Config cfg, UUID id) { return factors(db, id, origin(req, cfg).rpId()); }

    static Factors factors(JdbcClient db, UUID id, String rpId) {
        return Sql.on(db, """
                SELECT EXISTS (SELECT 1 FROM staff_totp t WHERE t.staff_id = s.id AND t.enabled_at IS NOT NULL),
                       (SELECT count(*) FROM staff_passkeys p WHERE p.staff_id = s.id),
                       (SELECT count(*) FROM staff_passkeys p WHERE p.staff_id = s.id AND p.rp_id = $2),
                       (SELECT count(*) FROM staff_mfa_recovery_codes r WHERE r.staff_id = s.id AND r.used_at IS NULL)
                  FROM staff s WHERE s.id = $1""", id, rpId)
                .query((rs, n) -> new Factors(rs.getBoolean(1), rs.getLong(2), rs.getLong(3), rs.getLong(4))).optional().orElse(new Factors(false, 0, 0, 0));
    }

    /**
     * Whether a factor is mandatory for this stored staff role now: admins (the developer is one) once feature.staff_mfa
     * is on, and any role whose sign-in minimum (M10.2 SignInPolicy) is above the password.
     */
    static boolean required(JdbcClient db, String role) {
        return ("admin".equals(role) && Features.on(db, Features.STAFF_MFA)) || !SignInPolicy.PASSWORD.equals(SignInPolicy.minimum(db, role));
    }

    static String role(JdbcClient db, UUID id) {
        return Sql.on(db, "SELECT role FROM staff WHERE id = $1 AND active", id).query(String.class).optional().orElseThrow(ApiError::unauthorized);
    }

    /**
     * After a factor was removed (inside the caller's transaction): 409 mfa_last_factor, rolling it back, when someone who
     * must have a factor has none left that answers on this host. Unused recovery codes go with the last factor, so they
     * never stand in for one.
     */
    static void afterRemoval(JdbcClient db, HttpServletRequest req, Config cfg, UUID id, boolean recovering) {
        Factors left = factors(db, req, cfg, id);
        if (!recovering && !left.usableHere() && required(db, role(db, id))) throw ApiError.conflict("mfa_last_factor");
        if (!left.any()) Sql.on(db, "DELETE FROM staff_mfa_recovery_codes WHERE staff_id = $1", id).update();
    }

    /** Locks the staff row for a factor change, so two parallel removals cannot both pass the last-factor check. */
    static void lockTx(JdbcClient db, UUID id) {
        Sql.on(db, "SELECT 1 FROM staff WHERE id = $1 AND active FOR UPDATE", id).query(Integer.class).optional().orElseThrow(ApiError::unauthorized);
    }

    /** The passkey relying party: the host the console was loaded from (Caddy keeps Host), http allowed only on a dev server. */
    static WebAuthn.Origin origin(HttpServletRequest req, Config cfg) {
        return new WebAuthn.Origin(req.getServerName().toLowerCase(Locale.ROOT), cfg.devMode());
    }

    // ------------------------------------------------------------------ TOTP

    /** Starts (or restarts) a TOTP set-up: a fresh secret, kept encrypted until the first code confirms it. 409 when one is on. */
    static Map<String, Object> startTotp(JdbcClient db, Config cfg, UUID id, String issuer) {
        byte[] secret = Totp.newSecret();
        String enc = Crypto.encrypt(cfg.dataKey(), Crypto.Aad.STAFF_TOTP, Totp.encodeSecret(secret));
        String email = Sql.on(db, "SELECT email FROM staff WHERE id = $1 AND active", id).query(String.class).optional().orElseThrow(ApiError::unauthorized);
        int saved = Sql.on(db, """
                INSERT INTO staff_totp (staff_id, secret) VALUES ($1, $2)
                ON CONFLICT (staff_id) DO UPDATE SET secret = EXCLUDED.secret, last_step = NULL, created_at = now() WHERE staff_totp.enabled_at IS NULL""",
                id, enc).update();
        if (saved == 0) throw ApiError.conflict("totp_already_enabled");
        return Json.obj("secret", Totp.encodeSecret(secret), "otpauth_uri", Totp.otpauthUri(issuer, email, secret));
    }

    /**
     * A code against the enabled secret ({@code pending} false) or the unconfirmed one (true). Each 30 s step is
     * accepted once, atomically, so a seen code cannot be replayed.
     */
    static boolean checkTotp(JdbcClient db, Config cfg, UUID id, String code, boolean pending) {
        if (code == null) return false;
        Optional<Object[]> row = Sql.on(db, """
                SELECT t.secret, t.last_step FROM staff_totp t JOIN staff s ON s.id = t.staff_id
                 WHERE t.staff_id = $1 AND s.active AND (t.enabled_at IS NULL) = $2""", id, pending)
                .query((rs, n) -> new Object[] {rs.getString(1), rs.getObject(2, Long.class)}).optional();
        if (row.isEmpty()) return false;
        Optional<byte[]> secret = Crypto.decrypt(cfg.dataKey(), Crypto.Aad.STAFF_TOTP, (String) row.get()[0]).flatMap(Totp::decodeSecret);
        if (secret.isEmpty()) return false;
        OptionalLong step = Totp.verify(secret.get(), RustStr.trim(code).replace(" ", ""), Instant.now().getEpochSecond(), Optional.ofNullable((Long) row.get()[1]));
        if (step.isEmpty()) return false;
        return Sql.on(db, "UPDATE staff_totp SET last_step = $2 WHERE staff_id = $1 AND (last_step IS NULL OR last_step < $2)", id, step.getAsLong())
                .update() == 1;
    }

    /** Turns the confirmed secret on; returns fresh recovery codes when the staff member had none left. */
    static List<String> enableTotp(JdbcClient db, UUID id) {
        Sql.on(db, "UPDATE staff_totp SET enabled_at = now() WHERE staff_id = $1 AND enabled_at IS NULL", id).update();
        return codesIfNone(db, id);
    }

    static void disableTotp(JdbcClient db, UUID id) {
        Sql.on(db, "DELETE FROM staff_totp WHERE staff_id = $1", id).update();
    }

    // ------------------------------------------------------------------ recovery codes

    /** Replaces every recovery code; only hashes are stored, the codes are shown once. */
    static List<String> newRecoveryCodes(JdbcClient db, UUID id) {
        Sql.on(db, "DELETE FROM staff_mfa_recovery_codes WHERE staff_id = $1", id).update();
        List<String> codes = new ArrayList<>();
        for (int i = 0; i < RECOVERY_CODES; i++) {
            String code = Owner.newCode();
            Sql.on(db, "INSERT INTO staff_mfa_recovery_codes (staff_id, code_hash) VALUES ($1, $2)", id, Owner.codeHash(code)).update();
            codes.add(code);
        }
        return codes;
    }

    static List<String> codesIfNone(JdbcClient db, UUID id) {
        return factors(db, id).recoveryLeft() == 0 ? newRecoveryCodes(db, id) : List.of();
    }

    /** Spends one unused recovery code (case, spaces and dashes ignored). */
    static boolean useRecoveryCode(JdbcClient db, UUID id, String code) {
        if (code == null || Codec.utf8(code).length > MAX_PROOF_BYTES) return false;
        return Sql.on(db, "UPDATE staff_mfa_recovery_codes SET used_at = now() WHERE staff_id = $1 AND code_hash = $2 AND used_at IS NULL",
                id, Owner.codeHash(code)).update() > 0;
    }

    // ------------------------------------------------------------------ passkeys

    private static Map<String, Object> newChallenge(JdbcClient db, UUID id, String purpose, String rpId) {
        Sql.on(db, "DELETE FROM staff_mfa_challenges WHERE expires_at < now()").update();
        UUID challengeId = RequestId.uuidV7();
        String challenge = Codec.b64url(Codec.random(WebAuthn.CHALLENGE_BYTES));
        Sql.on(db, "INSERT INTO staff_mfa_challenges (id, staff_id, purpose, challenge, rp_id, expires_at) VALUES ($1, $2, $3, $4, $5, now() + make_interval(mins => $6))",
                challengeId, id, purpose, challenge, rpId, CHALLENGE_TTL_MIN).update();
        return Json.obj("challenge_id", challengeId.toString(), "challenge", challenge);
    }

    /** The challenge, deleted as it is read: each one answers one ceremony. */
    private static Optional<String> takeChallenge(JdbcClient db, UUID id, String challengeId, String purpose, String rpId) {
        Optional<UUID> cid = challengeId == null ? Optional.empty() : malkkeum.api.security.Auth.parseUuid(challengeId);
        if (cid.isEmpty()) return Optional.empty();
        return Sql.on(db, "DELETE FROM staff_mfa_challenges WHERE id = $1 AND staff_id = $2 AND purpose = $3 AND rp_id = $4 AND expires_at > now() RETURNING challenge",
                cid.get(), id, purpose, rpId).query(String.class).optional();
    }

    private static List<Object> credentials(JdbcClient db, UUID id, String rpId) {
        return Sql.on(db, "SELECT credential_id, transports FROM staff_passkeys WHERE staff_id = $1 AND rp_id = $2 ORDER BY created_at", id, rpId)
                .query((rs, n) -> (Object) Json.obj("type", "public-key", "id", rs.getString(1),
                        "transports", List.of((String[]) rs.getArray(2).getArray()))).list();
    }

    /** {@code navigator.credentials.create} options for the caller (the console turns the base64url fields into bytes). */
    static Map<String, Object> creationOptions(JdbcClient db, WebAuthn.Origin o, UUID id) {
        Object[] who = Sql.on(db, "SELECT email, name FROM staff WHERE id = $1 AND active", id)
                .query((rs, n) -> new Object[] {rs.getString(1), rs.getString(2)}).optional().orElseThrow(ApiError::unauthorized);
        Map<String, Object> c = newChallenge(db, id, "register", o.rpId());
        List<Object> params = new ArrayList<>();
        for (int alg : WebAuthn.ALGORITHMS) params.add(Json.obj("type", "public-key", "alg", alg));
        ByteBuffer user = ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits());
        return Json.obj("challenge_id", c.get("challenge_id"), "public_key", Json.obj(
                "challenge", c.get("challenge"),
                "rp", Json.obj("id", o.rpId(), "name", o.rpId()),
                "user", Json.obj("id", Codec.b64url(user.array()), "name", who[0], "displayName", who[1] == null ? who[0] : who[1]),
                "pubKeyCredParams", params,
                "timeout", PASSKEY_TIMEOUT_MS,
                "attestation", "none",
                "authenticatorSelection", Json.obj("residentKey", "preferred", "userVerification", "required"),
                "excludeCredentials", credentials(db, id, o.rpId())));
    }

    /** {@code navigator.credentials.get} options for sign-in or step-up; 409 passkey_none when no passkey is on this host. */
    static Map<String, Object> requestOptions(JdbcClient db, WebAuthn.Origin o, UUID id, String purpose) {
        List<Object> allow = credentials(db, id, o.rpId());
        if (allow.isEmpty()) throw ApiError.conflict("passkey_none");
        Map<String, Object> c = newChallenge(db, id, purpose, o.rpId());
        return Json.obj("challenge_id", c.get("challenge_id"), "public_key", Json.obj(
                "challenge", c.get("challenge"), "rpId", o.rpId(), "timeout", PASSKEY_TIMEOUT_MS,
                "userVerification", "required", "allowCredentials", allow));
    }

    private static byte[] b64(String s) {
        if (s == null || s.length() > MAX_PROOF_BYTES) throw ApiError.badRequest("passkey_invalid");
        return Codec.unb64url(s).orElseThrow(() -> ApiError.badRequest("passkey_invalid"));
    }

    private record Stored(UUID id, String publicKey, int alg, long signCount) {}

    /** An assertion for {@code purpose} ("login" or "stepup"): challenge spent, signature checked, counter moved forward. */
    static boolean checkPasskey(JdbcClient db, WebAuthn.Origin o, UUID id, String purpose, PasskeyProof p) {
        if (p == null) return false;
        Optional<String> challenge = takeChallenge(db, id, p.challengeId(), purpose, o.rpId());
        if (challenge.isEmpty() || p.credentialId() == null) return false;
        Optional<Stored> key = Sql.on(db, "SELECT id, public_key, algorithm, sign_count FROM staff_passkeys WHERE staff_id = $1 AND credential_id = $2 AND rp_id = $3",
                id, p.credentialId(), o.rpId()).query((rs, n) -> new Stored(rs.getObject(1, UUID.class), rs.getString(2), rs.getInt(3), rs.getLong(4))).optional();
        if (key.isEmpty()) return false;
        long next;
        try {
            next = WebAuthn.verifyAssertion(o, challenge.get(), b64(p.clientDataJson()), b64(p.authenticatorData()), b64(p.signature()),
                    b64(key.get().publicKey()), key.get().alg());
        } catch (ApiError e) {
            return false;
        }
        if (!WebAuthn.counterOk(key.get().signCount(), next)) {
            malkkeum.api.core.Ops.audit(db, "staff", id, "staff.passkey_counter", key.get().id().toString(), Json.obj("stored", key.get().signCount(), "seen", next));
            return false;
        }
        return Sql.on(db, "UPDATE staff_passkeys SET sign_count = $2, last_used_at = now() WHERE id = $1 AND (sign_count < $2 OR (sign_count = 0 AND $2 = 0))",
                key.get().id(), next).update() == 1;
    }

    /** Saves a verified new passkey; 409 passkey_exists for a credential already on file. */
    static Map<String, Object> register(JdbcClient db, WebAuthn.Origin o, UUID id, PasskeyRegistration r) {
        if (r.publicKeyAlgorithm() == null) throw ApiError.badRequest("passkey_invalid");
        String challenge = takeChallenge(db, id, r.challengeId(), "register", o.rpId()).orElseThrow(() -> ApiError.badRequest("passkey_challenge_expired"));
        byte[] credentialId = b64(r.credentialId());
        byte[] spki = b64(r.publicKey());
        long count = WebAuthn.verifyRegistration(o, challenge, b64(r.clientDataJson()), b64(r.authenticatorData()), credentialId, spki, r.publicKeyAlgorithm());
        String name = r.name() == null || RustStr.trim(r.name()).isEmpty() ? "Passkey" : RustStr.trim(r.name());
        if (name.codePointCount(0, name.length()) > MAX_PASSKEY_NAME) throw ApiError.badRequest("passkey_name_too_long");
        List<String> transports = r.transports() == null ? List.of() : r.transports().stream().filter(t -> t != null && t.matches("[a-z-]{1,20}")).limit(8).toList();
        try {
            UUID pk = Sql.on(db, """
                    INSERT INTO staff_passkeys (staff_id, rp_id, credential_id, public_key, algorithm, sign_count, transports, name)
                    VALUES ($1, $2, $3, $4, $5, $6, $7, $8) RETURNING id""",
                    id, o.rpId(), Codec.b64url(credentialId), Codec.b64url(spki), r.publicKeyAlgorithm(), count,
                    new org.springframework.jdbc.support.SqlArrayValue("text", transports.toArray()), name).query(UUID.class).single();
            return Json.obj("id", pk.toString(), "name", name);
        } catch (DuplicateKeyException e) {
            throw ApiError.conflict("passkey_exists");
        }
    }

    static List<Object> passkeys(JdbcClient db, UUID id) {
        return Sql.on(db, "SELECT id, name, rp_id, created_at, last_used_at FROM staff_passkeys WHERE staff_id = $1 ORDER BY created_at", id)
                .query((rs, n) -> (Object) Json.obj("id", rs.getObject(1, UUID.class).toString(), "name", rs.getString(2), "host", rs.getString(3),
                        "created_at", rs.getObject(4, java.time.OffsetDateTime.class).toInstant().toString(),
                        "last_used_at", Optional.ofNullable(rs.getObject(5, java.time.OffsetDateTime.class)).map(t -> t.toInstant().toString()).orElse(null)))
                .list();
    }

    /** {@link #origin}, plus the console apps' Android signing keys while feature.native_passkeys is on (M5.1). */
    static WebAuthn.Origin nativeOrigin(JdbcClient db, HttpServletRequest req, Config cfg) {
        WebAuthn.Origin o = origin(req, cfg);
        return new WebAuthn.Origin(o.rpId(), o.allowHttp(), AppLinks.consoleApkKeyHashes(db, cfg));
    }

    // ------------------------------------------------------------------ proofs and resets

    /**
     * One proof of a factor: a TOTP code, a passkey assertion or (sign-in only) a recovery code. Exactly one must be
     * given (400 mfa_proof_required).
     */
    static boolean check(JdbcClient db, Config cfg, HttpServletRequest req, UUID id, String purpose, String code, String recovery, PasskeyProof passkey) {
        int given = (code != null ? 1 : 0) + (recovery != null ? 1 : 0) + (passkey != null ? 1 : 0);
        if (given != 1) throw ApiError.badRequest("mfa_proof_required");
        if (code != null) return Codec.utf8(code).length <= MAX_PROOF_BYTES && checkTotp(db, cfg, id, code, false);
        if (recovery != null) return useRecoveryCode(db, id, recovery);
        return checkPasskey(db, nativeOrigin(db, req, cfg), id, purpose, passkey);
    }

    /** Every factor of a staff member goes; call inside the caller's transaction. */
    static void clearTx(JdbcClient tx, UUID id) {
        disableTotp(tx, id);
        Sql.on(tx, "DELETE FROM staff_passkeys WHERE staff_id = $1", id).update();
        Sql.on(tx, "DELETE FROM staff_mfa_recovery_codes WHERE staff_id = $1", id).update();
        Sql.on(tx, "DELETE FROM staff_mfa_challenges WHERE staff_id = $1", id).update();
    }
}
