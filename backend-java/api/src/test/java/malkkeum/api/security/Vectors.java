package malkkeum.api.security;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Golden vectors written by the Rust api crate (generator: backend-java/parity/vectors-rs). */
final class Vectors {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private Vectors() {}

    static JsonNode load(String name) {
        try (InputStream in = Vectors.class.getResourceAsStream("/vectors/" + name + ".json")) {
            if (in == null) throw new IllegalStateException("vectors/" + name + ".json missing");
            return JSON.readTree(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static List<JsonNode> list(JsonNode n) {
        List<JsonNode> out = new ArrayList<>();
        n.forEach(out::add);
        if (out.isEmpty()) throw new IllegalStateException("empty vector list");
        return out;
    }

    static byte[] hex(JsonNode n) { return Codec.unhex(n.stringValue()).orElseThrow(); }

    static String str(JsonNode n, String field) { return n.get(field).stringValue(); }

    /** A JSON string or null as an Optional. */
    static Optional<String> opt(JsonNode n) { return n == null || n.isNull() ? Optional.empty() : Optional.of(n.stringValue()); }

    static List<byte[]> keys(JsonNode n) {
        List<byte[]> out = new ArrayList<>();
        n.forEach(k -> out.add(hex(k)));
        return out;
    }
}
