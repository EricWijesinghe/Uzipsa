package malkkeum.api.integrations;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import malkkeum.api.security.Codec;
import org.junit.jupiter.api.Test;

/** rust: providers/toss_webhook.rs tests and the 02-data-crypto-jobs.md section 3.14 KAT. */
class TossWebhookTest {
    static final String KEY = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    static final byte[] BODY = Codec.utf8("{\"eventType\":\"payout.changed\",\"data\":{\"id\":\"p1\"}}");

    static String sign(String key, String time, byte[] body) {
        byte[] t = Codec.utf8(":" + time);
        byte[] msg = new byte[body.length + t.length];
        System.arraycopy(body, 0, msg, 0, body.length);
        System.arraycopy(t, 0, msg, body.length, t.length);
        return "v1:" + Codec.b64(Codec.hmacSha256(Codec.utf8(key), msg));
    }

    @Test
    void knownAnswer() {
        assertEquals("v1:SwSnhnMwZTqg5v4aKGorV21WmKSOQF08XKY3fmafFZU=", sign(KEY, "1800000000", BODY));
        assertTrue(TossWebhook.verify(KEY, "1800000000", "v1:SwSnhnMwZTqg5v4aKGorV21WmKSOQF08XKY3fmafFZU=", BODY));
    }

    @Test
    void validSignatureVerifies() { assertTrue(TossWebhook.verify(KEY, "1800000000", sign(KEY, "1800000000", BODY), BODY)); }

    @Test
    void rotatedListMatchesAnyV1() {
        String sig = sign(KEY, "1800000000", BODY);
        assertTrue(TossWebhook.verify(KEY, "1800000000", "v1:bogus " + sig, BODY));
        assertTrue(TossWebhook.verify(KEY, "1800000000", "v1:bogus," + sig, BODY));
        assertTrue(TossWebhook.verify(KEY, "1800000000", "v1:bogus　" + sig, BODY), "any Unicode whitespace splits");
    }

    @Test
    void tamperedBodyTimeKeyOrMissingPrefixIsRefused() {
        String sig = sign(KEY, "1800000000", BODY);
        assertFalse(TossWebhook.verify(KEY, "1800000000", sig, Codec.utf8("{\"eventType\":\"payout.changed\"}")), "body changed");
        assertFalse(TossWebhook.verify(KEY, "1800000001", sig, BODY), "time changed");
        assertFalse(TossWebhook.verify("another-key", "1800000000", sig, BODY), "wrong key");
        assertFalse(TossWebhook.verify(KEY, "1800000000", sig.substring(3), BODY), "no v1 prefix");
        assertFalse(TossWebhook.verify(KEY, "", sig, BODY), "no transmission time");
        assertFalse(TossWebhook.verify(KEY, "1800000000", "", BODY), "no signature");
        assertFalse(TossWebhook.verify("", "1800000000", sign("", "1800000000", BODY), BODY), "no key");
    }
}
