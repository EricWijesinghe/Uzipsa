package malkkeum.api.routes;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import malkkeum.api.core.Json;
import malkkeum.api.core.SerdeJson;
import malkkeum.domain.Serde;
import malkkeum.domain.catalog.Catalog;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The website's price cards, rendered from the live services table into the served home page (seller-info field
 * {@code price_grid}), so visitors without JavaScript and crawlers see the same cards and prices the console set.
 * The markup and the rules below mirror renderServices() in website/assets/site.js; website/tests/site.test.mjs checks both.
 */
final class PriceGrid {
    private static final Logger LOG = LoggerFactory.getLogger(PriceGrid.class);
    static final String GENERIC = "청소 서비스";
    /** Tile tints per service: HUES in site.js. */
    static final Map<String, String> HUES = Map.ofEntries(
            Map.entry("studio", "#1E9EBA"), Map.entry("kitchen", "#FF7A59"), Map.entry("bathroom", "#19C39A"),
            Map.entry("mattress", "#8B5CF6"), Map.entry("aircon", "#0EA5E9"), Map.entry("sofa", "#E11D74"),
            Map.entry("move_out", "#F59E0B"), Map.entry("move_in", "#10B981"), Map.entry("whole_home", "#3B82F6"),
            Map.entry("window", "#06B6D4"), Map.entry("disinfection", "#65A30D"));
    /** Services that share one art (else svc_<code>): ART in site.js. */
    static final Map<String, String> ART = Map.of("move_in", "svc_move", "move_out", "svc_move");
    /** Art that ships in website/assets/icons3d/: ICONS in site.js. */
    static final Set<String> ICONS = Set.of("svc_aircon", "svc_bathroom", "svc_disinfection", "svc_kitchen", "svc_mattress", "svc_move", "svc_sofa",
            "svc_studio", "svc_whole_home", "svc_window");
    private static final String ICON_KEY = "^[a-z][a-z0-9_]{1,39}$";

    private PriceGrid() {}

    /** Every active service, in the console's order; a row that does not decode is left out, never the page. */
    static String html(JdbcClient db) {
        // to_jsonb(s)->>'icon' reads an icon column if one exists, else null; content.icon is the other place an icon can live.
        List<Object[]> rows = db.sql("SELECT code, pricing::text, content::text, to_jsonb(s)->>'icon' FROM services s WHERE active ORDER BY sort_order, code")
                .query((rs, n) -> new Object[] {rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4)}).list();
        StringBuilder h = new StringBuilder();
        for (Object[] r : rows) {
            try {
                Object content = SerdeJson.parse((String) r[2]);
                Object icon = r[3] != null && !((String) r[3]).isBlank() ? r[3] : Json.at(content, "icon");
                h.append(card((String) r[0], Serde.read((String) r[1], Catalog.Pricing.class), content, icon));
            } catch (RuntimeException e) {
                LOG.warn("price grid skips a service whose row does not decode code={} error={}", r[0], e.getMessage());
            }
        }
        return h.toString();
    }

    /** One card: the from price with 부터, or 방문 견적 for a quote service. */
    static String card(String code, Catalog.Pricing pricing, Object content, Object icon) {
        Long from = fromPrice(pricing);
        String name = Seo.localized(Json.at(content, "name"));
        Object descV = Json.at(content, "desc");
        String desc = Seo.localized(descV != null ? descV : Json.at(content, "description"));
        return new StringBuilder("<article class=\"card reveal in\" style=\"--hue: ").append(HUES.getOrDefault(code, "var(--brand)"))
                .append("\"><div class=\"shine\"></div>\n<div class=\"glyph\" aria-hidden=\"true\"><img class=\"icon3d\" src=\"")
                .append(Seo.escapeHtml(iconSrc(code, icon)))
                .append("\" alt=\"\" width=\"72\" height=\"72\" loading=\"lazy\" decoding=\"async\"></div>\n<h3>")
                .append(Seo.escapeHtml(name.isEmpty() ? GENERIC : name)).append("</h3><p>").append(Seo.escapeHtml(desc)).append("</p><div class=\"price\">")
                .append(from == null ? "방문 견적" : won(from) + " <small>부터</small>").append("</div></article>\n").toString();
    }

    /** A fixed price, or the cheapest option of a unit or counts service; null for a quote: fromPrice() in site.js. */
    static Long fromPrice(Catalog.Pricing p) {
        return switch (p) {
            case Catalog.Pricing.Fixed f -> Long.valueOf(f.price().value());
            case Catalog.Pricing.Unit u -> cheapest(u.units());
            case Catalog.Pricing.Counts c -> cheapest(c.units());
            case Catalog.Pricing.Quote q -> null;
        };
    }

    private static Long cheapest(List<Catalog.UnitOption> units) {
        return units.stream().map(x -> x.price().value()).min(Long::compare).orElse(null);
    }

    /** Intl ko-KR KRW as the browser writes it: ₩45,000. */
    static String won(long n) { return String.format(Locale.ROOT, "₩%,d", n); }

    /**
     * Uploaded art (an https or same-origin address; a stored /files/ path is served under /v1), a bundled key with or
     * without its svc_ prefix, else the service's own art, else the generic house. art() in site.js.
     */
    static String iconSrc(String code, Object icon) {
        Object v = icon instanceof Map<?, ?> m ? (m.get("url") != null ? m.get("url") : m.get("key")) : icon;
        if (v instanceof String s && !s.isBlank()) {
            s = s.strip();
            if (s.startsWith("/files/")) return "/v1" + s;
            if (s.startsWith("https://") || (s.startsWith("/") && !s.startsWith("//"))) return s;
            if (s.matches(ICON_KEY)) {
                if (ICONS.contains(s)) return "/assets/icons3d/" + s + ".webp";
                if (ICONS.contains("svc_" + s)) return "/assets/icons3d/svc_" + s + ".webp";
            }
        }
        return "/assets/icons3d/" + ART.getOrDefault(code, ICONS.contains("svc_" + code) ? "svc_" + code : "svc_whole_home") + ".webp";
    }
}
