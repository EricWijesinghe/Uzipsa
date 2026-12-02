package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import java.util.Optional;
import malkkeum.api.core.Sql;
import malkkeum.api.routes.MoneyApp.Res;
import malkkeum.api.routes.MoneyApp.Staff;
import malkkeum.api.security.Features;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** M10.1: the holder of an account an admin changed gets a text (dev mode queues texts without a provider), never a secret. */
class StaffNoticeAppTest {
    private static final String STEP = "x-step-up";
    private static final String PHONE = "01066660000";
    private static MoneyApp app;

    @BeforeAll
    static void boot() throws Exception {
        Optional<MoneyApp> m = MoneyApp.boot(true);
        assumeTrue(m.isPresent(), "TEST_DATABASE_URL not set");
        app = m.get();
    }

    @AfterAll
    static void stop() {
        if (app == null) return;
        Features.set(app.db, Features.ACCOUNT_CONTROL, false);
        app.close();
    }

    private static long texts(String kind) {
        return app.count("SELECT count(*) FROM notification_outbox WHERE kind = $1 AND phone = $2", kind, PHONE);
    }

    @Test
    void theHolderIsToldOfATemporaryPasswordAndAFactorReset() throws Exception {
        Features.set(app.db, Features.ACCOUNT_CONTROL, true);
        Staff admin = app.staff("admin");
        Staff consultant = app.staff("consultant");
        Sql.on(app.db, "UPDATE staff SET phone = $2 WHERE id = $1", consultant.id(), PHONE).update();
        String base = "/v1/admin/staff/" + consultant.id() + "/";

        Res issued = app.call("POST", base + "temp-password", admin.token(), null, STEP, admin.stepup());
        assertEquals(200, issued.status(), issued.toString());
        assertEquals(1, texts("staff.temp_password_notice"));
        assertEquals(0, app.count("SELECT count(*) FROM notification_outbox WHERE phone = $1 AND strpos(body, $2) > 0", PHONE, (String) issued.at("password")),
                "the text never carries the password");

        assertEquals(200, app.call("POST", base + "mfa/reset", admin.token(), null, STEP, admin.stepup()).status());
        assertEquals(1, texts("staff.mfa_reset_notice"));
        assertEquals(0, app.count("SELECT count(*) FROM audit_log WHERE action LIKE 'staff.%notice_skipped' AND target = $1", consultant.id().toString()));
    }
}
