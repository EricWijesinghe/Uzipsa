package malkkeum.api.demo;

import static malkkeum.api.demo.Demo.ts;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import malkkeum.api.core.Json;
import malkkeum.api.core.Sql;
import malkkeum.api.demo.DemoBookings.BookingRec;
import malkkeum.api.demo.DemoPeople.Customer;
import malkkeum.api.demo.DemoPeople.Pro;
import malkkeum.api.demo.DemoPeople.World;

/**
 * Conversations and what surrounds them: chat threads and messages, notifications, push tokens, the staff audit log,
 * console content and the placeholder upload row. Rows are written straight to the database. rust: demo/social.rs.
 */
final class DemoSocial {
    private static final String[] CUSTOMER_LINES = {"내일 방문 전에 주차 가능한지 확인 부탁드려요.", "현관 비밀번호는 앱 메모에 적어 두었어요.", "베란다 창문 청소도 포함되나요?",
        "반려견이 한 마리 있는데 괜찮을까요?", "오후 2시로 시간을 바꿀 수 있을까요?", "작업 끝나면 사진 한 번 보내 주실 수 있나요?", "에어컨 필터도 같이 해 주시는 거죠?",
        "세제랑 수건은 따로 준비하지 않아도 되죠?"};
    private static final String[] STAFF_LINES = {"네, 확인했어요. 배정된 팀이 전날 연락드릴 거예요.", "주차는 단지 방문자 주차장 이용하시면 됩니다.",
        "반려동물 있는 집도 괜찮아요. 방문 시 알려 주세요.", "베란다 청소는 기본 포함이에요.", "세제와 도구는 저희가 가져가니 준비하지 않으셔도 돼요.",
        "작업 사진은 완료 후 앱에서 확인하실 수 있어요."};
    private static final String[] PARTNER_LINES = {"안녕하세요, 배정된 팀입니다. 방문 전날 연락드릴게요.", "현관 출입 방법과 주차 위치 알려주실 수 있을까요?",
        "방문해 보니 욕실 줄눈 보수가 추가로 필요해 보여요. 상담 부탁드려요.", "청소 마쳤고 완료 사진 올려 두었습니다."};
    private static final String[] DESK_LINES = {"고객 요청 사항 전달했어요. 방문 시간 꼭 지켜 주세요.", "네, 확인했습니다. 추가 작업 견적은 고객과 상의해서 안내드릴게요."};
    private static final String[] OPS_TOPICS = {"정산 문의", "팀원 추가 요청", "출입 정보 수정"};
    private static final String[] OPS_LINES = {"지난주 정산 내역이 맞는지 확인하고 싶어요.", "확인해 보니 이번 주 목요일에 지급 예정이에요.", "팀원 한 명 더 초대했는데 상태가 아직 '초대됨'이에요."};
    private static final String[] SUPPORT_TOPICS = {"쿠폰 사용 문의", "영수증 요청", "예약 변경 문의", "서비스 후기 문의", "결제 수단 변경"};
    private static final String[] AUDIT_ACTIONS = {"pro.approve", "pro.suspend", "booking.assign", "booking.cancel", "settlement.payout", "content.create", "coupon.issue",
        "staff.create"};
    private static final int CLOSED_AFTER_DAYS = 7;

    private DemoSocial() {}

    private record Msg(String sender, UUID senderId, String kind, Object body, Instant at) {}

    private record Thread(String audience, UUID user, UUID pro, UUID booking, String topic, boolean closed) {}

    static void run(Demo.Ctx c, World world, List<BookingRec> booked) {
        java.time.LocalDate today = c.today();
        for (BookingRec b : booked) {
            boolean closed = b.status() == 3 && java.time.temporal.ChronoUnit.DAYS.between(b.visit(), today) > CLOSED_AFTER_DAYS;
            if (c.chance(0.8)) customerThread(c, world, b, closed);
            if (b.pro() != null) partnerThread(c, world, b, b.pro(), closed);
        }
        supportThreads(c, world);
        opsThreads(c, world);
        notifications(c, world, booked);
        pushTokens(c, world);
        audit(c, world, booked);
        content(c);
        upload(c, world);
    }

    private static Msg card(BookingRec b, Instant at) {
        Map<String, Object> body = Json.obj("booking_id", b.id().toString(), "service_code", b.service(), "visit_date", b.visit().toString(),
                "start_hour", (long) b.startHour(), "answers", DemoBookings.answersJson(b.answers()), "estimate", b.estimate());
        return new Msg("system", null, "card", body, at);
    }

