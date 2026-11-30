package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Crypto;
import malkkeum.api.security.Guard;
import malkkeum.api.security.StepUp;
import malkkeum.api.uploads.Uploads;
import malkkeum.domain.DomainError;
import malkkeum.domain.payeeidentifier.PayeeIdentifier;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Partner verification in the console: the checklist, the profile (photo, bio, employment, emergency contact, payee
 * identifier sealed at rest) and the owner-only payee identifier reveal. rust: routes/pro_verification.rs.
 */
@RestController
public class ProVerificationRoutes {
    static final List<String> CHECKLIST_ITEMS = List.of("identity", "tax_type", "experience", "emergency_contact");
    static final int BIO_MAX_CHARS = 500;
    static final int EMERGENCY_CONTACT_MAX_CHARS = 30;
    static final List<String> EMPLOYMENT_TYPES = List.of("freelance", "employee", "contract");

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Config cfg;
    private final Guard guard;

    public ProVerificationRoutes(JdbcClient db, TransactionTemplate tx, Config cfg, Guard guard) {
        this.db = db;
        this.tx = tx;
        this.cfg = cfg;
        this.guard = guard;
    }

    /** Rejects items the checklist does not know. A checklist may be partial while the owner works on it. */
    static void validateChecklist(Map<String, Boolean> list) {
        if (!CHECKLIST_ITEMS.containsAll(list.keySet())) throw ApiError.badRequest("invalid_checklist");
    }

    /** True when every required item is ticked. A missing item counts as open. */
    static boolean checklistComplete(Map<String, Boolean> list) {
        return CHECKLIST_ITEMS.stream().allMatch(i -> Boolean.TRUE.equals(list.get(i)));
    }

    /** Stores the checklist as the pro's current verification record. Runs inside the status transaction. */
    static void recordChecklist(JdbcClient db, UUID pro, UUID staff, Map<String, Boolean> list) {
        Sql.on(db, """
                INSERT INTO pro_verifications (pro_id, checklist, decided_by, decided_at) VALUES ($1, $2, $3, now())
                 ON CONFLICT (pro_id) DO UPDATE SET checklist = EXCLUDED.checklist, decided_by = EXCLUDED.decided_by, decided_at = EXCLUDED.decided_at""",
                pro, Sql.jsonb(new java.util.TreeMap<>(list)), staff).update();
    }

    /** {@code #[serde(deny_unknown_fields)]}. */
    @JsonNaming(SnakeCaseStrategy.class)
    record ProfileBody(String photoUrl, String bio, String employmentType, String emergencyContact, LocalDate hiredOn, String payeeIdentifier) {}

    /** Profile fields after validation; the emergency contact and payee identifier are still plain here. */
    record Profile(String photoUrl, String bio, String employmentType, String emergencyContact, LocalDate hiredOn, PayeeIdentifier payee) {}

    static boolean validContact(String contact) {
        return contact.codePointCount(0, contact.length()) <= EMERGENCY_CONTACT_MAX_CHARS && contact.chars().anyMatch(c -> c >= '0' && c <= '9')
                && contact.chars().allMatch(c -> (c >= '0' && c <= '9') || c == '-' || c == '+' || c == ' ');
    }

    /** Checks each field at the trust boundary. Photos must be our own uploads, as for every other photo. */
    static Profile cleanProfile(ProfileBody b, String base) {
        String photo = null;
        if (b.photoUrl() != null) {
            photo = Util.ownUpload(base, Domains.formerBases, b.photoUrl());
            if (photo == null) throw ApiError.badRequest("invalid_photo");
        }
        String bio = RustStr.trim(b.bio() == null ? "" : b.bio());
        if (bio.codePointCount(0, bio.length()) > BIO_MAX_CHARS) throw ApiError.badRequest("invalid_bio");
        if (b.employmentType() != null && !EMPLOYMENT_TYPES.contains(b.employmentType())) throw ApiError.badRequest("invalid_employment_type");
        String contact = b.emergencyContact() == null ? null : RustStr.trim(b.emergencyContact());
        if (contact != null && contact.isEmpty()) contact = null;
        if (contact != null && !validContact(contact)) throw ApiError.badRequest("invalid_emergency_contact");
        PayeeIdentifier payee = null;
        if (b.payeeIdentifier() != null && !RustStr.trim(b.payeeIdentifier()).isEmpty()) {
            try {
                payee = PayeeIdentifier.normalize(b.payeeIdentifier());
            } catch (DomainError | malkkeum.domain.CodeError e) {
                throw ApiError.badRequest("invalid_payee_identifier");
            }
        }
        return new Profile(photo, bio, b.employmentType(), contact, b.hiredOn(), payee);
    }

