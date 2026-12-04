package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Guard;
import malkkeum.domain.Req;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * 서비스 지역 (console › 서비스 가격): the office's service areas, each one 시·군·구 picked from the nationwide list. They
 * are the {@code regions} rows (9071) with the district code as their legal-dong prefix, so the search pages and the
 * sitemap (Seo.places), the address search's {@code in_service_area} note and the booking list's area filter follow
 * them at once. Staff read; admins save the whole ordered list. A row left out is switched off, never deleted (price
 * rows and calls point at it). Java only: the Rust build has no console screen for it.
 */
@RestController
public class ServiceAreaRoutes {
    static final int MAX_AREAS = 500;
    static final int NAME_CHARS = 40;
    static final int NAME_EN_CHARS = 60;

    /** One 시·군·구 of the list: its code (5 digits, or 4 for a city with 일반구), names, and the names a new area starts with. */
    record District(String code, String name, String nameEn, String label, String labelEn) {}

    record Province(String code, String name, String nameEn, List<District> districts) {}

    static final List<Province> KOREA = load();

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Guard guard;

    public ServiceAreaRoutes(JdbcClient db, TransactionTemplate tx, Guard guard) {
        this.db = db;
        this.tx = tx;
        this.guard = guard;
    }

    /** regions/kr-districts.tsv: a 2-digit row starts a 시·도, the rows under it are its 시·군·구. */
    static List<Province> load() {
        List<Province> out = new ArrayList<>();
        try (InputStream in = ServiceAreaRoutes.class.getResourceAsStream("/regions/kr-districts.tsv");
             BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            for (String line; (line = r.readLine()) != null; ) {
                if (line.isBlank() || line.startsWith("#")) continue;
                String[] f = line.split("\t");
                if (f[0].length() == 2) {
                    out.add(new Province(f[0], f[1], f[2], new ArrayList<>()));
                    continue;
                }
                Province p = out.get(out.size() - 1);
                // A 구 of a metropolitan city is named with its city (광주 남구): 남구 alone is in five cities.
                boolean metro = p.name().endsWith("광역시") || p.name().endsWith("특별시");
                String label = metro ? p.name().replaceAll("(광역시|특별시)$", "") + " " + f[1] : f[1];
                p.districts().add(new District(f[0], f[1], f[2], label, metro ? f[2] + ", " + p.nameEn() : f[2]));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out;
    }

    static District district(String code) {
        for (Province p : KOREA) for (District d : p.districts()) if (d.code().equals(code)) return d;
        return null;
    }

    /** The page code of a new area: province page code + English name, e.g. jeonnam-naju-si, gwangju-nam-gu. */
    static String slug(District d) {
        String province = d.code().startsWith("11") ? "seoul" : AddressRoutes.provinceOf(d.code());
        return province + "-" + d.nameEn().toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
    }

    /** The prefixes an area covers: its code, and for 강원/전북 the code from before 51/52 that older addresses carry. */
    static List<String> prefixes(String code) {
        if (code.startsWith("51")) return List.of(code, "42" + code.substring(2));
        if (code.startsWith("52")) return List.of(code, "45" + code.substring(2));
        return List.of(code);
    }

    private Object items() {
        return SerdeJson.parse(db.sql("""
                SELECT COALESCE(jsonb_agg(jsonb_build_object('code', r.code, 'name', r.name, 'name_en', r.name_en, 'sort', r.sort, 'active', r.active,
                         'districts', (SELECT COALESCE(jsonb_agg(d.dong_prefix ORDER BY d.dong_prefix), '[]'::jsonb) FROM region_dongs d WHERE d.region_code = r.code))
                         ORDER BY r.sort, r.code), '[]'::jsonb)::text FROM regions r""").query(String.class).single());
    }

    private Object body() {
        List<Object> provinces = new ArrayList<>();
        for (Province p : KOREA) {
            List<Object> ds = p.districts().stream().map(d -> (Object) Json.obj("code", d.code(), "name", d.name(), "name_en", d.nameEn(),
                    "label", d.label(), "label_en", d.labelEn())).toList();
            provinces.add(Json.obj("code", p.code(), "name", p.name(), "name_en", p.nameEn(), "districts", ds));
        }
        return Json.obj("items", items(), "provinces", provinces);
    }

    /** The areas in their order (switched-off ones too) and the nationwide 시·도 › 시·군·구 list to add from. */
    @GetMapping("/v1/admin/service-areas")
    public ResponseEntity<byte[]> list(HttpServletRequest req) {
        guard.staff(req);
        return Http.json(200, body());
    }

    /** {@code code} names an area already saved; {@code district} adds one from the list (or switches its old row back on). */
    @JsonNaming(SnakeCaseStrategy.class)
    record AreaInput(String code, String district, @Req String name, String nameEn, @Req boolean active) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record AreasInput(@Req List<AreaInput> items) {}

    /** A saved row: the code, the district to add (null for a row already saved), trimmed names. */
    record Area(String code, String district, String name, String nameEn, boolean active) {}

    /** The input checked: names present and short, each district on the list, no area twice. 400 invalid_service_area otherwise. */
    static List<Area> check(AreasInput in) {
        if (in.items().size() > MAX_AREAS) throw ApiError.badRequest("invalid_service_area");
        List<Area> out = new ArrayList<>();
        Set<String> codes = new HashSet<>();
        for (AreaInput a : in.items()) {
            String name = a.name() == null ? "" : RustStr.trim(a.name());
            String en = a.nameEn() == null ? "" : RustStr.trim(a.nameEn());
            District d = a.district() == null ? null : district(a.district());
            boolean oneKey = (a.code() == null) != (a.district() == null);
            String code = a.code() != null ? a.code() : d == null ? null : slug(d);
            if (!oneKey || code == null || name.isEmpty() || name.codePointCount(0, name.length()) > NAME_CHARS
                    || en.codePointCount(0, en.length()) > NAME_EN_CHARS || !codes.add(code)) {
                throw ApiError.badRequest("invalid_service_area");
            }
            out.add(new Area(code, d == null ? null : d.code(), name, en.isEmpty() ? null : en, a.active()));
        }
        return out;
    }

    /** Saves the ordered list in one go; a code that is not saved is 400 invalid_service_area and nothing changes. */
    @PutMapping("/v1/admin/service-areas")
    public ResponseEntity<byte[]> save(HttpServletRequest req) {
        Auth.Caller a = guard.admin(req);
        List<Area> areas = check(StaffRoutes.strict(req, AreasInput.class));
        tx.executeWithoutResult(s -> {
            Sql.on(db, "UPDATE regions SET active = false WHERE active AND NOT (code = ANY($1::text[]))", (Object) areas.stream().map(Area::code).toArray(String[]::new))
                    .update();
            for (int i = 0; i < areas.size(); i++) {
                Area x = areas.get(i);
                if (x.district() == null) {
                    int n = Sql.on(db, "UPDATE regions SET name = $2, name_en = $3, sort = $4, active = $5 WHERE code = $1", x.code(), x.name(), x.nameEn(), i,
                            x.active()).update();
                    if (n == 0) throw ApiError.badRequest("invalid_service_area");
                    continue;
                }
                Sql.on(db, """
                        INSERT INTO regions (code, name, name_en, sort, active) VALUES ($1, $2, $3, $4, $5)
                        ON CONFLICT (code) DO UPDATE SET name = EXCLUDED.name, name_en = EXCLUDED.name_en, sort = EXCLUDED.sort, active = EXCLUDED.active""",
                        x.code(), x.name(), x.nameEn(), i, x.active()).update();
                for (String p : prefixes(x.district())) {
                    Sql.on(db, "INSERT INTO region_dongs (region_code, dong_prefix) VALUES ($1, $2) ON CONFLICT DO NOTHING", x.code(), p).update();
                }
            }
        });
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("areas", (long) areas.size());
        data.put("active", areas.stream().filter(Area::active).count());
        Ops.audit(db, "staff", a.id(), "service_areas.save", "regions", data);
        return Http.json(200, body());
    }
}
