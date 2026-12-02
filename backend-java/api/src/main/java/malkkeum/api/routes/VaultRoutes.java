package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Codec;
import malkkeum.api.security.Crypto;
import malkkeum.api.security.Features;
import malkkeum.api.security.Guard;
import malkkeum.api.security.Owner;
import malkkeum.api.security.Rank;
import malkkeum.api.security.RateLimit;
import malkkeum.api.security.StepUp;
import malkkeum.api.security.Totp;
import malkkeum.api.security.Vault;
import malkkeum.domain.Req;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * M10.4 shared company vault ({@code feature.company_vault}). Admins keep logins, authenticator seeds, notes and
 * documents and share each one only to ranks below themselves; staff and team see what is shared to them. Every
 * reveal, copy and authenticator code is audited and rate-limited, staff need a recent step-up for them, team members
 * reveal logins only, and an authenticator item answers its current code, never the seed. Paths sit under the
 * work-host prefixes ({@code /v1/admin}, {@code /v1/staff}, {@code /v1/team}). Off, every route answers 404 but to the
 * developer (the self-test path). Java only.
 */
@RestController
public class VaultRoutes {
    static final int REVEALS_PER_HOUR = 30;
    static final int MAX_DOC_BYTES = 5 * 1024 * 1024;
    private static final int DOC_BODY_LIMIT = 7 * 1024 * 1024 + 64 * 1024;
    static final int MAX_SHARES = 50;
    private static final int MAX_TITLE = 100;
    private static final int MAX_TEXT = 500;
    private static final int MAX_SECRET = 4000;
    static final List<String> SELF_TEST = List.of("vault.created", "vault.reveal", "vault.rotated");

    private final JdbcClient db;
    private final Config cfg;
    private final TransactionTemplate tx;
    private final Guard guard;
    private final Owner owner;

