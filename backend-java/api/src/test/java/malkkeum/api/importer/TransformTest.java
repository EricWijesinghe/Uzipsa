package malkkeum.api.importer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import malkkeum.api.security.Codec;
import org.junit.jupiter.api.Test;

/** The source-to-booking mapping on synthetic rows (no real data). */
class TransformTest {
    /** A synthetic 256-bit key, base64 (tests only). */
    static final String KEY_B64 = Codec.b64(Codec.sha256(Codec.utf8("uzipsa import test key")));

    /** CLEANUS EncryptorImpl's format, for fixtures: v<version>: + base64(IV || ciphertext+tag). */
    static String encryptCleanus(String plain, String keyB64, int version) {
        try {
            byte[] iv = Codec.random(12);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(Codec.unb64(keyB64).orElseThrow(), "AES"), new GCMParameterSpec(128, iv));
            byte[] ct = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] all = new byte[iv.length + ct.length];
            System.arraycopy(iv, 0, all, 0, iv.length);
            System.arraycopy(ct, 0, all, iv.length, ct.length);
            return (version == 1 ? "" : "v" + version + ":") + Codec.b64(all);
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void cleanusPhonesDecryptWithTheOperatorKeyOnly() {
        Map<Integer, byte[]> keys = Transform.parseKeys("2=" + KEY_B64);
        assertEquals(Optional.of("010-1234-5678"), Transform.decryptCleanus(encryptCleanus("010-1234-5678", KEY_B64, 2), keys));
        assertEquals(Optional.empty(), Transform.decryptCleanus(encryptCleanus("010-1234-5678", KEY_B64, 1), keys), "no key for version 1");
        assertEquals(Optional.of("01099998888"), Transform.decryptCleanus(encryptCleanus("01099998888", KEY_B64, 1), Transform.parseKeys(KEY_B64)));
        String other = Codec.b64(Codec.sha256(Codec.utf8("another key")));
        assertEquals(Optional.empty(), Transform.decryptCleanus(encryptCleanus("01012345678", other, 2), keys), "wrong key fails the GCM tag");
        assertEquals(Optional.empty(), Transform.decryptCleanus("not-base64!", keys));
        assertEquals(Optional.empty(), Transform.decryptCleanus(encryptCleanus("01012345678", KEY_B64, 2), Map.of()));
        assertTrue(Transform.parseKeys("2=short").isEmpty());
        assertTrue(Transform.parseKeys("").isEmpty());
    }

    @Test
    void cleanusStatusFollowsThePlanTable() {
        String[] names = {"RECEIVED", "DEPOSIT_GUIDED", "DEPOSIT_CONFIRMED", "INTAKE_DONE", "ASSIGNED", "BALANCE_REQUESTED", "CLOSED", "CANCELED"};
        short[] want = {0, 0, 1, 1, 2, 2, 3, -1};
        for (int i = 0; i < names.length; i++) assertEquals(Optional.of(want[i]), Transform.cleanusStatus(names[i]), names[i]);
        assertEquals(Optional.empty(), Transform.cleanusStatus("DONE"));
    }

    private static Map<String, Object> brainRow() {
        Map<String, Object> r = new HashMap<>();
        r.put("phone_number", "+82 10-2222-3333");
        r.put("estimate_amount", 300_000L);
        r.put("reservation_fee", 50_000L);
        r.put("rest_fee", 250_000L);
        r.put("additional_fee", 10_000L);
        r.put("clean_date", "2026-10-05");
        r.put("clean_time", "AFTERNOON");
        r.put("created_at", "2026-09-20T10:00");
        r.put("order_number", "S-OLD1");
        return r;
    }