    private static Msg text(String sender, UUID senderId, String line, Instant at) { return new Msg(sender, senderId, "text", Json.obj("text", line), at); }

    private static Msg system(String code, Object params, Instant at) { return new Msg("system", null, "system", Json.obj("code", code, "params", params), at); }

    private static Instant plusMin(Instant t, long m) { return t.plus(m, ChronoUnit.MINUTES); }

    /** Customer-side thread of a booking: the card, quote and deposit steps, questions and the close-out. */
    private static void customerThread(Demo.Ctx c, World world, BookingRec b, boolean closed) {
        Instant at = plusMin(b.created(), 10);
        List<Msg> msgs = new ArrayList<>(List.of(card(b, at)));
        UUID user = world.customers().get(b.customer()).id();
        if (b.isQuote() && b.finalPrice() != null && b.deposit() != null) {
            at = plusMin(at, 30);
            Map<String, Object> body = Json.obj("booking_id", b.id().toString(), "final_price", b.finalPrice(), "deposit", b.deposit(),
                    "balance", b.finalPrice() - b.deposit(), "note", "평수와 짐 상태를 반영한 견적이에요.", "service_code", b.service(),
                    "visit_date", b.visit().toString(), "start_hour", (long) b.startHour(), "estimate", b.estimate(), "answers", DemoBookings.answersJson(b.answers()));
            msgs.add(new Msg("staff", world.consultant(), "quote", body, at));
            at = plusMin(at, 30);
            msgs.add(text("customer", user, "견적 확인했어요. 예약금 결제할게요.", at));
            // Same params as the live deposit message, so the app shows the amount.
            msgs.add(system("deposit_paid", Json.obj("amount", b.deposit()), plusMin(at, 2)));
        }
        long lines = c.range(1, 2);
        for (int n = 0; n < lines; n++) {
            at = plusMin(at, 40);
            msgs.add(text("customer", user, CUSTOMER_LINES[(n + b.customer()) % CUSTOMER_LINES.length], at));
            at = plusMin(at, 15);
            msgs.add(text("staff", world.consultant(), STAFF_LINES[(n + b.customer()) % STAFF_LINES.length], at));
        }
        if (b.status() == 3) {
            msgs.add(system("job_completed", Map.of(), plusMin(b.completed() != null ? b.completed() : at, 5)));
        } else if (b.status() == -1) {
            msgs.add(system("booking_cancelled", Json.obj("by", "customer", "refunded", b.refunded()), b.cancelled() != null ? b.cancelled() : at));
        }
        saveThread(c, new Thread("customer", user, null, b.id(), b.service(), closed), msgs);
    }

    /** Partner-side thread: the team asks questions, the desk answers, completion is posted. */
    private static void partnerThread(Demo.Ctx c, World world, BookingRec b, int pi, boolean closed) {
        Pro pro = world.pros().get(pi);
        Instant at = b.created().plus(3, ChronoUnit.HOURS);
        List<Msg> msgs = new ArrayList<>(List.of(card(b, at)));
        msgs.add(text("partner", pro.id(), PARTNER_LINES[0], plusMin(at, 5)));
        at = plusMin(at, 20);
        msgs.add(text("partner", pro.id(), PARTNER_LINES[1], at));
        at = plusMin(at, 20);
        msgs.add(text("staff", world.admin(), DESK_LINES[0], at));
        if (b.status() == 3) {
            Instant done = b.completed() != null ? b.completed() : at;
            msgs.add(text("partner", pro.id(), PARTNER_LINES[3], plusMin(done, -10)));
            msgs.add(system("job_completed", Map.of(), done));
        } else if (c.chance(0.3)) {
            msgs.add(text("partner", pro.id(), PARTNER_LINES[2], at.plus(1, ChronoUnit.HOURS)));
            msgs.add(text("staff", world.admin(), DESK_LINES[1], at.plus(2, ChronoUnit.HOURS)));
        }
        saveThread(c, new Thread("partner", null, pro.id(), b.id(), b.service(), closed), msgs);
    }

    /** Customer support inbox: no booking attached, a question and an answer, sometimes a follow-up. */
    private static void supportThreads(Demo.Ctx c, World world) {
        for (int i = 0; i < 8; i++) {
            Customer cust = world.customers().get(i * 4);
            Instant start = c.now.minus(12 - i, ChronoUnit.DAYS);
            List<Msg> msgs = new ArrayList<>(List.of(text("customer", cust.id(), CUSTOMER_LINES[i], start),
                    text("staff", world.consultant(), STAFF_LINES[i % STAFF_LINES.length], start.plus(2, ChronoUnit.HOURS))));
            if (i % 2 == 0) msgs.add(text("customer", cust.id(), "그럼 그렇게 진행해 주세요. 감사합니다!", start.plus(5, ChronoUnit.HOURS)));
            saveThread(c, new Thread("customer", cust.id(), null, null, SUPPORT_TOPICS[i % SUPPORT_TOPICS.length], i > 5), msgs);
        }
    }

