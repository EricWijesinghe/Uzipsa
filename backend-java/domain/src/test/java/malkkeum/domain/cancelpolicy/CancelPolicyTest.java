package malkkeum.domain.cancelpolicy;

import static malkkeum.domain.Errors.codeErr;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import malkkeum.domain.Serde;
import malkkeum.domain.cancelpolicy.CancelPolicy.Outcome;
import malkkeum.domain.cancelpolicy.CancelPolicy.Quote;
import malkkeum.domain.cancelpolicy.CancelPolicy.Tier;
import org.junit.jupiter.api.Test;

class CancelPolicyTest {
    private static CancelPolicy policy(long minFee, Object... tiers) {
        List<Tier> out = new ArrayList<>();
        for (int i = 0; i < tiers.length; i += 2) out.add(new Tier(((Number) tiers[i]).longValue(), (Integer) tiers[i + 1]));
        return new CancelPolicy(out, minFee, 2);
    }

    /** The Rust test's xorshift64, so the sweeps cover the same policies. */
    private static final class Rng {
        private long s;

        Rng(long seed) { s = seed; }

        long next() {
            s ^= s << 13;
            s ^= s >>> 7;
            s ^= s << 17;
            return s;
        }

        long range(long lo, long hi) { return lo + Long.remainderUnsigned(next(), hi - lo + 1); }
    }

    /** Random policy shaped like the owner UI can produce: descending days, non-decreasing penalties. */
    private static CancelPolicy randomValid(Rng rng) {
        long n = rng.range(1, 5);
        long days = rng.range(0, 10);
        int pct = 0;
        List<Tier> tiers = new ArrayList<>();
        boolean closed = false;
        for (long i = 0; i < n; i++) {
            // Closed is the most severe outcome, so nothing after a closed tier can reopen.
            closed = closed || rng.range(0, 9) == 0;
            tiers.add(new Tier(days, closed ? null : pct));
            days -= rng.range(1, 4);
            if (!closed) pct = (int) Math.min(pct + rng.range(0, 40), 100);
        }
        return new CancelPolicy(tiers, rng.range(0, 20_000), 2);
    }

    @Test
    void vendoredDefaultIsTheRustFileByteForByte() throws Exception {
        Path rust = Path.of(System.getProperty("domain.rustSrc", "missing"), "cancel_policy_default.json");
        assumeTrue(Files.exists(rust), "Rust crate not checked out next to backend-java");
        try (InputStream in = CancelPolicy.class.getResourceAsStream("cancel_policy_default.json")) {
            assertArrayEquals(Files.readAllBytes(rust), in.readAllBytes());
        }
    }

    @Test
    void defaultKeepsTheOldRule() {
        CancelPolicy p = CancelPolicy.defaults();
        assertDoesNotThrow(p::validate);
        assertEquals(Outcome.FREE, p.outcome(2));
        assertEquals(Outcome.FREE, p.outcome(30));
        assertEquals(Outcome.CLOSED, p.outcome(1));
        assertEquals(Outcome.CLOSED, p.outcome(0));
        assertEquals(Outcome.CLOSED, p.outcome(-1));
        assertTrue(p.rescheduleAllowed(2));
        assertFalse(p.rescheduleAllowed(1));
    }

    @Test
    void feeIsPercentWithFloorAndCap() {
        CancelPolicy p = policy(5_000, 2, 0, 1, 30, 0, 100);
        assertEquals(30_000, p.quote(1, 100_000).orElseThrow().fee());
        assertEquals(5_000, p.quote(1, 10_000).orElseThrow().fee(), "floor applies");
        assertEquals(3_000, p.quote(0, 3_000).orElseThrow().fee(), "fee never exceeds what was paid");
        Quote free = p.quote(2, 100_000).orElseThrow();
        assertEquals(0, free.fee());
        assertEquals(100_000, free.refund());
    }

    @Test
    void closedTiersHaveNoQuote() {
        assertEquals(Optional.empty(), CancelPolicy.defaults().quote(1, 50_000));
    }

    @Test
    void invalidPoliciesAreRejected() {
        codeErr(() -> policy(0).validate());
        codeErr(() -> policy(0, 1, 0, 2, 0).validate()); // days must descend
        codeErr(() -> policy(0, 2, 50, 1, 20).validate()); // penalty must not drop closer to visit
        codeErr(() -> policy(0, 2, 0, 1, null, 0, 50).validate()); // closed is most severe
        codeErr(() -> policy(0, 2, 101).validate());
        assertEquals("invalid_policy", codeErr(() -> policy(-1, 2, 0).validate()).code());
    }

    /**
     * Property: for any valid policy and payment, a closer visit never costs less, closed never reopens closer to the
     * visit, and fee + refund always equals the amount paid within bounds.
     */
    @Test
    void feeIsMonotonicInDaysAndBoundedByPayment() {
        Rng rng = new Rng(0x9E37_79B9_7F4A_7C15L);
        for (int k = 0; k < 2_000; k++) {
            CancelPolicy p = randomValid(rng);
            assertDoesNotThrow(p::validate, p::toString);
            long paid = rng.range(0, 2_000_000);
            Optional<Optional<Long>> prev = Optional.empty();
            // Walk from far ahead towards the visit (days descending).
            for (long days = 40; days >= -3; days--) {
                Optional<Quote> quote = p.quote(days, paid);
                Optional<Long> fee = quote.map(Quote::fee);
                if (quote.isPresent()) {
                    Quote q = quote.get();
                    assertTrue(q.fee() >= 0 && q.fee() <= paid, "fee out of bounds: " + p + " paid=" + paid + " days=" + days);
                    assertEquals(paid, q.fee() + q.refund());
                }
                if (prev.isPresent()) {
                    if (prev.get().isPresent()) {
                        // Closing as the visit nears is fine; a smaller fee is not.
                        if (fee.isPresent()) assertTrue(fee.get() >= prev.get().get(), "fee dropped: " + p + " paid=" + paid + " days=" + days);
                    } else {
                        assertTrue(fee.isEmpty(), "closed then reopened: " + p + " days=" + days);
                    }
                }
                prev = Optional.of(fee);
            }
        }
    }

    /** Property: every policy the owner UI can express passes validation. */
    @Test
    void generatedPoliciesAreValid() {
        Rng rng = new Rng(0xDEAD_BEEF_CAFE_F00DL);
        for (int k = 0; k < 2_000; k++) {
            CancelPolicy p = randomValid(rng);
            assertDoesNotThrow(p::validate);
        }
    }

    // Java-only: the wire shapes serde gives these types.

    @Test
    void jsonMatchesSerde() {
        assertEquals(Serde.parse(CancelPolicy.DEFAULT_JSON), Serde.tree(CancelPolicy.defaults()));
        assertEquals(Serde.parse("{\"outcome\":{\"Fee\":{\"percent\":30}},\"paid\":100,\"fee\":30,\"refund\":70}"),
                Serde.tree(new Quote(new Outcome.Fee(30), 100, 30, 70)));
        assertEquals(Serde.parse("\"Free\""), Serde.tree(Outcome.FREE));
        assertEquals(Serde.parse("\"Closed\""), Serde.tree(Outcome.CLOSED));
        assertEquals(new Tier(3, null), Serde.read("{\"min_days\":3}", Tier.class));
    }
}
