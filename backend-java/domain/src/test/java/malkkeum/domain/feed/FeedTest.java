package malkkeum.domain.feed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.List;
import malkkeum.domain.Serde;
import malkkeum.domain.feed.Feed.CardKind;
import malkkeum.domain.feed.Feed.District;
import malkkeum.domain.feed.Feed.FeedCard;
import malkkeum.domain.feed.Feed.FeedFacts;
import malkkeum.domain.feed.Feed.LastClean;
import org.junit.jupiter.api.Test;

class FeedTest {
    private static LocalDate day(int y, int m, int d) { return LocalDate.of(y, m, d); }

    /** Rust's FeedFacts with pub fields: set what a test needs, then build. */
    private static final class Facts {
        LocalDate today;
        List<LastClean> lastCleans = List.of();
        long recentBookings;
        Integer sizePyeong;
        String draftService;
        District district;
        boolean marketingConsent;

        FeedFacts build() { return new FeedFacts(today, lastCleans, recentBookings, sizePyeong, draftService, district, marketingConsent); }
    }

    private static Facts facts(LocalDate today) {
        Facts f = new Facts();
        f.today = today;
        f.marketingConsent = true;
        return f;
    }

    private static LastClean clean(String service, LocalDate on, Integer rating, String partner) {
        return new LastClean(service, on, partner, rating == null ? null : rating.shortValue());
    }

    private static List<CardKind> kinds(List<FeedCard> cards) { return cards.stream().map(FeedCard::kind).toList(); }

    private static boolean has(Facts f, CardKind k) { return Feed.rank(f.build()).stream().anyMatch(c -> c.kind() == k); }

    private static FeedCard find(Facts f, CardKind k) { return Feed.rank(f.build()).stream().filter(c -> c.kind() == k).findFirst().orElseThrow(); }

    @Test
    void noTodayMeansEmptyFeed() {
        assertTrue(Feed.rank(FeedFacts.empty()).isEmpty());
    }

    @Test
    void nextDueFiresWithinAWeekOfCadenceAndReportsDays() {
        LocalDate today = day(2026, 11, 12);
        Facts f = facts(today);
        f.lastCleans = List.of(clean("studio", today.minusDays(24), null, null));
        FeedCard due = find(f, CardKind.NEXT_DUE);
        assertEquals("studio", due.service());
        assertEquals(24, due.facts());
        assertEquals("cadence_due", due.reason());

        f.lastCleans = List.of(clean("studio", today.minusDays(10), null, null));
        assertFalse(has(f, CardKind.NEXT_DUE), "10 days into a 28-day cadence is not due");
    }

    @Test
    void mostOverdueServiceWinsAndServicesWithoutCadenceAreIgnored() {
        LocalDate today = day(2026, 11, 12);
        Facts f = facts(today);
        f.lastCleans = List.of(clean("kitchen", today.minusDays(60), null, null), clean("studio", today.minusDays(40), null, null),
                clean("move_in", today.minusDays(900), null, null));
        assertEquals("studio", find(f, CardKind.NEXT_DUE).service(), "studio is 12 days overdue, kitchen 4");
    }

    @Test
    void resumeQuoteOutranksEverything() {
        LocalDate today = day(2026, 2, 16);
        Facts f = facts(today);
        f.draftService = "move_in";
        f.lastCleans = List.of(clean("studio", today.minusDays(40), null, null));
        List<FeedCard> cards = Feed.rank(f.build());
        assertEquals(CardKind.RESUME_QUOTE, cards.get(0).kind());
        assertEquals("move_in", cards.get(0).service());
    }

    @Test
    void rebookOnlyForRecentFiveStarPartner() {
        LocalDate today = day(2026, 11, 12);
        Facts f = facts(today);
        f.lastCleans = List.of(clean("studio", today.minusDays(30), 5, "p7"));
        assertEquals("p7", find(f, CardKind.REBOOK_PARTNER).partnerId());

        f.lastCleans = List.of(clean("studio", today.minusDays(30), 4, "p7"));
        assertFalse(has(f, CardKind.REBOOK_PARTNER));
        f.lastCleans = List.of(clean("studio", today.minusDays(Feed.RATED_FIVE_WINDOW_DAYS + 1), 5, "p7"));
        assertFalse(has(f, CardKind.REBOOK_PARTNER));
    }

