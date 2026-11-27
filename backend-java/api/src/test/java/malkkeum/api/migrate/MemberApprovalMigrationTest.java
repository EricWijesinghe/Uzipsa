package malkkeum.api.migrate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.net.URI;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import malkkeum.api.core.Config;
import malkkeum.api.core.Db;
import org.junit.jupiter.api.Test;

/**
 * rust: tests/member_approval_migration.rs — the approval migration moves invites that were waiting before it shipped,
 * on a database that already has them. Uses its own scratch database next to TEST_DATABASE_URL's, emptied first.
 */
class MemberApprovalMigrationTest {
    /** Version of 0335_member_approval.sql; every earlier migration is applied first. */
    private static final long APPROVAL_VERSION = 335;

    @Test
    void invitesWaitingBeforeTheApprovalMigrationMoveToPendingApproval() throws Exception {
        String url = System.getenv("TEST_DATABASE_URL");
        assumeFalse(url == null || url.isBlank(), "TEST_DATABASE_URL not set");
        Config.DbSettings s = new Config.DbSettings(1, 0, 60_000, 500);
        URI u = new URI(url);
        String name = u.getPath().substring(1) + "_memberapproval";
        try (Connection c = Db.connect(Db.target(url, s)); Statement st = c.createStatement()) {
            st.execute("DROP DATABASE IF EXISTS \"" + name + "\"");
            st.execute("CREATE DATABASE \"" + name + "\"");
        }
        String scratch = new URI(u.getScheme(), u.getRawUserInfo() == null ? null : u.getUserInfo(), u.getHost(), u.getPort(), "/" + name, u.getQuery(), null).toString();
        List<SqlxMigrator.Migration> all = SqlxMigrator.embedded();
        try (Connection c = Db.connect(Db.migrationTarget(scratch, s)); Statement st = c.createStatement()) {
            SqlxMigrator.run(c, all.stream().filter(m -> m.version() < APPROVAL_VERSION).toList());
            st.execute("INSERT INTO pros (id, phone) VALUES ('0190f3a2-7b1c-7cde-8f00-000000000001', '01099990001')");
            st.execute("INSERT INTO team_members (id, pro_id, name, phone, role, invite_status) VALUES ('0190f3a2-7b1c-7cde-8f00-000000000002', "
                    + "'0190f3a2-7b1c-7cde-8f00-000000000001', 'Waiting', '01099990002', 'member', 'invited')");
            SqlxMigrator.run(c, all);
            try (ResultSet rs = st.executeQuery("SELECT invite_status FROM team_members WHERE id = '0190f3a2-7b1c-7cde-8f00-000000000002'")) {
                rs.next();
                assertEquals("pending_approval", rs.getString(1));
            }
        }
        try (Connection c = Db.connect(Db.target(url, s)); Statement st = c.createStatement()) {
            st.execute("DROP DATABASE IF EXISTS \"" + name + "\"");
        }
    }
}
