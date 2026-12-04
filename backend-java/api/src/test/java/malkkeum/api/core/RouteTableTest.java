package malkkeum.api.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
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
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The route table, generated from the Rust server itself: {@link RustRoutes} walks {@code routes::router} in the
 * -PrustBackend source tree (nests, merges, router functions) and this test requires Java to mount exactly those method +
 * path pairs. HEAD rides on GET on both sides (axum's {@code get()}, Spring's GET mappings); no handler here maps HEAD
 * or any method on its own, so the HEAD set is equal whenever the GET set is. The replay harness checks HEAD and the
 * served spec over HTTP against a running Rust server as well.
 */
class RouteTableTest {
    private static final Path RUST_SRC = Path.of(System.getProperty("rust.backend", "../backend"), "crates/api/src");
    private static final Set<String> HTTP = Set.of("get", "put", "post", "delete", "patch");
    private static final String UZIPSA_ONLY = "/v1/admin/import/";
    /** Routes of the company-merge work, which lands on the Java server only (the Rust tree is files only from here on). */
    private static final Set<String> JAVA_ONLY = Set.of(
            RustRoutes.key("GET", "/v1/admin/features"), RustRoutes.key("PUT", "/v1/admin/features/{name}"),
            // M20.1 English pages (the Korean service and region pages are on both servers)
            RustRoutes.key("GET", "/en"), RustRoutes.key("GET", "/en/"), RustRoutes.key("GET", "/en/c/{service}"),
            // M5.3 Caddy asks before it serves a file of the former console (feature.legacy_admin_off)
            RustRoutes.key("GET", "/internal/legacy-admin"),
            RustRoutes.key("GET", "/v1/admin/refund-requests"), RustRoutes.key("POST", "/v1/admin/refund-requests/{id}/approve"),
            RustRoutes.key("POST", "/v1/admin/refund-requests/{id}/reject"),
            RustRoutes.key("GET", "/v1/team/jobs"), RustRoutes.key("GET", "/v1/team/jobs/{id}"), RustRoutes.key("GET", "/v1/team/jobs/{id}/entry-code"),
            RustRoutes.key("GET", "/v1/team/worker/me"), RustRoutes.key("GET", "/v1/me/capabilities"),
            // M1.2 staff sign-in factors (the Rust reference is the no-2FA edition)
            RustRoutes.key("POST", "/v1/auth/staff/login/passkey-options"), RustRoutes.key("POST", "/v1/auth/staff/login/verify"),
            RustRoutes.key("POST", "/v1/auth/staff/login/totp-setup"), RustRoutes.key("POST", "/v1/auth/staff/login/totp-enrol"),
            RustRoutes.key("POST", "/v1/auth/staff/step-up/passkey-options"), RustRoutes.key("GET", "/v1/admin/me/mfa"),
            RustRoutes.key("POST", "/v1/admin/me/mfa/totp/setup"), RustRoutes.key("POST", "/v1/admin/me/mfa/totp/enable"),
            RustRoutes.key("DELETE", "/v1/admin/me/mfa/totp"), RustRoutes.key("POST", "/v1/admin/me/mfa/recovery-codes"),
            RustRoutes.key("POST", "/v1/admin/me/mfa/passkeys/options"), RustRoutes.key("POST", "/v1/admin/me/mfa/passkeys"),
            RustRoutes.key("DELETE", "/v1/admin/me/mfa/passkeys/{id}"), RustRoutes.key("POST", "/v1/admin/staff/{id}/mfa/reset"),
            // M10.1 account control (temporary password, sign out everywhere, unlock, role) and the forced change
            RustRoutes.key("GET", "/v1/admin/staff/{id}/access"), RustRoutes.key("POST", "/v1/admin/staff/{id}/temp-password"),
            RustRoutes.key("POST", "/v1/admin/staff/{id}/sessions/revoke"), RustRoutes.key("POST", "/v1/admin/staff/{id}/unlock"),
            RustRoutes.key("PUT", "/v1/admin/staff/{id}/role"), RustRoutes.key("POST", "/v1/auth/staff/password/change"),
            // M10.3 breach check self-test
            RustRoutes.key("POST", "/v1/admin/access/breach-test"),
            // M1.5 over-the-air app updates
            RustRoutes.key("GET", "/v1/app-updates/manifest"), RustRoutes.key("GET", "/v1/app-updates/assets/{hash}"),
            RustRoutes.key("GET", "/v1/admin/app-updates"), RustRoutes.key("POST", "/v1/admin/app-updates"),
            RustRoutes.key("POST", "/v1/admin/app-updates/{id}/publish"), RustRoutes.key("POST", "/v1/admin/app-updates/{id}/rollback"),
            // M2.1 phone orders
            RustRoutes.key("POST", "/v1/admin/phone-orders"), RustRoutes.key("GET", "/v1/admin/office/lists"),
            RustRoutes.key("POST", "/v1/admin/office/lists/{kind}"), RustRoutes.key("PUT", "/v1/admin/office/lists/{kind}/{id}"),
            RustRoutes.key("GET", "/v1/admin/bookings/{id}/office"), RustRoutes.key("PUT", "/v1/admin/bookings/{id}/office"),
            RustRoutes.key("POST", "/v1/admin/bookings/{id}/notes"),
            // M2.4 office money (deposit link, manual confirm and refund, payee account maker-checker)
            RustRoutes.key("POST", "/v1/admin/bookings/{id}/deposit-link"), RustRoutes.key("POST", "/v1/admin/bookings/{id}/deposit-confirm"),
            RustRoutes.key("POST", "/v1/admin/bookings/{id}/manual-refund"), RustRoutes.key("GET", "/v1/admin/refund-requests/{id}/account"),
            RustRoutes.key("POST", "/v1/admin/refund-requests/{id}/transferred"),
            RustRoutes.key("GET", "/v1/pay-links/{token}"), RustRoutes.key("POST", "/v1/pay-links/{token}/checkout"),
            RustRoutes.key("GET", "/v1/admin/payout-accounts"), RustRoutes.key("PUT", "/v1/admin/payout-accounts/{proId}"),
            RustRoutes.key("POST", "/v1/admin/payout-accounts/{proId}/approve"),
            // M2.2 customer intake link
            RustRoutes.key("POST", "/v1/public/intake"), RustRoutes.key("POST", "/v1/public/intake/address-search"),
            RustRoutes.key("POST", "/v1/public/intake/submit"), RustRoutes.key("POST", "/v1/admin/bookings/{id}/intake-link"),
            RustRoutes.key("DELETE", "/v1/admin/bookings/{id}/intake-link"), RustRoutes.key("GET", "/v1/admin/bookings/{id}/intake"),
            RustRoutes.key("GET", "/v1/admin/intake"),
            // M2.3 office texts
            RustRoutes.key("GET", "/v1/admin/sms-templates"), RustRoutes.key("PUT", "/v1/admin/sms-templates/{kind}"),
            RustRoutes.key("GET", "/v1/admin/bookings/{id}/sms"), RustRoutes.key("GET", "/v1/admin/bookings/{id}/sms/{kind}"),
            RustRoutes.key("POST", "/v1/admin/bookings/{id}/sms/{kind}"),
            // M2.5 assignment board
            RustRoutes.key("GET", "/v1/admin/assign/board"), RustRoutes.key("POST", "/v1/admin/assign"),
            RustRoutes.key("POST", "/v1/admin/assign/swap"), RustRoutes.key("PUT", "/v1/admin/assign/crew-days"),
            // M2.6 leads and the price matrix
            RustRoutes.key("POST", "/v1/leads"), RustRoutes.key("GET", "/v1/admin/leads"), RustRoutes.key("PUT", "/v1/admin/leads/{id}"),
            RustRoutes.key("GET", "/v1/admin/leads/export"), RustRoutes.key("GET", "/v1/admin/price-matrix"),
            RustRoutes.key("POST", "/v1/admin/price-matrix"), RustRoutes.key("PUT", "/v1/admin/price-matrix/{id}"),
            RustRoutes.key("PUT", "/v1/admin/price-extras"), RustRoutes.key("GET", "/v1/admin/price-matrix/quote"),
            // M3.1 team app sign-in, device bindings and the team store-review login
            RustRoutes.key("POST", "/v1/team/auth/verify"), RustRoutes.key("POST", "/v1/team/auth/claim"), RustRoutes.key("GET", "/v1/team/devices"),
            RustRoutes.key("POST", "/v1/team/devices/{id}/approve"), RustRoutes.key("GET", "/v1/admin/team/devices"),
            RustRoutes.key("POST", "/v1/admin/team/devices/{id}/approve"), RustRoutes.key("POST", "/v1/admin/team/devices/{id}/revoke"),
            RustRoutes.key("PUT", "/v1/admin/setup/team-review"), RustRoutes.key("DELETE", "/v1/admin/setup/team-review"),
            // M3.2 team progress and sync
            RustRoutes.key("POST", "/v1/team/jobs/{id}/arrive"), RustRoutes.key("POST", "/v1/team/jobs/{id}/start"),
            RustRoutes.key("POST", "/v1/team/jobs/{id}/complete"), RustRoutes.key("POST", "/v1/team/jobs/{id}/notes"),
            RustRoutes.key("GET", "/v1/team/sync"),
            // M3.3 worker pool
            RustRoutes.key("GET", "/v1/team/crew"), RustRoutes.key("GET", "/v1/team/crew/available"), RustRoutes.key("POST", "/v1/team/crew/requests"),
            RustRoutes.key("POST", "/v1/team/crew/requests/{id}/cancel"), RustRoutes.key("DELETE", "/v1/team/crew/days/{id}"),
            RustRoutes.key("GET", "/v1/team/worker/days"), RustRoutes.key("POST", "/v1/team/worker/days/{id}/accept"),
            RustRoutes.key("POST", "/v1/team/worker/days/{id}/reject"), RustRoutes.key("PUT", "/v1/team/worker/days-off"),
            RustRoutes.key("GET", "/v1/admin/workers"), RustRoutes.key("POST", "/v1/admin/workers"), RustRoutes.key("PUT", "/v1/admin/workers/{id}/wage"),
            RustRoutes.key("POST", "/v1/admin/workers/{id}/remove"), RustRoutes.key("GET", "/v1/admin/crew-requests"),
            RustRoutes.key("POST", "/v1/admin/crew-requests/{id}/decide"),
            // M3.4 field flow (visit guide, extra, balance request, photos, inspection signature, daily settle)
            RustRoutes.key("GET", "/v1/team/jobs/{id}/field"), RustRoutes.key("POST", "/v1/team/jobs/{id}/photos"),
            RustRoutes.key("DELETE", "/v1/team/jobs/{id}/photos/{name}"), RustRoutes.key("PUT", "/v1/team/jobs/{id}/inspection"),
            RustRoutes.key("PUT", "/v1/team/jobs/{id}/extra"), RustRoutes.key("GET", "/v1/team/jobs/{id}/visit-guide"),
            RustRoutes.key("POST", "/v1/team/jobs/{id}/visit-guide"), RustRoutes.key("GET", "/v1/team/jobs/{id}/balance-request"),
            RustRoutes.key("POST", "/v1/team/jobs/{id}/balance-request"), RustRoutes.key("GET", "/v1/team/settle"),
            RustRoutes.key("POST", "/v1/team/settle"), RustRoutes.key("GET", "/v1/admin/bookings/{id}/field"),
            RustRoutes.key("PUT", "/v1/admin/bookings/{id}/extra"), RustRoutes.key("GET", "/v1/admin/field-settles"),
            RustRoutes.key("POST", "/v1/admin/field-settles/approve"), RustRoutes.key("POST", "/v1/admin/field-settles/undo"),
            // M3.5 crew stats, crew chat and office notices
            RustRoutes.key("GET", "/v1/team/stats"), RustRoutes.key("GET", "/v1/team/worker/stats"), RustRoutes.key("GET", "/v1/admin/team-stats"),
            RustRoutes.key("GET", "/v1/team/chat"), RustRoutes.key("GET", "/v1/team/chat/messages"), RustRoutes.key("POST", "/v1/team/chat/messages"),
            RustRoutes.key("POST", "/v1/team/chat/read"), RustRoutes.key("GET", "/v1/admin/crew-threads"), RustRoutes.key("GET", "/v1/team/notices"),
            RustRoutes.key("GET", "/v1/admin/crew-notices"), RustRoutes.key("POST", "/v1/admin/crew-notices"),
            RustRoutes.key("PUT", "/v1/admin/crew-notices/{id}"), RustRoutes.key("DELETE", "/v1/admin/crew-notices/{id}"),
            // M4.1 call desk server (vendor webhooks, keyphones, 050 mapping, call log and memos)
            RustRoutes.key("GET", "/v1/webhooks/delphicom/call-start"), RustRoutes.key("POST", "/v1/webhooks/delphicom/call-start"),
            RustRoutes.key("GET", "/v1/webhooks/delphicom/call-end"), RustRoutes.key("POST", "/v1/webhooks/delphicom/call-end"),
            RustRoutes.key("GET", "/v1/webhooks/centrex/ring.html"), RustRoutes.key("POST", "/v1/webhooks/centrex/ring.html"),
            RustRoutes.key("POST", "/v1/webhooks/cleanus/orders"), RustRoutes.key("GET", "/v1/admin/call-desk/phones"),
            RustRoutes.key("POST", "/v1/admin/call-desk/phones"), RustRoutes.key("PUT", "/v1/admin/call-desk/phones/{id}"),
            RustRoutes.key("POST", "/v1/admin/call-desk/phones/{id}/callback-token"),
            RustRoutes.key("PUT", "/v1/admin/call-desk/phones/{id}/centrex-password"), RustRoutes.key("GET", "/v1/admin/call-desk/numbers"),
            RustRoutes.key("PUT", "/v1/admin/call-desk/numbers/{number}"), RustRoutes.key("GET", "/v1/admin/calls"),
            RustRoutes.key("GET", "/v1/admin/calls/{id}"), RustRoutes.key("PUT", "/v1/admin/calls/{id}/memo"),
            RustRoutes.key("PUT", "/v1/admin/calls/{id}/attribution"),
            // M4.2 console call desk (live board, numbers and CSV, order attribution, vendor cards)
            RustRoutes.key("GET", "/v1/admin/calls/live"), RustRoutes.key("GET", "/v1/admin/calls/stats"),
            RustRoutes.key("GET", "/v1/admin/calls/stats/export"), RustRoutes.key("GET", "/v1/admin/calls/attribution"),
            RustRoutes.key("GET", "/v1/admin/call-desk/cards"),
            // M4.3 counselor desk (desk routes, quick tags, Centrex password log, signed update feed)
            RustRoutes.key("GET", "/v1/desk/me"), RustRoutes.key("GET", "/v1/desk/users"), RustRoutes.key("GET", "/v1/desk/brands"),
            RustRoutes.key("GET", "/v1/desk/regions"), RustRoutes.key("GET", "/v1/desk/inflow-sources"),
            RustRoutes.key("GET", "/v1/desk/quick-tags"), RustRoutes.key("GET", "/v1/desk/quote"), RustRoutes.key("GET", "/v1/desk/booking-board"),
            RustRoutes.key("PUT", "/v1/desk/phones/{id}/program"), RustRoutes.key("DELETE", "/v1/desk/phones/{id}/program"),
            RustRoutes.key("GET", "/v1/desk/phones/{id}/centrex-login"), RustRoutes.key("GET", "/v1/desk/calls"),
            RustRoutes.key("GET", "/v1/desk/calls/by-caller"), RustRoutes.key("GET", "/v1/desk/calls/live"),
            RustRoutes.key("GET", "/v1/desk/calls/{id}"), RustRoutes.key("PUT", "/v1/desk/calls/{id}/memo"),
            RustRoutes.key("PUT", "/v1/desk/calls/{id}/brand"), RustRoutes.key("PUT", "/v1/desk/calls/{id}/answered-by"),
            RustRoutes.key("POST", "/v1/desk/calls/{id}/recordings"), RustRoutes.key("POST", "/v1/desk/signals/answered"),
            RustRoutes.key("POST", "/v1/desk/signals/ended"), RustRoutes.key("PUT", "/v1/admin/call-desk/quick-tags"),
            RustRoutes.key("GET", "/v1/admin/call-desk/password-deliveries"), RustRoutes.key("GET", "/v1/desk/update/latest.yml"),
            RustRoutes.key("GET", "/v1/desk/update/manifest"), RustRoutes.key("PUT", "/v1/admin/desk/update"),
            RustRoutes.key("DELETE", "/v1/admin/desk/update"),
            // M5.1 console app signing keys (native passkeys)
            RustRoutes.key("GET", "/v1/admin/console-app-keys"), RustRoutes.key("PUT", "/v1/admin/console-app-keys"),
            // M10.4 shared company vault
            RustRoutes.key("GET", "/v1/staff/vault/items"), RustRoutes.key("POST", "/v1/staff/vault/items/{id}/reveal"),
            RustRoutes.key("POST", "/v1/staff/vault/items/{id}/copy"), RustRoutes.key("GET", "/v1/staff/vault/items/{id}/totp"),
            RustRoutes.key("GET", "/v1/team/vault/items"), RustRoutes.key("POST", "/v1/team/vault/items/{id}/reveal"),
            RustRoutes.key("POST", "/v1/admin/vault/items"), RustRoutes.key("PUT", "/v1/admin/vault/items/{id}"),
            RustRoutes.key("DELETE", "/v1/admin/vault/items/{id}"), RustRoutes.key("PUT", "/v1/admin/vault/items/{id}/shares"),
            RustRoutes.key("POST", "/v1/admin/vault/rotate"),
            // M10.2 sign-in choices: own sign-in, the minimums, console and team phone unlocks
            RustRoutes.key("GET", "/v1/admin/me/sign-in"), RustRoutes.key("PUT", "/v1/admin/me/sign-in"), RustRoutes.key("GET", "/v1/admin/access/policy"),
            RustRoutes.key("POST", "/v1/staff/devices"), RustRoutes.key("DELETE", "/v1/staff/devices/{id}"),
            RustRoutes.key("GET", "/v1/admin/staff/{id}/devices"), RustRoutes.key("POST", "/v1/admin/staff/{id}/devices/{dev}/revoke"),
            RustRoutes.key("GET", "/v1/team/sign-in"), RustRoutes.key("PUT", "/v1/team/devices/unlock"),
            // M10.5 access review and the stale-accounts preview
            RustRoutes.key("GET", "/v1/admin/access/review"), RustRoutes.key("GET", "/v1/admin/access/review.csv"),
            RustRoutes.key("GET", "/v1/admin/access/stale-preview"),
            // M6.1 which customer web build /app/ serves, and the developer's check of the Expo one
            RustRoutes.key("GET", "/internal/customer-web"), RustRoutes.key("POST", "/v1/admin/customer-web/check"),
            // M7.5 cutover checklist, owner sign-off, old-domain 301s (Caddy forward_auth)
            RustRoutes.key("GET", "/v1/admin/cutover"), RustRoutes.key("PUT", "/v1/admin/cutover/{source}/steps/{step}"),
            RustRoutes.key("POST", "/v1/admin/cutover/{source}/flip"), RustRoutes.key("PUT", "/v1/admin/cutover/redirects"),
            RustRoutes.key("GET", "/v1/admin/cutover/sign-off"), RustRoutes.key("POST", "/v1/admin/cutover/{source}/sign-off"),
            RustRoutes.key("GET", "/internal/old-domain"),
            // M6.2 customer app intake form, progress timeline, old order number lookup
            RustRoutes.key("GET", "/v1/bookings/{id}/intake"), RustRoutes.key("POST", "/v1/bookings/{id}/intake"),
            RustRoutes.key("GET", "/v1/bookings/{id}/timeline"), RustRoutes.key("POST", "/v1/bookings/alias-lookup"),
            // M14.4 website before/after photo pairs
            RustRoutes.key("GET", "/v1/admin/showcase"), RustRoutes.key("POST", "/v1/admin/showcase"),
            RustRoutes.key("PUT", "/v1/admin/showcase/{id}"), RustRoutes.key("DELETE", "/v1/admin/showcase/{id}"),
            RustRoutes.key("GET", "/v1/public/showcase"),
            // M18.1 design v1.9 server gaps: k01a reset link, k08d automatic refund, x07 coupon kinds, x03a tax months,
            // k08e sample data for admins, x02b account deletion
            RustRoutes.key("POST", "/v1/auth/staff/password-link"), RustRoutes.key("POST", "/v1/auth/staff/password-link/redeem"),
            RustRoutes.key("GET", "/v1/admin/cancel-policy/auto-refund"), RustRoutes.key("PUT", "/v1/admin/cancel-policy/auto-refund"),
            RustRoutes.key("GET", "/v1/admin/coupon-kinds"), RustRoutes.key("POST", "/v1/admin/coupon-kinds"),
            RustRoutes.key("PUT", "/v1/admin/coupon-kinds/{id}"), RustRoutes.key("POST", "/v1/me/coupon-kinds/{id}/claim"),
            RustRoutes.key("GET", "/v1/admin/finance/tax-months"), RustRoutes.key("GET", "/v1/admin/finance/export/tax-months"),
            RustRoutes.key("GET", "/v1/admin/finance/expired-requests"),
            RustRoutes.key("GET", "/v1/admin/sample-data"), RustRoutes.key("POST", "/v1/admin/sample-data/clear"),
            RustRoutes.key("DELETE", "/v1/admin/staff/{id}"),
            // M26.3 서비스 지역 in the console
            RustRoutes.key("GET", "/v1/admin/service-areas"), RustRoutes.key("PUT", "/v1/admin/service-areas"));

