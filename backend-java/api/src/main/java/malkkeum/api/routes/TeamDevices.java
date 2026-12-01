package malkkeum.api.routes;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Codec;
import malkkeum.api.security.Features;
import malkkeum.api.security.Guard;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Device bindings of team leaders and pool workers (M3.1, migration 9200): one active device per person; another
 * device waits until the office or the bound device approves it, which revokes the old one and its refresh tokens.
 */
final class TeamDevices {
    /** A pending request older than a day is dead: the waiting phone signs in again. */
    static final String PENDING_FRESH = "created_at > now() - interval '24 hours'";
    /** Payout-account changes wait this long after a new device was approved (plan §7.5). */
    static final String HOLD_WINDOW = "interval '72 hours'";
    static final int DEVICE_MIN = 16;
    static final int DEVICE_MAX = 64;
    static final int LABEL_MAX = 80;
    /** The bound phone's proof for approving another phone: the device key it was given when it bound. */
    static final String KEY_HEADER = "x-team-device-key";

    private TeamDevices() {}

    /** A team leader ({@code pro}, a crew row) or a worker ({@code member} of the pool row). */
    record Actor(String kind, UUID id, boolean demo) {
        Auth.Role role() { return "pro".equals(kind) ? Auth.Role.PRO : Auth.Role.MEMBER; }

        String auditRole() { return role().asStr(); }
    }

    /** The live team leader or worker a verified phone belongs to; a leader wins when a phone is both. */
    static Optional<Actor> actorForPhone(JdbcClient db, String phone) {
        Optional<Actor> leader = Sql.on(db, "SELECT id, demo FROM pros WHERE phone = $1 AND kind = 'crew' AND status = 'verified' AND deleted_at IS NULL", phone)
                .query((rs, n) -> new Actor("pro", rs.getObject(1, UUID.class), rs.getBoolean(2))).optional();
        if (leader.isPresent()) return leader;
        return Sql.on(db, """
                SELECT m.id FROM team_members m JOIN pros p ON p.id = m.pro_id
                 WHERE m.phone = $1 AND p.kind = 'pool' AND m.role = 'member' AND m.invite_status <> 'removed'
                 ORDER BY m.created_at DESC LIMIT 1""", phone).query((rs, n) -> new Actor("member", rs.getObject(1, UUID.class), false)).optional();
    }

    /** The caller as a team actor, or 403 when it is not a live team leader or worker. */
    static Actor caller(JdbcClient db, Auth.Caller a) {
        Actor x = new Actor(a.role() == Auth.Role.PRO ? "pro" : "member", a.id(), false);
        boolean ok = switch (a.role()) {
            case PRO -> Guard.isTeamLeader(db, a.id());
            case MEMBER -> Guard.isWorker(db, a.id());
            default -> false;
        };
        if (!ok) throw ApiError.forbidden();
        return x;
    }

    static boolean live(JdbcClient db, Actor a) { return a.role() == Auth.Role.PRO ? Guard.isTeamLeader(db, a.id()) : Guard.isWorker(db, a.id()); }

    /**
     * Whether a refresh may continue: a family bound to a device only while that binding is active; with the team app on,
     * an unbound family of a team leader or worker (a partner-app sign-in from before) ends, so the binding cannot be skipped.
     */
    static boolean refreshAllowed(JdbcClient db, UUID subject, Auth.Role role, String device) {
        if (device != null) {
            return Sql.on(db, "SELECT EXISTS (SELECT 1 FROM device_bindings WHERE actor_kind = $1 AND actor_id = $2 AND device_id = $3 AND status = 'active')",
                    role == Auth.Role.PRO ? "pro" : "member", subject, device).query(Boolean.class).single();
        }
        if (role != Auth.Role.PRO && role != Auth.Role.MEMBER) return true;
        // The demo crew's sessions last only while the team review login is on, whatever the switch.
        if (role == Auth.Role.PRO && Sql.on(db, "SELECT demo FROM pros WHERE id = $1", subject).query(Boolean.class).optional().orElse(false))
            return Review.active(db, Review.TEAM_KEY) != null;
        if (!Features.on(db, Features.TEAM_APP)) return true;
        if (role == Auth.Role.MEMBER) {
            String kind = Guard.memberTeamKind(db, subject);
            return kind == null || Guard.PARTNER.equals(kind);
        }
        return Sql.on(db, "SELECT kind = 'partner' FROM pros WHERE id = $1", subject).query(Boolean.class).optional().orElse(true);
    }

