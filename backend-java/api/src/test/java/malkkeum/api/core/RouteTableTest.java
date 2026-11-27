package malkkeum.api.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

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
 * routes Rust mounts but keeps out of the spec, so a route dropped by mistake and an extra one both fail this test.
 */
class RouteTableTest {
    /** SEO and verification files (seo.rs) and the member check-in routes (routes/site.rs), mounted in Rust, not in the spec. */
    private static final Set<String> ROUTES_OUTSIDE_SPEC = Set.of(
            "GET /c/{}/{}", "GET /c/{}/{}/og.svg", "GET /notices.xml", "GET /robots.txt", "GET /sitemap.xml", "GET /{}",
            "POST /v1/member/jobs/{}/check-in", "POST /v1/member/jobs/{}/check-out");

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
        // The pre-Uzipsa spec (two-factor, PortOne, AI) is not this edition's reference: fail, so a wrong reference never reports green.
        assertFalse(spec.contains("POST /v1/auth/staff/mfa/verify"),
                "openapi.json is not the Uzipsa (no-2FA) edition's spec; build with -PrustBackend=<no-2FA Uzipsa backend tree>");
        Set<String> expected = new TreeSet<>(spec);
        expected.addAll(ROUTES_OUTSIDE_SPEC);
        Set<String> java = javaRoutes();
        Set<String> missing = new TreeSet<>(expected);
        missing.removeAll(java);
        Set<String> extra = new TreeSet<>(java);
        extra.removeAll(expected);
        assertEquals(Set.of(), missing, "Rust routes not mounted here");
        assertEquals(Set.of(), extra, "routes mounted here that Rust does not mount");
    }
}
