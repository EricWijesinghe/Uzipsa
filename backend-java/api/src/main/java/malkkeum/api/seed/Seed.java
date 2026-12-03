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
    /**
     * Card title and description per service (ko name, en name, ko description, en description), written into a new row's
     * content; existing rows got the same text from migrations 9913_service_texts.sql and 9928_quote_service_texts.sql. The owner edits them in the console.
     */
    static final Map<String, String[]> SERVICE_TEXTS = Map.ofEntries(
            Map.entry("studio", new String[] {"원룸", "Studio", "방 1개, 화장실 1개인 10평 이하 원룸을 2시간 동안 꼼꼼하게 청소해요.", "A 2-hour clean of a studio up to 10 pyeong: one room and one bathroom."}),
            Map.entry("bathroom", new String[] {"화장실", "Bathroom", "선반, 수전, 세면대와 변기의 안팎을 청소하고 바닥 물기까지 정리해요.", "Shelves, taps, basin and toilet inside and out, finished with a dry floor."}),
            Map.entry("kitchen", new String[] {"주방", "Kitchen", "싱크대, 가스레인지, 후드 겉면, 상판을 중심으로 주방을 집중 청소해요.", "Focused kitchen clean: sink, stove, hood exterior and counters."}),
            Map.entry("window", new String[] {"창문", "Window", "창문 안팎을 창 크기별 개수대로 청소해요", "Inside and outside of windows, priced per window size"}),
            Map.entry("mattress", new String[] {"매트리스", "Mattress", "전문 장비로 먼지, 진드기, 얼룩을 흡입하고 스팀으로 살균 세척해요.", "Pro equipment extracts dust, mites and stains, then steam-sanitises."}),
            Map.entry("aircon", new String[] {"에어컨", "Aircon", "분해 후 열교환기, 송풍팬, 필터를 고압 세척하고 살균으로 마무리해요.", "Disassembled, then coil, fan and filter pressure-washed and sanitised."}),
            Map.entry("sofa", new String[] {"소파", "Sofa", "소재에 맞는 세제로 오염을 분해하고 습식 추출 방식으로 세척해요.", "Fabric-matched cleaner breaks down dirt, then wet extraction lifts it out."}),
            Map.entry("disinfection", new String[] {"방역·소독", "Disinfection", "필요한 방역과 소독을 골라 주세요", "Choose the pest control and disinfection you need"}),
            Map.entry("move_out", new String[] {"이사", "Move-out", "이사 나가기 전, 짐을 뺀 집을 전문 청소팀이 장비를 가지고 방문해 청소해요.", "Before you move out, a pro team brings equipment and cleans the empty home."}),
            Map.entry("move_in", new String[] {"입주", "Move-in", "새 집에 들어가기 전, 전문 청소팀이 장비를 가지고 방문해 실내를 청소해요.", "Before you move in, a pro team brings equipment and cleans the new home."}),
            Map.entry("whole_home", new String[] {"집 전체", "Whole home", "살고 있는 집을 방·욕실·주방까지 구석구석 깊이 청소해요. 집 크기에 따라 바로 견적을 드려요.",
                    "A deep clean of the whole home you live in, rooms, bathrooms and kitchen. Instant quote by home size."}));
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
            String[] text = SERVICE_TEXTS.get(s.code());
            if (text != null) {
                content.put("name", Json.obj("ko", text[0], "en", text[1]));
                content.put("desc", Json.obj("ko", text[2], "en", text[3]));
            }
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
