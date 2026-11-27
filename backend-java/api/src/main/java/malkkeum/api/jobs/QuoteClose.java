package malkkeum.api.jobs;

import malkkeum.api.routes.Util;
import malkkeum.domain.booking.Booking.BookingStatus;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Closes waiting partner quotes whose visit day has passed or whose booking was cancelled. rust: routes/partner_jobs.rs::close_stale_quotes. */
public final class QuoteClose {
    public static final String JOB = "quote_close";
    public static final long EVERY_SECS = 300;

    private QuoteClose() {}

    public static long pass(JdbcClient db) {
        return db.sql("UPDATE quotes q SET state = 'closed' FROM bookings b WHERE q.booking_id = b.id AND q.state = 'waiting' AND (b.visit_date <= "
                + Util.KST_TODAY + " OR b.status = " + BookingStatus.CANCELLED.asI16() + ")").update();
    }
}
