package malkkeum.api.core;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import malkkeum.domain.Serde;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategy;
import tools.jackson.databind.annotation.JsonNaming;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * axum's {@code Json<T>} extractor: a JSON content type (else 415), the body up to the router's limit (else 413),
 * then serde_json: a syntax error is 400, a shape error 422, and text after the value is 400 once the value has been
 * built. Each is a framework failure, so the body is the bare envelope from {@link ErrorEnvelope} (no request id), as
 * in Rust.
 */
public final class Body {
    /** rust: contract.rs::JSON_BODY_LIMIT (DefaultBodyLimit on /v1). */
    public static final int JSON_BODY_LIMIT = 1024 * 1024;
    /** serde_json's recursion limit: the 128th nested array or object is an error. */
    static final int MAX_DEPTH = 127;
    private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

    private Body() {}

    /**
     * A parsed struct body. serde_json checks for trailing characters only after the struct is built, so a shape error
     * (422) wins over them: the handler binds every field, then calls {@link #end()}.
     */
    public record Parsed(ObjectNode node, boolean trailing) {
        public void end() {
            if (trailing) throw status(HttpStatus.BAD_REQUEST); // serde_json: trailing characters
        }
    }

    /**
     * The body of a handler taking a struct: {@code type}'s fields plus {@code extra} top-level fields (serde's
     * flatten). Anything but an object is 422; a struct's own field given twice is 422, any other repeated key keeps
     * the last, as serde_json's Value does.
     */
    // shortcut: every error is ranked after the whole value parses; serde reports a duplicate or a bad value of an
    // outer (non-flattened) field the moment it reads it, so it wins over a syntax error later in the body. Revisit if a
    // client ever depends on that order.
    public static Parsed struct(HttpServletRequest req, Class<?> type, String... extra) { return struct(req, JSON_BODY_LIMIT, type, extra); }

