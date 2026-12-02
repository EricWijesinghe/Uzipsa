package malkkeum.api.security;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.RustStr;
import org.bouncycastle.crypto.generators.Argon2BytesGenerator;
import org.bouncycastle.crypto.params.Argon2Parameters;

/**
 * Staff passwords: Argon2id PHC strings as argon2 0.5.3 {@code Argon2::default()} writes them, verified with the
 * parameters in the string (as password-hash's {@code PasswordVerifier} does), plus the length and breached-list policy.
 * rust: auth.rs (hash_password, verify_password, verify_password_blocking, check_password_policy).
 */
public final class Passwords {
    public static final int MIN_PASSWORD_CHARS = 12;
    public static final int MAX_PASSWORD_BYTES = 256;
    /** Timing equalizer for unknown staff emails; verifies to false (rust: routes/auth.rs DUMMY_HASH). */
    public static final String DUMMY_HASH = "$argon2id$v=19$m=19456,t=2,p=1$c2FsdHNhbHRzYWx0$0000000000000000000000000000000000000000000";
    private static final int DEFAULT_M = 19 * 1024;
    private static final int DEFAULT_T = 2;
    private static final int DEFAULT_P = 1;
    private static final int OUTPUT_LEN = 32;
    private static final int SALT_BYTES = 16;
    private static final int SYNC_POINTS = 4;
    private static final int MAX_P = 0xFFFFFF;
    private static final int MIN_SALT_BYTES = 8;
    private static final int MIN_SALT_CHARS = 4;
    private static final int MAX_B64_FIELD = 64;
    private static final int MIN_OUTPUT = 10;
    private static final int MAX_OUTPUT = 64;
    private static final int MAX_KEYID = 8;
    private static final int MAX_DATA = 32;
    private static final int CONCURRENCY = 4;
    private static final Pattern IDENT = Pattern.compile("[a-z0-9-]{1,32}");
    private static final Pattern VALUE = Pattern.compile("[A-Za-z0-9/+.-]{1,64}");
    private static final Pattern B64_CHARS = Pattern.compile("[A-Za-z0-9/+]*");
    private static final Map<String, Integer> TYPES = Map.of(
            "argon2d", Argon2Parameters.ARGON2_d, "argon2i", Argon2Parameters.ARGON2_i, "argon2id", Argon2Parameters.ARGON2_id);
    private static final Semaphore LIMIT = new Semaphore(CONCURRENCY);
    /** Password checks running or waiting for {@link #LIMIT} at once; each holds one of the 100 request threads. */
    static final int MAX_PENDING = 16;
    private static final Semaphore PENDING = new Semaphore(MAX_PENDING);
    private static volatile Set<String> breached;
    /** Temporary passwords: no 0/O or 1/l/I, so they read aloud and type cleanly (56 symbols). */
    static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789";
    private static final int GROUPS = 4;
    private static final int GROUP_CHARS = 4;

    private Passwords() {}

    /** A temporary password: 16 random symbols (about 93 bits) in groups of four, {@code xxxx-xxxx-xxxx-xxxx}, dashes included. */
    public static String generate() {
        StringBuilder b = new StringBuilder(GROUPS * (GROUP_CHARS + 1) - 1);
        for (int i = 0; i < GROUPS * GROUP_CHARS; i++) {
            if (i > 0 && i % GROUP_CHARS == 0) b.append('-');
            b.append(ALPHABET.charAt(Codec.below(ALPHABET.length())));
        }
        return b.toString();
    }

    public static String hashPassword(String password) { return hashWithSalt(password, Codec.random(SALT_BYTES)); }

    static String hashWithSalt(String password, byte[] salt) {
        byte[] out = argon2(Argon2Parameters.ARGON2_id, Argon2Parameters.ARGON2_VERSION_13, DEFAULT_M, DEFAULT_T, DEFAULT_P, salt, null,
                Codec.utf8(password), OUTPUT_LEN);
        return "$argon2id$v=19$m=" + DEFAULT_M + ",t=" + DEFAULT_T + ",p=" + DEFAULT_P + "$" + b64(salt) + "$" + b64(out);
    }

