package malkkeum.api.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import malkkeum.api.core.ApiError;
import org.junit.jupiter.api.Test;

/** WebAuthn registration and assertion checks with keys made here, as a browser authenticator would sign. */
public class WebAuthnTest {
    static final WebAuthn.Origin ORIGIN = new WebAuthn.Origin("work.example.com", false);
    static final String CHALLENGE = "c2FtcGxlLWNoYWxsZW5nZS0wMTIzNDU2Nzg5YWJjZGVm";
    static final byte[] CRED = {1, 2, 3, 4, 5, 6, 7, 8};

    /** A test authenticator: one key, its credential id, and the data a browser hands over. */
    public record Authenticator(KeyPair keys, String alg, int cose, byte[] credentialId) {
        public static Authenticator es256(byte[] credentialId) throws Exception {
            KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
            g.initialize(new ECGenParameterSpec("secp256r1"));
            return new Authenticator(g.generateKeyPair(), "SHA256withECDSA", WebAuthn.ES256, credentialId);
        }

        public byte[] spki() { return keys.getPublic().getEncoded(); }

        public static byte[] clientData(String type, String challenge, String origin) {
            return Codec.utf8("{\"type\":\"" + type + "\",\"challenge\":\"" + challenge + "\",\"origin\":\"" + origin + "\",\"crossOrigin\":false}");
        }

        public static byte[] authData(String rpId, int flags, long count, byte[] attestedCredential) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.writeBytes(Codec.sha256(Codec.utf8(rpId)));
            out.write(flags);
            out.writeBytes(ByteBuffer.allocate(4).putInt((int) count).array());
            if (attestedCredential != null) {
                out.writeBytes(new byte[16]);
                out.writeBytes(new byte[] {(byte) (attestedCredential.length >> 8), (byte) attestedCredential.length});
                out.writeBytes(attestedCredential);
            }
            return out.toByteArray();
        }

