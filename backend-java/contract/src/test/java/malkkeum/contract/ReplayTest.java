package malkkeum.contract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * Differential replay of every Rust operation (00-plan.md §12.3). Both servers run on their own clone of one seeded
 * template database (03 §3.4), so the same request sequence meets the same state on each side. For each operation the
 * corpus gives: no token, the main wrong role, a malformed JSON body, a uuid no row has, the happy path with a body
 * built from the Rust request type (overrides.json corrects the ones that need real values), a wrong method (the
 * {@code allow} header is the live route table) and HEAD for every GET. Every case goes to Rust first, then to Java,
 * back to back. The report lists each operation with every case's two statuses and the verdict.
 *
 * <p>Env: CONTRACT_BASE_URL (Java), CONTRACT_REFERENCE_URL (Rust), CONTRACT_DATABASE_URL (the Java clone; read for seeded
 * ids only), CONTRACT_JWT_SECRET, REPLAY_CORPUS, REPLAY_OVERRIDES, REPLAY_REPORT. parity/replay/run.sh sets all of them.
 */
class ReplayTest {
    private static final List<String> METHODS = List.of("GET", "POST", "PUT", "PATCH", "DELETE");

    /** code: the error code of Rust's answer when it refused (shown for happy cases that did not reach 2xx). */
    record Outcome(ReplayCorpus.Case c, int ref, int java, String verdict, String detail, String code) {}

    private static final Pattern ERROR_CODE = Pattern.compile("\\{\"error\":\\{\"code\":\"([^\"]+)\"");

    @Test
    void everyOperationAnswersAsRustDoes() throws Exception {
        String corpus = System.getenv("REPLAY_CORPUS");
        // Skips only when the reference itself is absent: no Rust server or no corpus to replay.
        assumeTrue(corpus != null && !corpus.isBlank() && Target.reference().isPresent() && Common.enabled(),
                "set REPLAY_CORPUS, CONTRACT_REFERENCE_URL, CONTRACT_DATABASE_URL and CONTRACT_JWT_SECRET (parity/replay/run.sh does)");
        Target rust = Target.reference().orElseThrow();
        Target java = Target.underTest();
        Path overridesPath = Path.of(System.getenv().getOrDefault("REPLAY_OVERRIDES", Path.of(corpus).resolveSibling("overrides.json").toString()));
        JsonNode overrides = Files.exists(overridesPath) ? Common.JSON.readTree(Files.readString(overridesPath)) : Common.JSON.createObjectNode();
        List<ReplayCorpus.Op> ops = ReplayCorpus.load(Path.of(corpus), overridesPath);
        Instant start = Instant.now();
        ReplayDiff diff = new ReplayDiff(seedUuids(), start);
        ReplayCorpus.Ids ids = identities();
        ReplayCorpus.Resolver resolver = new ReplayCorpus.Resolver(ids);
        Target.awaitSameBrand(rust, java);

        List<ReplayCorpus.Case> plan = plan(ops, resolver);
        Map<String, List<Outcome>> byOp = new LinkedHashMap<>();
        ops.forEach(o -> byOp.put(o.key(), new ArrayList<>()));
        for (ReplayCorpus.Case c : plan) {
            ReplayCorpus.Op op = ops.stream().filter(o -> o.key().equals(c.op())).findFirst().orElseThrow();
            List<Pattern> extra = new ArrayList<>();
            op.override().path("normalise").forEach(p -> extra.add(Pattern.compile(p.asString())));
            overrides.path("normalise").forEach(p -> extra.add(Pattern.compile(p.asString())));
            Target.Response a = send(rust, c, ids);
            Target.Response b = send(java, c, ids);
            ReplayDiff.Result r = diff.compare(a, b, extra);
            String explained = explanation(overrides, c);
            String verdict = r.same() ? "same" : explained != null ? "explained" : "DIFF";
            java.util.regex.Matcher code = ERROR_CODE.matcher(new String(a.body(), StandardCharsets.UTF_8));
            byOp.get(c.op()).add(new Outcome(c, a.status(), b.status(), verdict, r.same() ? "" : explained != null ? explained + " (" + r.detail() + ")" : r.detail(),
                    code.lookingAt() ? code.group(1) : null));
        }
        Path report = Path.of(System.getenv().getOrDefault("REPLAY_REPORT", "replay-report.md"));
        List<String> unexplained = writeReport(report, ops, byOp, overrides, start, resolver.warnings);
        assertEquals(List.of(), unexplained, "unexplained replay diffs (report: " + report.toAbsolutePath() + ")");
    }

