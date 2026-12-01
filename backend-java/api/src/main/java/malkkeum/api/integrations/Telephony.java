package malkkeum.api.integrations;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.security.Codec;

/**
 * Pure vendor logic of the call desk (M4.1), ported from the counselor project: the Delphicom 050 CDR fields (spec 7-J
 * call end, 7-K call start), the Centrex ring callback (spec 13.5/13.6), caller number normalisation, and the CLEANUS
 * order event contract v1 with its HMAC. No database, no HTTP: CallWebhookRoutes and CallSignals hold those.
 */
public final class Telephony {
    static final ZoneId KST = ZoneId.of("Asia/Seoul");
    /** Delphicom's YYYYMMDDHH24MISS; the spec names no zone, counselor read it as Korean time. */
    private static final DateTimeFormatter CDR_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final int CALLER_MAX_DIGITS = 15;
    private static final int VENDOR_ID_MAX = 38;
    private static final Pattern NUMBER_TEXT = Pattern.compile("[0-9\\-\\s]{1,30}");
    /** Centrex ring callback kind 1 = a call (SMS callbacks are registered separately and never become calls). */
    public static final String CENTREX_KIND_CALL = "1";

    private Telephony() {}

    public record CallStart(String callid, OffsetDateTime startedAt, String caller, String virtualNumber) {}

    public record CallEnd(String seq, OffsetDateTime startedAt, String caller, String virtualNumber, OffsetDateTime connectedAt,
            OffsetDateTime endedAt, Integer inDurationSec, Integer outDurationSec, String closedFrom, String cause) {}

    /**
     * A caller number as vendors send it, made comparable: digits only, +82 becomes 0. A withheld number (empty, or text
     * such as "anonymous") or one too long to store is null, so the call still lives as a number-unknown call.
     */
    public static String normalizeCaller(String raw) {
        if (raw == null) return null;
        String trimmed = raw.strip();
        String digits = trimmed.replaceAll("\\D", "");
        if (digits.isEmpty()) return null;
        String number = trimmed.startsWith("+82") ? "0" + digits.substring(2) : digits;
        return number.length() < 3 || number.length() > CALLER_MAX_DIGITS ? null : number;
    }

    /** A 050 or 070 number: digits with optional dashes or spaces; anything else is null. */
    public static String digitsOnly(String raw) {
        if (raw == null || !NUMBER_TEXT.matcher(raw).matches()) return null;
        String d = raw.replaceAll("[\\-\\s]", "");
        return d.isEmpty() ? null : d;
    }

    /** Spec 7-K. Empty when callid or vn is missing. */
    public static Optional<CallStart> callStart(Map<String, String> p) {
        String callid = vendorId(p.get("callid"));
        String vn = digitsOnly(p.get("vn"));
        if (callid == null || vn == null) return Optional.empty();
        return Optional.of(new CallStart(callid, time(p.get("sdt")), normalizeCaller(p.get("fromn")), vn));
    }

    /** Spec 7-J. A connect time (swidt) means answered, none means missed (counselor's reading, not confirmed by Delphicom). */
    public static Optional<CallEnd> callEnd(Map<String, String> p) {
        String seq = vendorId(p.get("seq"));
        String vn = digitsOnly(p.get("vn"));
        if (seq == null || vn == null) return Optional.empty();
        return Optional.of(new CallEnd(seq, time(p.get("sdt")), normalizeCaller(p.get("fromn")), vn, time(p.get("swidt")), time(p.get("edt")),
                seconds(p.get("indur")), seconds(p.get("outdur")), cut(p.get("closed_from"), 4), cut(p.get("cause"), 10)));
    }

    private static String vendorId(String v) {
        if (v == null) return null;
        String t = v.strip();
        return t.isEmpty() || t.length() > VENDOR_ID_MAX ? null : t;
    }

    private static String cut(String v, int max) {
        if (v == null || v.isBlank()) return null;
        String t = v.strip();
        return t.length() > max ? t.substring(0, max) : t;
    }

