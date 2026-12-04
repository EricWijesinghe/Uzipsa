package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Json;
import malkkeum.api.core.Query;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Integrations.Section;
import malkkeum.api.integrations.Providers;
import malkkeum.api.settingsregistry.SettingsRegistry;
import malkkeum.domain.cancelpolicy.CancelPolicy;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Public seller details (전자상거래법 제10조) and the brand/live-setting fragments the website pages include
 * server-side. Everything is escaped here; Caddy pastes it into the page as it is. rust: routes/seller.rs, routes/seller/live.rs.
 */
@RestController
public class SellerRoutes {
    private static final String CACHE_CONTROL = "public, max-age=300";
    /** The price cards follow a console save within a minute. */
    private static final String PRICE_GRID_CACHE = "public, max-age=60";
    private static final int BIZ_NO_DIGITS = 10;
    private static final String FTC_LOOKUP = "https://www.ftc.go.kr/bizCommPop.do";
    /** Single fields the legal pages put inline. */
    static final List<String> FIELDS = List.of("legal_name", "ceo", "registration_no", "mail_order_no", "address", "privacy_officer",
            "hosting_provider", "support_phone", "support_email");
    /** Shown for a field the owner has not filled in yet. Never a `[bracket]`. */
    static final String PENDING = "준비 중";
    /** Footer rows in order: field, Korean label (empty = the bare value). */
    private static final String[][] FOOTER_ROWS = {{"legal_name", ""}, {"ceo", "대표"}, {"registration_no", "사업자등록번호"},
        {"mail_order_no", "통신판매업 신고"}, {"address", "주소"}, {"privacy_officer", "개인정보 보호책임자"}, {"hosting_provider", "호스팅 제공자"}};
    private static final String NOT_CONFIGURED = "사업자 정보는 준비 중이에요. 고객센터로 문의해 주세요.";
    private static final String USED = "이용 중";
    private static final String NOT_USED = "현재 이용하지 않음";
    private static final String DEFAULT_FAVICON = "/assets/favicon.svg";
    private static final String DEFAULT_APPLE = "/assets/icon-192.png";
    private static final String DEFAULT_OG = "/assets/og-image.png";
    private static final String DEFAULT_ICON = "/assets/icon-512.png";
    static final String SITE_DESCRIPTION = "아파트 청소, 원룸 청소, 입주청소, 이사청소부터 에어컨·매트리스·소파 청소, 방역까지. 상담으로 집 상태를 확인하고 금액과 방문 일정을 안내해 드려요.";

    /** Database-read fragments by (database, field), kept as long as the business row (a page flood is no DB flood). */
    private record Fragment(long at, String html) {}
    private static final Map<String, Fragment> DB_FRAGMENTS = new HashMap<>();

    private final JdbcClient db;
    private final Config cfg;
    private final Providers providers;

    public SellerRoutes(JdbcClient db, Config cfg, Providers providers) {
        this.db = db;
        this.cfg = cfg;
        this.providers = providers;
    }

    @GetMapping("/v1/public/seller-info")
    public ResponseEntity<String> sellerInfo(HttpServletRequest req) {
        String field = Query.parse(req.getQueryString()).opt("field").orElse(null);
        Object business = Business.cached(db, cfg.databaseUrl());
        String body;
        if ("ld_json".equals(field)) {
            body = ldJson(cfg.publicBaseUrl(), business);
        } else {
            String html = anyFragment(business, field);
            if (html == null) throw ApiError.notFound();
            body = defuse(html);
        }
        return ResponseEntity.ok().header("content-type", "text/html; charset=utf-8")
                .header("cache-control", "price_grid".equals(field) ? PRICE_GRID_CACHE : CACHE_CONTROL).body(body);
    }

    /** Seller, brand or live-setting fragment; null for an unknown field. */
    private String anyFragment(Object business, String field) {
        if (field != null) {
            String html = brandFragment(cfg.publicBaseUrl(), business, field);
            if (html != null) return html;
            html = liveFragment(field);
            if (html != null) return html;
        }
        return fragment(business, field);
    }

    /** Caddy renders included text as a template again, so a `{{` typed into the console must never reach it. */
    static String defuse(String html) { return html.replace("{", "&#123;").replace("}", "&#125;"); }

    /** A brand file's public path (`/v1/files/x`), or the built-in default. */
    private static String assetPath(Object b, String slot, String fallback) {
        String p = Json.str(b, "brand_assets", slot);
        return p == null ? fallback : Brand.publicUrl("", p);
    }

