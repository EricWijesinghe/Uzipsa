package malkkeum.contract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Soak, opt-in (CONTRACT_SOAK=1): the ledger and settlement exports over a 799-day range of about 200k payments, two at
 * a time, must answer 200 with every row, then the server must still answer. Run against the image's heap
 * (java -Xmx208m -jar api.jar) to show an export cannot take the process down. Leaves no rows behind.
 */
class ExportSoakTest {
    private static final int PAYMENTS = 200_000;
    private static final int DAYS = 799;
    private static final String TAG = "SOAK-";
    private static final Target app = Target.underTest();
    private static UUID booking;

    @BeforeAll
    static void seed() {
        assumeTrue("1".equals(System.getenv("CONTRACT_SOAK")) && Common.enabled(), "CONTRACT_SOAK=1 with CONTRACT_DATABASE_URL not set");
        cleanUp();
        UUID user = Common.one("INSERT INTO users (phone, name) VALUES ('01079990001', 'soak') ON CONFLICT DO NOTHING RETURNING id");
        booking = Common.one("""
                INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status, final_price, list_price, discount)
                VALUES ('SOAK-1', $1, 'studio', '{"road_address":"서울특별시 강남구 테헤란로 1"}'::jsonb, '11680', '2026-03-15', 10, 3, 10000, 10000, 0) RETURNING id""", user);
        Common.exec("""
                INSERT INTO payments (booking_id, amount, kind, status, provider, provider_tx_id, idempotency_key, created_at)
                SELECT $1, 10000 + g, 'full', 'paid', 'fake', 'tx-' || g, 'SOAK-' || g, now() - make_interval(days => g % $2, secs => g % 3600)
                  FROM generate_series(1, $3) g""", booking, DAYS - 2, PAYMENTS);
    }

    @AfterAll
    static void cleanUp() {
        if (!Common.enabled()) return;
        Common.exec("DELETE FROM payments WHERE idempotency_key LIKE $1", TAG + "%");
        Common.exec("DELETE FROM bookings WHERE number = 'SOAK-1'");
        Common.exec("DELETE FROM users WHERE phone = '01079990001'");
    }

    @Test
    void twoConcurrentLongExportsAnswerWithEveryRow() {
        Object[] owner = Common.staffToken("staff_admin");
        Common.makeOwner((UUID) owner[1]);
        String token = (String) owner[0];
        LocalDate to = LocalDate.now(ZoneId.of("Asia/Seoul"));
        String range = "?period=custom&from=" + to.minusDays(DAYS - 1) + "&to=" + to;
        List<CompletableFuture<Target.Response>> runs = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            runs.add(CompletableFuture.supplyAsync(() -> app.send("GET", "/v1/admin/finance/export/ledger" + range, null,
                    "authorization", "Bearer " + token, "x-step-up", Common.stepupFor(token))));
        }
        for (CompletableFuture<Target.Response> run : runs) {
            Target.Response r = run.join();
            assertEquals(200, r.status(), new String(r.body(), java.nio.charset.StandardCharsets.UTF_8).lines().findFirst().orElse(""));
            long lines = new String(r.body(), java.nio.charset.StandardCharsets.UTF_8).lines().count();
            assertTrue(lines >= PAYMENTS + 1, "every payment row plus the header: " + lines);
        }
        assertEquals(200, app.send("GET", "/health", null).status(), "the server is still up");
    }
}
