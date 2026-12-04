package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.sql.Date;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Integrations;
import malkkeum.api.integrations.Providers;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Features;
import malkkeum.api.security.Guard;
import malkkeum.api.security.Owner;
import malkkeum.api.uploads.Uploads;
import malkkeum.domain.Req;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * The console's setup page: the overview, the business profile, the store-review login, the Toss payout switch and
 * the store-build acknowledgement. rust: routes/setup.rs::{overview, put_business, put_review, clear_review,
 * review_summary, seed_review_samples, phone_in_use} and routes/setup/operator.rs.
 */
@RestController
public class SetupConsole {
    static final String BUSINESS_KEY = "business";
    /** App Review needs days, not hours; the account switches itself off after this. */
    static final long REVIEW_MAX_DAYS = 30;
    static final long REVIEW_DEFAULT_DAYS = 14;
    static final int REVIEW_CODE_LEN = 6;
    /** Name of the customer row the review login seeds. */
    static final String REVIEW_NAME = "리뷰 계정";
    /** Gangnam-gu, where the sample address sits. */
    static final String REVIEW_DISTRICT = "11680";
    static final long SAMPLE_PRICE = 120_000;
    static final String STORE_BUILD_KEY = "store_build";
    static final int MAX_BUILD_URL = 500;

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Config cfg;
    private final Guard guard;
    private final Owner owner;
    private final Providers providers;
    private final SetupCards cards;

    public SetupConsole(JdbcClient db, TransactionTemplate tx, Config cfg, Guard guard, Owner owner, Providers providers, SetupCards cards) {
        this.db = db;
        this.tx = tx;
        this.cfg = cfg;
        this.guard = guard;
        this.owner = owner;
        this.providers = providers;
        this.cards = cards;
    }

    private Object business() { return Json.settingOrEmpty(db, BUSINESS_KEY); }

    private void save(String key, Object value) {
        Sql.on(db, "INSERT INTO settings (key, value) VALUES ($1, $2) ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value, updated_at = now()",
                key, Sql.jsonb(value)).update();
    }

    /** Set by install.sh from MALKKEUM_HEARTBEAT_URL; the wizard shows a checklist item until it is. */
    static boolean heartbeatConfigured() {
        String v = System.getenv("HEARTBEAT_URL");
        return v != null && !RustStr.trim(v).isEmpty();
    }

    private Object reviewSummary() {
        Object v = Json.setting(db, Review.REVIEW_KEY);
        return v == null ? null : Json.obj("phone", Json.at(v, "phone"), "expires_at", Json.at(v, "expires_at"));
    }

    /** The integration cards of {@code sections} as the viewer may see them. */
    private List<Object> cardViews(Auth.Caller a, List<Integrations.Section> sections) {
        List<String[]> tests = db.sql("SELECT section, last_test::text, last_check::text FROM integration_settings")
                .query((rs, n) -> new String[] {rs.getString(1), rs.getString(2), rs.getString(3)}).list();
        boolean viewerIsOwner = owner.isOwner(a.id());
        // Only the developer may run a test at all.
        boolean mayRunTests = viewerIsOwner;
        List<Object> list = new ArrayList<>();
        for (Integrations.Section sec : sections) {
            String[] row = tests.stream().filter(t -> t[0].equals(sec.code())).findFirst().orElse(new String[3]);
            Object last = row[1] == null ? null : SerdeJson.parse(row[1]);
            Object check = row[2] == null ? null : SerdeJson.parse(row[2]);
            Integrations.LockState lock = Integrations.lockState(db, sec);
            Map<String, Object> c = cards.card(sec, last);
            // The latest check, passed or failed; rows from before last_check existed only have last_test.
            c.put("last_check", check != null ? check : last);
            c.put("can_test", mayRunTests && SetupCards.mayTest(lock, a.id(), viewerIsOwner));
            // Only the owner sees when an unlock window closes; anyone else would learn when the owner is editing.
            if (!viewerIsOwner) c.remove("unlock_expires_at");
            list.add(c);
        }
        return list;
    }

