package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import malkkeum.api.core.Config;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Features;
import malkkeum.api.settingsregistry.SettingsRegistry;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * M10.2 minimum sign-in factor per role ({@code feature.sign_in_choices}, settings group {@code access}). Staff
 * minimums are {@code password < totp < passkey}: a passkey meets {@code totp}, and {@code passkey} needs one that
 * answers on this host (else the account signs in with its TOTP and is asked to add one). Team accounts sign in with a
 * phone code on a bound phone; their minimum says whether that phone must also hold a PIN or fingerprint unlock.
 */
final class SignInPolicy {
    static final String PASSWORD = "password";
    static final String TOTP = "totp";
    static final String PASSKEY = "passkey";
    static final String ADMIN_KEY = "auth_min_admin";
    static final String STAFF_KEY = "auth_min_staff";
    static final String TEAM_KEY = "auth_min_team";
    static final String TEAM_UNLOCK = "unlock";
    static final List<String> UNLOCK_KINDS = List.of("none", "pin", "biometric");
    /** Audit action of a phone unlock set up; the switch's self-test reads the developer's. */
    static final String UNLOCK_ENROLLED = "device.unlock_enrolled";

    private SignInPolicy() {}

    /** The stored minimum for a staff role, whatever the switch says (the developer's raise check reads it). */
    static String stored(JdbcClient db, String role) {
        // No env seed for the access keys, so no Config is needed to resolve them.
        return SettingsRegistry.getText(db, null, "admin".equals(role) ? ADMIN_KEY : STAFF_KEY);
    }

    /** The minimum a staff role must meet now: {@code password} while the switch is off. */
    static String minimum(JdbcClient db, String role) {
        return Features.on(db, Features.SIGN_IN_CHOICES) ? stored(db, role) : PASSWORD;
    }

    /** Whether team phones must hold a PIN or fingerprint unlock now. */
    static boolean teamUnlockRequired(JdbcClient db) {
        return Features.on(db, Features.SIGN_IN_CHOICES) && TEAM_UNLOCK.equals(SettingsRegistry.getText(db, null, TEAM_KEY));
    }

    /** Whether the factors held meet {@code min} on this host. */
    static boolean meets(String min, StaffMfa.Factors f) {
        return switch (min) {
            case TOTP -> f.any();
            case PASSKEY -> f.passkeysHere() > 0;
            default -> true;
        };
    }

    /** A passkey minimum still lets an account without a passkey here finish with TOTP; the answer asks it to add one. */
    static boolean passkeyDue(String min, StaffMfa.Factors f) { return PASSKEY.equals(min) && f.passkeysHere() == 0; }

    /** Ways to finish a sign-in: a passkey minimum drops TOTP once a passkey answers here; the own choice goes first. */
    static List<String> methods(String min, StaffMfa.Factors f, String preferred) {
        List<String> m = new ArrayList<>(f.methods());
        if (PASSKEY.equals(min) && f.passkeysHere() > 0) m.remove(TOTP);
        if (preferred != null && m.remove(preferred)) m.add(0, preferred);
        return m;
    }

    /** Whether a TOTP code may finish this sign-in (not once a passkey minimum has a passkey here). */
    static boolean totpAllowed(String min, StaffMfa.Factors f) { return !(PASSKEY.equals(min) && f.passkeysHere() > 0); }

    /**
     * The developer raises the admin minimum only to a factor they hold themselves: TOTP for {@code totp}; for
     * {@code passkey}, a passkey on this host and TOTP (the way in from any other host).
     */
    static boolean developerHolds(String min, StaffMfa.Factors f) {
        return switch (min) {
            case TOTP -> f.totp();
            case PASSKEY -> f.totp() && f.passkeysHere() > 0;
            default -> true;
        };
    }

    /** The switch's self-test: the developer set up a phone unlock and holds the stored admin minimum on this host. */
    static boolean selfTested(JdbcClient db, HttpServletRequest req, Config cfg, UUID developer) {
        boolean enrolled = Sql.on(db, "SELECT EXISTS (SELECT 1 FROM audit_log WHERE action = $1 AND actor_id = $2)", UNLOCK_ENROLLED, developer)
                .query(Boolean.class).single();
        return enrolled && developerHolds(stored(db, "admin"), StaffMfa.factors(db, req, cfg, developer));
    }
}
