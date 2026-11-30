package malkkeum.api.importer;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Codec;

/**
 * Source row to Uzipsa booking (PLAN-final §3.3), as pure functions. A row either maps to a {@link Booking} or is
 * dropped with a reason; a value the mapping does not know is reported as unmapped and blocks approval.
 */
public final class Transform {
    /** Bump on any change to how a row maps: the next re-diff then rewrites every imported row, changed source or not. */
    static final int VERSION = 1;
    private static final int GCM_IV = 12;
    private static final int GCM_TAG_BITS = 128;
    private static final short MORNING = 9;
    private static final short AFTERNOON = 13;

    private Transform() {}

    /** The fields an import writes on a booking. Money is won; times are the source's local (KST) times. */
    public record Booking(String phone, String name, short status, LocalDate visitDate, boolean dateDefaulted, short startHour,
            String road, String detail, Long sizePyeong, Long estimate, Long deposit, Long finalPrice, long paidAmount, boolean balancePaid,
            String memo, LocalDateTime createdAt, LocalDateTime cancelledAt, LocalDateTime completedAt, Long extra, List<String> aliases) {}

    /** A mapped row, or why it was not imported ({@code drop}) or what value is unknown ({@code unmapped}). */
    public record Result(Booking booking, String drop, String unmapped) {
        static Result ok(Booking b) { return new Result(b, null, null); }

        static Result dropped(String why) { return new Result(null, why, null); }

        static Result unknown(String what) { return new Result(null, null, what); }
    }

    /** CLEANUS status (PLAN-final §3.3 table); empty for a value not in the table. */
    static Optional<Short> cleanusStatus(String s) {
        return Optional.ofNullable(switch (s == null ? "" : s) {
            case "RECEIVED", "DEPOSIT_GUIDED" -> (short) 0;
            case "DEPOSIT_CONFIRMED", "INTAKE_DONE" -> (short) 1;
            case "ASSIGNED", "BALANCE_REQUESTED" -> (short) 2;
            case "CLOSED" -> (short) 3;
            case "CANCELED" -> (short) -1;
            default -> null;
        });
    }

    // shortcut: brain has no status column; this reads the main flags only. M7.4 replaces it with the explicit table of
    // every flag combination (PLAN-final §3.3) before the brain commit is used for real.
    static Optional<Short> brainStatus(Map<String, Object> r) {
        String settle = lower(r.get("settlement_status"));
        if (settle != null && !List.of("pending", "paid", "office_paid", "cancelled").contains(settle)) return Optional.empty();
        if (r.get("deleted_at") != null) return Optional.of((short) -1);
        if (bool(r.get("rest_fee_paid")) || "paid".equals(settle) || "office_paid".equals(settle)) return Optional.of((short) 3);
        if (r.get("assigned_team_leader_id") != null) return Optional.of((short) 2);
        if (bool(r.get("reservation_fee_paid"))) return Optional.of((short) 1);
        return Optional.of((short) 0);
    }

    static Optional<Short> startHour(Object slot) {
        String s = lower(slot);
        if (s == null || List.of("any", "regardless").contains(s) || "morning".equals(s)) return Optional.of(MORNING);
        return "afternoon".equals(s) ? Optional.of(AFTERNOON) : Optional.empty();
    }

    public static Result brain(Map<String, Object> r) {
        Optional<String> phone = Auth.normalizePhone(text(r.get("phone_number")));
        if (phone.isEmpty()) return Result.dropped("phone_invalid");
        Optional<Short> status = brainStatus(r);
        if (status.isEmpty()) return Result.unknown("settlement_status:" + lower(r.get("settlement_status")));
        Optional<Short> hour = startHour(r.get("clean_time"));
        if (hour.isEmpty()) return Result.unknown("clean_time:" + lower(r.get("clean_time")));
        long estimate = num(r.get("estimate_amount"));
        long fee = num(r.get("reservation_fee"));
        long extra = num(r.get("additional_fee"));
        boolean feePaid = bool(r.get("reservation_fee_paid"));
        boolean restPaid = bool(r.get("rest_fee_paid"));
        // Paid only: money the office confirmed, never an amount that was merely asked for.
        long paid = (feePaid ? fee : 0) + (restPaid ? num(r.get("rest_fee")) + extra : 0);
        LocalDateTime created = time(r.get("created_at"));
        LocalDate date = date(r.get("clean_date"));
        if (date == null && created == null) return Result.dropped("no_date");
        Long size = r.get("customer_house_size") != null ? (Long) num(r.get("customer_house_size")) : nullableNum(r.get("counselor_house_size"));
        short st = status.get();
        String memo = memo("brain", null, r.get("counselor_notes"), r.get("other_requirements"));
        List<String> aliases = r.get("order_number") == null ? List.of() : List.of(text(r.get("order_number")));
        return Result.ok(new Booking(phone.get(), text(r.get("name")), st, date != null ? date : created.toLocalDate(), date == null,
                hour.get(), text(r.get("address")), "", size, estimate, fee, estimate + extra, paid, restPaid, memo, created,
                st == -1 ? time(r.get("deleted_at")) : null, st == 3 ? (date != null ? date.atTime(AFTERNOON, 0) : created) : null,
                extra, aliases));
    }

