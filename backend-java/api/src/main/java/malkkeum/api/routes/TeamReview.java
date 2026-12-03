package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.sql.Date;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.RequestId;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Guard;
import malkkeum.api.security.Owner;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Store-review login for the team app (M3.1): the developer names a phone and a fixed code; the phone becomes the demo
 * crew (a crew pros row with {@code demo}), which sees only the two demo jobs seeded here (demo, imported channel, so no
 * job or text ever runs for them). Switching it off ends the demo crew's sessions; the rows stay, flagged demo.
 */
@RestController
public class TeamReview {
    public static final String DEMO_CUSTOMER_PHONE = "01000099001";
    static final String DEMO_CUSTOMER_NAME = "데모 고객";
    static final String DEMO_TEAM = "데모 팀";

    private final JdbcClient db;
    private final Config cfg;
    private final TransactionTemplate tx;
    private final Guard guard;
    private final Owner owner;

    public TeamReview(JdbcClient db, Config cfg, TransactionTemplate tx, Guard guard, Owner owner) {
        this.db = db;
        this.cfg = cfg;
        this.tx = tx;
        this.guard = guard;
        this.owner = owner;
    }

    /** Held by anyone but the demo crew: a customer, a real pro, a team member or a staff member. */
    public static boolean phoneInUse(JdbcClient db, String phone) {
        return Sql.on(db, """
                SELECT EXISTS (SELECT 1 FROM users WHERE phone = $1)
                    OR EXISTS (SELECT 1 FROM pros WHERE phone = $1 AND NOT demo)
                    OR EXISTS (SELECT 1 FROM team_members WHERE phone = $1)
                    OR EXISTS (SELECT 1 FROM staff WHERE phone = $1)""", phone).query(Boolean.class).single();
    }

    /**
     * The demo jobs' customer: created once, reused while it is still ours (the demo name and demo bookings only). A
     * real customer who holds the number is never renamed or shown demo jobs: 409 phone_in_use, nothing is written.
     */
    private static UUID demoCustomer(JdbcClient db) {
        Optional<UUID> made = Sql.on(db, "INSERT INTO users (phone, name) VALUES ($1, $2) ON CONFLICT (phone) DO NOTHING RETURNING id",
                DEMO_CUSTOMER_PHONE, DEMO_CUSTOMER_NAME).query(UUID.class).optional();
        if (made.isPresent()) return made.get();
        return Sql.on(db, """
                SELECT u.id FROM users u WHERE u.phone = $1 AND u.name = $2
                   AND NOT EXISTS (SELECT 1 FROM bookings b WHERE b.user_id = u.id AND NOT b.demo)""", DEMO_CUSTOMER_PHONE, DEMO_CUSTOMER_NAME)
                .query(UUID.class).optional().orElseThrow(() -> ApiError.conflict("phone_in_use"));
    }

    /** The demo crew row for {@code phone} and, while it has none, two demo jobs (today and tomorrow). Returns jobs written. */
    private static long seed(JdbcClient db, TransactionTemplate tx, String phone) {
        Long n = tx.execute(s -> {
            UUID crew = Sql.on(db, """
                    INSERT INTO pros (phone, name, team_name, kind, status, demo) VALUES ($1, $2, $2, 'crew', 'verified', true)
                    ON CONFLICT (phone) DO UPDATE SET kind = 'crew', status = 'verified', deleted_at = NULL RETURNING id""", phone, DEMO_TEAM)
                    .query(UUID.class).single();
            boolean has = Sql.on(db, "SELECT EXISTS (SELECT 1 FROM bookings WHERE pro_id = $1 AND demo)", crew).query(Boolean.class).single();
            Optional<String> service = db.sql("SELECT code FROM services WHERE active ORDER BY sort_order LIMIT 1").query(String.class).optional();
            if (has || service.isEmpty()) return 0L;
            UUID user = demoCustomer(db);
            LocalDate today = RustTime.todayKst();
            Map<String, Object> address = Json.obj("road_address", "서울특별시 강남구 테헤란로 1", "detail", "101동 101호", "size_pyeong", 24L);
            for (int day = 0; day < 2; day++) {
                String number = db.sql("SELECT 'BK' || to_char((now() AT TIME ZONE 'Asia/Seoul')::date, 'YYMM') || '-' || lpad(nextval('booking_number_seq')::text, 5, '0')")
                        .query(String.class).single();
                Sql.on(db, """
                        INSERT INTO bookings (id, number, user_id, service_code, address, district_code, visit_date, start_hour, status, pro_id, team_name,
                                              final_price, channel, payment_mode, demo, visit_notes)
                             VALUES ($1, $2, $3, $4, $5, $6, $7, $8, 2, $9, $10, $11, 'import', 'offline', true, '{}'::jsonb)""",
                        RequestId.uuidV7(), number, user, service.get(), Sql.jsonb(address), SetupConsole.REVIEW_DISTRICT, Date.valueOf(today.plusDays(day)),
                        (short) (9 + day), crew, DEMO_TEAM, SetupConsole.SAMPLE_PRICE).update();
            }
            return 2L;
        });
        return n == null ? 0 : n;
    }

