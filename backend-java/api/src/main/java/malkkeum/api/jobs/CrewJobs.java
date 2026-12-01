package malkkeum.api.jobs;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import malkkeum.api.core.Json;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Sms;
import malkkeum.api.integrations.SmsOutbox;
import malkkeum.api.realtime.Notify;
import malkkeum.api.realtime.Recipient;
import malkkeum.api.routes.AssignRoutes;
import malkkeum.api.routes.CrewDays;
import malkkeum.api.security.Features;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The crew_days job (M3.3, while feature.team_app is on), every 5 minutes, one replica at a time: a pending day offer
 * made before 23:00 KST the evening before is auto-accepted from then on, and from 19:00 the worker gets tomorrow's
 * reminder once (inbox and push; an SMS too while feature.sms.worker is on, or when the worker's phone has no push
 * token, so a worker without the app's push still hears before 23:00). The reminder names the leader's first job
 * only when {@link Automation#allowed} lets automation touch that booking. Both steps are idempotent, so a missed tick
 * catches up on the next one (a reminder only until 23:00).
 */
@Component
public class CrewJobs {
    private static final Logger LOG = LoggerFactory.getLogger(CrewJobs.class);
    public static final String JOB = "crew_days";
    public static final long EVERY_SECS = 300;
    static final String REMINDER_TITLE = "내일 근무 안내";

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Notify notify;
    private final SmsOutbox texts;

    public CrewJobs(JdbcClient db, TransactionTemplate tx, Notify notify, SmsOutbox texts) {
        this.db = db;
        this.tx = tx;
        this.notify = notify;
        this.texts = texts;
    }

    /** A day just auto-accepted. */
    record Accepted(long id, UUID member, UUID leader, LocalDate day) {}

    /** A day whose reminder this pass claimed. */
    record Due(long id, UUID member, LocalDate day, String status, String phone, String leaderName, UUID leader, boolean pushable) {}

    /** One pass at {@code now}: [days auto-accepted, reminders sent]. */
    public long[] pass(Instant now) {
        if (!Features.on(db, Features.TEAM_APP)) return new long[] {0, 0};
        return new long[] {autoAccept(now), remind(now)};
    }

    /** Also run by a worker's answer, so an answer after 23:00 never beats an auto-accept this job has not made yet. */
    public long autoAccept(Instant now) {
        OffsetDateTime at = OffsetDateTime.ofInstant(now, ZoneOffset.UTC);
        List<Accepted> rows = Sql.on(db, "UPDATE crew_days SET status = 'auto_accepted', decided_at = $1, updated_at = now()"
                        + " WHERE status = 'pending' AND $1 >= " + CrewDays.deadlineSql("work_date") + " AND offered_at < " + CrewDays.deadlineSql("work_date")
                        + " RETURNING id, member_id, pro_id, work_date", at)
                .query((rs, n) -> new Accepted(rs.getLong(1), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class), rs.getObject(4, LocalDate.class))).list();
        Set<LocalDate> days = new LinkedHashSet<>();
        for (Accepted a : rows) {
            var data = Json.obj("id", a.id(), "date", a.day().toString(), "member_id", a.member().toString(), "status", "auto_accepted");
            notify.send(Recipient.member(a.member()), "crew.day.decided", data);
            notify.send(Recipient.pro(a.leader()), "crew.day.decided", data);
            days.add(a.day());
        }
        for (LocalDate d : days) notify.send(Recipient.STAFF, "assign.changed", Json.obj("date", d.toString()));
        return rows.size();
    }

    long remind(Instant now) {
        OffsetDateTime at = OffsetDateTime.ofInstant(now, ZoneOffset.UTC);
        boolean sms = Features.on(db, Features.SMS_WORKER);
        List<Notify.Queued> pushes = new ArrayList<>();
        List<Long> smsIds = new ArrayList<>();
        Integer claimed = tx.execute(s -> {
            List<Due> due = Sql.on(db, "UPDATE crew_days c SET reminded_at = now() FROM team_members m, pros p"
                            + " WHERE m.id = c.member_id AND p.id = c.pro_id AND c.status IN ('pending', 'accepted') AND c.reminded_at IS NULL"
                            + " AND $1 >= " + CrewDays.remindFromSql("c.work_date") + " AND $1 < " + CrewDays.deadlineSql("c.work_date")
                            + " RETURNING c.id, c.member_id, c.work_date, c.status, m.phone, COALESCE(NULLIF(p.team_name, ''), p.name), c.pro_id,"
                            + " EXISTS (SELECT 1 FROM push_tokens t WHERE t.owner_role = 'member' AND t.owner_id = c.member_id)", at)
                    .query((rs, n) -> new Due(rs.getLong(1), rs.getObject(2, UUID.class), rs.getObject(3, LocalDate.class), rs.getString(4), rs.getString(5),
                            rs.getString(6), rs.getObject(7, UUID.class), rs.getBoolean(8))).list();
            for (Due d : due) {
                Object[] first = firstJob(d.leader(), d.day());
                String body = CrewDays.reminderBody(d.day(), d.leaderName(), (Integer) first[0], (String) first[1], "pending".equals(d.status()));
                pushes.add(notify.enqueue(Recipient.member(d.member()), "crew.day.reminder", REMINDER_TITLE, body, Json.obj("id", d.id(), "date", d.day().toString())));
                if ((sms || !d.pushable()) && d.phone() != null && !d.phone().isBlank()) text(d.phone(), body).ifPresent(smsIds::add);
            }
            return due.size();
        });
        Instant sent = Instant.now();
        for (Notify.Queued q : pushes) notify.deliver(q, sent);
        for (long id : smsIds) texts.attempt(id);
        return claimed == null ? 0 : claimed;
    }

    /** [start hour, area] of the leader's first job that day that automation may name, or [null, null]. */
    private Object[] firstJob(UUID leader, LocalDate day) {
        return Sql.on(db, "SELECT b.start_hour, b.address->>'road_address' FROM bookings b WHERE b.pro_id = $1 AND b.visit_date = $2 AND b.status >= 1 AND "
                        + Automation.allowed("b") + " ORDER BY b.start_hour, b.number LIMIT 1", leader, day)
                .query((rs, n) -> new Object[] {(int) rs.getShort(1), AssignRoutes.area(rs.getString(2))}).optional().orElse(new Object[] {null, null});
    }

    /** Queues the SMS; without a configured sender the push alone goes (logged once per pass is enough noise). */
    private Optional<Long> text(String phone, String body) {
        try {
            return Optional.of(texts.enqueue(Optional.empty(), phone, "crew.day.reminder", new SmsOutbox.Message.Text("[" + REMINDER_TITLE + "] " + body)));
        } catch (Sms.SmsError e) {
            LOG.warn("worker reminder text not queued error={}", e.toString());
            return Optional.empty();
        }
    }
}
