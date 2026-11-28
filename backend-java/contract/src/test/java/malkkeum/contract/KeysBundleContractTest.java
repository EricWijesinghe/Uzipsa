package malkkeum.contract;

import static malkkeum.contract.Common.call;
import static malkkeum.contract.Common.callOwner;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

/**
 * rust: tests/keys_bundle.rs — owner step-up and admin role on every request, the bundle opens with its passphrase and
 * holds the live keys, only a matching upload sets verified_at, and issuing one is audited and texted to the owner.
 * The MKK1 format is opened and sealed here independently (PBKDF2-HMAC-SHA256 600 000, AES-256-GCM, AAD "MKK1").
 */
class KeysBundleContractTest extends AuthSuite {
    static final String PASS = "ABCD-EFGH-JKLM-NPQR-STUV";

    private static byte[] key(String passphrase, byte[] salt) throws Exception {
        StringBuilder canonical = new StringBuilder();
        for (char c : passphrase.toCharArray()) if (c < 128 && Character.isLetterOrDigit(c)) canonical.append(Character.toUpperCase(c));
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(new PBEKeySpec(canonical.toString().toCharArray(), salt, 600_000, 256)).getEncoded();
    }

    /** The bundle's plaintext JSON, or throws when it does not open. */
    static String open(byte[] bundle, String passphrase) throws Exception {
        assertEquals("MKK1", new String(bundle, 0, 4, StandardCharsets.US_ASCII));
        byte[] salt = java.util.Arrays.copyOfRange(bundle, 4, 20);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key(passphrase, salt), "AES"), new GCMParameterSpec(128, bundle, 20, 12));
        c.updateAAD("MKK1".getBytes(StandardCharsets.US_ASCII));
        return new String(c.doFinal(bundle, 32, bundle.length - 32), StandardCharsets.UTF_8);
    }

    static String seal(byte[] dataKey, String jwt, String passphrase) throws Exception {
        return sealPlain(("{\"DATA_KEY\":\"" + HexFormat.of().formatHex(dataKey) + "\",\"JWT_SECRET\":\"" + jwt + "\"}").getBytes(StandardCharsets.UTF_8), passphrase);
    }

    static String sealPlain(byte[] plain, String passphrase) throws Exception {
        byte[] salt = new byte[16];
        byte[] nonce = new byte[12];
        new SecureRandom().nextBytes(salt);
        new SecureRandom().nextBytes(nonce);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key(passphrase, salt), "AES"), new GCMParameterSpec(128, nonce));
        c.updateAAD("MKK1".getBytes(StandardCharsets.US_ASCII));
        byte[] ct = c.doFinal(plain);
        return Base64.getEncoder().encodeToString(ByteBuffer.allocate(32 + ct.length).put("MKK1".getBytes(StandardCharsets.US_ASCII)).put(salt).put(nonce).put(ct).array());
    }

    /** The owner admin. Returns its access token. */
    private static String owner() {
        Object[] s = Common.staffToken("staff_admin");
        Common.makeOwner((UUID) s[1]);
        return (String) s[0];
    }

    @Test
    void everyRequestNeedsAnAdminAndAStepUp() {
        String admin = owner();
        String consultant = (String) Common.staffToken("staff_consultant")[0];
        assertEquals(403, callOwner(app, "POST", "/v1/admin/keys/bundle", consultant, Common.stepupFor(consultant), null).status(), "consultant");
        assertEquals(403, callOwner(app, "POST", "/v1/admin/keys/bundle", admin, null, null).status(), "no step-up header");
        assertEquals(403, callOwner(app, "POST", "/v1/admin/keys/bundle", admin, "not-a-code", null).status(), "malformed step-up");
        assertEquals(403, callOwner(app, "POST", "/v1/admin/keys/verify", admin, null, Map.of("bundle", "", "passphrase", "")).status(), "verify needs one too");
        assertEquals(401, callOwner(app, "GET", "/v1/admin/keys/status", null, null, null).status(), "status needs a token");
        assertEquals(403, callOwner(app, "GET", "/v1/admin/keys/status", consultant, null, null).status(), "status needs an admin");
    }

    @Test
    void bundleOpensAndAMatchingUploadSetsTheCheck() throws Exception {
        String admin = owner();
        Common.Res made = call(app, "POST", "/v1/admin/keys/bundle", admin, null);
        assertEquals(200, made.status(), made.toString());
        String passphrase = made.str("passphrase");
        String bundle = made.str("bundle");
        assertTrue(passphrase.matches("([A-HJ-NP-Z2-9]{4}-){4}[A-HJ-NP-Z2-9]{4}"), passphrase);
        assertTrue(made.str("file_name").matches("keys-\\d{8}\\.mkk"), made.toString());
        String plain = open(Base64.getDecoder().decode(bundle), passphrase);
        String secret = new String(Common.secret(), StandardCharsets.UTF_8);
        assertTrue(plain.matches("\\{\"DATA_KEY\":\"[0-9a-f]{64}\",\"JWT_SECRET\":\"\\Q" + secret + "\\E\"}"), "bundle holds the live keys: " + plain);
        String dataKey = System.getenv("CONTRACT_DATA_KEY");
        if (dataKey != null) assertTrue(plain.contains("\"DATA_KEY\":\"" + dataKey + "\""));

        Common.Res status = call(app, "GET", "/v1/admin/keys/status", admin, null);
        assertEquals(200, status.status());
        assertTrue(status.body().get("verified_at").isNull(), "no check before the upload test");

        Map<String, Object> upload = Map.of("bundle", bundle, "passphrase", passphrase);
        String code = Common.stepupFor(admin);
        Common.Res ok = callOwner(app, "POST", "/v1/admin/keys/verify", admin, code, upload);
        assertEquals(200, ok.status(), ok.toString());
        status = call(app, "GET", "/v1/admin/keys/status", admin, null);
        assertTrue(status.body().get("verified_at").isString(), status.toString());
        assertEquals(ok.str("verified_at"), status.str("verified_at"));
        // Owner actions are single use: the same step-up cannot run a second one.
        assertEquals(403, callOwner(app, "POST", "/v1/admin/keys/verify", admin, code, upload).status(), "a spent step-up is refused");
        assertEquals(200, callOwner(app, "POST", "/v1/admin/keys/verify", admin, Common.stepupFor(admin), upload).status(), "a fresh step-up runs the next owner action");
        // loosely typed passphrase, whitespace around the base64
        assertEquals(200, callOwner(app, "POST", "/v1/admin/keys/verify", admin, Common.stepupFor(admin),
                Map.of("bundle", " \n" + bundle + "\t", "passphrase", passphrase.toLowerCase().replace("-", " "))).status());
    }

    @Test
    void issuingABundleIsAuditedAndTextedToTheOwner() {
        String admin = owner();
        Common.exec("UPDATE staff SET phone = '01012345678', alert_phone = '01087654321' WHERE is_owner");
        Common.Res made = call(app, "POST", "/v1/admin/keys/bundle", admin, null);
        assertEquals(200, made.status(), made.toString());
        assertEquals(1, Common.count("SELECT count(*) FROM audit_log WHERE action = 'owner.keys_bundle_issued'"));
        List<String> phones = new ArrayList<>();
        for (List<Object> r : Common.rows("SELECT phone FROM notification_outbox WHERE kind = 'owner.keys_bundle' ORDER BY phone")) phones.add((String) r.get(0));
        assertEquals(List.of("01012345678", "01087654321"), phones, "sign-in phone and alert phone");
    }

    @Test
    void uploadOfOtherKeysLeavesTheCheckUnset() throws Exception {
        String admin = owner();
        byte[] other = new byte[32];
        java.util.Arrays.fill(other, (byte) 9);
        Common.Res r = call(app, "POST", "/v1/admin/keys/verify", admin, Map.of("bundle", seal(other, "x".repeat(40), PASS), "passphrase", PASS));
        assertEquals(400, r.status());
        assertEquals("keys_mismatch", r.code());
        assertTrue(call(app, "GET", "/v1/admin/keys/status", admin, null).body().get("verified_at").isNull());
    }

    @Test
    void uploadWithTheWrongPassphraseIsRefused() throws Exception {
        String admin = owner();
        Common.Res r = call(app, "POST", "/v1/admin/keys/verify", admin, Map.of("bundle", seal(new byte[32], "x", PASS), "passphrase", "ZZZZ-ZZZZ-ZZZZ-ZZZZ-ZZZZ"));
        assertEquals(400, r.status());
        assertEquals("keys_not_opened", r.code());
        assertEquals("keys_not_opened", call(app, "POST", "/v1/admin/keys/verify", admin, Map.of("bundle", "not base64!", "passphrase", PASS)).code());
    }

    /** serde_json reads the plaintext as UTF-8 with no byte order mark: other encodings of the same keys do not open. */
    @Test
    void onlyAPlainUtf8PlaintextOpens() throws Exception {
        String admin = owner();
        String json = "{\"DATA_KEY\":\"" + "09".repeat(32) + "\",\"JWT_SECRET\":\"" + "x".repeat(40) + "\"}";
        Map<String, byte[]> encodings = new java.util.LinkedHashMap<>();
        encodings.put("utf-8 with bom", ("﻿" + json).getBytes(StandardCharsets.UTF_8));
        encodings.put("utf-16le", json.getBytes(StandardCharsets.UTF_16LE));
        encodings.put("utf-16be", json.getBytes(StandardCharsets.UTF_16BE));
        encodings.put("utf-32be", json.getBytes(java.nio.charset.Charset.forName("UTF-32BE")));
        for (Map.Entry<String, byte[]> e : encodings.entrySet()) {
            Common.Res r = call(app, "POST", "/v1/admin/keys/verify", admin, Map.of("bundle", sealPlain(e.getValue(), PASS), "passphrase", PASS));
            assertEquals(400, r.status(), e.getKey());
            assertEquals("keys_not_opened", r.code(), e.getKey());
        }
        Common.Res plain = call(app, "POST", "/v1/admin/keys/verify", admin, Map.of("bundle", sealPlain(json.getBytes(StandardCharsets.UTF_8), PASS), "passphrase", PASS));
        assertEquals("keys_mismatch", plain.code(), "the same keys as plain UTF-8 open (and are not the live keys)");
    }
}
