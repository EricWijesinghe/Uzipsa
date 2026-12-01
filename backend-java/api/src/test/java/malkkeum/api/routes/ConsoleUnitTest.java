package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.integrations.Integrations.LockState;
import malkkeum.domain.Won;
import malkkeum.domain.catalog.Catalog;
import malkkeum.domain.catalog.Catalog.Pricing;
import malkkeum.domain.catalog.Catalog.UnitOption;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * Ports of the unit tests in routes/setup.rs (console part), setup/operator.rs, setup/brand.rs (clean_extra,
 * png_size), routes/admin_content.rs, routes/audit.rs, routes/pro_verification.rs and config.rs::clean_config.
 */
class ConsoleUnitTest {
    private static final String BASE = "http://127.0.0.1:8080";
    private static final String PNG = "/files/0123456789abcdef0123456789abcdef.png";

    private static Object j(String json) { return SerdeJson.parse(json.replace('\'', '"')); }

    private static String err(Runnable r) { return assertThrows(ApiError.class, r::run).code(); }

    // ------------------------------------------------------------------ setup.rs

    @Test
    @SuppressWarnings("unchecked")
    void anOlderConsoleSaveKeepsTheRebrandFieldsItDoesNotKnow() {
        Object stored = j("{'name':'a','short_name':'s','brand_assets':{'icon_512':'/files/x.png'},'fill_color':'#00BCD4','company':{'ceo':'c','privacy_email':'p@x.kr'}}");
        Map<String, Object> out = BusinessProfile.keepAbsent(stored, j("{'name':'b','company':{'ceo':'d'}}"), (Map<String, Object>) j("{'name':'b','company':{'ceo':'d'}}"));
        assertEquals("s", out.get("short_name"));
        assertEquals("#00BCD4", out.get("fill_color"));
        assertEquals("/files/x.png", ((Map<String, Object>) out.get("brand_assets")).get("icon_512"));
        assertEquals(j("{'ceo':'d','privacy_email':'p@x.kr'}"), out.get("company"));
        assertEquals("b", out.get("name"));
        Object sent = j("{'name':'b','short_name':'','brand_assets':null,'fill_color':'','company':{'privacy_email':''}}");
        Map<String, Object> cleared = BusinessProfile.keepAbsent(stored, sent, (Map<String, Object>) j("{'name':'b','company':{}}"));
        assertFalse(cleared.containsKey("short_name") || cleared.containsKey("brand_assets") || cleared.containsKey("fill_color"), "sent empty clears");
        assertEquals(j("{}"), cleared.get("company"));
    }

    @Test
    void onlyTheOwnerTestsALockedOrOpenCard() {
        UUID me = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        Function<UUID, LockState> open = by -> new LockState.Unlocked(Instant.now(), by);
        assertTrue(SetupCards.mayTest(new LockState.Unsaved(), me, false), "a card never saved");
        assertTrue(SetupCards.mayTest(new LockState.Locked(), me, true));
        assertFalse(SetupCards.mayTest(new LockState.Locked(), me, false));
        assertTrue(SetupCards.mayTest(open.apply(me), me, true));
        assertFalse(SetupCards.mayTest(open.apply(other), me, true), "another owner's window");
        assertFalse(SetupCards.mayTest(open.apply(me), me, false));
    }

    @Test
    @SuppressWarnings("unchecked")
    void businessProfileIsValidatedAndTrimmed() {
        Map<String, Object> v = BusinessProfile.cleanBusiness(BASE, j("{'name':'  다해 ','primary_color':'#3b5bfd','logo_url':'" + PNG
                + "','company':{'ceo':'홍길동','hosting_provider':' 예시호스팅(주) ','unknown':'x'},'evil':1}"));
        assertEquals("다해", v.get("name"));
        assertEquals("#3B5BFD", v.get("primary_color"));
        assertFalse(v.containsKey("fill_color"), "unset: the apps fill with the primary colour");
        Map<String, Object> company = (Map<String, Object>) v.get("company");
        assertEquals("홍길동", company.get("ceo"));
        assertEquals("예시호스팅(주)", company.get("hosting_provider"));
        assertFalse(company.containsKey("unknown"));
        assertFalse(v.containsKey("evil"));
        assertEquals(PNG, v.get("logo_url"));
    }

