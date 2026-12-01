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
 * (PUT/DELETE /admin/setup/review) lands with the console phase. The team app has its own number (M3.1,
 * {@link TeamReview}): it signs in only the demo crew, and the customer number only the review customer.
 */
final class Review {
    static final String REVIEW_KEY = "review_account";
    static final String TEAM_KEY = "team_review_account";

    /** Which fixed code a burnt sign-in code was: none (a real SMS code), the customer review's or the team review's. */
    enum Fixed { NONE, CUSTOMER, TEAM }

    private Review() {}

    /** The review account while it is switched on (set and not yet expired). */
    static Object active(JdbcClient db) { return active(db, REVIEW_KEY); }

    static Object active(JdbcClient db, String key) {
        Object v = Json.setting(db, key);
        String at = Json.str(v, "expires_at");
        if (at == null) return null;
        Optional<Instant> t = RustTime.parseRfc3339(at); // rust: DateTime::parse_from_rfc3339
        return t.isPresent() && t.get().isAfter(Instant.now()) ? v : null;
    }

    /** The stored code hash while the review is on and {@code phone} is its number. */
    static Optional<String> codeHash(JdbcClient db, String phone) { return codeHash(db, REVIEW_KEY, phone); }

    private static Optional<String> codeHash(JdbcClient db, String key, String phone) {
        Object v = active(db, key);
        if (v == null || !phone.equals(Json.str(v, "phone"))) return Optional.empty();
        return Optional.ofNullable(Json.str(v, "code_hash"));
    }

    /** The team review's code hash while it is on, {@code phone} is its number and that number is still the demo crew's. */
    static Optional<String> teamCodeHash(JdbcClient db, String phone) {
        return codeHash(db, TEAM_KEY, phone).filter(h -> Sql.on(db,
                "SELECT EXISTS (SELECT 1 FROM pros WHERE phone = $1 AND kind = 'crew' AND demo AND deleted_at IS NULL)", phone).query(Boolean.class).single());
    }

    /**
     * The fixed code to store for a code request on {@code phone}: the customer review's only while no pro, team member or
     * staff member holds the number; the team review's only for the demo crew's number.
     */
    static Optional<String> codeForRequest(JdbcClient db, String phone) {
        Optional<String> hash = codeHash(db, phone);
        if (hash.isEmpty()) return teamCodeHash(db, phone);
        boolean held = Sql.on(db, """
                SELECT EXISTS (SELECT 1 FROM pros WHERE phone = $1)
                             OR EXISTS (SELECT 1 FROM team_members WHERE phone = $1)
                             OR EXISTS (SELECT 1 FROM staff WHERE phone = $1)""", phone).query(Boolean.class).single();
        return held ? Optional.empty() : hash;
    }

    /** True when {@code stored} (a burnt code's hash) is the active fixed code of the review number. */
    static boolean isReviewCode(JdbcClient db, String phone, String stored) { return codeHash(db, phone).filter(stored::equals).isPresent(); }

    /** Which fixed code {@code stored} (a burnt code's hash) is, if any. */
    static Fixed fixed(JdbcClient db, String phone, String stored) {
        if (isReviewCode(db, phone, stored)) return Fixed.CUSTOMER;
        return teamCodeHash(db, phone).filter(stored::equals).isPresent() ? Fixed.TEAM : Fixed.NONE;
    }
}
