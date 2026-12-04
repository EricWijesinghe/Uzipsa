package malkkeum.api.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** rust: ratelimit.rs and lockout.rs tests, plus IP text forms, buckets and lockout keys from vectors/net.json. */
class NetTest {
    private static final JsonNode V = Vectors.load("net");
    private static final long SEC = 1_000_000_000L;

    private static Ip ip(String s) { return Ip.parse(s).orElseThrow(); }

    @Test
    void ipParseDisplayCanonicalAndNetworkMatchRust() {
        for (JsonNode v : Vectors.list(V.get("ips"))) {
            String in = Vectors.str(v, "input");
            Optional<String> display = Vectors.opt(v.get("display"));
            Optional<Ip> got = Ip.parse(in);
            assertEquals(display, got.map(Ip::toString), in);
            if (got.isPresent()) {
                assertEquals(Vectors.str(v, "canonical"), got.get().toCanonical().toString(), in);
                assertEquals(Vectors.str(v, "network"), RateLimit.networkOf(got.get()), in);
            }
        }
    }

    @Test
    void forwardedAndClientIpMatchRust() {
        for (JsonNode v : Vectors.list(V.get("forwarded"))) {
            assertEquals(Vectors.opt(v.get("result")), RateLimit.forwardedIp(Vectors.str(v, "header")).map(Ip::toString), Vectors.str(v, "header"));
        }
        for (JsonNode v : Vectors.list(V.get("client_ip"))) {
            Ip got = RateLimit.clientIp(Vectors.opt(v.get("peer")).map(NetTest::ip), Vectors.opt(v.get("xff")), v.get("trusted").booleanValue());
            assertEquals(Vectors.str(v, "result"), got.toString(), v.toString());
        }
        assertEquals(Optional.of(ip("::1")), RateLimitFilter.peer("0:0:0:0:0:0:0:1"), "Tomcat's uncompressed form");
        assertEquals(Optional.of(ip("fe80::1")), RateLimitFilter.peer("fe80:0:0:0:0:0:0:1%eth0"), "zone id dropped");
        assertEquals(Optional.empty(), RateLimit.headerText("1.2.3.4 "), "not a visible-ASCII header value");
    }

    @Test
    void bucketsMatchRust() {
        for (JsonNode v : Vectors.list(V.get("buckets"))) {
            String rustName = Vectors.str(v, "bucket"); // Debug form, e.g. AddressSearch
            String want = rustName.replaceAll("([a-z])([A-Z])", "$1_$2").toUpperCase(Locale.ROOT);
            assertEquals(want, RateLimit.bucketFor(Vectors.str(v, "path")).name(), Vectors.str(v, "path"));
        }
        assertTrue(RateLimit.Bucket.AUTH.isDurable() && RateLimit.Bucket.UPLOAD.isDurable());
        assertFalse(RateLimit.Bucket.GENERAL.isDurable() || RateLimit.Bucket.WEBHOOK.isDurable());
    }

    @Test
    void intakeAddressSearchSharesTheAddressBucket() {
        assertEquals(RateLimit.Bucket.ADDRESS_SEARCH, RateLimit.bucketFor("/v1/public/intake/address-search"));
        assertEquals(RateLimit.Bucket.INTAKE, RateLimit.bucketFor("/v1/public/intake/submit"));
        assertEquals(RateLimit.Bucket.INTAKE, RateLimit.bucketFor("/v1/public/intake"));
        assertFalse(RateLimit.Bucket.INTAKE.isDurable());
    }

