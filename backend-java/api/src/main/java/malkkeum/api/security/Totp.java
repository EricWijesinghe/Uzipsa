package malkkeum.api.security;

import java.nio.ByteBuffer;
import java.util.Optional;
import java.util.OptionalLong;
import malkkeum.api.core.RustStr;

/** RFC 6238 TOTP (HMAC-SHA1, 6 digits, 30 s steps) for staff sign-in factors and step-up (M1.2). rust: totp.rs (pre-Uzipsa). */
public final class Totp {
    public static final long STEP_SECS = 30;
    public static final int DIGITS = 6;
    private static final long WINDOW = 1;
    private static final int SECRET_BYTES = 20;
    private static final int MODULUS = 1_000_000;

    private Totp() {}

    public static byte[] newSecret() { return Codec.random(SECRET_BYTES); }

    /** Six-digit code for one counter value (RFC 4226 dynamic truncation); the counter is an unsigned 64-bit value. */
    public static int codeAt(byte[] secret, long counter) {
        byte[] d = Codec.hmac("HmacSHA1", secret, ByteBuffer.allocate(Long.BYTES).putLong(counter).array());
        int off = d[d.length - 1] & 0x0f;
        int bin = ((d[off] & 0x7f) << 24) | ((d[off + 1] & 0xff) << 16) | ((d[off + 2] & 0xff) << 8) | (d[off + 3] & 0xff);
        return bin % MODULUS;
    }

    /**
     * Checks a code against the window around {@code now} (unix seconds) and returns the matched step, so the caller can
     * refuse the same step twice. Only steps after {@code lastStep} (when given) are tried.
     */
    public static OptionalLong verify(byte[] secret, String code, long now, Optional<Long> lastStep) {
        if (code.length() != DIGITS || !code.chars().allMatch(c -> RustStr.isAsciiDigit((char) c))) return OptionalLong.empty();
        long current = Math.floorDiv(now, STEP_SECS);
        for (long step = current - WINDOW; step <= current + WINDOW; step++) {
            if (step < 0 || (lastStep.isPresent() && step <= lastStep.get())) continue;
            String expected = String.format("%06d", codeAt(secret, step));
            if (Codec.ctEq(Codec.utf8(expected), Codec.utf8(code))) return OptionalLong.of(step);
        }
        return OptionalLong.empty();
    }

    /** Base32 secret as shown to the user and in the QR code. */
    public static String encodeSecret(byte[] secret) { return Codec.base32(secret); }

    public static Optional<byte[]> decodeSecret(String encoded) { return Codec.unbase32(encoded); }

    /** {@code otpauth://} URI for authenticator apps; labels are percent-encoded byte by byte except A-Za-z0-9-._~. */
    public static String otpauthUri(String issuer, String account, byte[] secret) {
        return "otpauth://totp/" + enc(issuer) + ":" + enc(account) + "?secret=" + encodeSecret(secret) + "&issuer=" + enc(issuer)
                + "&algorithm=SHA1&digits=" + DIGITS + "&period=" + STEP_SECS;
    }

    private static String enc(String s) {
        StringBuilder out = new StringBuilder();
        for (byte b : Codec.utf8(s)) {
            char c = (char) (b & 0xff);
            if (RustStr.isAsciiAlphanumeric(c) || "-._~".indexOf(c) >= 0) out.append(c);
            else out.append('%').append(String.format("%02X", b & 0xff));
        }
        return out.toString();
    }
}