    /** Partner ops inbox: settlement and team questions, answered by staff. */
    private static void opsThreads(Demo.Ctx c, World world) {
        int[] pis = {0, 3, 6};
        for (int i = 0; i < pis.length; i++) {
            Pro pro = world.pros().get(pis[i]);
            Instant start = c.now.minus(4 + i * 3L, ChronoUnit.DAYS);
            List<Msg> msgs = List.of(text("partner", pro.id(), OPS_LINES[0], start), text("staff", world.consultant(), OPS_LINES[1], start.plus(3, ChronoUnit.HOURS)),
                    text("partner", pro.id(), OPS_LINES[2], start.plus(6, ChronoUnit.HOURS)));
            saveThread(c, new Thread("partner", null, pro.id(), null, OPS_TOPICS[i], false), msgs);
        }
    }

    /** Writes one thread and its messages. Unread counters follow the last sender, like the live API. */
    private static void saveThread(Demo.Ctx c, Thread th, List<Msg> msgs) {
        if (msgs.isEmpty()) return;
        Instant first = msgs.get(0).at();
        Msg last = msgs.get(msgs.size() - 1);
        int unreadStaff = last.sender().equals("customer") || last.sender().equals("partner") ? 1 : 0;
        int unreadMember = last.sender().equals("staff") ? 1 : 0;
        UUID id = c.id();
        Sql.on(c.tx, """
                INSERT INTO chat_threads (id, audience, user_id, pro_id, booking_id, topic, unread_member, unread_staff, closed, last_message_at, created_at)
                         VALUES ($1,$2,$3,$4,$5,$6,$7,$8,$9,$10,$11)""",
                id, th.audience(), th.user(), th.pro(), th.booking(), th.topic(), unreadMember, unreadStaff, th.closed(), ts(last.at()), ts(first)).update();
        c.reg("chat_threads", id);
        for (Msg m : msgs) {
            UUID mid = c.id();
            Sql.on(c.tx, "INSERT INTO chat_messages (id, thread_id, sender, sender_id, kind, body, created_at) VALUES ($1,$2,$3,$4,$5,$6,$7)",
                    mid, id, m.sender(), m.senderId(), m.kind(), Sql.jsonb(m.body()), ts(m.at())).update();
            c.reg("chat_messages", mid);
        }
    }

    /** Customers hear about cancellations; pros hear about every job they are assigned; verified pros get a status note. */
    private static void notifications(Demo.Ctx c, World world, List<BookingRec> booked) {
        for (BookingRec b : booked) {
            if (b.status() == -1 && b.cancelled() != null) {
                notify(c, "customer", world.customers().get(b.customer()).id(), "booking.cancelled", Json.obj("booking_id", b.id().toString(), "number", b.number()),
                        b.cancelled());
            }
            if (b.pro() != null) {
                notify(c, "pro", world.pros().get(b.pro()).id(), "job.updated", Json.obj("booking_id", b.id().toString(), "number", b.number()),
                        b.created().plus(2, ChronoUnit.HOURS));
            }
        }
        for (Pro pro : world.pros()) {
            if (pro.verified() && !pro.deleted()) notify(c, "pro", pro.id(), "pro.status", Json.obj("status", "verified"), c.now.minus(60, ChronoUnit.DAYS));
        }
    }

    private static void notify(Demo.Ctx c, String role, UUID owner, String kind, Object data, Instant at) {
        UUID id = c.id();
        // Roughly two in three are read, a little after they arrived.
        Instant readAt = null;
        if (c.chance(0.66)) {
            Instant r = at.plus(3, ChronoUnit.HOURS);
            readAt = r.isBefore(c.now) ? r : c.now;
        }
        Sql.on(c.tx, "INSERT INTO notifications (id, owner_role, owner_id, kind, data, read_at, created_at) VALUES ($1,$2,$3,$4,$5,$6,$7)",
                id, role, owner, kind, Sql.jsonb(data), ts(readAt), ts(at)).update();
        c.reg("notifications", id);
    }

