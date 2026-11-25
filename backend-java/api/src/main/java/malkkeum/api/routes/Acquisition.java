package malkkeum.api.routes;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import malkkeum.api.core.RustStr;
import tools.jackson.databind.JsonNode;

/** First-touch UTM / referral attribution kept on a new customer. rust: acquisition.rs::clean. */
final class Acquisition {
    static final List<String> KEYS = List.of("utm_source", "utm_medium", "utm_campaign", "utm_content", "utm_term", "ref");
    static final int MAX_CHARS = 80;

    private Acquisition() {}

    /** Known keys only, trimmed, control characters removed, at most 80 characters each. Null when nothing is left. */
    static Map<String, Object> clean(JsonNode input) {
        if (input == null || !input.isObject()) return null;
        Map<String, Object> out = new TreeMap<>();
        for (String k : KEYS) {
            JsonNode v = input.get(k);
            if (v == null || !v.isString()) continue;
            StringBuilder b = new StringBuilder();
            RustStr.trim(v.stringValue()).codePoints().filter(c -> Character.getType(c) != Character.CONTROL).limit(MAX_CHARS).forEach(b::appendCodePoint);
            if (!b.isEmpty()) out.put(k, b.toString());
        }
        return out.isEmpty() ? null : out;
    }
}