    /**
     * Order: every GET (they change nothing), then the refusals of every write, then the happy writes (PUT/PATCH/POST, then
     * DELETE), and last the ones overrides.json marks "last" (sign-out, session revocation, demo clear: they end
     * identities or data the rest uses).
     */
    private static List<ReplayCorpus.Case> plan(List<ReplayCorpus.Op> ops, ReplayCorpus.Resolver r) {
        List<ReplayCorpus.Case> reads = new ArrayList<>();
        List<ReplayCorpus.Case> refusals = new ArrayList<>();
        List<ReplayCorpus.Case> writes = new ArrayList<>();
        List<ReplayCorpus.Case> deletes = new ArrayList<>();
        List<ReplayCorpus.Case> last = new ArrayList<>();
        Map<String, Set<String>> methodsByPath = new LinkedHashMap<>();
        for (ReplayCorpus.Op op : ops) methodsByPath.computeIfAbsent(op.path(), k -> new HashSet<>()).add(op.method());
        Set<String> wrongMethodDone = new HashSet<>();
        for (ReplayCorpus.Op op : ops) {
            if (op.override().path("skip").isString()) continue;
            List<ReplayCorpus.Case> cs = ReplayCorpus.cases(op, r);
            if (wrongMethodDone.add(op.path())) {
                String unmounted = METHODS.stream().filter(m -> !methodsByPath.get(op.path()).contains(m)).findFirst().orElse(null);
                if (unmounted != null) {
                    ReplayCorpus.Case any = cs.get(0);
                    cs.add(new ReplayCorpus.Case(op.key(), "method-" + unmounted, unmounted, any.uri(), null, null, null, Map.of()));
                }
            }
            for (ReplayCorpus.Case c : cs) {
                boolean happyWrite = op.mutating() && (c.name().equals("happy") || !Set.of("anon", "wrong-role", "bad-json", "missing").contains(c.name())
                        && !c.name().startsWith("method-"));
                if (!op.mutating()) reads.add(c);
                else if (!happyWrite) refusals.add(c);
                else if (op.override().path("last").asBoolean(false)) last.add(c);
                else if (op.method().equals("DELETE")) deletes.add(c);
                else writes.add(c);
            }
        }
        last.sort(Comparator.comparingInt(c -> ops.stream().filter(o -> o.key().equals(c.op())).findFirst().orElseThrow().override().path("lastOrder").asInt(0)));
        List<ReplayCorpus.Case> out = new ArrayList<>(reads);
        out.addAll(refusals);
        out.addAll(writes);
        out.addAll(deletes);
        out.addAll(last);
        return out;
    }

    private static Target.Response send(Target t, ReplayCorpus.Case c, ReplayCorpus.Ids ids) {
        List<String> h = new ArrayList<>();
        if (c.token() != null) {
            String token = ids.tokens.get(c.token());
            if (token == null) throw new IllegalStateException("no identity " + c.token());
            h.addAll(List.of("authorization", "Bearer " + token));
            String stepup = ids.stepups.get(c.token());
            // Owner routes spend a step-up on first use: every request gets its own, as a console re-asks per action.
            if (stepup != null) h.addAll(List.of(Common.freshStepups("x-step-up", stepup)));
        }
        if (c.contentType() != null && c.body() != null) h.addAll(List.of("content-type", c.contentType()));
        c.headers().forEach((k, v) -> h.addAll(List.of(k, v)));
        return t.sendBytes(c.method(), c.uri(), c.body() == null ? null : c.body().getBytes(StandardCharsets.UTF_8), h.toArray(String[]::new));
    }

    private static String explanation(JsonNode overrides, ReplayCorpus.Case c) {
        JsonNode e = overrides.path("explained");
        if (e.has(c.id())) return e.get(c.id()).asString();
        if (e.has(c.op() + " #*")) return e.get(c.op() + " #*").asString();
        if (e.has("* #" + c.name())) return e.get("* #" + c.name()).asString();
        return null;
    }

    /** Every uuid stored in the seeded database (both clones hold the same ones): these stay as they are in bodies. */
    private static Set<String> seedUuids() {
        Set<String> out = new HashSet<>();
        for (List<Object> col : Common.rows("SELECT table_name, column_name FROM information_schema.columns WHERE table_schema = 'public' AND data_type = 'uuid'")) {
            for (List<Object> v : Common.rows("SELECT DISTINCT \"" + col.get(1) + "\"::text FROM \"" + col.get(0) + "\" WHERE \"" + col.get(1) + "\" IS NOT NULL")) {
                out.add(String.valueOf(v.get(0)));
            }
        }
        return out;
    }

