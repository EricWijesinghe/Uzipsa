package malkkeum.domain.partner;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.Set;
import malkkeum.domain.Req;
import malkkeum.domain.Text;
import malkkeum.domain.Won;
import malkkeum.domain.schedule.Schedule;
import malkkeum.domain.schedule.Schedule.DayPart;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/** Partner (pro) rules: job visibility, payout math, weekly settlement date. rust: partner.rs */
public final class Partner {
    /** Platform fee default (prototype 20%, decision #2). */
    public static final long DEFAULT_FEE_BPS = 2_000;
    public static final DayOfWeek PAYOUT_WEEKDAY = DayOfWeek.WEDNESDAY;
    private static final int WEEK_DAYS = 7;

    private Partner() {}

    @JsonNaming(SnakeCaseStrategy.class)
    public record Payout(@Req Won gross, @Req Won fee, @Req Won net) {}

    public static Payout payout(Won gross, long feeBps) {
        Won fee = gross.timesBps(feeBps);
        return new Payout(gross, fee, gross.minus(fee));
    }

    /** The first payout weekday strictly after the completion date. */
    public static LocalDate payoutDate(LocalDate completed) {
        int ahead = Math.floorMod(PAYOUT_WEEKDAY.getValue() - completed.getDayOfWeek().getValue(), WEEK_DAYS);
        return completed.plusDays(ahead == 0 ? WEEK_DAYS : ahead);
    }

    /** {@code weekdays} are u8, 0 = Monday. */
    @JsonNaming(SnakeCaseStrategy.class)
    public record PartnerPrefs(@Req Set<String> services, @Req Set<String> districts, @Req Set<Integer> weekdays, @Req Set<DayPart> dayParts,
            @Req Set<LocalDate> daysOff, @Req boolean verifiedAndActive) {
        public PartnerPrefs {
            services = Set.copyOf(services);
            districts = Set.copyOf(districts);
            weekdays = Set.copyOf(weekdays);
            weekdays.forEach(w -> Text.u8("weekdays", w));
            dayParts = Set.copyOf(dayParts);
            daysOff = Set.copyOf(daysOff);
        }

        public static PartnerPrefs empty() { return new PartnerPrefs(Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), false); }

        public PartnerPrefs withVerifiedAndActive(boolean v) { return new PartnerPrefs(services, districts, weekdays, dayParts, daysOff, v); }
    }

    /** What a pro can see before accepting (no address, no customer). {@code startHour} is a u8. */
    public record JobFacts(String serviceCode, String districtCode, LocalDate visitDate, int startHour) {}

    /** Partner spec rule 1. */
    public static boolean isVisible(PartnerPrefs p, JobFacts j) {
        int weekday = j.visitDate().getDayOfWeek().getValue() - 1;
        return p.verifiedAndActive()
                && p.services().contains(j.serviceCode())
                && p.districts().contains(j.districtCode())
                && p.weekdays().contains(weekday)
                && p.dayParts().contains(Schedule.dayPart(j.startHour()))
                && !p.daysOff().contains(j.visitDate());
    }
}
