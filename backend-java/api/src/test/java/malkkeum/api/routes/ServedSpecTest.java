package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Route table companion: GET /v1/openapi.json serves the Rust spec byte for byte apart from the title. */
class ServedSpecTest {
    /**
     * The served spec is the Rust file with only {@code info.title} replaced, serialised as serde_json does (keys in
     * byte order, compact). The oracle here is Jackson plus a serde-rules writer, independent of SerdeJson.
     */
    @Test
    void servedSpecIsTheFileWithTheTitleReplaced() throws Exception {
        JsonNode file = JsonMapper.builder().build().readTree(OpenApi.SPEC);
        var obj = (tools.jackson.databind.node.ObjectNode) file;
        ((tools.jackson.databind.node.ObjectNode) obj.get("info")).put("title", "반짝 \"청소\" API");
        StringBuilder want = new StringBuilder();
        serde(file, want);
        String got = OpenApi.titled("반짝 \"청소\"");
        assertArrayEquals(want.toString().getBytes(StandardCharsets.UTF_8), got.getBytes(StandardCharsets.UTF_8));
        assertTrue(got.contains("\"title\":\"반짝 \\\"청소\\\" API\""));
    }

    private static void serde(JsonNode n, StringBuilder out) {
        if (n.isObject()) {
            List<String> keys = new ArrayList<>(n.propertyNames());
            keys.sort((a, b) -> Arrays.compareUnsigned(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8)));
            out.append('{');
            for (int i = 0; i < keys.size(); i++) {
                if (i > 0) out.append(',');
                str(keys.get(i), out);
                out.append(':');
                serde(n.get(keys.get(i)), out);
            }
            out.append('}');
        } else if (n.isArray()) {
            out.append('[');
            for (int i = 0; i < n.size(); i++) {
                if (i > 0) out.append(',');
                serde(n.get(i), out);
            }
            out.append(']');
        } else if (n.isString()) {
            str(n.asString(), out);
        } else if (n.isIntegralNumber() || n.isBoolean() || n.isNull()) {
            out.append(n.toString());
        } else {
            throw new IllegalStateException("the spec has a non-integer number; extend the oracle: " + n);
        }
    }

    private static void str(String s, StringBuilder out) {
        out.append('"');
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                default -> {
                    if (c < 0x20) out.append(String.format("\\u%04x", (int) c));
                    else out.append(c);
                }
            }
        }
        out.append('"');
    }
}
