package malkkeum.api.routes;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import malkkeum.api.core.Json;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.domain.servicegroup.ServiceGroup;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Home-screen service groups. rust: routes/service_groups.rs (public part; the console routes land with phase 6). */
@RestController
public class ServiceGroupRoutes {
    private static final String PUBLIC_CACHE = "public, max-age=60";

    private final JdbcClient db;

    public ServiceGroupRoutes(JdbcClient db) { this.db = db; }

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
}
