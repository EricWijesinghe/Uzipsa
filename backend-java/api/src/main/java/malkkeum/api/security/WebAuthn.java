package malkkeum.api.security;

import java.net.URI;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.SerdeJson;

/**
 * Web passkeys (WebAuthn Level 2, attestation "none", user verification required) for developer and admin sign-in and
 * step-up. The browser hands over the credential's public key as SubjectPublicKeyInfo
 * ({@code AuthenticatorAttestationResponse.getPublicKey()}), so no CBOR or COSE parsing happens here: registration
 * checks the client data, the relying-party hash, the flags and that the authenticator data names the same credential id.
 */
// shortcut: hand-written against the spec because the build resolves dependencies offline and the plan's
// com.yubico:webauthn-server-core is not cached; swap to it when attestation (device trust) is needed. Native console apps
// (M5.1) send the same assertion shapes; iOS reports the https origin, Android its app-signing key (APK_ORIGIN).
public final class WebAuthn {
    public static final int ES256 = -7;
    public static final int EDDSA = -8;
    public static final int RS256 = -257;
    /** Order offered to the browser (pubKeyCredParams). */
    public static final List<Integer> ALGORITHMS = List.of(ES256, EDDSA, RS256);
    public static final int CHALLENGE_BYTES = 32;
    static final int FLAG_UP = 0x01;
    static final int FLAG_UV = 0x04;
    static final int FLAG_AT = 0x40;
    private static final int RP_HASH_LEN = 32;
    private static final int HEADER_LEN = RP_HASH_LEN + 1 + 4;
    private static final int AAGUID_LEN = 16;
    private static final int EC_P256_BITS = 256;
    private static final int RSA_MIN_BITS = 2048;

    private WebAuthn() {}

    /** Origin prefix Android's Credential Manager reports for a native app: the SHA-256 of its signing certificate, base64url. */
    static final String APK_ORIGIN = "android:apk-key-hash:";

    /**
     * Where the ceremony may come from: the console host ({@code rpId}) over https, plain http on localhost / a dev
     * server, or (native console apps, M5.1) an Android app signed with one of {@code apkKeyHashes}.
     */
    public record Origin(String rpId, boolean allowHttp, List<String> apkKeyHashes) {
        public Origin {
            apkKeyHashes = List.copyOf(apkKeyHashes);
        }

        public Origin(String rpId, boolean allowHttp) { this(rpId, allowHttp, List.of()); }
    }

    /** The {@code android:apk-key-hash} value for a signing certificate's SHA-256 fingerprint ({@code AB:CD:...}). */
    public static String apkKeyHash(String fingerprint) {
        return Codec.b64url(java.util.HexFormat.ofDelimiter(":").parseHex(fingerprint));
    }

    /** Checks a registration; returns the authenticator's starting signature counter. Any failure is 400 passkey_invalid. */
    public static long verifyRegistration(Origin o, String challenge, byte[] clientDataJson, byte[] authData, byte[] credentialId, byte[] spki, int alg) {
        clientData(o, "webauthn.create", challenge, clientDataJson);
        int flags = header(o, authData);
        if ((flags & FLAG_AT) == 0 || authData.length < HEADER_LEN + AAGUID_LEN + 2) throw invalid();
        int at = HEADER_LEN + AAGUID_LEN;
        int idLen = ((authData[at] & 0xff) << 8) | (authData[at + 1] & 0xff);
        at += 2;
        if (idLen == 0 || authData.length < at + idLen || !Arrays.equals(Arrays.copyOfRange(authData, at, at + idLen), credentialId)) throw invalid();
        publicKey(spki, alg);
        return signCount(authData);
    }