    public VaultRoutes(JdbcClient db, Config cfg, TransactionTemplate tx, Guard guard, Owner owner) {
        this.db = db;
        this.cfg = cfg;
        this.tx = tx;
        this.guard = guard;
        this.owner = owner;
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record ItemInput(String kind, @Req String title, String url, String username, String secret, String fileB64, String fileName) {}

    record ShareInput(@Req String scope, @Req String ref) {}

    record SharesInput(@Req List<ShareInput> shares) {}

    /** Who looks: rank, and the personal share scope ('staff' id or 'crew' leader id) with the role name it matches. */
    record Viewer(Auth.Caller a, Rank rank) {
        String role() { return rank.name().toLowerCase(java.util.Locale.ROOT); }

        String personal() { return rank == Rank.TEAM ? "crew" : "staff"; }
    }

    // ------------------------------------------------------------------ callers and the switch

    /** Off: 404 to all but the developer. Called after the rank check, so a lower rank still sees its 403. */
    private void gate(Auth.Caller a) {
        if (!Features.on(db, Features.COMPANY_VAULT) && !(a.role() == Auth.Role.STAFF_ADMIN && owner.isOwner(a.id()))) throw ApiError.notFound();
    }

    private Viewer staff(HttpServletRequest req) {
        Auth.Caller a = guard.staff(req);
        Viewer v = new Viewer(a, guard.rank(a));
        gate(a);
        return v;
    }

    private Viewer admin(HttpServletRequest req) {
        Auth.Caller a = guard.admin(req);
        Viewer v = new Viewer(a, guard.rank(a));
        gate(a);
        return v;
    }

    /** A live DODA team leader or pool worker; every other caller 403. */
    private Viewer team(HttpServletRequest req) {
        Auth.Caller a = guard.auth(req);
        boolean ok = a.role() == Auth.Role.PRO ? Guard.isTeamLeader(db, a.id()) : a.role() == Auth.Role.MEMBER && Guard.isWorker(db, a.id());
        if (!ok) throw ApiError.forbidden();
        gate(a);
        return new Viewer(a, Rank.TEAM);
    }

    // ------------------------------------------------------------------ visibility

    /**
     * Items the viewer sees ($1 = viewer id): the developer every one; an admin those not made by the developer and the
     * developer's shared to admins or to them; staff and team only what is shared to their rank or to them, team logins only.
     */
    static String visible(Viewer v) {
        String shared = "EXISTS (SELECT 1 FROM vault_shares s WHERE s.item_id = i.id AND ((s.scope = 'role' AND s.ref = '" + v.role()
                + "') OR (s.scope = '" + v.personal() + "' AND s.ref = $1)))";
        return switch (v.rank()) {
            case DEVELOPER -> "($1::text IS NOT NULL)";
            case ADMIN -> "(NOT i.dev_item OR " + shared + ")";
            case STAFF -> shared;
            case TEAM -> "(i.kind = 'login' AND " + shared + ")";
            case CUSTOMER -> "FALSE";
        };
    }

    private static final String COLS = "i.id, i.kind, i.title, i.url, i.username, i.file_name, i.updated_at, i.dev_item";

    private List<Map<String, Object>> list(Viewer v) {
        boolean manager = v.rank().outranks(Rank.STAFF);
        List<Map<String, Object>> items = Sql.on(db, "SELECT " + COLS + " FROM vault_items i WHERE i.deleted_at IS NULL AND " + visible(v)
                + " ORDER BY i.title, i.id", v.a().id().toString())
                .query((rs, n) -> {
                    Map<String, Object> m = Json.obj("id", rs.getObject(1, UUID.class).toString(), "kind", rs.getString(2), "title", rs.getString(3),
                            "url", rs.getString(4), "username", rs.getString(5), "file_name", rs.getString(6),
                            "updated_at", rs.getObject(7, OffsetDateTime.class).toInstant().toString());
                    if (manager) m.put("editable", v.rank() == Rank.DEVELOPER || !rs.getBoolean(8));
                    return m;
                }).list();
        if (manager) attachShares(items);
        return items;
    }

    private void attachShares(List<Map<String, Object>> items) {
        Map<String, List<Object>> by = new HashMap<>();
        Sql.on(db, "SELECT s.item_id, s.scope, s.ref FROM vault_shares s JOIN vault_items i ON i.id = s.item_id WHERE i.deleted_at IS NULL ORDER BY s.scope, s.ref")
                .query((rs, n) -> by.computeIfAbsent(rs.getObject(1, UUID.class).toString(), k -> new ArrayList<>())
                        .add(Json.obj("scope", rs.getString(2), "ref", rs.getString(3))))
                .list();
        for (Map<String, Object> m : items) m.put("shares", by.getOrDefault((String) m.get("id"), List.of()));
    }

    private record Item(UUID id, String kind, String title, String secretCt, String wrapped, int version, String upload, String fileName, boolean devItem) {}

    private static final String ITEM_COLS = "i.id, i.kind, i.title, i.secret_ct, i.dek_wrapped, i.key_version, i.upload_id, i.file_name, i.dev_item";

    private static Item item(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Item(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getInt(6),
                rs.getString(7), rs.getString(8), rs.getBoolean(9));
    }

    /** A live item the viewer sees, else 404 (an unseen item and a missing one answer alike). */
    private Item seen(Viewer v, UUID id) {
        return Sql.on(db, "SELECT " + ITEM_COLS + " FROM vault_items i WHERE i.id = $2 AND i.deleted_at IS NULL AND " + visible(v), v.a().id().toString(), id)
                .query((rs, n) -> item(rs)).optional().orElseThrow(ApiError::notFound);
    }

    // ------------------------------------------------------------------ reading

    @GetMapping("/v1/staff/vault/items")
    public ResponseEntity<byte[]> staffItems(HttpServletRequest req) { return Http.json(200, Json.obj("items", list(staff(req)))); }

    @GetMapping("/v1/team/vault/items")
    public ResponseEntity<byte[]> teamItems(HttpServletRequest req) { return Http.json(200, Json.obj("items", list(team(req)))); }

    @PostMapping("/v1/staff/vault/items/{id}/reveal")
    public ResponseEntity<byte[]> reveal(HttpServletRequest req, @PathVariable("id") String id) { return open(req, staff(req), id, "vault.reveal"); }

    @PostMapping("/v1/staff/vault/items/{id}/copy")
    public ResponseEntity<byte[]> copy(HttpServletRequest req, @PathVariable("id") String id) { return open(req, staff(req), id, "vault.copy"); }

    @PostMapping("/v1/team/vault/items/{id}/reveal")
    public ResponseEntity<byte[]> teamReveal(HttpServletRequest req, @PathVariable("id") String id) { return open(req, team(req), id, "vault.reveal"); }

    /** Staff need a recent step-up (team members sign in with a bound device and a phone code). Every try counts. */
    private Item checked(HttpServletRequest req, Viewer v, String idText) {
        UUID id = AuthRoutes.pathUuid(idText);
        if (v.rank() != Rank.TEAM) StepUp.requireStaffStepup(db, cfg, v.a(), req.getHeader(StepUp.STEP_UP_HEADER));
        if (RateLimit.windowHits(db, "vault:" + v.a().id(), Duration.ofHours(1)) > REVEALS_PER_HOUR) throw ApiError.rateLimited();
        return seen(v, id);
    }

    private ResponseEntity<byte[]> open(HttpServletRequest req, Viewer v, String idText, String action) {
        Item it = checked(req, v, idText);
        if (it.kind().equals("totp")) throw ApiError.conflict("vault_code_only");
        boolean doc = it.kind().equals("document");
        if (doc && action.equals("vault.copy")) throw ApiError.conflict("vault_not_copyable");
        byte[] dek = Vault.dek(cfg.dataKey(), it.id(), it.wrapped(), it.version());
        Map<String, Object> out = doc
                ? Json.obj("file_b64", Codec.b64(readDoc(dek, it)), "file_name", it.fileName())
                : Json.obj("secret", secret(dek, it));
        audit(v, action, it);
        return noStore(out);
    }

    /** The current authenticator code of a totp item and the seconds it stays valid; the seed never leaves the server. */
    @GetMapping("/v1/staff/vault/items/{id}/totp")
    public ResponseEntity<byte[]> totp(HttpServletRequest req, @PathVariable("id") String idText) {
        Viewer v = staff(req);
        Item it = checked(req, v, idText);
        if (!it.kind().equals("totp")) throw ApiError.conflict("vault_not_code");
        byte[] seed = Totp.decodeSecret(secret(Vault.dek(cfg.dataKey(), it.id(), it.wrapped(), it.version()), it))
                .orElseThrow(() -> new IllegalStateException("vault totp seed unreadable: " + it.id()));
        long now = System.currentTimeMillis() / 1000;
        String code = String.format("%0" + Totp.DIGITS + "d", Totp.codeAt(seed, now / Totp.STEP_SECS));
        audit(v, "vault.totp", it);
        return noStore(Json.obj("code", code, "expires_in", Totp.STEP_SECS - now % Totp.STEP_SECS));
    }

    private static String secret(byte[] dek, Item it) {
        return Vault.openField(dek, it.id(), "secret", it.secretCt()).orElseThrow(() -> new IllegalStateException("vault secret does not open: " + it.id()));
    }

    private void audit(Viewer v, String action, Item it) {
        Ops.audit(db, v.rank() == Rank.TEAM ? "team" : "staff", v.a().id(), action, it.id().toString(), Json.obj("kind", it.kind()));
    }

    private static ResponseEntity<byte[]> noStore(Object body) {
        return ResponseEntity.status(200).header("cache-control", "no-store").contentType(MediaType.APPLICATION_JSON).body(SerdeJson.bytes(body));
    }

    // ------------------------------------------------------------------ documents (encrypted before they touch the disk)

    private Path docDir() {
        Path dir = cfg.uploadDir().resolve("vault");
        try {
            return Files.createDirectories(dir);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private String writeDoc(byte[] dek, UUID id, byte[] plain) {
        String name = id + "-" + Codec.hex(Codec.random(8)) + ".bin";
        try {
            Files.write(docDir().resolve(name), Crypto.seal(dek, Crypto.vaultAad(id, "file"), plain));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return name;
    }

    private byte[] readDoc(byte[] dek, Item it) {
        try {
            byte[] sealed = Files.readAllBytes(docDir().resolve(it.upload()));
            return Crypto.open(dek, Crypto.vaultAad(it.id(), "file"), sealed).orElseThrow(() -> new IllegalStateException("vault file does not open: " + it.id()));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void dropDoc(String name) {
        if (name == null) return;
        try {
            Files.deleteIfExists(docDir().resolve(name));
        } catch (IOException e) {
            org.slf4j.LoggerFactory.getLogger(VaultRoutes.class).warn("vault file not removed: {}", e.toString());
        }
    }

    // ------------------------------------------------------------------ admin: create, edit, delete, share

    private static ItemInput body(HttpServletRequest req) {
        Body.Parsed p = Body.struct(req, DOC_BODY_LIMIT, ItemInput.class);
        Body.denyUnknown(p, ItemInput.class);
        ItemInput v = Body.bind(p.node(), ItemInput.class);
        p.end();
        return v;
    }

    private static String text(String v, int max, String code) {
        if (v == null || v.isBlank()) return null;
        String t = v.strip();
        if (t.codePointCount(0, t.length()) > max) throw ApiError.badRequest(code);
        return t;
    }

    /** A checked secret for the kind: required on create, optional (kept) on edit; a totp seed must be base32. */
    static String checkedSecret(String kind, String raw, boolean required) {
        if (kind.equals("document")) return null;
        if (raw == null || raw.isEmpty()) {
            if (required) throw ApiError.badRequest("secret_required");
            return null;
        }
        if (raw.codePointCount(0, raw.length()) > MAX_SECRET) throw ApiError.badRequest("secret_too_long");
        if (!kind.equals("totp")) return raw;
        String seed = raw.replace(" ", "").replace("-", "").toUpperCase(java.util.Locale.ROOT);
        if (Totp.decodeSecret(seed).filter(b -> b.length >= 10).isEmpty()) throw ApiError.badRequest("vault_invalid_seed");
        return seed;
    }

    /** A document's bytes (required on create) and a plain file name; null when no file came. */
    static byte[] checkedFile(String kind, ItemInput in, boolean required) {
        if (!kind.equals("document")) {
            if (in.fileB64() != null) throw ApiError.badRequest("file_not_allowed");
            return null;
        }
        if (in.fileB64() == null) {
            if (required) throw ApiError.badRequest("file_required");
            return null;
        }
        byte[] b = Codec.unb64(in.fileB64()).orElseThrow(() -> ApiError.badRequest("invalid_file"));
        if (b.length == 0 || b.length > MAX_DOC_BYTES) throw ApiError.badRequest("file_too_large");
        String n = in.fileName();
        if (n == null || n.isBlank() || n.length() > MAX_TITLE || n.chars().anyMatch(c -> c < 0x20 || c == '/' || c == '\\') || n.startsWith("."))
            throw ApiError.badRequest("invalid_file_name");
        return b;
    }

    @PostMapping("/v1/admin/vault/items")
    public ResponseEntity<byte[]> create(HttpServletRequest req) {
        Viewer v = admin(req);
        ItemInput in = body(req);
        String kind = in.kind() == null ? "" : in.kind();
        if (!List.of("login", "totp", "note", "document").contains(kind)) throw ApiError.badRequest("invalid_kind");
        String title = Optional.ofNullable(text(in.title(), MAX_TITLE, "title_too_long")).orElseThrow(() -> ApiError.badRequest("title_required"));
        String secret = checkedSecret(kind, in.secret(), true);
        byte[] file = checkedFile(kind, in, true);
        UUID id = UUID.randomUUID();
        byte[] dek = Crypto.newDek();
        String upload = file == null ? null : writeDoc(dek, id, file);
        try {
            tx.executeWithoutResult(s -> {
                int version = Vault.currentVersionLocked(db);
                Sql.on(db, """
                        INSERT INTO vault_items (id, kind, title, url, username, file_name, secret_ct, dek_wrapped, key_version, upload_id, dev_item, created_by)
                        VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10, $11, $12)""",
                        id, kind, title, text(in.url(), MAX_TEXT, "url_too_long"), text(in.username(), MAX_TEXT, "username_too_long"),
                        file == null ? null : in.fileName().strip(), secret == null ? null : Vault.sealField(dek, id, "secret", secret),
                        Crypto.wrapDek(Crypto.vaultKek(cfg.dataKey(), version), id, dek), version, upload, v.rank() == Rank.DEVELOPER, v.a().id()).update();
            });
        } catch (RuntimeException e) {
            dropDoc(upload);
            throw e;
        }
        Ops.audit(db, "staff", v.a().id(), "vault.created", id.toString(), Json.obj("kind", kind));
        return Http.json(201, Json.obj("id", id.toString()));
    }

    /** A live item this admin manages, locked: the developer's own items are the developer's (403), a missing one 404. */
    private Item managedTx(Viewer v, UUID id) {
        Item it = Sql.on(db, "SELECT " + ITEM_COLS + " FROM vault_items i WHERE i.id = $1 AND i.deleted_at IS NULL FOR UPDATE", id)
                .query((rs, n) -> item(rs)).optional().orElseThrow(ApiError::notFound);
        if (it.devItem() && v.rank() != Rank.DEVELOPER) throw ApiError.forbidden();
        return it;
    }

    @PutMapping("/v1/admin/vault/items/{id}")
    public ResponseEntity<byte[]> update(HttpServletRequest req, @PathVariable("id") String idText) {
        Viewer v = admin(req);
        UUID id = AuthRoutes.pathUuid(idText);
        ItemInput in = body(req);
        String title = Optional.ofNullable(text(in.title(), MAX_TITLE, "title_too_long")).orElseThrow(() -> ApiError.badRequest("title_required"));
        String[] files = new String[2]; // [0] written by this edit, [1] the one it replaced
        String kind;
        try {
            kind = tx.execute(s -> updateTx(v, id, in, title, files));
        } catch (RuntimeException e) {
            dropDoc(files[0]);
            throw e;
        }
        dropDoc(files[1]);
        Ops.audit(db, "staff", v.a().id(), "vault.updated", id.toString(), Json.obj("kind", kind, "secret_changed", in.secret() != null || in.fileB64() != null));
        return Http.json(200, Json.obj("ok", true));
    }

    /** The edit under the row lock: the kind stays, an empty secret or file keeps the stored one. Returns the kind. */
    private String updateTx(Viewer v, UUID id, ItemInput in, String title, String[] files) {
        Item it = managedTx(v, id);
        if (in.kind() != null && !in.kind().equals(it.kind())) throw ApiError.badRequest("kind_fixed");
        String secret = checkedSecret(it.kind(), in.secret(), false);
        byte[] file = checkedFile(it.kind(), in, false);
        byte[] dek = Vault.dek(cfg.dataKey(), id, it.wrapped(), it.version());
        if (file != null) {
            files[0] = writeDoc(dek, id, file);
            files[1] = it.upload();
        }
        Sql.on(db, """
                UPDATE vault_items SET title = $2, url = $3, username = $4, secret_ct = COALESCE($5, secret_ct), upload_id = COALESCE($6, upload_id),
                                       file_name = COALESCE($7, file_name), updated_at = now()
                 WHERE id = $1""", id, title, text(in.url(), MAX_TEXT, "url_too_long"), text(in.username(), MAX_TEXT, "username_too_long"),
                secret == null ? null : Vault.sealField(dek, id, "secret", secret), files[0], file == null ? null : in.fileName().strip()).update();
        return it.kind();
    }

    /** The ciphertext and the wrapped key go with the item (crypto-shredded); the row stays for the audit trail. */
    @DeleteMapping("/v1/admin/vault/items/{id}")
    public ResponseEntity<byte[]> delete(HttpServletRequest req, @PathVariable("id") String idText) {
        Viewer v = admin(req);
        UUID id = AuthRoutes.pathUuid(idText);
        Item it = tx.execute(s -> {
            Item found = managedTx(v, id);
            Sql.on(db, "UPDATE vault_items SET deleted_at = now(), secret_ct = NULL, dek_wrapped = NULL, upload_id = NULL WHERE id = $1", id).update();
            Sql.on(db, "DELETE FROM vault_shares WHERE item_id = $1", id).update();
            return found;
        });
        dropDoc(it.upload());
        Ops.audit(db, "staff", v.a().id(), "vault.deleted", id.toString(), Json.obj("kind", it.kind()));
        return Http.json(200, Json.obj("ok", true));
    }

    /** The rank a share reaches; 400 for a scope or ref that names nothing live. */
    private Rank shareRank(ShareInput sh) {
        return switch (sh.scope()) {
            case "role" -> switch (sh.ref()) {
                case "admin" -> Rank.ADMIN;
                case "staff" -> Rank.STAFF;
                case "team" -> Rank.TEAM;
                default -> throw ApiError.badRequest("invalid_share");
            };
            case "crew" -> {
                UUID pro = Auth.parseUuid(sh.ref()).orElseThrow(() -> ApiError.badRequest("invalid_share"));
                if (!Guard.isTeamLeader(db, pro)) throw ApiError.badRequest("invalid_share");
                yield Rank.TEAM;
            }
            case "staff" -> {
                UUID staff = Auth.parseUuid(sh.ref()).orElseThrow(() -> ApiError.badRequest("invalid_share"));
                if (!Sql.on(db, "SELECT EXISTS (SELECT 1 FROM staff WHERE id = $1 AND active)", staff).query(Boolean.class).single())
                    throw ApiError.badRequest("invalid_share");
                yield Rank.ofStaff(db, staff).orElseThrow(() -> ApiError.badRequest("invalid_share"));
            }
            default -> throw ApiError.badRequest("invalid_share");
        };
    }

    /** Replaces the item's shares. Each one reaches only ranks strictly below the sharer: an admin never shares to admins. */
    @PutMapping("/v1/admin/vault/items/{id}/shares")
    public ResponseEntity<byte[]> shares(HttpServletRequest req, @PathVariable("id") String idText) {
        Viewer v = admin(req);
        UUID id = AuthRoutes.pathUuid(idText);
        SharesInput in = StaffRoutes.strict(req, SharesInput.class);
        if (in.shares().size() > MAX_SHARES) throw ApiError.badRequest("too_many_shares");
        List<ShareInput> clean = new ArrayList<>();
        for (ShareInput sh : in.shares()) {
            Rank.requireOutranks(v.rank(), shareRank(sh));
            // Ids are stored in their canonical form: the visibility check compares them as text.
            ShareInput c = new ShareInput(sh.scope(), sh.scope().equals("role") ? sh.ref() : Auth.parseUuid(sh.ref()).orElseThrow().toString());
            if (!clean.contains(c)) clean.add(c);
        }
        tx.executeWithoutResult(s -> {
            managedTx(v, id);
            Sql.on(db, "DELETE FROM vault_shares WHERE item_id = $1", id).update();
            for (ShareInput c : clean) Sql.on(db, "INSERT INTO vault_shares (item_id, scope, ref) VALUES ($1, $2, $3)", id, c.scope(), c.ref()).update();
            Sql.on(db, "UPDATE vault_items SET updated_at = now() WHERE id = $1", id).update();
        });
        Ops.audit(db, "staff", v.a().id(), "vault.shared", id.toString(),
                Json.obj("shares", clean.stream().map(c -> Json.obj("scope", c.scope(), "ref", c.ref())).toList()));
        return Http.json(200, Json.obj("ok", true, "shares", clean.size()));
    }

    /** Developer only (single-use step-up): every item key moves to a new vault key version. */
    @PostMapping("/v1/admin/vault/rotate")
    public ResponseEntity<byte[]> rotate(HttpServletRequest req) {
        Auth.Caller a = guard.developerRank(req);
        guard.developer(req, a);
        Vault.Rotated r = tx.execute(s -> Vault.rotateTx(db, cfg.dataKey()));
        Ops.audit(db, "staff", a.id(), "vault.rotated", "vault", Json.obj("version", r.version(), "items", r.items()));
        return Http.json(200, Json.obj("version", r.version(), "items", r.items()));
    }

    /** The switch's self-test: the developer created an item, revealed one and rotated the keys (three audit rows). */
    static boolean selfTested(JdbcClient db, UUID developer) {
        return Sql.on(db, "SELECT count(DISTINCT action) = 3 FROM audit_log WHERE actor_id = $1 AND action IN ($2, $3, $4)",
                developer, SELF_TEST.get(0), SELF_TEST.get(1), SELF_TEST.get(2)).query(Boolean.class).single();
    }
}
