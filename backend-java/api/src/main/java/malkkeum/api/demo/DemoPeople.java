package malkkeum.api.demo;

import static malkkeum.api.demo.Demo.ts;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import malkkeum.api.core.Json;
import malkkeum.api.core.Sql;
import malkkeum.api.routes.Seo;
import malkkeum.api.security.Codec;
import malkkeum.api.security.Crypto;
import malkkeum.api.security.Passwords;

/**
 * People and accounts: customers with addresses, cards, coupons and sign-in identities; partners with teams,
 * preferences and payout accounts; two demo staff; sign-in records. rust: demo/people.rs.
 */
final class DemoPeople {
    static final int CUSTOMER_COUNT = 40;
    private static final int IDENTITY_COUNT = 15;
    private static final int OTP_COUNT = 12;
    private static final long DEMO_COUPON_DAYS = 30;
    private static final String[] SURNAMES = {"김", "이", "박", "최", "정", "강", "조", "윤", "장", "임", "한", "오", "서", "신", "권", "황", "안", "송", "전", "홍"};
    private static final String[] GIVEN = {"민준", "서연", "지호", "수빈", "현우", "지민", "예린", "도윤", "하은", "준서", "유진", "승민", "소연", "재원", "채원", "태윤",
        "다은", "성호", "미래", "우진", "지우", "시우", "가은", "동현"};
    private static final String[] ROADS = {"테헤란로", "반포대로", "올림픽로", "마포대로", "양재대로", "강변북로", "언주로", "도산대로", "월드컵북로", "동작대로"};
    private static final String[] DETAILS = {"101동 1204호", "102동 805호", "3층 302호", "빌라 2층", "오피스텔 1502호", "가든하우스 1층"};
    /** Service codes from the default catalogue. */
    static final String[] SERVICE_CODES = {"studio", "kitchen", "bathroom", "mattress", "aircon", "sofa", "move_out", "move_in"};
    private record ProSpec(String leader, String team, String status, long feeBps, boolean deleted) {}
    private static final ProSpec[] PROS = {
        new ProSpec("김태현", "우리집케어 강남팀", "verified", 2000, false), new ProSpec("박소영", "햇살청소 송파팀", "verified", 2000, false),
        new ProSpec("이준호", "깔끔홈 마포점", "verified", 1800, false), new ProSpec("최유나", "반짝이네 서초팀", "verified", 2000, false),
        new ProSpec("정민석", "정성가득 용산팀", "verified", 2000, false), new ProSpec("강하린", "맑음크루 성동팀", "verified", 2000, false),
        new ProSpec("조성민", "새벽청소단 강동팀", "verified", 2000, false), new ProSpec("윤서준", "꼼꼼이 관악팀", "verified", 1800, false),
        new ProSpec("장미소", "쾌적홈 노원팀", "pending", 2000, false), new ProSpec("임재민", "가족청소 양천팀", "pending", 2000, false),
        new ProSpec("한지은", "하루청소 은평점", "suspended", 2000, false), new ProSpec("오세훈", "포근홈 동작팀", "verified", 2000, true)};
    /** Pros that have extra team members (indices into PROS). */
    private static final List<Integer> TEAMS = List.of(0, 1, 3);
    /** Pro account whose payout account is still waiting for bank verification. */
    private static final int UNVERIFIED_PAYOUT = 6;
    private static final int SECRET_BYTES = 32;

    private DemoPeople() {}

    record Address(UUID id, String kind, String label, String road, String detail, String district, short size) {}

    static final class Coupon {
        final UUID id;
        final long amount;
        final String service;
        final Instant issued;
        final Instant expires;
        boolean used;

        Coupon(UUID id, long amount, String service, Instant issued, Instant expires, boolean used) {
            this.id = id;
            this.amount = amount;
            this.service = service;
            this.issued = issued;
            this.expires = expires;
            this.used = used;
        }
    }