    static String kindOf(PayeeIdentifier id) { return id.kind().name().toLowerCase(Locale.ROOT); }

    /** What the console may show of the payee identifier: its kind and masked form, never the digits. */
    static Object payeeView(String kind, String last4) {
        if (kind == null || last4 == null) return null;
        return PayeeIdentifier.masked(kind, last4).map(m -> (Object) Json.obj("kind", kind, "masked", m)).orElse(null);
    }

    @GetMapping("/v1/admin/pros/{id}/profile")
    public ResponseEntity<byte[]> getProfile(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.admin(req);
        UUID id = AuthRoutes.pathUuid(idText);
        String status = Sql.on(db, "SELECT status FROM pros WHERE id = $1", id).query(String.class).optional().orElseThrow(ApiError::notFound);
        Optional<Object[]> verification = Sql.on(db, "SELECT checklist::text, decided_at FROM pro_verifications WHERE pro_id = $1", id)
                .query((rs, n) -> new Object[] {SerdeJson.parse(rs.getString(1)), rs.getTimestamp(2).toInstant().toString()}).optional();
        Optional<Object[]> row = Sql.on(db, """
                SELECT photo_url, bio, employment_type, emergency_contact_enc, hired_on, payee_identifier_kind, payee_identifier_last4
                 FROM pro_profiles WHERE pro_id = $1""", id)
                .query((rs, n) -> new Object[] {rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                    rs.getObject(5, LocalDate.class), rs.getString(6), rs.getString(7)}).optional();
        Object profile = null;
        if (row.isPresent()) {
            Object[] r = row.get();
            String contact = null;
            if (r[3] != null) {
                contact = Crypto.decrypt(cfg.dataKey(), Crypto.Aad.PRO_EMERGENCY_CONTACT, (String) r[3])
                        .orElseThrow(() -> ApiError.internal("cannot decrypt emergency contact", null));
                Ops.audit(db, "staff", a.id(), "pro.profile.reveal", id.toString(), Map.of());
                Ops.piiReveal(db, "staff", a.id(), id.toString(), "emergency_contact", "profile_view");
            }
            profile = Json.obj("photo_url", r[0], "bio", r[1], "employment_type", r[2], "emergency_contact", contact,
                    "hired_on", r[4] == null ? null : r[4].toString(), "payee_identifier", payeeView((String) r[5], (String) r[6]));
        }
        return Http.json(200, Json.obj("status", status, "items", CHECKLIST_ITEMS, "checklist", verification.map(v -> v[0]).orElse(new java.util.TreeMap<>()),
                "decided_at", verification.map(v -> v[1]).orElse(null), "profile", profile));
    }

