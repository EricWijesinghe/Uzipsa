package malkkeum.api.integrations;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.security.Codec;
import org.junit.jupiter.api.Test;

/**
 * vectors/money.json, written by the Rust api crate (parity/vectors-rs gen): Rust-sealed JWEs open in Java, and Java
 * gives Rust's verdict on every damaged JWE, key, webhook signature, payout answer, error status, bank name and account
 * fingerprint.
 */
class MoneyVectorsTest {
    @SuppressWarnings("unchecked")
    static Map<String, Object> money() throws IOException {
        try (InputStream in = MoneyVectorsTest.class.getResourceAsStream("/vectors/money.json")) {
            return (Map<String, Object>) SerdeJson.parse(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        }
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> list(String name) throws IOException {
        List<Map<String, Object>> out = (List<Map<String, Object>>) money().get(name);
        assertFalse(out.isEmpty(), name);
        return out;
    }

    static final byte[] KEY = TossJwe.keyBytes("0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef").orElseThrow();

    /** {"ok": v} or {"err": message} for a call, as the generator writes it. */
    interface Call { Object run() throws Exception; }

    static Map<String, Object> outcome(Call c) {
        Map<String, Object> m = new LinkedHashMap<>();
        try {
            m.put("ok", c.run());
        } catch (ProviderError e) {
            m.put("err", e.getMessage());
        } catch (TossJwe.JweError e) {
            m.put("err", e.getMessage());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return m;
    }

    @Test
    void rustSealedBodiesOpen() throws Exception {
        for (Map<String, Object> e : list("jwe_sealed")) {
            Object opened = TossJwe.open(TossJwe.keyBytes((String) e.get("key")).orElseThrow(), (String) e.get("jwe"));
            assertEquals(e.get("plaintext"), SerdeJson.write(opened));
        }
    }

    @Test
    void openVerdictsMatch() throws Exception {
        for (Map<String, Object> e : list("jwe_open")) {
            Map<String, Object> got = outcome(() -> SerdeJson.write(TossJwe.open(KEY, (String) e.get("jwe"))));
            Map<String, Object> want = new LinkedHashMap<>(e);
            want.remove("jwe");
            assertEquals(want, got, (String) e.get("jwe"));
        }
    }

    @Test
    void keyVerdictsMatch() throws Exception {
        for (Map<String, Object> e : list("jwe_keys")) assertEquals(e.get("ok"), TossJwe.keyBytes((String) e.get("key")).isPresent(), (String) e.get("key"));
    }

    @Test
    void webhookVerdictsMatch() throws Exception {
        for (Map<String, Object> e : list("webhook")) {
            assertEquals(e.get("ok"), TossWebhook.verify((String) e.get("key"), (String) e.get("time"), (String) e.get("header"), Codec.utf8((String) e.get("body"))),
                    e.toString());
        }
    }

    static Map<String, Object> status(PayoutProvider.TransferStatus s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("kind", s.kind());
        if (s.isFailed()) m.put("reason", s.reason());
        return m;
    }

    @Test
    void payoutAnswersParseAlike() throws Exception {
        for (Map<String, Object> e : list("parse")) {
            Object body = e.get("body");
            assertEquals(e.get("sent"), outcome(() -> PayoutProvider.parseSent(body)), "sent " + body);
            assertEquals(e.get("seller"), outcome(() -> List.of(PayoutProvider.parseSeller(body))), "seller " + body);
            assertEquals(e.get("status"), status(PayoutProvider.parseStatus(body)), "status " + body);
        }
        for (Map<String, Object> e : list("find_in_list")) {
            Map<String, Object> got = outcome(() -> {
                List<Object> out = new ArrayList<>();
                for (PayoutProvider.Found f : PayoutProvider.findInList(e.get("body"), "ours")) out.add(List.of(f.id(), status(f.status())));
                return out;
            });
            Map<String, Object> want = new LinkedHashMap<>(e);
            want.remove("body");
            assertEquals(want, got, e.get("body").toString());
        }
        for (Map<String, Object> e : list("read_body")) {
            Map<String, Object> want = new LinkedHashMap<>(e);
            want.remove("text");
            assertEquals(want, outcome(() -> PayoutProvider.readBody((String) e.get("text"), KEY)), (String) e.get("text"));
        }
    }

    @Test
    void errorStatusesClassifyAlike() throws Exception {
        for (Map<String, Object> e : list("classify")) {
            int status = ((Long) e.get("status")).intValue();
            ProviderError err = PayoutProvider.classify(status, e.get("body"));
            assertEquals(e.get("err"), err.getMessage(), "classify " + status);
            assertEquals(e.get("lookup"), PayoutProvider.lookupError(err).getMessage(), "lookup " + status);
        }
    }

    @Test
    void banksAndFingerprintsMatch() throws Exception {
        for (Map<String, Object> e : list("banks")) assertEquals(e.get("code"), PayoutProvider.bankCode((String) e.get("name")).orElse(null), (String) e.get("name"));
        for (Map<String, Object> e : list("fingerprints")) {
            assertEquals(e.get("fp"), PayoutProvider.accountFingerprint((String) e.get("bank"), (String) e.get("account"), (String) e.get("holder")));
        }
    }
}
