package malkkeum.api.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** rust: auth.rs password tests, plus Rust-made Argon2 PHC strings in vectors/argon2.json. */
class PasswordsTest {
    private static final JsonNode V = Vectors.load("argon2");

    @Test
    void rustHashesVerify() {
        for (JsonNode v : Vectors.list(V.get("rust_hashes"))) {
            String pw = Vectors.str(v, "password");
            assertTrue(Passwords.verifyPassword(pw, Vectors.str(v, "phc")), Vectors.str(v, "phc"));
            assertFalse(Passwords.verifyPassword(pw + "x", Vectors.str(v, "phc")));
        }
    }

    @Test
    void fixedSaltHashIsRustsPhcString() {
        JsonNode def = Vectors.list(V.get("fixed")).get(0);
        assertEquals("default", Vectors.str(def, "name"));
        assertEquals(Vectors.str(def, "phc"), Passwords.hashWithSalt(Vectors.str(def, "password"), Vectors.hex(def.get("salt"))));
    }

    @Test
    void verifyAgreesWithRustOnEveryVariantAndMalformedString() {
        for (JsonNode v : Vectors.list(V.get("verify"))) {
            assertEquals(v.get("result").booleanValue(), Passwords.verifyPassword(Vectors.str(v, "password"), Vectors.str(v, "phc")), Vectors.str(v, "name"));
        }
    }

    @Test
    void ownHashesRoundTripInRustsFormat() {
        String h = Passwords.hashPassword("correct horse battery");
        assertTrue(h.matches("\\$argon2id\\$v=19\\$m=19456,t=2,p=1\\$[A-Za-z0-9+/]{22}\\$[A-Za-z0-9+/]{43}"), h);
        assertTrue(Passwords.verifyPasswordBlocking("correct horse battery", h));
        assertFalse(Passwords.verifyPassword("wrong", h));
        assertFalse(Passwords.verifyPassword("anything", Passwords.DUMMY_HASH));
    }

    @Test
    void policyMatchesRust() {
        assertEquals(Optional.of("weak_password"), Passwords.checkPasswordPolicy("short-pass1"));
        assertEquals(Optional.of("breached_password"), Passwords.checkPasswordPolicy("MasterBaiting"), "case-insensitive match");
        assertEquals(Optional.empty(), Passwords.checkPasswordPolicy("contortionists"));
        assertTrue(Passwords.breachedSet().size() >= 10_000, "full top-10k list is bundled");
        assertEquals(Optional.of("weak_password"), Passwords.checkPasswordPolicy("가".repeat(100)), "byte cap");
        for (JsonNode v : Vectors.list(Vectors.load("auth").get("password_policy"))) {
            String want = Vectors.str(v, "result");
            assertEquals(want.equals("ok") ? Optional.empty() : Optional.of(want), Passwords.checkPasswordPolicy(Vectors.str(v, "input")), Vectors.str(v, "input"));
        }
    }

    @Test
    void generatedPasswordsAreUniqueAndPassThePolicy() {
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (int i = 0; i < 10_000; i++) {
            String p = Passwords.generate();
            assertTrue(p.matches("([" + Passwords.ALPHABET + "]{4}-){3}[" + Passwords.ALPHABET + "]{4}"), p);
            assertTrue(seen.add(p), "repeated: " + p);
        }
        assertEquals(56, Passwords.ALPHABET.length());
        assertEquals(56, Passwords.ALPHABET.chars().distinct().count());
        for (char c : "0O1lI".toCharArray()) assertTrue(Passwords.ALPHABET.indexOf(c) < 0, "no look-alike " + c);
        String one = seen.iterator().next();
        assertEquals(Optional.empty(), Passwords.checkPasswordPolicy(one));
        // Every symbol shows up: no position is stuck on part of the alphabet.
        assertEquals(56, String.join("", seen).replace("-", "").chars().distinct().count());
    }
}
