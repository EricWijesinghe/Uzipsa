package malkkeum.domain;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * The serde profile (plan 6.2) the API's mapper applies: unknown fields ignored, no scalar coercion. Missing or null
 * required fields fail through {@link Req}; FAIL_ON_NULL_FOR_PRIMITIVES stays off because Jackson applies it to absent
 * values too, which would break serde-default primitives.
 */
public final class Serde {
    public static final JsonMapper MAPPER = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .disable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .build();

    private Serde() {}

    public static <T> T read(String json, Class<T> type) { return MAPPER.readValue(json, type); }

    public static <T> T read(JsonNode json, Class<T> type) { return MAPPER.treeToValue(json, type); }

    /** The JSON a value writes, re-read as a tree so numbers compare by value with {@link #parse}. */
    public static JsonNode tree(Object value) { return MAPPER.readTree(MAPPER.writeValueAsString(value)); }

    public static JsonNode parse(String json) { return MAPPER.readTree(json); }
}
