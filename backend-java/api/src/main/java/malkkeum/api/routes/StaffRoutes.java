package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.realtime.RealtimeTicket;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Codec;
import malkkeum.api.security.Guard;
import malkkeum.api.security.Owner;
import malkkeum.api.security.PasswordHygiene;
import malkkeum.api.security.Passwords;
import malkkeum.domain.Req;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Staff accounts in the console (list, create, switch on and off) and the realtime socket ticket. Making or reviving
 * an admin needs the owner's step-up. rust: routes/admin_content.rs (list_staff, create_staff, set_staff_active) and
 * realtime_ticket.rs::issue_ticket.
 */
@RestController
public class StaffRoutes {
    static final int MIN_STAFF_PASSWORD = 12;
    static final int MAX_EMAIL_BYTES = 254;
    static final int MAX_TEXT_CHARS = 200;
    static final int MAX_PASSWORD_BYTES = 256;

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Guard guard;
    private final Owner owner;
    private final PasswordHygiene hygiene;

    public StaffRoutes(JdbcClient db, TransactionTemplate tx, Guard guard, Owner owner, PasswordHygiene hygiene) {
        this.db = db;
        this.hygiene = hygiene;
        this.tx = tx;
        this.guard = guard;
        this.owner = owner;
    }

    /** {@code #[serde(deny_unknown_fields)]}. */
    @JsonNaming(SnakeCaseStrategy.class)
    record NewStaff(@Req String email, @Req String name, @Req String role, @Req String password) {}

    /** {@code #[serde(deny_unknown_fields)]}. */
    @JsonNaming(SnakeCaseStrategy.class)
    record Active(@Req boolean active) {}

    static <T> T strict(HttpServletRequest req, Class<T> type) {
        Body.Parsed p = Body.struct(req, type);
        Body.denyUnknown(p, type);
        T v = Body.bind(p.node(), type);
        p.end();
        return v;
    }

    /** {@code has_phone} says whether a reset can be texted; {@code invited} marks an invite nobody has redeemed yet. */
    @GetMapping("/v1/admin/staff")
    public ResponseEntity<byte[]> listStaff(HttpServletRequest req) {
        guard.admin(req);
        String v = db.sql("""
                SELECT COALESCE(jsonb_agg(jsonb_build_object('id', id, 'email', email, 'name', name, 'role', role, 'active', active,
                                'has_phone', phone IS NOT NULL, 'invited', password_hash = '', 'is_owner', is_owner) ORDER BY created_at), '[]') FROM staff""")
                .query(String.class).single();
        return Http.json(200, SerdeJson.parse(v));
    }

    @PostMapping("/v1/admin/staff")
    public ResponseEntity<byte[]> createStaff(HttpServletRequest req) {
        Auth.Caller a = guard.admin(req);
        NewStaff n = strict(req, NewStaff.class);
        int pwBytes = Codec.utf8(n.password()).length;
        boolean tooLong = Codec.utf8(n.email()).length > MAX_EMAIL_BYTES || n.name().codePointCount(0, n.name().length()) > MAX_TEXT_CHARS
                || pwBytes > MAX_PASSWORD_BYTES;
        if (tooLong || !n.email().contains("@") || RustStr.trim(n.name()).isEmpty() || !(n.role().equals("admin") || n.role().equals("consultant"))
                || pwBytes < MIN_STAFF_PASSWORD) {
            throw ApiError.badRequest("invalid_staff");
        }
        // The new role sits below the maker; an admin account carries the whole console, so only the developer, with a
        // password step-up, can make one.
        guard.mayGrant(a, n.role());
        if (n.role().equals("admin")) {
            guard.developer(req, a);
            Owner.requireOwnerSms(db, a.id());
        }
        List<String> warnings = hygiene.checkInitial(n.password());
        UUID id;
        try {
            id = Sql.on(db, "INSERT INTO staff (email, name, role, password_hash) VALUES ($1,$2,$3,$4) RETURNING id",
                    RustStr.toLowercase(RustStr.trim(n.email())), RustStr.trim(n.name()), n.role(), Passwords.hashPassword(n.password()))
                    .query(UUID.class).single();
        } catch (DuplicateKeyException e) {
            throw ApiError.conflict("email_taken");
        }
        Ops.audit(db, "staff", a.id(), "staff.create", id.toString(), Json.obj("role", n.role()));
        if (n.role().equals("admin")) owner.notify(a.id(), "owner.notice", "새 관리자 계정을 만들었어요");
        return Http.json(200, warnings.isEmpty() ? Json.obj("id", id.toString()) : Json.obj("id", id.toString(), "warnings", warnings));
    }

    private record Row(boolean owner, String role) {}

    @PostMapping("/v1/admin/staff/{id}/active")
    public ResponseEntity<byte[]> setStaffActive(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.admin(req);
        UUID id = AuthRoutes.pathUuid(idText);
        Active x = strict(req, Active.class);
        if (id.equals(a.id()) && !x.active()) throw ApiError.badRequest("cannot_deactivate_self");
        guard.outranksStaff(a, id);
        Optional<Row> row = Sql.on(db, "SELECT is_owner, role FROM staff WHERE id = $1", id).query((rs, n) -> new Row(rs.getBoolean(1), rs.getString(2))).optional();
        // The owner leaves the console only by handing the role over (transfer), never by deactivation.
        if (row.isPresent() && row.get().owner() && !x.active()) throw ApiError.badRequest("owner_cannot_deactivate");
        // Switching an admin back on is making an admin: the owner, as for a new one.
        boolean revivesAdmin = x.active() && row.isPresent() && row.get().role().equals("admin");
        // Switching an admin off is the developer's too: an admin never acts on another admin.
        boolean removesAdmin = !x.active() && row.isPresent() && row.get().role().equals("admin");
        if (removesAdmin) guard.developer(req, a);
        if (revivesAdmin) {
            guard.developer(req, a);
            Owner.requireOwnerSms(db, a.id());
        }
        tx.executeWithoutResult(s -> {
            // An invite that has not been redeemed has no password yet, so it cannot be switched on by hand.
            int changed = Sql.on(db, "UPDATE staff SET active = $2, disabled_reason = NULL WHERE id = $1 AND (NOT $2 OR password_hash <> '')", id, x.active()).update();
            if (changed == 0) throw ApiError.conflict("invite_pending");
            // Ends the live session too: the epoch bump kills access tokens and open sockets, not only refresh.
            if (!x.active()) Owner.endSessionsTx(db, id);
        });
        Ops.audit(db, "staff", a.id(), "staff.active", id.toString(), Json.obj("active", x.active()));
        if (revivesAdmin) owner.notify(a.id(), "owner.notice", "관리자 계정을 다시 켰어요");
        if (removesAdmin) owner.notify(a.id(), "owner.notice", "관리자 계정을 껐어요");
        return Http.json(200, Json.obj("ok", true));
    }

    /** {@code POST /v1/realtime/ticket}: a fresh ticket bound to the caller's id, role and session epoch. */
    @PostMapping("/v1/realtime/ticket")
    public ResponseEntity<byte[]> issueTicket(HttpServletRequest req) {
        return Http.json(200, RealtimeTicket.issueTicket(db, guard.authEpoch(req)));
    }
}