    static final String WHITE = "#FFFFFF";
    /** The website's dark text colour, for labels on a light 버튼 채움. */
    static final String LABEL_INK = "#17232C";
    static final double TEXT_CONTRAST = 4.5;

    /** 버튼 채움 (`fill_color`) when set, else the 대표색 as before the two were split. rust: live.rs::fill_of. */
    static String fillOf(Object b) {
        for (String k : List.of("fill_color", "primary_color")) {
            String c = Json.text(b, k);
            if (c != null && isHexColor(c)) return c;
        }
        return Brand.DEFAULT_COLOR;
    }

    private static double channel(int c) {
        double s = c / 255.0;
        return s <= 0.04045 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
    }

    static double luminance(String hex) {
        int n = Integer.parseInt(hex.substring(1), 16);
        return 0.2126 * channel((n >> 16) & 255) + 0.7152 * channel((n >> 8) & 255) + 0.0722 * channel(n & 255);
    }

    static double contrast(String a, String b) {
        double x = luminance(a), y = luminance(b);
        return (Math.max(x, y) + 0.05) / (Math.min(x, y) + 0.05);
    }

    /** Label on a fill: white at normal-text contrast, else whichever of ink and white reads better (as the apps). */
    static String readableOn(String fill) {
        if (contrast(fill, WHITE) >= TEXT_CONTRAST) return WHITE;
        return contrast(fill, LABEL_INK) >= contrast(fill, WHITE) ? LABEL_INK : WHITE;
    }

    /** Fields that need only the profile and the base URL; null for any other field. rust: live.rs::brand_fragment. */
    static String brandFragment(String rawBase, Object b, String field) {
        String base = Brand.stripTrailingSlashes(rawBase);
        return switch (field) {
            case "name" -> Seo.escapeHtml(Brand.nameOf(b));
            case "name_en" -> Seo.escapeHtml(Brand.nameFor(b, "en"));
            case "short_name" -> Seo.escapeHtml(Brand.shortOf(b));
            case "tagline", "tagline_en" -> Seo.escapeHtml(orEmpty(Json.text(b, field)));
            case "base_url" -> Seo.escapeHtml(base);
            case "primary_color" -> {
                String c = Json.text(b, "primary_color");
                yield c != null && isHexColor(c) ? c : Brand.DEFAULT_COLOR;
            }
            case "fill_color" -> fillOf(b);
            case "fill_label" -> {
                String f = Json.text(b, "fill_color");
                // Unset, buttons are the 대표색 with the white label the website has always used.
                yield f != null && isHexColor(f) ? readableOn(f) : WHITE;
            }
            case "logo_img" -> {
                String l = Json.text(b, "logo_url");
                yield l == null ? "" : "<img src=\"" + Seo.escapeHtml(Brand.publicUrl(base, l)) + "\" alt=\"\">";
            }
            case "favicon" -> Seo.escapeHtml(assetPath(b, "favicon_32", DEFAULT_FAVICON));
            case "apple_icon" -> Seo.escapeHtml(assetPath(b, "apple_180", DEFAULT_APPLE));
            case "og_image" -> Seo.escapeHtml(base + assetPath(b, "og_1200", DEFAULT_OG));
            case "ld_json" -> ldJson(base, b);
            case "verify_meta" -> String.join("\n", Seo.verificationTokens(b).stream()
                    .map(t -> "<meta name=\"" + t[0] + "\" content=\"" + Seo.escapeHtml(t[1]) + "\">").toList());
            case "privacy_email" -> {
                String e = Json.text(b, "company", "privacy_email");
                if (e == null) e = Json.text(b, "support_email");
                yield Seo.escapeHtml(e == null ? PENDING : e);
            }
            default -> null;
        };
    }

    private static String orEmpty(String s) { return s == null ? "" : s; }

    /** rust: setup.rs::is_hex_color — `#` and six hex digits. */
    static boolean isHexColor(String s) {
        return s.length() == 7 && s.startsWith("#") && s.substring(1).chars().allMatch(c -> Character.digit(c, 16) >= 0 && c < 128);
    }