    /** The app's install id: 16 to 64 letters, digits, '-' or '_'; anything else is 400 invalid_device. */
    static String deviceId(String raw) {
        String d = raw == null ? "" : raw.trim();
        if (d.length() < DEVICE_MIN || d.length() > DEVICE_MAX || !d.chars().allMatch(c -> Character.isLetterOrDigit(c) && c < 128 || c == '-' || c == '_'))
            throw ApiError.badRequest("invalid_device");
        return d;
    }

    /** The phone's model name for the approval list: control characters dropped, at most 80 characters. */
    static String label(String raw) {
        if (raw == null) return "";
        String clean = raw.codePoints().filter(c -> !Character.isISOControl(c)).collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append)
                .toString().trim();
        return clean.codePointCount(0, clean.length()) <= LABEL_MAX ? clean : clean.substring(0, clean.offsetByCodePoints(0, LABEL_MAX));
    }

    /** The device bound now, or null. */
    static String activeDevice(JdbcClient db, Actor a) {
        return Sql.on(db, "SELECT device_id FROM device_bindings WHERE actor_kind = $1 AND actor_id = $2 AND status = 'active'", a.kind(), a.id())
                .query(String.class).optional().orElse(null);
    }

    /** Whether the person ever had a bound device (revoked counts): only a person who never had one binds without approval. */
    static boolean everBound(JdbcClient db, Actor a) {
        return Sql.on(db, "SELECT EXISTS (SELECT 1 FROM device_bindings WHERE actor_kind = $1 AND actor_id = $2 AND status <> 'pending')", a.kind(), a.id())
                .query(Boolean.class).single();
    }

    /** The active device whose key is {@code key}, or null (no key, a wrong key, or no active binding). */
    static String boundDevice(JdbcClient db, Actor a, String key) {
        if (key == null || key.isBlank()) return null;
        return Sql.on(db, "SELECT device_id FROM device_bindings WHERE actor_kind = $1 AND actor_id = $2 AND status = 'active' AND key_hash = $3",
                a.kind(), a.id(), Auth.sha256Hex(Codec.utf8(key))).query(String.class).optional().orElse(null);
    }

    /** Binds the first device with its key's hash; false when another sign-in bound one first. */
    static boolean bindFirst(JdbcClient db, Actor a, String device, String label, String keyHash) {
        return Sql.on(db, """
                INSERT INTO device_bindings (actor_kind, actor_id, device_id, label, status, approved_via, approved_at, key_hash)
                VALUES ($1, $2, $3, $4, 'active', 'first', now(), $5)
                ON CONFLICT (actor_kind, actor_id) WHERE status = 'active' DO NOTHING""", a.kind(), a.id(), device, label, keyHash).update() == 1;
    }

    /** A waiting request for {@code device} (a repeat replaces the earlier one); returns its id. */
    static UUID requestPending(JdbcClient db, Actor a, String device, String label, String claimHash) {
        Sql.on(db, "DELETE FROM device_bindings WHERE actor_kind = $1 AND actor_id = $2 AND device_id = $3 AND status = 'pending'", a.kind(), a.id(), device).update();
        return Sql.on(db, "INSERT INTO device_bindings (actor_kind, actor_id, device_id, label, status, claim_hash) VALUES ($1, $2, $3, $4, 'pending', $5) RETURNING id",
                a.kind(), a.id(), device, label, claimHash).query(UUID.class).single();
    }

    /**
     * Approves a fresh pending request (run inside a transaction): the old device's binding and refresh tokens end, the new
     * one becomes active. {@code owner}: the person the request must belong to (the bound device approving), or null for
     * the office. 404 when there is no such fresh request.
     */
    static Actor approve(JdbcClient db, UUID binding, Actor owner, String via, UUID by) {
        Actor who = Sql.on(db, "SELECT actor_kind, actor_id FROM device_bindings WHERE id = $1", binding)
                .query((rs, n) -> new Actor(rs.getString(1), rs.getObject(2, UUID.class), false)).optional().orElseThrow(ApiError::notFound);
        if (owner != null && !(owner.kind().equals(who.kind()) && owner.id().equals(who.id()))) throw ApiError.notFound();
        // One approval per person at a time: a second one waits here, then finds its request still pending or 404s,
        // instead of both making a row active (the one-active index would answer 500).
        Sql.on(db, "SELECT 1 FROM " + ("pro".equals(who.kind()) ? "pros" : "team_members") + " WHERE id = $1 FOR UPDATE", who.id()).query(Integer.class).optional();
        Actor a = Sql.on(db, "SELECT actor_kind, actor_id FROM device_bindings WHERE id = $1 AND status = 'pending' AND " + PENDING_FRESH + " FOR UPDATE", binding)
                .query((rs, n) -> new Actor(rs.getString(1), rs.getObject(2, UUID.class), false)).optional().orElseThrow(ApiError::notFound);
        Sql.on(db, "UPDATE device_bindings SET status = 'revoked', revoked_at = now() WHERE actor_kind = $1 AND actor_id = $2 AND status = 'active' RETURNING device_id",
                a.kind(), a.id()).query(String.class).list().forEach(old -> endSessions(db, a.id(), old));
        Sql.on(db, "UPDATE device_bindings SET status = 'active', approved_via = $2, approved_by = $3, approved_at = now() WHERE id = $1", binding, via, by).update();
        return a;
    }

    /** Ends a binding (active or pending) and that device's sessions; 404 when it is already gone. */
    static Actor revoke(JdbcClient db, UUID binding) {
        Object[] row = Sql.on(db, """
                UPDATE device_bindings SET status = 'revoked', revoked_at = now(), claim_hash = NULL
                 WHERE id = $1 AND status <> 'revoked' RETURNING actor_kind, actor_id, device_id""", binding)
                .query((rs, n) -> new Object[] {rs.getString(1), rs.getObject(2, UUID.class), rs.getString(3)}).optional().orElseThrow(ApiError::notFound);
        endSessions(db, (UUID) row[1], (String) row[2]);
        return new Actor((String) row[0], (UUID) row[1], false);
    }

    /** Revokes every live refresh token of one person's device. */
    static void endSessions(JdbcClient db, UUID subject, String device) {
        Sql.on(db, "UPDATE refresh_tokens SET revoked_at = now() WHERE subject = $1 AND device_id = $2 AND revoked_at IS NULL", subject, device).update();
    }

    /** Whether a payee's newest device was approved (not first bound) inside the hold window. */
    static boolean newDeviceHold(JdbcClient db, UUID pro) {
        return Sql.on(db, "SELECT EXISTS (SELECT 1 FROM device_bindings WHERE actor_kind = 'pro' AND actor_id = $1 AND status = 'active'"
                + " AND approved_via IN ('office', 'device') AND approved_at > now() - " + HOLD_WINDOW + ")", pro).query(Boolean.class).single();
    }

    static void audit(JdbcClient db, String role, UUID by, String action, UUID binding, Map<String, Object> data) {
        Ops.audit(db, role, by, action, binding.toString(), data == null ? Json.obj() : data);
    }
}
