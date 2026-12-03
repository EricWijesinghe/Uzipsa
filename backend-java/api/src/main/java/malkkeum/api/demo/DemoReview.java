package malkkeum.api.demo;

import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.Config;
import malkkeum.api.core.Sql;
import malkkeum.api.routes.TeamReview;
import malkkeum.api.security.Codec;
import malkkeum.api.security.Passwords;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Store-review accounts for a demo install (Phase 8): a desk-app sign-in (an active consultant with a fresh random
 * password) and the team app's fixed-code demo crew (TeamReview), both over the made-up demo kit only. It runs only in
 * demo mode: the demo kit is loaded and no real customer, booking or payment exists. On a live install it writes
 * nothing. Running it again gives new secrets. {@code api demo clear} removes the desk account (it is in demo_rows).
 */
public final class DemoReview {
    static final String DESK_EMAIL = "review.desk@demo.invalid";
    static final String DESK_NAME = "심사용 상담사 (데모)";
    /** Reserved demo range, next to TeamReview's demo customer; never a real subscriber's number. */
    static final String TEAM_PHONE = "01000099002";
    static final long DAYS = 14;
    private static final int PASSWORD_BYTES = 12;
    private static final int CODE_BOUND = 1_000_000;
    private static final SecureRandom RNG = new SecureRandom();

    private DemoReview() {}

    /** What the developer types into App Store Connect / Play Console review notes. */
    public record Accounts(String deskEmail, String deskPassword, String teamPhone, String teamCode, Instant expiresAt) {}

    /** True only on a demo install: demo kit loaded, every customer, booking and payment made up. */
    static boolean demoMode(JdbcClient db) {
        return Sql.on(db, """
                SELECT EXISTS (SELECT 1 FROM demo_rows)
                   AND NOT EXISTS (SELECT 1 FROM bookings b WHERE NOT b.demo AND b.id::text NOT IN (SELECT row_key FROM demo_rows WHERE tbl = 'bookings'))
                   AND NOT EXISTS (SELECT 1 FROM payments p WHERE p.id::text NOT IN (SELECT row_key FROM demo_rows WHERE tbl = 'payments'))
                   AND NOT EXISTS (SELECT 1 FROM users u WHERE u.phone IS DISTINCT FROM $1 AND u.id::text NOT IN (SELECT row_key FROM demo_rows WHERE tbl = 'users'))""",
                TeamReview.DEMO_CUSTOMER_PHONE).query(Boolean.class).single();
    }

    /** Creates or refreshes both review accounts. Throws (writing nothing) outside demo mode or over a real account. */
    public static Accounts seed(JdbcClient db, TransactionTemplate txt, Config cfg) {
        try {
            return txt.execute(st -> {
                Demo.lock(db);
                if (!demoMode(db)) {
                    throw new Demo.DemoError(Demo.DemoError.Kind.REAL_DATA,
                            "review accounts are for a demo install only: load the demo kit on an empty install first (this one has real data or no demo kit)", null);
                }
                if (TeamReview.phoneInUse(db, TEAM_PHONE)) {
                    throw new Demo.DemoError(Demo.DemoError.Kind.REAL_DATA, "the team review number is held by a real account", null);
                }
                String password = Codec.hex(Codec.random(PASSWORD_BYTES));
                desk(db, Passwords.hashPassword(password));
                String code = String.format("%06d", RNG.nextInt(CODE_BOUND));
                Instant expiresAt = Instant.now().plus(DAYS, ChronoUnit.DAYS);
                TeamReview.enable(db, txt, cfg, TEAM_PHONE, code, expiresAt);
                return new Accounts(DESK_EMAIL, password, TEAM_PHONE, code, expiresAt);
            });
        } catch (Demo.DemoError e) {
            throw e;
        } catch (RuntimeException e) {
            throw new Demo.DemoError(Demo.DemoError.Kind.DB, "database: " + e.getMessage(), e);
        }
    }

    /** The desk reviewer: inserted and listed in demo_rows, or (ours already) given the new password. */
    private static void desk(JdbcClient db, String hash) {
        Optional<UUID> existing = Sql.on(db, "SELECT id FROM staff WHERE lower(email) = lower($1)", DESK_EMAIL).query(UUID.class).optional();
        if (existing.isPresent()) {
            boolean ours = Sql.on(db, "SELECT EXISTS (SELECT 1 FROM demo_rows WHERE tbl = 'staff' AND row_key = $1)", existing.get().toString())
                    .query(Boolean.class).single();
            if (!ours) throw new Demo.DemoError(Demo.DemoError.Kind.REAL_DATA, "a staff account outside the demo kit holds " + DESK_EMAIL, null);
            Sql.on(db, "UPDATE staff SET password_hash = $2, active = TRUE, must_change_password = FALSE WHERE id = $1", existing.get(), hash).update();
            return;
        }
        UUID id = UUID.randomUUID();
        Sql.on(db, "INSERT INTO staff (id, email, name, password_hash, role, active) VALUES ($1, $2, $3, $4, 'consultant', TRUE)", id, DESK_EMAIL, DESK_NAME, hash)
                .update();
        Sql.on(db, "INSERT INTO demo_rows (tbl, row_key) VALUES ('staff', $1)", id.toString()).update();
    }

    /** CLI output: the sign-ins for the review notes. LF line ends, as Demo.print. */
    public static int print(Accounts a, java.io.PrintStream out) {
        out.print("desk app: " + a.deskEmail() + " / " + a.deskPassword() + "\n");
        out.print("team app: " + a.teamPhone() + " / code " + a.teamCode() + "\n");
        out.print("until: " + a.expiresAt() + " (team code); run again for new secrets, `api demo clear` removes the desk account\n");
        out.flush();
        return 0;
    }
}
