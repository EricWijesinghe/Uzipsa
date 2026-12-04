package malkkeum.api.i18n;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.Json;
import malkkeum.api.core.Sql;
import malkkeum.api.realtime.Recipient;
import malkkeum.api.routes.Brand;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Server-sent text (push, inbox, SMS) in the recipient's language. Call sites keep writing the Korean source text;
 * {@link #tr} looks it up here. Unknown text (booking numbers, amounts, chat previews) passes through unchanged.
 * AlimTalk keeps Korean: its templates are pre-approved word for word. rust: i18n.rs.
 */
public final class I18n {
    private static final Logger LOG = LoggerFactory.getLogger(I18n.class);

    private I18n() {}

    /** Korean source -> English. Status codes are keys too (body of pro.status). */
    static final String[][] TABLE = {
        {"계정 상태", "Account status"},
        {"verified", "Your account is approved"},
        {"suspended", "Your account is suspended"},
        {"pending", "Your account is under review"},
        {"정산 완료", "Payout sent"},
        {"견적 요청", "New quote request"},
        {"상담 요청", "New consultation request"},
        {"결제 완료", "Payment received"},
        {"어떠셨나요? 후기를 남겨 주세요", "How was it? Please leave a review"},
        {"예약 취소", "Booking cancelled"},
        {"예약이 취소됐어요", "Your booking was cancelled"},
        {"일정 변경 요청", "Reschedule request"},
        {"견적이 선택됐어요", "Your quote was accepted"},
        {"예약금 결제", "Pay the deposit"},
        {"새 예약", "New booking"},
        {"상담팀", "Support team"},
        {"청소가 끝났어요", "Cleaning is done"},
        {"전후 사진을 확인하고 후기를 남겨 주세요", "Check the before and after photos and leave a review"},
        {"청소팀이 도착했어요", "The cleaning team has arrived"},
        {"결제가 완료됐어요", "Payment complete"},
        {"결제 내역은 예약 상세에서 확인할 수 있어요", "You can check the payment details in your booking"},
        {"예약 상태가 바뀌었어요", "Your booking status changed"},
        {"예약이 확정됐어요", "Your booking is confirmed"},
        {"결제가 자동으로 취소됐어요", "Your payment was cancelled automatically"},
        {"예약 조건이 바뀌어 결제 금액을 환불했어요", "The booking changed, so we refunded your payment"},
        {"결제 취소를 진행하고 있어요", "We're cancelling your payment"},
        {"예약 조건이 바뀌어 결제 금액을 환불하고 있어요. 환불이 끝나면 알려드릴게요",
            "The booking changed, so we're refunding your payment. We'll let you know once it's done"},
        {"청소팀이 배정됐어요", "Your cleaning team is assigned"},
        {"새 작업이 배정됐어요", "You have a new job"},
        {"앱에서 일정과 주소를 확인하세요", "Check the time and address in the app"},
        {"변경된 일정이 확정됐어요", "Your new schedule is confirmed"},
        {"인증번호", "Verification code"},
        {"팀원으로 초대됐어요. 파트너 앱을 설치해 주세요.", "You were invited to a cleaning team. Please install the partner app."},
        {"내일 청소 예정이에요", "Your cleaning is tomorrow"},
        {"다음 청소를 예약해 보세요", "Book your next cleaning"},
        {"지난번과 같은 조건으로 빠르게 예약할 수 있어요", "Rebook with the same settings in a few taps"},
        {"견적 요청이 아직 남아 있어요", "Your quote request is still open"},
        {"원하는 시간에 청소팀을 바로 받아 보세요", "Get a cleaning team quote for your time slot"},
        {"도착 확인 없음", "No arrival check-in"},
        {"배정이 변경됐어요", "Your assignment changed"},
        {"새 현장이 배정됐어요", "You have a new job site"},
        {"청소팀이 변경됐어요", "Your cleaning team changed"},
        {"불편을 드려 죄송합니다. 다른 청소팀이 배정됐어요.", "Sorry for the trouble. A different cleaning team is assigned."},
        {"품질 점수가 낮아졌어요", "Your quality score dropped"},
        {"품질 점수를 확인하고 개선해 주세요.", "Check your quality score and how to improve it."},
        {"정기 청소가 일시 정지됐어요", "Your regular cleaning is paused"},
        {"결제 수단을 확인한 뒤 재개해 주세요", "Check your payment method, then resume it"},
        {"정기 청소 결제가 실패했어요", "Your regular cleaning payment failed"},
        {"카드 정보를 확인해 주세요", "Please check your card details"},
        {"이번 정기 청소를 잡지 못했어요", "We couldn't book this regular cleaning"},
        {"고객센터로 문의해 주세요", "Please contact customer support"},
        {"정기 청소 시간이 가득 찼어요", "Your regular cleaning time is full"},
        {"결제된 금액은 환불해 드려요", "We're refunding your payment"},
        {"정기 청소 금액이 바뀌었어요", "Your regular cleaning price changed"},
        {"먼저 결제된 금액은 환불해 드려요", "We're refunding the earlier payment"},
        {"정기 청소 예약을 진행하지 못했어요", "We couldn't book your regular cleaning"},
        {"주소와 결제 수단을 확인해 주세요", "Please check your address and payment method"},
        {"빈 자리가 생겼어요", "A slot opened up"},
        {"15분 안에 예약을 확정해 주세요.", "Confirm your booking within 15 minutes."},
    };

    /** Status codes stored as a body: their Korean sentence (the English one is in TABLE). */
    static Optional<String> koreanForCode(String key) {
        return switch (key) {
            case "verified" -> Optional.of("계정이 승인됐어요");
            case "suspended" -> Optional.of("계정이 일시 중지됐어요");
            case "pending" -> Optional.of("계정을 검토하고 있어요");
            default -> Optional.empty();
        };
    }

    /** The shipped language for a stored locale: Korean, or English for everything else (archived languages included). */
    public static String shipped(String locale) { return "ko".equals(locale) ? "ko" : "en"; }

    /** The text in `locale`; unknown text passes through. */
    public static String tr(String locale, String source) {
        if (shipped(locale).equals("ko")) return koreanForCode(source).orElse(source);
        for (String[] row : TABLE) if (row[0].equals(source)) return row[1];
        return source;
    }

    /** The recipient's shipped language; staff and a failed lookup read Korean. */
    public static String localeOf(JdbcClient db, Recipient to) {
        String q = switch (to.kind()) {
            case USER -> "SELECT locale FROM users WHERE id = $1";
            case PRO -> "SELECT locale FROM pros WHERE id = $1";
            case MEMBER -> "SELECT p.locale FROM team_members m JOIN pros p ON p.id = m.pro_id WHERE m.id = $1";
            case STAFF -> null;
        };
        if (q == null) return "ko";
        try {
            Optional<String> l = Sql.on(db, q, to.id()).query((rs, n) -> Optional.ofNullable(rs.getString(1))).optional().flatMap(x -> x);
            return shipped(l.orElse("ko"));
        } catch (RuntimeException e) {
            LOG.warn("locale lookup failed; using Korean: {}", e.toString());
            return "ko";
        }
    }

    /** One notification kind the owner may reword in the console, with its built-in text and allowed placeholders. */
    public record Event(String kind, String label, String title, String body, List<String> vars) {}

    public static final String BOOKING_NO = "예약번호";
    public static final String BRAND = "업체명";
    public static final String SAMPLE_BOOKING_NO = "B-20261111-0042";
    private static final String BOOKING_BODY = "{예약번호}";
    private static final List<String> BOOKING_VARS = List.of(BOOKING_NO);

    public static final List<Event> EVENTS = List.of(
            new Event("booking.created", "새 예약 (직원)", "새 예약", BOOKING_BODY, BOOKING_VARS),
            new Event("booking.quote_requested", "상담 요청 (직원)", "상담 요청", BOOKING_BODY, BOOKING_VARS),
            new Event("booking.deposit_paid", "결제 완료 (직원)", "결제 완료", BOOKING_BODY, BOOKING_VARS),
            new Event("booking.cancelled", "예약 취소 (고객)", "예약이 취소됐어요", BOOKING_BODY, BOOKING_VARS),
            new Event("booking.arrival", "청소팀 도착 (고객)", "청소팀이 도착했어요", BOOKING_BODY, BOOKING_VARS),
            new Event("booking.completed", "청소 완료 (고객)", "청소가 끝났어요", "전후 사진을 확인하고 후기를 남겨 주세요", List.of(BOOKING_NO, BRAND)),
            new Event("booking.reschedule_confirmed", "일정 변경 확정 (고객)", "변경된 일정이 확정됐어요", BOOKING_BODY, BOOKING_VARS),
            new Event("payment.receipt", "결제 완료 (고객)", "결제가 완료됐어요", "결제 내역은 예약 상세에서 확인할 수 있어요", List.of()),
            new Event("job.cancelled", "예약 취소 (청소팀)", "예약 취소", BOOKING_BODY, BOOKING_VARS),
            new Event("job.reschedule_requested", "일정 변경 요청 (청소팀)", "일정 변경 요청", BOOKING_BODY, BOOKING_VARS),
            new Event("quote.selected", "견적 선택 (청소팀)", "견적이 선택됐어요", BOOKING_BODY, BOOKING_VARS),
            new Event("quality.warning", "품질 점수 경고 (청소팀)", "품질 점수가 낮아졌어요", "품질 점수를 확인하고 개선해 주세요.", List.of()),
            new Event("subscription.paused", "정기 청소 일시 정지 (고객)", "정기 청소가 일시 정지됐어요", "결제 수단을 확인한 뒤 재개해 주세요", List.of()),
            new Event("subscription.payment_failed", "정기 청소 결제 실패 (고객)", "정기 청소 결제가 실패했어요", "카드 정보를 확인해 주세요", List.of()),
            new Event("subscription.slot_full", "정기 청소 시간 마감 (고객)", "정기 청소 시간이 가득 찼어요", "빈자리가 생기면 다시 예약을 시도할게요", List.of()),
            new Event("subscription.slot_full_refunded", "정기 청소 시간 마감, 결제 환불 (고객)", "정기 청소 시간이 가득 찼어요",
                    "결제된 금액은 환불해 드려요. 빈자리가 생기면 다시 예약을 시도할게요", List.of()),
            new Event("subscription.price_changed", "정기 청소 금액 변경 (고객)", "정기 청소 금액이 바뀌었어요", "먼저 결제된 금액은 환불해 드려요", List.of()),
            new Event("subscription.visit_blocked", "정기 청소 예약 불가 (고객)", "정기 청소 예약을 진행하지 못했어요", "주소와 결제 수단을 확인해 주세요", List.of()),
            new Event("subscription.visit_missed", "정기 청소 미배정 (고객)", "이번 정기 청소를 잡지 못했어요", "고객센터로 문의해 주세요", List.of()),
            new Event("subscription.visit_moved", "정기 청소 시간 변경 (고객)", "정기 청소 시간이 바뀌었어요", "요청하신 시간이 가득 차 가까운 시간으로 옮겼어요", List.of()),
            new Event("subscription.visit_unplaced", "정기 청소 시간 미배정 (고객)", "정기 청소 시간을 잡지 못했어요", "고객센터로 문의해 주세요", List.of()),
            new Event("subscription.capacity_full", "정기 청소 정원 초과 (직원)", "정기 청소 정원이 가득 찼어요", "배정 시간을 확인해 주세요", List.of()),
            new Event("waitlist.offer", "빈 자리 안내 (고객)", "빈 자리가 생겼어요", "15분 안에 예약을 확정해 주세요.", List.of(BRAND)));

    public static Optional<Event> event(String kind) { return EVENTS.stream().filter(e -> e.kind().equals(kind)).findFirst(); }

    /** The built-in title and body of an event in `locale`. */
    public static String[] defaultText(Event ev, String locale) { return new String[] {tr(locale, ev.title()), tr(locale, ev.body())}; }

    /** Why an owner's template cannot be used. */
    public static final class TemplateError extends Exception {
        private static final long serialVersionUID = 1L;
        private final String code;

        TemplateError(String code, String detail) {
            super(detail, null, false, false);
            this.code = code;
        }

        /** unbalanced_braces | unknown_variable. */
        public String code() { return code; }
    }

    /** Replaces each `{name}` with its value. Unknown names and stray braces are refused. */
    public static String fill(String template, Map<String, String> values) throws TemplateError {
        StringBuilder out = new StringBuilder(template.length());
        String rest = template;
        while (true) {
            int open = firstBrace(rest);
            if (open < 0) break;
            if (rest.charAt(open) == '}') throw new TemplateError("unbalanced_braces", "unbalanced");
            int close = rest.indexOf('}', open);
            if (close < 0) throw new TemplateError("unbalanced_braces", "unbalanced");
            String name = rest.substring(open + 1, close);
            if (name.indexOf('{') >= 0) throw new TemplateError("unbalanced_braces", "unbalanced");
            String value = values.get(name);
            if (value == null) throw new TemplateError("unknown_variable", name);
            out.append(rest, 0, open).append(value);
            rest = rest.substring(close + 1);
        }
        return out.append(rest).toString();
    }

    private static int firstBrace(String s) {
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) == '{' || s.charAt(i) == '}') return i;
        return -1;
    }

    /** Sample values for the console preview: the brand, and a sample booking number for the rest. */
    public static Map<String, String> sampleValues(List<String> vars, String brand) {
        Map<String, String> out = new java.util.LinkedHashMap<>();
        for (String name : vars) out.put(name, name.equals(BRAND) ? brand : SAMPLE_BOOKING_NO);
        return out;
    }

    /** Live placeholder values, or empty when one has no value (no booking id, booking gone). */
    static Optional<Map<String, String>> liveValues(JdbcClient db, String locale, List<String> vars, UUID booking) {
        Map<String, String> out = new java.util.LinkedHashMap<>();
        for (String name : vars) {
            if (name.equals(BRAND)) {
                out.put(name, Brand.brandNameFor(db, shipped(locale)));
                continue;
            }
            if (booking == null) return Optional.empty();
            Optional<String> number = Sql.on(db, "SELECT number FROM bookings WHERE id = $1", booking).query(String.class).optional();
            if (number.isEmpty()) return Optional.empty();
            out.put(name, number.get());
        }
        return Optional.of(out);
    }

    /** The owner's text filled in, or the built-in text when there is none or it does not fill. */
    public static String[] pick(String[] custom, Map<String, String> values, String[] builtIn) {
        if (custom == null) return builtIn;
        try {
            return new String[] {fill(custom[0], values), fill(custom[1], values)};
        } catch (TemplateError e) {
            LOG.warn("notification text override does not fill; using built-in text: {}", e.code());
            return builtIn;
        }
    }

    /** Title and body of a notice in `locale`: the owner's saved wording for the kind when it fills, else the built-in text. */
    public static String[] notice(JdbcClient db, String locale, String kind, String title, String body, Object data) {
        String[] builtIn = {tr(locale, title), tr(locale, body)};
        Optional<Event> ev = event(kind);
        if (ev.isEmpty()) return builtIn;
        Optional<String[]> custom;
        try {
            custom = Sql.on(db, "SELECT title, body FROM notify_templates WHERE kind = $1 AND locale = $2", ev.get().kind(), shipped(locale))
                    .query((rs, n) -> new String[] {rs.getString(1), rs.getString(2)}).optional();
        } catch (RuntimeException e) {
            LOG.warn("notification text lookup failed; using built-in text kind={}: {}", kind, e.toString());
            return builtIn;
        }
        if (custom.isEmpty()) return builtIn;
        UUID booking = Optional.ofNullable(Json.str(data, "booking_id")).flatMap(I18n::uuid).orElse(null);
        try {
            Optional<Map<String, String>> values = liveValues(db, locale, ev.get().vars(), booking);
            if (values.isEmpty()) {
                LOG.warn("notification placeholder has no value; using built-in text kind={}", kind);
                return builtIn;
            }
            return pick(custom.get(), values.get(), builtIn);
        } catch (RuntimeException e) {
            LOG.warn("notification placeholder lookup failed; using built-in text kind={}: {}", kind, e.toString());
            return builtIn;
        }
    }

    /** uuid::Uuid::parse_str accepts the hyphenated, simple, braced and urn forms; RustTime.parseUuid mirrors it. */
    private static Optional<UUID> uuid(String s) { return malkkeum.api.core.RustTime.parseUuid(s); }
}