        public byte[] sign(byte[] authData, byte[] clientData) throws Exception {
            Signature s = Signature.getInstance(alg);
            s.initSign(keys.getPrivate());
            s.update(authData);
            s.update(Codec.sha256(clientData));
            return s.sign();
        }
    }

    private static final int UP_UV = WebAuthn.FLAG_UP | WebAuthn.FLAG_UV;

    private static String code(Runnable r) { return assertThrows(ApiError.class, r::run).code(); }

    @Test
    void registrationChecksClientDataRpFlagsAndCredentialId() throws Exception {
        Authenticator a = Authenticator.es256(CRED);
        byte[] cd = Authenticator.clientData("webauthn.create", CHALLENGE, "https://work.example.com");
        byte[] ad = Authenticator.authData("work.example.com", UP_UV | WebAuthn.FLAG_AT, 7, CRED);
        assertEquals(7, WebAuthn.verifyRegistration(ORIGIN, CHALLENGE, cd, ad, CRED, a.spki(), WebAuthn.ES256));

        assertEquals("passkey_invalid", code(() -> WebAuthn.verifyRegistration(ORIGIN, "other", cd, ad, CRED, a.spki(), WebAuthn.ES256)), "challenge");
        byte[] get = Authenticator.clientData("webauthn.get", CHALLENGE, "https://work.example.com");
        assertEquals("passkey_invalid", code(() -> WebAuthn.verifyRegistration(ORIGIN, CHALLENGE, get, ad, CRED, a.spki(), WebAuthn.ES256)), "type");
        byte[] evil = Authenticator.clientData("webauthn.create", CHALLENGE, "https://work.example.com.evil.io");
        assertEquals("passkey_invalid", code(() -> WebAuthn.verifyRegistration(ORIGIN, CHALLENGE, evil, ad, CRED, a.spki(), WebAuthn.ES256)), "origin");
        byte[] otherRp = Authenticator.authData("example.com", UP_UV | WebAuthn.FLAG_AT, 0, CRED);
        assertEquals("passkey_invalid", code(() -> WebAuthn.verifyRegistration(ORIGIN, CHALLENGE, cd, otherRp, CRED, a.spki(), WebAuthn.ES256)), "rp id");
        byte[] noUv = Authenticator.authData("work.example.com", WebAuthn.FLAG_UP | WebAuthn.FLAG_AT, 0, CRED);
        assertEquals("passkey_invalid", code(() -> WebAuthn.verifyRegistration(ORIGIN, CHALLENGE, cd, noUv, CRED, a.spki(), WebAuthn.ES256)), "user verification");
        assertEquals("passkey_invalid", code(() -> WebAuthn.verifyRegistration(ORIGIN, CHALLENGE, cd, ad, new byte[] {9}, a.spki(), WebAuthn.ES256)), "credential id");
        assertEquals("passkey_invalid", code(() -> WebAuthn.verifyRegistration(ORIGIN, CHALLENGE, cd, ad, CRED, a.spki(), WebAuthn.RS256)), "algorithm");
        assertEquals("passkey_invalid", code(() -> WebAuthn.verifyRegistration(ORIGIN, CHALLENGE, cd, ad, CRED, new byte[] {1, 2}, WebAuthn.ES256)), "key");
        byte[] broken = Codec.utf8("{not json");
        assertEquals("passkey_invalid", code(() -> WebAuthn.verifyRegistration(ORIGIN, CHALLENGE, broken, ad, CRED, a.spki(), WebAuthn.ES256)), "client data");
    }

    @Test
    void assertionChecksSignatureAndFlags() throws Exception {
        Authenticator a = Authenticator.es256(CRED);
        byte[] cd = Authenticator.clientData("webauthn.get", CHALLENGE, "https://work.example.com");
        byte[] ad = Authenticator.authData("work.example.com", UP_UV, 8, null);
        byte[] sig = a.sign(ad, cd);
        assertEquals(8, WebAuthn.verifyAssertion(ORIGIN, CHALLENGE, cd, ad, sig, a.spki(), WebAuthn.ES256));

        Authenticator other = Authenticator.es256(CRED);
        assertEquals("passkey_invalid", code(() -> WebAuthn.verifyAssertion(ORIGIN, CHALLENGE, cd, ad, sig, other.spki(), WebAuthn.ES256)), "another key");
        byte[] tampered = ad.clone();
        tampered[36] = 9;
        assertEquals("passkey_invalid", code(() -> WebAuthn.verifyAssertion(ORIGIN, CHALLENGE, cd, tampered, sig, a.spki(), WebAuthn.ES256)), "signed data changed");
        byte[] noUp = Authenticator.authData("work.example.com", WebAuthn.FLAG_UV, 9, null);
        byte[] sig2 = a.sign(noUp, cd);
        assertEquals("passkey_invalid", code(() -> WebAuthn.verifyAssertion(ORIGIN, CHALLENGE, cd, noUp, sig2, a.spki(), WebAuthn.ES256)), "user present");
        assertEquals("passkey_invalid", code(() -> WebAuthn.verifyAssertion(ORIGIN, CHALLENGE, cd, ad, new byte[] {0}, a.spki(), WebAuthn.ES256)), "garbage signature");
    }

    @Test
    void ed25519AndCounters() throws Exception {
        KeyPair k = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        Authenticator a = new Authenticator(k, "Ed25519", WebAuthn.EDDSA, CRED);
        byte[] cd = Authenticator.clientData("webauthn.get", CHALLENGE, "https://work.example.com");
        byte[] ad = Authenticator.authData("work.example.com", UP_UV, 0, null);
        assertEquals(0, WebAuthn.verifyAssertion(ORIGIN, CHALLENGE, cd, ad, a.sign(ad, cd), a.spki(), WebAuthn.EDDSA));

        assertTrue(WebAuthn.counterOk(0, 0), "no counter kept");
        assertTrue(WebAuthn.counterOk(4, 5));
        assertFalse(WebAuthn.counterOk(5, 5), "a counter that does not move is a clone");
        assertFalse(WebAuthn.counterOk(5, 0));
    }

    @Test
    void originsNeedHttpsOnTheRpHostExceptLocalhostOrDev() {
        assertTrue(WebAuthn.originOk(ORIGIN, "https://work.example.com"));
        assertTrue(WebAuthn.originOk(ORIGIN, "https://WORK.example.com:8443"));
        assertFalse(WebAuthn.originOk(ORIGIN, "http://work.example.com"));
        assertFalse(WebAuthn.originOk(ORIGIN, "https://example.com"));
        assertFalse(WebAuthn.originOk(ORIGIN, "https://work.example.com/path"));
        assertFalse(WebAuthn.originOk(ORIGIN, "not a url"));
        assertTrue(WebAuthn.originOk(new WebAuthn.Origin("localhost", false), "http://localhost:8081"));
        assertTrue(WebAuthn.originOk(new WebAuthn.Origin("192.168.0.5", true), "http://192.168.0.5:8080"));
    }

    @Test
    void androidAppOriginsCountOnlyForListedSigningKeys() {
        String fp = String.join(":", java.util.Collections.nCopies(32, "AB"));
        String hash = WebAuthn.apkKeyHash(fp);
        assertEquals("q6urq6urq6urq6urq6urq6urq6urq6urq6urq6urq6s", hash);
        WebAuthn.Origin apps = new WebAuthn.Origin("work.example.com", false, java.util.List.of(hash));
        assertTrue(WebAuthn.originOk(apps, "android:apk-key-hash:" + hash));
        assertTrue(WebAuthn.originOk(apps, "https://work.example.com"));
        assertFalse(WebAuthn.originOk(apps, "android:apk-key-hash:" + hash.substring(1)));
        assertFalse(WebAuthn.originOk(ORIGIN, "android:apk-key-hash:" + hash));
        assertFalse(WebAuthn.originOk(apps, "android:apk-key-hash:"));
    }
}
