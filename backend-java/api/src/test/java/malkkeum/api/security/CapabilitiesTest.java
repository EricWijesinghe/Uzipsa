package malkkeum.api.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import malkkeum.api.security.Capabilities.Actor;
import malkkeum.api.security.Capabilities.Cap;
import malkkeum.api.security.Capabilities.Grant;
import malkkeum.api.security.Capabilities.Level;
import org.junit.jupiter.api.Test;

/**
 * Capabilities against the agreed role matrix, cell by cell: the matrix (copied verbatim into
 * {@code roles/capability-matrix.md}) is read, each cell turned into a grant by its symbols, and compared with the table.
 * ✓ (or "all") is allowed, – denied, ○ or "own" own scope, "read" read only, anything else a named part; ⓢ needs a
 * step-up and ② a second approver.
 */
class CapabilitiesTest {
    private static final Pattern OWN = Pattern.compile("\\bown\\b");

    static Grant classify(String cell) {
        String c = cell.trim();
        Level level;
        if (c.equals("–")) level = Level.DENY;
        else if (c.startsWith("✓") || c.equals("all")) level = Level.ALLOW;
        else if (c.contains("○") || OWN.matcher(c).find()) level = Level.OWN;
        else if (c.startsWith("read")) level = c.contains("+") ? Level.PARTIAL : Level.READ;
        else level = Level.PARTIAL;
        return new Grant(level, c.contains("ⓢ"), c.contains("②"));
    }

    private static List<String[]> matrix() throws Exception {
        String text;
        try (InputStream in = CapabilitiesTest.class.getResourceAsStream("/roles/capability-matrix.md")) {
            text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        List<String[]> rows = new ArrayList<>();
        for (String line : text.split("\n")) {
            if (!line.startsWith("| ") || line.startsWith("| Capability ")) continue;
            String[] cells = line.split("\\|", -1);
            assertEquals(9, cells.length, line);
            String[] row = new String[7];
            for (int i = 0; i < 7; i++) row[i] = cells[i + 1].trim();
            rows.add(row);
        }
        return rows;
    }

    @Test
    void tableMatchesTheMatrixCellByCell() throws Exception {
        List<String[]> rows = matrix();
        Cap[] caps = Cap.values();
        assertEquals(rows.size(), caps.length, "one capability per matrix row");
        Actor[] actors = Actor.values();
        for (int r = 0; r < caps.length; r++) {
            String[] row = rows.get(r);
            assertTrue(row[0].startsWith(caps[r].row), caps[r] + " is the row \"" + row[0] + "\"");
            for (int a = 0; a < actors.length; a++) {
                assertEquals(classify(row[a + 1]), caps[r].grant(actors[a]), caps[r] + " / " + actors[a] + " cell \"" + row[a + 1] + "\"");
            }
        }
    }

    @Test
    void classifierReadsEachSymbol() {
        assertEquals(new Grant(Level.ALLOW, true, true), classify("✓ⓢ② (holder must match depositor)"));
        assertEquals(new Grant(Level.DENY, false, false), classify("–"));
        assertEquals(new Grant(Level.OWN, false, false), classify("○ assigned jobs"));
        assertEquals(new Grant(Level.OWN, false, false), classify("check-in/out own days only (**no completion**)"));
        assertEquals(new Grant(Level.READ, false, false), classify("read status"));
        assertEquals(new Grant(Level.PARTIAL, false, false), classify("read + correct"));
        assertEquals(new Grant(Level.PARTIAL, true, true), classify("deactivate another admin ②ⓢ"));
        assertEquals(new Grant(Level.PARTIAL, true, false), classify("approve ⓢ; 24 h cooldown; `Owner.notify`"));
    }

    @Test
    void workersNeverCompleteJobsAndOnlyTheDeveloperHoldsKeys() {
        assertEquals(Level.OWN, Cap.JOB_PROGRESS.grant(Actor.TEAM_LEADER).level());
        for (Actor a : Actor.values()) {
            if (a != Actor.DEVELOPER) assertEquals(Level.DENY, Cap.INTEGRATION_KEYS.grant(a).level(), a.name());
        }
        assertTrue(Cap.INTEGRATION_KEYS.grant(Actor.DEVELOPER).stepUp());
        assertTrue(Capabilities.allows(Actor.WORKER, Cap.CREW));
        assertTrue(!Capabilities.allows(Actor.WORKER, Cap.LEADER_SETTLE));
    }
}