    /** Argon2 is slow and memory-hungry: at most four run at once so a login burst cannot stall other requests. */
    public static boolean verifyPasswordBlocking(String password, String hash) { return capped(() -> verifyPassword(password, hash)); }

    /** hashPassword under the same cap as verifyPasswordBlocking. */
    public static String hashPasswordBlocking(String password) { return capped(() -> hashPassword(password)); }

    /**
     * Runs {@code work} under the Argon2 cap. A waiting caller holds a request thread (a tokio task waits for free in
     * Rust), so past {@link #MAX_PENDING} running or queued checks a sign-in flood is refused (429) instead of filling
     * the Tomcat pool and stalling every route.
     */
    static <T> T capped(java.util.function.Supplier<T> work) {
        if (!PENDING.tryAcquire()) throw ApiError.rateLimited();
        try {
            try {
                LIMIT.acquire();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw ApiError.internal("interrupted waiting for a password check", e);
            }
            try {
                return work.get();
            } finally {
                LIMIT.release();
            }
        } finally {
            PENDING.release();
        }
    }

    /** False for a wrong password and for any string password-hash or argon2 would refuse to parse. */
    public static boolean verifyPassword(String password, String phc) {
        Optional<Parsed> p = parse(phc);
        if (p.isEmpty()) return false;
        Parsed h = p.get();
        byte[] got = argon2(h.type, h.version, h.m, h.t, h.p, h.salt, h.data, Codec.utf8(password), h.hash.length);
        return Codec.ctEq(got, h.hash);
    }

    private record Parsed(int type, int version, int m, int t, int p, byte[] salt, byte[] data, byte[] hash) {}

    /** password-hash 0.5 PasswordHash::new, then argon2's Algorithm/Version/Params checks. */
    private static Optional<Parsed> parse(String s) {
        String[] f = s.split("\\$", -1);
        if (s.isEmpty() || f.length < 2 || !f[0].isEmpty() || !IDENT.matcher(f[1]).matches()) return Optional.empty();
        Integer type = TYPES.get(f[1]);
        int i = 2;
        Integer version = Argon2Parameters.ARGON2_VERSION_13;
        if (i < f.length && f[i].startsWith("v=") && !f[i].contains(",")) {
            Long v = decimal(f[i].substring(2));
            if (v == null) return Optional.empty();
            version = v == 0x10 ? Integer.valueOf(Argon2Parameters.ARGON2_VERSION_10) : v == 0x13 ? Integer.valueOf(Argon2Parameters.ARGON2_VERSION_13) : null;
            i++;
        }
        Map<String, String> params = new HashMap<>();
        if (i < f.length && f[i].contains("=")) {
            for (String pair : f[i].split(",", -1)) {
                int eq = pair.indexOf('=');
                if (eq < 0) return Optional.empty();
                String name = pair.substring(0, eq);
                String value = pair.substring(eq + 1);
                if (!IDENT.matcher(name).matches() || !VALUE.matcher(value).matches() || params.put(name, value) != null) return Optional.empty();
            }
            i++;
        }
        if (i + 2 != f.length) return Optional.empty(); // salt and hash present, nothing after them
        String saltText = f[i];
        if (saltText.length() < MIN_SALT_CHARS || saltText.length() > MAX_B64_FIELD || !B64_CHARS.matcher(saltText).matches()) return Optional.empty();
        Optional<byte[]> hash = unb64(f[i + 1]);
        if (hash.isEmpty() || hash.get().length < MIN_OUTPUT || hash.get().length > MAX_OUTPUT) return Optional.empty();
        if (type == null || version == null) return Optional.empty();
        long m = DEFAULT_M;
        long t = DEFAULT_T;
        long p = DEFAULT_P;
        byte[] data = null;
        for (Map.Entry<String, String> e : params.entrySet()) {
            switch (e.getKey()) {
                case "m" -> m = orNeg(decimal(e.getValue()));
                case "t" -> t = orNeg(decimal(e.getValue()));
                case "p" -> p = orNeg(decimal(e.getValue()));
                case "keyid" -> { // metadata only: not part of the hash input in argon2 0.5
                    Optional<byte[]> k = unb64(e.getValue());
                    if (k.isEmpty() || k.get().length > MAX_KEYID) return Optional.empty();
                }
                case "data" -> {
                    Optional<byte[]> d = unb64(e.getValue());
                    if (d.isEmpty() || d.get().length > MAX_DATA) return Optional.empty();
                    data = d.get();
                }
                default -> { return Optional.empty(); }
            }
        }
        if (m < 2L * SYNC_POINTS || m < p * 2 * SYNC_POINTS || t < 1 || p < 1 || p > MAX_P) return Optional.empty();
        Optional<byte[]> salt = unb64(saltText);
        if (salt.isEmpty() || salt.get().length < MIN_SALT_BYTES) return Optional.empty();
        return Optional.of(new Parsed(type, version, (int) m, (int) t, (int) p, salt.get(), data, hash.get()));
    }