    /** Fake device tokens for some customers and every verified pro. They never receive a push. */
    private static void pushTokens(Demo.Ctx c, World world) {
        record Owner(String role, UUID id, int i) {}
        List<Owner> owners = new ArrayList<>();
        for (int i = 0; i < world.customers().size(); i++) if (i % 5 != 0) owners.add(new Owner("customer", world.customers().get(i).id(), i));
        for (Pro p : world.pros()) if (p.verified() && !p.deleted()) owners.add(new Owner("pro", p.id(), 0));
        for (Owner o : owners) {
            String token = "demo_fcm_" + c.hex(16);
            String platform = o.i() % 2 == 0 ? "ios" : "android";
            Sql.on(c.tx, "INSERT INTO push_tokens (token, owner_role, owner_id, platform, updated_at) VALUES ($1,$2,$3,$4,$5)",
                    token, o.role(), o.id(), platform, ts(c.now)).update();
            c.reg("push_tokens", token);
        }
    }

    /** Staff actions, newest last. Targets point at real demo rows so the console links work. */
    private static void audit(Demo.Ctx c, World world, List<BookingRec> booked) {
        for (int i = 0; i < 24; i++) {
            String action = AUDIT_ACTIONS[i % AUDIT_ACTIONS.length];
            String target = switch (action) {
                case "booking.assign", "booking.cancel" -> booked.get(i % booked.size()).id().toString();
                case "pro.approve", "pro.suspend", "settlement.payout" -> world.pros().get(i % world.pros().size()).id().toString();
                case "coupon.issue" -> "autumn-2026";
                case "staff.create" -> world.consultant().toString();
                default -> "content-" + i;
            };
            Instant at = c.now.minus(6L * (i + 1), ChronoUnit.HOURS);
            long row = Sql.on(c.tx, "INSERT INTO audit_log (actor_role, actor_id, action, target, data, created_at) VALUES ('staff', $1, $2, $3, $4, $5) RETURNING id",
                    world.admin(), action, target, Sql.jsonb(Json.obj("note", "샘플 데이터")), ts(at)).query(Long.class).single();
            c.reg("audit_log", row);
        }
    }

    private static Map<String, Object> koEn(String ko, String en) { return Json.obj("ko", ko, "en", en); }

    private static Map<String, Object> koText(String ko) { return Json.obj("text", Json.obj("ko", ko)); }

