package malkkeum.contract;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Base64;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Fixture for the partner, member, site, growth and tip suites: customers, partners with prefs and team, bookings in
 * every state the routes care about, uploads, a saved card and a review, all with fixed ids and timestamps, so two
 * seeds of the same day are row-for-row equal (the parity suite seeds once per server). What the Rust tests made with
 * POST /v1/bookings and the admin routes is written here in SQL.
 */
final class PartnerWorld {
    static final String DISTRICT = "11680";
    static final String PHOTO = "0123456789abcdef0123456789abcdef.jpg";
    static final String PHOTO_M = "fedcba9876543210fedcba9876543210.jpg";
    static final String PHOTO_U = "00112233445566778899aabbccddeeff.jpg";
    /**
     * The servers' DATA_KEY (CONTRACT_DATA_KEY), else the Rust test key ([7u8; 32]). A fixed key sealed codes that a
     * server on another key could not open (the entry-code case then failed on both servers).
     */
    static final byte[] DATA_KEY = dataKey();

    private static byte[] dataKey() {
        String hex = System.getenv("CONTRACT_DATA_KEY");
        if (hex != null && !hex.isBlank()) return java.util.HexFormat.of().parseHex(hex);
        byte[] k = new byte[32];
        java.util.Arrays.fill(k, (byte) 7);
        return k;
    }

    static final UUID U1 = id(1), U2 = id(2), U3 = id(3);
    static final UUID P1 = id(11), P2 = id(12), P3 = id(13);
    static final UUID T1 = id(21), M1 = id(22), M2 = id(23), T2 = id(24), T3 = id(25);
    static final UUID ADMIN = id(31), CONSULTANT = id(32);
    static final UUID B_OPEN = id(41), B_QUOTE = id(42), B_COUNTS = id(43), B_TODAY = id(44), B_TODAY2 = id(45), B_FUTURE = id(46),
            B_RESCHED = id(47), B_DONE = id(48), B_PAIDOUT = id(49), B_P3 = id(50), B_RESCHED2 = id(51), B_U2 = id(52);
    static final UUID CARD_OK = id(61), CARD_DECLINE = id(62), CARD_BAD = id(63);
    static final UUID THREAD_DONE = id(71);
    static final String REQUESTED_AT = "2026-01-02T03:04:05.000006Z";
    private static final String TS = "2026-01-01T00:00:00Z";

    private static final String TABLES = "points_ledger, booking_tips, payments, payment_methods, review_reports, reviews, referrals, coupons, "
            + "completion_reports, settlements, quotes, chat_messages, chat_threads, partner_quality, training_progress, training_modules, cases, "
            + "uploads, payout_accounts, bookings";

    private PartnerWorld() {}

    static UUID id(int n) { return UUID.fromString(String.format("00000000-0000-4000-8000-%012d", n)); }

    static LocalDate today() { return LocalDate.now(ZoneId.of("Asia/Seoul")); }