    /** {@link #struct} under a route group's own DefaultBodyLimit (the auth routes take 16 KiB). */
    public static Parsed struct(HttpServletRequest req, int limit, Class<?> type, String... extra) {
        if (!jsonContentType(req.getHeader("content-type"))) throw status(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
        String text = utf8(read(req, limit));
        // serde_json reads UTF-8 only: no byte order mark, no UTF-16 (Jackson would detect and accept both).
        if (text.startsWith("﻿")) throw status(HttpStatus.BAD_REQUEST);
        Map<String, Type> top = fields(type);
        for (String f : extra) top.put(f, Object.class);
        boolean[] duplicate = {false};
        try (JsonParser p = Serde.MAPPER.createParser(text)) {
            JsonToken first = p.nextToken();
            if (first == null) throw status(HttpStatus.BAD_REQUEST); // EOF while parsing a value
            if (first == JsonToken.START_ARRAY) throw status(HttpStatus.UNPROCESSABLE_CONTENT); // serde: invalid type
            JsonNode n = value(p, 1, type, top, duplicate);
            if (!(n instanceof ObjectNode o)) throw status(HttpStatus.UNPROCESSABLE_CONTENT);
            if (duplicate[0]) throw status(HttpStatus.UNPROCESSABLE_CONTENT);
            return new Parsed(o, trailing(p));
        } catch (JacksonException e) {
            throw status(HttpStatus.BAD_REQUEST);
        }
    }

    private static boolean trailing(JsonParser p) {
        try {
            return p.nextToken() != null;
        } catch (JacksonException e) {
            return true;
        }
    }

    /**
     * Builds the tree as serde_json reads it. {@code expected}: the Java type bound here (null when ignored), {@code own}:
     * the JSON names of its struct fields, else empty.
     */
    private static JsonNode value(JsonParser p, int depth, Type expected, Map<String, Type> own, boolean[] duplicate) {
        JsonToken t = p.currentToken();
        if ((t == JsonToken.START_OBJECT || t == JsonToken.START_ARRAY) && depth > MAX_DEPTH) throw status(HttpStatus.BAD_REQUEST);
        switch (t) {
            case START_OBJECT -> {
                ObjectNode o = NODES.objectNode();
                Set<String> seen = new HashSet<>();
                while (p.nextToken() == JsonToken.PROPERTY_NAME) {
                    String key = checked(p.currentName());
                    Type field = own.get(key);
                    if (field != null && !seen.add(key)) duplicate[0] = true;
                    p.nextToken();
                    o.set(key, value(p, depth + 1, field, fields(field), duplicate));
                }
                return o;
            }
            case START_ARRAY -> {
                ArrayNode a = NODES.arrayNode();
                Type item = element(expected);
                Map<String, Type> itemFields = fields(item);
                while (p.nextToken() != JsonToken.END_ARRAY) a.add(value(p, depth + 1, item, itemFields, duplicate));
                return a;
            }
            case VALUE_STRING -> { return NODES.stringNode(checked(p.getString())); }
            case VALUE_NUMBER_INT -> { return integer(p.getString(), p.getBigIntegerValue()); }
            case VALUE_NUMBER_FLOAT -> { return NODES.numberNode(finite(p.getDoubleValue())); }
            case VALUE_TRUE -> { return NODES.booleanNode(true); }
            case VALUE_FALSE -> { return NODES.booleanNode(false); }
            case VALUE_NULL -> { return NODES.nullNode(); }
            default -> throw status(HttpStatus.BAD_REQUEST);
        }
    }

    /** serde_json: `-0` is the float -0.0, above u64 an integer becomes f64 (out of range is a syntax error). */
    static JsonNode integer(String text, BigInteger v) {
        if (v.signum() == 0 && text.startsWith("-")) return NODES.numberNode(-0.0);
        if (v.bitLength() < Long.SIZE) return NODES.numberNode(v.longValue());
        if (v.signum() > 0 && v.bitLength() == Long.SIZE) return NODES.numberNode(v);
        return NODES.numberNode(finite(v.doubleValue()));
    }

    private static double finite(double d) {
        if (Double.isInfinite(d)) throw status(HttpStatus.BAD_REQUEST); // serde_json: number out of range
        return d;
    }

    /** serde_json refuses an escape that leaves half a surrogate pair. */
    static String checked(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isHighSurrogate(c) && i + 1 < s.length() && Character.isLowSurrogate(s.charAt(i + 1))) i++;
            else if (Character.isSurrogate(c)) throw status(HttpStatus.BAD_REQUEST);
        }
        return s;
    }

    private static String utf8(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw status(HttpStatus.BAD_REQUEST);
        }
    }

    /** The JSON names of a record's components and their types (serde: the struct's own fields); empty for anything else. */
    static Map<String, Type> fields(Type t) {
        Map<String, Type> out = new HashMap<>();
        if (!(unwrap(t) instanceof Class<?> c) || !c.isRecord()) return out;
        JsonNaming naming = c.getAnnotation(JsonNaming.class);
        for (RecordComponent rc : c.getRecordComponents()) {
            out.put(jsonName(c, rc, naming), rc.getGenericType());
        }
        return out;
    }

    private static String jsonName(Class<?> c, RecordComponent rc, JsonNaming naming) {
        try {
            JsonProperty named = c.getDeclaredField(rc.getName()).getAnnotation(JsonProperty.class);
            if (named != null && !named.value().isEmpty()) return named.value();
            if (naming == null) return rc.getName();
            PropertyNamingStrategy s = naming.value().getDeclaredConstructor().newInstance();
            return s.nameForField(null, null, rc.getName());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("cannot name " + c.getName() + "." + rc.getName(), e);
        }
    }

    /** {@code Optional<T>} is T on the wire. */
    private static Type unwrap(Type t) {
        return t instanceof ParameterizedType pt && pt.getRawType() == Optional.class ? pt.getActualTypeArguments()[0] : t;
    }

    /** The element type of a list or array field, so a repeated field inside each element is caught too; else null. */
    private static Type element(Type t) {
        Type u = unwrap(t);
        if (u instanceof Class<?> c && c.isArray()) return c.getComponentType();
        if (u instanceof ParameterizedType pt && pt.getRawType() instanceof Class<?> raw && Collection.class.isAssignableFrom(raw)) {
            return pt.getActualTypeArguments()[0];
        }
        return null;
    }

    /** {@code #[serde(deny_unknown_fields)]}: a top-level field the struct does not declare is 422 (checked before the trailing-text rule). */
    public static void denyUnknown(Parsed p, Class<?> type) {
        Map<String, Type> own = fields(type);
        for (String k : p.node().propertyNames()) if (!own.containsKey(k)) throw status(HttpStatus.UNPROCESSABLE_CONTENT);
    }

    /** Binds part of a body to a serde-profile type; any shape error is 422. */
    public static <T> T bind(JsonNode node, Class<T> type) {
        try {
            return Serde.read(node, type);
        } catch (JacksonException | IllegalArgumentException e) {
            throw status(HttpStatus.UNPROCESSABLE_CONTENT);
        }
    }

    public static ResponseStatusException invalid() { return status(HttpStatus.UNPROCESSABLE_CONTENT); }

    /** axum json_content_type: `application/json` or any `application/*+json`, parameters allowed. */
    static boolean jsonContentType(String header) {
        if (header == null) return false;
        String mime = header.split(";", 2)[0].strip().toLowerCase(java.util.Locale.ROOT);
        int slash = mime.indexOf('/');
        if (slash < 0 || !mime.substring(0, slash).equals("application")) return false;
        String sub = mime.substring(slash + 1);
        return sub.equals("json") || sub.endsWith("+json");
    }

    /** axum's {@code Bytes} extractor: the raw body up to the limit (else 413), any content type. */
    public static byte[] bytes(HttpServletRequest req, int limit) { return read(req, limit); }

    private static byte[] read(HttpServletRequest req, int limit) {
        if (req.getContentLengthLong() > limit) throw overLimit();
        try (InputStream in = req.getInputStream()) {
            byte[] got = in.readNBytes(limit + 1);
            if (got.length > limit) throw overLimit();
            return got;
        } catch (IOException e) {
            // BodyLimit's stream fails a read past the global cap; anything else is a broken upload.
            throw status(e.getMessage() != null && e.getMessage().contains("limit") ? HttpStatus.CONTENT_TOO_LARGE : HttpStatus.BAD_REQUEST);
        }
    }

    private static ResponseStatusException status(HttpStatus s) { return new ResponseStatusException(s); }

    /** Reason of the extractor's own 413 (DefaultBodyLimit): a rejection, so no allow header, unlike the global layer's. */
    public static final String EXTRACTOR_LIMIT = "extractor limit";

    private static ResponseStatusException overLimit() { return new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE, EXTRACTOR_LIMIT); }
}
