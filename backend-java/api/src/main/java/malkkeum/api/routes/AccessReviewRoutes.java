package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Query;
import malkkeum.api.core.Sql;
import malkkeum.api.jobs.StaleAccounts;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Features;
import malkkeum.api.security.Guard;
import malkkeum.api.security.Owner;
import malkkeum.api.security.Rank;
import malkkeum.api.security.StepUp;
import malkkeum.domain.finance.Finance.Cell;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * M10.5 access review ({@code feature.access_review}): an admin lists every account below them with its sign-in state
 * (factors, last sign-in, devices, waiting password change, switched off and why), downloads it as CSV with a recent
 * step-up, and previews who the daily stale-accounts job would switch off. Off, the routes answer 404 to all but the
 * developer, whose preview is the switch's self-test. Java only: the Rust reference has no such routes.
 */
@RestController
public class AccessReviewRoutes {
    static final String PREVIEWED = "access.stale_preview";
    static final int SELFTEST_HOURS = 24;
    private static final long MAX_DAYS = 3_650;

    private final JdbcClient db;
    private final Config cfg;
    private final Guard guard;
    private final Owner owner;

    public AccessReviewRoutes(JdbcClient db, Config cfg, Guard guard, Owner owner) {
        this.db = db;
        this.cfg = cfg;
        this.guard = guard;
        this.owner = owner;
    }

    /** An admin; with the switch off only the developer (404 for the rest, so the routes stay unseen). */
    private Auth.Caller admin(HttpServletRequest req) {
        Auth.Caller a = guard.admin(req);
        if (!Features.on(db, Features.ACCESS_REVIEW) && !owner.isOwner(a.id())) throw ApiError.notFound();
        return a;
    }

    private static String iso(OffsetDateTime t) { return t == null ? null : t.toInstant().toString(); }

    /** One reviewed account. Staff only: email, factors, must_change, last_active_at; team rows carry null there. */
    record Row(String kind, UUID id, String name, String email, Rank rank, String role, boolean active, String disabledReason,
            Boolean totp, Long passkeys, OffsetDateTime lastLogin, OffsetDateTime lastActive, long devices, Boolean mustChange) {
        Map<String, Object> json() {
            return Json.obj("kind", kind, "id", id.toString(), "name", name, "email", email, "rank", rank.name().toLowerCase(), "role", role,
                    "active", active, "disabled_reason", disabledReason,
                    "factors", totp == null ? null : Json.obj("totp", totp, "passkeys", passkeys),
                    "last_login_at", iso(lastLogin), "last_active_at", iso(lastActive), "devices", devices, "must_change", mustChange);
        }
    }

    /** Every account strictly below {@code viewer}: staff first (admins, then consultants), then team members. */
    List<Row> rows(Rank viewer) {
        List<Row> out = new ArrayList<>();
        Sql.on(db, "SELECT s.id, s.name, s.email, s.is_owner, s.role, s.active, s.disabled_reason, "
                + "EXISTS (SELECT 1 FROM staff_totp t WHERE t.staff_id = s.id AND t.enabled_at IS NOT NULL), "
                + "(SELECT count(*) FROM staff_passkeys p WHERE p.staff_id = s.id), s.last_login_at, " + StaleAccounts.LAST_ACTIVE + ", "
                + "(SELECT count(DISTINCT r.family_id) FROM refresh_tokens r WHERE r.subject = s.id AND r.revoked_at IS NULL AND r.expires_at > now()), "
                + "s.must_change_password FROM staff s ORDER BY s.role, s.name, s.id")
                .query((rs, n) -> new Row("staff", rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        Rank.ofStaffRow(rs.getBoolean(4), rs.getString(5)), rs.getString(5), rs.getBoolean(6), rs.getString(7), rs.getBoolean(8),
                        rs.getLong(9), rs.getObject(10, OffsetDateTime.class), rs.getObject(11, OffsetDateTime.class), rs.getLong(12), rs.getBoolean(13)))
                .list().stream().filter(r -> viewer.outranks(r.rank())).forEach(out::add);
        if (!viewer.outranks(Rank.TEAM)) return out;
        Sql.on(db, """
                SELECT m.id, m.name, m.role, m.invite_status = 'active', m.disabled_reason, m.last_login_at,
                       (SELECT count(*) FROM device_bindings d WHERE d.status = 'active'
                           AND ((d.actor_kind = 'member' AND d.actor_id = m.id) OR (m.role = 'owner' AND d.actor_kind = 'pro' AND d.actor_id = m.pro_id)))
                  FROM team_members m WHERE m.invite_status <> 'removed' ORDER BY m.role, m.name, m.id""")
                .query((rs, n) -> new Row("team", rs.getObject(1, UUID.class), rs.getString(2), null, Rank.TEAM, rs.getString(3), rs.getBoolean(4),
                        rs.getString(5), null, null, rs.getObject(6, OffsetDateTime.class), null, rs.getLong(7), null))
                .list().forEach(out::add);
        return out;
    }