    record Customer(UUID id, Instant created, List<Address> addresses, List<Coupon> coupons) {}

    record Pro(UUID id, String team, boolean verified, boolean deleted, long feeBps, List<String> services, List<String> districts, List<UUID> assignees) {}

    record World(List<Customer> customers, List<Pro> pros, UUID admin, UUID consultant) {}

    static World run(Demo.Ctx c) {
        List<Customer> customers = customers(c);
        List<Pro> pros = pros(c);
        UUID[] staff = staff(c);
        signInRecords(c, customers, pros);
        return new World(customers, pros, staff[0], staff[1]);
    }

    private static String districtName(String code) {
        return Arrays.stream(Seo.seoulDistricts()).filter(d -> d[0].equals(code)).map(d -> d[1]).findFirst().orElse("");
    }

    /** Demo customer phones are 0100000NNNN (normalised digits, as the API stores them). */
    static String customerPhone(int i) { return String.format("0100000%04d", i + 1); }

    private static List<Customer> customers(Demo.Ctx c) {
        List<Customer> out = new ArrayList<>();
        for (int i = 0; i < CUSTOMER_COUNT; i++) {
            UUID id = c.id();
            String name = c.pick(SURNAMES) + c.pick(GIVEN);
            // 120-170 days back: older than every visit we generate, so bookings never precede sign-up.
            Instant created = c.agoDays(120, 170);
            String locale = (i % 10 == 7 || i % 10 == 9) ? "en" : "ko";
            String email = c.chance(0.7) ? String.format("user%03d@demo.invalid", i + 1) : null;
            Instant verifiedAt = c.chance(0.6) ? created.plus(1, ChronoUnit.DAYS) : null;
            Sql.on(c.tx, """
                    INSERT INTO users (id, phone, name, email, locale, welcome_issued, created_at, identity_verified_at)
                                 VALUES ($1,$2,$3,$4,$5,TRUE,$6,$7)""", id, customerPhone(i), name, email, locale, ts(created), ts(verifiedAt)).update();
            c.reg("users", id);
            List<Address> addresses = addresses(c, id, created);
            card(c, id, created);
            List<Coupon> coupons = coupons(c, id, created, i == 0);
            out.add(new Customer(id, created, addresses, coupons));
        }
        identities(c, out);
        return out;
    }

    private static List<Address> addresses(Demo.Ctx c, UUID user, Instant created) {
        List<Address> out = new ArrayList<>();
        int count = c.chance(0.3) ? 2 : 1;
        for (int n = 0; n < count; n++) {
            UUID id = c.id();
            String kind = n == 0 ? "home" : "office";
            String label = n == 0 ? "집" : "회사";
            String code = c.pick(Seo.seoulDistricts())[0];
            String roadName = c.pick(ROADS);
            long number = c.range(1, 200);
            String road = "서울특별시 " + districtName(code) + " " + roadName + " " + number;
            String detail = c.pick(DETAILS);
            short size = (short) c.range(8, 45);
            Sql.on(c.tx, """
                    INSERT INTO addresses (id, user_id, kind, label, road_address, detail, district_code, size_pyeong, created_at)
                                 VALUES ($1,$2,$3,$4,$5,$6,$7,$8,$9)""", id, user, kind, label, road, detail, code, size, ts(created)).update();
            c.reg("addresses", id);
            out.add(new Address(id, kind, label, road, detail, code, size));
        }
        return out;
    }

