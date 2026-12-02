package malkkeum.api.security;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Optional;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Field-level encryption for sensitive values and the keyed digests derived from DATA_KEY. rust: crypto.rs.
 * Format v1: {@code "v1:" + b64(nonce(12) || ciphertext || tag(16))} with the column label as AAD; values without the
 * prefix are the legacy format (no AAD), still read. Every failure to open is "absent", never an exception.
 */
public final class Crypto {
    private static final int NONCE_LEN = 12;
    private static final int TAG_BITS = 128;
    private static final String V1_PREFIX = "v1:";
    private static final byte[] PHONE_PEPPER_LABEL = Codec.utf8("malkkeum/referral-phone/v1");
    private static final byte[] BILLING_PEPPER_LABEL = Codec.utf8("malkkeum/billing-key/v1");
    private static final byte[] SECRET_DIGEST_LABEL = Codec.utf8("malkkeum/secret-digest/v1");
    private static final int SECRET_DIGEST_BYTES = 16;

    private Crypto() {}

    /** Column labels bound as AAD. A ciphertext moved to another column fails to decrypt. */
    public static final class Aad {
        public static final String PAYOUT_ACCOUNT = "payout_accounts.account_enc";
        public static final String STAFF_TOTP = "staff_totp.secret";
        public static final String RECEIPT_IDENTITY = "cash_receipts.identity_enc";
        public static final String ACCESS_CODE = "bookings.access_code_enc";
        public static final String SOCIAL_TOKEN = "social_tokens.refresh_token_enc";
        public static final String INTEGRATION = "integration_settings.secret";
        public static final String BILLING_KEY = "payment_methods.billing_key";
        public static final String PRO_EMERGENCY_CONTACT = "pro_profiles.emergency_contact_enc";
        public static final String PRO_PAYEE_IDENTIFIER = "pro_profiles.payee_identifier_enc";
        public static final String REFUND_ACCOUNT = "refund_requests.bank_enc";
        public static final String DESK_PHONE_PASSWORD = "desk_phones.centrex_pass_enc";

        private Aad() {}
    }

    public static String encrypt(byte[] key, String aad, String plaintext) { return encryptWithNonce(key, aad, plaintext, Codec.random(NONCE_LEN)); }

    /** Package-private for known-answer tests only; production nonces are always fresh. */
    static String encryptWithNonce(byte[] key, String aad, String plaintext, byte[] nonce) {
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(TAG_BITS, nonce));
            c.updateAAD(Codec.utf8(aad));
            byte[] ct = c.doFinal(Codec.utf8(plaintext));
            byte[] out = Arrays.copyOf(nonce, NONCE_LEN + ct.length);
            System.arraycopy(ct, 0, out, NONCE_LEN, ct.length);
            return V1_PREFIX + Codec.b64(out);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("AES-GCM encryption cannot fail for a valid key", e);
        }
    }

    public static Optional<String> decrypt(byte[] key, String aad, String encoded) {
        boolean v1 = encoded.startsWith(V1_PREFIX);
        String body = v1 ? encoded.substring(V1_PREFIX.length()) : encoded;
        Optional<byte[]> raw = Codec.unb64(body);
        if (raw.isEmpty() || raw.get().length <= NONCE_LEN) return Optional.empty();
        byte[] r = raw.get();
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(TAG_BITS, r, 0, NONCE_LEN));
            if (v1) c.updateAAD(Codec.utf8(aad));
            return utf8(c.doFinal(r, NONCE_LEN, r.length - NONCE_LEN));
        } catch (GeneralSecurityException e) {
            return Optional.empty();
        }
    }

    /** String::from_utf8: invalid sequences are a failure, not replacement characters. */
    private static Optional<String> utf8(byte[] b) {
        try {
            return Optional.of(StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(b)).toString());
        } catch (CharacterCodingException e) {
            return Optional.empty();
        }
    }

    /** Keyed digest of a saved payment key (32 hex chars), kept with its test result to tell a changed key apart. */
    public static String secretDigest(byte[] dataKey, String secret) {
        byte[] pepper = Codec.hmacSha256(dataKey, SECRET_DIGEST_LABEL);
        return Codec.hex(Arrays.copyOf(Codec.hmacSha256(pepper, Codec.utf8(secret)), SECRET_DIGEST_BYTES));
    }

    private static String pepperedDigest(byte[] dataKey, byte[] label, String msg) {
        return Codec.hex(Codec.hmacSha256(Codec.hmacSha256(dataKey, label), Codec.utf8(msg)));
    }

    /** Keyed stand-in for a phone kept after account deletion ({@code hmac:<hex>}). */
    public static String phoneDigest(byte[] dataKey, String phone) { return "hmac:" + pepperedDigest(dataKey, PHONE_PEPPER_LABEL, phone); }

    public static String billingKeyDigest(byte[] dataKey, String billingKey) {
        return "hmac:" + pepperedDigest(dataKey, BILLING_PEPPER_LABEL, billingKey);
    }

    public record SealedBillingKey(String sealed, String digest) {}

    /** Stored form of a billing key: AAD-bound ciphertext plus the digest the one-live-card unique index runs on. */
    public static SealedBillingKey sealBillingKey(byte[] dataKey, String billingKey) {
        return new SealedBillingKey(encrypt(dataKey, Aad.BILLING_KEY, billingKey), billingKeyDigest(dataKey, billingKey));
    }

    /** Only the v1 (AAD-bound) format is accepted: plaintext and legacy values are never charged. */
    public static Optional<String> openBillingKey(byte[] dataKey, String stored) {
        if (!stored.startsWith(V1_PREFIX)) return Optional.empty();
        return decrypt(dataKey, Aad.BILLING_KEY, stored);
    }
}
