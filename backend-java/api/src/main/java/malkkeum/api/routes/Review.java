package malkkeum.api.routes;

import java.time.Instant;
import java.util.Optional;
import malkkeum.api.core.Json;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.Sql;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Store-review demo login: one phone number whose sign-in code is fixed by the owner, so app reviewers abroad can log
 * in without a Korean SMS. The code still goes through otp_codes, so the attempt and hourly limits apply. rust:
 * routes/setup.rs (active_review, review_code_hash, review_code_for_request, is_review_code); the owner's switch
 * (PUT/DELETE /admin/setup/review) lands with the console phase.
 */
final class Review {
    static final String REVIEW_KEY = "review_account";

    private Review() {}

    /** The review account while it is switched on (set and not yet expired). */
    static Object active(JdbcClient db) {
        Object v = Json.setting(db, REVIEW_KEY);
        String at = Json.str(v, "expires_at");
        if (at == null) return null;
        Optional<Instant> t = RustTime.parseRfc3339(at); // rust: DateTime::parse_from_rfc3339
        return t.isPresent() && t.get().isAfter(Instant.now()) ? v : null;
    }

    /** The stored code hash while the review is on and {@code phone} is its number. */
    static Optional<String> codeHash(JdbcClient db, String phone) {
        Object v = active(db);
        if (v == null || !phone.equals(Json.str(v, "phone"))) return Optional.empty();
        return Optional.ofNullable(Json.str(v, "code_hash"));
    }

    /** The fixed code to store for a code request on {@code phone}: only while no pro, team member or staff member holds the number. */
    static Optional<String> codeForRequest(JdbcClient db, String phone) {
        Optional<String> hash = codeHash(db, phone);
        if (hash.isEmpty()) return hash;
        boolean held = Sql.on(db, """
                SELECT EXISTS (SELECT 1 FROM pros WHERE phone = $1)
                             OR EXISTS (SELECT 1 FROM team_members WHERE phone = $1)
                             OR EXISTS (SELECT 1 FROM staff WHERE phone = $1)""", phone).query(Boolean.class).single();
        return held ? Optional.empty() : hash;
    }

    /** True when {@code stored} (a burnt code's hash) is the active fixed code of the review number. */
    static boolean isReviewCode(JdbcClient db, String phone, String stored) { return codeHash(db, phone).filter(stored::equals).isPresent(); }
}
