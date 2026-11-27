package malkkeum.api.realtime;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.security.Auth;

/**
 * Who a live event or notification is for. On the NOTIFY wire it is adjacently tagged, as serde writes it:
 * {@code {"kind":"user","id":"<uuid>"}}, {@code {"kind":"staff"}}. rust: realtime.rs::Recipient.
 */
public record Recipient(Kind kind, UUID id) {
    public enum Kind {
        USER("user"), PRO("pro"), MEMBER("member"), STAFF("staff");

        final String tag;

        Kind(String tag) { this.tag = tag; }
    }

    public static final Recipient STAFF = new Recipient(Kind.STAFF, null);

    public static Recipient user(UUID id) { return new Recipient(Kind.USER, id); }

    public static Recipient pro(UUID id) { return new Recipient(Kind.PRO, id); }

    public static Recipient member(UUID id) { return new Recipient(Kind.MEMBER, id); }

    /** Inbox owner as stored in `notifications` and `push_tokens`: [role, id]. Staff have no inbox: empty. */
    public Optional<String> ownerRole() {
        return switch (kind) {
            case USER -> Optional.of("customer");
            case PRO -> Optional.of("pro");
            case MEMBER -> Optional.of("member");
            case STAFF -> Optional.empty();
        };
    }

    /** Whether a socket of this id and role receives events sent to this recipient. rust: realtime.rs::matches. */
    public boolean matches(UUID socketId, Auth.Role role) {
        return switch (kind) {
            case USER -> role == Auth.Role.CUSTOMER && id.equals(socketId);
            case PRO -> role == Auth.Role.PRO && id.equals(socketId);
            case MEMBER -> role == Auth.Role.MEMBER && id.equals(socketId);
            case STAFF -> role.isStaff();
        };
    }

    /** serde's adjacently tagged form, `kind` before `id`. */
    String wire() {
        return kind == Kind.STAFF ? "{\"kind\":\"staff\"}" : "{\"kind\":\"" + kind.tag + "\",\"id\":" + SerdeJson.write(id.toString()) + "}";
    }

    /** Reads the wire form; empty when it is not a recipient serde would accept. */
    static Optional<Recipient> parse(Object v) {
        if (!(v instanceof Map<?, ?> m) || !(m.get("kind") instanceof String tag)) return Optional.empty();
        for (Kind k : Kind.values()) {
            if (!k.tag.equals(tag)) continue;
            if (k == Kind.STAFF) return m.get("id") == null ? Optional.of(STAFF) : Optional.empty();
            return m.get("id") instanceof String s ? RustTime.parseUuid(s).map(u -> new Recipient(k, u)) : Optional.empty();
        }
        return Optional.empty();
    }
}
