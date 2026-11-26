package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.TestDb;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Apple;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Apple server notifications: sign-outs and the stored Apple token go even while account deletion is not ported. */
class AppleEventTest {
    private static JdbcClient db;

    @BeforeAll
    static void open() throws Exception {
        Optional<TestDb> o = TestDb.open("apple");
        assumeTrue(o.isPresent(), "TEST_DATABASE_URL not set");
        db = o.get().db();
    }

    /** A customer signed in with Apple: identity, stored Apple token and a live refresh token. Returns the subject. */
    private static UUID appleCustomer(String appleSub) {
        UUID user = UUID.randomUUID();
        UUID identity = UUID.randomUUID();
        Sql.on(db, "INSERT INTO users (id) VALUES ($1)", user).update(); // a social sign-up has no phone yet
        Sql.on(db, "INSERT INTO user_identities (id, provider, provider_user_id, role, subject_id) VALUES ($1, 'apple', $2, 'customer', $3)",
                identity, appleSub, user).update();
        Sql.on(db, "INSERT INTO social_tokens (identity_id, client_id, refresh_token_enc) VALUES ($1, 'app', 'enc')", identity).update();
        Sql.on(db, "INSERT INTO refresh_tokens (token_hash, subject, role, expires_at, family_id) VALUES ($1, $2, 'customer', now() + interval '30 days', $3)",
                "h-" + user, user, UUID.randomUUID()).update();
        return user;
    }

    private static List<Object> state(UUID user) {
        return List.of(
                Sql.on(db, "SELECT count(*) FROM social_tokens t JOIN user_identities i ON i.id = t.identity_id WHERE i.subject_id = $1", user).query(Long.class).single(),
                Sql.on(db, "SELECT count(*) FROM refresh_tokens WHERE subject = $1 AND revoked_at IS NULL", user).query(Long.class).single());
    }

    @Test
    void accountDeleteSignsOutBeforeItFailsForRedelivery() {
        for (String kind : List.of("account-delete", "account-deleted")) {
            String sub = "001." + UUID.randomUUID();
            UUID user = appleCustomer(sub);
            String jti = "j-" + UUID.randomUUID();
            assertEquals(500, assertThrows(ApiError.class, () -> SocialRoutes.appleNotification(db, new Apple.Notification(jti, kind, sub))).status(), kind);
            assertEquals(List.of(0L, 0L), state(user), kind + ": no live session or Apple token left");
            assertEquals(0L, Sql.on(db, "SELECT count(*) FROM apple_notifications WHERE jti = $1", jti).query(Long.class).single(), "jti released for redelivery");
        }
    }

    @Test
    void consentRevokedEndsSessionsAndOtherEventsDoNothing() {
        String sub = "001." + UUID.randomUUID();
        UUID user = appleCustomer(sub);
        SocialRoutes.appleNotification(db, new Apple.Notification("j-" + UUID.randomUUID(), "email-disabled", sub));
        assertEquals(List.of(1L, 1L), state(user));
        SocialRoutes.appleNotification(db, new Apple.Notification("j-" + UUID.randomUUID(), "consent-revoked", sub));
        assertEquals(List.of(0L, 0L), state(user));
    }
}
