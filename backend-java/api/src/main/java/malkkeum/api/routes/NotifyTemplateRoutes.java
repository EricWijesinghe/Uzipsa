package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.Sql;
import malkkeum.api.i18n.I18n;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Guard;
import malkkeum.domain.Req;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;

/** Console: the owner's own text for notifications, per event and language. rust: routes/notify_templates.rs. */
@RestController
public class NotifyTemplateRoutes {
    static final List<String> LOCALES = List.of("ko", "en");
    static final int MAX_TITLE_CHARS = 40;
    static final int MAX_BODY_CHARS = 120;

    private final JdbcClient db;
    private final Guard guard;

    public NotifyTemplateRoutes(JdbcClient db, Guard guard) {
        this.db = db;
        this.guard = guard;
    }

    record TextInput(@Req String title, @Req String body) {}

    record PreviewInput(@Req String kind, @Req String locale, @Req String title, @Req String body) {}

    record Saved(String kind, String locale, String title, String body) {}

    @GetMapping("/v1/admin/notify-templates")
    public ResponseEntity<byte[]> listTemplates(HttpServletRequest req) {
        guard.admin(req);
        List<Saved> saved = db.sql("SELECT kind, locale, title, body FROM notify_templates")
                .query((rs, n) -> new Saved(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4))).list();
        List<Object> items = new ArrayList<>();
        for (I18n.Event ev : I18n.EVENTS) items.add(listing(ev, saved));
        return Http.json(200, Json.obj("items", items, "variables", List.of(I18n.BOOKING_NO, I18n.BRAND)));
    }

    /** One event: its label and placeholders, then per language the built-in text beside the owner's, if any. */
    static Map<String, Object> listing(I18n.Event ev, List<Saved> saved) {
        Map<String, Object> item = Json.obj("kind", ev.kind(), "label", ev.label(), "variables", ev.vars());
        for (String lang : LOCALES) {
            String[] d = I18n.defaultText(ev, lang);
            Object custom = saved.stream().filter(r -> r.kind().equals(ev.kind()) && r.locale().equals(lang)).findFirst()
                    .map(r -> (Object) Json.obj("title", r.title(), "body", r.body())).orElse(null);
            item.put(lang, Json.obj("default", Json.obj("title", d[0], "body", d[1]), "custom", custom));
        }
        return item;
    }

    static I18n.Event eventFor(String kind) {
        return I18n.event(kind).orElseThrow(() -> ApiError.badRequest("unknown_kind"));
    }

    static String localeFor(String locale) {
        for (String l : LOCALES) if (l.equals(locale)) return l;
        throw ApiError.badRequest("unknown_locale");
    }

    /** Checks one text with sample values, and returns it filled in. */
    static String checked(String text, int maxChars, Map<String, String> values) {
        if (text.isEmpty()) throw ApiError.badRequest("text_empty");
        if (text.codePointCount(0, text.length()) > maxChars) throw ApiError.badRequest("text_too_long");
        if (text.codePoints().anyMatch(c -> Character.getType(c) == Character.CONTROL)) throw ApiError.badRequest("invalid_text");
        try {
            return I18n.fill(text, values);
        } catch (I18n.TemplateError e) {
            throw ApiError.badRequest(e.code());
        }
    }

    /** Both texts, trimmed, checked against the event's allowed placeholders. */
    static String[] checkedPair(I18n.Event ev, String title, String body, String brand) {
        Map<String, String> values = I18n.sampleValues(ev.vars(), brand);
        return new String[] {checked(title, MAX_TITLE_CHARS, values), checked(body, MAX_BODY_CHARS, values)};
    }

    private String brandFor(String lang) { return Brand.nameFor(Business.value(db), lang); }

    @PostMapping("/v1/admin/notify-templates/preview")
    public ResponseEntity<byte[]> preview(HttpServletRequest req) {
        guard.admin(req);
        Body.Parsed parsed = Body.struct(req, PreviewInput.class);
        PreviewInput p = Body.bind(parsed.node(), PreviewInput.class);
        parsed.end();
        I18n.Event ev = eventFor(p.kind());
        String lang = localeFor(p.locale());
        String[] out = checkedPair(ev, RustStr.trim(p.title()), RustStr.trim(p.body()), brandFor(lang));
        return Http.json(200, Json.obj("title", out[0], "body", out[1]));
    }

    @PutMapping("/v1/admin/notify-templates/{kind}/{locale}")
    public ResponseEntity<byte[]> saveTemplate(HttpServletRequest req, @PathVariable("kind") String kind, @PathVariable("locale") String locale) {
        Auth.Caller st = guard.admin(req);
        Body.Parsed parsed = Body.struct(req, TextInput.class);
        TextInput t = Body.bind(parsed.node(), TextInput.class);
        parsed.end();
        I18n.Event ev = eventFor(kind);
        String lang = localeFor(locale);
        String title = RustStr.trim(t.title());
        String body = RustStr.trim(t.body());
        checkedPair(ev, title, body, brandFor(lang));
        Sql.on(db, """
                INSERT INTO notify_templates (kind, locale, title, body, updated_at) VALUES ($1, $2, $3, $4, now())
                 ON CONFLICT (kind, locale) DO UPDATE SET title = EXCLUDED.title, body = EXCLUDED.body, updated_at = now()""",
                ev.kind(), lang, title, body).update();
        Ops.audit(db, "staff", st.id(), "notify_template.update", ev.kind() + "/" + lang, Map.of());
        return Http.json(200, Json.obj("ok", true));
    }

    @DeleteMapping("/v1/admin/notify-templates/{kind}/{locale}")
    public ResponseEntity<byte[]> resetTemplate(HttpServletRequest req, @PathVariable("kind") String kind, @PathVariable("locale") String locale) {
        Auth.Caller st = guard.admin(req);
        I18n.Event ev = eventFor(kind);
        String lang = localeFor(locale);
        Sql.on(db, "DELETE FROM notify_templates WHERE kind = $1 AND locale = $2", ev.kind(), lang).update();
        Ops.audit(db, "staff", st.id(), "notify_template.reset", ev.kind() + "/" + lang, Map.of());
        return Http.json(200, Json.obj("ok", true));
    }
}
