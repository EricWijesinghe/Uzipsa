package malkkeum.api.routes;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Json;
import malkkeum.api.core.Sql;
import malkkeum.api.realtime.Notify;
import malkkeum.api.realtime.Recipient;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The rules of a pool worker's day with a team leader (crew_days, migrations 9140 and 9230), shared by the office board,
 * the office's answer to a leader's request and the crew_days job. A day is offered (pending), then the worker accepts
 * or rejects it in the team app; an offer still pending at 23:00 KST the evening before is accepted then, unless it was
 * made after that time. The worker hears about tomorrow's day at 19:00.
 */
public final class CrewDays {
    public static final ZoneId KST = ZoneId.of("Asia/Seoul");
    public static final int REMIND_HOUR = 19;
    public static final int DEADLINE_HOUR = 23;
    /** The highest base day wage the console takes (a typo guard, not a policy). */
    public static final long MAX_WAGE = 10_000_000L;
    static final String ACTIVE_WORKER = """
            SELECT EXISTS (SELECT 1 FROM team_members m JOIN pros p ON p.id = m.pro_id
                            WHERE m.id = $1 AND p.kind = 'pool' AND m.invite_status = 'active')""";
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("M월 d일(E)", Locale.KOREAN);

    private CrewDays() {}

    /** 23:00 KST the evening before {@code day}: a pending offer made before then is accepted at this time. */
    public static Instant deadline(LocalDate day) { return day.minusDays(1).atTime(DEADLINE_HOUR, 0).atZone(KST).toInstant(); }

    /** 19:00 KST the evening before {@code day}: the reminder goes out from then until the deadline. */
    public static Instant remindFrom(LocalDate day) { return day.minusDays(1).atTime(REMIND_HOUR, 0).atZone(KST).toInstant(); }

    /** Whether a pending offer made at {@code offeredAt} for {@code day} counts as accepted at {@code now}. */
    public static boolean autoAccepts(LocalDate day, Instant offeredAt, Instant now) {
        Instant cut = deadline(day);
        return !now.isBefore(cut) && offeredAt.isBefore(cut);
    }

    /** Whether the next-day reminder for {@code day} is due at {@code now}. */
    public static boolean remindDue(LocalDate day, Instant now) { return !now.isBefore(remindFrom(day)) && now.isBefore(deadline(day)); }

    /** The SQL form of {@link #deadline} for a date column (Postgres: date + time is a local timestamp). */
    public static String deadlineSql(String col) { return "((" + col + " - 1) + time '" + DEADLINE_HOUR + ":00') AT TIME ZONE 'Asia/Seoul'"; }

    /** The SQL form of {@link #remindFrom} for a date column. */
    public static String remindFromSql(String col) { return "((" + col + " - 1) + time '" + REMIND_HOUR + ":00') AT TIME ZONE 'Asia/Seoul'"; }

    /** The reminder text: tomorrow's leader, the first job (hour and area) when one may be named, and the 23:00 rule while pending. */
    public static String reminderBody(LocalDate day, String leader, Integer firstHour, String area, boolean pending) {
        StringBuilder s = new StringBuilder(DAY.format(day)).append(' ').append(leader == null || leader.isBlank() ? "배정된" : leader).append(" 팀장 팀 근무입니다.");
        if (firstHour != null) {
            s.append(" 첫 작업 ").append(firstHour).append("시");
            if (area != null && !area.isBlank()) s.append(", ").append(area);
            s.append('.');
        }
        if (pending) s.append(" 응답이 없으면 23시에 수락으로 처리돼요.");
        return s.toString();
    }

    static boolean activeWorker(JdbcClient db, UUID member) { return Sql.on(db, ACTIVE_WORKER, member).query(Boolean.class).single(); }

    static boolean dayOff(JdbcClient db, UUID member, LocalDate day) {
        return Sql.on(db, "SELECT EXISTS (SELECT 1 FROM crew_days_off WHERE member_id = $1 AND day = $2)", member, day).query(Boolean.class).single();
    }

    /** The leader the worker already works for (or was offered to) that day, unless the worker rejected it. */
    static UUID takenBy(JdbcClient db, UUID member, LocalDate day) {
        return Sql.on(db, "SELECT pro_id FROM crew_days WHERE member_id = $1 AND work_date = $2 AND status <> 'rejected'", member, day)
                .query(UUID.class).optional().orElse(null);
    }

    /**
     * Gives the worker to {@code leader} for {@code day}: a new offer at the worker's base wage, or a leader change that
     * keeps the worker's answer, except a rejection, which becomes a fresh offer (and restarts the 23:00 clock). A
     * changed leader is reminded again. 409 worker_day_off on a day the worker marked off.
     */
    static void offer(JdbcClient db, UUID member, UUID leader, LocalDate day) {
        // shortcut: the day-off check and the insert are not locked together, so a day off marked in the same instant can
        // stand next to an offer; the board shows both. Lock on the member if that ever matters.
        if (dayOff(db, member, day)) throw ApiError.conflict("worker_day_off");
        Sql.on(db, """
                INSERT INTO crew_days (member_id, pro_id, work_date, wage) VALUES ($1, $2, $3, (SELECT base_day_wage FROM team_members WHERE id = $1))
                ON CONFLICT (member_id, work_date) DO UPDATE SET pro_id = EXCLUDED.pro_id, updated_at = now(),
                   wage = COALESCE(crew_days.wage, EXCLUDED.wage),
                   reminded_at = CASE WHEN crew_days.pro_id = EXCLUDED.pro_id AND crew_days.status <> 'rejected' THEN crew_days.reminded_at END,
                   offered_at = CASE WHEN crew_days.status = 'rejected' THEN now() ELSE crew_days.offered_at END,
                   status = CASE WHEN crew_days.status = 'rejected' THEN 'pending' ELSE crew_days.status END,
                   reject_reason = CASE WHEN crew_days.status = 'rejected' THEN NULL ELSE crew_days.reject_reason END,
                   decided_at = CASE WHEN crew_days.status = 'rejected' THEN NULL ELSE crew_days.decided_at END""",
                member, leader, day).update();
    }

    /** After commit: the worker's inbox, push and live event for an offered day. */
    static void announceOffer(Notify notify, UUID member, LocalDate day) {
        notify.notify(Recipient.member(member), "crew.day.offered", "근무 제안", DAY.format(day) + " 근무 제안이 왔어요. 팀 앱에서 수락하거나 거절해 주세요.",
                Json.obj("date", day.toString()));
    }
}