    /** {@code phone} is the decrypted customer phone, or null when it could not be read. */
    public static Result cleanus(Map<String, Object> r, String phone) {
        Optional<Short> status = cleanusStatus(text(r.get("status")));
        if (status.isEmpty()) return Result.unknown("status:" + text(r.get("status")));
        Optional<Short> hour = startHour(r.get("scheduled_time"));
        if (hour.isEmpty()) return Result.unknown("scheduled_time:" + lower(r.get("scheduled_time")));
        Optional<String> norm = phone == null ? Optional.empty() : Auth.normalizePhone(phone);
        if (norm.isEmpty()) return Result.dropped("phone_invalid");
        long quote = num(r.get("quote_amount"));
        long deposit = num(r.get("deposit_amount"));
        long extra = num(r.get("extra_amount"));
        short st = status.get();
        long paid = st == 3 ? quote + extra : st >= 1 ? deposit : 0;
        LocalDateTime created = time(r.get("created_at"));
        LocalDate date = date(r.get("scheduled_date"));
        if (date == null && created == null) return Result.dropped("no_date");
        String memo = memo("cleanus", text(r.get("status")), r.get("staff_note"), r.get("customer_request"));
        List<String> aliases = new ArrayList<>();
        for (String k : List.of("order_no", "uuid")) if (r.get(k) != null) aliases.add(text(r.get(k)));
        LocalDateTime settled = time(r.get("settled_at"));
        return Result.ok(new Booking(norm.get(), text(r.get("customer_name")), st, date != null ? date : created.toLocalDate(), date == null,
                hour.get(), text(r.get("road_address")), text(r.get("detail_address")), nullableNum(r.get("area_pyeong")), quote, deposit,
                quote + extra, paid, st == 3, memo, created, st == -1 ? time(r.get("canceled_at")) : null,
                st == 3 ? (settled != null ? settled : created) : null, extra, List.copyOf(aliases)));
    }

    /**
     * CLEANUS field decryption ({@code infra/crypto/EncryptorImpl}): {@code v<version>:} + base64(IV(12) || AES-GCM
     * ciphertext and tag), or no prefix for version 1. {@code keys} maps a version to its AES key; empty on any failure.
     */
    public static Optional<String> decryptCleanus(String cipherText, Map<Integer, byte[]> keys) {
        if (cipherText == null || keys.isEmpty()) return Optional.empty();
        try {
            int version = 1;
            String body = cipherText;
            int sep = cipherText.indexOf(':');
            if (cipherText.startsWith("v") && sep > 1) {
                version = Integer.parseInt(cipherText.substring(1, sep));
                body = cipherText.substring(sep + 1);
            }
            byte[] key = keys.get(version);
            byte[] all = Codec.unb64(body).orElse(null);
            if (key == null || all == null || all.length <= GCM_IV) return Optional.empty();
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(GCM_TAG_BITS, all, 0, GCM_IV));
            return Optional.of(new String(c.doFinal(all, GCM_IV, all.length - GCM_IV), StandardCharsets.UTF_8));
        } catch (java.security.GeneralSecurityException | IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /** {@code 1=<base64>,2=<base64>} (or one bare base64 key for version 1) as AES keys by version; empty if malformed. */
    public static Map<Integer, byte[]> parseKeys(String spec) {
        if (spec == null || spec.isBlank()) return Map.of();
        Map<Integer, byte[]> out = new java.util.HashMap<>();
        for (String part : spec.split(",")) {
            int eq = part.indexOf('=');
            String b64 = part.trim();
            int version = 1;
            if (eq > 0 && part.substring(0, eq).trim().chars().allMatch(Character::isDigit)) {
                version = Integer.parseInt(part.substring(0, eq).trim());
                b64 = part.substring(eq + 1).trim();
            }
            byte[] k = Codec.unb64(b64).orElse(null);
            if (k == null || !(k.length == 16 || k.length == 24 || k.length == 32)) return Map.of();
            out.put(version, k);
        }
        return Map.copyOf(out);
    }

    /** {@code 010****5678}: enough for staff to recognise a number, never the whole of it. */
    public static String maskPhone(String digits) {
        return digits.length() < 7 ? "***" : digits.substring(0, 3) + "*".repeat(digits.length() - 7) + digits.substring(digits.length() - 4);
    }

    private static String memo(String source, String status, Object note, Object request) {
        StringBuilder sb = new StringBuilder("[" + source + " 이관]");
        if (status != null) sb.append(" 원래 상태: ").append(status);
        if (note != null && !text(note).isBlank()) sb.append("\n상담 메모: ").append(text(note));
        if (request != null && !text(request).isBlank()) sb.append("\n고객 요청: ").append(text(request));
        return sb.toString();
    }

    static String text(Object v) { return v == null ? "" : v.toString(); }

    private static String lower(Object v) { return v == null ? null : v.toString().toLowerCase(Locale.ROOT); }

    static boolean bool(Object v) { return v instanceof Boolean b ? b : v instanceof Long n ? n != 0 : "1".equals(text(v)) || "true".equals(text(v)); }

    static long num(Object v) {
        Long n = nullableNum(v);
        return n == null ? 0 : n;
    }

    private static Long nullableNum(Object v) {
        if (v == null) return null;
        if (v instanceof Long n) return n;
        return new java.math.BigDecimal(v.toString()).longValue();
    }

    static LocalDate date(Object v) { return v == null ? null : LocalDate.parse(v.toString().substring(0, 10)); }

    static LocalDateTime time(Object v) {
        if (v == null) return null;
        String s = v.toString().replace(' ', 'T');
        return s.length() == 10 ? LocalDate.parse(s).atStartOfDay() : LocalDateTime.parse(s);
    }
}
