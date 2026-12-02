package malkkeum.api.core;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.interfaces.ECPrivateKey;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Runtime configuration, read once from the environment and validated at startup.
 * rust: config.rs::Config::from_env (same names, defaults, minimums and error texts).
 */
public record Config(
        String databaseUrl,
        InetSocketAddress bind,
        byte[] jwtSecret,
        Optional<byte[]> jwtPreviousSecret,
        Optional<byte[]> otpPepper,
        byte[] dataKey,
        Path uploadDir,
        Path hostJobsDir,
        String publicBaseUrl,
        boolean devMode,
        List<String> allowedOrigins,
        Optional<SeedAdmin> seedAdmin,
        Optional<String> setupCode,
        Optional<Long> setupCodeAt,
        Optional<String> kakaoAppId,
        Optional<String> kakaoAdminKey,
        List<String> googleClientIds,
        List<String> appleClientIds,
        PortOne portone,
        Optional<Solapi> solapi,
        Optional<Map<String, Object>> fcm,
        boolean trustedProxy,
        long rateAuthPerMin,
        long rateUploadPerMin,
        long rateGeneralPerMin,
        long uploadDailyQuota,
        long maxOpenQuoteRequests,
        long reviewReportThreshold,
        long maxThreadsPerDay,
        long reconcileIntervalSecs,
        long paymentDiffIntervalSecs,
        List<String> androidCertSha256,
        Optional<String> appleTeamId,
        Optional<AppleSignIn> appleSignin,
        long uploadOrphanDays,
        DbSettings db,
        Optional<String> metricsToken,
        Optional<S3Instance> instanceBackup,
        long noshowGraceMinutes,
        boolean consultFirst) {

    static final int MIN_SECRET_BYTES = 32;
    private static final int SHA256_BYTES = 32;
    private static final int TEAM_ID_LEN = 10;
    private static final long U32_MAX = 0xFFFF_FFFFL;
    private static final Pattern ALNUM = Pattern.compile("[A-Za-z0-9]*");

    public record SeedAdmin(String email, String password) {
        @Override public String toString() { return "SeedAdmin[email=" + email + "]"; }
    }

    public record PortOne(Optional<String> apiSecret, Optional<String> webhookSecret, Optional<String> storeId,
                          Map<String, Object> channelKeys, boolean cashReceipts) {
        @Override public String toString() { return "PortOne[storeId=" + storeId + "]"; }
    }

    public record Solapi(String apiKey, String apiSecret, String sender, Optional<String> pfId, Map<String, Object> templates) {
        @Override public String toString() { return "Solapi[sender=" + sender + "]"; }
    }

    public record AppleSignIn(String teamId, String keyId, String privateKey) {
        @Override public String toString() { return "AppleSignIn[teamId=" + teamId + ", keyId=" + keyId + "]"; }
    }

    public record S3Instance(String bucket, String region) {}

    public record DbSettings(long maxConnections, long statementTimeoutMs, long idleTxTimeoutMs, long slowQueryMs) {
        /** Migrations get one connection without the statement timeout (index builds can be slow). */
        public DbSettings forMigrations() { return new DbSettings(1, 0, idleTxTimeoutMs, slowQueryMs); }
    }

    /** rust: config.rs::ConfigError. The message text matches the Rust Display output. */
    public static final class ConfigError extends Exception {
        private static final long serialVersionUID = 1L;
        ConfigError(String message) { super(message); }
        static ConfigError missing(String key) { return new ConfigError("missing env var " + key); }
        static ConfigError invalid(String key, String why) { return new ConfigError("invalid env var " + key + ": " + why); }
    }

    /** Key that hashes new sign-in codes: OTP_PEPPER, else the JWT secret. */
    public byte[] otpKey() { return otpPepper.orElse(jwtSecret); }

    /** Keys a stored code may have been hashed with: the pepper (when set), then the JWT secret (codes from before it). */
    public List<byte[]> otpKeys() { return otpPepper.map(p -> List.of(p, jwtSecret)).orElse(List.of(jwtSecret)); }

    @Override public String toString() { return "Config[bind=" + bind + ", publicBaseUrl=" + publicBaseUrl + ", devMode=" + devMode + "]"; }

    public static Config fromEnv() throws ConfigError { return from(System::getenv); }

    /** Same as {@link #fromEnv()} over any lookup, so tests do not need a real environment. */
    public static Config from(Function<String, String> env) throws ConfigError {
        Env e = new Env(env);
        byte[] jwtSecret = e.req("JWT_SECRET").getBytes(StandardCharsets.UTF_8);
        if (jwtSecret.length < MIN_SECRET_BYTES) throw ConfigError.invalid("JWT_SECRET", "needs at least 32 bytes");
        Optional<byte[]> jwtPrevious = e.rawNonEmpty("JWT_PREVIOUS_SECRET").map(s -> s.getBytes(StandardCharsets.UTF_8));
        Optional<byte[]> otpPepper = e.rawNonEmpty("OTP_PEPPER").map(s -> s.getBytes(StandardCharsets.UTF_8));
        if (otpPepper.isPresent() && otpPepper.get().length < MIN_SECRET_BYTES) throw ConfigError.invalid("OTP_PEPPER", "needs at least 32 bytes");
        if (jwtPrevious.isPresent() && jwtPrevious.get().length < MIN_SECRET_BYTES) throw ConfigError.invalid("JWT_PREVIOUS_SECRET", "needs at least 32 bytes");
        byte[] dataKey = dataKey(e.req("DATA_KEY"));
        String bindRaw = e.raw("BIND_ADDR").orElse("127.0.0.1:8080");
        Optional<SeedAdmin> seedAdmin = Optional.empty();
        Optional<String> seedEmail = e.raw("SEED_ADMIN_EMAIL");
        Optional<String> seedPassword = e.raw("SEED_ADMIN_PASSWORD");
        if (seedEmail.isPresent() && seedPassword.isPresent() && !seedEmail.get().isEmpty()
                && seedPassword.get().getBytes(StandardCharsets.UTF_8).length >= 12) {
            seedAdmin = Optional.of(new SeedAdmin(seedEmail.get(), seedPassword.get()));
        }
        String publicBaseUrl = e.raw("PUBLIC_BASE_URL").orElse("http://127.0.0.1:8080");
        boolean devMode = e.raw("DEV_MODE").map(v -> v.equals("1") || v.equals("true")).orElse(false);
        // Dev mode returns login codes in API responses: never allow it on a public address.
        if (devMode && !isPrivateUrl(publicBaseUrl)) {
            throw ConfigError.invalid("DEV_MODE", "refusing to run dev mode with a public PUBLIC_BASE_URL");
        }
        Optional<String> appleTeamId = teamId(e.opt("APPLE_TEAM_ID"));
        Optional<AppleSignIn> appleSignin = appleSignin(e, appleTeamId);
        String databaseUrl = e.req("DATABASE_URL");
        InetSocketAddress bind = parseSocketAddr(bindRaw).orElseThrow(() -> ConfigError.invalid("BIND_ADDR", bindRaw));
        List<String> origins = e.raw("ALLOWED_ORIGINS").map(Config::splitList).orElse(List.of());
        Optional<String> setupCode = e.opt("SETUP_CODE").map(c -> c.toUpperCase(Locale.ROOT).replace("-", "").replace(" ", ""));
        Optional<String> setupAtRaw = e.opt("SETUP_CODE_AT");
        Optional<Long> setupCodeAt = setupAtRaw.map(Config::parseI64);
        if (setupAtRaw.isPresent() && setupCodeAt.isEmpty()) throw ConfigError.invalid("SETUP_CODE_AT", "not a number: " + setupAtRaw.get());
        PortOne portone = portone(e);
        Optional<Solapi> solapi = solapi(e);
        Optional<Map<String, Object>> fcm = fcmAccount(e);
        boolean trustedProxy = e.flag("TRUSTED_PROXY");
        long rateAuth = e.number("RATE_LIMIT_AUTH_PER_MIN", 20, 1, U32_MAX);
        long rateUpload = e.number("RATE_LIMIT_UPLOAD_PER_MIN", 30, 1, U32_MAX);
        long rateGeneral = e.number("RATE_LIMIT_GENERAL_PER_MIN", 300, 1, U32_MAX);
        long uploadQuota = e.number("UPLOAD_DAILY_QUOTA", 100, 1, U32_MAX);
        long openQuotes = e.number("MAX_OPEN_QUOTE_REQUESTS", 3, 1, U32_MAX);
        long reportThreshold = e.number("REVIEW_REPORT_THRESHOLD", 3, 1, U32_MAX);
        long threadsPerDay = e.number("MAX_CHAT_THREADS_PER_DAY", 10, 1, U32_MAX);
        long reconcile = e.number("RECONCILE_INTERVAL_SECS", 60, 10, Long.MAX_VALUE);
        long paymentDiff = e.number("PAYMENT_DIFF_INTERVAL_SECS", 3600, 300, Long.MAX_VALUE);
        List<String> android = certFingerprints("ANDROID_CERT_SHA256", e.list("ANDROID_CERT_SHA256"));
        long orphanDays = e.number("UPLOAD_ORPHAN_DAYS", 30, 1, U32_MAX);
        DbSettings db = new DbSettings(
                e.number("DB_MAX_CONNECTIONS", 20, 1, U32_MAX),
                e.number("DB_STATEMENT_TIMEOUT_MS", 30_000, 0, Long.MAX_VALUE),
                e.number("DB_IDLE_TX_TIMEOUT_MS", 60_000, 1_000, Long.MAX_VALUE),
                e.number("DB_SLOW_QUERY_MS", 500, 1, Long.MAX_VALUE));
        Optional<String> metricsToken = e.opt("METRICS_TOKEN");
        if (metricsToken.isPresent() && metricsToken.get().getBytes(StandardCharsets.UTF_8).length < MIN_SECRET_BYTES) {
            throw ConfigError.invalid("METRICS_TOKEN", "needs at least 32 bytes");
        }
        Optional<S3Instance> backup = instanceBackup(e);
        long noshow = e.number("NOSHOW_GRACE_MINUTES", 30, 1, U32_MAX);
        // Seed for the consult_first setting: off unless set (and not 0/false); the console value wins. Uzipsa pays at booking.
        boolean consultFirst = e.raw("CONSULT_FIRST").map(v -> !(RustStr.trim(v).equals("0") || RustStr.trim(v).equals("false"))).orElse(false);
        return new Config(databaseUrl, bind, jwtSecret, jwtPrevious, otpPepper, dataKey,
                Path.of(e.raw("UPLOAD_DIR").orElse("./data/uploads")), Path.of(e.raw("HOST_JOBS_DIR").orElse("/jobs")),
                publicBaseUrl, devMode, origins, seedAdmin, setupCode, setupCodeAt,
                e.opt("KAKAO_APP_ID"), e.opt("KAKAO_ADMIN_KEY"), e.list("GOOGLE_CLIENT_IDS"), e.list("APPLE_CLIENT_IDS"),
                portone, solapi, fcm, trustedProxy, rateAuth, rateUpload, rateGeneral, uploadQuota, openQuotes,
                reportThreshold, threadsPerDay, reconcile, paymentDiff, android, appleTeamId, appleSignin,
                orphanDays, db, metricsToken, backup, noshow, consultFirst);
    }

    /** This config with another CORS and link-host list (domains startup adds the former domains). */
    public Config withAllowedOrigins(List<String> origins) {
        return new Config(databaseUrl, bind, jwtSecret, jwtPreviousSecret, otpPepper, dataKey, uploadDir, hostJobsDir, publicBaseUrl,
                devMode, List.copyOf(origins), seedAdmin, setupCode, setupCodeAt, kakaoAppId, kakaoAdminKey,
                googleClientIds, appleClientIds, portone, solapi, fcm, trustedProxy, rateAuthPerMin, rateUploadPerMin, rateGeneralPerMin,
                uploadDailyQuota, maxOpenQuoteRequests, reviewReportThreshold, maxThreadsPerDay, reconcileIntervalSecs,
                paymentDiffIntervalSecs, androidCertSha256, appleTeamId, appleSignin, uploadOrphanDays, db, metricsToken,
                instanceBackup, noshowGraceMinutes, consultFirst);
    }

    /** Env lookups with the Rust helper semantics: opt() trims and treats empty as unset; flag() is only 1/true. */
    private record Env(Function<String, String> get) {
        Optional<String> raw(String key) { return Optional.ofNullable(get.apply(key)); }
        Optional<String> rawNonEmpty(String key) { return raw(key).filter(s -> !s.isEmpty()); }
        String req(String key) throws ConfigError { return raw(key).orElseThrow(() -> ConfigError.missing(key)); }
        Optional<String> opt(String key) { return raw(key).map(String::strip).filter(s -> !s.isEmpty()); }
        boolean flag(String key) { return opt(key).map(v -> v.equals("1") || v.equals("true")).orElse(false); }
        List<String> list(String key) { return opt(key).map(Config::splitList).orElse(List.of()); }

        /** Unsigned integer with a default; values below min are refused. max is the Rust type's range (u32/u64). */
        long number(String key, long dflt, long min, long max) throws ConfigError {
            Optional<String> raw = opt(key);
            if (raw.isEmpty()) return dflt;
            long v;
            try {
                v = Long.parseUnsignedLong(raw.get());
                if (Long.compareUnsigned(v, max) > 0) throw new NumberFormatException();
            } catch (NumberFormatException ex) {
                throw ConfigError.invalid(key, "not a number: " + raw.get());
            }
            if (v < min) throw ConfigError.invalid(key, "must be at least " + min);
            return v;
        }
    }

    private static List<String> splitList(String v) {
        return Arrays.stream(v.split(",", -1)).map(String::strip).filter(s -> !s.isEmpty()).toList();
    }

    private static Long parseI64(String v) {
        try { return Long.parseLong(v); } catch (NumberFormatException ex) { return null; }
    }

    private static byte[] dataKey(String hex) throws ConfigError {
        byte[] key;
        try {
            if (hex.length() % 2 != 0) throw new IllegalArgumentException("Odd number of digits");
            key = HexFormat.of().parseHex(hex);
        } catch (IllegalArgumentException ex) {
            throw ConfigError.invalid("DATA_KEY", ex.getMessage());
        }
        if (key.length != 32) throw ConfigError.invalid("DATA_KEY", "must be 64 hex chars");
        return key;
    }

    /** rust: config.rs::is_private_url. True for loopback, localhost and RFC 1918 hosts. */
    static boolean isPrivateUrl(String url) {
        int at = url.indexOf("//");
        String rest = at < 0 ? "" : url.substring(at + 2);
        int end = 0;
        while (end < rest.length() && rest.charAt(end) != '/' && rest.charAt(end) != ':') end++;
        String host = rest.substring(0, end);
        if (host.equals("localhost")) return true;
        int[] ip = parseIpv4(host);
        if (ip == null) return false;
        return ip[0] == 127 || ip[0] == 10 || (ip[0] == 172 && ip[1] >= 16 && ip[1] <= 31) || (ip[0] == 192 && ip[1] == 168);
    }

    /** Rust Ipv4Addr::from_str: four 1-3 digit parts, no leading zeros, each 0..=255. */
    static int[] parseIpv4(String s) {
        String[] parts = s.split("\\.", -1);
        if (parts.length != 4) return null;
        int[] out = new int[4];
        for (int i = 0; i < 4; i++) {
            String p = parts[i];
            if (p.isEmpty() || p.length() > 3 || !p.chars().allMatch(c -> c >= '0' && c <= '9')) return null;
            if (p.length() > 1 && p.charAt(0) == '0') return null;
            out[i] = Integer.parseInt(p);
            if (out[i] > 255) return null;
        }
        return out;
    }

    /** Rust SocketAddr::from_str: `a.b.c.d:port` or `[v6]:port`, IP literals only. */
    static Optional<InetSocketAddress> parseSocketAddr(String s) {
        int colon = s.lastIndexOf(':');
        if (colon < 0) return Optional.empty();
        String host = s.substring(0, colon);
        String port = s.substring(colon + 1);
        if (port.isEmpty() || port.length() > 5 || !port.chars().allMatch(c -> c >= '0' && c <= '9')) return Optional.empty();
        int p = Integer.parseInt(port);
        if (p > 65535) return Optional.empty();
        try {
            if (host.startsWith("[") && host.endsWith("]")) {
                String v6 = host.substring(1, host.length() - 1);
                if (!v6.contains(":") || !v6.chars().allMatch(c -> Character.digit(c, 16) >= 0 || c == ':' || c == '.')) return Optional.empty();
                return Optional.of(new InetSocketAddress(InetAddress.getByName(v6), p));
            }
            int[] v4 = parseIpv4(host);
            if (v4 == null) return Optional.empty();
            return Optional.of(new InetSocketAddress(InetAddress.getByAddress(new byte[] {(byte) v4[0], (byte) v4[1], (byte) v4[2], (byte) v4[3]}), p));
        } catch (UnknownHostException ex) {
            return Optional.empty();
        }
    }

    /** Upper-cased `AA:BB:..` form, 32 hex pairs, as Android's assetlinks.json expects. */
    public static List<String> certFingerprints(String key, List<String> values) throws ConfigError {
        List<String> out = new ArrayList<>();
        for (String raw : values) {
            String v = raw.toUpperCase(Locale.ROOT);
            String[] parts = v.split(":", -1);
            boolean ok = parts.length == SHA256_BYTES && Arrays.stream(parts).allMatch(p -> p.length() == 2 && p.chars().allMatch(c -> Character.digit(c, 16) >= 0 && c < 128));
            if (!ok) throw ConfigError.invalid(key, "not a SHA-256 fingerprint: " + v);
            out.add(v);
        }
        return List.copyOf(out);
    }

    public static Optional<String> teamId(Optional<String> raw) throws ConfigError {
        if (raw.isEmpty()) return raw;
        String t = raw.get();
        if (t.length() == TEAM_ID_LEN && t.chars().allMatch(c -> c < 128) && ALNUM.matcher(t).matches()) return raw;
        throw ConfigError.invalid("APPLE_TEAM_ID", "not a 10-character Team ID: " + t);
    }

    private static Optional<AppleSignIn> appleSignin(Env e, Optional<String> teamId) throws ConfigError {
        Optional<String> keyId = e.opt("APPLE_KEY_ID");
        Optional<String> pem = e.opt("APPLE_PRIVATE_KEY");
        if (keyId.isEmpty() && pem.isEmpty()) return Optional.empty();
        if (keyId.isEmpty() || pem.isEmpty()) throw ConfigError.invalid("APPLE_KEY_ID", "set APPLE_KEY_ID and APPLE_PRIVATE_KEY together");
        String team = teamId.orElseThrow(() -> ConfigError.missing("APPLE_TEAM_ID"));
        java.util.function.Predicate<String> idOk = s -> s.length() == TEAM_ID_LEN && s.chars().allMatch(c -> c < 128) && ALNUM.matcher(s).matches();
        if (!idOk.test(team)) throw ConfigError.invalid("APPLE_PRIVATE_KEY", "invalid_team_id");
        if (!idOk.test(keyId.get())) throw ConfigError.invalid("APPLE_PRIVATE_KEY", "invalid_key_id");
        // Env values often carry the PEM on one line with literal `\n`.
        String normalised = pem.get().strip().replace("\\n", "\n");
        if (!isEcPkcs8Pem(normalised)) throw ConfigError.invalid("APPLE_PRIVATE_KEY", "invalid_private_key");
        return Optional.of(new AppleSignIn(team, keyId.get(), normalised));
    }

    /** jsonwebtoken EncodingKey::from_ec_pem accepts a PKCS#8 EC key in a PEM block. */
    public static boolean isEcPkcs8Pem(String pem) {
        String begin = "-----BEGIN PRIVATE KEY-----";
        String end = "-----END PRIVATE KEY-----";
        int b = pem.indexOf(begin);
        int x = pem.indexOf(end);
        if (b < 0 || x < b) return false;
        try {
            byte[] der = Base64.getMimeDecoder().decode(pem.substring(b + begin.length(), x));
            return KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(der)) instanceof ECPrivateKey;
        } catch (Exception ex) {
            return false;
        }
    }

    private static PortOne portone(Env e) throws ConfigError {
        Optional<String> webhook = e.opt("PORTONE_WEBHOOK_SECRET");
        if (webhook.isPresent()) {
            if (!webhook.get().startsWith("whsec_")) throw ConfigError.invalid("PORTONE_WEBHOOK_SECRET", "must start with whsec_");
            try {
                Base64.getDecoder().decode(webhook.get().substring("whsec_".length()));
            } catch (IllegalArgumentException ex) {
                throw ConfigError.invalid("PORTONE_WEBHOOK_SECRET", ex.getMessage());
            }
        }
        Map<String, Object> channelKeys = e.opt("PORTONE_CHANNEL_KEYS").isPresent()
                ? stringMap("PORTONE_CHANNEL_KEYS", e.opt("PORTONE_CHANNEL_KEYS").get()) : Map.of();
        return new PortOne(e.opt("PORTONE_API_SECRET"), webhook, e.opt("PORTONE_STORE_ID"), channelKeys, e.flag("PORTONE_CASH_RECEIPTS"));
    }

    private static Optional<Solapi> solapi(Env e) throws ConfigError {
        Optional<String> key = e.opt("SOLAPI_API_KEY");
        Optional<String> secret = e.opt("SOLAPI_API_SECRET");
        if (key.isEmpty() && secret.isEmpty()) return Optional.empty();
        if (key.isEmpty() || secret.isEmpty()) throw ConfigError.invalid("SOLAPI_API_KEY", "set SOLAPI_API_KEY and SOLAPI_API_SECRET together");
        String sender = e.opt("SMS_SENDER").orElseThrow(() -> ConfigError.missing("SMS_SENDER"));
        Map<String, Object> templates = e.opt("ALIMTALK_TEMPLATES").isPresent()
                ? stringMap("ALIMTALK_TEMPLATES", e.opt("ALIMTALK_TEMPLATES").get()) : Map.of();
        return Optional.of(new Solapi(key.get(), secret.get(), sender, e.opt("ALIMTALK_PF_ID"), templates));
    }

    /** serde HashMap<String, String>: a JSON object whose values are all strings. */
    private static Map<String, Object> stringMap(String key, String json) throws ConfigError {
        Object v;
        try {
            v = SerdeJson.parse(json);
        } catch (IllegalArgumentException ex) {
            throw ConfigError.invalid(key, ex.getMessage());
        }
        if (!(v instanceof Map<?, ?> m) || !m.values().stream().allMatch(x -> x instanceof String)) {
            throw ConfigError.invalid(key, "expected a JSON object of strings");
        }
        @SuppressWarnings("unchecked") Map<String, Object> out = (Map<String, Object>) m;
        return out;
    }

    /** FCM_SERVICE_ACCOUNT is either the JSON itself or a path to the downloaded key file. */
    private static Optional<Map<String, Object>> fcmAccount(Env e) throws ConfigError {
        Optional<String> raw = e.opt("FCM_SERVICE_ACCOUNT");
        if (raw.isEmpty()) return Optional.empty();
        String json = raw.get();
        if (!json.startsWith("{")) {
            try {
                json = Files.readString(Path.of(json));
            } catch (IOException ex) {
                throw ConfigError.invalid("FCM_SERVICE_ACCOUNT", "cannot read file: " + ex.getMessage());
            }
        }
        Object v;
        try {
            v = SerdeJson.parse(json);
        } catch (IllegalArgumentException ex) {
            throw ConfigError.invalid("FCM_SERVICE_ACCOUNT", ex.getMessage());
        }
        if (!(v instanceof Map<?, ?> m)) throw ConfigError.invalid("FCM_SERVICE_ACCOUNT", "expected a service account object");
        for (String f : List.of("project_id", "client_email", "private_key")) {
            if (!(m.get(f) instanceof String)) throw ConfigError.invalid("FCM_SERVICE_ACCOUNT", "missing field `" + f + "`");
        }
        @SuppressWarnings("unchecked") Map<String, Object> out = (Map<String, Object>) m;
        return Optional.of(out);
    }

    private static Optional<S3Instance> instanceBackup(Env e) throws ConfigError {
        Optional<String> bucket = e.opt("BACKUP_S3_BUCKET");
        if (bucket.isEmpty()) return Optional.empty();
        String region = e.opt("BACKUP_S3_REGION").orElseThrow(() -> ConfigError.missing("BACKUP_S3_REGION"));
        String b = bucket.get();
        boolean bucketOk = b.length() >= 3 && b.length() <= 63 && b.chars().allMatch(c -> (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '.');
        boolean regionOk = !region.isEmpty() && region.chars().allMatch(c -> (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-');
        if (!bucketOk || !regionOk) throw ConfigError.invalid("BACKUP_S3_BUCKET", "not an S3 bucket name and AWS region");
        return Optional.of(new S3Instance(b, region));
    }
}
