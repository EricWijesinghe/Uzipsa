package malkkeum.api.demo;

import static malkkeum.api.demo.Demo.ts;

import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import malkkeum.api.core.Json;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.demo.DemoPeople.Address;
import malkkeum.api.demo.DemoPeople.Coupon;
import malkkeum.api.demo.DemoPeople.Customer;
import malkkeum.api.demo.DemoPeople.Pro;
import malkkeum.api.demo.DemoPeople.World;
import malkkeum.api.integrations.Integrations;
import malkkeum.domain.DomainError;
import malkkeum.domain.Serde;
import malkkeum.domain.Won;
import malkkeum.domain.catalog.Catalog;
import malkkeum.domain.catalog.Catalog.Service;
import malkkeum.domain.partner.Partner;
import malkkeum.domain.quote.Quote.BuildingType;
import malkkeum.domain.quote.Quote.CleaningType;
import malkkeum.domain.quote.Quote.Layout;
import malkkeum.domain.quote.Quote.LuggageState;
import malkkeum.domain.quote.Quote.QuoteAnswers;
import malkkeum.domain.quote.Quote.QuoteFormula;

/**
 * Bookings and what hangs off them: payments, checkouts, quotes, completion reports, settlements and reviews. Money is
 * won with VAT included, as the API stores it. Prices come from the domain module. rust: demo/bookings.rs.
 */
final class DemoBookings {
    private static final int PAST_BOOKINGS = 150;
    private static final int FUTURE_BOOKINGS = 34;
    private static final Short[] START_HOURS = {8, 9, 13, 14};
    /** Service mix. Quote services (move in/out) are rarer than fixed-price cleaning. */
    private static final String[] SERVICE_POOL = {"studio", "studio", "studio", "kitchen", "kitchen", "bathroom", "bathroom", "aircon", "aircon", "sofa",
        "mattress", "move_in", "move_out"};
    private static final String[] PARKING = {"지하 주차장 방문자석", "단지 방문자 주차장", "건물 앞 노상 (주차 가능)", "주차 공간 없음, 대중교통 이용"};
    private static final String[] ACCESS = {"현관 비밀번호는 앱 메모에 적어 두었어요", "경비실에 방문 사실을 알려 주세요", "초인종 누르시면 제가 나갈게요"};
    private static final String[] QUOTE_NOTES = {"평수와 짐 상태를 반영한 견적이에요.", "베란다 청소 포함 금액입니다.", "작업은 약 5시간 예상해요."};
    private static final String[] REVIEWS = {"약속 시간 딱 맞춰 오셨고 꼼꼼했어요. 다음에도 부탁드려요.", "욕실 물때가 완전히 사라졌어요. 기사님이 친절하셨습니다.",
        "전체적으로 만족해요. 에어컨 필터는 조금 아쉬웠어요.", "이사 나가는 날이라 급했는데 빠르게 정리해 주셨어요.", "가격 대비 괜찮아요. 소파 얼룩도 많이 빠졌습니다.",
        "처음 이용해 봤는데 사진으로 확인시켜 주셔서 안심됐어요."};
    private static final Short[] RATINGS = {5, 5, 5, 4, 4, 4, 3, 2};
    private static final DateTimeFormatter YYMM = DateTimeFormatter.ofPattern("yyMM");

    private DemoBookings() {}

    /** What chat and notifications need to know about one booking. */
    record BookingRec(UUID id, String number, int customer, Integer pro, String service, short status, LocalDate visit, short startHour, Instant created,
            Instant completed, Instant cancelled, boolean isQuote, Long finalPrice, Long deposit, long refunded, QuoteAnswers answers, Long estimate) {}

    private record Pay(String kind, long amount, String status, long refunded, Instant at) {}

    private static Demo.DemoError dataErr(RuntimeException e) { return new Demo.DemoError(Demo.DemoError.Kind.DATA, "domain rule: " + e.getMessage(), e); }

    static List<BookingRec> run(Demo.Ctx c, World world) {
        List<Service> catalog = Catalog.defaultCatalog();
        QuoteFormula formula = QuoteFormula.defaults();
        LocalDate today = c.today();
        List<BookingRec> out = new ArrayList<>();
        for (int seq = 1; seq <= PAST_BOOKINGS + FUTURE_BOOKINGS; seq++) {
            long offset = seq <= PAST_BOOKINGS ? -c.range(1, 90) : c.range(0, 14);
            LocalDate visit = today.plusDays(offset);
            int ci = (int) c.range(0, world.customers().size() - 1L);
            out.add(one(c, world, catalog, formula, ci, seq, visit, today));
        }
        extraCheckouts(c, world);
        reviewsAndHolds(c, world, out);
        return out;
    }