    private static Set<String> specRoutes() throws IOException {
        Map<?, ?> paths = (Map<?, ?>) ((Map<?, ?>) SerdeJson.parse(specText())).get("paths");
        Set<String> out = new TreeSet<>();
        paths.forEach((p, ops) -> ((Map<?, ?>) ops).keySet().stream().map(String::valueOf).filter(HTTP::contains)
                .forEach(m -> out.add(RustRoutes.key(m.toUpperCase(java.util.Locale.ROOT), (String) p))));
        return out;
    }

    private static String specText() throws IOException {
        try (InputStream in = RouteTableTest.class.getResourceAsStream("/data/openapi.json")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    static List<Class<?>> controllers() throws ClassNotFoundException {
        var scan = new ClassPathScanningCandidateComponentProvider(false);
        scan.addIncludeFilter(new AnnotationTypeFilter(RestController.class));
        List<Class<?>> out = new ArrayList<>();
        for (BeanDefinition d : scan.findCandidateComponents("malkkeum.api")) out.add(Class.forName(d.getBeanClassName()));
        return out;
    }

    private static Set<String> javaRoutes() throws ClassNotFoundException {
        Set<String> out = new TreeSet<>();
        for (Class<?> c : controllers()) {
            for (Method m : c.getDeclaredMethods()) {
                if (m.getAnnotation(GetMapping.class) instanceof GetMapping a) for (String p : a.value()) out.add(RustRoutes.key("GET", p));
                if (m.getAnnotation(PostMapping.class) instanceof PostMapping a) for (String p : a.value()) out.add(RustRoutes.key("POST", p));
                if (m.getAnnotation(PutMapping.class) instanceof PutMapping a) for (String p : a.value()) out.add(RustRoutes.key("PUT", p));
                if (m.getAnnotation(DeleteMapping.class) instanceof DeleteMapping a) for (String p : a.value()) out.add(RustRoutes.key("DELETE", p));
                if (m.getAnnotation(PatchMapping.class) instanceof PatchMapping a) for (String p : a.value()) out.add(RustRoutes.key("PATCH", p));
            }
        }
        return out;
    }

    @Test
    void mountsExactlyTheRustRoutes() throws Exception {
        // The only skip: no Rust source tree at all (the build always passes one; see api/build.gradle.kts).
        assumeTrue(Files.isRegularFile(RUST_SRC.resolve("routes/mod.rs")), "no Rust reference source at " + RUST_SRC.toAbsolutePath());
        Set<String> rust = RustRoutes.read(RUST_SRC);
        assertFalse(rust.contains("POST /v1/auth/staff/mfa/verify"),
                "the reference is not the Uzipsa (no-2FA) edition; build with -PrustBackend=<no-2FA Uzipsa backend tree>");
        Set<String> spec = specRoutes();
        Set<String> undocumented = new TreeSet<>(spec);
        undocumented.removeAll(rust);
        assertEquals(Set.of(), undocumented, "spec operations the Rust router does not mount (reader or spec out of date)");
        Set<String> outside = new TreeSet<>(rust);
        outside.removeAll(spec);
        System.out.println("route table: " + rust.size() + " Rust routes (" + spec.size() + " in the spec; outside it: " + outside + ")");

        Set<String> java = javaRoutes();
        Set<String> missing = new TreeSet<>(rust);
        missing.removeAll(java);
        Set<String> extra = new TreeSet<>(java);
        extra.removeAll(rust);
        extra.removeIf(r -> r.contains(" " + UZIPSA_ONLY)); // Uzipsa-only (no Rust counterpart): the old-system import
        extra.removeAll(JAVA_ONLY);
        assertEquals(Set.of(), missing, "Rust routes not mounted here");
        assertEquals(Set.of(), extra, "routes mounted here that Rust does not mount (nor JAVA_ONLY lists)");
        Set<String> stale = new TreeSet<>(JAVA_ONLY);
        stale.removeAll(java);
        assertEquals(Set.of(), stale, "JAVA_ONLY routes not mounted here");
    }

    /** HEAD comes only from GET mappings: no @RequestMapping (any method, or an explicit HEAD/OPTIONS) anywhere. */
    @Test
    void headOnlyRidesOnGet() throws Exception {
        for (Class<?> c : controllers()) {
            assertFalse(c.isAnnotationPresent(RequestMapping.class), c + " has a class-level @RequestMapping (prefix not read by the route table)");
            for (Method m : c.getDeclaredMethods()) {
                assertFalse(m.isAnnotationPresent(RequestMapping.class), c.getSimpleName() + "." + m.getName() + " uses @RequestMapping");
            }
        }
    }

    /** The reader itself: nests, merges, router fns across modules, lets, multi-line routes, comments and test modules. */
    @Test
    void readerFollowsAxumComposition(@org.junit.jupiter.api.io.TempDir Path dir) throws IOException {
        Files.createDirectories(dir.resolve("routes"));
        Files.writeString(dir.resolve("routes/mod.rs"), """
                mod a;
                pub fn router(state: AppState) -> Router {
                    let cors = CorsLayer::new().allow_methods([Method::GET]);
                    let api = Router::new()
                        .merge(a::routes().layer(DefaultBodyLimit::max(1)))
                        .nest("/admin", a::admin_routes().merge(crate::b::routes()))
                        // .route("/commented", get(x))
                        .route("/ws", get(ws));
                    Router::new().route("/health", get(live)).nest("/v1", api).layer(cors).with_state(state)
                }
                """);
        Files.writeString(dir.resolve("routes/a.rs"), """
                pub fn routes() -> Router<AppState> {
                    Router::new()
                        .route(
                            "/items/{id}",
                            get(super::x::get_item).put(put_item).delete(crate::idempotency::replayable(delete(del))),
                        )
                        .route("/s/{a}/{b}", crate::idempotency::replayable(post(act)))
                }
                pub(crate) fn admin_routes() -> Router<AppState> { Router::new().route("/x", patch(p)) }
                #[cfg(test)]
                mod tests { fn routes() -> Router<AppState> { Router::new().route("/test-only", get(t)) } }
                """);
        Files.writeString(dir.resolve("b.rs"), "pub fn routes() -> Router<AppState> { Router::new().route(\"/brace/{x}\", post(b)) }\n");
        assertEquals(new TreeSet<>(List.of("GET /health", "GET /v1/ws", "GET /v1/items/{}", "PUT /v1/items/{}", "DELETE /v1/items/{}",
                "POST /v1/s/{}/{}", "PATCH /v1/admin/x", "POST /v1/admin/brace/{}")), RustRoutes.read(dir));
    }
}
