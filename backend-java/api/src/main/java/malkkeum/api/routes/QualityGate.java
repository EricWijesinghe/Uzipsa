package malkkeum.api.routes;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Sql;
import malkkeum.api.settingsregistry.SettingsRegistry;
import malkkeum.domain.DomainError;
import malkkeum.domain.quality.Quality;
import malkkeum.domain.training.Training;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Job-offer gate for accepting a job: auto-pause first, then, only when the owner has turned on training_gate_enabled,
 * every required published training module. rust: quality.rs::{check_offer_gate, training_gate, parse_status}.
 */
// shortcut: only the gate the deposit path needs; the quality routes and job are the partner slice of the port.
public final class QualityGate {
    private QualityGate() {}

    static Optional<Quality.QualityStatus> parseStatus(String s) {
        return switch (s) {
            case "ok" -> Optional.of(Quality.QualityStatus.OK);
            case "warning" -> Optional.of(Quality.QualityStatus.WARNING);
            case "paused" -> Optional.of(Quality.QualityStatus.PAUSED);
            case "overridden_by_owner" -> Optional.of(Quality.QualityStatus.OVERRIDDEN_BY_OWNER);
            default -> Optional.empty();
        };
    }

    public static void checkOfferGate(JdbcClient db, Config cfg, UUID pro) {
        Optional<String> status = Sql.on(db, "SELECT status FROM partner_quality WHERE pro_id = $1", pro).query(String.class).optional();
        if (status.flatMap(QualityGate::parseStatus).filter(s -> !Quality.canReceiveOffers(s)).isPresent()) throw ApiError.conflict("quality_paused");
        if (!SettingsRegistry.getFlag(db, cfg, "training_gate_enabled")) return;
        List<Boolean> requiredDone = Sql.on(db, """
                SELECT tp.completed_at IS NOT NULL FROM training_modules m
                         LEFT JOIN training_progress tp ON tp.module_id = m.id AND tp.pro_id = $1
                         WHERE m.required AND m.published""", pro).query(Boolean.class).list();
        try {
            Training.checkCanReceiveJobs(requiredDone);
        } catch (DomainError e) {
            throw ApiError.conflict("training_required");
        }
    }
}
