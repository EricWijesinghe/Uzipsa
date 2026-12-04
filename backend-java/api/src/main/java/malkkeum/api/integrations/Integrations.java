package malkkeum.api.integrations;

import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import malkkeum.api.core.Config;
import malkkeum.api.core.Json;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.security.Crypto;
import malkkeum.api.security.Ip;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Live keys for every external service: env values overlaid with the console's encrypted sections
 * (`integration_settings`). rust: integrations.rs (Integrations, apply, load, has, gateway_for, billing_gateway).
 * Uzipsa edition: PortOne is not part of this server, so its section is never applied and `has(PORTONE)` is false;
 * Toss Payments is the only payment gateway.
 */
public record Integrations(Optional<String> kakaoAppId, Optional<String> kakaoAdminKey, Optional<String> naverClientId,
        Optional<String> naverClientSecret, List<String> googleClientIds, List<String> appleClientIds, Optional<Config.AppleSignIn> appleSignin,
        Optional<TossPayments> tossPayments, Optional<Config.Solapi> solapi, Optional<Map<String, Object>> fcm, Optional<S3Config> backup, Optional<String> jusoConfmKey,
        Optional<PayoutSettings> payout, boolean payoutTossReady) {
    private static final Logger LOG = LoggerFactory.getLogger(Integrations.class);
    public static final String TOSS = "tosspayments";
    static final String TOSS_ENV = "TOSS_PAYOUTS_ENABLED";
    public static final String TOSS_SWITCH_KEY = "payout_toss_switch";
    private static final String TEST_SECRET_PREFIX = "test_sk_";
    private static final String LIVE_SECRET_PREFIX = "live_sk_";
    /** Alert keys, then the office text kinds (M2.3): their Kakao template ids are kept for later, the texts still go as SMS. */
    private static final List<String> TEMPLATE_KEYS = java.util.stream.Stream.concat(java.util.stream.Stream.of("booking.confirmed", "partner.assigned", "booking.reminder",
            "booking.arrival", "booking.completed", "payment.receipt", "booking.cancelled"), SmsTemplates.KINDS.keySet().stream()).toList();
    private static final int BACKUP_RETENTION_MAX = 3650;
    private static final int SECURITY_KEY_BYTES = 32;

    /**
     * Partner payout provider: `manual` (the owner transfers and confirms) or `toss` (지급대행), with the Toss secret key
     * (Basic auth) and the 보안 키 (64 hex chars, the JWE key) when set. rust: integrations.rs::PayoutSettings.
     */
    public record PayoutSettings(String mode, Optional<String> secretKey, Optional<String> securityKey) {
        @Override public String toString() { return "PayoutSettings[mode=" + mode + "]"; }
    }

    /** The Toss Payments card: window MID keys, the optional 자동결제 (billing) pair, 보안 키 and the 사용 switch. */
    public record TossPayments(String clientKey, String secretKey, String billingClientKey, String billingSecretKey, Optional<String> securityKey,
            boolean active) {
        /** Whether the 자동결제 (billing) MID pair is set: both keys or neither. */
        public boolean billing() { return billingSecretKey != null; }

        @Override public String toString() { return "TossPayments[active=" + active + ", billing=" + billing() + "]"; }
    }

    /** One card in the setup wizard. */
    public enum Section {
        PORTONE("portone"), TOSS_PAYMENTS(TOSS), SOLAPI("solapi"), PUSH("push"), KAKAO("kakao"), NAVER("naver"), GOOGLE("google"),
        APPLE("apple"), BACKUP("backup"), PAYOUT("payout"), JUSO("juso"), DELPHICOM("delphicom"), CENTREX("centrex"), CLEANUS_BRIDGE("cleanus_bridge");

        private final String code;

        Section(String code) { this.code = code; }

        public String code() { return code; }

        public static Optional<Section> parse(String code) {
            for (Section s : values()) if (s.code.equals(code)) return Optional.of(s);
            return Optional.empty();
        }
    }

    /** The wizard's cards, in display order: every section except PortOne (not in the Uzipsa edition, so its routes 404). */
    public static final List<Section> ALL = List.of(Section.TOSS_PAYMENTS, Section.SOLAPI, Section.PUSH, Section.KAKAO, Section.NAVER,
            Section.GOOGLE, Section.APPLE, Section.BACKUP, Section.PAYOUT, Section.JUSO);

    /**
     * The call desk cards (M4.1): saved, unlocked and tested through the same developer-only card routes, but kept out of
     * the setup overview, which stays the reference server's list; the call desk console shows them (M4.2).
     */
    public static final List<Section> CALL_DESK_CARDS = List.of(Section.DELPHICOM, Section.CENTREX, Section.CLEANUS_BRIDGE);

    /** A card's code as the wizard routes take it; PortOne is not a card here. */
    public static Optional<Section> card(String code) {
        return java.util.stream.Stream.concat(ALL.stream(), CALL_DESK_CARDS.stream()).filter(s -> s.code().equals(code)).findFirst();
    }

    /** How a field is entered and shown in the wizard. */
    public enum Kind {
        TEXT("text"), SECRET("secret"), LIST("list"), MAP("map"), FILE("file"), TOGGLE("toggle");

        private final String wire;

        Kind(String wire) { this.wire = wire; }

        public String wire() { return wire; }
    }

    public record Field(String name, Kind kind, boolean required) {}

    private static Field f(String name, Kind kind, boolean required) { return new Field(name, kind, required); }

    /** rust: integrations.rs::Section::fields. */
    public static List<Field> fields(Section s) {
        return switch (s) {
            case TOSS_PAYMENTS -> List.of(f("client_key", Kind.TEXT, true), f("secret_key", Kind.SECRET, true), f("billing_client_key", Kind.TEXT, false),
                    f("billing_secret_key", Kind.SECRET, false), f("security_key", Kind.SECRET, false), f("active", Kind.TOGGLE, false));
            case SOLAPI -> List.of(f("api_key", Kind.SECRET, true), f("api_secret", Kind.SECRET, true), f("sender", Kind.TEXT, true),
                    f("pf_id", Kind.TEXT, false), f("templates", Kind.MAP, false));
            case PUSH -> List.of(f("service_account", Kind.FILE, true));
            case KAKAO -> List.of(f("app_id", Kind.TEXT, true), f("admin_key", Kind.SECRET, false));
            case NAVER -> List.of(f("client_id", Kind.TEXT, true), f("client_secret", Kind.SECRET, true));
            case GOOGLE -> List.of(f("client_ids", Kind.LIST, true));
            // The key fields are optional together: without them sign-in works but deletion cannot revoke the Apple token.
            case APPLE -> List.of(f("client_ids", Kind.LIST, true), f("team_id", Kind.TEXT, false), f("key_id", Kind.TEXT, false),
                    f("private_key", Kind.FILE, false));
            case BACKUP -> List.of(f("endpoint", Kind.TEXT, true), f("region", Kind.TEXT, true), f("bucket", Kind.TEXT, true),
                    f("access_key", Kind.SECRET, true), f("secret_key", Kind.SECRET, true), f("retention_days", Kind.TEXT, false));
            case PAYOUT -> List.of(f("mode", Kind.TEXT, true), f("secret_key", Kind.SECRET, false), f("security_key", Kind.SECRET, false));
            case JUSO -> List.of(f("confm_key", Kind.SECRET, true));
            // M4.1 call desk. Delphicom and Centrex sign nothing: the CDR URL carries webhook_token, and only the listed
            // sender addresses get in (Centrex rings carry a per-keyphone token instead). CLEANUS signs with HMAC.
            case DELPHICOM -> List.of(f("webhook_token", Kind.SECRET, true), f("allowed_ips", Kind.LIST, true));
            case CENTREX -> List.of(f("allowed_ips", Kind.LIST, true));
            case CLEANUS_BRIDGE -> List.of(f("webhook_secret", Kind.SECRET, true), f("allowed_ips", Kind.LIST, false));
            case PORTONE -> List.of();
        };
    }

    /** A wizard value that fails validation; the section is then ignored. */
    public static final class Invalid extends Exception {
        private static final long serialVersionUID = 1L;

        Invalid(String reason) { super(reason, null, false, false); }
    }

    public static Integrations fromConfig(Config c) {
        return new Integrations(c.kakaoAppId(), c.kakaoAdminKey(), Optional.empty(), Optional.empty(), c.googleClientIds(), c.appleClientIds(),
                c.appleSignin(), Optional.empty(), c.solapi(), c.fcm(),
                c.instanceBackup().flatMap(b -> S3Config.instanceRole(b.bucket(), b.region())),
                Optional.empty(), Optional.empty(), false);
    }

    /** The Toss card while it takes new payments: saved, valid, 사용 on. */
    public Optional<TossPayments> tossOffered() { return tossPayments.filter(TossPayments::active); }

    /** Where a new one-off payment goes: Toss while offered; null when no gateway serves the method. */
    public String gatewayFor(String method) { return tossOffered().isPresent() ? TOSS : null; }

    /** Where a new saved card goes: Toss when offered with its 자동결제 pair. */
    public String billingGateway() { return tossOffered().filter(TossPayments::billing).isPresent() ? TOSS : null; }

    /** Gateways a new payment can reach with the {@code enabled} methods (Toss, or none). {@code known}: the catalogue's codes. */
    public List<String> paymentGateways(List<String> enabled, List<String> known) {
        boolean reach = TOSS.equals(billingGateway()) || enabled.stream().anyMatch(m -> known.contains(m) && TOSS.equals(gatewayFor(m)));
        return reach ? List.of(TOSS) : List.of();
    }

    /** Whether the section is in use (env or console). */
    public boolean has(Section s) {
        return switch (s) {
            case PORTONE -> false;
            case TOSS_PAYMENTS -> tossPayments.isPresent();
            case SOLAPI -> solapi.isPresent();
            case PUSH -> fcm.isPresent();
            case KAKAO -> kakaoAppId.isPresent();
            case NAVER -> naverClientId.isPresent() && naverClientSecret.isPresent();
            case GOOGLE -> !googleClientIds.isEmpty();
            case APPLE -> !appleClientIds.isEmpty();
            case BACKUP -> backup.isPresent();
            case PAYOUT -> payout.isPresent();
            case JUSO -> jusoConfmKey.isPresent();
            // Console only: the call desk webhooks read their card from integration_settings on each request.
            case DELPHICOM, CENTREX, CLEANUS_BRIDGE -> false;
        };
    }

    /** rust: integrations.rs::load — env base, then each decryptable, valid section in turn. */
    public static Integrations load(JdbcClient db, Config cfg) {
        List<Object[]> rows = db.sql("SELECT section, secret, last_test::text FROM integration_settings")
                .query((rs, n) -> new Object[] {rs.getString(1), rs.getString(2), rs.getString(3)}).list();
        Integrations out = fromConfig(cfg);
        boolean tossOn = tossSwitchOn(db);
        for (Object[] r : rows) {
            Optional<Section> section = Section.parse((String) r[0]);
            if (section.isEmpty()) continue;
            Map<String, Object> values = decode(cfg.dataKey(), (String) r[1]);
            if (values == null) {
                LOG.warn("setup section cannot be decrypted; ignored section={}", r[0]);
                continue;
            }
            if (values.isEmpty()) continue;
            if (section.get() == Section.PAYOUT) {
                String secret = values.get("secret_key") instanceof String s ? s : "";
                Object lastTest = r[2] == null ? null : SerdeJson.parse((String) r[2]);
                out = out.withPayoutTossReady(tossReady(tossOn, lastTest, cfg.dataKey(), secret));
            }
            try {
                out = out.apply(section.get(), values);
            } catch (Invalid e) {
                LOG.warn("setup section invalid; ignored section={} reason={}", r[0], e.getMessage());
            }
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> decode(byte[] key, String enc) {
        Optional<String> plain = Crypto.decrypt(key, Crypto.Aad.INTEGRATION, enc);
        if (plain.isEmpty()) return null;
        try {
            return SerdeJson.parse(plain.get()) instanceof Map<?, ?> m ? (Map<String, Object>) m : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** TOSS_PAYOUTS_ENABLED=1. */
    public static boolean tossEnvEnabled() { return "1".equals(System.getenv(TOSS_ENV)); }

    /** The env switch or the owner's console switch: either opens the Toss payouts gate. */
    public static boolean tossSwitchOn(JdbcClient db) {
        if (tossEnvEnabled()) return true;
        return Boolean.TRUE.equals(Json.at(Json.setting(db, TOSS_SWITCH_KEY), "on"));
    }

    /** Keyed digest of a secret, stored with the test result so a changed key must be re-tested. */
    public static String keyFingerprint(byte[] dataKey, String secret) { return Crypto.secretDigest(dataKey, secret); }

    /** `test` or `live` from the Toss secret key prefix, for the wizard badge; null otherwise. */
    public static String tossKeyMode(String secret) {
        if (secret.startsWith(TEST_SECRET_PREFIX)) return "test";
        if (secret.startsWith(LIVE_SECRET_PREFIX)) return "live";
        return null;
    }

    /** `sandbox_connected` for a test key, `live_connected` for a live key. */
    public static String connectedCode(String secret) {
        if (secret.startsWith(TEST_SECRET_PREFIX)) return "sandbox_connected";
        if (secret.startsWith(LIVE_SECRET_PREFIX)) return "live_connected";
        return null;
    }

    /** Toss payouts open only when the switch is on and the last test passed for this very key, in its mode. */
    public static boolean tossReady(boolean envEnabled, Object lastTest, byte[] dataKey, String secret) {
        String code = connectedCode(secret);
        if (code == null) return false;
        String fp = Crypto.secretDigest(dataKey, secret);
        return envEnabled && lastTest != null && Boolean.TRUE.equals(Json.at(lastTest, "ok")) && code.equals(Json.at(lastTest, "code"))
                && fp.equals(Json.at(lastTest, "key_fp"));
    }

    public Integrations withPayoutTossReady(boolean ready) {
        return new Integrations(kakaoAppId, kakaoAdminKey, naverClientId, naverClientSecret, googleClientIds, appleClientIds, appleSignin,
                tossPayments, solapi, fcm, backup, jusoConfmKey, payout, ready);
    }

    /** This snapshot with one console section applied. rust: integrations.rs::apply. */
    public Integrations apply(Section section, Map<String, Object> v) throws Invalid {
        Optional<String> kakao = kakaoAppId;
        Optional<String> kakaoAdmin = kakaoAdminKey;
        Optional<String> naverId = naverClientId;
        Optional<String> naverSecret = naverClientSecret;
        List<String> google = googleClientIds;
        List<String> apple = appleClientIds;
        Optional<Config.AppleSignIn> appleKey = appleSignin;
        Optional<TossPayments> toss = tossPayments;
        Optional<Config.Solapi> sms = solapi;
        Optional<Map<String, Object>> push = fcm;
        Optional<S3Config> s3 = backup;
        Optional<String> juso = jusoConfmKey;
        Optional<PayoutSettings> payout = this.payout;
        switch (section) {
            case PORTONE -> { return this; } // not in the Uzipsa edition
            case DELPHICOM, CENTREX, CLEANUS_BRIDGE -> {
                callDeskKeys(section, v);
                return this;
            }
            case SOLAPI -> {
                String sender = digits(required(v, "sender"));
                if (sender.length() < 8 || sender.length() > 12) throw new Invalid("invalid_sender");
                Map<String, Object> templates = new java.util.TreeMap<>();
                stringMap(v, "templates").forEach((k, x) -> templates.put(k, RustStr.trim((String) x)));
                // A misspelled key would silently fall back to SMS for that alert, so refuse it here.
                if (!templates.keySet().stream().allMatch(TEMPLATE_KEYS::contains)) throw new Invalid("unknown_template_key");
                sms = Optional.of(new Config.Solapi(required(v, "api_key"), required(v, "api_secret"), sender, Optional.ofNullable(text(v, "pf_id")), templates));
            }
            case TOSS_PAYMENTS -> toss = Optional.of(tossPayments(v));
            case PUSH -> {
                push = Optional.of(serviceAccount(v));
            }
            case BACKUP -> s3 = Optional.of(s3Config(v));
            case PAYOUT -> payout = Optional.of(payoutSettings(v, payoutTossReady));
            case KAKAO -> {
                kakao = Optional.of(required(v, "app_id"));
                kakaoAdmin = Optional.ofNullable(text(v, "admin_key"));
            }
            case NAVER -> {
                naverId = Optional.of(required(v, "client_id"));
                naverSecret = Optional.of(required(v, "client_secret"));
            }
            case JUSO -> juso = Optional.of(required(v, "confm_key"));
            case GOOGLE, APPLE -> {
                List<String> ids = list(v, "client_ids");
                if (ids.isEmpty()) throw new Invalid("missing_field");
                if (section == Section.GOOGLE) {
                    google = ids;
                } else {
                    appleKey = appleKey(v);
                    apple = ids;
                }
            }
        }
        return new Integrations(kakao, kakaoAdmin, naverId, naverSecret, google, apple, appleKey, toss, sms, push, s3, juso, payout, payoutTossReady);
    }

    /** A call desk card's shared secret (null for Centrex) and the sender addresses allowed in (empty = any, CLEANUS only). */
    public record CallDeskKeys(String secret, java.util.Set<malkkeum.api.security.Ip> allowedIps) {
        @Override public String toString() { return "CallDeskKeys[ips=" + allowedIps.size() + "]"; }
    }

    static final int CALL_DESK_SECRET_MIN = 24;

    /** The checked keys of a call desk card; Invalid when a required field is missing, short or not an address. */
    public static CallDeskKeys callDeskKeys(Section s, Map<String, Object> v) throws Invalid {
        String secret = null;
        if (s != Section.CENTREX) {
            secret = required(v, s == Section.DELPHICOM ? "webhook_token" : "webhook_secret");
            if (secret.length() < CALL_DESK_SECRET_MIN) throw new Invalid("secret_too_short");
        }
        java.util.Set<malkkeum.api.security.Ip> ips = new java.util.HashSet<>();
        for (String raw : list(v, "allowed_ips")) {
            ips.add(malkkeum.api.security.Ip.parse(raw).orElseThrow(() -> new Invalid("invalid_ip")).toCanonical());
        }
        // Delphicom and Centrex prove nothing but the sender: an empty list would let anyone in.
        if (ips.isEmpty() && s != Section.CLEANUS_BRIDGE) throw new Invalid("missing_field");
        return new CallDeskKeys(secret, java.util.Set.copyOf(ips));
    }

    static String text(Map<String, Object> v, String k) {
        if (!(v.get(k) instanceof String s)) return null;
        String t = RustStr.trim(s);
        return t.isEmpty() ? null : t;
    }

    private static String required(Map<String, Object> v, String k) throws Invalid {
        String t = text(v, k);
        if (t == null) throw new Invalid("missing_field");
        return t;
    }

    /** A JSON boolean switch; absent or null is "default", any other type is refused. */
    private static Boolean toggle(Map<String, Object> v, String k) throws Invalid {
        Object x = v.get(k);
        if (x == null) return null;
        if (x instanceof Boolean b) return b;
        throw new Invalid("invalid_toggle");
    }

    static List<String> list(Map<String, Object> v, String k) {
        List<String> out = new ArrayList<>();
        Object x = v.get(k);
        if (x instanceof List<?> l) {
            for (Object item : l) if (item instanceof String s && !RustStr.trim(s).isEmpty()) out.add(RustStr.trim(s));
        } else if (x instanceof String s) {
            for (String part : s.split(",", -1)) if (!RustStr.trim(part).isEmpty()) out.add(RustStr.trim(part));
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> stringMap(Map<String, Object> v, String k) throws Invalid {
        Object raw = v.get(k);
        if (raw == null || raw instanceof String s && RustStr.trim(s).isEmpty()) return Map.of();
        if (raw instanceof String s) {
            try {
                raw = SerdeJson.parse(s);
            } catch (IllegalArgumentException e) {
                throw new Invalid("invalid_map");
            }
        }
        if (!(raw instanceof Map<?, ?> m) || !m.values().stream().allMatch(x -> x instanceof String)) throw new Invalid("invalid_map");
        return (Map<String, Object>) m;
    }

    private static String digits(String s) {
        StringBuilder out = new StringBuilder();
        s.chars().filter(c -> c >= '0' && c <= '9').forEach(c -> out.append((char) c));
        return out.toString();
    }

    /** `test` or `live` when the key is `{mode}_{kind}_` plus a non-empty body without whitespace. */
    private static String tossKey(String key, String kind) {
        for (String mode : List.of("test", "live")) {
            String prefix = mode + "_" + kind + "_";
            if (key.startsWith(prefix)) {
                String body = key.substring(prefix.length());
                if (!body.isEmpty() && body.codePoints().noneMatch(RustStr::isWhitespace)) return mode;
            }
        }
        return null;
    }

    private static TossPayments tossPayments(Map<String, Object> v) throws Invalid {
        String clientKey = required(v, "client_key");
        String secretKey = required(v, "secret_key");
        List<String> modes = new ArrayList<>();
        modes.add(orInvalid(tossKey(clientKey, "ck"), "invalid_client_key"));
        modes.add(orInvalid(tossKey(secretKey, "sk"), "invalid_secret_key"));
        String bck = text(v, "billing_client_key");
        String bsk = text(v, "billing_secret_key");
        if (bck != null && bsk != null) {
            modes.add(orInvalid(tossKey(bck, "ck"), "invalid_client_key"));
            modes.add(orInvalid(tossKey(bsk, "sk"), "invalid_secret_key"));
        } else if (bck != null || bsk != null) {
            throw new Invalid("missing_field");
        }
        if (modes.stream().anyMatch(m -> !m.equals(modes.get(0)))) throw new Invalid("key_mode_mismatch");
        String security = text(v, "security_key");
        if (security != null && !securityKeyOk(security)) throw new Invalid("invalid_security_key");
        Boolean active = toggle(v, "active");
        boolean live = secretKey.startsWith(LIVE_SECRET_PREFIX);
        return new TossPayments(clientKey, secretKey, bck, bsk, Optional.ofNullable(security), active != null ? active : live);
    }

    private static String orInvalid(String v, String reason) throws Invalid {
        if (v == null) throw new Invalid(reason);
        return v;
    }

    /** rust: providers/toss_jwe.rs::key_bytes — 64 hex digits (32 bytes) after trimming. */
    static boolean securityKeyOk(String key) {
        String t = RustStr.trim(key);
        if (t.length() != 2 * SECURITY_KEY_BYTES) return false;
        try {
            HexFormat.of().parseHex(t);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static Optional<Config.AppleSignIn> appleKey(Map<String, Object> v) throws Invalid {
        String team = text(v, "team_id");
        String key = text(v, "key_id");
        String pem = text(v, "private_key");
        if (team == null && key == null && pem == null) return Optional.empty();
        if (team == null || key == null || pem == null) throw new Invalid("missing_field");
        if (!appleId(team)) throw new Invalid("invalid_team_id");
        if (!appleId(key)) throw new Invalid("invalid_key_id");
        String clean = RustStr.trim(pem).replace("\\n", "\n");
        if (!Config.isEcPkcs8Pem(clean)) throw new Invalid("invalid_private_key");
        return Optional.of(new Config.AppleSignIn(team, key, clean));
    }

    private static boolean appleId(String s) {
        return s.length() == 10 && s.chars().allMatch(c -> RustStr.isAsciiAlphanumeric((char) c));
    }

    /** The fields push needs from a Google service-account key (JSON text or object); unknown fields ignored. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> serviceAccount(Map<String, Object> v) throws Invalid {
        Object raw = v.get("service_account");
        Object parsed;
        if (raw instanceof String s) {
            try {
                parsed = SerdeJson.parse(RustStr.trim(s));
            } catch (IllegalArgumentException e) {
                throw new Invalid("invalid_service_account");
            }
        } else if (raw instanceof Map<?, ?>) {
            parsed = raw;
        } else {
            throw new Invalid("missing_field");
        }
        for (String f : List.of("project_id", "client_email", "private_key")) {
            if (!(Json.at(parsed, f) instanceof String)) throw new Invalid("invalid_service_account");
        }
        if (!(parsed instanceof Map<?, ?>) || !Json.str(parsed, "private_key").contains("PRIVATE KEY")) throw new Invalid("invalid_service_account");
        return (Map<String, Object>) parsed;
    }

    private static S3Config s3Config(Map<String, Object> v) throws Invalid {
        String endpoint = stripTrailing(required(v, "endpoint"));
        if (!endpoint.startsWith("https://") || endpoint.codePoints().anyMatch(RustStr::isWhitespace) || !publicHost(endpoint)) {
            throw new Invalid("invalid_endpoint");
        }
        String region = required(v, "region");
        if (!region.chars().allMatch(c -> RustStr.isAsciiAlphanumeric((char) c) || c == '-')) throw new Invalid("invalid_region");
        String bucket = required(v, "bucket");
        if (!S3Config.validBucket(bucket)) throw new Invalid("invalid_bucket");
        String days = text(v, "retention_days");
        int retention = S3Config.RETENTION_DEFAULT;
        if (days != null) {
            long d;
            try {
                d = days.startsWith("-") ? -1 : Long.parseLong(days); // u32::from_str: digits with an optional '+'
            } catch (NumberFormatException e) {
                d = -1;
            }
            if (d < 1 || d > BACKUP_RETENTION_MAX) throw new Invalid("invalid_retention");
            retention = (int) d;
        }
        return new S3Config(endpoint, region, bucket, required(v, "access_key"), required(v, "secret_key"), retention, Optional.empty());
    }

    private static String stripTrailing(String s) {
        int end = s.length();
        while (end > 0 && s.charAt(end - 1) == '/') end--;
        return s.substring(0, end);
    }

    /** The endpoint's host is a public name or address (no loopback, private, link-local or local names). */
    static boolean publicHost(String endpoint) {
        String rest = endpoint;
        while (rest.startsWith("https://")) rest = rest.substring("https://".length());
        String authority = rest.split("[/?#]", -1)[0];
        int at = authority.lastIndexOf('@');
        String host = at < 0 ? authority : authority.substring(at + 1);
        if (host.startsWith("[") && host.indexOf(']') > 0) {
            host = host.substring(1, host.indexOf(']'));
        } else {
            int colon = host.lastIndexOf(':');
            if (colon >= 0) host = host.substring(0, colon);
        }
        String lower = host.toLowerCase(java.util.Locale.ROOT);
        if (lower.isEmpty() || lower.equals("localhost") || lower.endsWith(".localhost") || lower.endsWith(".internal") || lower.endsWith(".local")) {
            return false;
        }
        Optional<Ip> ip = Ip.parse(lower);
        if (ip.isEmpty()) return true;
        byte[] o = ip.get().octets();
        if (o.length == 4) {
            int a = o[0] & 0xff;
            int b = o[1] & 0xff;
            boolean priv = a == 10 || (a == 172 && b >= 16 && b <= 31) || (a == 192 && b == 168);
            boolean all = (o[0] & o[1] & o[2] & o[3] & 0xff) == 0xff;
            boolean zero = (o[0] | o[1] | o[2] | o[3]) == 0;
            return !(a == 127 || priv || (a == 169 && b == 254) || zero || all);
        }
        int seg0 = ((o[0] & 0xff) << 8) | (o[1] & 0xff);
        return !(ip.get().isLoopback() || java.util.Arrays.equals(o, new byte[16]) || (seg0 & 0xfe00) == 0xfc00 || (seg0 & 0xffc0) == 0xfe80);
    }

    private static PayoutSettings payoutSettings(Map<String, Object> v, boolean tossReady) throws Invalid {
        String mode = text(v, "mode");
        if (!"manual".equals(mode) && !"toss".equals(mode)) throw new Invalid("invalid_mode");
        String secret = text(v, "secret_key");
        String security = text(v, "security_key");
        if (mode.equals("toss")) {
            if (secret == null || security == null) throw new Invalid("missing_field");
            if (connectedCode(secret) == null) throw new Invalid("invalid_secret_key");
            if (!securityKeyOk(security)) throw new Invalid("invalid_security_key");
            if (!tossReady) throw new Invalid("toss_unverified");
        }
        return new PayoutSettings(mode, Optional.ofNullable(secret), Optional.ofNullable(security));
    }

    // ------------------------------------------------------------------ console write path (setup wizard)

    /**
     * New stored values: {@code incoming} over {@code current}. A blank or missing field keeps the saved value (the
     * wizard never sends secrets back); null clears it. Unknown fields are dropped. rust: integrations.rs::merge.
     */
    public static Map<String, Object> merge(Section section, Map<String, Object> current, Map<String, Object> incoming) {
        Map<String, Object> out = new java.util.TreeMap<>();
        for (Field field : fields(section)) {
            Object next;
            if (!incoming.containsKey(field.name())) {
                next = current.get(field.name());
            } else {
                Object v = incoming.get(field.name());
                if (v == null) next = null;
                else if (field.kind() == Kind.MAP) next = mergeMap(current.get(field.name()), v);
                else if (v instanceof String s && RustStr.trim(s).isEmpty()) next = current.get(field.name());
                else next = v;
            }
            if (next != null) out.put(field.name(), next);
        }
        // Saved billing keys of the other mode cannot work beside the new keys (key_mode_mismatch) and the console does
        // not show them: unless this save sends billing keys, they go.
        if (section == Section.TOSS_PAYMENTS && out.get("billing_secret_key") instanceof String bsk && out.get("secret_key") instanceof String sk
                && !java.util.Objects.equals(tossKeyMode(bsk), tossKeyMode(sk)) && !sent(incoming, "billing_secret_key") && !sent(incoming, "billing_client_key")) {
            out.remove("billing_secret_key");
            out.remove("billing_client_key");
        }
        // The Toss switch is stored on save, so the console shows what runs and a later key change keeps it.
        if (section == Section.TOSS_PAYMENTS && !out.containsKey("active")) {
            boolean live = out.get("secret_key") instanceof String sk && "live".equals(tossKeyMode(sk));
            out.put("active", live);
        }
        return out;
    }

    /** Whether a save carries a value for {@code name}: a blank keeps the saved one, so it is not one. */
    private static boolean sent(Map<String, Object> incoming, String name) {
        return incoming.get(name) instanceof String s && !RustStr.trim(s).isEmpty();
    }

    /** A map field's saved entries overlaid with the incoming ones; null removes an entry, a blank keeps it. */
    static Object mergeMap(Object current, Object incoming) {
        Map<String, Object> next = mapEntries(incoming);
        if (next == null) return incoming;
        Map<String, Object> cur = current == null ? null : mapEntries(current);
        Map<String, Object> out = new java.util.TreeMap<>(cur == null ? Map.of() : cur);
        next.forEach((k, v) -> {
            if (v == null) out.remove(k);
            else if (!(v instanceof String s && RustStr.trim(s).isEmpty())) out.put(k, v);
        });
        return out.isEmpty() ? null : out;
    }

    /** A map field as an object: a JSON object, or the same object as text (how the wizard sends template ids). */
    @SuppressWarnings("unchecked")
    static Map<String, Object> mapEntries(Object v) {
        if (v instanceof Map<?, ?> m) return (Map<String, Object>) m;
        if (v instanceof String s) {
            if (RustStr.trim(s).isEmpty()) return new java.util.TreeMap<>();
            try {
                return SerdeJson.parse(s) instanceof Map<?, ?> m ? (Map<String, Object>) m : null;
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
        return null;
    }

    static final String MASK = "••••";

    /** What the wizard shows for a saved value: secrets and map values only the mask, identifiers and switches in full. */
    public static Object preview(Kind kind, Object v) {
        return switch (kind) {
            case TEXT, LIST, TOGGLE -> v;
            case SECRET -> v == null ? null : MASK;
            case MAP -> {
                if (!(v instanceof Map<?, ?> m)) yield v;
                Map<String, Object> out = new java.util.TreeMap<>();
                m.keySet().forEach(k -> out.put((String) k, MASK));
                yield out;
            }
            case FILE -> {
                String email = null;
                if (v instanceof String s) {
                    try {
                        email = Json.str(SerdeJson.parse(s), "client_email");
                    } catch (IllegalArgumentException e) {
                        email = null;
                    }
                } else if (v instanceof Map<?, ?>) {
                    email = Json.str(v, "client_email");
                }
                yield email != null ? email : MASK;
            }
        };
    }

    /** The value a toggle shows when nothing is saved. */
    public static boolean toggleDefault(Section section, String name) { return section == Section.TOSS_PAYMENTS && name.equals("active"); }

    /** Saved console values for one section, decrypted. Empty when nothing was saved (or it cannot be read). */
    public static Map<String, Object> loadSection(JdbcClient db, byte[] key, Section section) {
        Optional<String> enc = db.sql("SELECT secret FROM integration_settings WHERE section = ?").param(section.code()).query(String.class).optional();
        Map<String, Object> out = enc.map(e -> decode(key, e)).orElse(null);
        return out == null ? new java.util.TreeMap<>() : out;
    }

    /** Where a saved card stands: a saved card is locked unless an owner unlock is still inside its window. */
    public sealed interface LockState {
        record Unsaved() implements LockState {}
        record Locked() implements LockState {}
        /** Open until the instant, for the owner with this staff id. */
        record Unlocked(java.time.Instant until, java.util.UUID by) implements LockState {}
    }

    public static LockState lockState(JdbcClient db, Section section) {
        Optional<Object[]> row = db.sql("SELECT CASE WHEN unlocked_until > now() THEN unlocked_until END, unlocked_by FROM integration_settings WHERE section = ?")
                .param(section.code()).query((rs, n) -> new Object[] {rs.getTimestamp(1), rs.getObject(2, java.util.UUID.class)}).optional();
        if (row.isEmpty()) return new LockState.Unsaved();
        if (row.get()[0] instanceof java.sql.Timestamp until && row.get()[1] instanceof java.util.UUID by) {
            return new LockState.Unlocked(until.toInstant(), by);
        }
        // An open window with no owner recorded fails closed.
        return new LockState.Locked();
    }

    /**
     * Saves the card and locks it again. False unless {@code by} holds an open unlock of the card: the condition is in
     * the statement, so two saves racing inside one unlock window cannot both pass. An empty map clears the card.
     */
    public static boolean saveSection(JdbcClient db, byte[] key, Section section, Map<String, Object> values, java.util.UUID by) {
        String enc = Crypto.encrypt(key, Crypto.Aad.INTEGRATION, SerdeJson.write(values));
        int n = malkkeum.api.core.Sql.on(db, """
                INSERT INTO integration_settings (section, secret, updated_by) VALUES ($1, $2, $3)
                 ON CONFLICT (section) DO UPDATE SET secret = EXCLUDED.secret, updated_by = EXCLUDED.updated_by, updated_at = now(), last_test = NULL, last_check = NULL,
                     unlocked_until = NULL, unlocked_by = NULL
                 WHERE integration_settings.unlocked_until > now() AND integration_settings.unlocked_by = EXCLUDED.updated_by""",
                section.code(), enc, by).update();
        return n == 1;
    }
}
