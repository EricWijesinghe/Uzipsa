package malkkeum.api.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The route table, generated from the Rust spec (the openapi.json packaged from -PrustBackend): every method + path the
 * Rust server mounts is mounted here, and nothing else. Path parameter names are ignored. ROUTES_OUTSIDE_SPEC are the
 * routes Rust mounts but keeps out of the spec; NOT_PORTED_YET are spec routes of later phases, so a route ported early
 * or one dropped by mistake both fail this test.
 */
class RouteTableTest {
    /** SEO and verification files (seo.rs) and the member check-in routes (routes/site.rs), mounted in Rust, not in the spec. */
    private static final Set<String> ROUTES_OUTSIDE_SPEC = Set.of(
            "GET /c/{}/{}", "GET /c/{}/{}/og.svg", "GET /notices.xml", "GET /robots.txt", "GET /sitemap.xml", "GET /{}",
            "POST /v1/member/jobs/{}/check-in", "POST /v1/member/jobs/{}/check-out");

    /** Spec routes owned by later work: routes/admin.rs (bookings, threads, dashboard), /metrics, and phase 7 (money). */
    private static final Set<String> NOT_PORTED_YET = Set.of(
            "GET /metrics",
            "GET /v1/admin/dashboard", "GET /v1/admin/bookings", "GET /v1/admin/bookings/{}", "POST /v1/admin/bookings/{}/cancel",
            "GET /v1/admin/bookings/{}/quotes", "POST /v1/admin/bookings/{}/status", "GET /v1/admin/threads",
            "GET /v1/admin/threads/{}/messages", "POST /v1/admin/threads/{}/messages", "POST /v1/admin/threads/{}/read",
            "GET /v1/admin/checkouts", "GET /v1/admin/finance/export/ledger", "GET /v1/admin/finance/export/monthly",
            "GET /v1/admin/finance/export/payroll", "GET /v1/admin/finance/export/settlements", "GET /v1/admin/finance/export/tax-invoices",
            "POST /v1/admin/finance/export/tax-invoices/re-export", "GET /v1/admin/finance/export/vat", "GET /v1/admin/finance/export/withholding",
            "GET /v1/admin/finance/partners", "GET /v1/admin/finance/series", "GET /v1/admin/finance/services", "GET /v1/admin/finance/summary",
            "GET /v1/admin/finance/tax-invoices", "POST /v1/admin/finance/tax-invoices/{}/issued", "PUT /v1/admin/growth/points",
            "POST /v1/admin/growth/points/adjust", "GET /v1/admin/growth/points/{}", "GET /v1/admin/payment-methods", "PUT /v1/admin/payment-methods",
            "POST /v1/admin/renewals", "GET /v1/admin/renewals", "DELETE /v1/admin/renewals/{}", "PUT /v1/admin/renewals/{}",
            "POST /v1/admin/settlements/partners/{}/tax-type", "GET /v1/admin/settlements/payouts", "GET /v1/admin/settlements/payouts/{}/account",
            "POST /v1/admin/settlements/payouts/{}/not-sent", "POST /v1/admin/settlements/payouts/{}/{}", "POST /v1/admin/settlements/run-payouts",
            "POST /v1/admin/settlements/toss-sellers/{}", "GET /v1/admin/subscriptions", "GET /v1/admin/subscriptions/metrics",
            "GET /v1/admin/subscriptions/policy", "PUT /v1/admin/subscriptions/policy", "GET /v1/admin/subscriptions/{}", "PUT /v1/admin/subscriptions/{}",
            "POST /v1/admin/subscriptions/{}/pause", "POST /v1/admin/subscriptions/{}/resume", "POST /v1/bookings/{}/balance",
            "POST /v1/bookings/{}/deposit", "GET /v1/checkouts", "POST /v1/checkouts", "POST /v1/checkouts/{}/confirm",
            "PUT /v1/checkouts/{}/tax-invoice", "POST /v1/checkouts/{}/toss-confirm", "GET /v1/me/payment-methods", "POST /v1/me/payment-methods",
            "GET /v1/me/payment-methods/setup", "DELETE /v1/me/payment-methods/{}", "GET /v1/me/points", "GET /v1/me/points/ledger",
            "GET /v1/partner/earnings", "GET /v1/partner/subscriptions", "POST /v1/subscriptions", "GET /v1/subscriptions",
            "GET /v1/subscriptions/{}", "POST /v1/subscriptions/{}/cancel", "POST /v1/subscriptions/{}/pause", "POST /v1/subscriptions/{}/resume",
            "POST /v1/subscriptions/{}/visits/{}/reschedule", "POST /v1/subscriptions/{}/visits/{}/skip", "POST /v1/webhooks/toss",
            "POST /v1/webhooks/tosspayments");

    private static String key(String method, String path) { return method + " " + path.replaceAll("\\{[^}]*}", "{}"); }

    private static Set<String> specRoutes() throws IOException {
        try (InputStream in = RouteTableTest.class.getResourceAsStream("/data/openapi.json")) {
            Map<?, ?> paths = (Map<?, ?>) ((Map<?, ?>) SerdeJson.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8))).get("paths");
            Set<String> out = new TreeSet<>();
            paths.forEach((p, ops) -> ((Map<?, ?>) ops).keySet().stream().map(String::valueOf)
                    .filter(m -> Set.of("get", "put", "post", "delete", "patch").contains(m))
                    .forEach(m -> out.add(key(m.toUpperCase(java.util.Locale.ROOT), (String) p))));
            return out;
        }
    }

    private static Set<String> javaRoutes() throws ClassNotFoundException {
        var scan = new ClassPathScanningCandidateComponentProvider(false);
        scan.addIncludeFilter(new AnnotationTypeFilter(RestController.class));
        Set<String> out = new TreeSet<>();
        for (BeanDefinition d : scan.findCandidateComponents("malkkeum.api")) {
            for (Method m : Class.forName(d.getBeanClassName()).getDeclaredMethods()) {
                if (m.getAnnotation(GetMapping.class) instanceof GetMapping a) for (String p : a.value()) out.add(key("GET", p));
                if (m.getAnnotation(PostMapping.class) instanceof PostMapping a) for (String p : a.value()) out.add(key("POST", p));
                if (m.getAnnotation(PutMapping.class) instanceof PutMapping a) for (String p : a.value()) out.add(key("PUT", p));
                if (m.getAnnotation(DeleteMapping.class) instanceof DeleteMapping a) for (String p : a.value()) out.add(key("DELETE", p));
                if (m.getAnnotation(PatchMapping.class) instanceof PatchMapping a) for (String p : a.value()) out.add(key("PATCH", p));
            }
        }
        return out;
    }

    @Test
    void mountsExactlyTheRustRoutes() throws Exception {
        Set<String> spec = specRoutes();
        // The pre-Uzipsa spec (two-factor, PortOne, AI) is not this edition's reference; build with -PrustBackend=<Uzipsa tree>.
        assumeFalse(spec.contains("POST /v1/auth/staff/mfa/verify"), "openapi.json is not the Uzipsa (no-2FA) edition's spec");
        Set<String> expected = new TreeSet<>(spec);
        expected.removeAll(NOT_PORTED_YET);
        expected.addAll(ROUTES_OUTSIDE_SPEC);
        Set<String> java = javaRoutes();
        Set<String> missing = new TreeSet<>(expected);
        missing.removeAll(java);
        Set<String> extra = new TreeSet<>(java);
        extra.removeAll(expected);
        assertEquals(Set.of(), missing, "Rust routes not mounted here");
        assertEquals(Set.of(), extra, "routes mounted here that Rust does not mount (or listed as not ported yet)");
    }
}
