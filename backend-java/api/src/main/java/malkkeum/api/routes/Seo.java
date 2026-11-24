package malkkeum.api.routes;

import java.util.Map;
import java.util.TreeMap;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.SerdeJson;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * Root-level search-engine verification files. rust: seo.rs::verification_file (route `/{file}`).
 * Mounted now because the catch-all shapes every one-segment 404 (ApiError with request_id, plus `allow: GET,HEAD`).
 */
// shortcut: the rest of seo.rs (service pages, sitemap, robots, notices feed) is not ported yet (phase 3).
@RestController
public class Seo {
    private static final String BUSINESS_KEY = "business";
    private static final String HTML = "text/html; charset=utf-8";

    private final JdbcClient db;

    public Seo(JdbcClient db) { this.db = db; }

    @GetMapping("/{file}")
    public ResponseEntity<String> verificationFile(@PathVariable String file) {
        if (!file.endsWith(".html")) throw ApiError.notFound();
        Object business = db.sql("SELECT value FROM settings WHERE key = ?").param(BUSINESS_KEY).query(String.class).optional()
                .map(SerdeJson::parse).orElseGet(TreeMap::new);
        for (String engine : new String[] {"google", "naver"}) {
            String token = text(business, engine + "_site_verification");
            if (token != null && file.equals(engine + token + ".html")) {
                return ResponseEntity.ok().header("content-type", HTML)
                        .body(engine + "-site-verification: " + engine + escapeHtml(token) + ".html\n");
            }
        }
        throw ApiError.notFound();
    }

    private static String text(Object v, String key) {
        if (v instanceof Map<?, ?> m && m.get(key) instanceof String s && !s.strip().isEmpty()) return s.strip();
        return null;
    }

    static String escapeHtml(String s) {
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&#39;");
                default -> out.append(c);
            }
        }
        return out.toString();
    }
}
