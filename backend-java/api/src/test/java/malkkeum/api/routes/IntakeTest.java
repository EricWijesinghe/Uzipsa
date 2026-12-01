package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import malkkeum.api.core.ApiError;
import malkkeum.api.security.Codec;
import malkkeum.api.uploads.Uploads;
import org.junit.jupiter.api.Test;

/** The intake link's pure rules (M2.2): token shape and hash, the edit gate, the field checks, notes, stage and the contract image link. */
class IntakeTest {
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 1);
    private static final Instant NOW = Instant.parse("2026-12-01T03:00:00Z");
    private static final String TOKEN = "A".repeat(43);

    private static Intake.Submit submit(String road, Double area, String house, String slot, LocalDate preferred, String pipa, Boolean agreed) {
        return new Intake.Submit(TOKEN, road, " 101동 1203호 ", "06236", "11680", "1168010100", area, house, slot, preferred, " 김지은 ", "지하 2층",
                "", "1234#", pipa, agreed, null, null);
    }

    private static Intake.Submit valid() { return submit(" 서울특별시 강남구 테헤란로 152 ", 33.25, "old", "morning", TODAY.plusDays(3), Intake.PIPA_VERSION, true); }

    private static String code(Runnable r) { return assertThrows(ApiError.class, r::run).code(); }

    @Test
    void tokensAreRandomUrlSafeAndOnlyTheirHashIsStored() {
        String a = Intake.newToken();
        assertTrue(Intake.wellFormed(a), a);
        assertNotEquals(a, Intake.newToken());
        assertEquals(64, Intake.hash(a).length());
        assertEquals(Codec.sha256Hex(Codec.utf8(a)), Intake.hash(a));
        // the 9073 check on intake_token_hash
        assertTrue(Intake.hash(a).matches("^[0-9a-f]{64}$"));
        for (String bad : new String[] {null, "", "A".repeat(42), "A".repeat(44), "A".repeat(42) + "/", "A".repeat(42) + "="}) {
            assertFalse(Intake.wellFormed(bad), String.valueOf(bad));
        }
    }

    @Test
    void gateOpensOnlyBeforeTeamAssignmentOnALiveLinkAndNotAfterTheVisitDay() {
        Instant live = NOW.plusSeconds(60);
        assertNull(Intake.closedReason(0, TODAY, live, NOW, TODAY));
        assertNull(Intake.closedReason(1, TODAY.plusDays(5), live, NOW, TODAY));
        assertEquals("intake_expired", Intake.closedReason(0, TODAY, null, NOW, TODAY), "revoked");
        assertEquals("intake_expired", Intake.closedReason(0, TODAY, NOW, NOW, TODAY), "expiry is exclusive");
        assertEquals("intake_expired", Intake.closedReason(2, TODAY, NOW.minusSeconds(1), NOW, TODAY), "expiry is reported first");
        assertEquals("intake_closed", Intake.closedReason(2, TODAY, live, NOW, TODAY), "team assigned");
        assertEquals("intake_closed", Intake.closedReason(3, TODAY, live, NOW, TODAY), "completed");
        assertEquals("intake_closed", Intake.closedReason(-1, TODAY, live, NOW, TODAY), "cancelled");
        assertEquals("intake_closed", Intake.closedReason(1, TODAY.minusDays(1), live, NOW, TODAY), "visit day passed");
    }

    @Test
    void checkTrimsKeepsAbsentAsNullAndBlankAsClear() {
        Intake.Checked c = Intake.check(valid(), TODAY);
        assertEquals("서울특별시 강남구 테헤란로 152", c.road());
        assertEquals("101동 1203호", c.detail());
        assertEquals(new BigDecimal("33.3"), c.area(), "one decimal, half up (NUMERIC(6,1))");
        assertEquals("김지은", c.depositor());
        assertEquals("", c.request(), "blank clears");
        assertEquals("1234#", c.entryCode());
        Intake.Checked bare = Intake.check(new Intake.Submit(TOKEN, "테헤란로 1", null, "", null, null, null, null, null, null, null, null, null, null,
                Intake.PIPA_VERSION, true, null, null), TODAY);
        assertNull(bare.detail());
        assertNull(bare.zip(), "empty code is absent");
        assertNull(bare.area());
        assertNull(bare.entryCode(), "absent keeps the stored door code");
    }

    @Test
    void checkRefusesEachBadFieldWithItsOwnCode() {
        assertEquals("pipa_consent_required", code(() -> Intake.check(submit("a", null, null, null, null, Intake.PIPA_VERSION, false), TODAY)));
        assertEquals("pipa_consent_required", code(() -> Intake.check(submit("a", null, null, null, null, Intake.PIPA_VERSION, null), TODAY)));
        assertEquals("pipa_consent_required", code(() -> Intake.check(submit("a", null, null, null, null, "2020-01-01", true), TODAY)), "an old notice");
        assertEquals("invalid_address", code(() -> Intake.check(submit("   ", null, null, null, null, Intake.PIPA_VERSION, true), TODAY)));
        assertEquals("invalid_address", code(() -> Intake.check(submit("가".repeat(Intake.MAX_ROAD + 1), null, null, null, null, Intake.PIPA_VERSION, true), TODAY)));
        assertEquals("invalid_address", code(() -> Intake.check(submit("a\u0000b", null, null, null, null, Intake.PIPA_VERSION, true), TODAY)));
        assertEquals("invalid_address", code(() -> Intake.check(new Intake.Submit(TOKEN, "a", null, "1234", null, null, null, null, null, null, null, null,
                null, null, Intake.PIPA_VERSION, true, null, null), TODAY)), "zip");
        assertEquals("invalid_address", code(() -> Intake.check(new Intake.Submit(TOKEN, "a", null, null, null, "11680", null, null, null, null, null, null,
                null, null, Intake.PIPA_VERSION, true, null, null), TODAY)), "legal dong code is 10 digits");
        assertEquals("invalid_area", code(() -> Intake.check(submit("a", 0.0, null, null, null, Intake.PIPA_VERSION, true), TODAY)));
        assertEquals("invalid_area", code(() -> Intake.check(submit("a", 1000.1, null, null, null, Intake.PIPA_VERSION, true), TODAY)));
        assertEquals("invalid_area", code(() -> Intake.check(submit("a", Double.NaN, null, null, null, Intake.PIPA_VERSION, true), TODAY)));
        assertEquals("invalid_house_state", code(() -> Intake.check(submit("a", null, "ruin", null, null, Intake.PIPA_VERSION, true), TODAY)));
        assertEquals("invalid_time_slot", code(() -> Intake.check(submit("a", null, null, "night", null, Intake.PIPA_VERSION, true), TODAY)));
        assertEquals("invalid_date", code(() -> Intake.check(submit("a", null, null, null, TODAY.minusDays(1), Intake.PIPA_VERSION, true), TODAY)));
        assertEquals("invalid_date", code(() -> Intake.check(submit("a", null, null, null, TODAY.plusDays(366), Intake.PIPA_VERSION, true), TODAY)));
        assertEquals("invalid_entry_code", code(() -> Intake.check(new Intake.Submit(TOKEN, "a", null, null, null, null, null, null, null, null, null, null,
                null, "1".repeat(Intake.MAX_CODE + 1), Intake.PIPA_VERSION, true, null, null), TODAY)));
        assertEquals("note_too_long", code(() -> Intake.check(new Intake.Submit(TOKEN, "a", null, null, null, null, null, null, null, null, null,
                "p".repeat(Intake.MAX_NOTE + 1), null, null, Intake.PIPA_VERSION, true, null, null), TODAY)));
        assertEquals(TODAY.plusDays(365), Intake.check(submit("a", null, null, null, TODAY.plusDays(365), Intake.PIPA_VERSION, true), TODAY).preferredDate());
    }

    @Test
    void aTypedNewRoadDropsTheCodesAndStaysUnverifiedUntilAJusoPick() {
        Intake.Checked typed = new Intake.Checked("새 주소 1", null, null, null, null, null, null, null, null, null, null, null, null);
        Intake.Checked same = new Intake.Checked("옛 주소 2", null, null, null, null, null, null, null, null, null, null, null, null);
        Intake.Checked picked = new Intake.Checked("새 주소 1", null, "06236", "11680", "1168010100", null, null, null, null, null, null, null, null);
        assertTrue(Intake.typedNewRoad("옛 주소 2", typed));
        assertTrue(Intake.addressUnverified("옛 주소 2", typed, false));
        assertFalse(Intake.typedNewRoad("옛 주소 2", same), "the stored road unchanged keeps its codes");
        assertFalse(Intake.addressUnverified("옛 주소 2", same, false));
        assertTrue(Intake.addressUnverified("옛 주소 2", same, true), "a later submit keeps the flag");
        assertFalse(Intake.typedNewRoad("옛 주소 2", picked));
        assertFalse(Intake.addressUnverified("옛 주소 2", picked, true), "a juso pick clears it");
        assertTrue(Intake.typedNewRoad(null, typed));
    }

    @Test
    void notesApplyParkingAndRequestAndNeverKeepADoorCode() {
        Map<String, Object> before = Map.of("entry", "9999", "parking", "old", "other", "keep");
        assertEquals(Map.of("parking", "B2"), Intake.notes(before, "B2", ""));
        assertEquals(Map.of("parking", "old", "other", "keep"), Intake.notes(before, null, null));
        assertEquals(Map.of("other", "벨 누르지 마세요"), Intake.notes(null, null, "벨 누르지 마세요"));
    }

    @Test
    void stageMovesToIntakeDoneOnlyOnceTheDepositIsIn() {
        assertEquals("intake_done", Intake.nextStage(null));
        assertEquals("received", Intake.nextStage("received"), "waiting for deposit stays visible");
        assertEquals("deposit_guided", Intake.nextStage("deposit_guided"));
        assertEquals("intake_done", Intake.nextStage("deposit_confirmed"));
        assertEquals("intake_done", Intake.nextStage("intake_done"));
        assertEquals("balance_requested", Intake.nextStage("balance_requested"));
    }

    @Test
    void contractImageIsASignedSameOriginLinkForImagesOnly() {
        byte[] key = Codec.unhex("07".repeat(32)).orElseThrow();
        long now = NOW.getEpochSecond();
        String url = Intake.contractImage(key, "ab12.png", now);
        long exp = Uploads.expiryBucket(now);
        assertEquals("/v1/files/ab12.png?exp=" + exp + "&sig=" + Uploads.sign(Uploads.urlKey(key), "ab12.png", exp), url);
        assertTrue(Uploads.verify(Uploads.urlKey(key), "ab12.png", exp, url.substring(url.indexOf("sig=") + 4), now));
        assertNull(Intake.contractImage(key, null, now));
        assertNull(Intake.contractImage(key, "../x.png", now));
        assertNull(Intake.contractImage(key, "contract.pdf", now), "uploads are images; a pdf is not served signed");
    }
}
