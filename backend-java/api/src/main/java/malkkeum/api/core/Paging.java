package malkkeum.api.core;

import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

/** Keyset paging. rust: contract.rs (PageQuery, page_limit, encode/decode_cursor, ts_id_cursor, paged). */
public final class Paging {
    public static final long DEFAULT_PAGE = 50;
    public static final long MAX_PAGE = 100;
    public static final String NEXT_CURSOR = "x-next-cursor";

    private Paging() {}

    /** Instant and id of a `(timestamp, id)` cursor; both null on the first page. */
    public record TsId(Instant ts, UUID id) {}

    /** `limit` query value: default 50, must be 1..=100. */
    public static long pageLimit(Query q) {
        long n = q.optI64("limit").orElse(DEFAULT_PAGE);
        if (n < 1 || n > MAX_PAGE) throw ApiError.badRequest("invalid_limit");
        return n;
    }

    /** URL-safe base64 (no padding) of the parts joined by `|`. */
    public static String encodeCursor(String... parts) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(String.join("|", parts).getBytes(StandardCharsets.UTF_8));
    }

    /** Exactly n parts, or 400 invalid_cursor; null when no cursor was given. */
    public static String[] decodeCursor(String cursor, int n) {
        if (cursor == null) return null;
        byte[] bytes;
        String text;
        try {
            if (cursor.indexOf('=') >= 0 || cursor.length() % 4 == 1) throw new IllegalArgumentException("padding");
            bytes = Base64.getUrlDecoder().decode(cursor);
            text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        } catch (IllegalArgumentException | CharacterCodingException e) {
            throw ApiError.badRequest("invalid_cursor");
        }
        String[] parts = text.split("\\|", -1);
        if (parts.length != n) throw ApiError.badRequest("invalid_cursor");
        return parts;
    }

    public static TsId tsIdCursor(String cursor) {
        String[] p = decodeCursor(cursor, 2);
        if (p == null) return new TsId(null, null);
        Instant ts = RustTime.parseUtc(p[0]).orElseThrow(() -> ApiError.badRequest("invalid_cursor"));
        UUID id = RustTime.parseUuid(p[1]).orElseThrow(() -> ApiError.badRequest("invalid_cursor"));
        return new TsId(ts, id);
    }

    /** JSON array body plus X-Next-Cursor when the page came back full. */
    public static <T> ResponseEntity<byte[]> paged(List<T> rows, long limit, Function<T, Object> toJson, Function<T, String> cursorOf) {
        ResponseEntity.BodyBuilder b = ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON);
        if (!rows.isEmpty() && rows.size() == limit) b.header(NEXT_CURSOR, cursorOf.apply(rows.get(rows.size() - 1)));
        return b.body(SerdeJson.bytes(rows.stream().map(toJson).toList()));
    }
}
