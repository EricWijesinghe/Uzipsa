package malkkeum.api.security;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.Sql;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Owner gates and one-time codes. Every owner-only request carries a fresh TOTP in {@code X-Owner-Totp}; that step is
 * burnt like a sign-in code. The owner flag is read live, never from the token. rust: owner.rs (the axum extractors
 * and {@code api owner-reset} land with the routes and the CLI).
 */
public final class Owner {
    public static final String OWNER_TOTP_HEADER = "x-owner-totp";
    public static final int RECOVERY_CODE_COUNT = 10;
    /** One-time reset codes live one hour ({@code api owner-reset}). */
    public static final int RESET_CODE_TTL_MIN = 60;
    private static final int RECOVERY_CODE_BYTES = 10;
    private static final int GROUP = 4;
    private static final String OWNER_KIND = "owner";

    private final JdbcClient db;
    private final Config cfg;
    private final Lockout lockout;

    public Owner(JdbcClient db, Config cfg, Lockout lockout) {
        this.db = db;
        this.cfg = cfg;
        this.lockout = lockout;
    }

    /** Live owner flag of an active staff row. */
    public boolean isOwner(UUID staff) {
        return Sql.on(db, "SELECT is_owner FROM staff WHERE id = $1 AND active", staff).query(Boolean.class).optional().orElse(false);
    }

    /** The TOTP sent with an owner request (trimmed). Missing or blank is 400 totp_required; a 401 would read as an expired session. */
    public static String ownerCode(String header) {
        return RateLimit.headerText(header).map(RustStr::trim).filter(v -> !v.isEmpty()).orElseThrow(() -> ApiError.badRequest("totp_required"));
    }

    /** Owner gate that validates first: checks the live flag and the request's TOTP without spending the step. */
    public long checkOwner(Auth.Caller caller, String ownerTotpHeader, Ip ip, boolean requireConfirmed) {
        if (caller.role() != Auth.Role.STAFF_ADMIN || !isOwner(caller.id())) throw ApiError.forbidden();
        return checkTotp(caller.id(), ownerCode(ownerTotpHeader), ip, requireConfirmed);
    }

    /** Owner gate that spends the request's TOTP at once. */
    public void verifyOwner(Auth.Caller caller, String ownerTotpHeader, Ip ip, boolean requireConfirmed) {
        burnTotp(caller.id(), ip, checkOwner(caller, ownerTotpHeader, ip, requireConfirmed));
    }

    private record TotpRow(String secret, Long lastStep, boolean enrolled, boolean confirmed) {}

    /** Checks a TOTP for {@code staff} without spending it. A valid code whose step was already spent is 409 totp_reused. */
    public long checkTotp(UUID staff, String code, Ip ip, boolean requireConfirmed) {
        List<Lockout.Key> keys = Lockout.keys(OWNER_KIND, ip, staff.toString());
        lockout.delay(keys);
        lockout.check(keys);
        TotpRow row = Sql.on(db, """
                SELECT totp_secret, totp_last_step, totp_enabled_at IS NOT NULL, recovery_confirmed_at IS NOT NULL
                         FROM staff WHERE id = $1 AND active""", staff)
                .query((rs, n) -> new TotpRow(rs.getString(1), rs.getObject(2, Long.class), rs.getBoolean(3), rs.getBoolean(4)))
                .optional().orElseThrow(ApiError::unauthorized);
        if (!row.enrolled()) throw ApiError.conflict("second_factor_required");
        if (requireConfirmed && !row.confirmed()) throw ApiError.conflict("recovery_unconfirmed");
        byte[] secret = Optional.ofNullable(row.secret()).flatMap(enc -> Crypto.decrypt(cfg.dataKey(), Crypto.Aad.STAFF_TOTP, enc))
                .flatMap(Totp::decodeSecret).orElseThrow(ApiError::unauthorized);
        OptionalLong step = Totp.verify(secret, RustStr.trim(code), Instant.now().getEpochSecond(), Optional.empty());
        if (step.isEmpty()) {
            lockout.failure(keys);
            throw ApiError.badRequest("totp_invalid");
        }
        if (row.lastStep() != null && step.getAsLong() <= row.lastStep()) throw ApiError.conflict("totp_reused");
        return step.getAsLong();
    }

