package malkkeum.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.BeanProperty;
import tools.jackson.databind.DatabindException;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.cfg.CoercionAction;
import tools.jackson.databind.cfg.CoercionInputShape;
import tools.jackson.databind.cfg.EnumFeature;
import tools.jackson.databind.ext.javatime.deser.InstantDeserializer;
import tools.jackson.databind.ext.javatime.deser.LocalDateDeserializer;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.module.SimpleModule;
import tools.jackson.databind.type.LogicalType;

/**
 * The serde profile (plan 6.2): the one mapper that binds request bodies and stored JSON to domain types. Unknown fields
 * are ignored; there is no scalar coercion (no "100" to a number, 2.5 to an integer, a number to an enum or a string,
 * a boolean to a string, "" to a scalar), and dates and instants are RFC 3339 strings only, as chrono's serde reads them.
 * Missing or null required fields fail through {@link Req}; FAIL_ON_NULL_FOR_PRIMITIVES stays off because Jackson applies
 * it to absent values too, which would break serde-default primitives.
 */
public final class Serde {
    public static final JsonMapper MAPPER = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .disable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .enable(EnumFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
            .withCoercionConfig(LogicalType.Textual, c -> c
                    .setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
                    .setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
                    .setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail))
            .withCoercionConfigDefaults(c -> c.setCoercion(CoercionInputShape.EmptyString, CoercionAction.Fail))
            .addModule(new SimpleModule("serde-time")
                    .addDeserializer(Instant.class, new TextOnly<>(Instant.class, InstantDeserializer.INSTANT))
                    .addDeserializer(LocalDate.class, new TextOnly<>(LocalDate.class, LocalDateDeserializer.INSTANCE)))
            .build();

    private Serde() {}

    public static <T> T read(String json, Class<T> type) { return MAPPER.readValue(json, type); }

    public static <T> T read(JsonNode json, Class<T> type) { return MAPPER.treeToValue(json, type); }

    /** The JSON a value writes, re-read as a tree so numbers compare by value with {@link #parse}. */
    public static JsonNode tree(Object value) { return MAPPER.readTree(MAPPER.writeValueAsString(value)); }

    public static JsonNode parse(String json) { return MAPPER.readTree(json); }

    /** Refuses every token but a string (Jackson's java.time readers also take epoch numbers and [y,m,d] arrays). */
    private static final class TextOnly<T> extends ValueDeserializer<T> {
        private final Class<T> type;
        private final ValueDeserializer<T> inner;

        TextOnly(Class<T> type, ValueDeserializer<T> inner) {
            this.type = type;
            this.inner = inner;
        }

        @Override
        public T deserialize(JsonParser p, DeserializationContext ctxt) {
            if (!p.hasToken(JsonToken.VALUE_STRING)) return type.cast(ctxt.handleUnexpectedToken(type, p));
            return inner.deserialize(p, ctxt);
        }
    }

    /**
     * A {@code #[serde(default)] Vec}: absent is the empty list, an explicit null is refused as serde refuses it.
     * {@code @JsonSetter(nulls = FAIL)} cannot say this: Jackson applies it to absent values too.
     */
    public static final class DefaultList extends ValueDeserializer<List<?>> {
        private final JavaType type;

        public DefaultList() { this(null); }

        private DefaultList(JavaType type) { this.type = type; }

        @Override
        public ValueDeserializer<?> createContextual(DeserializationContext ctxt, BeanProperty property) { return new DefaultList(property.getType()); }

        @Override
        public List<?> deserialize(JsonParser p, DeserializationContext ctxt) { return ctxt.readValue(p, type); }

        @Override
        public Object getNullValue(DeserializationContext ctxt) { throw DatabindException.from(ctxt, "invalid type: null, expected a sequence"); }

        @Override
        public Object getAbsentValue(DeserializationContext ctxt) { return List.of(); }
    }
}
