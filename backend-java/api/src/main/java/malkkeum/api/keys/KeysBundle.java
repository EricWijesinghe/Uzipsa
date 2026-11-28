package malkkeum.api.keys;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Optional;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.security.Codec;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Keys bundle: the two secrets a restore on a fresh server cannot run without (DATA_KEY and JWT_SECRET), sealed under a
 * passphrase the server generates and shows once. File format: "MKK1" | 16-byte PBKDF2 salt | 12-byte nonce |
 * AES-256-GCM ciphertext+tag; key = PBKDF2-HMAC-SHA256(canonical passphrase, salt, 600 000); the magic is the AAD;
 * plaintext {@code {"DATA_KEY":"<64 hex>","JWT_SECRET":"<text>"}} with no other fields. rust: keys_bundle.rs.
 */
public final class KeysBundle {
    static final byte[] MAGIC = Codec.utf8("MKK1");
    private static final int SALT_LEN = 16;
    private static final int NONCE_LEN = 12;
    private static final int HEADER_LEN = MAGIC.length + SALT_LEN + NONCE_LEN;
    private static final int ITERATIONS = 600_000;
    private static final int KEY_LEN = 32;
    private static final int TAG_BITS = 128;
    /** Largest bundle accepted. A real one is a few hundred bytes; the host job blob cap is 4 KB. */
    public static final int MAX_BUNDLE_BYTES = 4096;
    /** Passphrase alphabet: 32 symbols, no 0/1/I/O, so typed characters are not misread. */
    static final String PASS_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    static final int PASS_GROUPS = 5;
    static final int PASS_GROUP_LEN = 4;
    /** serde_json reading: a repeated key or trailing text is an error. */
    private static final JsonMapper STRICT = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    private KeysBundle() {}

    /** Wrong passphrase, damaged or foreign bytes (Invalid), or key material that cannot be bundled (Unusable). */
    public static final class BundleError extends Exception {
        private static final long serialVersionUID = 1L;
        private final boolean unusable;

        private BundleError(boolean unusable) {
            super(unusable ? "key material cannot be bundled" : "bundle could not be opened", null, false, false);
            this.unusable = unusable;
        }

        static BundleError invalid() { return new BundleError(false); }

        static BundleError unusable() { return new BundleError(true); }

        public boolean isUnusable() { return unusable; }
    }

    /** The two allowlisted secrets. Never printed by toString, so they cannot be logged by accident. */
    public static final class Keys {
        private final byte[] dataKey;
        private final String jwtSecret;

        private Keys(byte[] dataKey, String jwtSecret) {
            this.dataKey = dataKey.clone();
            this.jwtSecret = jwtSecret;
        }

        public static Keys fromParts(byte[] dataKey, byte[] jwtSecret) throws BundleError {
            if (dataKey.length != KEY_LEN) throw BundleError.unusable();
            String s;
            try {
                s = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(jwtSecret)).toString();
            } catch (CharacterCodingException e) {
                throw BundleError.unusable();
            }
            if (s.isEmpty() || s.indexOf('\n') >= 0 || s.indexOf('\r') >= 0) throw BundleError.unusable();
            return new Keys(dataKey, s);
        }

        /** Constant-time comparison against the live keys. */
        public boolean matches(byte[] liveDataKey, byte[] liveJwtSecret) {
            boolean keyOk = Codec.ctEq(dataKey, liveDataKey);
            boolean secretOk = Codec.ctEq(Codec.utf8(jwtSecret), liveJwtSecret);
            return keyOk & secretOk;
        }

        /** The two lines {@code api keys-open} prints. Nothing else leaves the process on stdout. */
        public String lines() { return "DATA_KEY=" + Codec.hex(dataKey) + "\nJWT_SECRET=" + jwtSecret + "\n"; }

