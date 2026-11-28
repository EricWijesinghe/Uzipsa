package malkkeum.domain.feed;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import malkkeum.domain.Text;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Personalized home feed: ranked, explained cards. Pure functions; the API gathers the facts (history, saved homes,
 * consents, aggregate counts) and passes them in with today's date, so the same facts always produce the same feed.
 * Each card carries a {@code reason} code the app explains ("why you see this") and the numbers behind it. rust: feed.rs
 */
public final class Feed {
    /** District social proof is shown only from this many homes (no individuals, no small numbers). */
    public static final long MIN_DISTRICT_K = 5;
    public static final int FEED_LIMIT = 5;
    /** A five-star partner is offered again only while the memory is recent. */
    public static final long RATED_FIVE_WINDOW_DAYS = 180;
    /** Repeat bookings in the last 90 days that make the subscription offer relevant. */
    public static final long SUBSCRIPTION_MIN_BOOKINGS = 2;
    /** Days before a holiday when the deep-clean nudge starts. */
    public static final long HOLIDAY_LEAD_DAYS = 14;
    private static final long DUE_EARLY_DAYS = 7;
    private static final long DUE_MAX_BONUS = 70;
    private static final int FIVE_STARS = 5;

    /** Korean holidays that trigger 대청소 nudges (설날, 추석 start dates). shortcut: hand-kept table, extend each year. */
    private static final List<LocalDate> HOLIDAYS = List.of(LocalDate.of(2026, 2, 17), LocalDate.of(2026, 9, 25),
            LocalDate.of(2027, 2, 6), LocalDate.of(2027, 10, 15), LocalDate.of(2028, 1, 26), LocalDate.of(2028, 10, 3));

    private Feed() {}

    /**
     * Days between cleanings per service, the cadence behind "next cleaning due". Services without a cadence never
     * produce a due card. shortcut: a fixed table, not learned per customer; upgrade once enough history exists to fit
     * each customer's own rhythm.
     */
    public static Optional<Long> cadenceDays(String service) {
        return switch (service) {
            case "studio" -> Optional.of(28L);
            case "kitchen", "bathroom" -> Optional.of(56L);
            case "aircon", "sofa", "mattress" -> Optional.of(180L);
            default -> Optional.empty();
        };
    }

    /** Declaration order is the tie-break order (Rust derives Ord on it). */
    public enum CardKind {
        @JsonProperty("resume_quote") RESUME_QUOTE,
        @JsonProperty("next_due") NEXT_DUE,
        @JsonProperty("rebook_partner") REBOOK_PARTNER,
        @JsonProperty("seasonal") SEASONAL,
        @JsonProperty("size_estimate") SIZE_ESTIMATE,
        @JsonProperty("subscription") SUBSCRIPTION,
        @JsonProperty("district_proof") DISTRICT_PROOF;

        /** Marketing cards use history to sell, so they need marketing consent. Everything else stays on for everyone. */
        public boolean needsMarketing() { return this == SUBSCRIPTION; }
    }

    /** The customer's latest completed clean of one service. {@code partnerId}, {@code rating} (i16) nullable. */
    public record LastClean(String service, LocalDate completedOn, String partnerId, Short rating) {}

    /** A district and how many distinct homes there booked. */
    public record District(String name, long homes) {}

    /**
     * Everything the ranking reads. The API fills what it knows; absent facts (null) simply produce no card.
     * {@code recentBookings}: bookings of any status in the last 90 days. {@code sizePyeong} (u16). {@code draftService}:
     * quote the customer started on this device but did not book.
     */
    public record FeedFacts(LocalDate today, List<LastClean> lastCleans, long recentBookings, Integer sizePyeong,
            String draftService, District district, boolean marketingConsent) {
        public FeedFacts {
            lastCleans = List.copyOf(lastCleans);
        }

        public static FeedFacts empty() { return new FeedFacts(null, List.of(), 0, null, null, null, false); }
    }

    /**
     * {@code score} is a u32. {@code reason}: stable code the app turns into the "why you see this" sentence.
     * {@code facts}: days or counts behind the reason. {@code district}: name of the district for DistrictProof.
     */
    @JsonNaming(SnakeCaseStrategy.class)
    public record FeedCard(CardKind kind, long score, String service, String partnerId, String reason, long facts, String district) {}

    private static FeedCard card(CardKind kind, long score, String reason, String service, long facts) {
        return new FeedCard(kind, score, service, null, reason, facts, null);
    }

    private static long daysBetween(LocalDate from, LocalDate to) { return ChronoUnit.DAYS.between(from, to); }

    /** Resume the quote the customer left half-finished on this device. Highest: they were about to buy. */
    private static Optional<FeedCard> resumeQuote(FeedFacts f) {
        return Optional.ofNullable(f.draftService()).map(s -> card(CardKind.RESUME_QUOTE, 1000, "draft_unfinished", s, 0));
    }