    /** Every table the suites write, emptied (append-only triggers skipped), then the auth tables. */
    static void reset() {
        try (Statement st = Common.db().createStatement()) {
            st.execute("SET session_replication_role = replica");
            for (String t : TABLES.split(",")) {
                String name = t.strip();
                st.execute("DELETE FROM " + name);
            }
            st.execute("DELETE FROM settings WHERE key IN ('welcome_offer', 'welcome_pack', 'referral_offer', 'points_policy', 'business', "
                    + "'reg.consult_first', 'reg.training_gate_enabled', 'reg.review_report_threshold', 'reg.quality_window_days', 'reg.quality_on_time_grace_min')");
            // The Rust tests run with consult-first off (common::app); the console switch says so whatever CONSULT_FIRST is.
            st.execute("INSERT INTO settings (key, value) VALUES ('reg.consult_first', 'false')");
            st.execute("UPDATE quality_settings SET warning_below = 75, pause_below = 60 WHERE id = 1");
            st.execute("SET session_replication_role = DEFAULT");
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        Common.reset();
    }

    /** AES-256-GCM "v1:" + base64(nonce ‖ ciphertext ‖ tag) under {@code aad}: crypto::encrypt. */
    static String seal(String aad, String plain) {
        try {
            byte[] nonce = new byte[12];
            new SecureRandom().nextBytes(nonce);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(DATA_KEY, "AES"), new GCMParameterSpec(128, nonce));
            c.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
            byte[] ct = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] out = new byte[12 + ct.length];
            System.arraycopy(nonce, 0, out, 0, 12);
            System.arraycopy(ct, 0, out, 12, ct.length);
            return "v1:" + Base64.getEncoder().encodeToString(out);
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String addr(String road) {
        return "{\"kind\":\"home\",\"label\":\"집\",\"road_address\":\"" + road + "\",\"detail\":\"101호\",\"district_code\":\"" + DISTRICT + "\",\"size_pyeong\":8}";
    }

    /** Inserts one booking. {@code status}: 0 consultation, 1 confirmed, 2 team assigned, 3 completed, -1 cancelled. */
    static void booking(UUID id, String number, UUID user, String service, LocalDate visit, int hour, int status, UUID pro, UUID assignee,
            Long listPrice, Long finalPrice, long paid, String answers, String unitCounts, String reschedule) {
        Common.exec("INSERT INTO bookings (id, number, user_id, service_code, address, district_code, visit_date, start_hour, minutes, status, answers, estimate, "
                + "final_price, list_price, paid_amount, balance_paid, pro_id, assignee_id, visit_notes, household, reschedule, unit_counts, created_at, updated_at) "
                + "VALUES ($1, $2, $3, $4, $5::jsonb, $6, $7, $8, 60, $9, $10::jsonb, $11, $12, $13, $14, $15, $16, $17, '{\"parking\":\"B1\"}'::jsonb, '{}'::jsonb, "
                + "$18::jsonb, $19::smallint[], $20::timestamptz, $21::timestamptz)",
                id, number, user, service, addr("서울특별시 강남구 테헤란로 1"), DISTRICT, visit, (short) hour, (short) status, answers,
                answers == null ? null : 120_000L, finalPrice, listPrice, paid, answers == null, pro, assignee, reschedule, unitCounts,
                java.sql.Timestamp.from(java.time.Instant.parse(TS).plusSeconds(id.getLeastSignificantBits() & 0xffff)),
                java.sql.Timestamp.from(java.time.Instant.parse(TS)));
    }

    static void seed() {
        LocalDate today = today();
        // Customers (U1 has a fixed referral code and a saved card; U3 is a friend with no bookings).
        Common.exec("INSERT INTO users (id, phone, name, locale, referral_code) VALUES ($1, '01011110001', '김지은', 'ko', 'ABCDEF')", U1);
        Common.exec("INSERT INTO users (id, phone, name, locale) VALUES ($1, '01011110002', '이민수', 'en')", U2);
        Common.exec("INSERT INTO users (id, phone, name, locale) VALUES ($1, '01011110003', '박서준', 'ko')", U3);
        // Partners: P1 verified with phone and team (owner T1, active M1, pending M2); P2 verified without phone; P3 verified.
        Common.exec("INSERT INTO pros (id, phone, name, team_name, status, fee_bps, locale) VALUES ($1, '01022220001', '최파트너', '반짝팀', 'verified', 2000, 'ko')", P1);
        Common.exec("INSERT INTO pros (id, phone, name, team_name, status, fee_bps, locale) VALUES ($1, NULL, '정소셜', '', 'verified', 2000, 'en')", P2);
        Common.exec("INSERT INTO pros (id, phone, name, team_name, status, fee_bps, locale) VALUES ($1, '01022220003', '한경쟁', '경쟁팀', 'verified', 1500, 'ko')", P3);
        for (UUID p : new UUID[] {P1, P2, P3}) {
            Common.exec("INSERT INTO partner_prefs (pro_id, services, districts, weekdays, day_parts) VALUES ($1, ARRAY['studio','window'], ARRAY['" + DISTRICT
                    + "'], ARRAY[0,1,2,3,4,5,6]::smallint[], ARRAY['morning','afternoon'])", p);
        }
        Common.exec("INSERT INTO team_members (id, pro_id, name, phone, role, invite_status, created_at) VALUES ($1, $2, '최파트너', '01022220001', 'owner', 'active', '2026-01-01T00:00:00Z')", T1, P1);
        Common.exec("INSERT INTO team_members (id, pro_id, name, phone, role, invite_status, created_at) VALUES ($1, $2, '김팀원', '01033330001', 'member', 'active', '2026-01-01T00:00:01Z')", M1, P1);
        Common.exec("INSERT INTO team_members (id, pro_id, name, phone, role, invite_status, created_at) VALUES ($1, $2, '박대기', '01033330002', 'member', 'pending_approval', '2026-01-01T00:00:02Z')", M2, P1);
        Common.exec("INSERT INTO team_members (id, pro_id, name, phone, role, invite_status, created_at) VALUES ($1, $2, '정소셜', '', 'owner', 'active', '2026-01-01T00:00:00Z')", T2, P2);
        Common.exec("INSERT INTO team_members (id, pro_id, name, phone, role, invite_status, created_at) VALUES ($1, $2, '한경쟁', '01022220003', 'owner', 'active', '2026-01-01T00:00:00Z')", T3, P3);
        // Staff.
        Common.exec("INSERT INTO staff (id, email, name, password_hash, role) VALUES ($1, 'admin@partner.test', 'admin', 'x', 'admin')", ADMIN);
        Common.exec("INSERT INTO staff (id, email, name, password_hash, role) VALUES ($1, 'consultant@partner.test', 'consultant', 'x', 'consultant')", CONSULTANT);
        // Bookings. Today's visits start at 23:00 so no no-show scan reaches them while a suite runs.
        booking(B_OPEN, "B-OPEN", U1, "studio", today.plusDays(3), 9, 1, null, null, 50_000L, null, 50_000, null, null, null);
        booking(B_QUOTE, "B-QUOTE", U2, "studio", today.plusDays(4), 9, 0, null, null, null, null, 0,
                "{\"building\":\"apartment\",\"rooms\":2}", null, null);
        booking(B_COUNTS, "B-COUNTS", U1, "window", today.plusDays(5), 13, 1, null, null, 70_000L, null, 70_000, null, "{2,1,0}", null);
        booking(B_TODAY, "B-TODAY", U1, "studio", today, 22, 2, P1, M1, 60_000L, 60_000L, 60_000, null, null, null);
        booking(B_TODAY2, "B-TODAY2", U2, "studio", today, 23, 2, P1, T1, 55_000L, null, 55_000, null, null, null);
        booking(B_FUTURE, "B-FUTURE", U1, "studio", today.plusDays(2), 9, 2, P1, T1, 50_000L, null, 50_000, null, null, null);
        booking(B_RESCHED, "B-RESCHED", U1, "studio", today.plusDays(6), 9, 2, P1, T1, 50_000L, null, 50_000, null, null,
                "{\"to_date\":\"" + today.plusDays(7) + "\",\"to_hour\":13,\"requested_at\":\"" + REQUESTED_AT + "\"}");
        booking(B_RESCHED2, "B-RESCHED2", U2, "studio", today.plusDays(8), 9, 2, P1, T1, 50_000L, null, 50_000, null, null,
                "{\"to_date\":\"" + today.plusDays(9) + "\",\"to_hour\":13,\"requested_at\":\"" + REQUESTED_AT + "\"}");
        booking(B_DONE, "B-DONE", U1, "studio", today.minusDays(1), 9, 3, P1, T1, 50_000L, 50_000L, 50_000, null, null, null);
        booking(B_PAIDOUT, "B-PAIDOUT", U1, "studio", today.minusDays(2), 9, 3, P1, T1, 50_000L, 50_000L, 50_000, null, null, null);
        booking(B_P3, "B-P3", U2, "studio", today.plusDays(3), 11, 2, P3, T3, 50_000L, null, 50_000, null, null, null);
        booking(B_U2, "B-U2", U2, "studio", today.minusDays(3), 9, 3, P1, T1, 40_000L, 40_000L, 40_000, null, null, null);
        Common.exec("UPDATE bookings SET access_code_enc = $1, team_memo = '주차 B1' WHERE id = $2", seal("bookings.access_code_enc", "1234#"), B_TODAY);
        Common.exec("UPDATE bookings SET access_code_enc = $1 WHERE id = $2", seal("bookings.access_code_enc", "9999*"), B_FUTURE);
        Common.exec("INSERT INTO chat_threads (id, audience, user_id, booking_id, topic, last_message_at) VALUES ($1, 'customer', $2, $3, 'studio', '2026-01-01T00:00:00Z')",
                THREAD_DONE, U1, B_RESCHED);
        // Settlements and reviews.
        Common.exec("INSERT INTO settlements (id, pro_id, booking_id, gross, fee, net, payout_date, state, created_at) VALUES ($1, $2, $3, 50000, 10000, 40000, $4, 'pending', '2026-01-01T00:00:10Z')",
                id(81), P1, B_DONE, today.plusDays(5));
        exec("SET session_replication_role = replica");
        Common.exec("INSERT INTO settlements (id, pro_id, booking_id, gross, fee, net, payout_date, state, created_at, payout_id) VALUES ($1, $2, $3, 50000, 10000, 40000, $4, 'pending', '2026-01-01T00:00:20Z', $5)",
                id(82), P1, B_PAIDOUT, today.plusDays(5), id(99));
        exec("SET session_replication_role = DEFAULT");
        Common.exec("INSERT INTO settlements (id, pro_id, booking_id, gross, fee, net, payout_date, state, created_at, paid_at) VALUES ($1, $2, $3, 40000, 8000, 32000, $4, 'paid', '2026-01-01T00:00:30Z', '2026-01-01T00:00:31Z')",
                id(83), P1, B_U2, today.minusDays(1));
        Common.exec("INSERT INTO reviews (booking_id, user_id, pro_id, rating, body, created_at, photos) VALUES ($1, $2, $3, 5, '정말 깨끗해요 010-1234-5678', '2026-01-01T01:00:00Z', '[]'::jsonb)",
                B_DONE, U1, P1);
        Common.exec("INSERT INTO reviews (booking_id, user_id, pro_id, rating, body, created_at, photos) VALUES ($1, $2, $3, 3, '보통이에요', '2026-01-01T02:00:00Z', '[]'::jsonb)",
                B_U2, U2, P1);
        // Uploads: the owner's and the member's photos, and the customer's.
        Common.exec("INSERT INTO uploads (owner_role, owner_id, file, bytes) VALUES ('pro', $1, $2, 1)", P1, PHOTO);
        Common.exec("INSERT INTO uploads (owner_role, owner_id, file, bytes) VALUES ('member', $1, $2, 1)", M1, PHOTO_M);
        Common.exec("INSERT INTO uploads (owner_role, owner_id, file, bytes) VALUES ('customer', $1, $2, 1)", U1, PHOTO_U);
        // Saved cards: a dev billing key, the dev decline key and one that does not open.
        Common.exec("INSERT INTO payment_methods (id, user_id, provider, billing_key, display_name, gateway, customer_key) VALUES ($1, $2, 'tosspayments', $3, 'card', 'tosspayments', 'ck')",
                CARD_OK, U1, seal("payment_methods.billing_key", "bk_test_u1"));
        Common.exec("INSERT INTO payment_methods (id, user_id, provider, billing_key, display_name, gateway, customer_key) VALUES ($1, $2, 'tosspayments', $3, 'card', 'tosspayments', 'ck')",
                CARD_DECLINE, U1, seal("payment_methods.billing_key", "fake_decline"));
        Common.exec("INSERT INTO payment_methods (id, user_id, provider, billing_key, display_name, gateway, customer_key) VALUES ($1, $2, 'tosspayments', 'plain-key', 'card', 'tosspayments', 'ck')",
                CARD_BAD, U1);
        // Quality: P3 paused.
        Common.exec("INSERT INTO partner_quality (pro_id, score, status, inputs) VALUES ($1, 50, 'paused', $2::jsonb)", P3,
                "{\"rating_sum\":6,\"rating_count\":2,\"jobs_assigned\":4,\"jobs_completed\":2,\"checkins\":2,\"checkins_on_time\":1,\"cancellations_or_no_shows\":1,\"complaints\":1}");
    }

    private static void exec(String sql) {
        try (Statement st = Common.db().createStatement()) {
            st.execute(sql);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    static String token(UUID id, String role) { return Common.issueAccess(id, role, 0); }
}
