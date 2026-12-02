package malkkeum.api.integrations;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import malkkeum.api.integrations.SetupProbe.Reply;
import org.junit.jupiter.api.Test;

/** The Solapi answer readers: send refusals keep the provider's cause, and the setup check names what to fix. */
class SolapiCheckTest {
    private static final String SENDER = "02-1234-5678";
    private static final Optional<Reply> BALANCE = Optional.of(new Reply(200, "{\"balance\":240000,\"point\":100,\"deposit\":0}"));
    private static final Optional<Reply> SENDERS = senders("ACTIVE");
    private static final String IP = "203.0.113.7";

    private static Optional<Reply> senders(String status) {
        return Optional.of(new Reply(200, "{\"accountId\":\"1\",\"senderIds\":[{\"phoneNumber\":\"01099990000\",\"status\":\"ACTIVE\"},"
                + "{\"phoneNumber\":\"0212345678\",\"status\":\"" + status + "\"}]}"));
    }

    private static Map<String, Object> verdict(Optional<Reply> balance, Optional<Reply> senders, Object lastFailure) {
        return SolapiCheck.verdict(balance, senders, SENDER, IP, lastFailure);
    }

    // ---------------------------------------------------------------- sends

    @Test
    void aRefusedSendKeepsSolapisCodeAndMessage() {
        Sms.SmsError e = Sms.refusal(403, "{\"errorCode\":\"Forbidden\",\"errorMessage\":\"발송은 API Key 에 직접 지정한 IP 에서만 할 수 있습니다.\"}");
        assertEquals("Forbidden", e.providerCode());
        assertEquals("발송은 API Key 에 직접 지정한 IP 에서만 할 수 있습니다.", e.detail());
        assertEquals("provider_error:Forbidden", e.outcome());
    }

    @Test
    void aRefusalWithoutABodyStillNamesTheStatus() {
        Sms.SmsError e = Sms.refusal(502, "<html>bad gateway</html>");
        assertEquals("http_502", e.providerCode());
        assertNull(e.detail());
    }

    @Test
    void aTwoHundredIsAcceptedOnlyWithAnAcceptedMessageStatus() {
        assertNull(Sms.refusal(200, "{\"messageId\":\"M1\",\"statusCode\":\"2000\",\"statusMessage\":\"정상 접수\"}"));
        assertNull(Sms.refusal(200, "{\"groupId\":\"G1\"}"), "no message status: accepted, never resent");
        assertNull(Sms.refusal(200, ""), "an empty 2xx is accepted, never resent");
        Sms.SmsError e = Sms.refusal(200, "{\"statusCode\":\"1062\",\"statusMessage\":\"발신번호 미등록\"}");
        assertEquals("status_1062", e.providerCode());
        assertEquals("발신번호 미등록", e.detail());
    }

    @Test
    void providerCodesAndMessagesAreBoundedAndPhoneNumbersMasked() {
        Sms.SmsError e = Sms.refusal(400, "{\"errorCode\":\"Bad Code<script>\",\"errorMessage\":\"수신번호 01012345678 오류\"}");
        assertEquals("BadCodescript", e.providerCode());
        assertEquals("수신번호 *** 오류", e.detail());
        assertEquals("수신번호 *** 오류", Sms.clip("수신번호 010-1234-5678 오류"));
        assertEquals("수신번호 *** 오류", Sms.clip("수신번호 010 1234 5678 오류"));
        assertEquals("잔액 50원, 코드 1062", Sms.clip("잔액 50원, 코드 1062"), "short numbers stay");
        assertEquals(200, Sms.clip("가".repeat(500)).length());
    }

    // ---------------------------------------------------------------- setup check

    @Test
    void allGoodIsConnectedWithTheBalanceAndTheIpToAllow() {
        Map<String, Object> v = verdict(BALANCE, SENDERS, null);
        assertEquals(true, v.get("ok"));
        assertEquals("connected", v.get("code"));
        assertEquals(240100L, v.get("balance"));
        assertEquals("ACTIVE", v.get("sender_status"));
        assertEquals(IP, v.get("egress_ip"));
    }