    /** Next cleaning due: the most overdue service whose cadence has come up (within a week). Ties: the last one wins. */
    private static Optional<FeedCard> nextDue(FeedFacts f, LocalDate today) {
        LastClean best = null;
        long bestOverdue = 0;
        long bestSince = 0;
        for (LastClean c : f.lastCleans()) {
            Optional<Long> cadence = cadenceDays(c.service());
            if (cadence.isEmpty()) continue;
            long since = daysBetween(c.completedOn(), today);
            if (since < cadence.get() - DUE_EARLY_DAYS) continue;
            long overdue = since - cadence.get();
            if (best == null || overdue > bestOverdue || (overdue == bestOverdue && Text.compare(c.service(), best.service()) >= 0)) {
                best = c;
                bestOverdue = overdue;
                bestSince = since;
            }
        }
        if (best == null) return Optional.empty();
        // Score grows with days overdue (from a week early) so it outranks calendar nudges.
        long score = 900 + Math.clamp(bestOverdue + DUE_EARLY_DAYS, 0, DUE_MAX_BONUS);
        return Optional.of(card(CardKind.NEXT_DUE, score, "cadence_due", best.service(), bestSince));
    }

    /** Partner the customer rated 5 stars recently: book them again. Ties on the date: the last one wins. */
    private static Optional<FeedCard> rebookPartner(FeedFacts f, LocalDate today) {
        LastClean best = null;
        for (LastClean c : f.lastCleans()) {
            boolean five = c.rating() != null && c.rating() == FIVE_STARS && c.partnerId() != null;
            if (!five || daysBetween(c.completedOn(), today) > RATED_FIVE_WINDOW_DAYS) continue;
            if (best == null || !c.completedOn().isBefore(best.completedOn())) best = c;
        }
        if (best == null) return Optional.empty();
        return Optional.of(new FeedCard(CardKind.REBOOK_PARTNER, 700, best.service(), best.partnerId(), "rated_five",
                daysBetween(best.completedOn(), today), null));
    }

    /** Seasonal needs from the calendar: aircon before summer, moving peaks, 대청소 before holidays. */
    static Optional<FeedCard> seasonal(LocalDate today) {
        for (LocalDate h : HOLIDAYS) {
            long lead = daysBetween(today, h);
            if (lead >= 0 && lead <= HOLIDAY_LEAD_DAYS) return Optional.of(card(CardKind.SEASONAL, 520, "holiday_deep_clean", null, lead));
        }
        return switch (today.getMonthValue()) {
            case 5, 6 -> Optional.of(card(CardKind.SEASONAL, 500, "summer_aircon", "aircon", 0));
            case 2, 3, 8, 9 -> Optional.of(card(CardKind.SEASONAL, 450, "moving_peak", "move_in", 0));
            default -> Optional.empty();
        };
    }

    /** Saved home size: price a clean without asking for the size again. */
    private static Optional<FeedCard> sizeEstimate(FeedFacts f) {
        return Optional.ofNullable(f.sizePyeong()).map(p -> card(CardKind.SIZE_ESTIMATE, 350, "saved_home_size", "studio", p));
    }

    /** Repeat customer: a subscription saves them the next booking. */
    private static Optional<FeedCard> subscription(FeedFacts f) {
        if (f.recentBookings() < SUBSCRIPTION_MIN_BOOKINGS) return Optional.empty();
        return Optional.of(card(CardKind.SUBSCRIPTION, 600, "repeat_customer", null, f.recentBookings()));
    }

    /** The number shown for a district: under ten it reads as "5+", from ten up it rounds down to the ten ("30+"). */
    public static long bucketHomes(long homes) { return homes < 10 ? MIN_DISTRICT_K : homes / 10 * 10; }

    /** Aggregate district proof, shown only when enough distinct homes are behind the number. The count is bucketed. */
    private static Optional<FeedCard> districtProof(FeedFacts f) {
        District d = f.district();
        if (d == null || d.homes() < MIN_DISTRICT_K) return Optional.empty();
        return Optional.of(new FeedCard(CardKind.DISTRICT_PROOF, 200, null, null, "district_booked", bucketHomes(d.homes()), d.name()));
    }

    /**
     * Ranked, explained feed. Deterministic: score descending, then kind order; one card per kind. Without
     * {@code today} the feed is empty: time is an input, never read here.
     */
    public static List<FeedCard> rank(FeedFacts f) {
        LocalDate today = f.today();
        if (today == null) return List.of();
        List<FeedCard> cards = new ArrayList<>(Stream.of(resumeQuote(f), nextDue(f, today), rebookPartner(f, today), seasonal(today),
                        sizeEstimate(f), subscription(f), districtProof(f))
                .flatMap(Optional::stream)
                .filter(c -> f.marketingConsent() || !c.kind().needsMarketing())
                .toList());
        cards.sort(Comparator.comparingLong(FeedCard::score).reversed().thenComparing(FeedCard::kind));
        return List.copyOf(cards.subList(0, Math.min(cards.size(), FEED_LIMIT)));
    }
}
