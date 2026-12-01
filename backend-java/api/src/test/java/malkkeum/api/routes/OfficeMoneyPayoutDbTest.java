package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.TestDb;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Sql;
import malkkeum.api.routes.Payout.State;
import malkkeum.api.security.Features;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * M2.4 payout selection: cash a team leader kept (settle_kind leader_collected, state offset) is never paid out, not by
 * the run, not by the amount check and not by the paid transition, even when a bad writer links it to a payout; and a
 * payee account change waits for its approval and the cooldown before any run uses it.
 */
class OfficeMoneyPayoutDbTest {
    private static TestDb t;
    private static JdbcClient db;
    private static PayoutRoutes routes;

    @BeforeAll
    static void open() throws Exception {
        Optional<TestDb> o = TestDb.open("office_money");
        assumeTrue(o.isPresent(), "TEST_DATABASE_URL not set");
        t = o.get();
        db = t.db();
        // write and checkAmount touch only the database.
        routes = new PayoutRoutes(db, t.tx(), null, null, null, null, null);
    }

    @BeforeEach
    void clean() {
        TestDb.truncate(db, t.tx(), "payouts, settlements, payout_accounts, bookings, users, pros");
        Features.set(db, Features.TEAM_APP, false);
        db.sql("INSERT INTO services (code, pricing) VALUES ('svc-test', '{}'::jsonb) ON CONFLICT DO NOTHING").update();
    }

    private static UUID booking() {
        UUID user = Sql.on(db, "INSERT INTO users (phone) VALUES ($1) RETURNING id", "010" + (10_000_000 + (long) (Math.random() * 89_999_999)))
                .query(UUID.class).single();
        return Sql.on(db, """
                INSERT INTO bookings (user_id, number, service_code, address, district_code, visit_date, start_hour, status)
                 VALUES ($1, $2, 'svc-test', '{}'::jsonb, '11680', CURRENT_DATE - 3, 10, 3) RETURNING id""",
                user, "B" + UUID.randomUUID().toString().substring(0, 8)).query(UUID.class).single();
    }

    private static UUID leader() {
        return db.sql("INSERT INTO pros (name, kind) VALUES ('Leader', 'crew') RETURNING id").query(UUID.class).single();
    }

    private static void account(UUID pro, String verified, String approved) {
        Sql.on(db, "INSERT INTO payout_accounts (pro_id, bank, account_enc, account_last4, holder, verified_at, approved_at) VALUES ($1, 'b', 'enc', '6789', 'h', "
                + verified + ", " + approved + ")", pro).update();
    }

    // gross = net + fee keeps settlements_money_consistent; leader_collected offsets are exempt from it.
    private static UUID settlement(UUID pro, long net, String state, String kind) {
        return Sql.on(db, "INSERT INTO settlements (pro_id, booking_id, gross, fee, net, state, settle_kind, payout_date) VALUES ($1, $2, GREATEST($3, 0) + 10, 10, $3, $4, $5, CURRENT_DATE) RETURNING id",
                pro, booking(), net, state, kind).query(UUID.class).single();
    }

    private static List<UUID> run() { return Sql.on(db, PayoutRoutes.CREATE_SQL, LocalDate.now(), "manual").query(UUID.class).list(); }

    private static String state(UUID settlement) { return Sql.on(db, "SELECT state FROM settlements WHERE id = $1", settlement).query(String.class).single(); }

    @Test
    void anOffsetLinkedToAPayoutIsNeitherCountedNorMarkedPaid() {
        UUID pro = leader();
        account(pro, "now()", "NULL");
        UUID toss = settlement(pro, 90, "pending", "toss");
        UUID office = settlement(pro, 90, "pending", "office_collected");
        UUID offset = settlement(pro, -30, "offset", "leader_collected");
        List<UUID> made = run();
        assertEquals(1, made.size());
        UUID payout = made.get(0);
        assertEquals(180L, Sql.on(db, "SELECT amount FROM payouts WHERE id = $1", payout).query(Long.class).single(), "leader-held cash is not in the sum");
        assertNull(Sql.on(db, "SELECT payout_id FROM settlements WHERE id = $1", offset).query(UUID.class).optional().orElse(null));

        // A writer that wrongly links the offset row to the payout changes neither the amount nor its state.
        Sql.on(db, "UPDATE settlements SET payout_id = $2 WHERE id = $1", offset, payout).update();
        assertDoesNotThrow(() -> routes.checkAmount(payout, 180));
        ApiError changed = assertThrows(ApiError.class, () -> routes.checkAmount(payout, 150));
        assertEquals("payout_amount_changed", changed.code());
        t.tx().executeWithoutResult(s -> routes.write(payout, State.PAID, null));
        assertEquals("paid", state(toss));
        assertEquals("paid", state(office));
        assertEquals("offset", state(offset), "an offset is never paid");
        assertNull(Sql.on(db, "SELECT paid_at FROM settlements WHERE id = $1", offset).query(java.time.OffsetDateTime.class).optional().orElse(null));
    }

