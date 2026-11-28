package malkkeum.api.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** RFC 3339 parsing against chrono's verdicts in vectors/time.json (made by parity/vectors-rs). */
class RustTimeTest {
    @Test
    void rfc3339MatchesChrono() throws Exception {
        JsonNode cases;
        try (InputStream in = getClass().getResourceAsStream("/vectors/time.json")) {
            cases = JsonMapper.builder().build().readTree(in).get("rfc3339");
        }
        assertTrue(cases.size() > 30);
        for (JsonNode c : cases) {
            String input = c.get("input").stringValue();
            JsonNode r = c.get("result");
            Optional<Instant> expected = r.isNull() ? Optional.empty() : Optional.of(Instant.ofEpochSecond(r.get("secs").longValue(), r.get("nanos").longValue()));
            assertEquals(expected, RustTime.parseRfc3339(input), input);
        }
    }
}
