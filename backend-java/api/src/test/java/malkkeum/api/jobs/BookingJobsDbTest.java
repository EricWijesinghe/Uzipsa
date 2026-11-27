package malkkeum.api.jobs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import malkkeum.api.TestDb;
import malkkeum.api.core.Config;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Providers;
import malkkeum.api.integrations.Push;
import malkkeum.api.integrations.Sms;
import malkkeum.api.integrations.SmsOutbox;
import malkkeum.api.realtime.Hub;
import malkkeum.api.realtime.Notify;
import malkkeum.api.routes.PartnerJobsRoutes;
import malkkeum.api.routes.WaitlistOffers;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The booking jobs on a migrated scratch database (TEST_DATABASE_URL): noshow (tests/jobs.rs
 * two_no_show_scans_in_parallel_open_one_case_per_booking, the scan half of tests/safety.rs
 * missed_check_in_opens_one_no_show_case_and_reassigns_to_a_matching_partner), the waitlist offer expiry and
 * quote_close (routes/partner_jobs.rs::close_stale_quotes). Fixtures are written with SQL; the partner accept route is
 * another slice's.
 */
class BookingJobsDbTest {
    static final Map<String, String> ENV = Map.of(
            "DATABASE_URL", "postgres://u:p@127.0.0.1:5432/x",
            "JWT_SECRET", "jwt-secret-for-tests-0000000000000000",
            "DATA_KEY", "07".repeat(32),
            "DEV_MODE", "1");
    private static TestDb t;
    private static JdbcClient db;
    private static Config cfg;

    @BeforeAll
    static void open() throws Exception {
        Optional<TestDb> o = TestDb.open("bookingjobs");
        assumeTrue(o.isPresent(), "TEST_DATABASE_URL not set");
        t = o.get();
        db = t.db();
        cfg = Config.from(ENV::get);
        db.sql("INSERT INTO services (code, pricing) VALUES ('studio', '{}'::jsonb) ON CONFLICT DO NOTHING").update();
    }

    @BeforeEach
    void clean() {
        db.sql("DELETE FROM cases").update();
        db.sql("DELETE FROM quotes").update();
        db.sql("DELETE FROM waitlist_entries").update();
        db.sql("DELETE FROM notifications").update();
        db.sql("DELETE FROM bookings").update();
        db.sql("DELETE FROM settings WHERE key = 'reg.consult_first'").update();
    }

    /** The real notifier in dev mode; live events stay in this process (no publisher started). */
    private static Notify notifier() {
        Providers p = new Providers(db, cfg);
        SmsOutbox texts = new SmsOutbox(p, cfg, db, new Sms(p, cfg, db));
        return new Notify(db, new Hub(db, cfg), new Push(p, db), texts, p);
    }

    static LocalDate todayKst() { return LocalDate.now(ZoneId.of("Asia/Seoul")); }

    private static UUID user() {
        return Sql.on(db, "INSERT INTO users (phone) VALUES ($1) RETURNING id", "010" + (10_000_000 + (long) (Math.random() * 89_999_999))).query(UUID.class).single();
    }

    private static UUID pro() { return Sql.on(db, "INSERT INTO pros (status) VALUES ('verified') RETURNING id").query(UUID.class).single(); }

    private static UUID booking(UUID user, UUID pro, short status, LocalDate visit, int hour) {
        return Sql.on(db, """
                INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status, pro_id)
                 VALUES ('T' || substr(md5(random()::text), 1, 10), $1, 'studio', '{}'::jsonb, '11680', $2, $3, $4, $5) RETURNING id""",
                user, visit, (short) hour, status, pro).query(UUID.class).single();
    }

    private static long count(String sql, Object... args) { return Sql.on(db, sql, args).query(Long.class).single(); }