    @Test
    void brainFlagsMapToStatusAndOnlyPaidMoneyCounts() {
        Map<String, Object> r = brainRow();
        Transform.Booking b = Transform.brain(r).booking();
        assertEquals("01022223333", b.phone(), "+82 numbers become the domestic form the users table stores");
        assertEquals(0, b.status());
        assertEquals("received", b.stage(), "never filled, no deposit");
        assertEquals(0, b.paidAmount());
        assertEquals(13, b.startHour());
        assertEquals(310_000L, b.finalPrice());
        r.put("reservation_fee_paid", true);
        assertEquals(1, Transform.brain(r).booking().status());
        assertEquals(50_000, Transform.brain(r).booking().paidAmount());
        r.put("assigned_team_leader_id", 7L);
        assertEquals(2, Transform.brain(r).booking().status());
        r.put("rest_fee_paid", true);
        Transform.Booking done = Transform.brain(r).booking();
        assertEquals(3, done.status());
        assertEquals(310_000, done.paidAmount());
        assertTrue(done.balancePaid());
        r.put("deleted_at", "2026-10-01T09:00");
        assertEquals("brain_flags:deleted_but_balance_paid", Transform.brain(r).unmapped(), "a deleted order with its balance paid is not guessed");
        r.put("rest_fee_paid", false);
        assertEquals(-1, Transform.brain(r).booking().status());
        r.put("settlement_status", "weird");
        assertEquals("settlement_status:weird", Transform.brain(r).unmapped());
        r.put("settlement_status", "paid");
        r.put("phone_number", "02-123-4567");
        assertEquals("phone_invalid", Transform.brain(r).drop());
    }

    @Test
    void everyBrainFlagCombinationIsInTheTable() {
        int unmapped = 0;
        for (int d = 0; d < 2; d++) for (char settle : "psoc".toCharArray()) for (int rest = 0; rest < 2; rest++) for (int leader = 0; leader < 2; leader++)
            for (int filled = 0; filled < 2; filled++) for (int fee = 0; fee < 2; fee++) {
                String key = "" + d + settle + rest + leader + filled + fee;
                Transform.BrainRule rule = Transform.BRAIN_FLAGS.stream().filter(x -> x.matches(key)).findFirst().orElseThrow(() -> new AssertionError(key));
                boolean paidThenDeleted = d == 1 && (settle == 's' || settle == 'o' || rest == 1);
                assertEquals(paidThenDeleted, rule.unmapped() != null, key);
                if (rule.unmapped() != null) {
                    unmapped++;
                    continue;
                }
                int want = d == 1 ? -1 : settle == 's' || settle == 'o' || rest == 1 ? 3 : leader == 1 ? 2 : filled == 1 || fee == 1 ? 1 : 0;
                assertEquals(want, (int) rule.status(), key);
            }
        assertEquals(48, unmapped, "deleted and settled (32) or deleted with the balance paid (16)");
        Map<String, Object> r = brainRow();
        r.put("settlement_status", "office_paid");
        assertEquals("settled_balance_not_marked", Transform.brainRule(r).orElseThrow().flag());
        assertEquals(3, Transform.brain(r).booking().status());
        assertFalse(Transform.brain(r).booking().balancePaid());
        r.put("settlement_status", "CANCELLED");
        r.put("is_completed", true);
        assertEquals("intake_done", Transform.brain(r).booking().stage());
        r.put("rest_fee_paid", true);
        assertEquals("completed_without_leader", Transform.brainRule(r).orElseThrow().flag());
        r.put("settlement_status", "paid");
        r.put("deleted_at", "2026-10-01T09:00");
        assertEquals("brain_flags:deleted_but_settled", Transform.brain(r).unmapped());
        r.put("settlement_status", "nope");
        assertTrue(Transform.brainRule(r).isEmpty());
    }

    private static BrainImport.Band band(long min, long max, long price) { return new BrainImport.Band(min, max, price); }