    /** serde form of the answers, as plain JSON values. */
    static Object answersJson(QuoteAnswers a) { return a == null ? null : SerdeJson.parse(Serde.MAPPER.writeValueAsString(a)); }

    private static BookingRec one(Demo.Ctx c, World world, List<Service> catalog, QuoteFormula formula, int ci, int seq, LocalDate visit, LocalDate today) {
        Customer cust = world.customers().get(ci);
        Address addr = c.pick(cust.addresses());
        Service svc = pickService(c, catalog, addr.size());
        boolean isQuote = svc.isQuote();
        boolean past = visit.isBefore(today);
        Object[] st = pickStatus(c, world, isQuote, past, svc.code(), addr.district());
        short status = (short) st[0];
        Integer pro = (Integer) st[1];
        Instant created = createdAt(c, visit, past, cust.created());
        short startHour = c.pick(START_HOURS);
        Integer unit = svc.pricing().options().map(units -> (int) c.range(0, units.size() - 1L)).orElse(null);
        QuoteAnswers answers = isQuote ? quoteAnswers(c, svc.code(), addr.size()) : null;
        Long estimate;
        try {
            estimate = answers == null ? null : formula.estimate(answers).total().value();
        } catch (DomainError e) {
            throw dataErr(e);
        }
        long[] coupon = isQuote ? null : takeCoupon(c, cust, svc.code(), created);
        UUID couponId = coupon == null ? null : findCoupon(cust, coupon[0]);
        Long list = null;
        Integer minutes = null;
        if (!isQuote) {
            try {
                Catalog.ListPrice lp = svc.listPrice(unit);
                list = lp.price().value();
                minutes = (int) lp.minutes();
            } catch (DomainError e) {
                throw dataErr(e);
            }
        }
        long discount = coupon == null ? 0 : Math.min(coupon[1], list == null ? 0 : list);
        Long finalPrice;
        if (isQuote) finalPrice = pro != null && estimate != null ? estimate + c.range(-2, 3) * 10_000 : null;
        else finalPrice = list == null ? null : list - discount;
        Long deposit = finalPrice == null ? null : formula.deposit(new Won(finalPrice)).value();
        Instant completed = status == 3 ? kstAt(visit, startHour).plus(2, ChronoUnit.HOURS) : null;
        Instant cancelled = null;
        if (status == -1) {
            Instant a = created.plus(c.range(1, 3), ChronoUnit.DAYS);
            Instant b = c.now.minus(1, ChronoUnit.HOURS);
            cancelled = a.isBefore(b) ? a : b;
        }
        List<Pay> pays = paymentsFor(c, status, isQuote, finalPrice, deposit, created, completed);
        long paid = pays.stream().mapToLong(Pay::amount).sum();
        long refunded = pays.stream().mapToLong(Pay::refunded).sum();
        boolean balancePaid = pays.stream().anyMatch(p -> p.kind().equals("balance"));
        UUID id = c.id();
        String number = "BK" + YYMM.format(created.atOffset(Demo.KST)) + "-" + String.format("%05d", seq);
        Pro proRow = pro == null ? null : world.pros().get(pro);
        UUID assignee = proRow == null ? null : c.pick(proRow.assignees());
        Instant accepted = pro == null ? null : created.plus(2, ChronoUnit.HOURS);
        Instant updated = completed != null ? completed : cancelled != null ? cancelled : accepted != null ? accepted : created;
        Map<String, Object> notes = Json.obj("parking", c.pick(PARKING), "access", c.pick(ACCESS));
        Object pets = c.chance(0.15) ? List.of(Json.obj("kind", "dog", "count", 1L)) : List.of();
        String householdParking = c.pick(PARKING);
        boolean elevator = c.chance(0.5);
        Map<String, Object> household = Json.obj("pets", pets, "parking", householdParking, "elevator", elevator);
        String memo = pro != null && c.chance(0.3) ? "현관 비번 확인 후 방문" : "";
        short[] counts = null;
        if (svc.pricing() instanceof Catalog.Pricing.Counts cp && unit != null) {
            counts = new short[cp.units().size()];
            counts[unit] = 1;
        }
        Object answersJson = answersJson(answers);
        Map<String, Object> address = DemoPeople.addressSnapshot(addr);
        Sql.on(c.tx, """
                INSERT INTO bookings (id, number, user_id, service_code, unit_index, address, district_code, visit_date, start_hour, minutes,
                            status, answers, estimate, final_price, deposit, list_price, discount, paid_amount, balance_paid, coupon_id, team_name,
                            pro_id, assignee_id, accepted_at, visit_notes, team_memo, cancelled_at, completed_at, created_at, updated_at, household, unit_counts)
                         VALUES ($1,$2,$3,$4,$5,$6,$7,$8,$9,$10,$11,$12,$13,$14,$15,$16,$17,$18,$19,$20,$21,$22,$23,$24,$25,$26,$27,$28,$29,$30,$31,$32)""",
                id, number, cust.id(), svc.code(), unit == null ? null : (short) (int) unit, Sql.jsonb(address), addr.district(), visit, startHour, minutes,
                status, Sql.jsonb(answersJson), estimate, finalPrice, deposit, list, discount, paid, balancePaid, couponId,
                proRow == null ? null : proRow.team(), proRow == null ? null : proRow.id(), assignee, ts(accepted), Sql.jsonb(notes), memo, ts(cancelled),
                ts(completed), ts(created), ts(updated), Sql.jsonb(household), counts).update();
        c.reg("bookings", id);
        if (couponId != null) Sql.on(c.tx, "UPDATE coupons SET used_booking_id = $2 WHERE id = $1", couponId, id).update();
        Map<String, Object> draftBody = Json.obj("service_code", svc.code(), "unit_index", unit == null ? null : (long) (int) unit,
                "address_id", addr.id().toString(), "visit_date", visit.toString(), "start_hour", (long) startHour,
                "coupon_id", couponId == null ? null : couponId.toString(), "answers", answersJson, "visit_notes", notes);
        Map<String, Object> draft = Json.obj("body", draftBody, "district_code", addr.district(), "snapshot", address, "notes", notes);
        for (Pay p : pays) payment(c, id, cust.id(), p, draft);
        if (isQuote) quotes(c, world, id, svc.code(), pro, finalPrice, estimate == null ? 0 : estimate, created);
        if (pro != null && completed != null && finalPrice != null) completion(c, world, pro, id, completed, finalPrice, balancePaid, isQuote);
        return new BookingRec(id, number, ci, pro, svc.code(), status, visit, startHour, created, completed, cancelled, isQuote, finalPrice, deposit, refunded,
                answers, estimate);
    }

