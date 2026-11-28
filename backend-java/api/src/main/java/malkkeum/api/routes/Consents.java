package malkkeum.api.routes;

import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import java.util.List;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Sql;
import malkkeum.domain.Req;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.annotation.JsonNaming;

/** Customer consents recorded at sign-up. rust: privacy.rs (CONSENT_VERSION, CONSENTS, check_signup_consents, record_signup). */
public final class Consents {
    /** Version of the policy texts the customer agrees to; every stored consent with another version stops counting. */
    public static final String CONSENT_VERSION = "2026-11-17";
    /** Kinds a customer can answer. */
    static final List<String> KINDS = List.of("terms", "privacy", "overseas_transfer", "marketing", "location");
    /** Kinds a sign-up must grant. Overseas transfer (push only) is optional. */
    static final List<String> SIGNUP_REQUIRED = List.of("terms", "privacy");

    private Consents() {}

    /** One consent answer as the app sends it. */
    @JsonNaming(SnakeCaseStrategy.class)
    public record ConsentChange(@Req String kind, @Req boolean granted, @Req String version) {}

    /** Every change names a known kind and the current policy version, each kind at most once. */
    static void checkKindsAndVersions(List<ConsentChange> consents) {
        for (int i = 0; i < consents.size(); i++) {
            ConsentChange c = consents.get(i);
            if (!KINDS.contains(c.kind())) throw ApiError.badRequest("invalid_consent_kind");
            if (!c.version().equals(CONSENT_VERSION)) throw ApiError.badRequest("stale_consent_version");
            for (int j = 0; j < i; j++) if (consents.get(j).kind().equals(c.kind())) throw ApiError.badRequest("duplicate_consent_kind");
        }
    }

    /** Sign-up must grant every required consent for the current policy version. Optional ones may be unticked. */
    static void checkSignupConsents(List<ConsentChange> consents) {
        checkKindsAndVersions(consents);
        boolean missing = SIGNUP_REQUIRED.stream().anyMatch(k -> consents.stream().noneMatch(c -> c.kind().equals(k) && c.granted()));
        if (missing) throw ApiError.badRequest("required_consent");
    }

    /** Records a new customer's consents inside the sign-up transaction, so a refused sign-up leaves no account. */
    static void recordSignup(JdbcClient tx, UUID user, List<ConsentChange> consents) {
        checkSignupConsents(consents);
        for (ConsentChange c : consents) {
            Sql.on(tx, "INSERT INTO user_consents (user_id, kind, version, granted) VALUES ($1,$2,$3,$4)", user, c.kind(), c.version(), c.granted()).update();
        }
    }

    /** Whether a marketing message may go to this customer now. rust: privacy.rs::marketing_allowed. */
    public static boolean marketingAllowed(JdbcClient db, UUID user) { return effective(db, user, "marketing"); }

    /** Whether this customer's data may go abroad now (Google FCM push). rust: privacy.rs::overseas_allowed. */
    public static boolean overseasAllowed(JdbcClient db, UUID user) { return effective(db, user, "overseas_transfer"); }

    /** The latest answer of the kind counts only if it granted the current policy version. rust: privacy.rs::{latest, effective}. */
    private static boolean effective(JdbcClient db, UUID user, String kind) {
        return Sql.on(db, "SELECT DISTINCT ON (kind) kind, version, granted, created_at FROM user_consents WHERE user_id = $1 ORDER BY kind, created_at DESC, id DESC", user)
                .query((rs, n) -> rs.getString(1).equals(kind) && rs.getBoolean(3) && CONSENT_VERSION.equals(rs.getString(2))).list().contains(true);
    }

    /** Advertising kinds: `marketing` and `marketing.*`. rust: privacy.rs::is_marketing. */
    public static boolean isMarketing(String kind) { return kind.equals("marketing") || kind.startsWith("marketing."); }
}
