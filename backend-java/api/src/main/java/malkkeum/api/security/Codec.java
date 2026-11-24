package malkkeum.api.security;

import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Byte encodings, hashes and OS randomness with the Rust crates' exact acceptance rules: {@code hex} (lowercase out,
 * either case in), base64 {@code STANDARD} (padding required, canonical trailing bits), {@code URL_SAFE_NO_PAD}, and
 * data-encoding {@code BASE32_NOPAD}. Decoders return empty instead of throwing. rust: entropy.rs plus the crates.
 */
public final class Codec {
    private static final HexFormat HEX = HexFormat.of();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String B32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
    private static final int B32_BITS = 5;

    private Codec() {}

    public static String hex(byte[] b) { return HEX.formatHex(b); }

    /** hex::decode: even length, [0-9a-fA-F] only. */
    public static Optional<byte[]> unhex(String s) {
        if (s.length() % 2 != 0) return Optional.empty();
        for (int i = 0; i < s.length(); i++) if (!isHexDigit(s.charAt(i))) return Optional.empty();
        return Optional.of(HEX.parseHex(s));
    }

    private static boolean isHexDigit(char c) { return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F'); }

    public static String b64(byte[] b) { return Base64.getEncoder().encodeToString(b); }

    /** base64 STANDARD decode: padding required and canonical, no whitespace, no trailing bits. */
    public static Optional<byte[]> unb64(String s) {
        try {
            byte[] out = Base64.getDecoder().decode(s);
            return b64(out).equals(s) ? Optional.of(out) : Optional.empty();
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    public static String b64url(byte[] b) { return Base64.getUrlEncoder().withoutPadding().encodeToString(b); }

    /** base64 URL_SAFE_NO_PAD decode: no padding, no trailing bits. */
    public static Optional<byte[]> unb64url(String s) {
        try {
            byte[] out = Base64.getUrlDecoder().decode(s);
            return b64url(out).equals(s) ? Optional.of(out) : Optional.empty();
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /** RFC 4648 base32, uppercase, no padding (data-encoding BASE32_NOPAD). */
    public static String base32(byte[] b) {
        StringBuilder out = new StringBuilder((b.length * 8 + 4) / B32_BITS);
        int buf = 0;
        int bits = 0;
        for (byte x : b) {
            buf = (buf << 8) | (x & 0xff);
            bits += 8;
            while (bits >= B32_BITS) {
                bits -= B32_BITS;
                out.append(B32.charAt((buf >> bits) & 0x1f));
            }
        }
        if (bits > 0) out.append(B32.charAt((buf << (B32_BITS - bits)) & 0x1f));
        return out.toString();
    }

    /** BASE32_NOPAD decode: uppercase alphabet only, no '=', a length a byte string can have, zero trailing bits. */
    public static Optional<byte[]> unbase32(String s) {
        int rem = s.length() % 8;
        if (rem == 1 || rem == 3 || rem == 6) return Optional.empty();
        byte[] out = new byte[s.length() * B32_BITS / 8];
        int buf = 0;
        int bits = 0;
        int pos = 0;
        for (int i = 0; i < s.length(); i++) {
            int v = B32.indexOf(s.charAt(i));
            if (v < 0) return Optional.empty();
            buf = (buf << B32_BITS) | v;
            bits += B32_BITS;
            if (bits >= 8) {
                bits -= 8;
                out[pos++] = (byte) (buf >> bits);
            }
            buf &= (1 << bits) - 1;
        }
        return buf == 0 ? Optional.of(out) : Optional.empty();
    }

    public static byte[] sha256(byte[]... parts) {
        try {
            MessageDigest d = MessageDigest.getInstance("SHA-256");
            for (byte[] p : parts) d.update(p);
            return d.digest();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String sha256Hex(byte[] data) { return hex(sha256(data)); }

    public static byte[] hmac(String alg, byte[] key, byte[] msg) {
        try {
            Mac mac = Mac.getInstance(alg);
            // SecretKeySpec refuses an empty key; HMAC zero-pads keys to the block size, so one zero byte is the same key.
            mac.init(new SecretKeySpec(key.length == 0 ? new byte[1] : key, alg));
            return mac.doFinal(msg);
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            throw new IllegalStateException(e);
        }
    }

    public static byte[] hmacSha256(byte[] key, byte[] msg) { return hmac("HmacSHA256", key, msg); }

    public static byte[] utf8(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    public static void fill(byte[] dst) { RANDOM.nextBytes(dst); }

    public static byte[] random(int n) {
        byte[] b = new byte[n];
        fill(b);
        return b;
    }

    /** Uniform value in 0..n without modulo bias (rust: entropy::below). */
    public static int below(int n) { return RANDOM.nextInt(n); }

    /** Constant-time equality (subtle::ConstantTimeEq). */
    public static boolean ctEq(byte[] a, byte[] b) { return MessageDigest.isEqual(a, b); }
}