    @Test
    void noAnswerIsUnreachable() {
        assertEquals("unreachable", verdict(Optional.empty(), Optional.empty(), null).get("code"));
    }

    @Test
    void aRefusedKeyIsInvalidUnlessSolapiNamesTheIp() {
        assertEquals("invalid_key", verdict(Optional.of(new Reply(400, "{\"errorCode\":\"SignatureDoesNotMatch\"}")), Optional.empty(), null).get("code"));
        assertEquals("invalid_key", verdict(Optional.of(new Reply(401, "")), Optional.empty(), null).get("code"));
        assertEquals("provider_error", verdict(Optional.of(new Reply(500, "")), Optional.empty(), null).get("code"));
        Map<String, Object> ip = verdict(Optional.of(new Reply(403, "{\"errorCode\":\"Forbidden\",\"errorMessage\":\"허용되지 않은 IP 입니다\"}")), Optional.empty(), null);
        assertEquals("ip_not_allowed", ip.get("code"));
        assertEquals("허용되지 않은 IP 입니다", ip.get("provider_message"));
        assertEquals(IP, ip.get("egress_ip"));
    }

    @Test
    void anOldIPRefusalOnlyHintsSoTheResendThatProvesTheFixIsAllowed() {
        Map<String, Object> last = Map.of("code", "Forbidden", "message", "발송은 API Key 에 직접 지정한 IP 에서만 할 수 있습니다.");
        Map<String, Object> v = verdict(BALANCE, SENDERS, last);
        assertTrue((Boolean) v.get("ok"), "the reads pass: the last send failure does not decide");
        assertEquals("connected", v.get("code"));
        assertEquals("ip_not_allowed", v.get("hint"));
        assertEquals(last, v.get("last_send_error"));
        assertEquals("sender_pending", verdict(BALANCE, senders("PENDING"), last).get("code"), "a failing read still decides");
        assertNull(verdict(BALANCE, SENDERS, Map.of("code", "X", "message", "형식 오류")).get("hint"));
    }

    @Test
    void anotherSendFailureIsShownWithoutFailingAPassingCheck() {
        Map<String, Object> v = verdict(BALANCE, SENDERS, Map.of("code", "ValidationError", "message", "형식 오류"));
        assertEquals("connected", v.get("code"));
        assertTrue(v.containsKey("last_send_error"));
    }

    @Test
    void theSenderMustBeRegisteredAndActive() {
        assertEquals("sender_pending", verdict(BALANCE, senders("PENDING"), null).get("code"));
        for (String status : new String[] {"BLOCKED", "EXPIRED", "INACTIVE", "DUPLICATED", "OVERLIMIT"}) {
            Map<String, Object> v = verdict(BALANCE, senders(status), null);
            assertEquals("sender_unusable", v.get("code"), status);
            assertEquals(status, v.get("sender_status"));
        }
        Optional<Reply> other = Optional.of(new Reply(200, "{\"senderIds\":[{\"phoneNumber\":\"01099990000\",\"status\":\"ACTIVE\"}]}"));
        assertEquals("sender_not_registered", verdict(BALANCE, other, null).get("code"));
        assertEquals("sender_check_failed", verdict(BALANCE, Optional.of(new Reply(403, "{}")), null).get("code"));
        assertEquals("sender_check_failed", verdict(BALANCE, Optional.empty(), null).get("code"));
    }

    private static Optional<Reply> forbidden(String message) {
        return Optional.of(new Reply(403, "{\"errorCode\":\"Forbidden\",\"errorMessage\":\"" + message + "\"}"));
    }

    private static List<Map<String, Object>> missing(String... scopes) {
        return Arrays.stream(scopes).map(s -> Map.<String, Object>of("code", "missing_permission", "scope", s)).toList();
    }

