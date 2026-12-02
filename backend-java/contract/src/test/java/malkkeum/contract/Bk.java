package malkkeum.contract;

import static malkkeum.contract.Common.call;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.sql.Statement;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * The booking side of the Rust tests' {@code tests/common}: customer (sign-in, address in the test district, a saved
 * dev card), staff tokens, coupons, slot capacity and paid fixtures. {@link #reset()} also empties the booking tables.
 */
final class Bk {
    static final String DISTRICT = "11680";
    static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static final SecureRandom RANDOM = new SecureRandom();
    static final String BOOKING_TABLES = "bookings, chat_threads, chat_messages, addresses, coupons, waitlist_entries, cases, case_notes, quotes, payments, "
            + "reviews, payment_methods, slot_capacity, uploads, points_ledger, referrals, settlements, completion_reports, push_tokens, billing_issues, "
            + "identity_sessions, realtime_events, payouts, tax_invoice_requests, subscriptions, subscription_visits, pro_profiles, partner_quality";

    private Bk() {}

    static boolean enabled() { return Common.enabled() && System.getenv("CONTRACT_DATA_KEY") != null; }

    static void reset() {
        Common.reset();
        try (Statement st = Common.db().createStatement()) {
            st.execute("SET session_replication_role = replica");
            for (String t : BOOKING_TABLES.split(",")) st.execute("DELETE FROM " + t.strip());
            st.execute("SET session_replication_role = DEFAULT");
            st.execute("DELETE FROM settings WHERE key LIKE 'reg.%' OR key IN ('welcome_offer', 'welcome_pack', 'referral_offer', 'points_policy', 'cancel_policy')");
            // These booking cases were written for the consult-first flow; a new install pays at booking (consult_first
            // off by default), so the switch is written on here and the pay-now cases turn it off themselves.
            st.execute("INSERT INTO settings (key, value) VALUES ('reg.consult_first', 'true')");
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    static LocalDate todayKst() { return LocalDate.now(KST); }

    /** A weekday {@code days} out, so no peak surcharge moves the estimate. */
    static LocalDate weekdayIn(int days) {
        LocalDate d = todayKst().plusDays(days);
        while (d.getDayOfWeek() == DayOfWeek.SATURDAY || d.getDayOfWeek() == DayOfWeek.SUNDAY) d = d.plusDays(1);
        return d;
    }

    record Customer(String token, UUID user, UUID address, UUID card) {}

    /** Customer signed up by OTP, with an address in the test district and a saved card (dev billing key). */
    static Customer customer(Target app, String phone) {
        String[] login = Common.login(app, phone, "customer");
        UUID user = UUID.fromString(login[1]);
        Common.Res addr = call(app, "POST", "/v1/me/addresses", login[0], Map.of("kind", "home", "label", "집", "road_address", "서울특별시 강남구 테헤란로 1",
                "detail", "", "district_code", DISTRICT, "size_pyeong", 8));
        assertEquals(200, addr.status(), "address: " + addr);
        String key = "bk_test_" + user;
        UUID card = (UUID) Common.one("INSERT INTO payment_methods (user_id, provider, billing_key, billing_key_digest, display_name) VALUES ($1, 'pg', $2, $3, 'test card') RETURNING id",
                user, seal(key), "hmac:" + HexFormat.of().formatHex(hmac(hmac(dataKey(), "malkkeum/billing-key/v1".getBytes(StandardCharsets.UTF_8)), key.getBytes(StandardCharsets.UTF_8))));
        return new Customer(login[0], user, UUID.fromString(addr.str("id")), card);
    }

    static byte[] dataKey() { return HexFormat.of().parseHex(System.getenv("CONTRACT_DATA_KEY")); }

    static byte[] hmac(byte[] key, byte[] msg) {
        try {
            Mac m = Mac.getInstance("HmacSHA256");
            m.init(new SecretKeySpec(key, "HmacSHA256"));
            return m.doFinal(msg);
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** crypto::seal_billing_key's ciphertext: v1: + base64(nonce || AES-256-GCM(key, aad = column label)). */
    static String seal(String plaintext) {
        try {
            byte[] nonce = new byte[12];
            RANDOM.nextBytes(nonce);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(dataKey(), "AES"), new GCMParameterSpec(128, nonce));
            c.updateAAD("payment_methods.billing_key".getBytes(StandardCharsets.UTF_8));
            byte[] ct = c.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] out = new byte[12 + ct.length];
            System.arraycopy(nonce, 0, out, 0, 12);
            System.arraycopy(ct, 0, out, 12, ct.length);
            return "v1:" + Base64.getEncoder().encodeToString(out);
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    static String desk() { return (String) Common.staffToken("staff_consultant")[0]; }

    static String admin() { return (String) Common.staffToken("staff_admin")[0]; }

    static UUID coupon(UUID user, long amount) {
        return (UUID) Common.one("INSERT INTO coupons (user_id, name, amount, expires_at) VALUES ($1, 'manual', $2, now() + interval '30 days') RETURNING id", user, amount);
    }

    static UUID couponHolder(UUID id) { return (UUID) Common.one("SELECT used_booking_id FROM coupons WHERE id = $1", id); }

    static void capacity(int hour, int seats) {
        Common.exec("INSERT INTO slot_capacity (start_hour, capacity) VALUES ($1, $2) ON CONFLICT (start_hour) DO UPDATE SET capacity = EXCLUDED.capacity", (short) hour, seats);
    }

    static void setting(String key, String json) {
        Common.exec("INSERT INTO settings (key, value) VALUES ($1, $2::jsonb) ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value", "reg." + key, json);
    }

    /** (kind, amount, refunded, status) of every payment on the booking, oldest first. */
    static List<List<Object>> payments(UUID id) {
        return Common.rows("SELECT kind, amount, refunded_amount, status FROM payments WHERE booking_id = $1 ORDER BY created_at", id);
    }

    static List<String> systemCodes(UUID id) {
        List<String> out = new ArrayList<>();
        for (List<Object> r : Common.rows("""
                SELECT m.body->>'code' FROM chat_messages m JOIN chat_threads t ON t.id = m.thread_id
                 WHERE t.booking_id = $1 AND m.kind = 'system' ORDER BY m.created_at, m.id""", id)) out.add((String) r.get(0));
        return out;
    }

    /** A studio clean asked for {@code visit} at 9. */
    static Common.Res request(Target app, Customer c, LocalDate visit) {
        return call(app, "POST", "/v1/bookings", c.token(), Map.of("service_code", "studio", "address_id", c.address().toString(), "visit_date", visit.toString(),
                "start_hour", 9, "visit_notes", Map.of(), "payment_method_id", c.card().toString()));
    }

    static UUID requestId(Target app, Customer c, LocalDate visit) {
        Common.Res r = request(app, c, visit);
        assertEquals(200, r.status(), "request: " + r);
        return UUID.fromString(r.str("id"));
    }

    static Common.Res send(Target app, String desk, UUID id, Object body) {
        return call(app, "POST", "/v1/admin/bookings/" + id + "/send-quote", desk, body);
    }

    static Map<String, Object> slotBody(long price, LocalDate visit, int hour) {
        return Map.of("final_price", price, "visit_date", visit.toString(), "start_hour", hour);
    }

    static Common.Res sendOk(Target app, String desk, UUID id, long price, LocalDate visit, int hour) {
        Common.Res r = send(app, desk, id, slotBody(price, visit, hour));
        assertEquals(200, r.status(), "send-quote: " + r);
        return r;
    }

    static Common.Res booking(Target app, Customer c, UUID id) {
        Common.Res r = call(app, "GET", "/v1/bookings/" + id, c.token(), null);
        assertEquals(200, r.status(), r.toString());
        return r;
    }

    static Common.Res chooseCoupon(Target app, Customer c, UUID id, UUID coupon) {
        Map<String, Object> body = new java.util.HashMap<>();
        body.put("coupon_id", coupon == null ? null : coupon.toString());
        return call(app, "POST", "/v1/bookings/" + id + "/coupon", c.token(), body);
    }

    /** Marks a payment request paid as the deposit route does (status 1, a full payment on the dev card). */
    static void markPaid(UUID id) {
        Common.exec("UPDATE bookings SET status = 1, paid_amount = deposit, updated_at = now() WHERE id = $1", id);
        Common.exec("""
                INSERT INTO payments (booking_id, amount, kind, status, provider, provider_tx_id, idempotency_key)
                SELECT id, deposit, 'full', 'paid', 'tosspayments_billing', 'full-' || replace(gen_random_uuid()::text, '-', ''), id::text || ':full' FROM bookings WHERE id = $1""", id);
        Common.exec("UPDATE coupons c SET used_booking_id = b.id FROM bookings b WHERE b.id = $1 AND c.id = b.coupon_id", id);
    }

    /** A studio request priced at 45,000 (visit at 9), optionally with a coupon, then paid. */
    static UUID paidBooking(Target app, String desk, Customer c, LocalDate visit, UUID coupon) {
        UUID id = requestId(app, c, weekdayIn(5));
        sendOk(app, desk, id, 45_000, visit, 9);
        if (coupon != null) assertEquals(200, chooseCoupon(app, c, id, coupon).status());
        markPaid(id);
        return id;
    }
}
