package malkkeum.api.integrations;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Optional;
import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import malkkeum.api.core.Json;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.security.Codec;

/**
 * JWE body encryption for Toss payouts (지급대행). The request body is a compact JWE, {@code alg} = {@code dir} (the
 * 64-hex security key is the AES key), {@code enc} = {@code A256GCM}, with protected headers {@code iat} (ISO 8601 with
 * offset) and {@code nonce}. Responses come back encrypted with the same key; there is no wrapped content key.
 * rust: providers/toss_jwe.rs.
 */
public final class TossJwe {
    static final int IV_LEN = 12;
    static final int TAG_LEN = 16;
    private static final int KEY_LEN = 32;
    private static final int NONCE_BYTES = 16;
    private static final DateTimeFormatter IAT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssxxx").withZone(ZoneOffset.UTC);

    private TossJwe() {}

    /** A refused JWE; the message is the Rust error string (jwe_format, jwe_algorithm, jwe_auth, jwe_payload). */
    public static final class JweError extends Exception {
        private static final long serialVersionUID = 1L;

        JweError(String reason) { super(reason, null, false, false); }
    }

    /** The 64-character hex security key as the 32-byte AES key; empty for anything else (invalid_security_key). */
    public static Optional<byte[]> keyBytes(String securityKey) {
        return Codec.unhex(RustStr.trim(securityKey)).filter(k -> k.length == KEY_LEN);
    }

    /** Encrypts {@code plaintext} as a compact JWE with the given {@code iat} and {@code nonce}. */
    public static String sealWith(byte[] key, byte[] plaintext, String iat, String nonce) {
        String protectedB64 = Codec.b64url(Codec.utf8(SerdeJson.write(Json.obj("alg", "dir", "enc", "A256GCM", "iat", iat, "nonce", nonce))));
        byte[] iv = Codec.random(IV_LEN);
        byte[] sealed;
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(TAG_LEN * 8, iv));
            c.updateAAD(protectedB64.getBytes(StandardCharsets.US_ASCII));
            sealed = c.doFinal(plaintext);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("AES-GCM encryption cannot fail for a 32-byte key", e);
        }
        byte[] ct = Arrays.copyOfRange(sealed, 0, sealed.length - TAG_LEN);
        byte[] tag = Arrays.copyOfRange(sealed, sealed.length - TAG_LEN, sealed.length);
        return protectedB64 + ".." + Codec.b64url(iv) + "." + Codec.b64url(ct) + "." + Codec.b64url(tag);
    }

    /** Encrypts a JSON body with the current time and a random nonce. */
    public static String seal(byte[] key, Object body) {
        String iat = IAT.format(Instant.now().truncatedTo(ChronoUnit.SECONDS));
        return sealWith(key, Codec.utf8(SerdeJson.write(body)), iat, Codec.hex(Codec.random(NONCE_BYTES)));
    }

    /** Decrypts a compact JWE from Toss. Refuses any header that is not dir + A256GCM, and any tampering. */
    public static Object open(byte[] key, String compact) throws JweError {
        String[] parts = RustStr.trim(compact).split("\\.", -1);
        if (parts.length != 5 || !parts[1].isEmpty()) throw new JweError("jwe_format");
        byte[] headerBytes = Codec.unb64url(parts[0]).orElseThrow(() -> new JweError("jwe_format"));
        Object header = json(headerBytes).orElseThrow(() -> new JweError("jwe_format")).value();
        if (!"dir".equals(Json.at(header, "alg")) || !"A256GCM".equals(Json.at(header, "enc"))) {
            throw new JweError("jwe_algorithm");
        }
        byte[] iv = Codec.unb64url(parts[2]).orElseThrow(() -> new JweError("jwe_format"));
        byte[] tag = Codec.unb64url(parts[4]).orElseThrow(() -> new JweError("jwe_format"));
        if (iv.length != IV_LEN || tag.length != TAG_LEN) throw new JweError("jwe_format");
        byte[] ct = Codec.unb64url(parts[3]).orElseThrow(() -> new JweError("jwe_format"));
        byte[] sealed = ByteBuffer.allocate(ct.length + TAG_LEN).put(ct).put(tag).array();
        byte[] plain;
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(TAG_LEN * 8, iv));
            c.updateAAD(parts[0].getBytes(StandardCharsets.US_ASCII));
            plain = c.doFinal(sealed);
        } catch (AEADBadTagException e) {
            throw new JweError("jwe_auth");
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("AES-GCM setup failed", e);
        }
        return json(plain).orElseThrow(() -> new JweError("jwe_payload")).value();
    }

    /** A parsed JSON value (null included, which Optional cannot hold). */
    record Parsed(Object value) {}

    /** serde_json::from_slice into a Value: strict UTF-8 without a byte order mark, one JSON value. */
    static Optional<Parsed> json(byte[] bytes) {
        try {
            String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
            if (text.startsWith("\uFEFF")) return Optional.empty();
            return Optional.of(new Parsed(SerdeJson.parse(text)));
        } catch (CharacterCodingException | IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