    /**
     * Makes {@code phone} the demo crew (seeding its demo jobs) and stores its fixed code until {@code expiresAt}. Returns
     * jobs written. Also called by the demo-install review seed (demo.DemoReview); the caller checks the phone is free.
     */
    public static long enable(JdbcClient db, TransactionTemplate tx, Config cfg, String phone, String code, Instant expiresAt) {
        long jobs = seed(db, tx, phone);
        Sql.on(db, "INSERT INTO settings (key, value) VALUES ($1, $2) ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value, updated_at = now()", Review.TEAM_KEY,
                Sql.jsonb(Json.obj("phone", phone, "code_hash", Auth.otpHash(cfg.otpKey(), phone, code), "expires_at", SetupCards.rfc3339(expiresAt)))).update();
        return jobs;
    }

    /** Developer only (step-up): the team app's fixed-code login for app reviewers. */
    @PutMapping("/v1/admin/setup/team-review")
    public ResponseEntity<byte[]> put(HttpServletRequest req) {
        Auth.Caller a = guard.developerRank(req);
        SetupConsole.ReviewAccount r = StaffRoutes.strict(req, SetupConsole.ReviewAccount.class);
        guard.developer(req, a);
        String phone = Auth.normalizePhone(r.phone()).orElseThrow(() -> ApiError.badRequest("invalid_phone"));
        String code = RustStr.trim(r.code());
        if (code.length() != SetupConsole.REVIEW_CODE_LEN || !code.chars().allMatch(c -> c >= '0' && c <= '9')) throw ApiError.badRequest("invalid_code");
        if (phoneInUse(db, phone)) throw ApiError.conflict("phone_in_use");
        long days = Math.max(1, Math.min(SetupConsole.REVIEW_MAX_DAYS, r.days().orElse(SetupConsole.REVIEW_DEFAULT_DAYS)));
        Instant expiresAt = Instant.now().plus(days, ChronoUnit.DAYS);
        long jobs = enable(db, tx, cfg, phone, code, expiresAt);
        Ops.audit(db, a.role().asStr(), a.id(), "setup.team_review_account", phone, Json.obj("days", days, "jobs", jobs));
        owner.notify(a.id(), "owner.notice", "팀 앱 심사용 고정 코드 로그인을 켰어요");
        return Http.json(200, Json.obj("phone", phone, "expires_at", expiresAt.toString(), "jobs", jobs));
    }

    /** Developer only (step-up): the fixed code stops working and the demo crew's sessions end. */
    @DeleteMapping("/v1/admin/setup/team-review")
    public ResponseEntity<byte[]> clear(HttpServletRequest req) {
        Auth.Caller a = guard.developer(req);
        tx.executeWithoutResult(s -> {
            Sql.on(db, "DELETE FROM settings WHERE key = $1", Review.TEAM_KEY).update();
            Sql.on(db, "UPDATE refresh_tokens SET revoked_at = now() WHERE revoked_at IS NULL AND subject IN (SELECT id FROM pros WHERE demo)").update();
        });
        Ops.audit(db, a.role().asStr(), a.id(), "setup.team_review_account_cleared", Review.TEAM_KEY, Map.of());
        return Http.json(200, Json.obj("ok", true));
    }
}
