package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.BooleanSupplier;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.domain.Serde;
import malkkeum.domain.Won;
import malkkeum.domain.finance.Finance;
import malkkeum.domain.finance.Finance.Cell;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

/** rust: routes/admin.rs tests, plus the desk's request rules and the streamed CSV writer. */
class AdminRoutesUnitTest {
    private static boolean ok(long p, Long estimate, boolean override) {
        try {
            AdminRoutes.checkQuotePrice(new Won(p), new Won(p / 10), estimate, override);
            return true;
        } catch (ApiError e) {
            return false;
        }
    }

    @Test
    void quotePriceBoundsAndRatioGuard() {
        assertTrue(ok(350_000, 346_500L, false));
        assertTrue(!ok(0, null, false), "zero");
        assertTrue(!ok(9_900, null, false), "below the minimum");
        assertTrue(!ok(AdminRoutes.MAX_QUOTE_PRICE + 100, null, false), "over the maximum");
        assertThrows(ApiError.class, () -> AdminRoutes.checkQuotePrice(new Won(10_000), new Won(0), null, false), "zero deposit");
        assertTrue(!ok(1_050_000, 346_500L, false), "over 3x needs override");
        assertTrue(ok(1_050_000, 346_500L, true));
        assertTrue(!ok(100_000, 346_500L, false), "under 0.3x needs override");
        assertTrue(ok(103_950, 346_500L, false), "exactly 0.3x is fine");
        assertTrue(ok(1_039_500, 346_500L, false), "exactly 3x is fine");
        assertTrue(ok(20_000, null, false), "no estimate, no ratio guard");
    }

    @Test
    void stagesAreTheConsultFirstDeskTabs() {
        assertEquals("TRUE", AdminRoutes.stageSql(null));
        assertEquals("b.status = 0 AND b.final_price IS NULL", AdminRoutes.stageSql("consult"));
        assertEquals("b.status IN (1, 2, 3)", AdminRoutes.stageSql("visits"));
        ApiError bad = assertThrows(ApiError.class, () -> AdminRoutes.stageSql("assigned"));
        assertEquals(400, bad.status());
    }

    @Test
    void searchDropsTheWildcardsTheCallerTyped() {
        assertEquals("%01012%", AdminRoutes.searchPattern("010_12%"));
        assertEquals(null, AdminRoutes.searchPattern(null));
    }

    private static int status(BooleanSupplier f) {
        try {
            f.getAsBoolean();
            return 200;
        } catch (ResponseStatusException e) {
            return e.getStatusCode().value();
        }
    }

    /** serde refuses an explicit null for a non-Option bool, default or not; Jackson alone would read it as false. */
    @Test
    void anExplicitNullOverrideIsRefusedAsSerdeRefusesIt() {
        var withNull = Serde.parse("{\"final_price\":10000,\"override\":null}");
        assertEquals(422, status(() -> Body.bind(withNull, AdminRoutes.SendQuote.class).overrideRatio()));
        var absent = Serde.parse("{\"final_price\":10000}");
        assertEquals(false, Body.bind(absent, AdminRoutes.SendQuote.class).overrideRatio(), "absent is the serde default");
        var set = Serde.parse("{\"final_price\":10000,\"override\":true}");
        assertEquals(true, Body.bind(set, AdminRoutes.SendQuote.class).overrideRatio());
    }

    @Test
    void theStreamedCsvIsByteForByteTheDocument() {
        List<List<Cell>> rows = List.of(List.of(Cell.text("결제일"), Cell.text("=cmd"), Cell.number(-5)),
                List.of(Cell.text("a,\"b\""), Cell.text(""), Cell.number(1_000_000)));
        assertEquals(Finance.csvDocument(rows), new String(new CsvOut().rows(rows).bytes(), StandardCharsets.UTF_8));
        assertEquals(Finance.csvDocument(List.of()), new String(new CsvOut().bytes(), StandardCharsets.UTF_8), "BOM only");
    }
}