    /** The website's JSON-LD block (WebSite, LocalBusiness, Service) with absolute URLs and the logo. */
    static String ldJson(String base, Object b) {
        String name = Brand.nameOf(b);
        String icon = base + assetPath(b, "icon_512", DEFAULT_ICON);
        Map<String, Object> area = Json.obj("@type", "AdministrativeArea", "name", "서울특별시");
        Map<String, Object> local = Json.obj("@type", "LocalBusiness", "@id", base + "/#business", "name", name, "url", base + "/",
                "image", icon, "logo", icon, "description", SITE_DESCRIPTION, "areaServed", area, "priceRange", "₩₩");
        String phone = Json.text(b, "support_phone");
        if (phone != null) local.put("telephone", phone);
        Map<String, Object> doc = Json.obj("@context", "https://schema.org", "@graph", List.of(
                Json.obj("@type", "WebSite", "@id", base + "/#website", "name", name, "url", base + "/", "inLanguage", List.of("ko", "en")),
                local,
                Json.obj("@type", "Service", "name", "홈클리닝", "serviceType", "가정 청소", "areaServed", Json.obj("@type", "AdministrativeArea", "name", "서울특별시"),
                        "provider", Json.obj("@id", base + "/#business"), "url", base + "/#services")));
        String body = SerdeJson.write(doc).replace("<", "\\u003c").replace("{{", "{\\u007b");
        return "<script type=\"application/ld+json\">" + body + "</script>";
    }

    /** The cancellation rules as `<li>` rows, worded as the terms page has always worded them. */
    static String cancelRows(CancelPolicy policy) {
        StringBuilder rows = new StringBuilder();
        for (CancelPolicy.Tier t : policy.tiers()) {
            String when = t.minDays() == 0 ? "방문 당일 취소" : t.minDays() > 0 ? "방문일 " + t.minDays() + "일 전까지 취소" : "방문 후";
            String what = t.percent() == null ? "앱에서 취소 불가, 상담팀 확인 후 처리"
                    : t.percent() == 0 ? "전액 환불" : "결제 금액의 " + t.percent() + "% 취소 수수료 (최소 " + Seo.krw(policy.minFee()) + ")";
            rows.append("<li>").append(when).append(": ").append(what).append("</li>");
        }
        return rows.toString();
    }

    /** A published legal text as escaped paragraphs under its title; empty when there is none. */
    static String legalHtml(Object title, Object body) {
        String text = ko(Json.at(body, "text"));
        if (text.isEmpty()) return "";
        List<String> paras = java.util.Arrays.stream(text.split("\n\n", -1)).map(malkkeum.api.core.RustStr::trim).filter(p -> !p.isEmpty())
                .map(p -> "<p>" + Seo.escapeHtml(p).replace("\n", "<br>") + "</p>").toList();
        return "\n    <h1>" + Seo.escapeHtml(ko(title)) + "</h1>\n    " + String.join("\n    ", paras) + "\n";
    }

    private static String ko(Object v) {
        String s = v instanceof String str ? str : Json.str(v, "ko");
        return s == null ? "" : malkkeum.api.core.RustStr.trim(s);
    }

    private String legal(String slug) {
        return Sql.on(db, """
                SELECT title, body FROM content_items
                         WHERE kind = 'legal' AND slug = $1 AND active AND (starts_at IS NULL OR starts_at <= now()) AND (ends_at IS NULL OR ends_at > now())
                         ORDER BY sort_order, created_at DESC LIMIT 1""", slug)
                .query((rs, n) -> legalHtml(SerdeJson.parse(rs.getString(1)), SerdeJson.parse(rs.getString(2)))).optional().orElse("");
    }

    private String used(Section sec) { return providers.integ().has(sec) ? USED : NOT_USED; }

    private String fromDb(String field) {
        String key = cfg.databaseUrl() + "\n" + field;
        synchronized (DB_FRAGMENTS) {
            Fragment f = DB_FRAGMENTS.get(key);
            if (f != null && System.nanoTime() - f.at < Business.TTL_NANOS) return f.html;
        }
        String html = switch (field) {
            case "cancel_policy" -> cancelRows(PolicyRoutes.loadCancelPolicy(db).policy());
            case "legal_terms" -> legal("terms");
            case "legal_privacy" -> legal("privacy");
            case "legal_location" -> legal("location-terms");
            case "price_grid" -> PriceGrid.html(db);
            case "seo_links" -> Seo.seoLinks(Seo.services(db));
            default -> Long.toString(SettingsRegistry.getInt(db, cfg, field));
        };
        synchronized (DB_FRAGMENTS) {
            DB_FRAGMENTS.put(key, new Fragment(System.nanoTime(), html));
        }
        return html;
    }

    /** Forget every cached fragment; called when the owner saves legal texts, the cancel policy, a service or a settings group. */
    public static void invalidateFragments() {
        synchronized (DB_FRAGMENTS) {
            DB_FRAGMENTS.clear();
        }
    }

