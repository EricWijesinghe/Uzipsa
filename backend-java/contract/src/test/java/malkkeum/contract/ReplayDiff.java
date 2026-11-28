package malkkeum.contract;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Compares one answer from each server. Bodies are compared as bytes after a textual normalisation, so key order,
 * escaping and number formatting still count. Normalised (documented in parity/replay/README.md):
 * <ul>
 * <li>uuids that no seeded row had: {@code <uuid#n>}, numbered by first appearance in that body (both servers make
 *     their own random ids; the numbering keeps "the same new id twice" visible);</li>
 * <li>RFC 3339 timestamps at or after the run start minus five minutes ({@code <ts>}): "now" and "now + ttl" values;</li>
 * <li>JWTs ({@code <jwt>}), the {@code exp}/{@code sig} of signed file links ({@code <sig>}), and per-operation patterns
 *     from overrides.json (one-time codes, random tokens);</li>
 * <li>headers: only the ones in {@link #HEADERS}; date, server noise and x-request-id are not compared. Content-length
 *     follows from the body bytes, so it is not compared on its own.</li>
 * </ul>
 */
final class ReplayDiff {
    static final List<String> HEADERS = List.of("content-type", "cache-control", "allow", "x-next-cursor", "idempotent-replayed",
            "content-disposition", "location", "retry-after", "www-authenticate", "vary", "x-brand-version", "access-control-allow-origin",
            "access-control-expose-headers", "x-content-type-options", "x-frame-options", "referrer-policy", "content-security-policy");
    private static final Pattern UUID_RE = Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final Pattern TS_RE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}:\\d{2}(?:\\.\\d{1,9})?(?:Z|[+-]\\d{2}:?\\d{2})");
    private static final Pattern JWT_RE = Pattern.compile("eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+");
    private static final Pattern SIG_RE = Pattern.compile("([?&](?:exp|sig)=)[A-Za-z0-9_%.-]+");

    private final Set<String> seedUuids;
    private final Instant since;

    ReplayDiff(Set<String> seedUuids, Instant runStart) {
        this.seedUuids = seedUuids;
        this.since = runStart.minusSeconds(300);
    }

    record Result(boolean same, String detail, String normalisedRef, String normalisedJava) {}

    Result compare(Target.Response ref, Target.Response under, List<Pattern> extra) {
        List<String> diffs = new ArrayList<>();
        if (ref.status() != under.status()) diffs.add("status " + ref.status() + " vs " + under.status());
        for (String h : HEADERS) {
            String a = headerValue(ref, h, extra);
            String b = headerValue(under, h, extra);
            if (!java.util.Objects.equals(a, b)) diffs.add(h + ": " + a + " | " + b);
        }
        String na = normalise(ref.body(), extra);
        String nb = normalise(under.body(), extra);
        if (!na.equals(nb)) diffs.add("body: " + firstDifference(na, nb));
        return new Result(diffs.isEmpty(), String.join("; ", diffs), na, nb);
    }

    private String headerValue(Target.Response r, String name, List<Pattern> extra) {
        List<String> v = r.headers().get(name);
        if (v == null) return null;
        return normalise(String.join(", ", v).getBytes(StandardCharsets.UTF_8), extra);
    }

    String normalise(byte[] body, List<Pattern> extra) {
        String s = new String(body, StandardCharsets.UTF_8);
        s = JWT_RE.matcher(s).replaceAll("<jwt>");
        s = SIG_RE.matcher(s).replaceAll("$1<sig>");
        for (Pattern p : extra) s = replaceGroups(s, p);
        Map<String, String> fresh = new LinkedHashMap<>();
        Matcher m = UUID_RE.matcher(s);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String u = m.group().toLowerCase(java.util.Locale.ROOT);
            String rep = seedUuids.contains(u) || u.equals(ReplayCorpus.MISSING) ? m.group() : fresh.computeIfAbsent(u, k -> "<uuid#" + (fresh.size() + 1) + ">");
            m.appendReplacement(sb, Matcher.quoteReplacement(rep));
        }
        m.appendTail(sb);
        s = sb.toString();
        m = TS_RE.matcher(s);
        sb = new StringBuilder();
        while (m.find()) m.appendReplacement(sb, Matcher.quoteReplacement(fresh(m.group()) ? "<ts>" : m.group()));
        m.appendTail(sb);
        return sb.toString();
    }

    /** Each capturing group of p becomes {@code <n>} (the whole match when p has no group). */
    private static String replaceGroups(String s, Pattern p) {
        Matcher m = p.matcher(s);
        StringBuilder sb = new StringBuilder();
        int last = 0;
        while (m.find()) {
            if (m.groupCount() == 0) {
                sb.append(s, last, m.start()).append("<n>");
            } else {
                int at = m.start();
                for (int g = 1; g <= m.groupCount(); g++) {
                    if (m.start(g) < 0) continue;
                    sb.append(s, at, m.start(g)).append("<n>");
                    at = m.end(g);
                }
                sb.append(s, at, m.end());
            }
            last = m.end();
        }
        return sb.append(s.substring(last)).toString();
    }

    private boolean fresh(String ts) {
        try {
            String iso = ts.replace(' ', 'T').replaceAll("([+-]\\d{2})(\\d{2})$", "$1:$2");
            return !OffsetDateTime.parse(iso).toInstant().isBefore(since);
        } catch (DateTimeParseException e) {
            return false;
        }
    }

    static String firstDifference(String a, String b) {
        int i = 0;
        while (i < a.length() && i < b.length() && a.charAt(i) == b.charAt(i)) i++;
        int from = Math.max(0, i - 60);
        return "at " + i + ": «" + clip(a, from, i + 100) + "» vs «" + clip(b, from, i + 100) + "»";
    }

    private static String clip(String s, int from, int to) {
        return s.substring(Math.min(from, s.length()), Math.min(to, s.length())).replace("\n", "\\n").replace("|", "\\|");
    }
}
