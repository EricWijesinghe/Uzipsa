package malkkeum.api.routes;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.RustStr;
import malkkeum.api.security.Codec;
import malkkeum.api.uploads.Uploads;
import malkkeum.domain.Req;
import malkkeum.domain.Text;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * The customer intake link (기재사항, M2.2) without the database: the token, the edit gate and the checks on what the
 * page sends. The link carries a random token; only its SHA-256 is stored (bookings.intake_token_hash), so a database
 * copy opens no booking.
 */
final class Intake {
    static final int TOKEN_BYTES = 32;
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");
    private static final Pattern ZIP = Pattern.compile("[0-9]{5}");
    private static final Pattern DISTRICT = Pattern.compile("[0-9]{5}");
    private static final Pattern LEGAL_DONG = Pattern.compile("[0-9]{10}");
    static final List<String> HOUSE_STATES = List.of("new", "old", "occupied");
    static final List<String> TIME_SLOTS = List.of("morning", "afternoon", "between", "any");
    /** The PIPA notice the page shows (website/intake.html); bump both together, the page sends back what it showed. */
    static final String PIPA_VERSION = "2026-12-01";
    static final int MAX_ROAD = 200;
    static final int MAX_DETAIL = 100;
    static final int MAX_NAME = 50;
    static final int MAX_CODE = 50;
    static final int MAX_NOTE = 300;
    static final BigDecimal MAX_AREA = new BigDecimal("1000");
    /** How far ahead a preferred visit date may be. */
    static final int MAX_DAYS_AHEAD = 365;

    private Intake() {}

    static String newToken() { return Codec.b64url(Codec.random(TOKEN_BYTES)); }

    static String hash(String token) { return Codec.sha256Hex(Codec.utf8(token)); }

    /** A token as the link carries it (32 random bytes, url-safe base64); anything else never reaches the database. */
    static boolean wellFormed(String token) { return token != null && TOKEN.matcher(token).matches(); }

    /**
     * Why the page may not change the booking, or null when it may. Expired (or revoked) links are refused first;
     * then the booking must still be before team assignment (status 0 consultation or 1 confirmed/deposit in) and its
     * visit day not past. Status 2 and later is the confirmed visit the team works from, so the customer's copy is final.
     */
    static String closedReason(int status, LocalDate visit, Instant expires, Instant now, LocalDate today) {
        if (expires == null || !now.isBefore(expires)) return "intake_expired";
        if (status != 0 && status != 1) return "intake_closed";
        if (visit != null && visit.isBefore(today)) return "intake_closed";
        return null;
    }

    /**
     * The office stage after a submit: only a booking with its deposit in (or no stage yet) moves to intake_done. Earlier
     * steps keep "waiting for deposit" visible to the office; intake_submitted_at already records that the form came in.
     */
    static String nextStage(String stage) {
        return stage == null || "deposit_confirmed".equals(stage) ? "intake_done" : stage;
    }

    /** True when the customer typed a new road address instead of picking a juso result (no codes came with it). */
    static boolean typedNewRoad(String storedRoad, Checked c) {
        return c.zip() == null && c.legalDong() == null && !c.road().equals(storedRoad);
    }

    /** The address stays unverified until a juso pick (codes) comes in; a typed new road makes it unverified. */
    static boolean addressUnverified(String storedRoad, Checked c, boolean wasUnverified) {
        boolean picked = c.zip() != null || c.legalDong() != null;
        return !picked && (wasUnverified || typedNewRoad(storedRoad, c));
    }

    /**
     * What the page sends. Null keeps the stored value; an empty text clears it (the door code included). The app's form
     * (M6.2) sends the same body without the token; the link page's route answers 404 to a missing one.
     */
    @JsonNaming(SnakeCaseStrategy.class)
    record Submit(String token, @Req String roadAddress, String detail, String zipCode, String districtCode, String legalDongCode,
            Double areaPyeong, String houseState, String timeSlot, LocalDate preferredDate, String depositorName, String parking,
            String request, String entryCode, @Req String pipaVersion, Boolean pipaAgreed, Long contractId, Boolean contractAgreed) {}