    static OffsetDateTime time(String v) {
        if (v == null) return null;
        try {
            return LocalDateTime.parse(v.strip(), CDR_TIME).atZone(KST).toOffsetDateTime();
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static Integer seconds(String v) {
        if (v == null) return null;
        try {
            int s = Integer.parseInt(v.strip());
            return s < 0 ? null : s;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ CLEANUS order events (contract v1)

    public static final String CLEANUS_EVENT_ID_HEADER = "x-cleanus-event-id";
    public static final String CLEANUS_TIMESTAMP_HEADER = "x-cleanus-timestamp";
    public static final String CLEANUS_SIGNATURE_HEADER = "x-cleanus-signature";
    private static final String SIGNATURE_SCHEME = "v1=";
    private static final String SIGN_PREFIX = "counselor-sign:v1:";
    /** A captured request replayed later is refused: the sender signs each delivery with a fresh time. */
    public static final long CLEANUS_CLOCK_SKEW_SECS = 300;
    private static final int CLEANUS_CONTRACT = 1;
    private static final int ID_MAX = 36;
    private static final int NAME_MAX = 30;
    private static final Pattern PHONE_HASH = Pattern.compile("[0-9a-f]{64}");

    public record CleanusOrder(String eventId, String type, String uuid, long version, String phoneHash, String status, OffsetDateTime createdAt,
            LocalDate scheduledDate, OffsetDateTime canceledAt, OffsetDateTime deletedAt, Long quoteAmount, String creatorUuid, String creatorName) {}

    /** Whether the timestamp header is epoch seconds within the skew of {@code nowSecs}. */
    public static boolean cleanusFresh(String timestamp, long nowSecs) {
        if (timestamp == null) return false;
        try {
            return Math.abs(nowSecs - Long.parseLong(timestamp.strip())) <= CLEANUS_CLOCK_SKEW_SECS;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /** {@code v1=} + lower-hex HMAC-SHA256(secret, "counselor-sign:v1:" + timestamp + ":" + raw body), compared in constant time. */
    public static boolean cleanusSigned(String secret, String timestamp, byte[] body, String header) {
        if (header == null || !header.startsWith(SIGNATURE_SCHEME) || timestamp == null) return false;
        return Codec.ctEq(Codec.utf8(cleanusSignature(secret, timestamp, body)), Codec.utf8(header.substring(SIGNATURE_SCHEME.length())));
    }

    public static String cleanusSignature(String secret, String timestamp, byte[] body) {
        byte[] head = (SIGN_PREFIX + timestamp + ":").getBytes(StandardCharsets.UTF_8);
        byte[] msg = new byte[head.length + body.length];
        System.arraycopy(head, 0, msg, 0, head.length);
        System.arraycopy(body, 0, msg, head.length, body.length);
        return Codec.hex(Codec.hmacSha256(Codec.utf8(secret), msg));
    }

    /**
     * The event body. Unknown fields are ignored (the sender may add fields without a new version); a missing required
     * field or a wrong shape is empty, never a half-read row. A bad creator or quote is dropped rather than losing the order.
     */
    private static final double MAX_EXACT_DOUBLE = 9_007_199_254_740_992d;

    public static Optional<CleanusOrder> cleanusOrder(byte[] body) {
        try {
            if (!(SerdeJson.parse(new String(body, StandardCharsets.UTF_8)) instanceof Map<?, ?> root)) return Optional.empty();
            if (integer(root.get("version")) != CLEANUS_CONTRACT || !(root.get("order") instanceof Map<?, ?> o)) return Optional.empty();
            Long quote = quote(o.get("quoteAmount"));
            String creatorUuid = null;
            String creatorName = null;
            if (o.get("createdBy") instanceof Map<?, ?> c && c.get("uuid") instanceof String u && !u.isBlank() && u.length() <= ID_MAX) {
                creatorUuid = u;
                creatorName = c.get("name") instanceof String n && !n.isBlank() ? cut(n, NAME_MAX) : null;
            }
            OffsetDateTime created = offsetTime(o.get("createdAt"));
            if (created == null) return Optional.empty();
            return Optional.of(new CleanusOrder(text(root.get("eventId"), ID_MAX), text(root.get("type"), NAME_MAX), text(o.get("uuid"), ID_MAX),
                    integer(o.get("version")), phoneHash(o.get("phoneHash")), text(o.get("status"), NAME_MAX), created, date(o.get("scheduledDate")),
                    offsetTime(o.get("canceledAt")), offsetTime(o.get("deletedAt")), quote, creatorUuid, creatorName));
        } catch (IllegalArgumentException | DateTimeParseException e) {
            return Optional.empty();
        }
    }

    /** Like a bad creator, an unreadable quote is dropped rather than losing the order (CLEANUS does not resend on 400). */
    private static Long quote(Object v) {
        if (v == null) return null;
        try {
            return integer(v);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String text(Object v, int max) {
        if (!(v instanceof String s) || s.isBlank() || s.length() > max) throw new IllegalArgumentException("text field");
        return s;
    }

    /** A JSON integer; a whole float such as 300000.0 too (a sender's serializer may write one), within exact double range. */
    private static long integer(Object v) {
        if (v instanceof Long l) return l;
        if (v instanceof Double d && d == Math.rint(d) && Math.abs(d) <= MAX_EXACT_DOUBLE) return d.longValue();
        throw new IllegalArgumentException("integer field");
    }

    private static String phoneHash(Object v) {
        if (v == null) return null;
        if (!(v instanceof String s) || !PHONE_HASH.matcher(s).matches()) throw new IllegalArgumentException("phone hash");
        return s;
    }

    private static OffsetDateTime offsetTime(Object v) {
        if (v == null) return null;
        if (!(v instanceof String s)) throw new IllegalArgumentException("time field");
        return OffsetDateTime.parse(s);
    }

    private static LocalDate date(Object v) {
        if (v == null) return null;
        if (!(v instanceof String s)) throw new IllegalArgumentException("date field");
        return LocalDate.parse(s);
    }
}