    /** One card for everyone; some customers also have a Kakao Pay method. */
    private static void card(Demo.Ctx c, UUID user, Instant created) {
        UUID id = c.id();
        Crypto.SealedBillingKey k = Crypto.sealBillingKey(c.dataKey, "demo_bk_" + c.hex(12));
        Sql.on(c.tx, "INSERT INTO payment_methods (id, user_id, provider, billing_key, billing_key_digest, display_name, created_at, gateway) VALUES ($1,$2,'card',$3,$4,'데모 카드 1234',$5,'tosspayments')",
                id, user, k.sealed(), k.digest(), ts(created)).update();
        c.reg("payment_methods", id);
        if (c.chance(0.4)) {
            UUID extra = c.id();
            Crypto.SealedBillingKey k2 = Crypto.sealBillingKey(c.dataKey, "demo_bk_" + c.hex(12));
            Sql.on(c.tx, "INSERT INTO payment_methods (id, user_id, provider, billing_key, billing_key_digest, display_name, created_at, gateway) VALUES ($1,$2,'kakaopay',$3,$4,'데모 카카오페이',$5,'tosspayments')",
                    extra, user, k2.sealed(), k2.digest(), ts(created)).update();
            c.reg("payment_methods", extra);
        }
    }

    /**
     * Welcome coupon issued at sign-up, an autumn campaign coupon for some customers, and for the demo sign-in customer a
     * coupon valid for 30 days from load time.
     */
    private static List<Coupon> coupons(Demo.Ctx c, UUID user, Instant created, boolean demoLogin) {
        record Row(Coupon coupon, String name, String campaign) {}
        List<Row> out = new ArrayList<>();
        out.add(new Row(new Coupon(c.id(), 15_000, null, created, created.plus(14, ChronoUnit.DAYS), false), "첫 청소 15,000원 웰컴쿠폰", "welcome"));
        if (c.chance(0.3)) {
            Instant expires = c.chance(0.5) ? c.now.plus(10, ChronoUnit.DAYS) : c.now.minus(2, ChronoUnit.DAYS);
            out.add(new Row(new Coupon(c.id(), 3_000, null, expires.minus(30, ChronoUnit.DAYS), expires, false), "가을 감사 쿠폰 3천원", "autumn-2026"));
        }
        if (demoLogin) {
            // used: true only stops the booking generator from spending it; the stored coupon is unused.
            out.add(new Row(new Coupon(c.id(), 10_000, null, c.now, c.now.plus(DEMO_COUPON_DAYS, ChronoUnit.DAYS), true), "웰컴 쿠폰 · 전 서비스", "welcome"));
        }
        List<Coupon> rows = new ArrayList<>();
        for (Row r : out) {
            Sql.on(c.tx, "INSERT INTO coupons (id, user_id, name, amount, service_code, campaign, issued_at, expires_at) VALUES ($1,$2,$3,$4,$5,$6,$7,$8)",
                    r.coupon().id, user, r.name(), r.coupon().amount, r.coupon().service, r.campaign(), ts(r.coupon().issued), ts(r.coupon().expires)).update();
            c.reg("coupons", r.coupon().id);
            rows.add(r.coupon());
        }
        return rows;
    }

    /** Social sign-in for a few customers. */
    private static void identities(Demo.Ctx c, List<Customer> customers) {
        String[] providers = {"kakao", "naver", "google", "apple"};
        for (int i = 0; i < Math.min(IDENTITY_COUNT, customers.size()); i++) {
            Customer cust = customers.get(i);
            UUID id = c.id();
            String provider = providers[i % providers.length];
            Sql.on(c.tx, "INSERT INTO user_identities (id, provider, provider_user_id, role, subject_id, email, created_at) VALUES ($1,$2,$3,'customer',$4,NULL,$5)",
                    id, provider, String.format("demo_%s_%04d", provider, i + 1), cust.id(), ts(cust.created())).update();
            c.reg("user_identities", id);
        }
    }