    @Test
    void adminTemporaryPasswordCountsWithSignInForAnyStaffId() {
        for (String id : List.of("0190a4c2-7b1e-7c3d-9e4f-123456789abc", "x", "%30")) {
            assertEquals(RateLimit.Bucket.AUTH, RateLimit.bucketFor("/v1/admin/staff/" + id + "/temp-password"), id);
        }
        assertEquals(RateLimit.Bucket.AUTH, RateLimit.bucketFor("/v1/admin/staff/x/temp%2Dpassword"), "an escaped spelling routes the same");
        assertEquals(RateLimit.Bucket.AUTH, RateLimit.bucketFor("/v1/admin/st%61ff/x/temp-password"), "an escaped spelling routes the same");
        assertEquals(RateLimit.Bucket.GENERAL, RateLimit.bucketFor("/v1/admin/staff/x/temp-password%3Bx"), "a literal semicolon is another path");
        assertEquals(RateLimit.Bucket.GENERAL, RateLimit.bucketFor("/v1/admin/staff/x/access"), "other staff routes keep the general budget");
        assertEquals(RateLimit.Bucket.GENERAL, RateLimit.bucketFor("/v1/admin/staff//temp-password"), "no id: no route");
        assertEquals(RateLimit.Bucket.GENERAL, RateLimit.bucketFor("/v1/admin/staff/a/b/temp-password"), "one segment only");
        RateLimit.Limiter l = limiter(2, 0);
        Ip a = ip("10.0.0.9");
        assertTrue(l.check(RateLimit.bucketFor("/v1/auth/staff/login"), a, 0));
        assertTrue(l.check(RateLimit.bucketFor("/v1/admin/staff/one/temp-password"), a, 0));
        assertFalse(l.check(RateLimit.bucketFor("/v1/admin/staff/two/temp-password"), a, 0), "sign-in and temporary passwords share one budget");
    }

    @Test
    void teamSignInCodesCountWithSignInButTheClaimPollDoesNot() {
        assertEquals(RateLimit.Bucket.AUTH, RateLimit.bucketFor("/v1/team/auth/verify"));
        assertEquals(RateLimit.Bucket.AUTH, RateLimit.bucketFor("/v1/team/auth/verif%79"), "an escaped spelling routes the same");
        assertEquals(RateLimit.Bucket.GENERAL, RateLimit.bucketFor("/v1/team/auth/claim"), "a waiting phone polls every 10 s");
        assertEquals(RateLimit.Bucket.GENERAL, RateLimit.bucketFor("/v1/team/auth/verify/x"));
        RateLimit.Limiter l = limiter(2, 0);
        Ip a = ip("10.0.0.10");
        assertTrue(l.check(RateLimit.bucketFor("/v1/auth/verify"), a, 0));
        assertTrue(l.check(RateLimit.bucketFor("/v1/team/auth/verify"), a, 0));
        assertFalse(l.check(RateLimit.bucketFor("/v1/team/auth/verify"), a, 0), "customer and team code checks share one budget");
    }

    @Test
    void callDeskWebhooksCountAsWebhooks() {
        for (String p : List.of("/v1/webhooks/delphicom/call-start", "/v1/webhooks/delphicom/call-end", "/v1/webhooks/centrex/ring.html",
                "/v1/webhooks/cleanus/orders")) {
            assertEquals(RateLimit.Bucket.WEBHOOK, RateLimit.bucketFor(p), p);
        }
    }

    @Test
    void intakeAllowsTwentyAnHourPerAddress() {
        long now = 0;
        RateLimit.Limiter l = limiter(5, now);
        Ip a = ip("10.0.0.9");
        for (int i = 0; i < RateLimit.INTAKE_PER_HOUR; i++) assertTrue(l.check(RateLimit.Bucket.INTAKE, a, now + i * SEC));
        assertFalse(l.check(RateLimit.Bucket.INTAKE, a, now + 120 * SEC), "a minute later is still the same hour");
        assertTrue(l.check(RateLimit.Bucket.INTAKE, ip("10.0.0.10"), now + 120 * SEC), "another address has its own budget");
        assertTrue(l.check(RateLimit.Bucket.GENERAL, a, now + 120 * SEC), "the general budget is apart");
        assertFalse(l.check(RateLimit.Bucket.INTAKE, a, now + 3599 * SEC), "the idle sweep keeps the hourly log");
        assertTrue(l.check(RateLimit.Bucket.INTAKE, a, now + 3600 * SEC), "the first hit is an hour old");
    }

    @Test
    void otaAssetDownloadsHaveTheirOwnBucketNotTheManifest() {
        assertEquals(RateLimit.Bucket.APP_UPDATE_ASSET, RateLimit.bucketFor("/v1/app-updates/assets/" + "A".repeat(43)));
        assertEquals(RateLimit.Bucket.GENERAL, RateLimit.bucketFor("/v1/app-updates/manifest"));
        assertFalse(RateLimit.Bucket.APP_UPDATE_ASSET.isDurable());
        RateLimit.Limiter l = limiter(1, 0);
        Ip a = ip("10.0.0.9");
        for (int i = 0; i < 3; i++) assertTrue(l.check(RateLimit.Bucket.APP_UPDATE_ASSET, a, 0));
        assertTrue(l.check(RateLimit.Bucket.GENERAL, a, 0), "asset downloads leave the general budget alone");
    }