    /** Console content: banners, news, notices, tips, FAQ and two legal pages. */
    private static void content(Demo.Ctx c) {
        // The first banner without a service link is the home hero; `service/<code>` makes a recommendation.
        insertContent(c, "banner", null, koEn("첫 청소 15,000원 쿠폰 즉시 지급", "₩15,000 coupon for your first clean"),
                Json.obj("text", koEn("신규 고객 웰컴 쿠폰", "Welcome coupon for new customers"),
                        "card", Json.obj("label", koEn("웰컴 혜택", "Welcome gift"), "value", koEn("15,000원", "₩15,000"))), "coupons", 0);
        insertContent(c, "banner", null, koEn("입주 청소, 이사 전 청소까지 한 번에", "Move-in cleaning, including the pre-move-out clean"),
                Json.obj("text", koEn("입주 청소와 이사 전 청소를 예약할 수 있어요", "Book move-in or move-out cleaning in a few taps.")), "service/move_in", 1);
        insertContent(c, "banner", null, koEn("파트너 모집 중", "Partners wanted"), Json.obj("theme", "sun"), "partner", 2);
        // The base seed's welcome banner says the same as the demo hero: hide it (only if untouched); clear shows it again.
        Sql.on(c.tx, """
                UPDATE content_items SET active = FALSE, body = body || '{"demo_hidden": true}'
                         WHERE kind = 'banner' AND active AND title = $1""", Sql.jsonb(malkkeum.api.seed.Seed.welcomeTitle())).update();
        String[][] news = {
            {"원룸 청소 서비스 지역 확대", "Studio cleaning now covers more areas", "이번 달부터 성남시 분당구와 하남시에서도 원룸 청소를 예약할 수 있어요. 주소를 등록하면 예약 가능 여부를 바로 알려 드려요."},
            {"2in1 에어컨 청소 예약 오픈", "2-in-1 aircon cleaning is open for booking", "스탠드와 벽걸이를 한 번에 청소하는 2in1 상품을 예약할 수 있어요. 분해 세척과 살균까지 포함돼요."},
            {"상담 운영 시간 안내", "Consultation hours", "상담은 평일 09:00~18:00에 운영해요. 보통 10분 안에 답변드려요."}};
        for (int i = 0; i < news.length; i++) insertContent(c, "news", null, koEn(news[i][0], news[i][1]), koText(news[i][2]), null, i);
        String[][] notices = {
            {"(샘플) 11월 정기 점검 안내", "(sample) November maintenance", "11월 15일 새벽 2시부터 30분간 예약 시스템을 점검해요."},
            {"(샘플) 연말 운영 시간 안내", "(sample) Year-end opening hours", "12월 31일은 오후 4시까지 상담을 받아요."}};
        for (int i = 0; i < notices.length; i++) insertContent(c, "notice", null, koEn(notices[i][0], notices[i][1]), koText(notices[i][2]), null, i);
        String[][] tips = {
            {"에어컨 냄새의 원인은?", "What causes aircon odours?", "냉각핀에 남은 물기에 곰팡이가 자라면 쉰 냄새가 나요. 끄기 전 10분간 송풍으로 말리고, 필터는 2주에 한 번 씻어 주세요."},
            {"에어컨 필터 청소 주기", "How often to clean the aircon filter", "두세 달에 한 번 물로 헹구면 냄새와 전기료를 함께 줄일 수 있어요."},
            {"욕실 물때 없애는 법", "Removing bathroom limescale", "식초 물을 뿌리고 10분 뒤 헹구면 대부분 지워져요."},
            {"이사 전 체크리스트", "Move-out checklist", "보관 상자, 가전 분리, 가스·전기 정산일을 미리 적어 두세요."}};
        for (int i = 0; i < tips.length; i++) insertContent(c, "tip", null, koEn(tips[i][0], tips[i][1]), koText(tips[i][2]), null, i);
        // The schedule step's "어떤 교육을 받나요?" link opens the tip with this slug.
        Map<String, Object> training = Json.obj("text", koEn(
                "모든 매니저님은 첫 방문 전에 서비스별 청소 순서, 세제와 도구 사용법, 고객 응대와 안전 수칙 교육을 마쳐요. 그 뒤에도 후기와 점검 결과로 정기 평가를 받아요.",
                "Before a first visit every manager completes training on each service's cleaning steps, detergents and tools, customer care and safety. After that, reviews and spot checks feed a regular evaluation."));
        insertContent(c, "tip", "manager-training", koEn("(샘플) 매니저님은 어떤 교육을 받나요?", "(sample) How are managers trained?"), training, null, tips.length);
        String[][] faqs = {
            {"(샘플) 취소는 언제까지 무료인가요?", "(sample) Until when can I cancel for free?", "방문 2일 전까지 무료로 취소할 수 있어요."},
            {"(샘플) 견적은 어떻게 정해지나요?", "(sample) How is a quote decided?", "평수와 짐 상태를 반영해 먼저 예상 금액을 드리고, 방문 전 파트너가 최종 견적을 보내요."},
            {"(샘플) 정산은 언제 받나요?", "(sample) When are payouts made?", "작업이 끝나면 다음 주 정기 지급일에 입금돼요."}};
        for (int i = 0; i < faqs.length; i++) insertContent(c, "faq", null, koEn(faqs[i][0], faqs[i][1]), koText(faqs[i][2]), null, i);
        String[][] legal = {{"terms", "(샘플) 이용약관", "(sample) Terms of service"}, {"privacy", "(샘플) 개인정보 처리방침", "(sample) Privacy policy"}};
        for (int i = 0; i < legal.length; i++) {
            insertContent(c, "legal", legal[i][0], koEn(legal[i][1], legal[i][2]), koText("샘플 문서입니다. 실제 서비스 전에 반드시 법률 검토를 받으세요."), null, i);
        }
    }

    private static void insertContent(Demo.Ctx c, String kind, String slug, Object title, Object body, String link, int sort) {
        UUID id = c.id();
        Sql.on(c.tx, "INSERT INTO content_items (id, kind, slug, title, body, link, sort_order, active) VALUES ($1,$2,$3,$4,$5,$6,$7,TRUE)",
                id, kind, slug, Sql.jsonb(title), Sql.jsonb(body), link, sort).update();
        c.reg("content_items", id);
    }

    /** One row for the placeholder photo file that completion reports point at. */
    private static void upload(Demo.Ctx c, World world) {
        UUID id = c.id();
        Sql.on(c.tx, "INSERT INTO uploads (id, owner_role, owner_id, file, bytes) VALUES ($1,'staff',$2,$3,$4)",
                id, world.consultant(), Demo.PLACEHOLDER_FILE, (long) Demo.placeholderBytes().length).update();
        c.reg("uploads", id);
    }
}
