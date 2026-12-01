package malkkeum.api.integrations;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** The office text rules (M2.3) without a database: the seeded wording, the save checks, the log mask. */
class SmsTemplatesTest {
    private static final Path SEEDS = Path.of(System.getProperty("migrations.source", "../../backend/migrations"), "9120_sms_templates.sql");
    private static final Pattern ROW = Pattern.compile("\\('([a-z_]+)', 'ko', '([^']*)', '([^']*)'\\)", Pattern.DOTALL);

    private static Map<String, String[]> seeds() throws Exception {
        Map<String, String[]> out = new LinkedHashMap<>();
        Matcher m = ROW.matcher(Files.readString(SEEDS));
        while (m.find()) out.put(m.group(1), new String[] {m.group(2), m.group(3)});
        return out;
    }

    /** The CI check of plan §7: no seed carries account digits, and each uses only its kind's variables. */
    @Test
    void everySeedPassesTheSaveChecksAndNoneHoldsAccountDigits() throws Exception {
        Map<String, String[]> seeds = seeds();
        assertEquals(List.copyOf(SmsTemplates.KINDS.keySet()), List.copyOf(seeds.keySet()), "one seed per kind, in console order");
        seeds.forEach((kind, t) -> {
            assertFalse(SmsTemplates.LITERAL_ACCOUNT.matcher(t[1]).find(), kind + " body holds an account-like number");
            assertEquals(Optional.empty(), SmsTemplates.problem(kind, t[0], t[1]), kind);
        });
        assertTrue(SmsTemplates.used(seeds.get("balance_request")[1]).containsAll(SmsTemplates.ACCOUNT_VARS), "the balance request names the account by variables");
    }

    @Test
    void saveRefusesAccountDigitsUnknownOrForeignVariablesAndBadText() {
        assertEquals(Optional.of("literal_account"), SmsTemplates.problem("balance_request", "잔금", "국민 123-456-789012로 보내 주세요"));
        assertEquals(Optional.of("literal_account"), SmsTemplates.problem("complete", "완료", "문의 010 1234 5678"));
        assertEquals(Optional.of("literal_account"), SmsTemplates.problem("complete", "１２３４５６７８９０", "본문"), "full-width digits too");
        assertEquals(Optional.empty(), SmsTemplates.problem("complete", "완료", "대표번호 1588-1234, {예약번호}"), "eight digits stay allowed");
        assertEquals(Optional.of("unknown_variable"), SmsTemplates.problem("visit_guide", "방문", "{계좌번호}"), "account variables only where money is asked for");
        assertEquals(Optional.of("unknown_variable"), SmsTemplates.problem("deposit_guide", "입금", "{주소}"));
        assertEquals(Optional.of("unknown_variable"), SmsTemplates.problem("deposit_guide", "{업체명}", "본문"), "the label has no variables");
        assertEquals(Optional.of("unbalanced_braces"), SmsTemplates.problem("complete", "완료", "{팀장명"));
        assertEquals(Optional.of("text_empty"), SmsTemplates.problem("complete", "", "본문"));
        assertEquals(Optional.of("text_too_long"), SmsTemplates.problem("complete", "완료", "가".repeat(SmsTemplates.MAX_BODY_CHARS + 1)));
        assertEquals(Optional.of("invalid_text"), SmsTemplates.problem("complete", "완료", "탭\t문자"));
        assertEquals(Optional.of("invalid_text"), SmsTemplates.problem("complete", "두\n줄", "본문"));
        assertEquals(Optional.of("unknown_kind"), SmsTemplates.problem("worker_next_day", "t", "b"));
        assertEquals(Optional.empty(), SmsTemplates.problem("intake_request", "작성", "줄 하나\n{기재사항링크}"));
    }

    @Test
    void normalizeKeepsOneLineEnding() { assertEquals("a\nb\nc", SmsTemplates.normalize("  a\r\nb\rc \n")); }

    @Test
    void theLogKeepsOnlyTheLastFourAccountDigits() {
        assertEquals("계좌 ****5678 (예금주 김)", SmsTemplates.mask("계좌 1234-56-785678 (예금주 김)", "1234-56-785678"));
        assertEquals("변화 없음", SmsTemplates.mask("변화 없음", null));
    }

    @Test
    void theOutboxHoldsTheMaskAndDeliveryPutsTheNumberBack() {
        byte[] key = new byte[32];
        String enc = malkkeum.api.security.Crypto.encrypt(key, malkkeum.api.security.Crypto.Aad.PAYOUT_ACCOUNT, "110-222-345678");
        Map<String, Object> data = Map.of(SmsOutbox.ACCOUNT_ENC, enc, SmsOutbox.ACCOUNT_MASK, SmsTemplates.maskOf("110-222-345678"));
        assertEquals("국민 110-222-345678 (예금주 김)", SmsOutbox.outgoing(key, "국민 ****5678 (예금주 김)", data));
        assertEquals("그대로 ****5678", SmsOutbox.outgoing(key, "그대로 ****5678", Map.of()), "a text without the ciphertext goes as stored");
        assertThrows(Sms.SmsError.class, () -> SmsOutbox.outgoing(other(), "x ****5678", data),
                "an unreadable number fails the attempt instead of sending the mask");
    }

    private static byte[] other() {
        byte[] k = new byte[32];
        k[0] = 1;
        return k;
    }

    @Test
    void aMissingValueNamesItsCause() {
        assertEquals("leader_missing", SmsTemplates.missing(SmsTemplates.LEADER));
        assertEquals("amount_missing", SmsTemplates.missing(SmsTemplates.DEPOSIT));
        assertEquals("link_unavailable", SmsTemplates.missing(SmsTemplates.INTAKE_LINK));
        assertEquals("template_invalid", SmsTemplates.missing("주소"));
    }

    @Test
    void previewFillsTheSamples() {
        assertEquals("김팀장 팀장, 280,000원", SmsTemplates.preview("{팀장명} 팀장, {총청구액}원"));
        SmsTemplates.samples().forEach((k, v) -> assertFalse(SmsTemplates.LITERAL_ACCOUNT.matcher(v).find(), k));
    }
}
