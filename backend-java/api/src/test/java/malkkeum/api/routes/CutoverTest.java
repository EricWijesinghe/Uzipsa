package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Json;
import org.junit.jupiter.api.Test;

/** M7.5 gate and redirect rendering without a database (CutoverAppTest covers the routes on CI). */
class CutoverTest {
    private static final Instant T0 = Instant.parse("2027-01-10T00:00:00Z");
    private static final UUID RUN = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID OLDER = UUID.fromString("00000000-0000-0000-0000-0000000000a0");

    private static Cutover.Steps steps(Instant announced, Instant frozen, Instant committed, UUID signed) {
        return new Cutover.Steps(announced, frozen, committed == null ? null : RUN, committed, signed, null);
    }

    @Test
    void theFlipWaitsForEveryStepInOrder() {
        assertEquals(List.of(Cutover.NOT_ANNOUNCED, Cutover.NOT_FROZEN, Cutover.NO_IMPORT_AFTER_FREEZE, Cutover.NOT_SIGNED_OFF),
                Cutover.missing(steps(null, null, null, null)));
        assertEquals(List.of(Cutover.NOT_FROZEN, Cutover.NO_IMPORT_AFTER_FREEZE, Cutover.NOT_SIGNED_OFF),
                Cutover.missing(steps(T0, null, T0.plusSeconds(60), null)), "a run without a freeze tick is no final run");
        assertEquals(List.of(), Cutover.missing(steps(T0, T0.plusSeconds(60), T0.plusSeconds(120), RUN)));
    }

    @Test
    void theFinalRunMustBeNewerThanTheFreezeTick() {
        Instant frozen = T0.plusSeconds(3600);
        assertEquals(List.of(Cutover.NO_IMPORT_AFTER_FREEZE), Cutover.missing(steps(T0, frozen, frozen.minusSeconds(1), RUN)), "run before the freeze");
        assertEquals(List.of(Cutover.NO_IMPORT_AFTER_FREEZE), Cutover.missing(steps(T0, frozen, frozen, RUN)), "same instant is not newer");
        assertEquals(List.of(), Cutover.missing(steps(T0, frozen, frozen.plusMillis(1), RUN)));
    }

    @Test
    void aSignOffCountsOnlyForTheNewestRun() {
        Instant frozen = T0.plusSeconds(60);
        assertEquals(List.of(Cutover.NOT_SIGNED_OFF), Cutover.missing(steps(T0, frozen, frozen.plusSeconds(60), OLDER)), "signed an older run");
        assertEquals(List.of(Cutover.NO_IMPORT_AFTER_FREEZE, Cutover.NOT_SIGNED_OFF), Cutover.missing(steps(T0, frozen, null, OLDER)),
                "every run reverted: nothing signed counts");
    }

    private static Object row(String host, String source, String target) { return Json.obj("host", host, "source", source, "target", target); }

    @Test
    void theRedirectListIsChecked() {
        List<Cutover.Redirect> ok = Cutover.parseRedirects(List.of(row("old-brand.example", "brain", "/"), row("cleaning-old.example", "cleanus", "/o/lookup?x=1")),
                Set.of());
        assertEquals(new Cutover.Redirect("old-brand.example", "brain", "/"), ok.get(0));
        Set<String> reserved = Set.of("uzipsa.example", "www.uzipsa.example", "work.uzipsa.example");
        Map<Object, String> bad = Map.of(
                row("Old.Example", "brain", "/"), "cutover_redirect_host",
                row("www.old.example", "brain", "/"), "cutover_redirect_host",
                row("work.uzipsa.example", "brain", "/"), "cutover_redirect_host_in_use",
                row("old.example", "nope", "/"), "unknown_import_source",
                row("old.example", "brain", "https://evil.example/"), "cutover_redirect_target",
                row("old.example", "brain", "//evil.example/"), "cutover_redirect_target",
                row("old.example", "brain", "/a\r\nSet-Cookie: x"), "cutover_redirect_target");
        bad.forEach((r, code) -> assertEquals(code, assertThrows(ApiError.class, () -> Cutover.parseRedirects(List.of(r), reserved)).code(), r.toString()));
        assertEquals("cutover_redirect_duplicate",
                assertThrows(ApiError.class, () -> Cutover.parseRedirects(List.of(row("a.example", "brain", "/"), row("a.example", "cleanus", "/")), Set.of())).code());
        assertEquals("invalid_input", assertThrows(ApiError.class, () -> Cutover.parseRedirects("x", Set.of())).code());
        assertEquals(List.of(new Cutover.Redirect("b.example", "brain", "/")),
                Cutover.storedRedirects(List.of(row("BAD", "brain", "/"), row("b.example", "brain", "/"))), "a hand-broken row is skipped, not served");
    }

    @Test
    void redirectsGoLiveAfterTheFlipForTwelveMonths() {
        List<Cutover.Redirect> list = List.of(new Cutover.Redirect("brain-old.example", "brain", "/"),
                new Cutover.Redirect("cleanus-old.example", "cleanus", "/o/start"));
        Instant flipped = Instant.parse("2027-02-28T03:00:00Z");
        Map<String, Instant> on = Map.of("cleanus", flipped);
        List<Cutover.Served> live = Cutover.render(list, on, true, flipped.plusSeconds(10), "https://uzipsa.example/");
        assertEquals("waiting", live.get(0).state(), "brain is not flipped");
        assertNull(live.get(0).until());
        assertEquals("live", live.get(1).state());
        assertEquals("https://uzipsa.example/o/start", live.get(1).location());
        assertEquals(Instant.parse("2028-02-28T03:00:00Z"), live.get(1).until(), "12 calendar months from the flip");
        assertEquals("2028-02-28T03:00:00Z", live.get(1).json().get("until"));
        assertEquals("expired", Cutover.render(list, on, true, Instant.parse("2028-02-28T03:00:00Z"), "https://uzipsa.example").get(1).state());
        assertEquals("off", Cutover.render(list, on, false, flipped, "https://uzipsa.example").get(1).state(), "switch off: nothing served");

        assertEquals("cleanus-old.example", Cutover.match(live, "WWW.Cleanus-Old.Example.:443").redirect().host());
        assertNull(Cutover.match(live, "brain-old.example"), "waiting hosts are not served");
        assertNull(Cutover.match(live, "other.example"));
        assertNull(Cutover.match(live, null));
    }
}