    @Test
    void brainPriceBandsBecomeTiersOrFailTheDryRun() {
        BrainImport.Tiers t = BrainImport.tiers(List.of(band(30, 60, 13000), band(0, 20, 15000), band(20, 30, 14000)));
        assertNull(t.fail());
        assertEquals(15000, t.perPyeong(), "the row price is the lowest band's");
        assertEquals(3, t.tiers().size());
        assertEquals(19L, t.tiers().get(0)[0], "brain's upper bound is exclusive, ours inclusive");
        assertEquals("1.000000", t.tiers().get(0)[1]);
        assertEquals(29L, t.tiers().get(1)[0]);
        assertEquals("0.933333", t.tiers().get(1)[1]);
        assertNull(t.tiers().get(2)[0], "the top band is open");
        assertEquals("0.866667", t.tiers().get(2)[1]);
        for (Object[] tier : t.tiers()) {
            long back = new java.math.BigDecimal(15000).multiply(new java.math.BigDecimal((String) tier[1])).setScale(0, java.math.RoundingMode.HALF_UP).longValueExact();
            assertTrue(back == 15000 || back == 14000 || back == 13000, "each band gives back its price to the won");
        }
        BrainImport.Tiers one = BrainImport.tiers(List.of(band(10, 40, 20000)));
        assertEquals(1, one.tiers().size());
        assertNull(one.tiers().get(0)[0]);
        assertEquals("price_bands_gap", BrainImport.tiers(List.of(band(0, 20, 15000), band(21, 30, 14000))).fail());
        assertEquals("price_bands_overlap", BrainImport.tiers(List.of(band(0, 20, 15000), band(19, 30, 14000))).fail());
        assertEquals("price_bands_overlap", BrainImport.tiers(List.of(band(0, 20, 15000), band(0, 20, 14000))).fail(), "the same band twice");
        assertEquals("price_band_too_small", BrainImport.tiers(List.of(band(0, 1, 15000), band(1, 30, 14000))).fail(), "max_pyeong 0 is not a band");
        assertEquals("price_band_invalid", BrainImport.tiers(List.of(band(0, 20, 15000), band(20, 30, 0))).fail());
        assertEquals("price_band_invalid", BrainImport.tiers(List.of(band(0, 20, 0))).fail());
        assertEquals("price_band_invalid", BrainImport.tiers(List.of(band(20, 20, 15000))).fail());
        assertEquals("price_band_inexact", BrainImport.tiers(List.of(band(0, 20, 3_000_000), band(20, 30, 1_000_001))).fail(),
                "six decimals are exact to the won only for row prices under 1,000,000");
        assertNull(BrainImport.tiers(List.of(band(0, 20, 999_999), band(20, 30, 1))).fail());
        assertEquals("price_bands_empty", BrainImport.tiers(List.of()).fail());
        assertTrue(BrainImport.whole(20L) && BrainImport.whole("20.0") && BrainImport.whole(null));
        assertFalse(BrainImport.whole("20.5"), "a half pyeong is not cut silently");
    }

    @Test
    void brainServiceFolderAndLedgerRules() {
        assertEquals("move_in", BrainImport.service("입주청소", 1, "아파트", 1));
        assertEquals("move_in_villa", BrainImport.service("입주청소", 1, "빌라", 2));
        assertEquals("c7_s9", BrainImport.service("특수", 7, "창고", 9));
        assertTrue(BrainImport.codedById("특수", "아파트"));
        assertFalse(BrainImport.codedById("거주청소", "오피스텔"));
        assertEquals(Optional.of("20261005_시험시_시험로_1"), BrainImport.folder(java.time.LocalDate.of(2026, 10, 5), "  시험시  시험로 1 "));
        assertEquals(Optional.of("20261005_가나다"), BrainImport.folder(java.time.LocalDate.of(2026, 10, 5), "가<나>:다?"));
        assertEquals(BrainImport.FOLDER_MAX, BrainImport.folder(java.time.LocalDate.of(2026, 10, 5), "가".repeat(80)).orElseThrow().length());
        assertEquals(Optional.empty(), BrainImport.folder(java.time.LocalDate.of(2026, 10, 5), " "));
        assertEquals(-20_000, BrainImport.signed("WITHDRAWAL", "20000"));
        assertEquals(120_000, BrainImport.signed("deposit", 120_000L));
        assertEquals(-5_000, BrainImport.signed("adjustment", "-5000"));
    }

