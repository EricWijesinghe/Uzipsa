package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.TestDb;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Providers;
import malkkeum.api.integrations.Push;
import malkkeum.api.integrations.Sms;
import malkkeum.api.integrations.SmsOutbox;
import malkkeum.api.realtime.Hub;
import malkkeum.api.realtime.Notify;
import malkkeum.domain.quality.Quality.QualityInputs;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The quality recompute pass, the job-offer gate and the stale-quote close pass on a migrated scratch database
 * (TEST_DATABASE_URL). The fixture is jobs/quality_seed.sql; the expected scores, statuses, inputs, notices and quote
 * states are the rows the Rust passes (quality.rs::recompute_pass, partner_jobs.rs::close_stale_quotes, run at the Rust
 * server's start-up) wrote for the same fixture. quality.rs has no unit tests of its own; tests/quality.rs's gate cases
 * are here and in the contract suite (PartnerSuiteTest).
 */
class QualityJobDbTest {
    private static final Map<String, String> ENV = Map.of(
            "DATABASE_URL", "postgres://u:p@127.0.0.1:5432/x",
            "JWT_SECRET", "jwt-secret-for-tests-0000000000000000",
            "DATA_KEY", "07".repeat(32),
            "DEV_MODE", "1");
    private static JdbcClient db;
    private static String seed;
    private static Config cfg;

    private static Notify notify;

    @BeforeAll
    static void open() throws Exception {
        Optional<TestDb> o = TestDb.open("quality");
        assumeTrue(o.isPresent(), "TEST_DATABASE_URL not set");
        db = o.get().db();
        cfg = Config.from(ENV::get);
        Providers p = new Providers(db, cfg);
        notify = new Notify(db, new Hub(db, cfg), new Push(p, db), new SmsOutbox(p, cfg, db, new Sms(p, cfg, db)), p);
        try (InputStream in = QualityJobDbTest.class.getResourceAsStream("/jobs/quality_seed.sql")) {
            seed = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @BeforeEach
    void seed() {
        db.sql(seed).update();
        db.sql("DELETE FROM training_progress").update();
        db.sql("DELETE FROM training_modules").update();
        db.sql("DELETE FROM settings WHERE key = 'reg.training_gate_enabled'").update();
    }

    private static UUID pro(int n) { return UUID.fromString(String.format("00000000-0000-4000-8000-%012d", n)); }

    private static List<String> rows(String sql) { return db.sql(sql).query((rs, i) -> rs.getString(1)).list(); }

    @Test
    void recomputeStoresTheRustScoresStatusesAndInputsAndWarnsOnce() {
        assertEquals(5, Quality.recomputePass(db, cfg, notify, Instant.now()));
        assertEquals(List.of(
                pro(11) + "|91|ok|false|{\"checkins\": 3, \"complaints\": 0, \"rating_sum\": 10, \"rating_count\": 2, \"jobs_assigned\": 4, \"jobs_completed\": 3, \"checkins_on_time\": 3, \"cancellations_or_no_shows\": 0}",
                pro(12) + "|68|warning|false|{\"checkins\": 2, \"complaints\": 1, \"rating_sum\": 3, \"rating_count\": 2, \"jobs_assigned\": 5, \"jobs_completed\": 2, \"checkins_on_time\": 0, \"cancellations_or_no_shows\": 2}",
                pro(13) + "|83|ok|false|{\"checkins\": 2, \"complaints\": 0, \"rating_sum\": 7, \"rating_count\": 2, \"jobs_assigned\": 3, \"jobs_completed\": 2, \"checkins_on_time\": 1, \"cancellations_or_no_shows\": 0}",
                pro(14) + "|76|ok|true|{\"checkins\": 1, \"complaints\": 1, \"rating_sum\": 1, \"rating_count\": 1, \"jobs_assigned\": 2, \"jobs_completed\": 1, \"checkins_on_time\": 0, \"cancellations_or_no_shows\": 1}",
                pro(15) + "|89|ok|false|{\"checkins\": 0, \"complaints\": 0, \"rating_sum\": 0, \"rating_count\": 0, \"jobs_assigned\": 0, \"jobs_completed\": 0, \"checkins_on_time\": 0, \"cancellations_or_no_shows\": 0}"),
                rows("SELECT pro_id || '|' || score || '|' || status || '|' || lift_pause || '|' || inputs::text FROM partner_quality ORDER BY pro_id"));
        // As on Rust: one inbox row (the outbox row is the push's, and goes once the push is done).
        String warned = "pro|" + pro(12) + "|quality.warning|{\"body\": \"품질 점수를 확인하고 개선해 주세요.\", \"data\": {\"score\": 68}, \"title\": \"품질 점수가 낮아졌어요\"}";
        assertEquals(List.of(warned), rows("SELECT owner_role || '|' || owner_id || '|' || kind || '|' || data::text FROM notifications"));
        // A second pass changes nothing and does not warn again (the partner is already in the band).
        assertEquals(5, Quality.recomputePass(db, cfg, notify, Instant.now()));
        assertEquals(1, rows("SELECT id::text FROM notifications").size());
    }

    @Test
    void ownerThresholdsDecideTheBand() {
        db.sql("UPDATE quality_settings SET warning_below = 95, pause_below = 90 WHERE id = 1").update();
        Quality.recomputePass(db, cfg, notify, Instant.now());
        assertEquals(List.of("warning", "paused", "paused", "overridden_by_owner", "paused"), rows("SELECT status FROM partner_quality ORDER BY pro_id"));
    }

    @Test
    void theOfferGatePausesThenAsksForRequiredTraining() {
        Quality.recomputePass(db, cfg, notify, Instant.now());
        Quality.checkOfferGate(db, cfg, pro(11));
        Quality.checkOfferGate(db, cfg, pro(14));
        db.sql("UPDATE partner_quality SET status = 'paused' WHERE pro_id = '" + pro(12) + "'").update();
        ApiError paused = assertThrows(ApiError.class, () -> Quality.checkOfferGate(db, cfg, pro(12)));
        assertEquals("quality_paused", paused.code());
        assertEquals(409, paused.status());

        UUID module = Sql.on(db, "INSERT INTO training_modules (title, body, checklist, quiz, required, published) VALUES ('{\"ko\": \"안전\"}', '{}', '[]', '{}', TRUE, TRUE) RETURNING id")
                .query(UUID.class).single();
        Quality.checkOfferGate(db, cfg, pro(11));
        db.sql("INSERT INTO settings (key, value) VALUES ('reg.training_gate_enabled', 'true'::jsonb)").update();
        assertEquals("training_required", assertThrows(ApiError.class, () -> Quality.checkOfferGate(db, cfg, pro(11))).code());
        assertEquals("training_required", assertThrows(ApiError.class, () -> Quality.checkOfferGate(db, cfg, pro(15))).code(), "never scored: still gated");
        Sql.on(db, "INSERT INTO training_progress (pro_id, module_id, completed_at) VALUES ($1, $2, now())", pro(11), module).update();
        Quality.checkOfferGate(db, cfg, pro(11));
    }

    @Test
    void theCardShowsTheLastRecomputeAndNullsBeforeIt() {
        Map<?, ?> before = (Map<?, ?>) Quality.read(db, pro(12));
        assertEquals(java.util.Set.of("score", "status", "components", "tips"), before.keySet());
        assertEquals(java.util.Arrays.asList(null, null, null, List.of()),
                java.util.Arrays.asList(before.get("score"), before.get("status"), before.get("components"), before.get("tips")));
        Quality.recomputePass(db, cfg, notify, Instant.now());
        Map<?, ?> card = (Map<?, ?>) Quality.read(db, pro(12));
        assertEquals(68L, card.get("score"));
        assertEquals("warning", card.get("status"));
    }

    @Test
    void storedInputsThatDoNotValidateSkipOnlyThatPartner() {
        assertThrows(ApiError.class, () -> Quality.toU32(-1));
        assertThrows(RuntimeException.class, () -> Quality.inputsOf(new long[] {6, 1, 1, 1, 1, 1, 0, 0}), "rating_sum above 5 x count");
        QualityInputs ok = Quality.inputsOf(new long[] {5, 1, 1, 1, 1, 1, 0, 0});
        assertEquals(5, ok.ratingSum());
        for (String s : List.of("ok", "warning", "paused", "overridden_by_owner")) assertEquals(s, Quality.statusStr(Quality.parseStatus(s).orElseThrow()));
        assertEquals(Optional.empty(), Quality.parseStatus("other"));
    }

    @Test
    void staleQuotesCloseOnPastTodayAndCancelledBookingsOnly() {
        assertEquals(3, PartnerJobsRoutes.closeStaleQuotes(db));
        assertEquals(List.of("closed", "closed", "closed", "waiting", "selected"), rows("SELECT state FROM quotes ORDER BY id"));
        assertEquals(0, PartnerJobsRoutes.closeStaleQuotes(db));
    }

    @Test
    void importedBookingsAndTheirCasesDoNotCountTowardsAScore() {
        db.sql("UPDATE bookings SET channel = 'import' WHERE pro_id = ?").param(pro(12)).update();
        Quality.recomputePass(db, cfg, notify, Instant.now());
        assertEquals(List.of("0|0|0|0|2"), rows("SELECT concat_ws('|', inputs->>'jobs_assigned', inputs->>'checkins', inputs->>'complaints',"
                + " inputs->>'cancellations_or_no_shows', inputs->>'rating_count') FROM partner_quality WHERE pro_id = '" + pro(12) + "'"));
    }
}
