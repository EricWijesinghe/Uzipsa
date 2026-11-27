package malkkeum.api.marketing;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import malkkeum.api.routes.Consents;

/**
 * Advertising quiet hours (정보통신망법 제50조: no ads 21:00-08:00 KST). Only what the notification outbox needs; the
 * campaign job lands with the marketing module. rust: marketing.rs::{quiet_hours, ad_suppressed, next_send_time}.
 */
public final class Marketing {
    static final int QUIET_START_HOUR = 21;
    static final int QUIET_END_HOUR = 8;
    private static final ZoneOffset KST = ZoneOffset.ofHours(9);

    private Marketing() {}

    public static boolean quietHours(Instant t) {
        int h = LocalDateTime.ofInstant(t, KST).getHour();
        return !(h >= QUIET_END_HOUR && h < QUIET_START_HOUR);
    }

    /** True when a notification of this kind must be held: marketing kinds inside quiet hours. */
    public static boolean adSuppressed(String kind, Instant now) { return Consents.isMarketing(kind) && quietHours(now); }

    /** {@code t} itself outside quiet hours, otherwise the next 08:00 KST. */
    public static Instant nextSendTime(Instant t) {
        if (!quietHours(t)) return t;
        LocalDateTime local = LocalDateTime.ofInstant(t, KST);
        var day = local.getHour() >= QUIET_START_HOUR ? local.toLocalDate().plusDays(1) : local.toLocalDate();
        return day.atTime(QUIET_END_HOUR, 0).toInstant(KST);
    }
}