    /** Spends a step checked by checkTotp. Atomic: two parallel requests with one code cannot both pass. */
    public void burnTotp(UUID staff, Ip ip, long step) {
        int burnt = Sql.on(db, "UPDATE staff SET totp_last_step = $2 WHERE id = $1 AND (totp_last_step IS NULL OR totp_last_step < $2)", staff, step).update();
        if (burnt != 1) throw ApiError.conflict("totp_reused");
        lockout.success(Lockout.keys(OWNER_KIND, ip, staff.toString()));
    }

    /** Counts a failed owner action (a wrong current password) against the owner lockout. */
    public void recordFailure(UUID staff, Ip ip) { lockout.failure(Lockout.keys(OWNER_KIND, ip, staff.toString())); }

    /** Checks and spends a TOTP for {@code staff} in one step. */
    public void verifyTotp(UUID staff, String code, Ip ip, boolean requireConfirmed) { burnTotp(staff, ip, checkTotp(staff, code, ip, requireConfirmed)); }

    /** Ends every session of a staff member; call inside the caller's transaction. */
    public static void endSessionsTx(JdbcClient tx, UUID staff) {
        Sql.on(tx, "DELETE FROM realtime_tickets WHERE subject = $1", staff).update();
        Sql.on(tx, "UPDATE staff SET session_epoch = session_epoch + 1 WHERE id = $1", staff).update();
        Sql.on(tx, "UPDATE refresh_tokens SET revoked_at = now() WHERE subject = $1 AND revoked_at IS NULL", staff).update();
    }

    /** Inserts a fresh set of recovery codes (only hashes are stored) and returns them once; call inside a transaction. */
    public static List<String> insertRecoveryCodes(JdbcClient tx, UUID staff) {
        List<String> codes = new ArrayList<>();
        for (int i = 0; i < RECOVERY_CODE_COUNT; i++) codes.add(newCode());
        for (String code : codes) Sql.on(tx, "INSERT INTO staff_recovery_codes (staff_id, code_hash) VALUES ($1, $2)", staff, codeHash(code)).update();
        return codes;
    }

    /** Random code shown once, grouped for reading: XXXX-XXXX-XXXX-XXXX. */
    public static String newCode() {
        String raw = Codec.base32(Codec.random(RECOVERY_CODE_BYTES));
        List<String> groups = new ArrayList<>();
        for (int i = 0; i < raw.length(); i += GROUP) groups.add(raw.substring(i, Math.min(raw.length(), i + GROUP)));
        return String.join("-", groups);
    }

    /** Input form does not matter: case, spaces and dashes are ignored. */
    public static String normalizeCode(String code) {
        StringBuilder out = new StringBuilder();
        for (char c : code.toCharArray()) if (RustStr.isAsciiAlphanumeric(c)) out.append(Character.toUpperCase(c));
        return out.toString();
    }

    /** Stored form of a code: SHA-256 of its normalised text. */
    public static String codeHash(String code) { return Codec.sha256Hex(Codec.utf8(normalizeCode(code))); }

    /** Masks a Korean mobile number for display: 010-****-5678. */
    public static String maskPhone(String digits) {
        if (Codec.utf8(digits).length < 10 || !digits.chars().allMatch(c -> c < 0x80)) return "***";
        return digits.substring(0, 3) + "-****-" + digits.substring(digits.length() - 4);
    }

    /** Issues the one-time reset code for the owner. Earlier unused codes are voided. Only the hash is stored. */
    public static String issueResetCode(JdbcClient db, TransactionTemplate tx, UUID staff) {
        String code = newCode();
        tx.executeWithoutResult(s -> {
            Sql.on(db, "UPDATE owner_reset_codes SET used_at = now() WHERE staff_id = $1 AND used_at IS NULL", staff).update();
            Sql.on(db, "INSERT INTO owner_reset_codes (staff_id, code_hash, expires_at) VALUES ($1, $2, now() + make_interval(mins => $3))",
                    staff, codeHash(code), RESET_CODE_TTL_MIN).update();
        });
        return code;
    }
}
