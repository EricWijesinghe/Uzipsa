package malkkeum.api.jobs;

import malkkeum.api.routes.PartnerJobsRoutes;
import malkkeum.api.routes.Consult;
import malkkeum.api.routes.WaitlistOffers;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** The booking jobs' timer loops: noshow, waitlist, quote_close and booking_lifecycle. rust: lib.rs::serve (their spawns). */
@Component
public class BookingJobs {
    /** Scheduler.loop: name, period, skip the first tick, pass. */
    @FunctionalInterface
    interface Looper {
        void loop(String name, long periodSecs, boolean skipFirst, Runnable pass);
    }

    private final JdbcClient db;
    private final Jobs jobs;
    private final Noshow noshow;
    private final WaitlistOffers waitlist;
    private final Consult consult;

    public BookingJobs(JdbcClient db, Jobs jobs, Noshow noshow, WaitlistOffers waitlist, Consult consult) {
        this.db = db;
        this.jobs = jobs;
        this.noshow = noshow;
        this.waitlist = waitlist;
        this.consult = consult;
    }

    void start(Looper l) {
        l.loop(Noshow.JOB, Noshow.EVERY_SECS, false, () -> jobs.run(Noshow.JOB, noshow::scan));
        l.loop(WaitlistOffers.JOB, WaitlistOffers.EVERY_SECS, false, () -> jobs.run(WaitlistOffers.JOB, waitlist::expirePass));
        l.loop(PartnerJobsRoutes.QUOTE_CLOSE_JOB, PartnerJobsRoutes.STALE_QUOTE_PASS_EVERY_SECS, false,
                () -> jobs.run(PartnerJobsRoutes.QUOTE_CLOSE_JOB, () -> PartnerJobsRoutes.closeStaleQuotes(db)));
        l.loop(Consult.JOB, Consult.EVERY_SECS, false, () -> jobs.run(Consult.JOB, consult::pass));
    }
}