    /** Fields that read live settings; null for a field this module does not know. rust: live.rs::live_fragment. */
    private String liveFragment(String field) {
        return switch (field) {
            case "cancel_policy", "upload_orphan_days", "legal_terms", "legal_privacy", "legal_location" -> fromDb(field);
            case "uses_toss" -> used(Section.TOSS_PAYMENTS);
            case "uses_solapi" -> used(Section.SOLAPI);
            case "uses_fcm" -> used(Section.PUSH);
            case "uses_backup" -> used(Section.BACKUP);
            case "uses_juso" -> used(Section.JUSO);
            case "price_grid", "seo_links" -> fromDb(field);
            case "payment_terms" -> paymentTerms("percent".equals(SettingsRegistry.getText(db, cfg, "deposit_mode")),
                    SettingsRegistry.getInt(db, cfg, "deposit_percent"));
            default -> null;
        };
    }

    /** Terms 제4조 (예약과 결제) as the owner's deposit_mode has it. rust: live.rs::payment_terms. */
    static String paymentTerms(boolean percent, long share) {
        if (!percent) return "예약은 결제가 완료된 때 확정됩니다. 견적형 서비스(이사·입주 청소 등)는 견적 확인 후 예약금 결제로 확정되고, 잔금은 작업 완료 후 결제합니다.";
        return "예약은 상담 후 안내된 확정 금액의 " + share + "%를 예약금으로 결제한 때 확정되고, 잔금은 작업 완료 후 결제합니다."
                + " 쿠폰 할인은 잔금에서 먼저 빠지고, 포인트는 잔금 결제에만 쓸 수 있습니다. 취소와 환불은 제5조에 따라 결제한 금액을 기준으로 합니다.";
    }

    /** Stored value of a field, trimmed; blank or missing counts as not configured. */
    private static String valueOf(Object business, String field) {
        return field.equals("support_phone") || field.equals("support_email") ? Json.text(business, field) : Json.text(business, "company", field);
    }

    /** The fragment for one field, or the footer block when no field is given; null for an unknown field. */
    static String fragment(Object business, String field) {
        if (field == null) return footerBlock(business);
        if (field.equals("bizcheck")) return ftcLink(business);
        if (!FIELDS.contains(field)) return null;
        return fieldHtml(field, valueOf(business, field));
    }

    private static String fieldHtml(String field, String v) {
        if (v == null) return PENDING;
        return switch (field) {
            case "support_phone" -> {
                StringBuilder tel = new StringBuilder();
                v.chars().filter(c -> (c >= '0' && c <= '9') || c == '+').forEach(c -> tel.append((char) c));
                yield "<a href=\"tel:" + Seo.escapeHtml(tel.toString()) + "\">" + Seo.escapeHtml(v) + "</a>";
            }
            case "support_email" -> "<a href=\"mailto:" + Seo.escapeHtml(v) + "\">" + Seo.escapeHtml(v) + "</a>";
            default -> Seo.escapeHtml(v);
        };
    }

    private static String footerBlock(Object business) {
        boolean configured = java.util.Arrays.stream(FOOTER_ROWS).anyMatch(r -> valueOf(business, r[0]) != null);
        if (!configured) return "<span>" + Seo.escapeHtml(NOT_CONFIGURED) + "</span>";
        StringBuilder out = new StringBuilder();
        for (String[] row : FOOTER_ROWS) {
            String value = valueOf(business, row[0]);
            String v = value == null ? PENDING : value;
            out.append("<span>").append(Seo.escapeHtml(row[1].isEmpty() ? v : row[1] + " " + v)).append("</span>");
        }
        return out.append(ftcLink(business)).toString();
    }

    /** The 사업자정보확인 link (FTC lookup); with a 10-digit registration number it opens that seller's record. */
    private static String ftcLink(Object business) {
        String reg = valueOf(business, "registration_no");
        StringBuilder digits = new StringBuilder();
        if (reg != null) reg.chars().filter(c -> c >= '0' && c <= '9').forEach(c -> digits.append((char) c));
        String href = digits.length() == BIZ_NO_DIGITS ? FTC_LOOKUP + "?wrkr_no=" + digits : FTC_LOOKUP;
        return "<a href=\"" + Seo.escapeHtml(href) + "\" target=\"_blank\" rel=\"noopener\" data-t=\"c_bizcheck\">사업자정보확인</a>";
    }
}