        @Override public String toString() { return "Keys[redacted]"; }
    }

    /** A new passphrase for display, e.g. {@code ABCD-EFGH-JKLM-NPQR-STUV}, drawn from the OS CSPRNG. */
    public static String newPassphrase() {
        StringBuilder sb = new StringBuilder();
        for (int g = 0; g < PASS_GROUPS; g++) {
            if (g > 0) sb.append('-');
            for (int i = 0; i < PASS_GROUP_LEN; i++) sb.append(PASS_ALPHABET.charAt(Codec.below(PASS_ALPHABET.length())));
        }
        return sb.toString();
    }

    /** What the owner typed, reduced to letters and digits in upper case. Dashes, spaces and case do not matter. */
    static String canonical(String passphrase) {
        StringBuilder sb = new StringBuilder();
        passphrase.codePoints().filter(c -> (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9'))
                .forEach(c -> sb.append(Character.toUpperCase((char) c)));
        return sb.toString();
    }

    /** PBKDF2-HMAC-SHA256 for one 32-byte block (RFC 8018 section 5.2) over the canonical passphrase's bytes. */
    static byte[] derive(String passphrase, byte[] salt) {
        try {
            byte[] pw = Codec.utf8(canonical(passphrase));
            Mac mac = Mac.getInstance("HmacSHA256");
            // An empty canonical passphrase is a valid HMAC key in Rust; SecretKeySpec refuses an empty array, so use one zero byte (same HMAC block).
            mac.init(new SecretKeySpec(pw.length == 0 ? new byte[1] : pw, "HmacSHA256"));
            mac.update(salt);
            byte[] u = mac.doFinal(new byte[] {0, 0, 0, 1});
            byte[] out = u.clone();
            for (int i = 1; i < ITERATIONS; i++) {
                u = mac.doFinal(u);
                for (int j = 0; j < out.length; j++) out[j] ^= u[j];
            }
            return out;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Cipher cipher(int mode, String passphrase, byte[] salt, byte[] nonce) throws GeneralSecurityException {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(mode, new SecretKeySpec(derive(passphrase, salt), "AES"), new GCMParameterSpec(TAG_BITS, nonce));
        c.updateAAD(MAGIC);
        return c;
    }

    /** Seals the keys under {@code passphrase}. Callers open the result again before showing the passphrase. */
    public static byte[] seal(Keys keys, String passphrase) throws BundleError {
        return seal(keys, passphrase, Codec.random(SALT_LEN), Codec.random(NONCE_LEN));
    }

    static byte[] seal(Keys keys, String passphrase, byte[] salt, byte[] nonce) throws BundleError {
        // struct order (serde derive), not sorted: DATA_KEY then JWT_SECRET
        String plain = "{\"DATA_KEY\":" + SerdeJson.write(Codec.hex(keys.dataKey)) + ",\"JWT_SECRET\":" + SerdeJson.write(keys.jwtSecret) + "}";
        byte[] ct;
        try {
            ct = cipher(Cipher.ENCRYPT_MODE, passphrase, salt, nonce).doFinal(Codec.utf8(plain));
        } catch (GeneralSecurityException e) {
            throw BundleError.unusable();
        }
        return ByteBuffer.allocate(HEADER_LEN + ct.length).put(MAGIC).put(salt).put(nonce).put(ct).array();
    }

    /** Opens a bundle made by {@link #seal}. A changed byte, wrong passphrase or malformed plaintext is Invalid. */
    public static Keys open(byte[] bundle, String passphrase) throws BundleError {
        if (bundle.length <= HEADER_LEN || bundle.length > MAX_BUNDLE_BYTES || !Arrays.equals(bundle, 0, MAGIC.length, MAGIC, 0, MAGIC.length)) {
            throw BundleError.invalid();
        }
        byte[] salt = Arrays.copyOfRange(bundle, MAGIC.length, MAGIC.length + SALT_LEN);
        byte[] nonce = Arrays.copyOfRange(bundle, MAGIC.length + SALT_LEN, HEADER_LEN);
        byte[] plain;
        try {
            plain = cipher(Cipher.DECRYPT_MODE, passphrase, salt, nonce).doFinal(bundle, HEADER_LEN, bundle.length - HEADER_LEN);
        } catch (GeneralSecurityException e) {
            throw BundleError.invalid();
        }
        String[] parsed = parsePlain(plain).orElseThrow(BundleError::invalid);
        byte[] dataKey = Codec.unhex(parsed[0]).filter(b -> b.length == KEY_LEN).orElseThrow(BundleError::invalid);
        try {
            return Keys.fromParts(dataKey, Codec.utf8(parsed[1]));
        } catch (BundleError e) {
            throw BundleError.invalid();
        }
    }

    /** serde_json into the deny_unknown_fields struct: exactly the two string fields, each once (or serde's sequence form). */
    static Optional<String[]> parsePlain(byte[] plain) {
        // serde_json::from_slice reads UTF-8 only, with no byte order mark; Jackson would sniff BOMs and UTF-16/32 from bytes.
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(plain)).toString();
        } catch (CharacterCodingException e) {
            return Optional.empty();
        }
        if (text.startsWith("﻿")) return Optional.empty();
        JsonNode v;
        try {
            v = STRICT.readTree(text);
        } catch (RuntimeException e) {
            return Optional.empty();
        }
        if (v == null) return Optional.empty();
        if (v.isArray()) {
            if (v.size() != 2 || !v.get(0).isString() || !v.get(1).isString()) return Optional.empty();
            return wellFormed(v.get(0).stringValue(), v.get(1).stringValue());
        }
        if (!v.isObject() || v.size() != 2) return Optional.empty();
        JsonNode key = v.get("DATA_KEY");
        JsonNode secret = v.get("JWT_SECRET");
        if (key == null || secret == null || !key.isString() || !secret.isString()) return Optional.empty();
        return wellFormed(key.stringValue(), secret.stringValue());
    }

    /** serde_json refuses a lone surrogate escape (a high half without its low half); Jackson keeps it as a lone char. */
    private static Optional<String[]> wellFormed(String... s) {
        for (String x : s) {
            for (int i = 0; i < x.length(); i++) {
                char c = x.charAt(i);
                if (Character.isHighSurrogate(c) && i + 1 < x.length() && Character.isLowSurrogate(x.charAt(i + 1))) {
                    i++;
                } else if (Character.isSurrogate(c)) {
                    return Optional.empty();
                }
            }
        }
        return Optional.of(s);
    }

    /**
     * {@code api keys-open <bundle file>}, run by the host agent. The passphrase comes from KEYS_PASSPHRASE. Prints exactly
     * the two allowlisted lines on success; errors go to stderr without any key material.
     */
    public static int cli(String[] args, PrintStream out, PrintStream err) {
        if (args.length != 2) {
            err.println("usage: api keys-open <bundle file>");
            return 2;
        }
        String passphrase = System.getenv("KEYS_PASSPHRASE");
        if (passphrase == null) {
            err.println("KEYS_PASSPHRASE is not set");
            return 2;
        }
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(Path.of(args[1]));
        } catch (IOException | RuntimeException e) {
            err.println("bundle file cannot be read");
            return 1;
        }
        try {
            out.print(open(bytes, passphrase).lines());
            out.flush();
            return 0;
        } catch (BundleError e) {
            err.println(e.getMessage());
            return 1;
        }
    }
}
