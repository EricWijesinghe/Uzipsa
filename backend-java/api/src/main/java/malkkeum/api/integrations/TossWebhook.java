package malkkeum.api.integrations;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Toss webhook signature. HMAC-SHA256 over {@code {rawBody}:{transmission-time}}, keyed with the 보안 키 (security key),
 * base64 encoded, sent as {@code v1:<sig>} in {@code tosspayments-webhook-signature}. Several signatures may be space
 * separated. rust: providers/toss_webhook.rs.
 */
// shortcut: the key bytes are the security key text as given; confirm against one live test webhook before go-live.
public final class TossWebhook {
    public static final String SIGNATURE_HEADER = "tosspayments-webhook-signature";
    public static final String TRANSMISSION_TIME_HEADER = "tosspayments-webhook-transmission-time";

    private TossWebhook() {}

    /** True when one {@code v1:} signature in {@code header} matches the body and transmission time. Constant-time compare. */
    public static boolean verify(String securityKey, String transmissionTime, String header, byte[] body) {
        if (transmissionTime.isEmpty() || securityKey.isEmpty()) return false;
        byte[] expected;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(securityKey.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update(body);
            mac.update((byte) ':');
            mac.update(transmissionTime.getBytes(StandardCharsets.UTF_8));
            expected = Base64.getEncoder().encode(mac.doFinal());
        } catch (java.security.GeneralSecurityException e) {
            return false;
        }
        boolean any = false;
        for (String part : splitSigs(header)) {
            if (part.startsWith("v1:") && MessageDigest.isEqual(part.substring(3).getBytes(StandardCharsets.UTF_8), expected)) any = true;
        }
        return any;
    }

    /** Rust's {@code split(|c| c.is_whitespace() || c == ',')}: empty pieces kept (they never match). */
    private static java.util.List<String> splitSigs(String header) {
        java.util.List<String> out = new java.util.ArrayList<>();
        StringBuilder cur = new StringBuilder();
        header.codePoints().forEach(cp -> {
            if (cp == ',' || malkkeum.api.core.RustStr.isWhitespace(cp)) {
                out.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.appendCodePoint(cp);
            }
        });
        out.add(cur.toString());
        return out;
    }
}
