package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Guard;
import malkkeum.domain.Req;
import malkkeum.domain.servicegroup.ServiceGroup;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.support.SqlArrayValue;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/** Home-screen service groups, and the console's list and edit. rust: routes/service_groups.rs. */
@RestController
public class ServiceGroupRoutes {
    private static final String PUBLIC_CACHE = "public, max-age=60";
    private static final int MAX_TITLE_CHARS = 40;
    private static final int MAX_ICON_CHARS = 40;

    private final JdbcClient db;
    private final Guard guard;
    private final TransactionTemplate tx;

    public ServiceGroupRoutes(JdbcClient db, Guard guard, TransactionTemplate tx) {
        this.db = db;
        this.guard = guard;
        this.tx = tx;
    }

    /** Groups with their member services; `public` keeps active groups and visible active services only. */
    static List<Object> loadGroups(JdbcClient db, boolean pub) {
        return Sql.on(db, """
                SELECT g.code, g.title, g.sort_order, g.active, g.chooser, g.icon, g.config,
                                COALESCE(array_agg(s.code ORDER BY s.sort_order, s.code) FILTER (WHERE s.code IS NOT NULL AND (NOT $1 OR (s.active AND s.content->>'hidden_from_home' IS DISTINCT FROM 'true'))), '{}') AS services,
                                COALESCE(array_agg(s.content->>'badge') FILTER (WHERE s.active AND s.content->>'badge' IS NOT NULL), '{}') AS badges
                         FROM service_groups g LEFT JOIN services s ON s.group_code = g.code
                         WHERE NOT $1 OR g.active
                         GROUP BY g.code ORDER BY g.sort_order, g.code""", pub)
                .query((rs, n) -> (Object) group(rs)).list();
    }

    private static Map<String, Object> group(ResultSet rs) throws SQLException {
        List<String> badges = strings(rs.getArray("badges"));
        return Json.obj("code", rs.getString("code"), "title", SerdeJson.parse(rs.getString("title")), "sort_order", (long) rs.getInt("sort_order"),
                "active", rs.getBoolean("active"), "chooser", rs.getString("chooser"), "icon", rs.getString("icon"),
                "badge", ServiceGroup.deriveBadge(badges).orElse(null), "services", strings(rs.getArray("services")),
                "config", SerdeJson.parse(rs.getString("config")));
    }

    private static List<String> strings(Array a) throws SQLException {
        return Arrays.stream((Object[]) a.getArray()).map(String.class::cast).toList();
    }

    @GetMapping("/v1/service-groups")
    public ResponseEntity<byte[]> publicGroups() {
        return ResponseEntity.ok().header("cache-control", PUBLIC_CACHE).contentType(MediaType.APPLICATION_JSON)
                .body(SerdeJson.bytes(Json.obj("groups", loadGroups(db, true))));
    }

    // rust: service_groups.rs::admin_groups
    @GetMapping("/v1/admin/service-groups")
    public ResponseEntity<byte[]> adminGroups(HttpServletRequest req) {
        guard.staff(req);
        return Http.json(200, Json.obj("groups", loadGroups(db, false)));
    }

    record Title(@Req String ko, @Req String en) {}

    /** {@code config} is serde_json::Value: required, but an explicit null is a value (then refused as invalid_group). */
    @JsonNaming(SnakeCaseStrategy.class)
    record GroupUpdate(@Req Title title, @Req Integer sortOrder, @Req Boolean active, @Req String icon, @Req List<String> services,
            @com.fasterxml.jackson.annotation.JsonProperty(required = true) Object config) {}

    static boolean validTitlePart(String text) {
        String t = RustStr.trim(text);
        int len = t.codePointCount(0, t.length());
        return len >= 1 && len <= MAX_TITLE_CHARS;
    }

    static boolean validIcon(String icon) {
        return icon.length() >= 1 && icon.length() <= MAX_ICON_CHARS && icon.chars().allMatch(c -> (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_');
    }

    static boolean validUpdate(GroupUpdate u) {
        boolean unique = new HashSet<>(u.services()).size() == u.services().size();
        return validTitlePart(u.title().ko()) && validTitlePart(u.title().en()) && u.sortOrder() >= 0 && validIcon(u.icon()) && !u.services().isEmpty()
                && unique && ServiceGroup.validConfig(u.config());
    }

    // rust: service_groups.rs::update_group
    @PutMapping("/v1/admin/service-groups/{code}")
    public ResponseEntity<byte[]> updateGroup(HttpServletRequest req, @PathVariable("code") String code) {
        Auth.Caller a = guard.admin(req);
        Body.Parsed p = Body.struct(req, GroupUpdate.class);
        GroupUpdate u = Body.bind(p.node(), GroupUpdate.class);
        p.end();
        if (!ServiceGroup.GROUP_CODES.contains(code)) throw ApiError.notFound();
        if (!validUpdate(u)) throw ApiError.badRequest("invalid_group");
        tx.executeWithoutResult(st -> applyGroup(code, u));
        Ops.audit(db, "staff", a.id(), "service_group.update", code, Json.obj("services", u.services(), "active", u.active()));
        SellerRoutes.invalidateFragments(); // the website price cards follow the new order
        return Http.json(200, Json.obj("ok", true));
    }

    private void applyGroup(String code, GroupUpdate u) {
        SqlArrayValue services = new SqlArrayValue("text", u.services().toArray());
        long found = Sql.on(db, "SELECT count(*) FROM services WHERE code = ANY($1)", services).query(Long.class).single();
        if (found != u.services().size()) throw ApiError.badRequest("unknown_service");
        List<Integer> slots = Sql.on(db, "SELECT sort_order FROM services WHERE code = ANY($1) ORDER BY sort_order", services).query(Integer.class).list();
        Sql.on(db, "UPDATE services SET group_code = NULL WHERE group_code = $1 AND NOT (code = ANY($2))", code, services).update();
        for (int i = 0; i < u.services().size(); i++) {
            Sql.on(db, "UPDATE services SET group_code = $2, sort_order = $3, updated_at = now() WHERE code = $1", u.services().get(i), code, slots.get(i)).update();
        }
        Map<String, Object> title = Json.obj("ko", RustStr.trim(u.title().ko()), "en", RustStr.trim(u.title().en()));
        int n = Sql.on(db, "UPDATE service_groups SET title = $2, sort_order = $3, active = $4, icon = $5, config = $6, updated_at = now() WHERE code = $1",
                code, Sql.jsonb(title), u.sortOrder(), u.active(), u.icon(), Sql.jsonb(u.config())).update();
        if (n == 0) throw ApiError.notFound();
    }
}
