package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Codec;
import malkkeum.api.security.Passwords;
import malkkeum.domain.Req;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/** Public first-run state and the first owner account. rust: routes/setup.rs::{state, create_admin} (the console setup routes land later). */
@RestController
public class SetupRoutes {
    static final int MAX_FIELD_CHARS = 200;

    private final JdbcClient db;
    private final Config cfg;
    private final TransactionTemplate tx;

    public SetupRoutes(JdbcClient db, Config cfg, TransactionTemplate tx) {
        this.db = db;
        this.cfg = cfg;
        this.tx = tx;
    }

    @GetMapping("/v1/setup")
    public ResponseEntity<byte[]> state() {
        boolean hasStaff = Boolean.TRUE.equals(db.sql(Setup.REAL_STAFF_EXISTS).query(Boolean.class).single());
        return Http.json(200, Json.obj("needs_admin", !hasStaff, "dev_mode", cfg.devMode()));
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record NewAdmin(@Req String code, @Req String email, @Req String name, @Req String password) {}

    /** The first admin, created with the one-time setup code; this admin is the owner. */
    @PostMapping("/v1/setup/admin")
    public ResponseEntity<byte[]> createAdmin(HttpServletRequest req) {
        Body.Parsed p = Body.struct(req, NewAdmin.class);
        NewAdmin r = Body.bind(p.node(), NewAdmin.class);
        p.end();
        String email = RustStr.toLowercase(RustStr.trim(r.email()));
        String name = RustStr.trim(r.name());
        if (!email.contains("@") || Codec.utf8(email).length > MAX_FIELD_CHARS || name.isEmpty() || name.codePointCount(0, name.length()) > MAX_FIELD_CHARS) {
            throw ApiError.badRequest("invalid_input");
        }
        Passwords.checkPasswordPolicy(r.password()).ifPresent(code -> { throw ApiError.badRequest(code); });
        String hash = Passwords.hashPassword(r.password());
        UUID id = tx.execute(s -> {
            // Serialises concurrent attempts: only the first one can create the owner.
            db.sql("LOCK TABLE staff IN EXCLUSIVE MODE").update();
            if (Boolean.TRUE.equals(db.sql(Setup.REAL_STAFF_EXISTS).query(Boolean.class).single())) throw ApiError.conflict("already_set_up");
            Setup.SetupCode saved = Setup.savedSetupCode(db).orElse(new Setup.SetupCode("", java.util.Optional.empty()));
            String given = RustStr.trim(r.code()).toUpperCase(java.util.Locale.ROOT).replace("-", "").replace(" ", "");
            Setup.checkSetupCode(saved.code(), saved.issuedAt(), given, Instant.now().getEpochSecond());
            // The first admin is the owner. Set here explicitly: the migration never picks one.
            UUID created = Sql.on(db, "INSERT INTO staff (email, name, password_hash, role, is_owner) VALUES ($1, $2, $3, 'admin', TRUE) RETURNING id",
                    email, name, hash).query(UUID.class).single();
            Sql.on(db, "DELETE FROM settings WHERE key = $1", Setup.SETUP_CODE_KEY).update();
            return created;
        });
        Ops.audit(db, "staff_admin", id, "setup.create_admin", email, Map.of());
        return Http.json(200, Json.obj("ok", true));
    }
}
