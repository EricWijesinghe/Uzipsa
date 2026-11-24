package malkkeum.api.routes;

import java.sql.SQLException;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Codec;
import org.postgresql.util.PGobject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * First-run setup code. rust: routes/setup.rs (random_code, setup_code_expired, parse_setup_code, choose_setup_code,
 * ensure_setup_code, check_setup_code). The setup routes and the startup call (after seed) land with phase 6.
 */
public final class Setup {
    private static final Logger LOG = LoggerFactory.getLogger(Setup.class);
    static final int SETUP_CODE_LEN = 12;
    /** No 0/O/1/I/L: the code is read off a screen and typed by hand. */
    static final String SETUP_ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ";
    static final String SETUP_CODE_KEY = "setup_code";
    /** The installer's code works for seven days after it is issued. */
    static final long SETUP_CODE_TTL_SECS = 7L * 24 * 60 * 60;
    /** A real staff account: one that can sign in, or the owner; rows `demo load` added do not count. */
    static final String REAL_STAFF_EXISTS = "SELECT EXISTS (SELECT 1 FROM staff s WHERE (s.active OR s.is_owner) "
            + "AND NOT EXISTS (SELECT 1 FROM demo_rows d WHERE d.tbl = 'staff' AND d.row_key = s.id::text))";

    private Setup() {}

    public record SetupCode(String code, Optional<Long> issuedAt) {}

    static String randomCode() {
        StringBuilder out = new StringBuilder(SETUP_CODE_LEN);
        for (int i = 0; i < SETUP_CODE_LEN; i++) out.append(SETUP_ALPHABET.charAt(Codec.below(SETUP_ALPHABET.length())));
        return out.toString();
    }

    /** A code with no issue time counts as expired, so a row written before expiry existed cannot be used. */
    static boolean setupCodeExpired(Optional<Long> issuedAt, long now) { return issuedAt.map(at -> now - at > SETUP_CODE_TTL_SECS).orElse(true); }

    /** The code and issue time from the stored settings value (SerdeJson form), if it has a string code. */
    static Optional<SetupCode> parseSetupCode(Optional<Object> saved) {
        if (saved.isEmpty() || !(saved.get() instanceof Map<?, ?> m) || !(m.get("code") instanceof String code)) return Optional.empty();
        return Optional.of(new SetupCode(code, m.get("at") instanceof Long at ? Optional.of(at) : Optional.empty()));
    }

    static Optional<SetupCode> savedSetupCode(JdbcClient db) {
        Optional<Object> saved = Sql.on(db, "SELECT value FROM settings WHERE key = $1", SETUP_CODE_KEY).query(String.class).optional().map(SerdeJson::parse);
        return parseSetupCode(saved);
    }

    /** The installer's code wins (issued at issuedAt, or when first stored); otherwise the stored code until it expires. */
    static SetupCode chooseSetupCode(Optional<String> fromEnv, Optional<Long> issuedAt, Optional<SetupCode> saved, long now) {
        if (fromEnv.isPresent()) {
            Optional<Long> storedAt = saved.filter(s -> s.code().equals(fromEnv.get())).flatMap(SetupCode::issuedAt);
            return new SetupCode(fromEnv.get(), Optional.of(issuedAt.or(() -> storedAt).orElse(now)));
        }
        if (saved.isPresent() && saved.get().issuedAt().isPresent() && !setupCodeExpired(saved.get().issuedAt(), now)) return saved.get();
        return new SetupCode(randomCode(), Optional.of(now));
    }

    /** On a fresh install (no real staff) makes sure a setup code exists and prints it to stdout for the installer. */
    public static void ensureSetupCode(JdbcClient db, Optional<String> fromEnv, Optional<Long> issuedAt) {
        if (Boolean.TRUE.equals(db.sql(REAL_STAFF_EXISTS).query(Boolean.class).single())) return;
        SetupCode c = chooseSetupCode(fromEnv, issuedAt, savedSetupCode(db), Instant.now().getEpochSecond());
        Map<String, Object> value = new TreeMap<>();
        value.put("code", c.code());
        value.put("at", c.issuedAt().orElseThrow());
        Sql.on(db, "INSERT INTO settings (key, value) VALUES ($1, $2) ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value, updated_at = now()",
                SETUP_CODE_KEY, jsonb(SerdeJson.write(value))).update();
        // Printed to stdout, not the structured log, so the code never lands in log shipping or search.
        System.out.println("first-run setup: open the console and enter setup code " + c.code());
        LOG.warn("first-run setup code issued; read it from the startup output");
    }

    static PGobject jsonb(String text) {
        PGobject o = new PGobject();
        o.setType("jsonb");
        try {
            o.setValue(text);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        return o;
    }

    /** A wrong code is 403; the right code past its seven days is 410 setup_code_expired. Constant-time compare. */
    static void checkSetupCode(String expected, Optional<Long> issuedAt, String given, long now) {
        boolean matches = !expected.isEmpty() && Codec.ctEq(Codec.utf8(given), Codec.utf8(expected));
        if (!matches) throw ApiError.forbidden();
        if (setupCodeExpired(issuedAt, now)) throw ApiError.setupCodeExpired();
    }
}