    /** A submission after the checks: texts trimmed, blanks as "" (clear), absent as null (keep). */
    record Checked(String road, String detail, String zip, String district, String legalDong, BigDecimal area, String houseState,
            String timeSlot, LocalDate preferredDate, String depositor, String parking, String request, String entryCode) {}

    /** Checks every field; the first problem is a 400 with its own code. Consent is checked against the booking later. */
    static Checked check(Submit s, LocalDate today) {
        if (!PIPA_VERSION.equals(s.pipaVersion()) || !Boolean.TRUE.equals(s.pipaAgreed())) throw ApiError.badRequest("pipa_consent_required");
        String road = text(s.roadAddress(), MAX_ROAD, "invalid_address");
        if (road == null || road.isEmpty()) throw ApiError.badRequest("invalid_address");
        String zip = code(s.zipCode(), ZIP, "invalid_address");
        String district = code(s.districtCode(), DISTRICT, "invalid_address");
        String legal = code(s.legalDongCode(), LEGAL_DONG, "invalid_address");
        BigDecimal area = null;
        if (s.areaPyeong() != null) {
            if (s.areaPyeong().isNaN() || s.areaPyeong().isInfinite()) throw ApiError.badRequest("invalid_area");
            area = BigDecimal.valueOf(s.areaPyeong()).setScale(1, RoundingMode.HALF_UP);
            if (area.signum() <= 0 || area.compareTo(MAX_AREA) > 0) throw ApiError.badRequest("invalid_area");
        }
        if (s.houseState() != null && !HOUSE_STATES.contains(s.houseState())) throw ApiError.badRequest("invalid_house_state");
        if (s.timeSlot() != null && !TIME_SLOTS.contains(s.timeSlot())) throw ApiError.badRequest("invalid_time_slot");
        LocalDate preferred = s.preferredDate();
        if (preferred != null && (preferred.isBefore(today) || preferred.isAfter(today.plusDays(MAX_DAYS_AHEAD)))) {
            throw ApiError.badRequest("invalid_date");
        }
        return new Checked(road, text(s.detail(), MAX_DETAIL, "invalid_address"), zip, district, legal, area, s.houseState(), s.timeSlot(),
                preferred, text(s.depositorName(), MAX_NAME, "invalid_name"), text(s.parking(), MAX_NOTE, "note_too_long"),
                text(s.request(), MAX_NOTE, "note_too_long"), text(s.entryCode(), MAX_CODE, "invalid_entry_code"));
    }

    /** Trimmed text of at most {@code max} characters with no control characters; null stays null. */
    static String text(String v, int max, String error) {
        if (v == null) return null;
        String t = RustStr.trim(v);
        if (Text.charCount(t) > max || t.codePoints().anyMatch(c -> Character.isISOControl(c) && c != '\n')) throw ApiError.badRequest(error);
        return t;
    }

    /** A digit code of a fixed shape; null and "" are absent. */
    private static String code(String v, Pattern shape, String error) {
        if (v == null || v.isEmpty()) return null;
        if (!shape.matcher(v).matches()) throw ApiError.badRequest(error);
        return v;
    }

    /** visit_notes with parking and request ("other") applied: null keeps, "" removes. The door code never lives here. */
    static Map<String, Object> notes(Map<String, Object> current, String parking, String request) {
        Map<String, Object> out = new TreeMap<>(current == null ? Map.of() : current);
        out.remove("entry");
        put(out, "parking", parking);
        put(out, "other", request);
        return out;
    }

    private static void put(Map<String, Object> m, String key, String v) {
        if (v == null) return;
        if (v.isEmpty()) m.remove(key);
        else m.put(key, v);
    }

    /** A signed same-origin link to the contract image (uploads keep a bare file name), valid one to two hours; null if none. */
    static String contractImage(byte[] dataKey, String file, long nowSecs) {
        if (file == null || !Uploads.safeName(file)) return null;
        long exp = Uploads.expiryBucket(nowSecs);
        return "/v1/files/" + file + "?exp=" + exp + "&sig=" + Uploads.sign(Uploads.urlKey(dataKey), file, exp);
    }
}