    @Test
    void twoNoShowScansInParallelOpenOneCasePerBooking() {
        Noshow noshow = new Noshow(db, t.tx(), cfg, notifier());
        UUID c = user();
        UUID[] late = new UUID[2];
        for (int i = 0; i < 2; i++) {
            // Midnight KST yesterday: past any grace period whatever the time of day.
            late[i] = booking(c, pro(), (short) 2, todayKst().minusDays(1), 0);
        }
        UUID checkedIn = booking(c, pro(), (short) 2, todayKst().minusDays(1), 0);
        db.sql("UPDATE bookings SET checked_in_at = now() WHERE id = ?").param(checkedIn).update();
        UUID future = booking(c, pro(), (short) 2, todayKst().plusDays(1), 9);
        CompletableFuture<Long> a = CompletableFuture.supplyAsync(noshow::scan);
        CompletableFuture<Long> b = CompletableFuture.supplyAsync(noshow::scan);
        assertEquals(2L, a.join() + b.join(), "each case is opened by exactly one scan");
        for (UUID id : late) assertEquals(1L, count("SELECT count(*) FROM cases WHERE booking_id = $1 AND kind = 'no_show'", id), "one case per booking");
        assertEquals(0L, count("SELECT count(*) FROM cases WHERE booking_id IN ($1, $2)", checkedIn, future), "checked in or not yet due");
        assertEquals(0L, noshow.scan(), "nothing left to open");
        DataIntegrityViolationException dup = assertThrows(DataIntegrityViolationException.class, () -> Sql.on(db, """
                INSERT INTO cases (booking_id, kind, source, reporter_role, summary, sla_due_at) VALUES ($1, 'no_show', 'no_show', 'system', 'again', now())""", late[0]).update());
        assertTrue(dup.getMessage().contains("cases_one_no_show_idx"), "the database refuses a second no-show case: " + dup.getMessage());
        Map<String, Object> row = Sql.on(db, "SELECT kind, source, reporter_role, status FROM cases WHERE booking_id = $1", late[0])
                .query((rs, n) -> Map.<String, Object>of("kind", rs.getString(1), "source", rs.getString(2), "role", rs.getString(3), "status", rs.getString(4))).single();
        assertEquals(Map.of("kind", "no_show", "source", "no_show", "role", "system", "status", "open"), row);
    }

    @Test
    void aLapsedWaitlistOfferExpiresAndTheSeatGoesToTheNextWaiter() {
        WaitlistOffers w = new WaitlistOffers(db, t.tx(), cfg, notifier());
        // Consult-first (the default) promises no seat; the waitlist runs with it off.
        db.sql("INSERT INTO settings (key, value) VALUES ('reg.consult_first', 'false'::jsonb) ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value").update();
        LocalDate visit = todayKst().plusDays(10);
        UUID first = user();
        UUID second = user();
        UUID lapsed = Sql.on(db, """
                INSERT INTO waitlist_entries (user_id, service_code, visit_date, start_hour, end_hour, status, offer_expires_at, joined_at)
                 VALUES ($1, 'studio', $2, 9, 10, 'offered', now() - interval '1 minute', now() - interval '1 hour') RETURNING id""", first, visit).query(UUID.class).single();
        UUID next = Sql.on(db, """
                INSERT INTO waitlist_entries (user_id, service_code, visit_date, start_hour, end_hour) VALUES ($1, 'studio', $2, 9, 10) RETURNING id""", second, visit)
                .query(UUID.class).single();
        assertEquals(1L, w.expirePass());
        assertEquals("expired", Sql.on(db, "SELECT status FROM waitlist_entries WHERE id = $1", lapsed).query(String.class).single());
        assertEquals("offered", Sql.on(db, "SELECT status FROM waitlist_entries WHERE id = $1", next).query(String.class).single(), "the seat is re-offered");
        assertEquals(1L, count("SELECT count(*) FROM notifications WHERE owner_id = $1 AND kind = 'waitlist.offer'", second));
        assertEquals(0L, w.expirePass(), "a fresh offer stays");
    }

    @Test
    void staleQuotesCloseOnAPastVisitDayOrACancelledBooking() {
        UUID c = user();
        UUID p = pro();
        UUID past = booking(c, null, (short) 0, todayKst(), 9);
        UUID cancelled = booking(c, null, (short) -1, todayKst().plusDays(5), 9);
        UUID open = booking(c, null, (short) 0, todayKst().plusDays(5), 9);
        for (UUID b : new UUID[] {past, cancelled, open}) {
            Sql.on(db, "INSERT INTO quotes (booking_id, pro_id, amount) VALUES ($1, $2, 50000)", b, p).update();
        }
        assertEquals(2L, PartnerJobsRoutes.closeStaleQuotes(db));
        assertEquals("waiting", Sql.on(db, "SELECT state FROM quotes WHERE booking_id = $1", open).query(String.class).single());
        assertEquals(2L, count("SELECT count(*) FROM quotes WHERE state = 'closed'"));
        assertEquals(0L, PartnerJobsRoutes.closeStaleQuotes(db), "closed quotes stay closed");
    }
}