    @Test
    void businessProfileRejectsBadValues() {
        Function<String, String> e = json -> err(() -> BusinessProfile.cleanBusiness(BASE, j(json)));
        assertEquals("missing_field", e.apply("{}"));
        assertEquals("invalid_color", e.apply("{'name':'a','primary_color':'blue'}"));
        assertEquals("invalid_color", e.apply("{'name':'a','fill_color':'#00BCD'}"));
        assertEquals("invalid_color", e.apply("{'name':'a','fill_color':'red;}'}"));
        assertEquals("invalid_logo", e.apply("{'name':'a','logo_url':'javascript:alert(1)'}"));
        assertEquals("invalid_logo", e.apply("{'name':'a','logo_url':'/files/../etc/passwd'}"));
        assertEquals("field_too_long", e.apply("{'name':'" + "x".repeat(201) + "'}"));
        assertEquals("invalid_link", e.apply("{'name':'a','play_store_url':'http://x'}"));
        assertEquals("invalid_version", e.apply("{'name':'a','app_versions':{'customer':{'min_app_version':'1.0'}}}"));
        assertEquals("invalid_token", e.apply("{'name':'a','google_site_verification':'bad token'}"));
        assertEquals("invalid_input", e.apply("{'name':'a','app_versions':[]}"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void appVersionsAreKeptPerApp() {
        Map<String, Object> v = BusinessProfile.cleanBusiness(BASE,
                j("{'name':'a','app_versions':{'customer':{'min_app_version':' 1.0.0 ','latest_app_version':'1.2.0'},'partner':{}}}"));
        Map<String, Object> apps = (Map<String, Object>) v.get("app_versions");
        assertEquals(j("{'min_app_version':'1.0.0','latest_app_version':'1.2.0'}"), apps.get("customer"));
        assertFalse(apps.containsKey("partner"));
        assertTrue(BusinessProfile.isAppVersion("10.0.12") && !BusinessProfile.isAppVersion("1.0.0-beta") && !BusinessProfile.isAppVersion("1..0"));
    }

    @Test
    void onlyTheUpdateFloorStoreLinksAndVerificationAreTheDevelopers() {
        Object stored = j("{'name':'a','app_store_url':'https://apps.example/1','app_versions':{'customer':{'min_app_version':'1.0.0','latest_app_version':'1.1.0'}}}");
        java.util.function.Function<String, Boolean> dev = json -> BusinessProfile.changesDeveloperField(stored,
                BusinessProfile.cleanBusiness(BASE, j(json)));
        assertFalse(dev.apply("{'name':'b','app_store_url':'https://apps.example/1','app_versions':{'customer':{'min_app_version':'1.0.0','latest_app_version':'1.3.0'}}}"),
                "name and the latest version stay with admins");
        assertTrue(dev.apply("{'name':'a','app_store_url':'https://apps.example/1','app_versions':{'customer':{'min_app_version':'99.0.0'}}}"), "update floor");
        assertTrue(dev.apply("{'name':'a','app_store_url':'https://evil.example/','app_versions':{'customer':{'min_app_version':'1.0.0'}}}"), "store link");
        assertTrue(dev.apply("{'name':'a','app_versions':{'customer':{'min_app_version':'1.0.0'}}}"), "a cleared store link");
        assertTrue(dev.apply("{'name':'a','app_store_url':'https://apps.example/1','google_site_verification':'abc','app_versions':{'customer':{'min_app_version':'1.0.0'}}}"),
                "site verification");
        assertTrue(dev.apply("{'name':'a','app_store_url':'https://apps.example/1','app_versions':{'partner':{'min_app_version':'2.0.0'},'customer':{'min_app_version':'1.0.0'}}}"),
                "partner update floor");
    }

    @Test
    void providerStatusMapsToWizardResult() {
        assertArrayEquals(new Object[] {true, "connected"}, SetupCards.checkResult(404, 404));
        assertArrayEquals(new Object[] {false, "invalid_key"}, SetupCards.checkResult(401, 200));
        assertArrayEquals(new Object[] {false, "provider_error"}, SetupCards.checkResult(502, 200));
    }

    @Test
    void deadTextsAreResentOnlyWhenAskedAndTheSolapiCheckPassed() {
        Map<String, Object> passed = Map.of("ok", true, "code", "connected");
        Map<String, Object> failed = Map.of("ok", false, "code", "ip_not_allowed");
        assertTrue(SetupCards.mayRetry(new SetupCards.TestBody(true), passed, true));
        assertFalse(SetupCards.mayRetry(new SetupCards.TestBody(true), failed, true));
        assertFalse(SetupCards.mayRetry(new SetupCards.TestBody(false), passed, true));
        assertFalse(SetupCards.mayRetry(new SetupCards.TestBody(null), passed, true));
        assertFalse(SetupCards.mayRetry(null, passed, true));
        assertFalse(SetupCards.mayRetry(new SetupCards.TestBody(true), passed, false), "only the owner resends");
    }

    @Test
    void unlockFailuresAreRecordedWithTheirReason() {
        assertEquals("not_owner", SetupCards.unlockFailureReason(ApiError.forbidden()));
        assertEquals("stepup_required", SetupCards.unlockFailureReason(ApiError.stepUpRequired()));
        assertEquals("nothing_saved", SetupCards.unlockFailureReason(ApiError.conflict("nothing_saved")));
        assertEquals("rate_limited", SetupCards.unlockFailureReason(ApiError.rateLimited()));
        assertEquals("unauthorized", SetupCards.unlockFailureReason(ApiError.unauthorized()));
        assertEquals("error", SetupCards.unlockFailureReason(ApiError.internal("x", null)));
    }

    @Test
    void rfc3339KeepsTheOffsetForm() {
        assertEquals("2026-05-01T10:00:00.123456+00:00", SetupCards.rfc3339(Instant.parse("2026-05-01T10:00:00.123456Z")));
        assertEquals("2026-05-01T10:00:00+00:00", SetupCards.rfc3339(Instant.parse("2026-05-01T10:00:00Z")));
    }

    // ------------------------------------------------------------------ operator.rs

    @Test
    @SuppressWarnings("unchecked")
    void storeBuildDiffNamesEachChangedItem() {
        Map<String, Object> old = (Map<String, Object>) j("{'name':'다해','short_name':'다해','store_icon':null,'primary_color':'#187A8F',"
                + "'app_ids':{'android':null,'ios':null},'app_link_hosts':['a.kr'],'api_base':'https://a.kr'}");
        assertTrue(SetupConsole.changed(old, old).isEmpty());
        Map<String, Object> now = new TreeMap<>(old);
        now.put("short_name", "반짝");
        now.put("store_icon", "/files/x.png");
        now.put("api_base", "https://b.kr");
        assertEquals(List.of("name", "icon", "domain"), SetupConsole.changed(old, now));
        assertEquals("b.kr", SetupConsole.hostOf("https://b.kr:8443/x"));
        assertEquals("a.kr", SetupConsole.hostOf("a.kr/x"));
    }

    // ------------------------------------------------------------------ setup/brand.rs

    @Test
    void newTextFieldsAreTrimmedAndCapped() {
        Map<String, Object> out = new TreeMap<>();
        BusinessProfile.cleanExtra(BASE, j("{'name_en':' Dahae ','short_name':'다해','tagline':' 집안일 ','tagline_en':''}"), out);
        assertEquals("Dahae", out.get("name_en"));
        assertEquals("집안일", out.get("tagline"));
        assertFalse(out.containsKey("tagline_en"), "blank is dropped");
        Function<String, String> e = json -> err(() -> BusinessProfile.cleanExtra(BASE, j(json), new TreeMap<>()));
        assertEquals("field_too_long", e.apply("{'short_name':'" + "가".repeat(13) + "'}"));
        assertEquals("field_too_long", e.apply("{'name_en':'" + "x".repeat(61) + "'}"));
        assertEquals("invalid_input", e.apply("{'tagline':3}"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void brandAssetsTakeOnlyKnownSlotsAndOwnPngs() {
        Map<String, Object> out = new TreeMap<>();
        BusinessProfile.cleanExtra(BASE, j("{'brand_assets':{'icon_192':'" + BASE + "/v1" + PNG + "'}}"), out);
        assertEquals(PNG, ((Map<String, Object>) out.get("brand_assets")).get("icon_192"));
        Function<String, String> e = assets -> err(() -> BusinessProfile.cleanExtra(BASE, j("{'brand_assets':" + assets + "}"), new TreeMap<>()));
        assertEquals("invalid_brand_asset", e.apply("{'wallpaper':'" + PNG + "'}"), "unknown slot");
        assertEquals("invalid_brand_asset", e.apply("{'icon_192':'https://evil.example/a.png'}"), "foreign URL");
        assertEquals("invalid_brand_asset", e.apply("{'icon_192':'" + PNG.replace(".png", ".jpg") + "'}"), "not a PNG");
        assertEquals("invalid_brand_asset", e.apply("['x']"));
    }

    private static byte[] header(int w, int h) {
        java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(24);
        b.put(new byte[] {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'}).putInt(13).put("IHDR".getBytes(java.nio.charset.StandardCharsets.US_ASCII)).putInt(w).putInt(h);
        return b.array();
    }

    @Test
    void pngSizeReadsTheIhdrHeader() {
        assertArrayEquals(new int[] {1200, 630}, BusinessProfile.pngSize(header(1200, 630)));
        assertNull(BusinessProfile.pngSize(java.util.Arrays.copyOf(header(32, 32), 20)), "short");
        byte[] jpeg = header(32, 32);
        jpeg[0] = (byte) 0xFF;
        assertNull(BusinessProfile.pngSize(jpeg));
    }

    // ------------------------------------------------------------------ admin_content.rs

    private static UnitOption unit(long price, long minutes) { return new UnitOption("x", minutes, new Won(price)); }

    private static Pricing counts(Integer maxEach, long bps, List<UnitOption> units) { return new Pricing.Counts(units, maxEach, bps); }

    private static final tools.jackson.databind.JsonNode OBJ = JsonMapper.builder().build().readTree("{}");

    @Test
    void servicePricesAreBoundedAndContentIsAnObject() {
        assertTrue(AdminContentRoutes.validService(counts(null, 1_000, List.of(unit(79_000, 90))), OBJ));
        assertTrue(AdminContentRoutes.validService(counts(1, 0, List.of(unit(9_000, 15))), OBJ));
        assertTrue(AdminContentRoutes.validService(counts(20, 10_000, List.of(unit(9_000, 15))), OBJ));
        assertFalse(AdminContentRoutes.validService(counts(0, 0, List.of(unit(9_000, 15))), OBJ));
        assertFalse(AdminContentRoutes.validService(counts(null, 10_001, List.of(unit(9_000, 15))), OBJ));
        assertFalse(AdminContentRoutes.validService(counts(null, -1, List.of(unit(9_000, 15))), OBJ));
        assertFalse(AdminContentRoutes.validService(counts(null, 0, List.of()), OBJ));
        assertFalse(AdminContentRoutes.validService(counts(null, 0, List.of(unit(0, 15))), OBJ));
        assertFalse(AdminContentRoutes.validService(counts(null, 0, List.of(unit(9_000, 0))), OBJ));
        assertFalse(AdminContentRoutes.validService(counts(null, 0, List.of(unit(Catalog.MAX_UNIT_PRICE + 1, 15))), OBJ));
        assertFalse(AdminContentRoutes.validService(counts(null, 0, List.of(unit(9_000, Catalog.MAX_UNIT_MINUTES + 1))), OBJ));
        assertTrue(AdminContentRoutes.validService(counts(null, 0, List.of(unit(Catalog.MAX_UNIT_PRICE, Catalog.MAX_UNIT_MINUTES))), OBJ));
        assertTrue(AdminContentRoutes.validService(new Pricing.Fixed(new Won(45_000), 120), OBJ));
        assertFalse(AdminContentRoutes.validService(new Pricing.Fixed(new Won(0), 120), OBJ));
        assertFalse(AdminContentRoutes.validService(new Pricing.Fixed(new Won(Catalog.MAX_UNIT_PRICE + 1), 120), OBJ));
        assertFalse(AdminContentRoutes.validService(new Pricing.Fixed(new Won(45_000), 120), JsonMapper.builder().build().readTree("[]")), "content must be an object");
        assertTrue(AdminContentRoutes.validServiceCode("deep_clean2") && !AdminContentRoutes.validServiceCode("2deep") && !AdminContentRoutes.validServiceCode("a"));
    }

    @Test
    void capacityRowsArePairsOfHourAndOptionalCapacity() {
        assertEquals(2, AdminContentRoutes.capacityRows(j("[[9,3],[10,null]]")).size());
        assertEquals(1, AdminContentRoutes.capacityRows(j("[[10,null]]")).get(0).length);
        for (String bad : List.of("[[9]]", "[[9,1,2]]", "{}", "[[40000,1]]", "[[9,'x']]", "[[9.5,1]]")) {
            assertThrows(org.springframework.web.server.ResponseStatusException.class, () -> AdminContentRoutes.capacityRows(j(bad)), bad);
        }
    }

    // ------------------------------------------------------------------ audit.rs

    private static AuditRoutes.AuditQuery query(String raw) { return AuditRoutes.AuditQuery.parse(raw); }

    @Test
    void auditEmptyFiltersMeanNone() {
        AuditRoutes.Filter f = AuditRoutes.filter(query("action=%20%20&actor_role="));
        assertEquals(new AuditRoutes.Filter(null, null, null, null, null, null), f);
    }

    @Test
    void auditRejectsUnknownRoleOddActionReversedRangeAndLongTarget() {
        assertEquals("invalid_actor_role", err(() -> AuditRoutes.filter(query("actor_role=root"))));
        for (String bad : List.of("Case.Refund", "case%25", "case;drop", "a+b")) {
            assertEquals("invalid_action", err(() -> AuditRoutes.filter(query("action=" + bad))), bad);
        }
        assertEquals("case.", AuditRoutes.filter(query("action=case.")).action());
        assertEquals("invalid_range", err(() -> AuditRoutes.filter(query("from=2026-05-02&to=2026-05-01"))));
        AuditRoutes.filter(query("from=2026-05-01&to=2026-05-01"));
        assertEquals("invalid_target", err(() -> AuditRoutes.filter(query("target=" + "x".repeat(201)))));
    }

    @Test
    void auditCursorMustHaveTwoParts() {
        assertNull(AuditRoutes.cursorKey(null));
        String bad = malkkeum.api.core.Paging.encodeCursor("2026-05-01T00:00:00Z");
        assertEquals("invalid_cursor", err(() -> AuditRoutes.cursorKey(bad)));
        String good = malkkeum.api.core.Paging.encodeCursor("2026-05-01T00:00:00.000001Z", "7");
        assertEquals(7, AuditRoutes.cursorKey(good).id());
        assertEquals("invalid_cursor", err(() -> AuditRoutes.cursorKey(malkkeum.api.core.Paging.encodeCursor("2026-05-01T00:00:00Z", "x"))));
    }

    // ------------------------------------------------------------------ pro_verification.rs

    private static ProVerificationRoutes.ProfileBody body() { return new ProVerificationRoutes.ProfileBody(null, null, null, null, null, null); }

    @Test
    void checklistIsCompleteOnlyWhenEveryItemIsTicked() {
        Map<String, Boolean> list = new TreeMap<>();
        ProVerificationRoutes.CHECKLIST_ITEMS.forEach(k -> list.put(k, true));
        assertTrue(ProVerificationRoutes.checklistComplete(list));
        list.put("tax_type", false);
        assertFalse(ProVerificationRoutes.checklistComplete(list));
        list.remove("tax_type");
        assertFalse(ProVerificationRoutes.checklistComplete(list), "a missing item is open");
        assertEquals("invalid_checklist", err(() -> ProVerificationRoutes.validateChecklist(Map.of("identity", true, "vibes", true))));
        ProVerificationRoutes.validateChecklist(Map.of());
    }

    @Test
    void profileFieldsAreCheckedAtTheBoundary() {
        assertEquals("invalid_photo", err(() -> ProVerificationRoutes.cleanProfile(new ProVerificationRoutes.ProfileBody("https://evil.example/x.jpg", null, null, null, null, null), BASE)));
        assertEquals("/files/0123456789abcdef0123456789abcdef.jpg", ProVerificationRoutes.cleanProfile(
                new ProVerificationRoutes.ProfileBody(BASE + "/files/0123456789abcdef0123456789abcdef.jpg", null, null, null, null, null), BASE).photoUrl());
        assertEquals("invalid_employment_type", err(() -> ProVerificationRoutes.cleanProfile(new ProVerificationRoutes.ProfileBody(null, null, "owner", null, null, null), BASE)));
        assertEquals("contract", ProVerificationRoutes.cleanProfile(new ProVerificationRoutes.ProfileBody(null, null, "contract", null, null, null), BASE).employmentType());
        for (String bad : List.of("call me", "+", "010-1234-56789012345678901234567890")) {
            assertEquals("invalid_emergency_contact", err(() -> ProVerificationRoutes.cleanProfile(new ProVerificationRoutes.ProfileBody(null, null, null, bad, null, null), BASE)), bad);
        }
        assertNull(ProVerificationRoutes.cleanProfile(new ProVerificationRoutes.ProfileBody(null, null, null, "   ", null, null), BASE).emergencyContact(), "blank means none");
        assertEquals("010-1234-5678", ProVerificationRoutes.cleanProfile(new ProVerificationRoutes.ProfileBody(null, null, null, " 010-1234-5678 ", null, null), BASE).emergencyContact());
        assertEquals("invalid_bio", err(() -> ProVerificationRoutes.cleanProfile(new ProVerificationRoutes.ProfileBody(null, "가".repeat(501), null, null, null, null), BASE)));
        assertEquals("invalid_payee_identifier", err(() -> ProVerificationRoutes.cleanProfile(new ProVerificationRoutes.ProfileBody(null, null, null, null, null, "9001011234567"), BASE)), "wrong check digit");
        assertNull(ProVerificationRoutes.cleanProfile(new ProVerificationRoutes.ProfileBody(null, null, null, null, null, "   "), BASE).payee(), "blank keeps the stored value");
        ProVerificationRoutes.Profile p = ProVerificationRoutes.cleanProfile(new ProVerificationRoutes.ProfileBody(null, null, null, null, null, "900101-1234568"), BASE);
        assertEquals("9001011234568", p.payee().digits());
        assertEquals("rrn", ProVerificationRoutes.kindOf(p.payee()));
        assertEquals("", ProVerificationRoutes.cleanProfile(body(), BASE).bio());
    }

    // ------------------------------------------------------------------ config.rs::clean_config

    @Test
    @SuppressWarnings("unchecked")
    void configFlagsAndMaintenanceAreCleaned() {
        Map<String, Object> v = SettingsRoutes.cleanConfig(j("{'flags':{'chat':false,'ai':true},'maintenance':{'on':true,'message':'  곧  '}}"));
        assertEquals(j("{'booking':true,'chat':false,'payments':true}"), v.get("flags"), "a legacy ai switch is ignored");
        assertEquals(j("{'on':true,'message':'곧'}"), v.get("maintenance"));
        assertEquals(j("{'on':false,'message':''}"), SettingsRoutes.cleanConfig(j("{}")).get("maintenance"));
        assertEquals("unknown_flag", err(() -> SettingsRoutes.cleanConfig(j("{'flags':{'marketing':true}}"))));
        assertEquals("invalid_input", err(() -> SettingsRoutes.cleanConfig(j("{'flags':{'chat':1}}"))));
        assertEquals("invalid_input", err(() -> SettingsRoutes.cleanConfig(j("[]"))));
        assertEquals("invalid_input", err(() -> SettingsRoutes.cleanConfig(j("{'flags':[]}"))));
        assertEquals("field_too_long", err(() -> SettingsRoutes.cleanConfig(j("{'maintenance':{'message':'" + "가".repeat(201) + "'}}"))));
        assertEquals(Optional.empty(), Optional.ofNullable(((Map<String, Object>) SettingsRoutes.cleanConfig(j("{}")).get("flags")).get("ai")));
    }
}