    @PutMapping("/v1/admin/pros/{id}/profile")
    public ResponseEntity<byte[]> putProfile(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.admin(req);
        UUID id = AuthRoutes.pathUuid(idText);
        Profile p = cleanProfile(StaffRoutes.strict(req, ProfileBody.class), cfg.publicBaseUrl());
        if (p.photoUrl() != null && !Uploads.owned(db, null, List.of(p.photoUrl()))) throw ApiError.badRequest("invalid_photo");
        // Writing a 주민등록번호 is owner-only, the same bar as revealing it.
        if (p.payee() != null) Auth.liveAdmin(db, a.id());
        String contactEnc = p.emergencyContact() == null ? null : Crypto.encrypt(cfg.dataKey(), Crypto.Aad.PRO_EMERGENCY_CONTACT, p.emergencyContact());
        String payeeEnc = p.payee() == null ? null : Crypto.encrypt(cfg.dataKey(), Crypto.Aad.PRO_PAYEE_IDENTIFIER, p.payee().digits());
        String payeeKind = p.payee() == null ? null : kindOf(p.payee());
        String payeeLast4 = p.payee() == null ? null : PayeeIdentifier.last4(p.payee());
        tx.executeWithoutResult(s -> {
            // An omitted payee identifier keeps the stored one (COALESCE): a bio edit must never erase it.
            int n = Sql.on(db, """
                    INSERT INTO pro_profiles (pro_id, photo_url, bio, employment_type, emergency_contact_enc, hired_on,
                       payee_identifier_enc, payee_identifier_kind, payee_identifier_last4, updated_at)
                     SELECT id, $2, $3, $4, $5, $6, $7, $8, $9, now() FROM pros WHERE id = $1
                     ON CONFLICT (pro_id) DO UPDATE SET photo_url = EXCLUDED.photo_url, bio = EXCLUDED.bio, employment_type = EXCLUDED.employment_type,
                       emergency_contact_enc = EXCLUDED.emergency_contact_enc, hired_on = EXCLUDED.hired_on,
                       payee_identifier_enc = COALESCE(EXCLUDED.payee_identifier_enc, pro_profiles.payee_identifier_enc),
                       payee_identifier_kind = COALESCE(EXCLUDED.payee_identifier_kind, pro_profiles.payee_identifier_kind),
                       payee_identifier_last4 = COALESCE(EXCLUDED.payee_identifier_last4, pro_profiles.payee_identifier_last4),
                       updated_at = now()""",
                    id, p.photoUrl(), p.bio(), p.employmentType(), contactEnc, p.hiredOn(), payeeEnc, payeeKind, payeeLast4).update();
            if (n == 0) throw ApiError.notFound();
            Ops.audit(db, "staff", a.id(), "pro.profile", id.toString(), Map.of());
            if (payeeKind != null) Ops.audit(db, "staff", a.id(), "pro.payee_identifier.set", id.toString(), Json.obj("kind", payeeKind));
        });
        return Http.json(200, Json.obj("ok", true));
    }

    /** The full payee identifier, for a manual 지급명세서 entry. Owner only, with a recent step-up; read and audit commit together. */
    @PostMapping("/v1/admin/pros/{id}/payee-identifier/reveal")
    public ResponseEntity<byte[]> revealPayeeIdentifier(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.admin(req);
        UUID id = AuthRoutes.pathUuid(idText);
        Auth.liveAdmin(db, a.id());
        StepUp.requireRecentStepup(db, cfg, a, req.getHeader(StepUp.STEP_UP_HEADER));
        String digits = tx.execute(s -> {
            // A deleted partner's number is kept for the tax record but no longer revealed.
            String enc = Sql.on(db, "SELECT f.payee_identifier_enc FROM pro_profiles f JOIN pros p ON p.id = f.pro_id WHERE f.pro_id = $1 AND p.deleted_at IS NULL", id)
                    .query((rs, n) -> Optional.ofNullable(rs.getString(1))).optional().flatMap(o -> o).orElseThrow(ApiError::notFound);
            String plain = Crypto.decrypt(cfg.dataKey(), Crypto.Aad.PRO_PAYEE_IDENTIFIER, enc).orElseThrow(() -> ApiError.internal("cannot decrypt payee identifier", null));
            Ops.audit(db, "staff", a.id(), "pro.payee_identifier.reveal", id.toString(), Map.of());
            Ops.piiReveal(db, "staff", a.id(), id.toString(), "payee_identifier", "tax_statement");
            return plain;
        });
        return ResponseEntity.ok().header("cache-control", "no-store").contentType(MediaType.APPLICATION_JSON).body(SerdeJson.bytes(Json.obj("identifier", digits)));
    }
}
