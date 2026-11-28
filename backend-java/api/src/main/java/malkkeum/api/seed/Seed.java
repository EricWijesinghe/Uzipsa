package malkkeum.api.seed;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import malkkeum.api.core.Config;
import malkkeum.api.core.Json;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Passwords;
import malkkeum.domain.Serde;
import malkkeum.domain.catalog.Catalog;
import malkkeum.domain.quote.Quote.QuoteFormula;
import malkkeum.domain.servicegroup.ServiceGroup;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Idempotent first-run data the server writes on start: the default catalogue, quote formula, payment methods, slot
 * capacity, the optional seed admin and the welcome banner and FAQ. rust: seed.rs.
 */
// shortcut: only `api demo` calls this so far; the server's startup seed is wired by the phase that owns startup (Main).
public final class Seed {
    private static final int DEFAULT_SLOT_CAPACITY = 6;
    public static final List<String> SEED_ORDER = List.of("studio", "move_out", "move_in", "bathroom", "kitchen", "whole_home", "window", "mattress", "aircon",
            "sofa", "disinfection");
    private static final Map<String, String> SEED_BADGES = Map.of("mattress", "new", "aircon", "hot");
    /** rust: routes/payments.rs METHODS, in order. */
    private static final List<String> METHODS = List.of("card", "kakaopay", "naverpay", "tosspay", "payco", "samsungpay", "applepay", "transfer", "virtual_account",
            "phone");
    private static final short[] SLOT_HOURS = {8, 9, 13, 14};

    private Seed() {}

    private static Map<String, Object> oldWelcomeTitle() {
        return Json.obj("ko", "첫 예약 쿠폰 2장 받기", "en", "2 welcome coupons for your first booking", "ja", "初回予約クーポン2枚", "zh", "首单优惠券2张",
                "vi", "2 phiếu giảm giá cho lần đặt đầu");
    }

    public static Map<String, Object> welcomeTitle() { return Json.obj("ko", "첫 청소 웰컴 쿠폰팩 즉시 지급", "en", "Welcome coupon pack for your first clean, issued now"); }

    public static Map<String, Object> welcomeBody() {
        return Json.obj("theme", "sun", "link", "coupons", "text", Json.obj("ko", "신규 고객 웰컴 쿠폰", "en", "Welcome coupon for new customers"),
                "card", Json.obj("label", Json.obj("ko", "웰컴 혜택", "en", "Welcome gift"), "value", Json.obj("ko", "15,000 원", "en", "₩15,000")));
    }

    private static Object serde(Object v) { return SerdeJson.parse(Serde.MAPPER.writeValueAsString(v)); }

    public static void run(JdbcClient db, Config cfg) {
        for (Catalog.Service s : Catalog.defaultCatalog()) {
            // Unlisted codes go after the brief's eight, in catalogue order.
            int order = SEED_ORDER.indexOf(s.code());
            if (order < 0) order = SEED_ORDER.size();
            Map<String, Object> content = new TreeMap<>();
            if (SEED_BADGES.containsKey(s.code())) content.put("badge", SEED_BADGES.get(s.code()));
            if (ServiceGroup.hiddenFromHome(s.code())) content.put("hidden_from_home", true);
            Sql.on(db, "INSERT INTO services (code, pricing, needs_preparation, max_pyeong, sort_order, content, group_code) VALUES ($1,$2,$3,$4,$5,$6,$7) ON CONFLICT (code) DO NOTHING",
                    s.code(), Sql.jsonb(serde(s.pricing())), s.needsPreparation(), s.maxPyeong() == null ? null : (short) (int) s.maxPyeong(), order,
                    Sql.jsonb(content), ServiceGroup.defaultGroupOf(s.code()).orElse(null)).update();
        }
        Sql.on(db, "INSERT INTO settings (key, value) VALUES ('quote_formula', $1) ON CONFLICT DO NOTHING", Sql.jsonb(serde(QuoteFormula.defaults()))).update();
        // Every payment method starts enabled; admin switches them off in the console.
        Sql.on(db, "INSERT INTO settings (key, value) VALUES ('payment_methods', $1) ON CONFLICT DO NOTHING", Sql.jsonb(METHODS)).update();
        for (short h : SLOT_HOURS) {
            Sql.on(db, "INSERT INTO slot_capacity (start_hour, capacity) VALUES ($1, $2) ON CONFLICT DO NOTHING", h, DEFAULT_SLOT_CAPACITY).update();
        }
        cfg.seedAdmin().ifPresent(a -> Sql.on(db,
                "INSERT INTO staff (email, name, password_hash, role) VALUES ($1, 'Admin', $2, 'admin') ON CONFLICT (email) DO NOTHING",
                a.email(), Passwords.hashPassword(a.password())).update());
        // FAQ rows come from a migration before this runs on a fresh database, so only non-FAQ content counts here.
        boolean hasContent = db.sql("SELECT EXISTS (SELECT 1 FROM content_items WHERE kind <> 'faq')").query(Boolean.class).single();
        if (!hasContent) {
            Sql.on(db, "INSERT INTO content_items (kind, title, body, sort_order) VALUES ('banner', $1, $2, 0)", Sql.jsonb(welcomeTitle()), Sql.jsonb(welcomeBody()))
                    .update();
            Map<String, Object> faq = Json.obj("ko", "취소는 언제까지 무료인가요?", "en", "Until when can I cancel for free?");
            Map<String, Object> answer = Json.obj("ko", "방문 2일 전까지 무료로 취소할 수 있어요.", "en", "Free cancellation up to 2 days before the visit.");
            Sql.on(db, "INSERT INTO content_items (kind, title, body, sort_order) VALUES ('faq', $1, $2, 0)", Sql.jsonb(faq), Sql.jsonb(Json.obj("text", answer)))
                    .update();
        }
        // Upgrade: only a banner still carrying the exact old seeded title; an edited one is the owner's.
        Sql.on(db, "UPDATE content_items SET title = $1, body = body || $3 WHERE kind = 'banner' AND title = $2", Sql.jsonb(welcomeTitle()),
                Sql.jsonb(oldWelcomeTitle()), Sql.jsonb(welcomeBody())).update();
    }
}