    /** Checks a sign-in or step-up assertion against the stored key; returns the new signature counter. */
    public static long verifyAssertion(Origin o, String challenge, byte[] clientDataJson, byte[] authData, byte[] signature, byte[] spki, int alg) {
        clientData(o, "webauthn.get", challenge, clientDataJson);
        header(o, authData);
        try {
            Signature s = Signature.getInstance(switch (alg) {
                case ES256 -> "SHA256withECDSA";
                case EDDSA -> "Ed25519";
                case RS256 -> "SHA256withRSA";
                default -> throw invalid();
            });
            s.initVerify(publicKey(spki, alg));
            s.update(authData);
            s.update(Codec.sha256(clientDataJson));
            if (!s.verify(signature)) throw invalid();
        } catch (GeneralSecurityException e) {
            throw invalid();
        }
        return signCount(authData);
    }

    /**
     * A counter that does not move forward means a cloned authenticator; zero on both sides means the authenticator
     * keeps no counter (most synced passkeys).
     */
    public static boolean counterOk(long stored, long next) { return (stored == 0 && next == 0) || next > stored; }

    /** The parsed key, refused unless it is P-256, Ed25519 or RSA of at least 2048 bits and matches {@code alg}. */
    public static PublicKey publicKey(byte[] spki, int alg) {
        try {
            X509EncodedKeySpec spec = new X509EncodedKeySpec(spki);
            return switch (alg) {
                case ES256 -> {
                    PublicKey k = KeyFactory.getInstance("EC").generatePublic(spec);
                    if (!(k instanceof ECPublicKey ec) || ec.getParams().getCurve().getField().getFieldSize() != EC_P256_BITS) throw invalid();
                    yield k;
                }
                case EDDSA -> KeyFactory.getInstance("Ed25519").generatePublic(spec);
                case RS256 -> {
                    PublicKey k = KeyFactory.getInstance("RSA").generatePublic(spec);
                    if (!(k instanceof RSAPublicKey rsa) || rsa.getModulus().bitLength() < RSA_MIN_BITS) throw invalid();
                    yield k;
                }
                default -> throw invalid();
            };
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw invalid();
        }
    }

    private static void clientData(Origin o, String type, String challenge, byte[] json) {
        Object c;
        try {
            c = SerdeJson.parse(new String(json, java.nio.charset.StandardCharsets.UTF_8));
        } catch (RuntimeException e) {
            throw invalid();
        }
        if (!(c instanceof Map<?, ?> m)) throw invalid();
        if (!type.equals(m.get("type")) || !(m.get("challenge") instanceof String got) || !(m.get("origin") instanceof String origin)) throw invalid();
        if (!Codec.ctEq(Codec.utf8(got), Codec.utf8(challenge))) throw invalid();
        if (Boolean.TRUE.equals(m.get("crossOrigin")) || !originOk(o, origin)) throw invalid();
    }

    static boolean originOk(Origin o, String origin) {
        if (origin.startsWith(APK_ORIGIN)) return o.apkKeyHashes().contains(origin.substring(APK_ORIGIN.length()));
        URI u;
        try {
            u = new URI(origin);
        } catch (java.net.URISyntaxException e) {
            return false;
        }
        if (u.getHost() == null || !u.getHost().equalsIgnoreCase(o.rpId()) || u.getRawPath() != null && !u.getRawPath().isEmpty()) return false;
        return "https".equals(u.getScheme()) || "http".equals(u.getScheme()) && (o.allowHttp() || "localhost".equalsIgnoreCase(o.rpId()));
    }

    /** RP id hash, user present and user verified; returns the flags byte. */
    private static int header(Origin o, byte[] authData) {
        if (authData == null || authData.length < HEADER_LEN) throw invalid();
        byte[] want = Codec.sha256(Codec.utf8(o.rpId().toLowerCase(java.util.Locale.ROOT)));
        if (!Codec.ctEq(Arrays.copyOfRange(authData, 0, RP_HASH_LEN), want)) throw invalid();
        int flags = authData[RP_HASH_LEN] & 0xff;
        if ((flags & FLAG_UP) == 0 || (flags & FLAG_UV) == 0) throw invalid();
        return flags;
    }

    private static long signCount(byte[] authData) { return Integer.toUnsignedLong(ByteBuffer.wrap(authData, RP_HASH_LEN + 1, 4).getInt()); }

    private static ApiError invalid() { return ApiError.badRequest("passkey_invalid"); }
}