    /** Fixed-price and unit services are paid in full at booking; quotes pay a deposit, then a balance. */
    private static List<Pay> paymentsFor(Demo.Ctx c, short status, boolean isQuote, Long finalPrice, Long deposit, Instant created, Instant completed) {
        List<Pay> out = new ArrayList<>();
        if (finalPrice == null) return out;
        long total = finalPrice;
        if (isQuote) {
            if (status >= 1) {
                long dep = deposit == null ? 0 : deposit;
                out.add(new Pay("deposit", dep, "paid", 0, created.plus(1, ChronoUnit.DAYS)));
                if (status == 3 && c.chance(0.8)) out.add(new Pay("balance", total - dep, "paid", 0, completed != null ? completed : created));
            }
            return out;
        }
        Instant at = created.plus(5, ChronoUnit.MINUTES);
        if (status == -1) {
            boolean full = c.chance(0.85);
            out.add(new Pay("full", total, full ? "refunded" : "partially_refunded", full ? total : total / 2, at));
        } else if (status >= 1) {
            out.add(new Pay("full", total, "paid", 0, at));
        }
        return out;
    }

    private static void payment(Demo.Ctx c, UUID booking, UUID user, Pay p, Map<String, Object> draft) {
        UUID pid = c.id();
        String txId = "demo_pay_" + c.hex(12);
        Sql.on(c.tx, """
                INSERT INTO payments (id, booking_id, amount, kind, status, refunded_amount, provider, provider_tx_id, idempotency_key, created_at)
                         VALUES ($1,$2,$3,$4,$5,$6,$7,$8,$9,$10)""",
                pid, booking, p.amount(), p.kind(), p.status(), p.refunded(), Integrations.TOSS, txId, "demo-" + pid, ts(p.at())).update();
        c.reg("payments", pid);
        // The checkout that carried it: the booking request (full price or quote deposit), or the balance.
        if (p.kind().equals("balance")) checkout(c, user, "balance", booking, null, p.amount(), "paid", txId, null, p.at(), null);
        else checkout(c, user, "booking", booking, draft, p.amount(), "paid", txId, booking, p.at(), null);
    }