    @Test
    void aLeaderWithOnlyOffsetsGetsNoPayout() {
        UUID pro = leader();
        account(pro, "now()", "NULL");
        settlement(pro, -30, "offset", "leader_collected");
        settlement(pro, 0, "offset", "leader_collected");
        assertEquals(List.of(), run());
        assertEquals(0L, db.sql("SELECT count(*) FROM payouts").query(Long.class).single());
    }

    @Test
    void anAccountChangeIsPaidOnlyAfterApprovalAndTheCooldown() {
        UUID waiting = leader();
        account(waiting, "NULL", "NULL");
        settlement(waiting, 90, "pending", "toss");
        UUID fresh = leader();
        account(fresh, "now()", "now() - interval '1 hour'");
        settlement(fresh, 90, "pending", "toss");
        UUID cooled = leader();
        account(cooled, "now() - interval '2 days'", "now() - interval '" + (PayoutRoutes.ACCOUNT_COOLDOWN_HOURS + 1) + " hours'");
        settlement(cooled, 90, "pending", "toss");
        List<UUID> made = run();
        assertEquals(1, made.size(), "only the approved account past its cooldown");
        assertEquals(cooled, Sql.on(db, "SELECT pro_id FROM payouts WHERE id = $1", made.get(0)).query(UUID.class).single());
    }

    @Test
    void withTheTeamAppOnACrewJobIsPaidOnlyOnceTheAdminConfirmedTheLeadersSettle() {
        UUID pro = leader();
        account(pro, "now()", "NULL");
        UUID unsettled = settlement(pro, 90, "pending", "toss");
        UUID settled = settlement(pro, 70, "pending", "office_collected");
        Sql.on(db, "UPDATE settlements SET settled_at = now() WHERE id = $1", settled).update();
        UUID partner = db.sql("INSERT INTO pros (name) VALUES ('Partner') RETURNING id").query(UUID.class).single();
        account(partner, "now()", "NULL");
        settlement(partner, 50, "pending", "toss");
        Features.set(db, Features.TEAM_APP, true);

        List<UUID> made = run();
        assertEquals(1, made.size(), "the partner is paid; neither the unsettled nor the unconfirmed crew job is");
        assertEquals(partner, Sql.on(db, "SELECT pro_id FROM payouts WHERE id = $1", made.get(0)).query(UUID.class).single());
        assertNull(Sql.on(db, "SELECT payout_id FROM settlements WHERE id = $1", unsettled).query(UUID.class).optional().orElse(null));

        Sql.on(db, "UPDATE settlements SET settle_approved_at = now() WHERE id = $1", settled).update();
        List<UUID> confirmed = run();
        assertEquals(1, confirmed.size());
        UUID payout = confirmed.get(0);
        assertEquals(70L, Sql.on(db, "SELECT amount FROM payouts WHERE id = $1", payout).query(Long.class).single(), "only the confirmed job");
        // A confirm undone after the run: the payout no longer adds up, so no money moves.
        Sql.on(db, "UPDATE settlements SET settle_approved_at = NULL WHERE id = $1", settled).update();
        assertEquals("payout_amount_changed", assertThrows(ApiError.class, () -> routes.checkAmount(payout, 70)).code());
    }

    @Test
    void withTheTeamAppOffCrewJobsArePaidAsBefore() {
        UUID pro = leader();
        account(pro, "now()", "NULL");
        settlement(pro, 90, "pending", "toss");
        assertEquals(1, run().size());
    }
}
