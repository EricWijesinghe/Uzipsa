package malkkeum.api.routes;

import malkkeum.api.realtime.Recipient;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Json;
import malkkeum.api.core.Sql;
import malkkeum.api.jobs.Automation;
import malkkeum.api.realtime.Notify;
import malkkeum.api.settingsregistry.SettingsRegistry;
import malkkeum.domain.Serde;
import malkkeum.domain.quality.Quality.OwnerOverride;
import malkkeum.domain.quality.Quality.QualityInputs;
import malkkeum.domain.quality.Quality.QualityStatus;
import malkkeum.domain.quality.Quality.QualityThresholds;
import malkkeum.domain.training.Training;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Partner quality: the recompute pass (90-day aggregates, stored score, auto-pause, one warning notice), the job-offer
 * gate and the partner's own card. rust: quality.rs.
 */
public final class Quality {
    private static final Logger LOG = LoggerFactory.getLogger(Quality.class);
    public static final String JOB = "quality";
    public static final long RECOMPUTE_EVERY_SECS = 3600;
    /** One row per partner. Counts only; the domain turns them into a score. */
    static final String INPUTS_SQL = """

            SELECT p.id,
              (SELECT COALESCE(sum(r.rating), 0)::bigint FROM reviews r WHERE r.pro_id = p.id AND NOT r.hidden AND r.created_at >= $1),
              (SELECT count(*) FROM reviews r WHERE r.pro_id = p.id AND NOT r.hidden AND r.created_at >= $1),
              (SELECT count(*) FROM bookings b WHERE b.pro_id = p.id AND {allowed} AND b.visit_date >= $2),
              (SELECT count(*) FROM bookings b WHERE b.pro_id = p.id AND {allowed} AND b.visit_date >= $2 AND b.status = 3),
              (SELECT count(*) FROM bookings b WHERE b.pro_id = p.id AND {allowed} AND b.visit_date >= $2 AND b.checked_in_at IS NOT NULL),
              (SELECT count(*) FROM bookings b WHERE b.pro_id = p.id AND {allowed} AND b.visit_date >= $2 AND b.checked_in_at IS NOT NULL
                 AND b.checked_in_at <= ((b.visit_date + b.start_hour * interval '1 hour') AT TIME ZONE 'Asia/Seoul') + make_interval(mins => $3)),
              (SELECT count(*) FROM cases c JOIN bookings b ON b.id = c.booking_id WHERE b.pro_id = p.id AND {allowed} AND c.kind = 'no_show' AND c.created_at >= $1),
              (SELECT count(*) FROM cases c JOIN bookings b ON b.id = c.booking_id WHERE b.pro_id = p.id AND {allowed} AND c.kind = 'complaint' AND c.created_at >= $1)
            FROM pros p""".replace("{allowed}", Automation.allowed("b"));

    private Quality() {}

    /** u32::try_from: a negative count is a 500 for that partner. */
    static long toU32(long v) {
        if (v < 0 || v > 0xFFFF_FFFFL) throw ApiError.internal("negative quality count " + v, null);
        return v;
    }

    static QualityInputs inputsOf(long[] r) {
        QualityInputs i = new QualityInputs(toU32(r[0]), toU32(r[1]), toU32(r[2]), toU32(r[3]), toU32(r[4]), toU32(r[5]), toU32(r[6]), toU32(r[7]));
        i.validate();
        return i;
    }

    /** Owner thresholds from the single quality_settings row. */
    static QualityThresholds thresholds(JdbcClient db) {
        return db.sql("SELECT warning_below, pause_below FROM quality_settings WHERE id = 1")
                .query((rs, n) -> new QualityThresholds(rs.getShort(1) & 0xff, rs.getShort(2) & 0xff)).single();
    }

    /** Job-offer gate for accepting a job: auto-pause first, then the required training when the owner turned the gate on. */
    public static void checkOfferGate(JdbcClient db, Config cfg, UUID pro) {
        Optional<String> status = Sql.on(db, "SELECT status FROM partner_quality WHERE pro_id = $1", pro).query(String.class).optional();
        Optional<QualityStatus> parsed = status.flatMap(Quality::parseStatus);
        if (parsed.isPresent() && !malkkeum.domain.quality.Quality.canReceiveOffers(parsed.get())) throw ApiError.conflict("quality_paused");
        if (!SettingsRegistry.getFlag(db, cfg, "training_gate_enabled")) return;
        List<Boolean> requiredDone = Sql.on(db, """
                SELECT tp.completed_at IS NOT NULL FROM training_modules m
                         LEFT JOIN training_progress tp ON tp.module_id = m.id AND tp.pro_id = $1
                         WHERE m.required AND m.published""", pro).query(Boolean.class).list();
        try {
            Training.checkCanReceiveJobs(requiredDone);
        } catch (RuntimeException e) {
            throw ApiError.conflict("training_required");
        }
    }