    /** One checkout row. Only settled states are written: open ones would reach the real gateway account. */
    private static void checkout(Demo.Ctx c, UUID user, String kind, UUID booking, Object draft, long amount, String status, String providerId, UUID result,
            Instant created, String refundReason) {
        UUID id = c.id();
        Sql.on(c.tx, """
                INSERT INTO checkouts (id, user_id, kind, booking_id, draft, method, amount, status, provider_payment_id, result_booking_id,
                            refund_reason, expires_at, created_at, gateway)
                         VALUES ($1,$2,$3,$4,$5,'card',$6,$7,$8,$9,$10,$11,$12,$13)""",
                id, user, kind, booking, Sql.jsonb(draft), amount, status, providerId, result, refundReason, ts(created.plus(15, ChronoUnit.MINUTES)),
                ts(created), Integrations.TOSS).update();
        c.reg("checkouts", id);
    }

    /** Abandoned, failed and late-refunded checkouts that never became bookings. */
    private static void extraCheckouts(Demo.Ctx c, World world) {
        Object[][] cases = {{"failed", null, 0L}, {"failed", null, 1L}, {"failed", null, 2L}, {"cancelled", null, 3L}, {"cancelled", null, 4L},
            {"refunded", "예약 마감 후 입금 확인되어 환불", 5L}, {"refunded", "서비스 지역 외 주소로 확인되어 환불", 6L}};
        for (Object[] k : cases) {
            String status = (String) k[0];
            long n = (Long) k[2];
            Customer cust = world.customers().get((int) (n % world.customers().size()));
            Instant created = c.now.minus(3 + n * 4, ChronoUnit.DAYS);
            String txId = status.equals("refunded") ? "demo_pay_" + c.hex(12) : null;
            checkout(c, cust.id(), "booking", null, Json.obj("body", Json.obj("service_code", "studio"), "district_code", cust.addresses().get(0).district()),
                    45_000, status, txId, null, created, (String) k[1]);
        }
    }

    private static Service pickService(Demo.Ctx c, List<Service> catalog, short size) {
        List<String> fits = new ArrayList<>();
        for (String code : SERVICE_POOL) {
            if (catalog.stream().anyMatch(s -> s.code().equals(code) && sizeOk(s, size))) fits.add(code);
        }
        String code = c.pick(fits);
        return catalog.stream().filter(s -> s.code().equals(code)).findFirst().orElseThrow();
    }

    private static boolean sizeOk(Service s, short size) {
        try {
            s.checkAddressSize(size);
            return true;
        } catch (DomainError e) {
            return false;
        }
    }

    /** (status, pro index or null). Past visits end completed (85%) or cancelled; upcoming ones are open or assigned. */
    private static Object[] pickStatus(Demo.Ctx c, World world, boolean isQuote, boolean past, String service, String district) {
        if (past) return c.chance(0.85) ? new Object[] {(short) 3, pickPro(c, world, service, district)} : new Object[] {(short) -1, null};
        if (isQuote) {
            long r = c.range(0, 9);
            if (r <= 3) return new Object[] {(short) 0, null};
            if (r <= 6) return new Object[] {(short) 1, pickPro(c, world, service, district)};
            return new Object[] {(short) 2, pickPro(c, world, service, district)};
        }
        return c.chance(0.6) ? new Object[] {(short) 2, pickPro(c, world, service, district)} : new Object[] {(short) 1, null};
    }

    /** A verified, non-deleted pro who offers the service in the district; falls back to looser matches. */
    private static Integer pickPro(Demo.Ctx c, World world, String service, String district) {
        List<Integer> strict = new ArrayList<>();
        List<Integer> loose = new ArrayList<>();
        List<Integer> any = new ArrayList<>();
        for (int i = 0; i < world.pros().size(); i++) {
            Pro p = world.pros().get(i);
            if (!p.verified() || p.deleted()) continue;
            any.add(i);
            if (p.services().contains(service)) {
                loose.add(i);
                if (p.districts().contains(district)) strict.add(i);
            }
        }
        List<Integer> pool = !strict.isEmpty() ? strict : !loose.isEmpty() ? loose : any;
        return pool.isEmpty() ? null : c.pick(pool);
    }