    @GetMapping("/v1/admin/access/review")
    public ResponseEntity<byte[]> review(HttpServletRequest req) {
        Auth.Caller a = admin(req);
        return Http.json(200, Json.obj("accounts", rows(guard.rank(a)).stream().map(Row::json).toList()));
    }

    static final List<String> CSV_HEAD = List.of("kind", "rank", "role", "name", "email", "active", "disabled_reason", "totp", "passkeys",
            "last_login_at", "last_active_at", "devices", "must_change");

    static List<Cell> csvRow(Row r) {
        return List.of(text(r.kind()), text(r.rank().name().toLowerCase()), text(r.role()), text(r.name()), text(r.email()), text(String.valueOf(r.active())),
                text(r.disabledReason()), text(r.totp() == null ? "" : String.valueOf(r.totp())), text(r.passkeys() == null ? "" : String.valueOf(r.passkeys())),
                text(iso(r.lastLogin())), text(iso(r.lastActive())), new Cell.Number(r.devices()), text(r.mustChange() == null ? "" : String.valueOf(r.mustChange())));
    }

    private static Cell text(String s) { return new Cell.Text(s == null ? "" : s); }

    /** The same rows as a download: names and emails leave the console, so a recent step-up and an audit row. */
    @GetMapping("/v1/admin/access/review.csv")
    public void reviewCsv(HttpServletRequest req, HttpServletResponse res) throws IOException {
        Auth.Caller a = admin(req);
        StepUp.requireRecentStepup(db, cfg, a, req.getHeader(StepUp.STEP_UP_HEADER));
        List<Row> rows = rows(guard.rank(a));
        Ops.audit(db, "staff", a.id(), "access.review_export", "access_review", Json.obj("rows", rows.size()));
        CsvOut.download(res, "access-review", out -> {
            out.row(CSV_HEAD.stream().map(AccessReviewRoutes::text).toList());
            rows.forEach(r -> out.row(csvRow(r)));
        });
    }

    /**
     * Who the stale-accounts job would switch off: with the saved days, or {@code ?days=} to try a number before saving it.
     * Admin accounts appear only while the developer allows the job to include them. Reads only; the developer's view is
     * the switch's self-test (audit {@code access.stale_preview}).
     */
    @GetMapping("/v1/admin/access/stale-preview")
    public ResponseEntity<byte[]> stalePreview(HttpServletRequest req) {
        Auth.Caller a = admin(req);
        long days = Query.parse(req.getQueryString()).optI64("days").orElse(StaleAccounts.days(db, cfg));
        if (days < 0 || days > MAX_DAYS) throw ApiError.badRequest("invalid_days");
        boolean admins = StaleAccounts.admins(db, cfg);
        List<StaleAccounts.Stale> due = StaleAccounts.candidates(db, days, admins);
        Ops.audit(db, "staff", a.id(), PREVIEWED, "access_review", Json.obj("days", days, "count", due.size()));
        return Http.json(200, Json.obj("days", days, "includes_admins", admins, "running", Features.on(db, Features.ACCESS_REVIEW) && StaleAccounts.days(db, cfg) > 0,
                "accounts", due.stream().map(s -> Json.obj("id", s.id().toString(), "name", s.name(), "role", s.role(), "last_active_at", iso(s.lastActive()))).toList()));
    }

    /** The switch's self-test: the developer previewed the stale accounts within the last 24 hours. */
    static boolean selfTested(JdbcClient db, UUID developer) {
        return Sql.on(db, "SELECT EXISTS (SELECT 1 FROM audit_log WHERE action = $1 AND actor_id = $2 AND created_at > now() - make_interval(hours => $3))",
                PREVIEWED, developer, SELFTEST_HOURS).query(Boolean.class).single();
    }
}
