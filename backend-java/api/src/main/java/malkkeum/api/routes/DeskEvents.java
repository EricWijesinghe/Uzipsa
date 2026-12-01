package malkkeum.api.routes;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import malkkeum.api.realtime.Hub;
import malkkeum.api.realtime.Recipient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Live call messages for the counselor desk (M4.3) over the existing hub: one {@code desk.call} event kind to every
 * staff socket, carrying counselor's message ({type, server_time, payload}). A ring card goes to one desk: its event
 * names that staff member in {@code to_staff} and the desk drops cards meant for someone else (the hub has no per-staff
 * recipient, and every staff member may read every call anyway, plan §2.2). Sent after the signal's commit; a failure
 * here is logged and never fails the signal, which is already stored.
 */
@Component
public class DeskEvents {
    private static final Logger LOG = LoggerFactory.getLogger(DeskEvents.class);
    public static final String KIND = "desk.call";

    private final JdbcClient db;
    private final Hub hub;

    public DeskEvents(JdbcClient db, Hub hub) {
        this.db = db;
        this.hub = hub;
    }

    /** A Centrex ring on phone {@code phoneId}: a ring card to that desk, "passed on" to the desk it rang on before. */
    public void rang(long call, long phoneId) {
        safely(call, () -> {
            UUID now = staffOf(phoneId);
            if (now != null) {
                card(call, now, "CALL_RING");
                // The desk before this one in the hunt group (A busy -> B): its card shows the call moved on.
                UUID before = null;
                for (UUID s : DeskViews.ringStaff(db, call)) {
                    if (s.equals(now)) break;
                    before = s;
                }
                if (before != null) card(call, before, "CALL_PASSED");
            }
            live(call);
        });
    }

    /** The desk program answered: the answerer's card turns to talking, the other desks it rang on see who took it. */
    public void answered(long call, UUID answerer) {
        safely(call, () -> {
            if (answerer != null) card(call, answerer, "CALL_ANSWERED");
            for (UUID s : DeskViews.ringStaff(db, call)) if (!s.equals(answerer)) card(call, s, "CALL_UPDATED");
            live(call);
        });
    }

    /** Something on the call changed (a CDR, a brand, who answered): every card holder and the live row. */
    public void updated(long call) {
        safely(call, () -> {
            for (UUID s : DeskViews.cardStaff(db, call)) card(call, s, "CALL_UPDATED");
            live(call);
        });
    }

    /** The call ended (an end CDR or the desk's end signal): every card holder, and off the live list. */
    public void ended(long call) {
        safely(call, () -> {
            for (UUID s : DeskViews.cardStaff(db, call)) card(call, s, "CALL_ENDED");
            send(null, "LIVE_REMOVE", Map.of("call_id", call));
        });
    }

    /** After any vendor signal CallSignals merged: a ring rings, an end ends, anything else updates. */
    public void afterSignal(CallSignals.Source source, long call, Long phoneId) {
        switch (source) {
            case CENTREX_RING -> { if (phoneId != null) rang(call, phoneId); }
            case DELPHICOM_END -> ended(call);
            case DELPHICOM_START -> updated(call);
        }
    }

    private void card(long call, UUID staff, String type) {
        DeskViews.card(db, call, staff).ifPresent(card -> send(staff, type, card));
    }

    private void live(long call) {
        DeskViews.live(db, call).ifPresentOrElse(row -> send(null, "LIVE_UPSERT", row), () -> send(null, "LIVE_REMOVE", Map.of("call_id", call)));
    }

    private void send(UUID to, String type, Object payload) {
        Map<String, Object> data = new HashMap<>();
        data.put("type", type);
        data.put("server_time", OffsetDateTime.now(ZoneOffset.UTC).toString());
        data.put("payload", payload);
        if (to != null) data.put("to_staff", to.toString());
        hub.send(Recipient.STAFF, KIND, data);
    }

    private static void safely(long call, Runnable work) {
        try {
            work.run();
        } catch (RuntimeException e) {
            LOG.error("desk call message not sent call={}", call, e);
        }
    }

    private UUID staffOf(long phoneId) {
        List<UUID> s = malkkeum.api.core.Sql.on(db, "SELECT staff_id FROM desk_phones WHERE id = $1 AND staff_id IS NOT NULL", phoneId).query(UUID.class).list();
        return s.isEmpty() ? null : s.get(0);
    }
}