    @Test
    void cleanusMoneyAndDatesFollowTheStatus() {
        Map<String, Object> r = new HashMap<>();
        r.put("status", "DEPOSIT_CONFIRMED");
        r.put("quote_amount", 400_000L);
        r.put("deposit_amount", 100_000L);
        r.put("extra_amount", 20_000L);
        r.put("created_at", "2026-11-01T08:30:00");
        r.put("order_no", "11-ABC");
        r.put("uuid", "00000000-0000-0000-0000-000000000001");
        Transform.Booking b = Transform.cleanus(r, "01044445555").booking();
        assertEquals(100_000, b.paidAmount());
        assertTrue(b.dateDefaulted(), "no scheduled date yet: the order date stands in and the report flags it");
        assertEquals(2, b.aliases().size());
        r.put("status", "CLOSED");
        assertEquals(420_000, Transform.cleanus(r, "01044445555").booking().paidAmount());
        assertNull(Transform.cleanus(r, "0212345678").booking());
        assertEquals("scheduled_time:evening", Transform.cleanus(Map.of("status", "CLOSED", "scheduled_time", "EVENING"), "01044445555").unmapped());
    }

    @Test
    void maskKeepsOnlyTheEnds() {
        assertEquals("010****5678", Transform.maskPhone("01012345678"));
        assertEquals("010***5678", Transform.maskPhone("0101235678"));
    }

    @Test
    void accountNumbersNeverLeaveWhole() {
        assertEquals("입금 계좌 ***-******-**-3333 시험상호", Transform.maskAccounts("입금 계좌 999-111111-22-3333 시험상호"));
        assertEquals("************3333", Transform.maskAccounts("9991111122223333"));
        assertEquals("*** ****** 3333", Transform.maskAccounts("999 111111 3333"));
        String plain = "예약금 100000원, 2026-10-20 오전, 문의 02-123-4567";
        assertEquals(plain, Transform.maskAccounts(plain), "amounts, dates and short numbers stay");
        assertNull(Transform.maskAccounts(null));
        Map<String, Object> snap = Transform.accountSnapshot("deposit_guide", "004", "999-111111-22-3333", "시험상호");
        assertEquals("3333", snap.get("account_last4"));
        assertEquals("004", snap.get("bank_code"));
        assertEquals("시험상호", snap.get("holder_name"));
        assertFalse(snap.containsKey("account_number"));
        assertFalse(snap.toString().contains("111111"));
        assertNull(Transform.accountSnapshot("intake_request", null, null, null).get("account_last4"));
        Map<String, Object> r = new HashMap<>(Map.of("status", "RECEIVED", "created_at", "2026-11-01T08:30", "staff_note", "환불 계좌 999-111111-22-3333"));
        String memo = Transform.cleanus(r, "01044445555").booking().memo();
        assertTrue(memo.contains("***-******-**-3333") && !memo.contains("111111"), memo);
    }

    @Test
    void everyCleanusTimeAndTextKindMaps() {
        String[][] cases = {{"MORNING", "morning", "9"}, {"AFTERNOON", "afternoon", "13"}, {"BETWEEN", "between", "9"}, {"ANY", "any", "9"}};
        for (String[] c : cases) {
            Transform.Result res = Transform.cleanus(Map.of("status", "RECEIVED", "scheduled_time", c[0], "created_at", "2026-11-01T08:30"), "01044445555");
            assertNull(res.unmapped(), c[0]);
            assertEquals(c[1], res.booking().timeSlot());
            assertEquals(Short.parseShort(c[2]), res.booking().startHour());
        }
        Transform.Booking none = Transform.cleanus(Map.of("status", "RECEIVED", "created_at", "2026-11-01T08:30"), "01044445555").booking();
        assertNull(none.timeSlot());
        assertEquals(9, none.startHour());
        String[][] kinds = {{"DEPOSIT_GUIDE", "deposit_guide"}, {"INTAKE_REQUEST", "intake_request"}, {"BALANCE_REQUEST", "balance_request"},
                {"VISIT_GUIDE", "visit_guide"}, {"BANK", "bank_guide"}};
        for (String[] k : kinds) assertEquals(Optional.of(k[1]), Transform.messageKind(k[0]));
        assertEquals(Optional.empty(), Transform.messageKind("PROMO"));
    }