    private static List<Pro> pros(Demo.Ctx c) {
        List<Pro> out = new ArrayList<>();
        for (int i = 0; i < PROS.length; i++) {
            ProSpec spec = PROS[i];
            UUID id = c.id();
            Instant created = c.agoDays(120, 190);
            String phone = spec.deleted() ? null : String.format("0100001%04d", i + 1);
            // A self-deleted account keeps its row for settlement history; personal fields are wiped.
            String name = spec.deleted() ? "" : spec.leader();
            String teamName = spec.deleted() ? "" : spec.team();
            Instant deletedAt = spec.deleted() ? c.now.minus(9, ChronoUnit.DAYS) : null;
            Sql.on(c.tx, """
                    INSERT INTO pros (id, phone, name, team_name, status, fee_bps, locale, created_at, deleted_at)
                                 VALUES ($1,$2,$3,$4,$5,$6,'ko',$7,$8)""", id, phone, name, teamName, spec.status(), (int) spec.feeBps(), ts(created), ts(deletedAt))
                    .update();
            c.reg("pros", id);
            UUID owner = c.id();
            Sql.on(c.tx, "INSERT INTO team_members (id, pro_id, name, phone, role, invite_status, created_at) VALUES ($1,$2,$3,$4,'owner','active',$5)",
                    owner, id, name, phone == null ? "" : phone, ts(created)).update();
            c.reg("team_members", owner);
            List<UUID> assignees = new ArrayList<>(List.of(owner));
            if (TEAMS.contains(i)) {
                String[] members = {"정다운", "백하준"};
                for (int n = 0; n < members.length; n++) {
                    UUID mid = c.id();
                    String mphone = String.format("0100002%04d", i * 10 + n + 1);
                    String invite = n == 0 ? "active" : "pending_approval";
                    Instant lastLogin = n == 0 ? c.now.minus(3, ChronoUnit.DAYS) : null;
                    Sql.on(c.tx, "INSERT INTO team_members (id, pro_id, name, phone, role, invite_status, created_at, last_login_at) VALUES ($1,$2,$3,$4,'member',$5,$6,$7)",
                            mid, id, members[n], mphone, invite, ts(created.plus(2, ChronoUnit.DAYS)), ts(lastLogin)).update();
                    c.reg("team_members", mid);
                    if (n == 0) assignees.add(mid);
                }
            }
            boolean verified = spec.status().equals("verified");
            List<String> services = pickSubset(c, Arrays.asList(SERVICE_CODES), 5, 8);
            List<String> districts = pickSubset(c, Arrays.stream(Seo.seoulDistricts()).map(d -> d[0]).toList(), 8, 25);
            prefs(c, id, services, districts);
            if (verified && !spec.deleted()) payout(c, id, name, i, created);
            out.add(new Pro(id, teamName, verified, spec.deleted(), spec.feeBps(), services, districts, assignees));
        }
        return out;
    }

    private static List<String> pickSubset(Demo.Ctx c, List<String> all, int lo, int hi) {
        List<String> items = new ArrayList<>(all);
        c.rng.shuffle(items);
        int n = (int) c.range(lo, hi);
        return List.copyOf(items.subList(0, Math.min(n, items.size())));
    }

    private static void prefs(Demo.Ctx c, UUID pro, List<String> services, List<String> districts) {
        short[] weekdays = c.chance(0.5) ? new short[] {0, 1, 2, 3, 4} : new short[] {0, 1, 2, 3, 4, 5, 6};
        String[] dayParts = {"morning", "afternoon"};
        String[] daysOff = c.chance(0.5)
                ? new String[] {LocalDate.ofInstant(c.now.plus(c.range(2, 13), ChronoUnit.DAYS), Demo.KST).toString()}
                : new String[0];
        // days_off binds as text and is cast: JDBC has no date[] parameter type (sqlx binds Vec<NaiveDate> as date[]).
        Sql.on(c.tx, "INSERT INTO partner_prefs (pro_id, services, districts, weekdays, day_parts, days_off) VALUES ($1,$2,$3,$4,$5,$6::date[])",
                pro, services.toArray(String[]::new), districts.toArray(String[]::new), weekdays, dayParts, daysOff).update();
        c.reg("partner_prefs", pro);
    }

