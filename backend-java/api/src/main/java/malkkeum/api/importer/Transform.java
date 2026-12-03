package malkkeum.api.importer;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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
    static final int VERSION = 3;
    private static final int GCM_IV = 12;
    private static final int GCM_TAG_BITS = 128;
    private static final short MORNING = 9;
    private static final short AFTERNOON = 13;
    private static final ZoneOffset KST = ZoneOffset.ofHours(9);
    /** A CLEANUS CLOSED order from before settle_kind existed was settled by the office (CLEANUS orders DDL). */
    private static final String OLD_CLOSED_COLLECT = "office";
    /** inspection_signs.notice is required; CLEANUS signs from before V27 were taken with no notice shown. */
    static final String SIGN_NOTICE_MISSING = "(CLEANUS 기록: 고지 문구 없이 받은 사인)";
    /** A digit run this long (hyphens and single spaces allowed between digits) is read as an account number. */
    static final int ACCOUNT_MIN_DIGITS = 10;
    /** Digits of an account number that stay readable, so staff can still tell accounts apart. */
    static final int ACCOUNT_KEEP_DIGITS = 4;
    private static final Pattern DIGIT_RUN = Pattern.compile("[0-9](?:[- ]?[0-9])+");
    /** Imported tags sort by group, then by value inside the group. */
    static final int GROUP_SORT_STRIDE = 1000;
    /** CLEANUS TagColor keys to the hex the tags table stores (the 10 iOS system colours CLEANUS draws). */
    static final Map<String, String> TAG_COLORS = Map.of("GRAY", "#8E8E93", "RED", "#FF3B30", "ORANGE", "#FF9500", "YELLOW", "#FFCC00",
            "GREEN", "#34C759", "TEAL", "#30B0C7", "BLUE", "#007AFF", "INDIGO", "#5856D6", "PURPLE", "#AF52DE", "PINK", "#FF2D55");

    private Transform() {}

    /** The fields an import writes on a booking. Money is won; times are the source's local (KST) times. */
    public record Booking(String phone, String name, short status, LocalDate visitDate, boolean dateDefaulted, short startHour,
            String road, String detail, Long sizePyeong, Long estimate, Long deposit, Long finalPrice, long paidAmount, boolean balancePaid,
            String memo, LocalDateTime createdAt, LocalDateTime cancelledAt, LocalDateTime completedAt, Long extra, List<String> aliases,
            String timeSlot, String stage, String depositorName, String legalDongCode, LocalDateTime intakeSubmittedAt,
            LocalDateTime contractAgreedAt, Map<String, Object> contractSnapshot, LocalDateTime balanceRequestedAt, String balanceCollect) {}

    /** A booking time slot and the start hour it stands for. */
    record Slot(String code, short hour) {}

    /** One CLEANUS tag value as a tags row: {@code group} is the CLEANUS tag it belongs to. */
    public record Tag(String group, String name, String color, boolean multi, boolean representative, List<String> visibleRoles,
            boolean visibleCustomer, boolean active, int sort) {}

    /** A CLEANUS team leader as a crew pros row (M1.3): phone is the decrypted, normalized number; alias the member uuid. */
    public record Pro(String phone, String name, String status, String locale, String alias) {}

    /** A leader, or why the member was not imported ({@code drop}) or what value is unknown ({@code unmapped}). */
    public record ProResult(Pro pro, String drop, String unmapped) {
        static ProResult dropped(String why) { return new ProResult(null, why, null); }

        static ProResult unknown(String what) { return new ProResult(null, null, what); }
    }

    /** CLEANUS CompanyRole values; LEADER makes a crew pro, the office roles go to the staff invite list. */
    static final Set<String> MEMBER_ROLES = Set.of("OWNER", "BRANCH_MANAGER", "MANAGER", "STAFF", "LEADER");
    /** Locales a pros row may carry; any other CLEANUS preferred_language falls back to Korean. */
    private static final Set<String> PRO_LOCALES = Set.of("ko", "en");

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

    /**
     * One row of the brain flag table. {@code pattern} is six characters over (deleted, settlement, balance paid, leader
     * set, form filled, deposit paid): {@code 0}/{@code 1} for a flag, settlement {@code p} pending (or empty),
     * {@code s} paid, {@code o} office_paid, {@code c} cancelled; {@code *} matches anything. A row gives the status and
     * office stage, or an {@code unmapped} reason that fails the dry run; {@code flag} is counted in the report.
     */
    public record BrainRule(String pattern, Short status, String stage, String flag, String unmapped) {
        boolean matches(String key) {
            for (int i = 0; i < pattern.length(); i++) if (pattern.charAt(i) != '*' && pattern.charAt(i) != key.charAt(i)) return false;
            return true;
        }
    }

    private static BrainRule rule(String pattern, int status, String stage, String flag) { return new BrainRule(pattern, (short) status, stage, flag, null); }

    /**
     * brain has no status column (PLAN-final §3.3, M7.4): every combination of its flags, first match wins. The last row
     * matches everything left, so no combination falls through; the unmapped rows are the ones DODA must decide (b-d1).
     */
    public static final List<BrainRule> BRAIN_FLAGS = List.of(
            new BrainRule("1s****", null, null, null, "deleted_but_settled"),
            new BrainRule("1o****", null, null, null, "deleted_but_settled"),
            new BrainRule("1*1***", null, null, null, "deleted_but_balance_paid"),
            rule("1*****", -1, null, null),
            rule("0s1***", 3, null, null),
            rule("0o1***", 3, null, null),
            // b-d9: the office settled with the leader but nobody ticked 잔금: done, balance not marked paid.
            rule("0s0***", 3, null, "settled_balance_not_marked"),
            rule("0o0***", 3, null, "settled_balance_not_marked"),
            rule("0*11**", 3, null, null),
            rule("0*10**", 3, null, "completed_without_leader"),
            rule("0*01**", 2, null, null),
            rule("0*001*", 1, "intake_done", null),
            // b-d2: the customer never filled the form; deposit paid or not, the booking stays open for the office.
            rule("0*0001", 1, "deposit_confirmed", "never_filled"),
            rule("0*0000", 0, "received", "never_filled"));

    /** The flag table's key of a brain order; empty when settlement_status is a value brain does not have. */
    static Optional<String> brainKey(Map<String, Object> r) {
        String settle = lower(r.get("settlement_status"));
        Character s = settle == null ? Character.valueOf('p') : switch (settle) {
            case "pending" -> 'p';
            case "paid" -> 's';
            case "office_paid" -> 'o';
            case "cancelled" -> 'c';
            default -> null;
        };
        if (s == null) return Optional.empty();
        return Optional.of("" + flag(r.get("deleted_at") != null) + s + flag(bool(r.get("rest_fee_paid"))) + flag(r.get("assigned_team_leader_id") != null)
                + flag(bool(r.get("is_completed"))) + flag(bool(r.get("reservation_fee_paid"))));
    }

    private static char flag(boolean b) { return b ? '1' : '0'; }

    /** The first flag-table row for the order; empty for an unknown settlement_status. */
    public static Optional<BrainRule> brainRule(Map<String, Object> r) {
        return brainKey(r).map(k -> BRAIN_FLAGS.stream().filter(x -> x.matches(k)).findFirst().orElseThrow());
    }

    /** Whether a CLEANUS order is still being worked (neither closed nor cancelled), as at the freeze. */
    static boolean open(Object status) { return !List.of("CLOSED", "CANCELED").contains(text(status)); }

    /**
     * A CLEANUS company member as a crew pro: only an active member with the LEADER role whose user is active or
     * suspended and whose phone the keys can read. No credential is read; the leader signs in by phone code.
     */
    public static ProResult cleanusLeader(Map<String, Object> member, Map<String, Object> user, List<String> roles, Map<Integer, byte[]> keys) {
        for (String r : roles) if (!MEMBER_ROLES.contains(r)) return ProResult.unknown("member_role:" + r);
        String status = text(member.get("status"));
        if (!List.of("ACTIVE", "CLOSED").contains(status)) return ProResult.unknown("member_status:" + status);
        if (status.equals("CLOSED")) return ProResult.dropped("member_closed");
        if (!roles.contains("LEADER")) return ProResult.dropped("office_member_invite_by_hand");
        if (user == null) return ProResult.dropped("user_missing");
        String us = text(user.get("status"));
        String proStatus = switch (us) {
            case "ACTIVE" -> "verified";
            case "SUSPENDED" -> "suspended";
            case "WITHDRAWN" -> "";
            default -> null;
        };
        if (proStatus == null) return ProResult.unknown("user_status:" + us);
        if (proStatus.isEmpty() || user.get("deleted_at") != null || user.get("phone") == null) return ProResult.dropped("user_withdrawn");
        if (keys.isEmpty()) return ProResult.dropped("phone_needs_key");
        String plain = decryptCleanus(text(user.get("phone")), keys).orElse(null);
        if (plain == null) return ProResult.dropped("phone_undecryptable");
        Optional<String> phone = Auth.normalizePhone(plain);
        if (phone.isEmpty()) return ProResult.dropped("phone_invalid");
        String locale = text(user.get("preferred_language")).toLowerCase(Locale.ROOT);
        return new ProResult(new Pro(phone.get(), text(user.get("name")).strip(), proStatus, PRO_LOCALES.contains(locale) ? locale : "ko",
                text(member.get("uuid"))), null, null);
    }

    /** The order's brand: the first name, in order, among its values of the CLEANUS tag named 브랜드; null when none. */
    static String brand(List<List<String>> groupAndNames) {
        return groupAndNames.stream().filter(t -> BRAND_GROUP.equals(t.get(0).strip())).map(t -> t.get(1)).sorted().findFirst().orElse(null);
    }

    /** The CLEANUS tag (group) whose values are DODA's sub-brands (schema map #24). */
    static final String BRAND_GROUP = "브랜드";

    /** CLEANUS ScheduledTime (MORNING, AFTERNOON, BETWEEN, ANY) and brain clean_time; empty for a value not known. */
    static Optional<Slot> slot(Object v) {
        String s = lower(v);
        if (s == null) return Optional.of(new Slot(null, MORNING));
        return Optional.ofNullable(switch (s) {
            case "morning" -> new Slot("morning", MORNING);
            case "afternoon" -> new Slot("afternoon", AFTERNOON);
            case "between" -> new Slot("between", MORNING);
            case "any", "regardless" -> new Slot("any", MORNING);
            default -> null;
        });
    }

    /** The office step a CLEANUS status keeps inside the -1..3 status (bookings.stage, 9073); null where none applies. */
    static String cleanusStage(String status) {
        return switch (status) {
            case "RECEIVED", "DEPOSIT_GUIDED", "DEPOSIT_CONFIRMED", "INTAKE_DONE", "BALANCE_REQUESTED" -> status.toLowerCase(Locale.ROOT);
            default -> null;
        };
    }

    /** CLEANUS TemplateKind of an archived text as the Uzipsa template kind; empty for a kind not known. */
    static Optional<String> messageKind(Object kind) {
        return Optional.ofNullable(switch (text(kind)) {
            case "DEPOSIT_GUIDE", "INTAKE_REQUEST", "BALANCE_REQUEST", "VISIT_GUIDE" -> lower(kind);
            case "BANK" -> "bank_guide";
            default -> null;
        });
    }

    /** The account a text named, as bank, holder and the last digits: never the whole number. */
    static Map<String, Object> accountSnapshot(String kind, Object bankCode, Object accountNumber, Object holder) {
        Map<String, Object> m = new TreeMap<>();
        m.put("kind", kind);
        m.put("bank_code", bankCode);
        m.put("holder_name", holder);
        String digits = text(accountNumber).replaceAll("[^0-9]", "");
        m.put("account_last4", digits.length() < ACCOUNT_KEEP_DIGITS ? null : digits.substring(digits.length() - ACCOUNT_KEEP_DIGITS));
        return m;
    }

    /** Every digit run that looks like an account number, with all but its last 4 digits starred; other text unchanged. */
    public static String maskAccounts(String text) {
        if (text == null) return null;
        return DIGIT_RUN.matcher(text).replaceAll(m -> Matcher.quoteReplacement(maskRun(m.group())));
    }

    private static String maskRun(String run) {
        long digits = run.chars().filter(c -> c >= '0' && c <= '9').count();
        if (digits < ACCOUNT_MIN_DIGITS) return run;
        StringBuilder sb = new StringBuilder(run.length());
        long seen = 0;
        for (char c : run.toCharArray()) sb.append(c >= '0' && c <= '9' && ++seen <= digits - ACCOUNT_KEEP_DIGITS ? '*' : c);
        return sb.toString();
    }

    /** The notice an inspection sign was taken under; signs from before CLEANUS V27 have none and get the fixed text. */
    static String signNotice(Object notice) {
        String n = text(notice).strip();
        return n.isEmpty() ? SIGN_NOTICE_MISSING : n;
    }

    /** A CLEANUS tag value under its tag (group); empty when the group's colour key is not known. */
    public static Optional<Tag> cleanusTag(Map<String, Object> group, Map<String, Object> value) {
        String color = TAG_COLORS.get(text(group.get("color")).isEmpty() ? "GRAY" : text(group.get("color")));
        if (color == null) return Optional.empty();
        List<String> roles = new ArrayList<>(List.of("admin"));
        if (bool(group.get("show_staff")) || bool(group.get("show_manager")) || bool(group.get("show_branch_manager"))) roles.add("staff");
        if (bool(group.get("show_leader"))) roles.add("team_leader");
        int sort = Math.toIntExact(num(group.get("sort_order")) * GROUP_SORT_STRIDE + num(value.get("sort_order")));
        return Optional.of(new Tag(text(group.get("name")), text(value.get("name")), color, bool(group.get("multi_select")),
                bool(group.get("representative")), List.copyOf(roles), bool(group.get("show_customer")),
                group.get("deleted_at") == null && value.get("deleted_at") == null, sort));
    }

    public static Result brain(Map<String, Object> r) {
        Optional<String> phone = Auth.normalizePhone(text(r.get("phone_number")));
        if (phone.isEmpty()) return Result.dropped("phone_invalid");
        BrainRule rule = brainRule(r).orElse(null);
        if (rule == null) return Result.unknown("settlement_status:" + lower(r.get("settlement_status")));
        if (rule.unmapped() != null) return Result.unknown("brain_flags:" + rule.unmapped());
        Optional<Slot> slot = slot(r.get("clean_time"));
        if (slot.isEmpty()) return Result.unknown("clean_time:" + lower(r.get("clean_time")));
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
        short st = rule.status();
        String memo = memo("brain", null, r.get("counselor_notes"), r.get("other_requirements"));
        List<String> aliases = r.get("order_number") == null ? List.of() : List.of(text(r.get("order_number")));
        return Result.ok(new Booking(phone.get(), text(r.get("name")), st, date != null ? date : created.toLocalDate(), date == null,
                slot.get().hour(), text(r.get("address")), "", size, estimate, fee, estimate + extra, paid, restPaid, memo, created,
                st == -1 ? time(r.get("deleted_at")) : null, st == 3 ? (date != null ? date.atTime(AFTERNOON, 0) : created) : null,
                extra, aliases, slot.get().code(), rule.stage(), null, null, null, null, null, null, null));
    }

    /**
     * {@code phone} is the decrypted customer phone, or null when it could not be read. {@code r} also carries the
     * order's {@code intake_submitted_at} and latest {@code balance_requested_at}, which the planner takes from the
     * order_intakes and balance_requests rows.
     */
    public static Result cleanus(Map<String, Object> r, String phone) {
        Optional<Short> status = cleanusStatus(text(r.get("status")));
        if (status.isEmpty()) return Result.unknown("status:" + text(r.get("status")));
        Optional<Slot> slot = slot(r.get("scheduled_time"));
        if (slot.isEmpty()) return Result.unknown("scheduled_time:" + lower(r.get("scheduled_time")));
        String settle = lower(r.get("settle_kind"));
        if (settle != null && !List.of("leader", "office").contains(settle)) return Result.unknown("settle_kind:" + settle);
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
        String dong = text(r.get("legal_dong_code"));
        LocalDateTime agreed = time(r.get("contract_agreed_at"));
        return Result.ok(new Booking(norm.get(), text(r.get("customer_name")), st, date != null ? date : created.toLocalDate(), date == null,
                slot.get().hour(), text(r.get("road_address")), text(r.get("detail_address")), nullableNum(r.get("area_pyeong")), quote, deposit,
                quote + extra, paid, st == 3, memo, created, st == -1 ? time(r.get("canceled_at")) : null,
                st == 3 ? (settled != null ? settled : created) : null, extra, List.copyOf(aliases), slot.get().code(),
                cleanusStage(text(r.get("status"))), r.get("depositor_name") == null ? null : text(r.get("depositor_name")),
                dong.matches("[0-9]{10}") ? dong : null, time(r.get("intake_submitted_at")), agreed, contractSnapshot(agreed, r.get("contract_agreed_title")),
                time(r.get("balance_requested_at")), settle != null ? settle : st == 3 ? OLD_CLOSED_COLLECT : null));
    }

    /** What the customer agreed to, in the shape the intake link writes; the contract file follows with the file import. */
    private static Map<String, Object> contractSnapshot(LocalDateTime agreed, Object title) {
        if (agreed == null) return null;
        Map<String, Object> contract = new LinkedHashMap<>();
        contract.put("title", title == null ? null : text(title));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("contract", contract);
        m.put("contract_agreed_at", agreed.atOffset(KST).toString());
        m.put("via", "cleanus_import");
        return m;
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
        // Free text can carry an account number: it is never copied whole (schema map 1.3-2).
        if (note != null && !text(note).isBlank()) sb.append("\n상담 메모: ").append(maskAccounts(text(note)));
        if (request != null && !text(request).isBlank()) sb.append("\n고객 요청: ").append(maskAccounts(text(request)));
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
