package malkkeum.api.core;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.InputStream;
import malkkeum.domain.Serde;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.exc.StreamReadException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * axum's {@code Json<T>} extractor: a JSON content type (else 415), the body up to the router's limit (else 413),
 * then serde: a syntax or end-of-input error is 400, a shape error 422. Each is a framework failure, so the body is
 * the bare envelope from {@link ErrorEnvelope} (no request id), as in Rust.
 */
public final class Body {
    /** rust: contract.rs::JSON_BODY_LIMIT (DefaultBodyLimit on /v1). */
    public static final int JSON_BODY_LIMIT = 1024 * 1024;
    // shortcut: a repeated key anywhere is 422; serde refuses only a struct's own fields twice (a repeat inside a free-form
    // Value keeps the last). Exact for every body ported so far (all typed structs); revisit for a body with Value fields.
    private static final JsonMapper TREE = Serde.MAPPER.rebuild().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();

    private Body() {}

    /** The request body as a JSON tree. */
    public static JsonNode json(HttpServletRequest req) {
        if (!jsonContentType(req.getHeader("content-type"))) throw status(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
        byte[] bytes = read(req, JSON_BODY_LIMIT);
        try {
            JsonNode n = bytes.length == 0 ? null : TREE.readTree(bytes);
            if (n == null || n.isMissingNode()) throw status(HttpStatus.BAD_REQUEST); // serde: EOF while parsing
            return n;
        } catch (StreamReadException e) {
            boolean duplicate = e.getOriginalMessage() != null && e.getOriginalMessage().startsWith("Duplicate");
            throw status(duplicate ? HttpStatus.UNPROCESSABLE_CONTENT : HttpStatus.BAD_REQUEST);
        } catch (JacksonException e) {
            throw status(HttpStatus.UNPROCESSABLE_CONTENT);
        }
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

    private static byte[] read(HttpServletRequest req, int limit) {
        if (req.getContentLengthLong() > limit) throw status(HttpStatus.CONTENT_TOO_LARGE);
        try (InputStream in = req.getInputStream()) {
            byte[] got = in.readNBytes(limit + 1);
            if (got.length > limit) throw status(HttpStatus.CONTENT_TOO_LARGE);
            return got;
        } catch (IOException e) {
            // BodyLimit's stream fails a read past the global cap; anything else is a broken upload.
            throw status(e.getMessage() != null && e.getMessage().contains("limit") ? HttpStatus.CONTENT_TOO_LARGE : HttpStatus.BAD_REQUEST);
        }
    }

    private static ResponseStatusException status(HttpStatus s) { return new ResponseStatusException(s); }
}