    @Test
    void signsWithoutNoticeGetTheFixedText() {
        assertEquals(Transform.SIGN_NOTICE_MISSING, Transform.signNotice(null), "pre-V27 sign");
        assertEquals(Transform.SIGN_NOTICE_MISSING, Transform.signNotice("  "));
        assertEquals("작업 확인 고지", Transform.signNotice("작업 확인 고지"));
    }

    @Test
    void cleanusBookingCarriesTheOfficeColumns() {
        Map<String, Object> r = new HashMap<>();
        r.put("status", "BALANCE_REQUESTED");
        r.put("created_at", "2026-11-01T08:30");
        r.put("extra_amount", 30_000L);
        r.put("depositor_name", "시험입금");
        r.put("legal_dong_code", "1111010100");
        r.put("contract_agreed_at", "2026-11-02T10:00");
        r.put("contract_agreed_title", "시험 계약서");
        r.put("intake_submitted_at", "2026-11-02T10:05");
        r.put("balance_requested_at", "2026-11-09T17:00");
        Transform.Booking b = Transform.cleanus(r, "01044445555").booking();
        assertEquals("balance_requested", b.stage());
        assertEquals(30_000L, b.extra());
        assertEquals("시험입금", b.depositorName());
        assertEquals("1111010100", b.legalDongCode());
        assertEquals(LocalDateTime.parse("2026-11-02T10:05"), b.intakeSubmittedAt());
        assertEquals(LocalDateTime.parse("2026-11-09T17:00"), b.balanceRequestedAt());
        assertEquals(LocalDateTime.parse("2026-11-02T10:00"), b.contractAgreedAt());
        assertEquals("시험 계약서", ((Map<?, ?>) b.contractSnapshot().get("contract")).get("title"));
        assertEquals("2026-11-02T10:00+09:00", b.contractSnapshot().get("contract_agreed_at"));
        assertNull(b.balanceCollect(), "only a closed order says who collected the balance");
        r.put("legal_dong_code", "11110");
        assertNull(Transform.cleanus(r, "01044445555").booking().legalDongCode(), "not a 10-digit legal-dong code");
        r.put("status", "CLOSED");
        assertNull(Transform.cleanus(r, "01044445555").booking().stage());
        assertEquals("office", Transform.cleanus(r, "01044445555").booking().balanceCollect(), "an old CLOSED order without settle_kind was the office's");
        r.put("settle_kind", "LEADER");
        assertEquals("leader", Transform.cleanus(r, "01044445555").booking().balanceCollect());
        r.put("settle_kind", "TEAM");
        assertEquals("settle_kind:team", Transform.cleanus(r, "01044445555").unmapped());
    }

    @Test
    void cleanusTagsKeepTheirGroupColourAndVisibility() {
        Map<String, Object> g = new HashMap<>(Map.of("name", "브랜드", "color", "PURPLE", "multi_select", true, "representative", 0L, "show_manager", 1L,
                "show_leader", false, "show_customer", true, "sort_order", 2L));
        Map<String, Object> v = new HashMap<>(Map.of("name", "시험브랜드", "sort_order", 3L));
        Transform.Tag t = Transform.cleanusTag(g, v).orElseThrow();
        assertEquals(new Transform.Tag("브랜드", "시험브랜드", "#AF52DE", true, false, List.of("admin", "staff"), true, true, 2003), t);
        g.remove("color");
        assertEquals("#8E8E93", Transform.cleanusTag(g, v).orElseThrow().color());
        v.put("deleted_at", "2026-10-01T09:00");
        assertFalse(Transform.cleanusTag(g, v).orElseThrow().active());
        g.put("color", "MAUVE");
        assertEquals(Optional.empty(), Transform.cleanusTag(g, v), "an unknown colour key blocks instead of guessing");
    }

