package malkkeum.api.routes;

import java.util.List;
import java.util.Map;
import malkkeum.api.core.Json;
import malkkeum.api.core.RustStr;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Entry codes, case rules and emergency numbers. rust: safety.rs (take_entry, reveal_allowed, can_move, may_file, emergency_contacts) + ops_alerts.rs::business_phone. */
public final class Safety {
    private Safety() {}

    /** Removes "entry" from the notes and returns the trimmed code, or null when there is none (or it is blank). */
    public static String takeEntry(Map<String, Object> notes) {
        Object code = notes.remove("entry");
        if (!(code instanceof String s)) return null;
        String t = RustStr.trim(s);
        return t.isEmpty() ? null : t;
    }

    /** The code is revealed only on the visit day (KST), to the assigned partner or to staff. */
    public static boolean revealAllowed(java.time.LocalDate visit, java.time.LocalDate todayKst) { return visit.equals(todayKst); }

    /** Legal case moves: open -> investigating -> resolved | rejected; open may also be rejected directly. */
    public static boolean canMove(String from, String to) {
        return (from.equals("open") && (to.equals("investigating") || to.equals("rejected")))
                || (from.equals("investigating") && (to.equals("resolved") || to.equals("rejected")));
    }

    /** Who may file which case kind. No-show is raised by the system or staff, never by a partner. */
    public static boolean mayFile(String reporter, String kind) {
        return switch (reporter) {
            case "customer" -> List.of("damage", "loss", "complaint", "no_show", "safety", "payment_dispute").contains(kind);
            case "partner" -> List.of("damage", "loss", "complaint", "safety").contains(kind);
            case "staff" -> true;
            default -> false;
        };
    }

    /** The shop's support phone (digits only), or null. rust: ops_alerts.rs::business_phone. */
    public static String businessPhone(JdbcClient db) {
        String p = Json.str(Json.setting(db, "business"), "support_phone");
        if (p == null) return null;
        String digits = p.chars().filter(c -> c >= '0' && c <= '9').collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString();
        return digits.isEmpty() ? null : digits;
    }

    public static List<Object> emergencyContacts(JdbcClient db) {
        return List.of(Json.obj("label", "police_fire_emergency", "number", "112"), Json.obj("label", "fire_rescue", "number", "119"),
                Json.obj("label", "shop", "number", businessPhone(db)));
    }
}