    /** The replay identities: the owner run.sh adds to the template, the seeded admin and consultant, and demo users. */
    private static ReplayCorpus.Ids identities() {
        ReplayCorpus.Ids ids = new ReplayCorpus.Ids();
        ids.add("owner", one("SELECT id FROM staff WHERE email = 'owner@replay.local'"), "staff_admin", ownerEpoch());
        ids.add("admin", one("SELECT id FROM staff WHERE email = 'admin@replay.local'"), "staff_admin", 0);
        ids.add("consultant", one("SELECT id FROM staff WHERE email = 'consultant@replay.local'"), "staff_consultant", 0);
        ids.add("customer", one("SELECT user_id FROM bookings b JOIN users u ON u.id = b.user_id WHERE u.deleted_at IS NULL GROUP BY user_id ORDER BY count(*) DESC, user_id LIMIT 1"), "customer", 0);
        ids.add("pro", one("SELECT pro_id FROM bookings b JOIN pros p ON p.id = b.pro_id WHERE p.deleted_at IS NULL AND p.status = 'verified' GROUP BY pro_id ORDER BY count(*) DESC, pro_id LIMIT 1"), "pro", 0);
        UUID member = Common.one("SELECT id FROM team_members WHERE pro_id = $1 AND invite_status = 'active' ORDER BY created_at, id LIMIT 1", ids.subject.get("pro"));
        if (member == null) member = one("SELECT id FROM team_members WHERE invite_status = 'active' ORDER BY created_at, id LIMIT 1");
        ids.add("member", member, "member", 0);
        return ids;
    }

    private static int ownerEpoch() {
        Object e = Common.one("SELECT session_epoch FROM staff WHERE is_owner AND active ORDER BY created_at LIMIT 1");
        return e == null ? 0 : ((Number) e).intValue();
    }

    private static UUID one(String sql) {
        UUID id = Common.one(sql);
        if (id == null) throw new IllegalStateException("the seeded database has no row for: " + sql);
        return id;
    }

    private static List<String> writeReport(Path path, List<ReplayCorpus.Op> ops, Map<String, List<Outcome>> byOp, JsonNode overrides, Instant start,
                                            List<String> warnings) throws Exception {
        List<String> unexplained = new ArrayList<>();
        int same = 0;
        int explained = 0;
        int happy2xx = 0;
        int opsClean = 0;
        StringBuilder rows = new StringBuilder();
        for (ReplayCorpus.Op op : ops) {
            List<Outcome> outs = byOp.get(op.key());
            String skip = op.override().path("skip").asString(null);
            if (skip != null) {
                rows.append("| `").append(op.key()).append("` | ").append(op.role()).append(" | skipped: ").append(skip).append(" | skipped |\n");
                continue;
            }
            boolean clean = true;
            StringBuilder cells = new StringBuilder();
            for (Outcome o : outs) {
                if (o.verdict().equals("same")) same++;
                else if (o.verdict().equals("explained")) explained++;
                else {
                    clean = false;
                    unexplained.add(o.c().id() + ": " + o.detail());
                }
                if (o.c().name().equals("happy") && o.ref() / 100 == 2) happy2xx++;
                cells.append(o.c().name()).append(' ').append(o.ref()).append(o.ref() == o.java() ? "" : "/" + o.java())
                        .append(o.c().name().equals("happy") && o.code() != null ? " " + o.code() : "")
                        .append(o.verdict().equals("same") ? "" : o.verdict().equals("explained") ? " (expl.)" : " **DIFF**").append(", ");
            }
            if (clean) opsClean++;
            rows.append("| `").append(op.key()).append("` | ").append(op.role()).append(" | ").append(cells.length() > 2 ? cells.substring(0, cells.length() - 2) : "")
                    .append(" | ").append(clean ? "clean" : "**diff**").append(" |\n");
        }
        StringBuilder md = new StringBuilder();
        md.append("# Differential replay report\n\n");
        md.append("Run ").append(start).append(". Rust (reference) vs Java, each on its own clone of one seeded template database.\n\n");
        int total = byOp.values().stream().mapToInt(List::size).sum();
        long skipped = ops.stream().filter(o -> o.override().path("skip").isString()).count();
        md.append("| | count |\n|---|---|\n");
        md.append("| operations (Rust router) | ").append(ops.size()).append(" |\n");
        md.append("| operations with no unexplained diff | ").append(opsClean).append(" |\n");
        md.append("| operations skipped (reason in table) | ").append(skipped).append(" |\n");
        md.append("| requests replayed (each to both servers) | ").append(total).append(" |\n");
        md.append("| identical after normalisation | ").append(same).append(" |\n");
        md.append("| explained differences | ").append(explained).append(" |\n");
        md.append("| **unexplained differences** | ").append(unexplained.size()).append(" |\n");
        md.append("| operations whose happy case got a 2xx from Rust | ").append(happy2xx).append(" |\n\n");
        md.append("Cell format: `case status` (one number when both servers agree, `rust/java` when not).\n\n");
        if (!unexplained.isEmpty()) {
            md.append("## Unexplained differences\n\n");
            unexplained.forEach(u -> md.append("- ").append(u.replace("\n", " ")).append('\n'));
            md.append('\n');
        }
        md.append("## Explained (intentional) differences\n\n");
        overrides.path("explained").properties().forEach(e -> md.append("- `").append(e.getKey()).append("`: ").append(e.getValue().asString()).append('\n'));
        md.append("\n## Every operation\n\n| operation | role | cases | result |\n|---|---|---|---|\n").append(rows);
        Files.createDirectories(path.toAbsolutePath().getParent());
        Files.writeString(path, md.toString(), StandardCharsets.UTF_8);
        return unexplained;
    }
}