    @Test
    void onlyActiveLeadersBecomeCrewProsWithTheirAlias() {
        Map<Integer, byte[]> keys = Transform.parseKeys("2=" + KEY_B64);
        Map<String, Object> m = new HashMap<>(Map.of("uuid", "00000000-0000-4000-8000-0000000000e1", "status", "ACTIVE"));
        Map<String, Object> u = new HashMap<>(Map.of("name", " 시험팀장 ", "phone", encryptCleanus("010-0000-2222", KEY_B64, 2), "status", "ACTIVE",
                "preferred_language", "EN"));
        assertEquals(new Transform.Pro("01000002222", "시험팀장", "verified", "en", "00000000-0000-4000-8000-0000000000e1"),
                Transform.cleanusLeader(m, u, List.of("LEADER", "STAFF"), keys).pro(), "a leader who also works in the office is still a leader");
        assertEquals("office_member_invite_by_hand", Transform.cleanusLeader(m, u, List.of("OWNER"), keys).drop());
        assertEquals("phone_needs_key", Transform.cleanusLeader(m, u, List.of("LEADER"), Map.of()).drop());
        assertEquals("member_role:WORKER", Transform.cleanusLeader(m, u, List.of("WORKER"), keys).unmapped(), "an unknown role blocks");
        u.put("preferred_language", "vi");
        u.put("status", "SUSPENDED");
        Transform.Pro p = Transform.cleanusLeader(m, u, List.of("LEADER"), keys).pro();
        assertEquals("suspended", p.status());
        assertEquals("ko", p.locale());
        u.put("status", "WITHDRAWN");
        assertEquals("user_withdrawn", Transform.cleanusLeader(m, u, List.of("LEADER"), keys).drop());
        u.put("status", "ACTIVE");
        u.put("phone", encryptCleanus("02-123-4567", KEY_B64, 2));
        assertEquals("phone_invalid", Transform.cleanusLeader(m, u, List.of("LEADER"), keys).drop(), "a landline cannot take a sign-in code");
        assertEquals("user_missing", Transform.cleanusLeader(m, null, List.of("LEADER"), keys).drop());
        m.put("status", "CLOSED");
        assertEquals("member_closed", Transform.cleanusLeader(m, u, List.of("LEADER"), keys).drop());
    }

    @Test
    void brandComesFromTheBrandGroupAndOpenOrdersAreKnown() {
        assertEquals("가브랜드", Transform.brand(List.of(List.of("청소종류", "입주"), List.of("브랜드", "나브랜드"), List.of(" 브랜드", "가브랜드"))));
        assertNull(Transform.brand(List.of(List.of("청소종류", "입주"))));
        assertTrue(Transform.open("ASSIGNED"));
        assertTrue(Transform.open("RECEIVED"));
        assertFalse(Transform.open("CLOSED"));
        assertFalse(Transform.open("CANCELED"));
    }
    @Test
    void counselorCallsMapWithoutGuessing() {
        assertEquals(Optional.of("answered"), CounselorImport.callStatus("ANSWERED"));
        assertEquals(Optional.of("missed"), CounselorImport.callStatus("MISSED"));
        assertEquals(Optional.of("unknown"), CounselorImport.callStatus("RINGING"), "a call still ringing in a frozen dump is over");
        assertEquals(Optional.of("unknown"), CounselorImport.callStatus("UNKNOWN"));
        assertEquals(Optional.empty(), CounselorImport.callStatus("ON_HOLD"));
        assertEquals(Optional.of("manual"), CounselorImport.how("MANUAL"));
        assertEquals(Optional.of(""), CounselorImport.how(null));
        assertEquals(Optional.empty(), CounselorImport.how("ROBOT"));
    }

