package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/** M10.2 minimum factor rules without a database: what meets each minimum, the methods offered, the developer's raise. */
class SignInPolicyTest {
    private static final StaffMfa.Factors NONE = new StaffMfa.Factors(false, 0, 0, 0);
    private static final StaffMfa.Factors TOTP = new StaffMfa.Factors(true, 0, 0, 10);
    private static final StaffMfa.Factors KEY_ELSEWHERE = new StaffMfa.Factors(true, 1, 0, 10);
    private static final StaffMfa.Factors KEY_HERE = new StaffMfa.Factors(true, 1, 1, 10);
    private static final StaffMfa.Factors KEY_ONLY = new StaffMfa.Factors(false, 1, 1, 0);

    @Test
    void eachMinimumIsMetByItsFactorOrAStrongerOne() {
        for (StaffMfa.Factors f : List.of(NONE, TOTP, KEY_HERE)) assertTrue(SignInPolicy.meets("password", f));
        assertFalse(SignInPolicy.meets("totp", NONE));
        assertTrue(SignInPolicy.meets("totp", TOTP) && SignInPolicy.meets("totp", KEY_ONLY), "a passkey meets totp");
        assertFalse(SignInPolicy.meets("passkey", TOTP));
        assertFalse(SignInPolicy.meets("passkey", KEY_ELSEWHERE), "a passkey answers only on its own host");
        assertTrue(SignInPolicy.meets("passkey", KEY_HERE));
    }

    @Test
    void aPasskeyMinimumDropsTheCodeOnlyWhereAPasskeyAnswers() {
        assertEquals(List.of("passkey", "totp", "recovery"), SignInPolicy.methods("totp", KEY_HERE, null));
        assertEquals(List.of("passkey", "recovery"), SignInPolicy.methods("passkey", KEY_HERE, null));
        assertEquals(List.of("totp", "recovery"), SignInPolicy.methods("passkey", KEY_ELSEWHERE, null), "elsewhere the code still gets in");
        assertTrue(SignInPolicy.passkeyDue("passkey", KEY_ELSEWHERE) && !SignInPolicy.passkeyDue("passkey", KEY_HERE) && !SignInPolicy.passkeyDue("totp", TOTP));
        assertFalse(SignInPolicy.totpAllowed("passkey", KEY_HERE));
        assertTrue(SignInPolicy.totpAllowed("passkey", KEY_ELSEWHERE) && SignInPolicy.totpAllowed("totp", KEY_HERE));
    }

    @Test
    void theOwnChoiceGoesFirstOnlyWhenItIsOffered() {
        assertEquals(List.of("totp", "passkey", "recovery"), SignInPolicy.methods("password", KEY_HERE, "totp"));
        assertEquals(List.of("passkey", "recovery"), SignInPolicy.methods("passkey", KEY_HERE, "totp"), "the minimum wins over the choice");
        assertEquals(List.of("totp", "recovery"), SignInPolicy.methods("password", TOTP, "passkey"));
    }

    @Test
    void theDeveloperRaisesTheAdminMinimumOnlyToWhatTheyHold() {
        assertTrue(SignInPolicy.developerHolds("password", NONE));
        assertFalse(SignInPolicy.developerHolds("totp", KEY_ONLY), "totp means the authenticator app itself");
        assertTrue(SignInPolicy.developerHolds("totp", TOTP));
        assertFalse(SignInPolicy.developerHolds("passkey", KEY_ELSEWHERE));
        assertFalse(SignInPolicy.developerHolds("passkey", KEY_ONLY), "a passkey and the code for other hosts");
        assertTrue(SignInPolicy.developerHolds("passkey", KEY_HERE));
    }
}
