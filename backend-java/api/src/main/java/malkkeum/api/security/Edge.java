package malkkeum.api.security;

import java.util.List;
import java.util.function.Function;
import malkkeum.api.routes.Domains;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

/**
 * The public/work host split (deploy/Caddyfile). Caddy stamps every request it proxies with {@link #HEADER}
 * ({@code public} on the main and former domains, {@code work} on WORK_HOST) over any copy the client sent. With
 * WORK_HOST unset nothing here applies and tokens are exactly as before. With WORK_HOST set, access tokens carry the
 * site they were issued on ({@code site} claim); once EDGE_SPLIT is on, console and staff paths answer 404 on the
 * public site and a staff token (with {@code all} also a partner or team-member token) is accepted only on the site
 * that issued it.
 */
public record Edge(String workHost, Split split) {
    private static final Logger LOG = LoggerFactory.getLogger(Edge.class);
    public static final String HEADER = "X-Edge-Site";
    /** Request attribute with the checked stamp, read when tokens are issued. */
    static final String ATTR = "malkkeum.edge.site";
    public static final String PUBLIC = "public";
    /** The developer host's stamp (deploy/Caddyfile, the DEV_SITE block). */
    public static final String DEV = "dev";
    private static final List<String> TRUSTED_SITES = List.of("work", "dev");
    private static final List<String> CONSOLE_PATHS = List.of("/v1/admin", "/v1/dev", "/v1/staff", "/v1/team", "/v1/auth/staff", "/v1/desk", "/v1/openapi.json");
    /** Signed and public: a desk built with the public address keeps its update feed when the split goes on. */
    private static final List<String> OPEN_PATHS = List.of("/v1/desk/update");
    private static final List<String> PARTNER_PATHS = List.of("/v1/partner", "/v1/member");

    /** OFF = today's behaviour; CONSOLE closes the console and staff paths on the public site; ALL also the partner ones. */
    public enum Split { OFF, CONSOLE, ALL }

    /** WORK_HOST (a domain, else unset) and EDGE_SPLIT ({@code console} or {@code all}, only with a work host). */
    public static Edge from(Function<String, String> env) {
        String host = env.apply("WORK_HOST");
        host = host == null ? "" : host.trim();
        if (!host.isEmpty() && !Domains.validDomain(host)) {
            LOG.warn("WORK_HOST is not a domain name; the work host split stays off");
            host = "";
        }
        String raw = env.apply("EDGE_SPLIT");
        Split split = switch (raw == null ? "" : raw.trim()) {
            case "console" -> Split.CONSOLE;
            case "all" -> Split.ALL;
            default -> Split.OFF;
        };
        return host.isEmpty() ? new Edge(null, Split.OFF) : new Edge(host, split);
    }

    public boolean active() { return split != Split.OFF; }

    /**
     * Whether a request came through the developer host, with or without a work host: every Caddy site that proxies to
     * the API overwrites the client's copy of {@link #HEADER} with its own name, and the API publishes no port.
     */
    public static boolean throughDevHost(String header) { return DEV.equals(header); }

    /** The site a request came through: null without a work host; {@code work}/{@code dev} as stamped; else public. */
    public String site(String header) {
        if (workHost == null) return null;
        return header != null && TRUSTED_SITES.contains(header) ? header : PUBLIC;
    }

    /** A path only the work (or developer) site serves while the split is on, read as routes match it ({@link #routePath}). */
    public boolean workOnlyPath(String path) {
        if (!active()) return false;
        String p = routePath(path);
        if (matches(OPEN_PATHS, p)) return false;
        return matches(CONSOLE_PATHS, p) || (split == Split.ALL && matches(PARTNER_PATHS, p));
    }

    /** The path without {@code ;param} segments and with repeated slashes merged: routes match {@code /v1/admin;x/setup} and {@code //v1/admin/setup} as {@code /v1/admin/setup}. */
    static String routePath(String path) {
        return path.replaceAll(";[^/]*", "").replaceAll("/{2,}", "/");
    }

    /** {@code https://WORK_HOST} while the split is on, for apps to follow ({@code work_base} in /v1/config); else null. */
    public String workBase() { return active() ? "https://" + workHost : null; }

    /** A role whose tokens must come from, and be used on, the same trusted site while the split is on. */
    public boolean siteBound(Auth.Role role) {
        if (!active()) return false;
        return role.isStaff() || (split == Split.ALL && (role == Auth.Role.PRO || role == Auth.Role.MEMBER));
    }

    private static boolean matches(List<String> prefixes, String path) {
        for (String p : prefixes) if (path.equals(p) || path.startsWith(p + "/")) return true;
        return false;
    }

    /** The checked stamp of the request being served, or null (no work host, or outside a request). */
    public static String currentSite() {
        RequestAttributes a = RequestContextHolder.getRequestAttributes();
        return a == null ? null : (String) a.getAttribute(ATTR, RequestAttributes.SCOPE_REQUEST);
    }
}
