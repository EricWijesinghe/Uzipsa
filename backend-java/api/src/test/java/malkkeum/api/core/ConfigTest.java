package malkkeum.api.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Ports of the config.rs unit tests plus the from_env rules the Rust tests cover elsewhere. */
class ConfigTest {
    private static Map<String, String> base() {
        Map<String, String> m = new HashMap<>();
        m.put("DATABASE_URL", "postgres://u:p@localhost:5433/cleaning");
        m.put("JWT_SECRET", "x".repeat(32));
        m.put("DATA_KEY", "07".repeat(32));
        return m;
    }

    private static Config load(Map<String, String> env) throws Config.ConfigError { return Config.from(env::get); }

    private static String error(Map<String, String> env) {
        return assertThrows(Config.ConfigError.class, () -> load(env)).getMessage();
    }

    @Test
    void onlyLoopbackAndPrivateNetworksCountAsLocal() {
        for (String ok : List.of("http://127.0.0.1:8080", "http://localhost:8080", "http://10.0.2.2:8080", "http://192.168.0.5:8080", "http://172.25.243.168:8080")) {
            assertTrue(Config.isPrivateUrl(ok), ok);
        }
        for (String bad : List.of("https://malkkeum.kr", "http://172.32.0.1", "http://8.8.8.8", "https://192.168.evil.com", "http://localhost.evil.com")) {
            assertFalse(Config.isPrivateUrl(bad), bad);
        }
    }

    @Test
    void fingerprintsAreNormalisedAndChecked() throws Exception {
        String good = String.join(":", java.util.Collections.nCopies(32, "ab"));
        assertEquals(List.of(good.toUpperCase()), Config.certFingerprints("K", List.of(good)));
        assertThrows(Config.ConfigError.class, () -> Config.certFingerprints("K", List.of("AB:CD")));
        assertThrows(Config.ConfigError.class, () -> Config.certFingerprints("K", List.of(good.replaceFirst("ab", "zz"))));
        assertTrue(Config.certFingerprints("K", List.of()).isEmpty());
    }

    @Test
    void anOldStaffMfaSwitchIsIgnoredAndOtpKeysPutThePepperFirst() throws Exception {
        Map<String, String> env = base();
        env.put("STAFF_MFA_REQUIRED", "0"); // installs whose .env still sets it keep booting, even outside dev mode
        Config c = load(env);
        assertEquals(1, c.otpKeys().size());
        assertArrayEquals(c.jwtSecret(), c.otpKey(), "without a pepper the JWT secret is the key");
        env.put("OTP_PEPPER", "otp-pepper-otp-pepper-otp-pepper-0000");
        Config p = load(env);
        assertArrayEquals("otp-pepper-otp-pepper-otp-pepper-0000".getBytes(java.nio.charset.StandardCharsets.UTF_8), p.otpKey());
        assertEquals(2, p.otpKeys().size());
        assertArrayEquals(p.jwtSecret(), p.otpKeys().get(1), "codes hashed before the pepper still verify");
    }

    @Test
    void teamIdIsTenAlphanumerics() throws Exception {
        assertEquals(Optional.of("ABCDE12345"), Config.teamId(Optional.of("ABCDE12345")));
        assertEquals(Optional.empty(), Config.teamId(Optional.empty()));
        assertThrows(Config.ConfigError.class, () -> Config.teamId(Optional.of("short")));
        assertThrows(Config.ConfigError.class, () -> Config.teamId(Optional.of("ABCDE-1234")));
    }

    @Test
    void defaultsMatchRust() throws Exception {
        Config c = load(base());
        assertEquals("127.0.0.1", c.bind().getAddress().getHostAddress());
        assertEquals(8080, c.bind().getPort());
        assertEquals("http://127.0.0.1:8080", c.publicBaseUrl());
        assertFalse(c.devMode());
        assertEquals(20, c.rateAuthPerMin());
        assertEquals(300, c.rateGeneralPerMin());
        assertEquals(60, c.reconcileIntervalSecs());
        assertEquals(new Config.DbSettings(20, 30_000, 60_000, 500), c.db());
        assertEquals(30, c.uploadOrphanDays());
        assertEquals(new Config.DbSettings(1, 0, 60_000, 500), c.db().forMigrations());
    }