    /** Booking time: a few days before the visit for past jobs, a few days ago for upcoming ones; never before sign-up or in the future. */
    private static Instant createdAt(Demo.Ctx c, LocalDate visit, boolean past, Instant since) {
        Instant base;
        if (past) {
            long days = c.range(1, 10);
            long hours = c.range(0, 10);
            base = kstAt(visit, 9).minus(days, ChronoUnit.DAYS).plus(hours, ChronoUnit.HOURS);
        } else {
            long days = c.range(0, 4);
            long hours = c.range(1, 5);
            base = c.now.minus(days, ChronoUnit.DAYS).minus(hours, ChronoUnit.HOURS);
        }
        Instant floor = since.plus(1, ChronoUnit.HOURS);
        Instant ceil = c.now.minus(1, ChronoUnit.HOURS);
        Instant t = base.isAfter(floor) ? base : floor;
        return t.isBefore(ceil) ? t : ceil;
    }

    /** UTC instant of a KST wall-clock time on {@code date}. */
    static Instant kstAt(LocalDate date, int hour) { return date.atTime(hour, 0).toInstant(Demo.KST); }

    /** Uses one matching, unused coupon for about a third of fixed-price bookings: (index into the list, amount). */
    private static long[] takeCoupon(Demo.Ctx c, Customer cust, String service, Instant created) {
        if (!c.chance(0.35)) return null;
        List<Coupon> list = cust.coupons();
        for (int i = 0; i < list.size(); i++) {
            Coupon k = list.get(i);
            if (!k.used && (k.service == null || k.service.equals(service)) && !k.issued.isAfter(created) && created.isBefore(k.expires)) {
                k.used = true;
                return new long[] {i, k.amount};
            }
        }
        return null;
    }

    private static UUID findCoupon(Customer cust, long index) { return cust.coupons().get((int) index).id; }

    private static QuoteAnswers quoteAnswers(Demo.Ctx c, String service, short size) {
        CleaningType cleaning = service.equals("move_out")
                ? c.pick(new CleaningType[] {CleaningType.STANDARD, CleaningType.SAME_DAY_MOVE, CleaningType.SOME_LUGGAGE_LEFT})
                : c.pick(new CleaningType[] {CleaningType.NORMAL_MOVE_IN, CleaningType.AFTER_INTERIOR, CleaningType.LIVED_IN_DEEP_CLEAN});
        Layout layout = size <= 14 ? Layout.STUDIO : size <= 24 ? Layout.ONE_AND_HALF : size <= 31 ? Layout.TWO_ROOMS : size <= 39 ? Layout.THREE_ROOMS : Layout.FOUR_PLUS;
        LuggageState luggage = c.pick(new LuggageState[] {LuggageState.EMPTY, LuggageState.PARTLY_UNPACKED, LuggageState.FULLY_LIVED_IN, LuggageState.UNKNOWN});
        BuildingType building = c.pick(new BuildingType[] {BuildingType.APARTMENT, BuildingType.APARTMENT, BuildingType.APARTMENT, BuildingType.VILLA,
            BuildingType.OFFICETEL});
        boolean duplex = c.chance(0.1);
        int bathrooms = (int) c.range(1, 2);
        int balconies = (int) c.range(0, 2);
        boolean elevator = c.chance(0.7);
        boolean floor3 = c.chance(0.5);
        return new QuoteAnswers(cleaning, luggage, building, layout, duplex, bathrooms, balconies, elevator, floor3, List.of(), null);
    }