    /** Score, status, components and tips from the last recompute; a partner never scored gets nulls and no tips. */
    public static Object read(JdbcClient db, UUID pro) {
        record Row(int score, String status, String inputs) {}
        Optional<Row> row = Sql.on(db, "SELECT score, status, inputs FROM partner_quality WHERE pro_id = $1", pro)
                .query((rs, n) -> new Row(rs.getShort(1), rs.getString(2), rs.getString(3))).optional();
        if (row.isEmpty()) return Json.obj("score", null, "status", null, "components", null, "tips", List.of());
        QualityInputs inputs;
        try {
            inputs = Serde.read(row.get().inputs(), QualityInputs.class);
        } catch (RuntimeException e) {
            throw ApiError.internal("bad stored quality inputs", e);
        }
        var components = malkkeum.domain.quality.Quality.components(inputs);
        return Json.obj("score", (long) row.get().score(), "status", row.get().status(), "components", GrowthRoutes.serde(components),
                "tips", GrowthRoutes.serde(malkkeum.domain.quality.Quality.tips(components)));
    }

    static Optional<QualityStatus> parseStatus(String s) {
        return Optional.ofNullable(switch (s) {
            case "ok" -> QualityStatus.OK;
            case "warning" -> QualityStatus.WARNING;
            case "paused" -> QualityStatus.PAUSED;
            case "overridden_by_owner" -> QualityStatus.OVERRIDDEN_BY_OWNER;
            default -> null;
        });
    }

    static String statusStr(QualityStatus s) {
        return switch (s) {
            case OK -> "ok";
            case WARNING -> "warning";
            case PAUSED -> "paused";
            case OVERRIDDEN_BY_OWNER -> "overridden_by_owner";
        };
    }

    /** Recomputes every partner. A partner that fails is logged and skipped. Returns how many were stored. */
    public static long recomputePass(JdbcClient db, Config cfg, Notify notify, Instant now) {
        QualityThresholds t = thresholds(db);
        long windowDays = SettingsRegistry.getInt(db, cfg, "quality_window_days");
        long graceMin = SettingsRegistry.getInt(db, cfg, "quality_on_time_grace_min");
        Instant sinceTs = now.minus(Duration.ofDays(windowDays));
        LocalDate sinceDate = LocalDate.ofInstant(sinceTs, ZoneOffset.UTC);
        record In(UUID pro, long[] counts) {}
        List<In> rows = Sql.on(db, INPUTS_SQL, Bookings.odt(sinceTs), sinceDate, (int) graceMin)
                .query((rs, n) -> {
                    long[] c = new long[8];
                    for (int k = 0; k < c.length; k++) c[k] = rs.getLong(k + 2);
                    return new In(rs.getObject(1, UUID.class), c);
                }).list();
        long done = 0;
        for (In row : rows) {
            try {
                recomputeOne(db, notify, t, row.pro(), inputsOf(row.counts()));
                done++;
            } catch (RuntimeException e) {
                LOG.warn("quality recompute skipped partner pro={} error={}", row.pro(), e.toString());
            }
        }
        return done;
    }

    static void recomputeOne(JdbcClient db, Notify notify, QualityThresholds t, UUID pro, QualityInputs inputs) {
        record Prev(String status, boolean lift) {}
        Optional<Prev> previous = Sql.on(db, "SELECT status, lift_pause FROM partner_quality WHERE pro_id = $1", pro)
                .query((rs, n) -> new Prev(rs.getString(1), rs.getBoolean(2))).optional();
        boolean lift = previous.map(Prev::lift).orElse(false);
        QualityStatus prevStatus = previous.flatMap(p -> parseStatus(p.status())).orElse(null);
        int score = malkkeum.domain.quality.Quality.score(inputs);
        QualityStatus status = malkkeum.domain.quality.Quality.status(score, t, new OwnerOverride(lift));
        Sql.on(db, """
                INSERT INTO partner_quality (pro_id, score, status, lift_pause, inputs, computed_at) VALUES ($1, $2, $3, $4, $5, now())
                         ON CONFLICT (pro_id) DO UPDATE SET score = EXCLUDED.score, status = EXCLUDED.status, inputs = EXCLUDED.inputs, computed_at = now()""",
                pro, (short) score, statusStr(status), lift, Sql.jsonb(GrowthRoutes.serde(inputs))).update();
        if (malkkeum.domain.quality.Quality.shouldNotifyWarning(prevStatus, status)) {
            notify.notify(Recipient.pro(pro), "quality.warning", "품질 점수가 낮아졌어요", "품질 점수를 확인하고 개선해 주세요.",
                    Json.obj("score", (long) score));
        }
    }
}