    private static long orNeg(Long v) { return v == null ? -1 : v; }

    /** password-hash Value::decimal: ASCII digits, no leading zero, fits u32. */
    private static Long decimal(String v) {
        if (v.isEmpty() || (v.length() > 1 && v.charAt(0) == '0')) return null;
        for (char c : v.toCharArray()) if (!RustStr.isAsciiDigit(c)) return null;
        if (v.length() > 10) return null;
        long n = Long.parseLong(v);
        return n > 0xFFFF_FFFFL ? null : n;
    }

    private static byte[] argon2(int type, int version, int m, int t, int p, byte[] salt, byte[] data, byte[] password, int outLen) {
        Argon2Parameters.Builder b = new Argon2Parameters.Builder(type).withVersion(version).withMemoryAsKB(m).withIterations(t)
                .withParallelism(p).withSalt(salt);
        if (data != null) b.withAdditional(data);
        Argon2BytesGenerator g = new Argon2BytesGenerator();
        g.init(b.build());
        byte[] out = new byte[outLen];
        g.generateBytes(password, out);
        return out;
    }

    /** PHC "B64": standard alphabet, no padding, canonical trailing bits (base64ct Base64Unpadded). */
    private static String b64(byte[] b) { return Base64.getEncoder().withoutPadding().encodeToString(b); }

    private static Optional<byte[]> unb64(String s) {
        if (!B64_CHARS.matcher(s).matches()) return Optional.empty();
        try {
            byte[] out = Base64.getDecoder().decode(s);
            return b64(out).equals(s) ? Optional.of(out) : Optional.empty();
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /** NIST SP 800-63B: length floor (Unicode scalars), byte cap, and no known-breached value (case-insensitive). */
    public static Optional<String> checkPasswordPolicy(String password) {
        if (password.codePointCount(0, password.length()) < MIN_PASSWORD_CHARS || Codec.utf8(password).length > MAX_PASSWORD_BYTES) {
            return Optional.of("weak_password");
        }
        return breachedSet().contains(RustStr.toLowercase(password)) ? Optional.of("breached_password") : Optional.empty();
    }

    static Set<String> breachedSet() {
        Set<String> s = breached;
        if (s == null) {
            try (InputStream in = Passwords.class.getResourceAsStream("/data/breached_passwords.txt")) {
                if (in == null) throw new IllegalStateException("data/breached_passwords.txt missing from the build");
                s = new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().filter(l -> !l.isEmpty()).collect(Collectors.toUnmodifiableSet());
            } catch (IOException e) {
                throw new IllegalStateException("reading the breached-password list", e);
            }
            breached = s;
        }
        return s;
    }
}
