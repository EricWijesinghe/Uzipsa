package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import java.util.TreeMap;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Guard;
import malkkeum.api.settingsregistry.SettingsRegistry;
import malkkeum.domain.Req;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/**
 * Console: owner-editable limits and thresholds one group at a time, and the remote-config document (feature flags and
 * maintenance). rust: routes/settings.rs and routes/config.rs::{admin_config, put_config, clean_config}.
 */
@RestController
public class SettingsRoutes {
    private static final Logger LOG = LoggerFactory.getLogger(SettingsRoutes.class);
    private static final int MAX_MESSAGE_CHARS = 200;

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Config cfg;
    private final Guard guard;

    public SettingsRoutes(JdbcClient db, TransactionTemplate tx, Config cfg, Guard guard) {
        this.db = db;
        this.tx = tx;
        this.cfg = cfg;
        this.guard = guard;
    }

    record SaveBody(@Req JsonNode values) {}

    @GetMapping("/v1/admin/settings/{group}")
    public ResponseEntity<byte[]> getGroup(HttpServletRequest req, @PathVariable("group") String group) {
        guard.admin(req);
        return Http.json(200, SettingsRegistry.groupView(db, cfg, group));
    }

    @SuppressWarnings("unchecked")
    @PutMapping("/v1/admin/settings/{group}")
    public ResponseEntity<byte[]> putGroup(HttpServletRequest req, @PathVariable("group") String group) {
        Auth.Caller a = guard.admin(req);
        Body.Parsed p = Body.struct(req, SaveBody.class);
        SaveBody b = Body.bind(p.node(), SaveBody.class);
        p.end();
        if (b.values() == null || !b.values().isObject()) throw Body.invalid(); // Map<String, Value>
        Map<String, Object> values = (Map<String, Object>) SerdeJson.parse(b.values().toString());
        // Maintenance, backup and disk alerts and the cutover switches are the developer's, like PUT /v1/admin/config.
        if (values.keySet().stream().anyMatch(SettingsRegistry::critical)) guard.developer(req, a);
        // M7.5: a cutover switch goes on only through its checklist (POST /v1/admin/cutover/{source}/flip); off stays open here
        // as the kill switch, and an unchanged "on" in a whole-group save passes.
        for (Map.Entry<String, Object> e : values.entrySet()) {
            if (e.getKey().startsWith("feature.cutover.") && Boolean.TRUE.equals(e.getValue()) && !CutoverRoutes.flagOn(db, e.getKey())) {
                throw ApiError.conflict("cutover_use_checklist");
            }
        }
        // M10.2: the admin sign-in minimum rises only to a factor the developer holds on this host (no self lock-out).
        if (values.get(SignInPolicy.ADMIN_KEY) instanceof String min && !SignInPolicy.developerHolds(RustStr.trim(min), StaffMfa.factors(db, req, cfg, a.id()))) {
            throw ApiError.conflict("factor_not_held");
        }
        SettingsRegistry.ensureCanWrite(db, a.id());
        Map<String, Object> saved = SettingsRegistry.saveGroup(db, tx, cfg, group, a.id(), values);
        // The ops group holds the maintenance switch that the public config document reads.
        ConfigRoutes.invalidate();
        SellerRoutes.invalidateFragments();
        // The kill switch stops a system's old-domain 301s at once on this server, not after the 60 s cache.
        if (values.keySet().stream().anyMatch(k -> k.startsWith("feature.cutover."))) CutoverRoutes.invalidate();
        return Http.json(200, saved);
    }

    // ------------------------------------------------------------------ remote config

    @GetMapping("/v1/admin/config")
    public ResponseEntity<byte[]> adminConfig(HttpServletRequest req) {
        guard.admin(req);
        Map<String, Object> maintenance = ConfigRoutes.maintenanceState(db, cfg);
        return Http.json(200, ConfigRoutes.publicDocument(ConfigRoutes.load(db, ConfigRoutes.CONFIG_KEY), ConfigRoutes.load(db, ConfigRoutes.BUSINESS_KEY), maintenance));
    }

    @PutMapping("/v1/admin/config")
    public ResponseEntity<byte[]> putConfig(HttpServletRequest req) {
        Auth.Caller a = guard.developer(req);
        Object input = Body.value(req);
        Map<String, Object> value = cleanConfig(input);
        SettingsRegistry.ensureCanWrite(db, a.id());
        Object m = value.get("maintenance");
        Map<String, Object> values = new TreeMap<>();
        values.put("maintenance_on", Json.at(m, "on"));
        values.put("maintenance_message", Json.at(m, "message"));
        SettingsRegistry.saveGroup(db, tx, cfg, "ops", a.id(), values);
        Map<String, Object> stored = Json.obj("flags", value.get("flags"));
        Sql.on(db, "INSERT INTO settings (key, value) VALUES ($1, $2) ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value, updated_at = now()",
                ConfigRoutes.CONFIG_KEY, Sql.jsonb(stored)).update();
        ConfigRoutes.invalidate();
        Ops.audit(db, a.role().asStr(), a.id(), "config.update", ConfigRoutes.CONFIG_KEY, Map.of());
        @SuppressWarnings("unchecked")
        Map<String, Object> maintenance = (Map<String, Object>) m;
        return Http.json(200, ConfigRoutes.publicDocument(stored, ConfigRoutes.load(db, ConfigRoutes.BUSINESS_KEY), maintenance));
    }

    /** Stored shape: {@code {"flags": {"booking": true, ...}, "maintenance": {"on": false, "message": ""}}}. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> cleanConfig(Object input) {
        if (!(input instanceof Map<?, ?> obj)) throw ApiError.badRequest("invalid_input");
        Object rawFlags = obj.get("flags");
        Map<String, Object> given = new TreeMap<>();
        if (rawFlags instanceof Map<?, ?> f) {
            given.putAll((Map<String, Object>) f);
        } else if (rawFlags != null) {
            throw ApiError.badRequest("invalid_input");
        }
        // Consoles built before the AI chat was removed still send its switch; it no longer exists, so it is ignored.
        given.remove("ai");
        for (String k : given.keySet()) {
            if (!ConfigRoutes.FLAGS.contains(k)) {
                LOG.debug("unknown config flag {}", k);
                throw ApiError.badRequest("unknown_flag");
            }
        }
        Map<String, Object> flags = new TreeMap<>();
        for (String f : ConfigRoutes.FLAGS) {
            Object v = given.get(f);
            if (v != null && !(v instanceof Boolean)) throw ApiError.badRequest("invalid_input");
            flags.put(f, v == null || (Boolean) v);
        }
        Object m = obj.get("maintenance");
        Object on = Json.at(m, "on");
        if (on != null && !(on instanceof Boolean)) throw ApiError.badRequest("invalid_input");
        Object msg = Json.at(m, "message");
        String message;
        if (msg == null) {
            message = "";
        } else if (msg instanceof String s) {
            message = RustStr.trim(s);
            if (message.codePointCount(0, message.length()) > MAX_MESSAGE_CHARS) throw ApiError.badRequest("field_too_long");
        } else {
            throw ApiError.badRequest("invalid_input");
        }
        return Json.obj("flags", flags, "maintenance", Json.obj("on", on != null && (Boolean) on, "message", message));
    }
}
