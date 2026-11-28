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
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import malkkeum.domain.Req;
import malkkeum.domain.Serde;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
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
    public record Parsed(ObjectNode node, boolean trailing, String trailingText) {
        public void end() {
            if (trailing) throw trailingText == null ? status(HttpStatus.BAD_REQUEST) : new Rejection(HttpStatus.BAD_REQUEST, trailingText);
        }
    }

    /**
     * An extractor rejection whose axum body text is known: the client still gets the bare envelope ({@link ErrorEnvelope}),
     * but a replayable route stores this text, as Rust's replay layer stores the response before error_envelope runs.
     * Known for a missing JSON content type, an empty body, a body that is no JSON value and text after the value; the
     * texts of serde's data errors (422) and of syntax errors inside a value are not reproduced (README).
     */
    public static final class Rejection extends ResponseStatusException {
        private static final long serialVersionUID = 1L;
        /** The request attribute {@code ApiErrorAdvice} records the text under for {@code Idempotency}. */
        public static final String ATTRIBUTE = Rejection.class.getName();
        private final String text;

        Rejection(HttpStatus status, String text) {
            super(status);
            this.text = text;
        }

        public String text() { return text; }
    }

    /** axum's JsonRejection::MissingJsonContentType body. */
    static final String NOT_JSON_TEXT = "Expected request with `Content-Type: application/json`";

    private static Rejection notJson() { return new Rejection(HttpStatus.UNSUPPORTED_MEDIA_TYPE, NOT_JSON_TEXT); }

    /** axum's JsonSyntaxError body: serde_json's message at its line and column. */
    static String syntaxText(String message, byte[] b, int index) {
        int start = 0;
        int line = 1;
        for (int k = 0; k < index; k++) {
            if (b[k] == '\n') {
                line++;
                start = k + 1;
            }
        }
        return "Failed to parse the request body as JSON: " + message + " at line " + line + " column " + (index - start);
    }

    /** serde_json's peek_position of byte {@code at}: one past it, never past the end. */
    static int peekPosition(byte[] b, int at) { return Math.min(b.length, at + 1); }

    /**
     * The body of a handler taking a struct: {@code type}'s fields plus {@code extra} top-level fields (serde's
     * flatten). A struct's own field given twice is 422; any other repeated key keeps the last, as serde_json's Value
     * does. Without {@code extra} the body is read the way serde-derived code reads it: a field the struct does not have
     * is skipped as IgnoredAny (syntax only), a JSON array fills the fields in declaration order (serde-derived visit_seq:
     * every field must be there, an Option one too, except a {@link Default} one), and an enum field takes a variant name or a one-key object. With {@code extra}
     * serde buffers the whole body first, so every value gets the full checks, an array is 422 and shape errors rank
     * after the syntax.
     */
    // shortcut: a wrong-typed own field is found when binding, after the whole body parsed; serde reports it the moment
    // it reads the field, so it wins over a syntax error later in the body. Revisit if a client ever depends on that order.
    public static Parsed struct(HttpServletRequest req, Class<?> type, String... extra) { return struct(req, JSON_BODY_LIMIT, type, extra); }

    /** {@link #struct} under a route group's own DefaultBodyLimit (the auth routes take 16 KiB). */
    public static Parsed struct(HttpServletRequest req, int limit, Class<?> type, String... extra) {
        if (!jsonContentType(req.getHeader("content-type"))) throw notJson();
        Reader r = new Reader(read(req, limit), extra.length > 0 || !type.isRecord());
        Map<String, Type> top = fields(type);
        for (String f : extra) top.put(f, Object.class);
        JsonNode n;
        try {
            n = r.top(type, top);
        } catch (Reader.TooMany stop) {
            // serde: the struct's sequence has more elements; what was read binds, then end_seq is a syntax error.
            // A trailing comma before `]` is refused while reading; anything else after the comma is trailing characters.
            return new Parsed(stop.node, true, syntaxText("trailing characters", r.b, peekPosition(r.b, r.at())));
        }
        if (!(n instanceof ObjectNode o) || r.shape) throw status(HttpStatus.UNPROCESSABLE_CONTENT);
        boolean trailing = r.trailing();
        return new Parsed(o, trailing, trailing ? syntaxText("trailing characters", r.b, peekPosition(r.b, r.at())) : null);
    }

    /**
     * A body that is not a struct (a transparent newtype over a Vec): the whole value parsed with serde_json's syntax
     * rules, trailing text 400. The caller binds it with {@link #bind}.
     */
    // shortcut: parsed before binding, so a syntax error after a wrong-typed element is 400 where serde reports 422 first.
    // A top-level non-array follows serde's deserialize_seq (sequenceStart): every caller binds a sequence.
    public static JsonNode any(HttpServletRequest req) {
        if (!jsonContentType(req.getHeader("content-type"))) throw notJson();
        Reader r = new Reader(read(req, JSON_BODY_LIMIT), true);
        if (r.peek() < 0) throw Reader.syntax();
        sequenceStart(r);
        JsonNode n = r.value(1, null);
        if (r.trailing()) throw Reader.syntax();
        return n;
    }

    /**
     * axum's {@code Option<Json<T>>} body: no content-type header is None (null); a JSON content type is parsed as
     * {@link #struct} would; any other content type is 415.
     */
    public static <T> T optional(HttpServletRequest req, Class<T> type) {
        if (req.getHeader("content-type") == null) return null;
        Parsed p = struct(req, type);
        T v = bind(p.node(), type);
        p.end();
        return v;
    }

    /** serde_json over the raw bytes. {@code buffered}: serde's flatten (or a non-struct target), see {@link #struct}. */
    private static final class Reader {
        /** More elements than the top-level struct has fields. */
        static final class TooMany extends RuntimeException {
            private static final long serialVersionUID = 1L;
            final transient ObjectNode node;

            TooMany(ObjectNode node) {
                super(null, null, false, false);
                this.node = node;
            }
        }

        final byte[] b;
        private final boolean buffered;
        private int i;
        /** A shape error (422) found while buffering, ranked after the syntax. */
        boolean shape;

        Reader(byte[] b, boolean buffered) {
            this.b = b;
            this.buffered = buffered;
        }

        JsonNode top(Class<?> type, Map<String, Type> own) {
            int c = peek();
            if (c < 0) throw new Rejection(HttpStatus.BAD_REQUEST, syntaxText("EOF while parsing a value", b, peekPosition(b, i)));
            if (!startsValue(c)) throw new Rejection(HttpStatus.BAD_REQUEST, syntaxText("expected value", b, peekPosition(b, i)));
            if (buffered && c == '[') throw status(HttpStatus.UNPROCESSABLE_CONTENT); // serde: invalid type, before reading it
            if (c == '{') return object(1, own, !buffered);
            if (c == '[') return sequence(1, type);
            return value(1, null);
        }

        boolean trailing() { return peek() >= 0; }

        /** The index of the next byte that is not whitespace. */
        int at() {
            peek();
            return i;
        }

        /** A byte that can start a JSON value (serde_json parse_value / peek_invalid_type). */
        private static boolean startsValue(int c) {
            return c == '{' || c == '[' || c == '"' || c == 'n' || c == 't' || c == 'f' || c == '-' || (c >= '0' && c <= '9');
        }

        /** A 422 that serde reports where it stands (when buffering: after the whole body parsed). */
        private void shapeError() {
            if (!buffered) throw status(HttpStatus.UNPROCESSABLE_CONTENT);
            shape = true;
        }

        private static ResponseStatusException syntax() { return status(HttpStatus.BAD_REQUEST); }

        private int peek() {
            while (i < b.length && (b[i] == ' ' || b[i] == '\t' || b[i] == '\n' || b[i] == '\r')) i++;
            return i < b.length ? b[i] & 0xff : -1;
        }

        private void expect(char c) {
            if (peek() != c) throw syntax();
            i++;
        }

        /** A value read in full. {@code expected}: the Java type it binds to, null when untyped. */
        JsonNode value(int depth, Type expected) {
            int c = peek();
            Class<?> raw = raw(expected);
            boolean optional = expected != unwrap(expected);
            boolean typed = !buffered && raw != null;
            if (typed && raw.isEnum() && !(optional && c == 'n')) return variant(depth, raw);
            if (typed && scalar(raw) && (c == '{' || c == '[')) shapeError(); // serde: invalid type, before reading it
            switch (c) {
                case '{' -> { return object(depth, fields(expected), typed && raw.isRecord()); }
                case '[' -> { return typed && raw.isRecord() ? sequence(depth, raw) : array(depth, element(expected)); }
                case '"' -> { return NODES.stringNode(string()); }
                case 'n' -> { literal("null"); return NODES.nullNode(); }
                case 't' -> { literal("true"); return NODES.booleanNode(true); }
                case 'f' -> { literal("false"); return NODES.booleanNode(false); }
                default -> {
                    if (c != '-' && (c < '0' || c > '9')) throw syntax(); // expected some value
                    return number();
                }
            }
        }

        private ArrayNode array(int depth, Type item) {
            if (depth > MAX_DEPTH) throw syntax();
            i++;
            ArrayNode a = NODES.arrayNode();
            if (peek() == ']') {
                i++;
                return a;
            }
            while (true) {
                a.add(value(depth + 1, item));
                int d = peek();
                i++;
                if (d == ']') return a;
                if (d != ',') throw syntax();
            }
        }

        /**
         * An object; {@code own}: the JSON names of the struct's fields. {@code struct}: serde-derived, so a key it does
         * not have is skipped as IgnoredAny (syntax only: no surrogate, UTF-8, number-range or depth check inside).
         */
        private ObjectNode object(int depth, Map<String, Type> own, boolean struct) {
            if (depth > MAX_DEPTH) throw syntax();
            i++;
            ObjectNode o = NODES.objectNode();
            Set<String> seen = new HashSet<>();
            if (peek() == '}') {
                i++;
                return o;
            }
            while (true) {
                if (peek() != '"') throw syntax(); // key must be a string
                String key = string();
                expect(':');
                Type field = own.get(key);
                if (field != null && !seen.add(key)) shapeError(); // serde: duplicate field
                if (struct && field == null) {
                    skip();
                    o.set(key, NODES.nullNode());
                } else {
                    o.set(key, value(depth + 1, field));
                }
                int d = peek();
                i++;
                if (d == '}') return o;
                if (d != ',') throw syntax();
            }
        }

        /** serde-derived visit_seq: the record's fields in order; a missing one is 422 (invalid length) unless defaulted. */
        private ObjectNode sequence(int depth, Class<?> record) {
            if (depth > MAX_DEPTH) throw syntax();
            i++;
            ObjectNode o = NODES.objectNode();
            JsonNaming naming = record.getAnnotation(JsonNaming.class);
            RecordComponent[] comps = record.getRecordComponents();
            int k = 0;
            for (; k < comps.length; k++) {
                int c = peek();
                if (c == ']') break;
                if (k > 0) {
                    if (c != ',') throw syntax();
                    i++;
                    if (peek() == ']') throw syntax(); // trailing comma
                }
                o.set(jsonName(record, comps[k], naming), value(depth + 1, comps[k].getGenericType()));
            }
            for (int m = k; m < comps.length; m++) if (!defaulted(record, comps[m])) shapeError();
            int c = peek();
            if (c == ']') {
                i++;
                return o;
            }
            if (c == ',') {
                i++;
                if (peek() == ']') throw syntax(); // trailing comma
                if (depth == 1) throw new TooMany(o);
            }
            throw syntax(); // trailing characters, or expected `,` or `]`
        }

        /** serde_json deserialize_enum: a variant name, or a one-key object whose value is the unit null. */
        private JsonNode variant(int depth, Class<?> e) {
            int c = peek();
            if (c == '"') return known(e, string());
            if (c != '{') throw syntax(); // expected some value: null, a number, a bool or an array
            if (depth > MAX_DEPTH) throw syntax();
            i++;
            if (peek() != '"') invalidType(); // expected a variant identifier
            JsonNode name = known(e, string());
            expect(':');
            if (peek() == 'n') literal("null");
            else invalidType(); // expected unit
            expect('}');
            return name;
        }

        /** serde_json peek_invalid_type: a container is 422 unread, a scalar is read (its syntax first) then 422, else 400. */
        private void invalidType() {
            int c = peek();
            if (c == '{' || c == '[') shapeError();
            if (c == '"' || c == 'n' || c == 't' || c == 'f' || c == '-' || (c >= '0' && c <= '9')) {
                value(0, null);
                shapeError();
            }
            throw syntax();
        }

        private JsonNode known(Class<?> e, String name) {
            if (!variants(e).contains(name)) shapeError(); // unknown variant
            return NODES.stringNode(name);
        }

        private void literal(String word) {
            for (int k = 0; k < word.length(); k++, i++) if (i >= b.length || b[i] != word.charAt(k)) throw syntax();
        }

        /** A string in full: valid UTF-8, known escapes, no lone surrogate. */
        private String string() {
            i++;
            StringBuilder out = new StringBuilder();
            int from = i;
            while (true) {
                if (i >= b.length) throw syntax();
                int c = b[i] & 0xff;
                if (c == '"' || c == '\\') {
                    out.append(utf8(Arrays.copyOfRange(b, from, i)));
                    i++;
                    if (c == '"') return checked(out.toString());
                    out.append(escape());
                    from = i;
                } else if (c < 0x20) {
                    throw syntax(); // control character while parsing a string
                } else {
                    i++;
                }
            }
        }

        private char escape() {
            if (i >= b.length) throw syntax();
            return switch (b[i++]) {
                case '"' -> '"';
                case '\\' -> '\\';
                case '/' -> '/';
                case 'b' -> '\b';
                case 'f' -> '\f';
                case 'n' -> '\n';
                case 'r' -> '\r';
                case 't' -> '\t';
                case 'u' -> (char) hex4();
                default -> throw syntax(); // invalid escape
            };
        }

        private int hex4() {
            if (i + 4 > b.length) throw syntax();
            int v = 0;
            for (int k = 0; k < 4; k++) {
                int d = Character.digit(b[i++], 16);
                if (d < 0) throw syntax();
                v = v * 16 + d;
            }
            return v;
        }

        /** serde_json's number grammar (no leading zero, digits after `.` and after the exponent). */
        private void scanNumber() {
            if (b[i] == '-') i++;
            if (i >= b.length || !digit(b[i])) throw syntax();
            if (b[i++] == '0') {
                if (i < b.length && digit(b[i])) throw syntax();
            } else {
                while (i < b.length && digit(b[i])) i++;
            }
            if (i < b.length && b[i] == '.') {
                i++;
                if (i >= b.length || !digit(b[i])) throw syntax();
                while (i < b.length && digit(b[i])) i++;
            }
            if (i < b.length && (b[i] == 'e' || b[i] == 'E')) {
                i++;
                if (i < b.length && (b[i] == '+' || b[i] == '-')) i++;
                if (i >= b.length || !digit(b[i])) throw syntax();
                while (i < b.length && digit(b[i])) i++;
            }
        }

        private JsonNode number() {
            int from = i;
            scanNumber();
            String text = new String(b, from, i - from, StandardCharsets.US_ASCII);
            if (text.indexOf('.') < 0 && text.indexOf('e') < 0 && text.indexOf('E') < 0) return integer(text, new BigInteger(text));
            return NODES.numberNode(finite(Double.parseDouble(text)));
        }

        private static boolean digit(byte c) { return c >= '0' && c <= '9'; }

        /** serde_json's ignore_value: syntax only and iterative, so no depth limit; strings and numbers unchecked past syntax. */
        private void skip() {
            StringBuilder open = new StringBuilder();
            while (true) {
                int c = peek();
                if (c == '{' || c == '[') {
                    i++;
                    char close = c == '{' ? '}' : ']';
                    if (peek() != close) {
                        open.append(close);
                        if (c == '{') skipKey();
                        continue;
                    }
                    i++;
                } else if (c == '"') {
                    skipString();
                } else if (c == 'n') {
                    literal("null");
                } else if (c == 't') {
                    literal("true");
                } else if (c == 'f') {
                    literal("false");
                } else if (c == '-' || (c >= '0' && c <= '9')) {
                    scanNumber();
                } else {
                    throw syntax();
                }
                if (closeAfterValue(open)) return;
            }
        }

        /** After a value inside skipped containers: closes what ends here; true when the outermost one closed. */
        private boolean closeAfterValue(StringBuilder open) {
            while (!open.isEmpty()) {
                char close = open.charAt(open.length() - 1);
                int d = peek();
                if (d == close) {
                    i++;
                    open.setLength(open.length() - 1);
                } else if (d == ',') {
                    i++;
                    if (close == '}') skipKey();
                    return false;
                } else {
                    throw syntax();
                }
            }
            return true;
        }

        private void skipKey() {
            if (peek() != '"') throw syntax();
            skipString();
            expect(':');
        }

        private void skipString() {
            i++;
            while (true) {
                if (i >= b.length) throw syntax();
                int c = b[i++] & 0xff;
                if (c == '"') return;
                if (c == '\\') {
                    if (i >= b.length) throw syntax();
                    byte e = b[i++];
                    if (e == 'u') hex4();
                    else if ("\"\\/bfnrt".indexOf(e) < 0) throw syntax();
                } else if (c < 0x20) {
                    throw syntax();
                }
            }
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

    /** A field serde has no default for: {@link Req}, or a JsonProperty marked required. */
    /** A {@code #[serde(default)]} field: the only kind a JSON array may leave out (serde-derived visit_seq). */
    @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
    @java.lang.annotation.Target({java.lang.annotation.ElementType.FIELD, java.lang.annotation.ElementType.PARAMETER})
    public @interface Default {}

    private static boolean defaulted(Class<?> c, RecordComponent rc) {
        try {
            return c.getDeclaredField(rc.getName()).isAnnotationPresent(Default.class);
        } catch (NoSuchFieldException e) {
            throw new IllegalStateException("no field " + c.getName() + "." + rc.getName(), e);
        }
    }

    private static boolean required(Class<?> c, RecordComponent rc) {
        try {
            var f = c.getDeclaredField(rc.getName());
            JsonProperty p = f.getAnnotation(JsonProperty.class);
            return f.isAnnotationPresent(Req.class) || (p != null && p.required());
        } catch (NoSuchFieldException e) {
            throw new IllegalStateException("no field " + c.getName() + "." + rc.getName(), e);
        }
    }

    /** The variant names an enum reads: each constant's JsonProperty, else its name. */
    private static Set<String> variants(Class<?> e) {
        Set<String> out = new HashSet<>();
        for (Object k : e.getEnumConstants()) {
            String name = ((Enum<?>) k).name();
            try {
                JsonProperty p = e.getField(name).getAnnotation(JsonProperty.class);
                out.add(p != null && !p.value().isEmpty() ? p.value() : name);
            } catch (NoSuchFieldException ex) {
                throw new IllegalStateException("no constant " + e.getName() + "." + name, ex);
            }
        }
        return out;
    }

    /** {@code Optional<T>} is T on the wire. */
    private static Type unwrap(Type t) {
        return t instanceof ParameterizedType pt && pt.getRawType() == Optional.class ? pt.getActualTypeArguments()[0] : t;
    }

    /** The class a (possibly Optional or generic) type binds to; null when untyped. */
    private static Class<?> raw(Type t) {
        Type u = unwrap(t);
        if (u instanceof Class<?> c) return c;
        return u instanceof ParameterizedType pt && pt.getRawType() instanceof Class<?> c ? c : null;
    }

    /** A type serde reads from a JSON scalar only, so an object or array there is refused before it is read. */
    private static boolean scalar(Class<?> c) {
        return c != null && (c.isPrimitive() || c == String.class || c == Boolean.class || c == Character.class || c == UUID.class
                || Number.class.isAssignableFrom(c));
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

    /**
     * axum's {@code Json<serde_json::Value>}: any JSON value as plain Java (Map, List, String, Long, Double, Boolean, null).
     * Nothing about the shape can fail, so every error is 400 (syntax, depth, trailing text).
     */
    /** {@link #value} for a {@code Json<Vec<…>>} body: serde's deserialize_seq rules for a top-level non-array first. */
    public static Object sequence(HttpServletRequest req) {
        if (!jsonContentType(req.getHeader("content-type"))) throw status(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
        Reader r = new Reader(read(req, JSON_BODY_LIMIT), true);
        if (r.peek() < 0) throw Reader.syntax(); // EOF while parsing a value
        sequenceStart(r);
        JsonNode n = r.value(1, null);
        if (r.trailing()) throw status(HttpStatus.BAD_REQUEST);
        return SerdeJson.parse(n.toString());
    }

    /**
     * serde_json's deserialize_seq on a value that is not an array: an object is "invalid type" at once (422, the rest
     * unread); a string, number or literal is read first (a malformed one is the 400 syntax error), then 422; anything
     * else is "expected value" (400). An array returns for the normal read.
     */
    private static void sequenceStart(Reader r) {
        int c = r.peek();
        if (c == '[') return;
        if (c == '{') throw status(HttpStatus.UNPROCESSABLE_CONTENT);
        r.value(1, null);
        throw status(HttpStatus.UNPROCESSABLE_CONTENT);
    }

    public static Object value(HttpServletRequest req) {
        if (!jsonContentType(req.getHeader("content-type"))) throw notJson();
        Reader r = new Reader(read(req, JSON_BODY_LIMIT), true);
        if (r.peek() < 0) throw Reader.syntax(); // EOF while parsing a value
        JsonNode n = r.value(1, null);
        if (r.trailing()) throw status(HttpStatus.BAD_REQUEST);
        return SerdeJson.parse(n.toString());
    }

    /** {@code #[serde(deny_unknown_fields)]}: a top-level field the struct does not declare is 422 (checked before the trailing-text rule). */
    public static void denyUnknown(Parsed p, Class<?> type) {
        Map<String, Type> own = fields(type);
        for (String k : p.node().propertyNames()) if (!own.containsKey(k)) throw status(HttpStatus.UNPROCESSABLE_CONTENT);
    }

    /** Binds part of a body to a serde-profile type; any shape error is 422. */
    public static <T> T bind(JsonNode node, Class<T> type) {
        // A Rust bool or integer field (serde default or not) refuses an explicit null; Jackson would read it as false or 0.
        if (node != null && node.isObject()) {
            fields(type).forEach((name, t) -> {
                if (t instanceof Class<?> c && c.isPrimitive() && node.get(name) != null && node.get(name).isNull()) throw invalid();
            });
        }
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
