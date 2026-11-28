package malkkeum.contract;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/**
 * Turns the generated corpus (parity/replay/corpus.json: every Rust operation with its role, body and query samples)
 * plus the hand-written overrides into concrete requests. Ids come from the seeded database, which both servers have
 * an identical clone of, so a seeded id names the same row on both.
 */
final class ReplayCorpus {
    /** A uuid no seeded row has: the "missing" refusal. */
    static final String MISSING = "00000000-0000-4000-8000-00000000dead";
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{(\\w+):([^}]*)}}");
    private static final Pattern PATH_PARAM = Pattern.compile("\\{([^}]+)}");
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    record Op(String method, String path, String role, String bodyKind, boolean bodyOptional, JsonNode body, JsonNode query,
              boolean replayable, String handler, JsonNode override) {
        String key() { return method + " " + path; }
        boolean mutating() { return !method.equals("GET"); }
    }

    /** One request. token: an identity name from {@link Ids} (null = none). */
    record Case(String op, String name, String method, String uri, String token, String body, String contentType, Map<String, String> headers) {
        String id() { return op + " #" + name; }
    }

    /** The seeded identities and the rows the corpus refers to. */
    static final class Ids {
        final Map<String, String> tokens = new LinkedHashMap<>();
        final Map<String, String> stepups = new LinkedHashMap<>();
        final Map<String, UUID> subject = new LinkedHashMap<>();

        void add(String name, UUID id, String role, int epoch) {
            String token = Common.issueAccess(id, role, epoch);
            tokens.put(name, token);
            subject.put(name, id);
            String s = Common.stepupFor(token);
            if (s != null) stepups.put(name, s);
        }
    }

    static List<Op> load(Path corpus, Path overrides) throws IOException {
        JsonNode c = Common.JSON.readTree(Files.readString(corpus));
        JsonNode o = overrides != null && Files.exists(overrides) ? Common.JSON.readTree(Files.readString(overrides)).path("ops") : Common.JSON.createObjectNode();
        List<Op> out = new ArrayList<>();
        for (JsonNode op : c.get("ops")) {
            String key = op.get("method").asString() + " " + op.get("path").asString();
            JsonNode ov = o.path(key);
            out.add(new Op(op.get("method").asString(), op.get("path").asString(), ov.path("role").asString(op.get("role").asString()),
                    op.path("bodyKind").asString(null), op.path("bodyOptional").asBoolean(false),
                    ov.has("body") ? ov.get("body") : op.get("body"), ov.has("query") ? ov.get("query") : op.get("query"),
                    op.path("replayable").asBoolean(false), op.path("handler").asString(""), ov));
        }
        return out;
    }

    /** Token for the role's happy path, and for its main wrong-role refusal. */
    static String happyIdentity(String role) {
        return switch (role) {
            case "owner", "admin", "staff" -> "owner";
            case "customer", "any", "optional" -> "customer";
            case "pro" -> "pro";
            case "member" -> "member";
            default -> null;
        };
    }

    static String wrongIdentity(String role) {
        return switch (role) {
            case "owner" -> "admin";            // an admin who is not the owner
            case "admin" -> "consultant";
            case "staff" -> "customer";
            case "customer" -> "pro";
            case "pro", "member" -> "customer";
            default -> null;
        };
    }

    /** Cases for one operation: refusals first (they change nothing), then the happy path, then HEAD for GET. */
    static List<Case> cases(Op op, Resolver r) {
        List<Case> out = new ArrayList<>();
        String key = op.key();
        // Console routes that take any token (Auth) and check staff inside: the owner is their caller, a customer the refusal.
        boolean consoleAny = op.path().startsWith("/v1/admin/") && Set.of("any", "optional").contains(op.role());
        String happy = op.override().has("identity") ? op.override().get("identity").asString() : consoleAny ? "owner" : happyIdentity(op.role());
        String uri = r.uri(op, happy, false);
        String body = body(op, r, happy);
        String ct = op.bodyKind() == null && body == null ? null : op.bodyKind() != null && op.bodyKind().equals("multipart") ? null : "application/json";
        Map<String, String> extra = headers(op);
        if (happy != null) out.add(new Case(key, "anon", op.method(), uri, null, body, ct, extra));
        String wrong = op.override().has("wrong") ? op.override().get("wrong").asString(null) : consoleAny ? "customer" : wrongIdentity(op.role());
        if (wrong != null) out.add(new Case(key, "wrong-role", op.method(), uri, wrong, body, ct, extra));
        if ("json".equals(op.bodyKind())) out.add(new Case(key, "bad-json", op.method(), uri, happy, "{", "application/json", extra));
        if (PATH_PARAM.matcher(op.path()).find() && r.hasUuidParam(op)) {
            out.add(new Case(key, "missing", op.method(), r.uri(op, happy, true), happy, body, ct, extra));
        }
        if (!op.override().path("skipHappy").asBoolean(false)) out.add(new Case(key, "happy", op.method(), uri, happy, body, ct, extra));
        for (JsonNode extraCase : op.override().path("cases")) {
            String name = extraCase.get("name").asString();
            String eb = extraCase.has("body") ? r.fill(Common.JSON.writeValueAsString(extraCase.get("body")), happy) : body;
            String ident = extraCase.has("identity") ? extraCase.get("identity").asString(null) : happy;
            String eu = extraCase.has("uri") ? r.fill(extraCase.get("uri").asString(), ident) : uri;
            out.add(new Case(key, name, op.method(), eu, ident, eb, eb == null ? null : "application/json", extra));
        }
        if (op.method().equals("GET")) out.add(new Case(key, "head", "HEAD", uri, happy, null, null, extra));
        return out;
    }

    private static Map<String, String> headers(Op op) {
        Map<String, String> h = new LinkedHashMap<>();
        Iterator<Map.Entry<String, JsonNode>> it = op.override().path("headers").properties().iterator();
        while (it.hasNext()) {
            var e = it.next();
            h.put(e.getKey(), e.getValue().asString());
        }
        return h;
    }

    private static String body(Op op, Resolver r, String identity) {
        if (op.override().has("rawBody")) return r.fill(op.override().get("rawBody").asString(), identity);
        if (op.body() == null || op.body().isNull()) {
            if ("json".equals(op.bodyKind()) && !op.bodyOptional()) return "{}";
            return null;
        }
        return r.fill(Common.JSON.writeValueAsString(op.body()), identity);
    }

    /** Fills placeholders and path parameters from the seeded database. */
    static final class Resolver {
        private final Ids ids;
        private final Map<String, String> cache = new LinkedHashMap<>();
        final List<String> warnings = new ArrayList<>();

        Resolver(Ids ids) { this.ids = ids; }

        boolean hasUuidParam(Op op) {
            Matcher m = PATH_PARAM.matcher(op.path());
            while (m.find()) if (looksUuid(value(op, segmentBefore(op.path(), m.start()), m.group(1), happyIdentity(op.role())))) return true;
            return false;
        }

        String uri(Op op, String identity, boolean missing) {
            if (op.override().has("uri")) {
                String u = fill(op.override().get("uri").asString(), identity);
                return missing ? u.replaceAll("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", MISSING) : u;
            }
            Matcher m = PATH_PARAM.matcher(op.path());
            StringBuilder sb = new StringBuilder();
            while (m.find()) {
                String v = value(op, segmentBefore(op.path(), m.start()), m.group(1), identity);
                if (missing && looksUuid(v)) v = MISSING;
                m.appendReplacement(sb, Matcher.quoteReplacement(v));
            }
            m.appendTail(sb);
            String q = query(op, identity);
            return sb + (q.isEmpty() ? "" : "?" + q);
        }

        private String query(Op op, String identity) {
            if (op.query() == null || !op.query().isObject()) return "";
            List<String> parts = new ArrayList<>();
            for (var e : op.query().properties()) {
                JsonNode v = e.getValue();
                if (v.isNull() || v.isContainer()) continue;
                parts.add(e.getKey() + "=" + java.net.URLEncoder.encode(fill(v.asString(), identity), java.nio.charset.StandardCharsets.UTF_8));
            }
            return String.join("&", parts);
        }

        private static String segmentBefore(String path, int at) {
            String head = path.substring(0, at);
            if (head.endsWith("/")) head = head.substring(0, head.length() - 1);
            return head.substring(head.lastIndexOf('/') + 1);
        }

        private static boolean looksUuid(String v) { return v != null && v.matches("[0-9a-f]{8}-[0-9a-f-]{27}"); }

        /** The text with {{uuid:field}}, {{date:+N}}, {{datetime:+N}}, {{id:name}} and {{sql:...}} filled. */
        String fill(String text, String identity) {
            Matcher m = PLACEHOLDER.matcher(text);
            StringBuilder sb = new StringBuilder();
            while (m.find()) m.appendReplacement(sb, Matcher.quoteReplacement(placeholder(m.group(1), m.group(2), identity)));
            m.appendTail(sb);
            return sb.toString();
        }

        private String placeholder(String kind, String arg, String identity) {
            return switch (kind) {
                case "date" -> LocalDate.now(KST).plusDays(Long.parseLong(arg.replace("+", ""))).toString();
                case "datetime" -> ZonedDateTime.now(KST).plusDays(Long.parseLong(arg.replace("+", ""))).withNano(0).toOffsetDateTime().toString();
                case "id" -> String.valueOf(ids.subject.get(arg));
                case "sql" -> sql(arg, identity);
                case "uuid" -> uuidFor(arg, identity);
                default -> throw new IllegalArgumentException("placeholder " + kind);
            };
        }

        private String uuidFor(String field, String identity) {
            String f = field.toLowerCase(java.util.Locale.ROOT);
            if (f.contains("booking")) return value(null, "bookings", "id", identity);
            if (f.contains("address")) return sql("SELECT id FROM addresses WHERE user_id = {customer} AND deleted_at IS NULL ORDER BY created_at LIMIT 1", identity);
            if (f.contains("payment_method")) return sql("SELECT id FROM payment_methods WHERE user_id = {customer} AND deleted_at IS NULL ORDER BY created_at LIMIT 1", identity);
            if (f.contains("pro")) return String.valueOf(ids.subject.get("pro"));
            if (f.contains("user") || f.contains("customer")) return String.valueOf(ids.subject.get("customer"));
            if (f.contains("staff") || f.contains("assignee")) return String.valueOf(ids.subject.get("consultant"));
            if (f.contains("member")) return String.valueOf(ids.subject.get("member"));
            if (f.contains("checkout")) return sql("SELECT id FROM checkouts ORDER BY created_at LIMIT 1", identity);
            if (f.contains("subscription")) return sql("SELECT id FROM subscriptions ORDER BY created_at LIMIT 1", identity);
            if (f.contains("thread")) return sql("SELECT id FROM chat_threads ORDER BY created_at LIMIT 1", identity);
            return MISSING;
        }

        /** Seeded value for a path parameter, chosen for the identity making the call. */
        String value(Op op, String segment, String param, String identity) {
            String who = identity == null ? "" : identity;
            boolean partner = op != null && op.path().startsWith("/v1/partner");
            boolean member = op != null && op.path().startsWith("/v1/member");
            boolean admin = op != null && op.path().startsWith("/v1/admin");
            if (op != null && op.path().contains("/host/jobs/")) return sql("SELECT id FROM host_jobs ORDER BY created_at, id LIMIT 1", identity);
            String q = switch (segment + "/" + param) {
                case "reviews/booking_id" -> "SELECT booking_id FROM reviews ORDER BY created_at, booking_id LIMIT 1";
                case "bookings/id", "jobs/id" -> member
                        ? "SELECT id FROM bookings WHERE assignee_id = {member} ORDER BY visit_date DESC, id LIMIT 1"
                        : partner ? "SELECT id FROM bookings WHERE pro_id = {pro} ORDER BY visit_date DESC, id LIMIT 1"
                        : admin || who.equals("owner") ? "SELECT id FROM bookings ORDER BY created_at DESC, id LIMIT 1"
                        : "SELECT id FROM bookings WHERE user_id = {customer} ORDER BY created_at DESC, id LIMIT 1";
                case "addresses/id" -> "SELECT id FROM addresses WHERE user_id = {customer} AND deleted_at IS NULL ORDER BY created_at, id LIMIT 1";
                case "campaigns/id" -> "SELECT id FROM campaigns ORDER BY created_at, id LIMIT 1";
                case "cases/id" -> partner ? "SELECT c.id FROM cases c JOIN bookings b ON b.id = c.booking_id WHERE b.pro_id = {pro} ORDER BY c.created_at, c.id LIMIT 1"
                        : "SELECT id FROM cases ORDER BY created_at, id LIMIT 1";
                case "checkouts/id" -> admin ? "SELECT id FROM checkouts ORDER BY created_at, id LIMIT 1"
                        : "SELECT id FROM checkouts WHERE user_id = {customer} ORDER BY created_at, id LIMIT 1";
                case "content/id" -> "SELECT id FROM content_items ORDER BY id LIMIT 1";
                case "customers/id", "points/user_id" -> "SELECT {customer}";
                case "domains/host" -> "SELECT 'old.example.com'";
                case "checklist/id" -> "SELECT 'dns'";
                case "files/name" -> "SELECT file FROM uploads ORDER BY created_at, id LIMIT 1";
                case "manifest/app" -> "SELECT 'customer'";
                case "notify-templates/kind" -> "SELECT 'booking.created'";
                case "partners/pro_id", "toss-sellers/pro_id", "pros/id" -> "SELECT {pro}";
                case "payment-methods/id" -> "SELECT id FROM payment_methods WHERE user_id = {customer} AND deleted_at IS NULL ORDER BY created_at, id LIMIT 1";
                case "payouts/id" -> "SELECT id FROM payouts ORDER BY created_at, id LIMIT 1";
                case "renewals/id" -> "SELECT id FROM renewals ORDER BY id LIMIT 1";
                case "service-groups/code" -> "SELECT code FROM service_groups ORDER BY sort_order, code LIMIT 1";
                case "services/code" -> "SELECT code FROM services ORDER BY sort_order, code LIMIT 1";
                case "sessions/family" -> "SELECT family_id::text FROM refresh_tokens WHERE subject = {customer} ORDER BY created_at LIMIT 1";
                case "settings/group" -> "SELECT 'business'";
                case "settlements/id" -> "SELECT id FROM settlements ORDER BY created_at, id LIMIT 1";
                case "setup/section" -> "SELECT 'solapi'";
                case "staff/id" -> "SELECT {consultant}";
                case "subscriptions/id" -> admin ? "SELECT id FROM subscriptions ORDER BY created_at, id LIMIT 1"
                        : partner ? "SELECT id FROM subscriptions WHERE preferred_pro_id = {pro} ORDER BY created_at, id LIMIT 1"
                        : "SELECT id FROM subscriptions WHERE user_id = {customer} ORDER BY created_at, id LIMIT 1";
                case "visits/visit" -> "SELECT v.id FROM subscription_visits v JOIN subscriptions s ON s.id = v.subscription_id WHERE s.user_id = {customer} ORDER BY v.visit_date, v.id LIMIT 1";
                case "tax-invoices/id" -> "SELECT id FROM tax_invoice_requests ORDER BY created_at, id LIMIT 1";
                case "team/id" -> "SELECT id FROM team_members WHERE pro_id = {pro} ORDER BY created_at, id LIMIT 1";
                case "team-members/id" -> "SELECT id FROM team_members WHERE invite_status = 'pending_approval' ORDER BY created_at, id LIMIT 1";
                case "threads/id" -> partner ? "SELECT id FROM chat_threads WHERE pro_id = {pro} ORDER BY created_at, id LIMIT 1"
                        : admin || who.equals("owner") ? "SELECT id FROM chat_threads ORDER BY created_at, id LIMIT 1"
                        : "SELECT id FROM chat_threads WHERE user_id = {customer} ORDER BY created_at, id LIMIT 1";
                case "waitlist/id" -> "SELECT id FROM waitlist_entries ORDER BY joined_at, id LIMIT 1";
                case "{id}/action" -> "SELECT 'retry'";
                case "{kind}/locale" -> "SELECT 'ko'";
                case "c/service" -> "SELECT 'move_in'";
                case "{service}/district" -> "SELECT '11680'";
                case "/file" -> "SELECT 'robots-check.txt'";
                default -> throw new IllegalStateException("no seed value for path parameter " + segment + "/{" + param + "}");
            };
            return sql(q, identity);
        }

        /** The first column of the first row, or the missing uuid when the seed has no such row. Cached per query. */
        String sql(String q, String identity) {
            String text = q;
            for (var e : ids.subject.entrySet()) text = text.replace("{" + e.getKey() + "}", "'" + e.getValue() + "'::uuid");
            final String run = text;
            return cache.computeIfAbsent(run, k -> {
                try {
                    List<List<Object>> rows = Common.rows(run);
                    return rows.isEmpty() || rows.get(0).get(0) == null ? MISSING : String.valueOf(rows.get(0).get(0));
                } catch (IllegalStateException e) {
                    // A wrong lookup is the harness's bug, not a server diff: listed in the report, the case uses the missing id.
                    warnings.add(e.getMessage().lines().findFirst().orElse(run));
                    return MISSING;
                }
            });
        }
    }

    private ReplayCorpus() {}
}
