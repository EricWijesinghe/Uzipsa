package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Json;
import org.junit.jupiter.api.Test;

/** The daily settle's money and the field inputs' checks, without a database. */
class TeamFieldUnitTest {
    private static final long FEE_BPS = 2_000;

    private static String code(Runnable r) { return assertThrows(ApiError.class, r::run).code(); }

    @Test
    void theOfficeCollectingKeepsAPayoutRowPendingOnceNothingIsOwed() {
        TeamField.Settled paid = TeamField.settle(300_000, 0, 0, 300_000, FEE_BPS, 0, false);
        assertEquals(new TeamField.Settled(300_000, 60_000, 240_000, 0, 0, "office_collected", "pending"), paid);
        TeamField.Settled open = TeamField.settle(300_000, 20_000, 0, 50_000, FEE_BPS, 5_000, false);
        assertEquals(320_000, open.gross(), "the extra counts in the price the fee is taken from");
        assertEquals(64_000, open.fee());
        assertEquals(261_000, open.net(), "share plus tip, as every payout row");
        assertEquals("waiting_balance", open.state());
    }

    @Test
    void cashTheLeaderKeptIsAnOffsetRowWithWhatTheLeaderOwes() {
        TeamField.Settled s = TeamField.settle(300_000, 20_000, 0, 50_000, FEE_BPS, 0, true);
        assertEquals("leader_collected", s.kind());
        assertEquals("offset", s.state());
        assertEquals(270_000, s.collected(), "price + extra - deposit already paid");
        assertEquals(256_000 - 270_000, s.net());
        assertEquals(14_000, s.officeDue());
        TeamField.Settled small = TeamField.settle(300_000, 0, 10_000, 200_000, FEE_BPS, 0, true);
        assertEquals(90_000, small.collected(), "the discount is never collected");
        assertEquals(150_000, small.net(), "the office owes the leader the rest");
        assertEquals(0, small.officeDue());
    }

    @Test
    void nothingOwedCannotBeCollectedByTheLeader() {
        assertEquals("nothing_to_collect", code(() -> TeamField.settle(300_000, 0, 0, 300_000, FEE_BPS, 0, true)));
        assertEquals("nothing_to_collect", code(() -> TeamField.settle(300_000, 0, 50_000, 250_000, FEE_BPS, 0, true)));
    }

    @Test
    void notesAndExtrasAreChecked() {
        assertNull(TeamField.note(null, 10, "x"));
        assertNull(TeamField.note("   ", 10, "x"));
        assertEquals("베란다", TeamField.note(" 베란다 ", 10, "x"));
        assertEquals("x", code(() -> TeamField.note("a".repeat(11), 10, "x")));
        assertEquals("x", code(() -> TeamField.note("a\u0000b", 10, "x")));
        TeamField.checkExtra(0);
        TeamField.checkExtra(TeamField.MAX_EXTRA);
        assertEquals("invalid_extra", code(() -> TeamField.checkExtra(-1)));
        assertEquals("invalid_extra", code(() -> TeamField.checkExtra(TeamField.MAX_EXTRA + 1)));
    }

    @Test
    void settleItemsNameWhoCollectedAndExplainEveryExpense() {
        UUID b = UUID.randomUUID();
        TeamSettleRoutes.checkItem(new TeamSettleRoutes.Item(b, "leader", null, null));
        TeamSettleRoutes.checkItem(new TeamSettleRoutes.Item(b, "office", 15_000L, "주차비"));
        assertEquals("invalid_collect", code(() -> TeamSettleRoutes.checkItem(new TeamSettleRoutes.Item(b, "toss", null, null))));
        assertEquals("note_required", code(() -> TeamSettleRoutes.checkItem(new TeamSettleRoutes.Item(b, "office", 15_000L, " "))));
        assertEquals("invalid_expense", code(() -> TeamSettleRoutes.checkItem(new TeamSettleRoutes.Item(b, "office", -1L, "x"))));
        assertEquals("invalid_expense",
                code(() -> TeamSettleRoutes.checkItem(new TeamSettleRoutes.Item(b, "office", TeamSettleRoutes.MAX_EXPENSE + 1, "x"))));
    }

    @Test
    void dayTotalsCountOnlyOfficeRowsAsPayouts() {
        Map<String, Object> leader = Json.obj("collected", 270_000L, "office_due", 14_000L, "expense_amount", 0L, "net", -14_000L, "settle_kind", "leader_collected");
        Map<String, Object> office = Json.obj("collected", 0L, "office_due", 0L, "expense_amount", 15_000L, "net", 240_000L, "settle_kind", "office_collected");
        assertEquals(Json.obj("collected", 270_000L, "office_due", 14_000L, "expense", 15_000L, "payout", 240_000L),
                TeamSettleRoutes.totals(List.of(leader, office)));
    }
}