    @Test
    void requiredVariablesAndSecretLengths() {
        Map<String, String> env = base();
        env.remove("DATA_KEY");
        assertEquals("missing env var DATA_KEY", error(env));
        env = base();
        env.put("JWT_SECRET", "short");
        assertEquals("invalid env var JWT_SECRET: needs at least 32 bytes", error(env));
        env = base();
        env.put("DATA_KEY", "07".repeat(31));
        assertEquals("invalid env var DATA_KEY: must be 64 hex chars", error(env));
        env = base();
        env.put("OTP_PEPPER", "p");
        assertEquals("invalid env var OTP_PEPPER: needs at least 32 bytes", error(env));
    }

    @Test
    void numbersParseTrimmedAndRespectMinimums() throws Exception {
        Map<String, String> env = base();
        env.put("RATE_LIMIT_AUTH_PER_MIN", " 1000 ");
        env.put("RECONCILE_INTERVAL_SECS", "");
        Config c = load(env);
        assertEquals(1000, c.rateAuthPerMin());
        assertEquals(60, c.reconcileIntervalSecs(), "empty means unset");
        env.put("RECONCILE_INTERVAL_SECS", "5");
        assertEquals("invalid env var RECONCILE_INTERVAL_SECS: must be at least 10", error(env));
        env.put("RECONCILE_INTERVAL_SECS", "-5");
        assertEquals("invalid env var RECONCILE_INTERVAL_SECS: not a number: -5", error(env));
        env.remove("RECONCILE_INTERVAL_SECS");
        env.put("RATE_LIMIT_AUTH_PER_MIN", "4294967296");
        assertEquals("invalid env var RATE_LIMIT_AUTH_PER_MIN: not a number: 4294967296", error(env), "u32 overflow");
    }

    @Test
    void devModeRefusesPublicBaseUrl() throws Exception {
        Map<String, String> env = base();
        env.put("DEV_MODE", "1");
        env.put("PUBLIC_BASE_URL", "https://example.com");
        assertEquals("invalid env var DEV_MODE: refusing to run dev mode with a public PUBLIC_BASE_URL", error(env));
        env.put("PUBLIC_BASE_URL", "http://192.168.0.5:8080");
        assertTrue(load(env).devMode());
    }

    @Test
    void bindAddressIsAnIpSocketAddress() throws Exception {
        Map<String, String> env = base();
        env.put("BIND_ADDR", "0.0.0.0:8080");
        assertEquals(8080, load(env).bind().getPort());
        env.put("BIND_ADDR", "[::]:9000");
        assertEquals(9000, load(env).bind().getPort());
        env.put("BIND_ADDR", "localhost:8080");
        assertEquals("invalid env var BIND_ADDR: localhost:8080", error(env));
    }

    @Test
    void pairedProviderSettings() {
        Map<String, String> env = base();
        env.put("SOLAPI_API_KEY", "k");
        assertEquals("invalid env var SOLAPI_API_KEY: set SOLAPI_API_KEY and SOLAPI_API_SECRET together", error(env));
        env.put("SOLAPI_API_SECRET", "s");
        assertEquals("missing env var SMS_SENDER", error(env));
        env = base();
        env.put("PORTONE_WEBHOOK_SECRET", "nope");
        assertEquals("invalid env var PORTONE_WEBHOOK_SECRET: must start with whsec_", error(env));
        env = base();
        env.put("BACKUP_S3_BUCKET", "my-bucket");
        assertEquals("missing env var BACKUP_S3_REGION", error(env));
        env.put("BACKUP_S3_REGION", "ap-northeast-2");
        env.put("BACKUP_S3_BUCKET", "My_Bucket");
        assertEquals("invalid env var BACKUP_S3_BUCKET: not an S3 bucket name and AWS region", error(env));
    }

    @Test
    void setupCodeIsNormalised() throws Exception {
        Map<String, String> env = base();
        env.put("SETUP_CODE", " abcd-ef gh ");
        env.put("SETUP_CODE_AT", "1700000000");
        Config c = load(env);
        assertEquals(Optional.of("ABCDEFGH"), c.setupCode());
        assertEquals(Optional.of(1_700_000_000L), c.setupCodeAt());
        env.put("SETUP_CODE_AT", "soon");
        assertEquals("invalid env var SETUP_CODE_AT: not a number: soon", error(env));
    }
}