    /**
     * M4.2: the call desk cards (Delphicom, Centrex, CLEANUS bridge), kept out of the overview, and the addresses each
     * vendor calls. Admins read them; saving stays the developer's (PUT /v1/admin/setup/{section}).
     */
    @GetMapping("/v1/admin/call-desk/cards")
    public ResponseEntity<byte[]> callDeskCards(HttpServletRequest req) {
        Auth.Caller a = guard.admin(req);
        if (!Features.on(db, Features.CALL_DESK)) throw ApiError.notFound();
        String base = Brand.stripTrailingSlashes(cfg.publicBaseUrl()) + "/v1/webhooks/";
        return Http.json(200, Json.obj("cards", cardViews(a, Integrations.CALL_DESK_CARDS), "webhooks", Json.obj(
                "delphicom_start", base + "delphicom/call-start", "delphicom_end", base + "delphicom/call-end",
                "centrex_ring", base + "centrex/ring.html", "cleanus_orders", base + "cleanus/orders")));
    }

    /** Everything the wizard and the status page need in one call. */
    @GetMapping("/v1/admin/setup")
    public ResponseEntity<byte[]> overview(HttpServletRequest req) {
        Auth.Caller a = guard.admin(req);
        List<Object> list = cardViews(a, Integrations.ALL);
        long[] counts = db.sql("""
                SELECT (SELECT count(*) FROM staff WHERE active),
                        (SELECT count(*) FROM pros WHERE status = 'verified' AND kind = 'partner'),
                        (SELECT count(*) FROM services WHERE active),
                        (SELECT count(*) FROM bookings)""")
                .query((rs, n) -> new long[] {rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4)}).single();
        List<Object> gateways = cards.paymentGateways();
        String base = Brand.stripTrailingSlashes(cfg.publicBaseUrl());
        Map<String, Object> out = Json.obj(
                "business", business(),
                "store_build", storeBuild(),
                // The console shows the switch on when either is true; `env` means TOSS_PAYOUTS_ENABLED forces it on.
                "payout_toss_switch", Json.obj("on", Integrations.tossSwitchOn(db), "env", Integrations.tossEnvEnabled()),
                "review_account", reviewSummary(),
                "integrations", list,
                "counts", Json.obj("staff", counts[0], "verified_pros", counts[1], "active_services", counts[2], "bookings", counts[3]),
                "dev_mode", cfg.devMode(),
                // Only a flag: the ping URL is a secret-like address and stays on the host.
                "heartbeat_configured", heartbeatConfigured(),
                "public_base_url", cfg.publicBaseUrl(),
                "toss_webhook_url", base + "/v1/webhooks/toss",
                "toss_payments_webhook_url", base + "/v1/webhooks/tosspayments",
                "payment_gateways", gateways,
                "payment_gateway", gateways.isEmpty() ? null : Json.at(gateways.get(0), "code"),
                "payment_gateway_mode", gateways.isEmpty() ? null : Json.at(gateways.get(0), "mode"));
        return Http.json(200, out);
    }

    @PutMapping("/v1/admin/setup/business")
    public ResponseEntity<byte[]> putBusiness(HttpServletRequest req) {
        Auth.Caller a = guard.admin(req);
        Object input = Body.value(req);
        Object stored = business();
        Map<String, Object> value = BusinessProfile.keepAbsent(stored, input, BusinessProfile.cleanBusiness(cfg.publicBaseUrl(), input));
        if (value.get("logo_url") instanceof String logo && logo.startsWith("/files/") && !Uploads.ownedByStaff(db, List.of(logo))) {
            throw ApiError.badRequest("invalid_logo");
        }
        BusinessProfile.checkAssets(db, cfg.uploadDir(), value);
        // Admins keep the rest of the profile; the app-version floor, store links and site verification are the developer's.
        if (BusinessProfile.changesDeveloperField(stored, value)) guard.developer(req, a);
        save(BUSINESS_KEY, value);
        ConfigRoutes.invalidate();
        Business.invalidate();
        Ops.audit(db, a.role().asStr(), a.id(), "setup.business", BUSINESS_KEY, Map.of());
        return Http.json(200, value);
    }

    // ------------------------------------------------------------------ store-review login

    /** {@code #[serde(deny_unknown_fields)]}. */
    @JsonNaming(SnakeCaseStrategy.class)
    record ReviewAccount(@Req String phone, @Req String code, Optional<Long> days) {}

    /** True when a customer (other than the seeded review row), pro, team member or staff member holds the phone. */
    private boolean phoneInUse(String phone) {
        // shortcut: the seeded row is known by its name (no flag column), as in the Rust server.
        boolean customer = Boolean.TRUE.equals(Sql.on(db, "SELECT EXISTS (SELECT 1 FROM users WHERE phone = $1 AND name IS DISTINCT FROM $2)", phone, REVIEW_NAME)
                .query(Boolean.class).single());
        return customer || Boolean.TRUE.equals(Sql.on(db, """
                SELECT EXISTS (SELECT 1 FROM pros WHERE phone = $1)
                     OR EXISTS (SELECT 1 FROM team_members WHERE phone = $1)
                     OR EXISTS (SELECT 1 FROM staff WHERE phone = $1)""", phone).query(Boolean.class).single());
    }

    /** Two sample bookings (one upcoming, one completed) for the review account, only while it has none. Returns rows written. */
    private long seedReviewSamples(String phone) {
        Long n = tx.execute(s -> {
            UUID user = Sql.on(db, "INSERT INTO users (phone, name) VALUES ($1, $2) ON CONFLICT (phone) DO UPDATE SET phone = EXCLUDED.phone RETURNING id",
                    phone, REVIEW_NAME).query(UUID.class).single();
            boolean has = Boolean.TRUE.equals(Sql.on(db, "SELECT EXISTS (SELECT 1 FROM bookings WHERE user_id = $1)", user).query(Boolean.class).single());
            Optional<String> service = db.sql("SELECT code FROM services WHERE active ORDER BY sort_order LIMIT 1").query(String.class).optional();
            // No catalogue yet (or samples already there): nothing to add, the login still works.
            if (service.isEmpty() || has) {
                s.setRollbackOnly();
                return 0L;
            }
            Optional<Object[]> pro = db.sql("SELECT id, team_name FROM pros WHERE status = 'verified' AND kind = 'partner' ORDER BY created_at LIMIT 1")
                    .query((rs, i) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2)}).optional();
            LocalDate today = LocalDate.ofInstant(Instant.now().plus(9, ChronoUnit.HOURS), java.time.ZoneOffset.UTC);
            Map<String, Object> address = Json.obj("kind", "home", "label", "샘플 집", "road_address", "서울특별시 강남구 테헤란로 1", "detail", "101동 101호",
                    "size_pyeong", 20L);
            // (days from today, status): upcoming confirmed visit, then a completed one.
            for (long[] row : new long[][] {{3, 1}, {-7, 3}}) {
                String number = db.sql("SELECT 'BK' || to_char((now() AT TIME ZONE 'Asia/Seoul')::date, 'YYMM') || '-' || lpad(nextval('booking_number_seq')::text, 5, '0')")
                        .query(String.class).single();
                Sql.on(db, """
                        INSERT INTO bookings (id, number, user_id, service_code, address, district_code, visit_date, start_hour, status, pro_id, team_name, final_price, paid_amount, balance_paid, visit_notes)
                             VALUES ($1,$2,$3,$4,$5,$6,$7,10,$8,$9,$10,$11,$11,TRUE,'{}'::jsonb)""",
                        malkkeum.api.core.RequestId.uuidV7(), number, user, service.get(), Sql.jsonb(address), REVIEW_DISTRICT, Date.valueOf(today.plusDays(row[0])),
                        (short) row[1], pro.map(p -> p[0]).orElse(null), pro.map(p -> p[1]).orElse(null), SAMPLE_PRICE).update();
            }
            return 2L;
        });
        return n == null ? 0 : n;
    }

    /** Owner only, with a password step-up: the fixed-code login signs in without an SMS. */
    @PutMapping("/v1/admin/setup/review")
    public ResponseEntity<byte[]> putReview(HttpServletRequest req) {
        Auth.Caller a = guard.developerRank(req);
        ReviewAccount r = StaffRoutes.strict(req, ReviewAccount.class);
        guard.developer(req, a);
        String phone = Auth.normalizePhone(r.phone()).orElseThrow(() -> ApiError.badRequest("invalid_phone"));
        String code = RustStr.trim(r.code());
        if (code.length() != REVIEW_CODE_LEN || !code.chars().allMatch(c -> c >= '0' && c <= '9')) throw ApiError.badRequest("invalid_code");
        if (phoneInUse(phone)) throw ApiError.conflict("phone_in_use");
        long days = Math.max(1, Math.min(REVIEW_MAX_DAYS, r.days().orElse(REVIEW_DEFAULT_DAYS)));
        Instant expiresAt = Instant.now().plus(days, ChronoUnit.DAYS);
        long samples = seedReviewSamples(phone);
        Map<String, Object> value = Json.obj("phone", phone, "code_hash", Auth.otpHash(cfg.otpKey(), phone, code), "expires_at", SetupCards.rfc3339(expiresAt));
        save(Review.REVIEW_KEY, value);
        Ops.audit(db, a.role().asStr(), a.id(), "setup.review_account", phone, Json.obj("days", days, "samples", samples));
        owner.notify(a.id(), "owner.notice", "심사용 고정 코드 로그인을 켰어요");
        return Http.json(200, Json.obj("phone", phone, "expires_at", expiresAt.toString(), "samples", samples));
    }

    /** Owner only, with a password step-up, like switching it on. */
    @DeleteMapping("/v1/admin/setup/review")
    public ResponseEntity<byte[]> clearReview(HttpServletRequest req) {
        Auth.Caller a = guard.developer(req);
        Sql.on(db, "DELETE FROM settings WHERE key = $1", Review.REVIEW_KEY).update();
        Ops.audit(db, a.role().asStr(), a.id(), "setup.review_account_cleared", Review.REVIEW_KEY, Map.of());
        return Http.json(200, Json.obj("ok", true));
    }

    // ------------------------------------------------------------------ operator: payout switch and store builds

    record SwitchInput(@Req boolean on) {}

    /**
     * The owner's console switch for Toss payouts (TOSS_PAYOUTS_ENABLED still works). Switching off while the payout
     * card is in Toss mode would drop the card on reload, so the card goes manual first.
     */
    @PutMapping("/v1/admin/setup/payout/switch")
    public ResponseEntity<byte[]> putPayoutSwitch(HttpServletRequest req) {
        Auth.Caller a = guard.developer(req);
        Body.Parsed p = Body.struct(req, SwitchInput.class);
        SwitchInput i = Body.bind(p.node(), SwitchInput.class);
        p.end();
        boolean tossMode = providers.integ().payout().map(malkkeum.api.integrations.Integrations.PayoutSettings::mode).filter("toss"::equals).isPresent();
        if (!i.on() && tossMode && !Integrations.tossEnvEnabled()) throw ApiError.conflict("payout_in_toss_mode");
        Map<String, Object> value = Json.obj("on", i.on(), "by", a.id().toString(), "at", SetupCards.rfc3339(Instant.now()));
        save(Integrations.TOSS_SWITCH_KEY, value);
        Ops.audit(db, a.role().asStr(), a.id(), "setup.payout_switch", Integrations.TOSS_SWITCH_KEY, Json.obj("on", i.on()));
        owner.notify(a.id(), "owner.notice", i.on() ? "토스 지급 스위치를 켰어요" : "토스 지급 스위치를 껐어요");
        providers.reload();
        return Http.json(200, value);
    }

    static String hostOf(String url) {
        int sep = url.indexOf("://");
        String rest = sep >= 0 ? url.substring(sep + 3) : url;
        // split("://").nth(1): text after the first "://", up to the next one.
        int again = rest.indexOf("://");
        if (sep >= 0 && again >= 0) rest = rest.substring(0, again);
        int cut = rest.length();
        for (char c : new char[] {'/', ':'}) {
            int k = rest.indexOf(c);
            if (k >= 0 && k < cut) cut = k;
        }
        return rest.substring(0, cut);
    }

    /** What a store build bakes in: name, icon, colour, app ids, link hosts, API base. Missing rows count as empty. */
    Map<String, Object> snapshot() {
        Object b = business();
        Object links = Json.setting(db, "app_links");
        Object domains = Json.setting(db, "domains");
        List<Object> hosts = new ArrayList<>();
        hosts.add(hostOf(cfg.publicBaseUrl()));
        if (Json.at(domains, "aliases") instanceof List<?> aliases) {
            for (Object al : aliases) if (Json.at(al, "host") instanceof String h) hosts.add(h);
        }
        return Json.obj("name", Brand.nameOf(b), "short_name", Brand.shortOf(b), "store_icon", Json.at(b, "brand_assets", "store_1024"),
                "primary_color", Json.at(b, "primary_color"),
                "app_ids", Json.obj("android", Json.at(links, "android_packages"), "ios", Json.at(links, "ios_bundle_ids")),
                "app_link_hosts", hosts, "api_base", cfg.publicBaseUrl());
    }

    /** Items that differ between the last acknowledged build and now, in the console's words. */
    static List<String> changed(Object old, Object now) {
        Object[][] items = {{"name", new String[] {"name", "short_name"}}, {"icon", new String[] {"store_icon"}}, {"color", new String[] {"primary_color"}},
            {"app_ids", new String[] {"app_ids"}}, {"domain", new String[] {"app_link_hosts", "api_base"}}};
        List<String> out = new ArrayList<>();
        for (Object[] item : items) {
            for (String k : (String[]) item[1]) {
                if (!java.util.Objects.equals(Json.at(old, k), Json.at(now, k))) {
                    out.add((String) item[0]);
                    break;
                }
            }
        }
        return out;
    }

    /** {@code store_build} in GET /setup. The first read stores the current snapshot, so existing installs see no alarm. */
    Map<String, Object> storeBuild() {
        Map<String, Object> now = snapshot();
        Object row = Json.setting(db, STORE_BUILD_KEY);
        if (row == null) {
            Sql.on(db, "INSERT INTO settings (key, value) VALUES ($1, $2) ON CONFLICT (key) DO NOTHING", STORE_BUILD_KEY, Sql.jsonb(Json.obj("snapshot", now))).update();
            return Json.obj("changed", List.of(), "acked_at", null, "build_url", null);
        }
        return Json.obj("changed", changed(Json.at(row, "snapshot"), now), "acked_at", Json.at(row, "acked_at"), "build_url", Json.at(row, "build_url"));
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record AckInput(Optional<String> buildUrl) {}

    /** The owner says the store build is done; today's values become the new baseline. */
    @PostMapping("/v1/admin/setup/store-build/ack")
    public ResponseEntity<byte[]> ackStoreBuild(HttpServletRequest req) {
        Auth.Caller a = guard.developerRank(req);
        Body.Parsed p = Body.struct(req, AckInput.class);
        AckInput i = Body.bind(p.node(), AckInput.class);
        p.end();
        String url = i.buildUrl().map(RustStr::trim).filter(u -> !u.isEmpty()).orElse(null);
        if (url != null && (!url.startsWith("https://") || url.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_BUILD_URL
                || url.codePoints().anyMatch(RustStr::isWhitespace))) {
            throw ApiError.badRequest("invalid_link");
        }
        // A new store-build baseline is a developer write: the owner with a single-use step-up, spent after the input check.
        guard.developer(req, a);
        String ackedAt = SetupCards.rfc3339(Instant.now());
        Map<String, Object> value = Json.obj("snapshot", snapshot(), "acked_at", ackedAt, "acked_by", a.id().toString(), "build_url", url);
        save(STORE_BUILD_KEY, value);
        Ops.audit(db, a.role().asStr(), a.id(), "setup.store_build_ack", STORE_BUILD_KEY, Map.of());
        return Http.json(200, Json.obj("changed", List.of(), "acked_at", ackedAt, "build_url", url));
    }
}