    /**
     * Quote desk rows. An open quote gets three waiting bids; a chosen quote gets the winner (selected, at the final
     * price) and two rejected bids from other pros.
     */
    private static void quotes(Demo.Ctx c, World world, UUID booking, String service, Integer pro, Long finalPrice, long estimate, Instant created) {
        boolean winner = pro != null && finalPrice != null;
        List<Integer> bidders = new ArrayList<>();
        for (int i = 0; i < world.pros().size(); i++) {
            Pro p = world.pros().get(i);
            if (p.verified() && !p.deleted() && p.services().contains(service) && !(winner && i == pro)) bidders.add(i);
        }
        c.rng.shuffle(bidders);
        int others = winner ? 2 : 3;
        String state = winner ? "rejected" : "waiting";
        for (int pi : bidders.subList(0, Math.min(others, bidders.size()))) {
            long amount = Math.max(estimate + c.range(-2, 2) * 10_000, 100);
            insertQuote(c, booking, world.pros().get(pi).id(), amount, state, created);
        }
        if (winner) insertQuote(c, booking, world.pros().get(pro).id(), finalPrice, "selected", created);
    }

    private static void insertQuote(Demo.Ctx c, UUID booking, UUID pro, long amount, String state, Instant created) {
        UUID id = c.id();
        String note = c.pick(QUOTE_NOTES);
        boolean seen = c.chance(0.8);
        Sql.on(c.tx, "INSERT INTO quotes (id, booking_id, pro_id, amount, note, state, seen_by_pro, created_at, updated_at) VALUES ($1,$2,$3,$4,$5,$6,$7,$8,$8)",
                id, booking, pro, amount, note, state, seen, ts(created.plus(1, ChronoUnit.HOURS))).update();
        c.reg("quotes", id);
    }

    /** Completed job: photo report, then the settlement row that the payout run works from. */
    private static void completion(Demo.Ctx c, World world, int pro, UUID booking, Instant done, long gross, boolean balancePaid, boolean isQuote) {
        Pro p = world.pros().get(pro);
        String photo = Demo.photoUrl();
        Sql.on(c.tx, "INSERT INTO completion_reports (booking_id, before_photos, after_photos, checklist, submitted_by, submitted_at) VALUES ($1,$2,$3,$4,$5,$6)",
                booking, new String[] {photo}, new String[] {photo}, Sql.jsonb(List.of(true, true, true, true)), p.id(), ts(done)).update();
        c.reg("completion_reports", booking);
        Partner.Payout split = Partner.payout(new Won(gross), p.feeBps());
        LocalDate doneDay = LocalDate.ofInstant(done, Demo.KST);
        LocalDate due = Partner.payoutDate(doneDay);
        LocalDate today = c.today();
        String state;
        LocalDate date;
        Instant paidAt;
        if (isQuote && !balancePaid) {
            state = "waiting_balance";
            date = null;
            paidAt = null;
        } else if (!due.isAfter(today)) {
            state = "paid";
            date = due;
            Instant at = kstAt(due, 14);
            paidAt = at.isBefore(c.now) ? at : c.now;
        } else {
            state = "pending";
            date = due;
            paidAt = null;
        }
        UUID id = c.id();
        Sql.on(c.tx, "INSERT INTO settlements (id, pro_id, booking_id, gross, fee, net, payout_date, state, paid_at, created_at) VALUES ($1,$2,$3,$4,$5,$6,$7,$8,$9,$10)",
                id, p.id(), booking, split.gross().value(), split.fee().value(), split.net().value(), date, state, ts(paidAt), ts(done)).update();
        c.reg("settlements", id);
    }

    /** Two completed jobs are held for a dispute; reviews come from about half the completed jobs. */
    private static void reviewsAndHolds(Demo.Ctx c, World world, List<BookingRec> booked) {
        booked.stream().filter(b -> b.status() == 3 && !b.isQuote()).limit(2)
                .forEach(b -> Sql.on(c.tx, "UPDATE settlements SET state = 'held' WHERE booking_id = $1", b.id()).update());
        for (BookingRec b : booked) {
            if (b.status() != 3) continue;
            if (!c.chance(0.55)) continue;
            if (b.pro() == null || b.completed() == null) continue;
            short rating = c.pick(RATINGS);
            String body = c.pick(REVIEWS);
            Instant d = b.completed().plus(1, ChronoUnit.DAYS);
            Instant at = d.isBefore(c.now) ? d : c.now;
            Sql.on(c.tx, "INSERT INTO reviews (booking_id, user_id, pro_id, rating, body, hidden, created_at) VALUES ($1,$2,$3,$4,$5,FALSE,$6)",
                    b.id(), world.customers().get(b.customer()).id(), world.pros().get(b.pro()).id(), rating, body, ts(at)).update();
            c.reg("reviews", b.id());
        }
    }
}
