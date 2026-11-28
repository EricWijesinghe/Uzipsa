package malkkeum.contract;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import org.junit.jupiter.api.BeforeEach;

/** Base of the ported Rust integration tests: each test starts on emptied account tables, like sqlx::test's fresh database. */
abstract class AuthSuite {
    protected final Target app = Target.underTest();

    @BeforeEach
    void freshDatabase() {
        assumeTrue(Common.enabled(), "CONTRACT_DATABASE_URL and CONTRACT_JWT_SECRET not set");
        Common.reset();
    }
}