    /** Bank details are encrypted with the real DATA_KEY so a payout run can decrypt them. The number is fake. */
    private static void payout(Demo.Ctx c, UUID pro, String holder, int index, Instant created) {
        String enc = Crypto.encrypt(c.dataKey, Crypto.Aad.PAYOUT_ACCOUNT, "데모-110-000-1234-5678");
        Instant verifiedAt = index != UNVERIFIED_PAYOUT ? created.plus(3, ChronoUnit.DAYS) : null;
        Sql.on(c.tx, "INSERT INTO payout_accounts (pro_id, bank, account_enc, account_last4, holder, verified_at) VALUES ($1,'데모은행',$2,'5678',$3,$4)",
                pro, enc, holder, ts(verifiedAt)).update();
        c.reg("payout_accounts", pro);
    }

    private static UUID[] staff(Demo.Ctx c) {
        String[][] rows = {{"demo.admin@demo.invalid", "샘플 관리자", "admin"}, {"demo.consultant@demo.invalid", "샘플 상담사", "consultant"}};
        UUID[] ids = new UUID[2];
        for (int i = 0; i < rows.length; i++) {
            // OS randomness and an inactive row: nobody can sign in as demo staff. Clear deletes the row.
            String hash = Passwords.hashPassword(Codec.hex(Codec.random(SECRET_BYTES)));
            UUID id = c.id();
            Sql.on(c.tx, "INSERT INTO staff (id, email, name, password_hash, role, active, created_at) VALUES ($1,$2,$3,$4,$5,FALSE,$6)",
                    id, rows[i][0], rows[i][1], hash, rows[i][2], ts(c.now.minus(100, ChronoUnit.DAYS))).update();
            c.reg("staff", id);
            ids[i] = id;
        }
        return ids;
    }

    /** Refresh tokens (random hashes, unusable) and expired OTP codes, so the sign-in tables look lived in. */
    private static void signInRecords(Demo.Ctx c, List<Customer> customers, List<Pro> pros) {
        List<Map.Entry<UUID, String>> subjects = new ArrayList<>();
        customers.stream().limit(8).forEach(x -> subjects.add(Map.entry(x.id(), "customer")));
        pros.stream().filter(p -> p.verified() && !p.deleted()).limit(3).forEach(p -> subjects.add(Map.entry(p.id(), "pro")));
        for (int n = 0; n < subjects.size(); n++) {
            String hash = c.hex(32);
            Instant revoked = n % 3 == 0 ? c.now.minus(5, ChronoUnit.DAYS) : null;
            Sql.on(c.tx, "INSERT INTO refresh_tokens (token_hash, subject, role, expires_at, revoked_at, family_id) VALUES ($1,$2,$3,$4,$5,$6)",
                    hash, subjects.get(n).getKey(), subjects.get(n).getValue(), ts(c.now.plus(30, ChronoUnit.DAYS)), ts(revoked),
                    malkkeum.api.core.RequestId.uuidV7()).update();
            c.reg("refresh_tokens", hash);
        }
        for (int i = 0; i < Math.min(OTP_COUNT, customers.size()); i++) {
            UUID id = c.id();
            Instant created = c.now.minus(2 + i, ChronoUnit.DAYS);
            String codeHash = c.hex(32);
            int attempts = (int) c.range(0, 3);
            Sql.on(c.tx, "INSERT INTO otp_codes (id, phone, code_hash, attempts, expires_at, created_at) VALUES ($1,$2,$3,$4,$5,$6)",
                    id, customerPhone(i), codeHash, attempts, ts(created.plus(3, ChronoUnit.MINUTES)), ts(created)).update();
            c.reg("otp_codes", id);
        }
    }

    /** JSON of a stored address snapshot (bookings.address), as booking_core writes it. */
    static Map<String, Object> addressSnapshot(Address a) {
        return Json.obj("kind", a.kind(), "label", a.label(), "road_address", a.road(), "detail", a.detail(), "size_pyeong", (long) a.size());
    }
}