    @Test
    void counselorAdjustmentsAndRecordingNames() {
        assertEquals(Optional.of("condition:occupied"), CounselorImport.adjustment("CONDITION", "OCCUPIED"));
        assertEquals(Optional.of("condition:new"), CounselorImport.adjustment("CONDITION", "NEW_BUILD"));
        assertEquals(Optional.of("housing:detached"), CounselorImport.adjustment("HOUSING_TYPE", "DETACHED_HOUSE"));
        assertEquals(Optional.empty(), CounselorImport.adjustment("HOUSING_TYPE", "CASTLE"));
        assertEquals(Optional.empty(), CounselorImport.adjustment("SEASON", "NEW_BUILD"));
        assertEquals(Optional.of("20261001-0900.wav"), CounselorImport.recordingName("C:\\rec\\20261001-0900.wav"));
        assertEquals(Optional.of("a.wav"), CounselorImport.recordingName("D:/x/a.wav"));
        assertEquals(Optional.of("b.wav"), CounselorImport.recordingName("b.wav"));
        assertEquals(Optional.empty(), CounselorImport.recordingName("C:/rec/"));
        assertEquals(Optional.empty(), CounselorImport.recordingName("C:/rec/what?.wav"));
        assertEquals(Optional.empty(), CounselorImport.recordingName("x".repeat(201)));
    }

    private static Map<String, Object> band(long id, Long max, String mult, long sort) {
        Map<String, Object> m = new HashMap<>();
        m.put("id", id);
        m.put("max_pyeong", max);
        m.put("multiplier", mult);
        m.put("sort_order", sort);
        return m;
    }

    @Test
    void counselorPriceBandsKeepTheirMeaning() {
        List<Object[]> t = CounselorImport.tiers(List.of(band(2, null, "1.1", 2), band(1, 20L, "1", 1))).orElseThrow();
        assertEquals(2, t.size());
        assertEquals(20L, t.get(0)[0], "in the counselor's order");
        assertNull(t.get(1)[0]);
        assertEquals("1.1", t.get(1)[1]);
        assertEquals(0, CounselorImport.tiers(List.of()).orElseThrow().size());
        assertTrue(CounselorImport.tiers(List.of(band(1, 30L, "1", 1), band(2, 20L, "1.1", 2))).isEmpty(), "falling bounds would price differently");
        assertTrue(CounselorImport.tiers(List.of(band(1, null, "1", 1), band(2, 20L, "1.1", 2))).isEmpty(), "only the last band may be open");
        assertTrue(CounselorImport.tiers(List.of(band(1, 20L, "1", 1), band(2, 20L, "1.1", 2))).isEmpty(), "two bands, one bound");
        assertTrue(CounselorImport.tiers(List.of(band(1, 20L, "0", 1))).isEmpty());
    }

    @Test
    void counselorStatementsAreFixedAndNumbered() {
        for (CounselorImport.Target t : CounselorImport.Target.values()) {
            for (String sql : List.of(t.insertSql(), t.updateSql(), t.logBeforeSql(), t.deleteSql(), t.restoreSql(), t.heldSql())) {
                assertFalse(sql.contains("?"), t + ": " + sql);
                assertTrue(malkkeum.api.core.Sql.rewrite(sql).order().length > 0, t + ": " + sql);
            }
            long params = t.cols.stream().filter(c -> c.sql().contains("?")).count();
            int[] order = malkkeum.api.core.Sql.rewrite(t.updateSql()).order();
            assertEquals(params + 1, java.util.Arrays.stream(order).max().orElseThrow(), t + " update takes its values then the id");
            assertTrue(t.restoreSql().contains(t.updated == null ? t.restoreCols() : t.updated), t.toString());
        }
        assertEquals(Optional.of(CounselorImport.Target.MEMOS), CounselorImport.Target.of("call_memos"));
        assertEquals(Optional.empty(), CounselorImport.Target.of("bookings"), "booking tables keep their own undo");
    }
}
