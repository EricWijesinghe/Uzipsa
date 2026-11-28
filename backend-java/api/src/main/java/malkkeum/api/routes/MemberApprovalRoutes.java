package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Guard;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Platform owner approval for team members: a new invite waits as pending_approval and the member sees no jobs until
 * approved. The team lead cannot approve. rust: routes/member_approval.rs.
 */
@RestController
public class MemberApprovalRoutes {
    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Guard guard;

    public MemberApprovalRoutes(JdbcClient db, TransactionTemplate tx, Guard guard) {
        this.db = db;
        this.tx = tx;
        this.guard = guard;
    }

    @GetMapping("/v1/admin/team-members/pending")
    public ResponseEntity<byte[]> listPending(HttpServletRequest req) {
        guard.admin(req);
        String v = Sql.on(db, """
                SELECT COALESCE(jsonb_agg(jsonb_build_object('id', m.id, 'pro_id', m.pro_id, 'team_name', p.team_name, 'name', m.name,
                           'phone', m.phone, 'created_at', m.created_at) ORDER BY m.created_at), '[]')
                         FROM team_members m JOIN pros p ON p.id = m.pro_id
                         WHERE m.role = 'member' AND m.invite_status = 'pending_approval'""").query(String.class).single();
        return Http.json(200, SerdeJson.parse(v));
    }

    @PostMapping("/v1/admin/team-members/{id}/approve")
    public ResponseEntity<byte[]> approve(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.admin(req);
        UUID id = AuthRoutes.pathUuid(idText);
        tx.executeWithoutResult(s -> {
            int n = Sql.on(db, "UPDATE team_members SET invite_status = 'active' WHERE id = $1 AND role = 'member' AND invite_status = 'pending_approval'", id)
                    .update();
            if (n == 0) throw ApiError.notFound();
            Ops.audit(db, "staff", a.id(), "team_member.approve", id.toString(), Json.obj());
        });
        return Http.json(200, Json.obj("ok", true));
    }
}
