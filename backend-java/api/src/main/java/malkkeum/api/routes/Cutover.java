package malkkeum.api.routes;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Json;

/**
 * M7.5 cutover of an old company system (PLAN-final §8 Coexistence): the checklist gate in front of
 * {@code feature.cutover.<source>} and the old-domain 301 list. Pure logic; CutoverRoutes reads and writes the rows.
 * Order per system: announce, freeze writes in the old system (developer's tick), final re-diff import run, owner
 * sign-off of that run's reconciliation report, flip, 301s for the old domains for 12 months.
 */
public final class Cutover {
    /** Switch-over order (counselor, CLEANUS, brain). */
    public static final List<String> SOURCES = List.of("counselor", "cleanus", "brain");
    /** Settings row with the staged 301 list: {@code [{"host","source","target"}]}. */
    public static final String REDIRECTS_KEY = "cutover_redirects";
    public static final String NOT_ANNOUNCED = "cutover_not_announced";
    public static final String NOT_FROZEN = "cutover_not_frozen";
    public static final String NO_IMPORT_AFTER_FREEZE = "cutover_no_import_after_freeze";
    public static final String NOT_SIGNED_OFF = "cutover_not_signed_off";
    static final int KEEP_MONTHS = 12;
    static final int MAX_REDIRECTS = 20;
    private static final Pattern TARGET = Pattern.compile("/[A-Za-z0-9/._~%?=&+-]{0,199}");

    private Cutover() {}

    /** One system's checklist with its newest committed import run ({@code lastBatch}, {@code lastCommitted}). */
    public record Steps(Instant announced, Instant frozen, UUID lastBatch, Instant lastCommitted, UUID signedBatch, Instant flipped) {}

    /** What still blocks the flip, in checklist order; empty when it may go on. */
    public static List<String> missing(Steps s) {
        List<String> out = new ArrayList<>();
        if (s.announced() == null) out.add(NOT_ANNOUNCED);
        if (s.frozen() == null) out.add(NOT_FROZEN);
        // The final run must have read the old system after its writes stopped, so nothing typed there is lost.
        if (s.lastCommitted() == null || s.frozen() == null || !s.lastCommitted().isAfter(s.frozen())) out.add(NO_IMPORT_AFTER_FREEZE);
        // The owner signed exactly the newest run: a later commit or a revert voids the sign-off.
        if (s.signedBatch() == null || !s.signedBatch().equals(s.lastBatch())) out.add(NOT_SIGNED_OFF);
        return out;
    }

    public static boolean source(String s) { return SOURCES.contains(s); }

    public record Redirect(String host, String source, String target) {
        Map<String, Object> json() { return Json.obj("host", host, "source", source, "target", target); }
    }

    /**
     * The developer's list, checked: a domain name, a known system, a path on this server. {@code reserved}: hosts this
     * server serves as itself (service address, its www., work host, former domains after a move), never redirect-only.
     */
    static List<Redirect> parseRedirects(Object input, Set<String> reserved) {
        if (!(input instanceof List<?> rows)) throw ApiError.badRequest("invalid_input");
        if (rows.size() > MAX_REDIRECTS) throw ApiError.badRequest("cutover_too_many_redirects");
        List<Redirect> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Object row : rows) {
            String host = Json.str(row, "host");
            String source = Json.str(row, "source");
            String target = Json.str(row, "target");
            if (host == null || !Domains.validDomain(host) || host.startsWith("www.")) throw ApiError.badRequest("cutover_redirect_host");
            if (reserved.contains(host)) throw ApiError.badRequest("cutover_redirect_host_in_use");
            if (!seen.add(host)) throw ApiError.badRequest("cutover_redirect_duplicate");
            if (source == null || !source(source)) throw ApiError.badRequest("unknown_import_source");
            if (target == null || !TARGET.matcher(target).matches() || target.startsWith("//")) throw ApiError.badRequest("cutover_redirect_target");
            out.add(new Redirect(host, source, target));
        }
        return out;
    }

    /** The stored list; rows that no longer pass the checks (hand-edited) are left out rather than served. */
    static List<Redirect> storedRedirects(Object v) {
        if (!(v instanceof List<?> rows)) return List.of();
        List<Redirect> out = new ArrayList<>();
        for (Object row : rows) {
            try {
                out.addAll(parseRedirects(List.of(row), Set.of()));
            } catch (ApiError e) {
                // skipped on purpose: a bad row must not take the good ones down
            }
        }
        return out;
    }

    /** {@code waiting}: the system is not flipped yet; {@code live}: served; {@code expired}: past the 12 months; {@code off}: switch off. */
    public record Served(Redirect redirect, Instant until, String location, String state) {
        Map<String, Object> json() {
            Map<String, Object> m = redirect.json();
            m.put("until", until == null ? null : until.toString());
            m.put("location", location);
            m.put("state", state);
            return m;
        }
    }

    /**
     * Each redirect as the edge serves it. {@code flipped}: when each system whose cutover switch is on now first went
     * on; {@code base}: PUBLIC_BASE_URL. A redirect is live only while the switch is on, its system is flipped and the
     * 12 months since that flip have not run out.
     */
    static List<Served> render(List<Redirect> list, Map<String, Instant> flipped, boolean switchOn, Instant now, String base) {
        String root = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        List<Served> out = new ArrayList<>();
        for (Redirect r : list) {
            Instant at = flipped.get(r.source());
            Instant until = at == null ? null : at.atOffset(ZoneOffset.UTC).plusMonths(KEEP_MONTHS).toInstant();
            String state = !switchOn ? "off" : until == null ? "waiting" : now.isBefore(until) ? "live" : "expired";
            out.add(new Served(r, until, root + r.target(), state));
        }
        return out;
    }

    /** The live redirect for a request host (or its www. form), else null. */
    static Served match(List<Served> served, String host) {
        if (host == null) return null;
        String h = host.toLowerCase(java.util.Locale.ROOT);
        int colon = h.indexOf(':');
        if (colon >= 0) h = h.substring(0, colon);
        while (h.endsWith(".")) h = h.substring(0, h.length() - 1);
        String bare = h.startsWith("www.") ? h.substring(4) : h;
        for (Served s : served) if ("live".equals(s.state()) && s.redirect().host().equals(bare)) return s;
        return null;
    }
}