    @Test
    void seasonalFollowsTheCalendar() {
        assertEquals("aircon", Feed.seasonal(day(2026, 6, 3)).orElseThrow().service());
        assertEquals("moving_peak", Feed.seasonal(day(2026, 8, 20)).orElseThrow().reason());
        assertTrue(Feed.seasonal(day(2026, 11, 12)).isEmpty());
    }

    @Test
    void holidayDeepCleanStartsTwoWeeksBeforeSeollal() {
        FeedCard card = Feed.seasonal(day(2026, 2, 5)).orElseThrow();
        assertEquals("holiday_deep_clean", card.reason());
        assertEquals(12, card.facts());
        assertEquals("moving_peak", Feed.seasonal(day(2026, 2, 1)).orElseThrow().reason(), "before the two-week window");
    }

    @Test
    void subscriptionNeedsTwoRecentBookingsAndMarketingConsent() {
        Facts f = facts(day(2026, 11, 12));
        f.recentBookings = 2;
        assertTrue(has(f, CardKind.SUBSCRIPTION));
        f.marketingConsent = false;
        assertFalse(has(f, CardKind.SUBSCRIPTION), "no marketing consent, no upsell");
        f.marketingConsent = true;
        f.recentBookings = 1;
        assertFalse(has(f, CardKind.SUBSCRIPTION));
    }

    @Test
    void districtProofHiddenBelowKAnonymity() {
        Facts f = facts(day(2026, 11, 12));
        f.district = new District("강남구", Feed.MIN_DISTRICT_K - 1);
        assertFalse(has(f, CardKind.DISTRICT_PROOF));
        f.district = new District("강남구", Feed.MIN_DISTRICT_K);
        FeedCard card = find(f, CardKind.DISTRICT_PROOF);
        assertEquals("강남구", card.district());
        assertEquals(Feed.MIN_DISTRICT_K, card.facts());
    }

    @Test
    void districtCountIsBucketedNotExact() {
        assertEquals(Feed.MIN_DISTRICT_K, Feed.bucketHomes(5));
        assertEquals(Feed.MIN_DISTRICT_K, Feed.bucketHomes(9));
        assertEquals(10, Feed.bucketHomes(10));
        assertEquals(30, Feed.bucketHomes(37));
        assertEquals(50, Feed.bucketHomes(59));
    }

    @Test
    void guestFeedHasNoPersonalOrMarketingCards() {
        Facts guest = new Facts();
        guest.today = day(2026, 6, 3);
        guest.district = new District("송파구", 40);
        assertEquals(List.of(CardKind.SEASONAL, CardKind.DISTRICT_PROOF), kinds(Feed.rank(guest.build())));
    }

    @Test
    void feedIsCappedSortedAndDeterministic() {
        LocalDate today = day(2026, 6, 3);
        Facts f = facts(today);
        f.draftService = "move_in";
        f.lastCleans = List.of(clean("studio", today.minusDays(29), 5, "p1"));
        f.sizePyeong = 25;
        f.recentBookings = 3;
        f.district = new District("강남구", 37);
        List<FeedCard> first = Feed.rank(f.build());
        assertTrue(first.size() <= Feed.FEED_LIMIT);
        for (int i = 1; i < first.size(); i++) assertTrue(first.get(i - 1).score() >= first.get(i).score());
        assertEquals(first, Feed.rank(f.build()));
    }

    // Java-only.
    @Test
    void cardJsonIsSnakeCase() {
        FeedCard c = new FeedCard(CardKind.REBOOK_PARTNER, 700, "studio", "p7", "rated_five", 30, null);
        assertEquals(Serde.parse("{\"kind\":\"rebook_partner\",\"score\":700,\"service\":\"studio\",\"partner_id\":\"p7\","
                + "\"reason\":\"rated_five\",\"facts\":30,\"district\":null}"), Serde.tree(c));
    }
}