    @Test
    void aWrongKeyOrSignatureIsInvalidButAPermissionIsNot() {
        assertEquals("invalid_key", verdict(Optional.of(new Reply(400, "{\"errorCode\":\"InvalidApiKey\",\"errorMessage\":\"유효하지 않은 API Key\"}")), Optional.empty(), null).get("code"));
        assertEquals("invalid_key", verdict(Optional.of(new Reply(401, "{\"errorCode\":\"Unauthorized\"}")), Optional.empty(), null).get("code"));
        assertEquals("missing_permission", SolapiCheck.refusal(forbidden("이 API Key 에는 cash:read 권한이 없습니다").get(), "x:read").code());
        assertEquals("cash:read", SolapiCheck.refusal(forbidden("이 API Key 에는 cash:read 권한이 없습니다").get(), "x:read").scope());
        assertEquals("senderid:read", SolapiCheck.refusal(new Reply(403, "{\"errorCode\":\"Forbidden\"}"), "senderid:read").scope(), "no scope named: the read's own");
        assertEquals("missing_permission", SolapiCheck.refusal(new Reply(400, "{\"errorMessage\":\"No permission: message:write\"}"), "x:read").code());
        assertEquals("ip_not_allowed", SolapiCheck.refusal(forbidden("허용되지 않은 IP 입니다").get(), "cash:read").code(), "the IP wins over Forbidden");
    }

    @Test
    void aKeyWithoutTheBalancePermissionPassesWithAWarning() {
        Map<String, Object> v = verdict(forbidden("이 API Key 에는 cash:read 권한이 없습니다"), SENDERS, null);
        assertEquals(true, v.get("ok"));
        assertEquals("connected", v.get("code"));
        assertNull(v.get("balance"), "unknown, not zero: never low_balance");
        assertNull(v.get("provider_message"), "no refusal shown for a passing check");
        assertEquals(missing("cash:read"), v.get("warnings"));
        assertEquals("sender_pending", verdict(forbidden("cash:read 권한이 없습니다"), senders("PENDING"), null).get("code"), "the sender still decides");
    }

    @Test
    void aListingRefusedForItsPermissionIsAWarningNotASenderFailure() {
        Map<String, Object> v = verdict(BALANCE, forbidden("이 API Key 에는 senderid:read 권한이 없습니다"), null);
        assertEquals("connected", v.get("code"));
        assertNull(v.get("sender_status"));
        assertEquals(missing("senderid:read"), v.get("warnings"));
        Map<String, Object> both = verdict(forbidden("cash:read 권한이 없습니다"), forbidden("senderid:read 권한이 없습니다"), null);
        assertEquals("connected", both.get("code"));
        assertEquals(missing("cash:read", "senderid:read"), both.get("warnings"));
        assertEquals("low_balance", verdict(Optional.of(new Reply(200, "{\"balance\":0}")), forbidden("senderid:read 권한이 없습니다"), null).get("code"));
    }

    @Test
    void anotherMissingPermissionOnTheBalanceReadFailsAndNamesIt() {
        Map<String, Object> v = verdict(forbidden("이 API Key 에는 account:read 권한이 없습니다"), SENDERS, null);
        assertFalse((Boolean) v.get("ok"));
        assertEquals("missing_permission", v.get("code"));
        assertEquals("account:read", v.get("scope"));
    }

    @Test
    void aSendRefusedForItsPermissionWarnsOnAPassingCheck() {
        Map<String, Object> v = verdict(BALANCE, SENDERS, Map.of("code", "Forbidden", "message", "이 API Key 에는 message:write 권한이 없습니다"));
        assertEquals("connected", v.get("code"));
        assertNull(v.get("hint"));
        assertEquals(missing("message:write"), v.get("warnings"));
    }

    @Test
    void anEmptyBalanceIsLow() {
        assertEquals("low_balance", verdict(Optional.of(new Reply(200, "{\"balance\":10.4,\"point\":0}")), SENDERS, null).get("code"));
    }
}