    @Test
    void lockoutKeysAndBackoffMatchRust() {
        for (JsonNode v : Vectors.list(V.get("lockout_keys"))) {
            List<Lockout.Key> want = new ArrayList<>();
            v.get("keys").forEach(k -> want.add(new Lockout.Key(Vectors.str(k, "name"), k.get("free").intValue(), k.get("refuse").booleanValue())));
            assertEquals(want, Lockout.keys(Vectors.str(v, "kind"), ip(Vectors.str(v, "ip")), Vectors.str(v, "account")), v.toString());
        }
        for (JsonNode v : Vectors.list(V.get("backoff"))) {
            assertEquals(v.get("secs").longValue(), Lockout.backoff(v.get("fails").longValue(), v.get("free").longValue()).toSeconds(), v.toString());
        }
        assertEquals(Duration.ofSeconds(30), Lockout.backoff(5, 5));
        assertEquals(Duration.ofHours(1), Lockout.backoff(200, 5));
    }

    private static RateLimit.Limiter limiter(long auth, long now) { return new RateLimit.Limiter(new RateLimit.Limits(auth, 2, 2, 2, 2, 3), now); }

    @Test
    void windowAdmitsUpToLimitAndHitsAgeOutOneByOne() {
        long now = 5 * SEC;
        RateLimit.Limiter l = limiter(2, now);
        Ip a = ip("10.0.0.1");
        assertTrue(l.check(RateLimit.Bucket.AUTH, a, now));
        assertTrue(l.check(RateLimit.Bucket.AUTH, a, now + 30 * SEC));
        assertFalse(l.check(RateLimit.Bucket.AUTH, a, now + 59 * SEC));
        assertTrue(l.check(RateLimit.Bucket.AUTH, a, now + 60 * SEC), "the first hit is 60 s old: one slot is back");
        assertFalse(l.check(RateLimit.Bucket.AUTH, a, now + 60 * SEC));
    }

    @Test
    void keysAreIsolatedAndIdleOnesSwept() {
        long now = 0;
        RateLimit.Limiter l = limiter(1, now);
        assertTrue(l.check(RateLimit.Bucket.AUTH, ip("10.0.0.1"), now));
        assertFalse(l.check(RateLimit.Bucket.AUTH, ip("10.0.0.1"), now));
        assertTrue(l.check(RateLimit.Bucket.AUTH, ip("10.0.0.2"), now));
        assertTrue(l.check(RateLimit.Bucket.UPLOAD, ip("10.0.0.1"), now));
        assertTrue(l.check(RateLimit.Bucket.AUTH, ip("::ffff:10.0.0.1"), now), "an IPv4-mapped peer is its own key, as in Rust");
        assertEquals(4, l.trackedKeys());
        assertTrue(l.check(RateLimit.Bucket.GENERAL, ip("10.0.0.3"), now + 61 * SEC));
        assertEquals(1, l.trackedKeys());
        RateLimit.UserLimiter u = new RateLimit.UserLimiter();
        java.util.UUID id = java.util.UUID.randomUUID();
        assertTrue(u.admit(id, 1, now));
        assertFalse(u.admit(id, 1, now + SEC));
        assertTrue(u.admit(id, 1, now + 61 * SEC));
    }

    @Test
    void quotaAndCaddyIncludes() {
        assertTrue(RateLimit.withinQuota(2, 3));
        assertFalse(RateLimit.withinQuota(3, 3));
        assertFalse(RateLimit.withinQuota(0, 0));
        assertTrue(RateLimitFilter.caddyInclude(ip("127.0.0.1"), "/v1/public/seller-info"));
        assertTrue(RateLimitFilter.caddyInclude(ip("::ffff:127.0.0.1"), "/v1/public/seller-info"));
        assertFalse(RateLimitFilter.caddyInclude(ip("127.0.0.1"), "/v1/auth/otp"));
        assertFalse(RateLimitFilter.caddyInclude(ip("203.0.113.9"), "/v1/public/seller-info"));
    }
}
