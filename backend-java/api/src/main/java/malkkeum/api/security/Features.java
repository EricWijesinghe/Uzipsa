package malkkeum.api.security;

import java.util.List;
import java.util.Set;
import malkkeum.api.core.Sql;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Switches for the company-merge work, stored as {@code settings} rows {@code feature.<name>} holding a JSON boolean.
 * Every switch ships off; the developer turns it on from the console (FeatureRoutes). A missing row is off. The
 * developer lock is not a switch: developer settings are the developer's always ({@link Rank}, {@link Guard#developer}).
 */
public final class Features {
    /** M1.3: the team app reads (/v1/team/**) for DODA team leaders and workers; off, they answer 404. */
    public static final String TEAM_APP = "team_app";
    /**
     * M1.2: the developer and every admin need a second factor (authenticator app or passkey) to sign in; an admin
     * without one sets the authenticator up at the next sign-in. Consultants may add one but are never forced.
     */
    public static final String STAFF_MFA = "staff_mfa";
    /** M2.1: staff book a phone call (guest customer by phone), office notes, tags, brand and source; off, those routes answer 404. */
    public static final String PHONE_ORDERS = "phone_orders";
    /**
     * M2.4: office money for phone orders: the 예약금 Toss payment link texted to the customer, the admin's manual
     * deposit confirm and the two-person manual refund to a typed bank account. Off, those routes answer 404.
     */
    public static final String OFFICE_MONEY = "office_money";
    /** M2.2: staff may send a customer the 기재사항 link (website/intake.html); off, the link routes answer 404. */
    public static final String INTAKE_LINK = "intake_link";
    /** M2.3: the office sends template texts to a booking's customer through Solapi; off, the send answers 409. */
    public static final String SMS_CUSTOMER = "sms.customer";
    /** M2.6: public lead forms (POST /v1/leads), the console lead pool and the phone-quote price matrix; off, they answer 404. */
    public static final String LEADS = "leads";
    /**
     * M3.3: the 19:00 next-day reminder also goes to pool workers as an SMS (the push goes with feature.team_app alone).
     * A worker whose phone has no push token gets the SMS with this switch off too.
     */
    public static final String SMS_WORKER = "sms.worker";
    /**
     * M4.1: the call desk: Delphicom 050 CDRs, Centrex ring callbacks, the CLEANUS order bridge, keyphones, 050 mapping,
     * the call log and memos. Off, the webhooks and those routes answer 404 and nothing is stored.
     */
    public static final String CALL_DESK = "call_desk";
    /**
     * M5.1: the staff and admin console apps (kr.co.uzipsa.console, kr.co.uzipsa.admin) sign in with this host's passkeys:
     * the well-known files name them and Android app-signed assertions are accepted. Off, both files and passkeys stay web-only.
     */
    public static final String NATIVE_PASSKEYS = "native_passkeys";
    /**
     * M5.3: the former Flutter console (/admin-legacy/) closes on every host: Caddy asks /internal/legacy-admin before it
     * serves a file. The developer turns it on only through the developer host (FeatureRoutes), the self-test that the
     * developer console answers there; off again from any host.
     */
    public static final String LEGACY_ADMIN_OFF = "legacy_admin_off";
    /**
     * M10.1: admins manage the sign-in of accounts below them (temporary password, sign out everywhere, unlock, factor
     * reset of a consultant); the developer changes roles. Off, those routes answer 404 to all but the developer. Turned on
     * only after the developer's own cycle (StaffAccessRoutes.selfTested).
     */
    public static final String ACCOUNT_CONTROL = "account_control";
    /**
     * M10.2: the minimum sign-in factor per role (settings group {@code access}), own sign-in choices, and the PIN or
     * fingerprint unlock of the phone apps. Off, the minimums are "password" and the new routes answer 404 to all but the
     * developer. Turned on only after the developer enrolled an unlock on a phone (SignInPolicy.selfTested).
     */
    public static final String SIGN_IN_CHOICES = "sign_in_choices";
    /**
     * M10.5: the well-known files name the staff, admin and team apps for saved passwords and sign-in codes
     * (webcredentials, Android get_login_creds), as {@link #NATIVE_PASSKEYS} does for passkeys. Off, the files stay as before.
     */
    public static final String AUTOFILL_LINKS = "autofill_links";
    /**
     * M10.5: the access review (accounts below the caller, CSV with a recent step-up), the stale-accounts preview and the
     * daily stale-accounts job (setting stale_account_days). Off, those routes answer 404 to all but the developer and the
     * job does nothing. Turned on only after the developer viewed the preview within 24 h (AccessReviewRoutes.selfTested).
     */
    public static final String ACCESS_REVIEW = "access_review";
    /**
     * M10.3: new staff passwords are checked against the Pwned Passwords range API (only 5 hex characters of the SHA-1
     * leave) and the account's last five; a breached password found at sign-in is marked and must be changed. Turned on
     * only after the developer's breach self-test answered a hit (BreachCheckRoutes.selfTested).
     */
    public static final String BREACH_CHECK = "breach_check";
    /**
     * M10.4: the shared company vault (logins, authenticator codes, notes, documents), each item under its own key.
     * Off, the vault routes answer 404 to all but the developer. Turned on only after the developer's round trip
     * (VaultRoutes.selfTested: create, reveal, rotate).
     */
    public static final String COMPANY_VAULT = "company_vault";
    /**
     * M7.2: the counselor import may commit (stage and dry run work without it). Off by default; the developer turns it
     * on once the owner signed the counselor reconciliation report.
     */
    public static final String IMPORT_COUNSELOR = "import.counselor";
    /**
     * M7.4: the brain import may commit (stage and dry run work without it). Off by default; the developer turns it on once
     * the owner signed the brain reconciliation report and the office settled every worker wallet by hand.
     */
    public static final String IMPORT_BRAIN = "import.brain";
    /**
     * M7.3: the CLEANUS import may commit (stage and dry run work without it): bookings, crew pros for its team leaders,
     * contracts and the sign file index. Off by default; the developer turns it on once the owner signed the CLEANUS
     * reconciliation report.
     */
    public static final String IMPORT_CLEANUS = "import.cleanus";
    /**
     * M6.1: /app/ serves the Expo customer web build instead of the Flutter one: Caddy asks /internal/customer-web before
     * each file (FeatureRoutes). Turned on only after the developer's check of the Expo build inside the web server
     * passed (CustomerWebRoutes.selfTested); off again at once.
     */
    public static final String CUSTOMER_WEB_EXPO = "customer_web_expo";
    /**
     * M6.3: the phone app's pay-now step offers coupons and points, and a booking a coupon covers in full is booked
     * without a payment method (POST /bookings with expected_total 0). Off: the step pays the full price as before.
     */
    public static final String PAY_NOW_DISCOUNTS = "pay_now_discounts";
    /**
     * M7.5: the cutover tools for the old company systems: the owner's sign-off screen of each final import run, and the
     * old-domain 301s at the edge (CutoverRoutes, each only after its system's flip, for 12 months). Off, the sign-off
     * routes answer 404 to all but the developer and no old domain is redirected. The flip gate holds with it off too.
     */
    public static final String CUTOVER_TOOLS = "cutover_tools";
    /**
     * M6.2: a customer the office sent an intake link (needs intake_link too) fills in the same form and contract consent
     * inside the booking in the app, signed in. Off: only the link page works, as before.
     */
    public static final String APP_INTAKE = "app_intake";
    /** M6.2: the app's booking screen shows the team's progress (assigned, on the way, arrived, started, inspection, done) and the shared photos. */
    public static final String BOOKING_TIMELINE = "booking_timeline";
    /** M6.2: a signed-in customer finds an imported booking by its old CLEANUS or brain order number and their own phone. */
    public static final String ALIAS_LOOKUP = "alias_lookup";
    /**
     * k01a: a staff member who forgot the password asks for a 30-minute reset link by email address; with no mail sending
     * on the server, the link goes by SMS to the account's own phone (PasswordLinkRoutes). Off, those routes answer 404.
     */
    public static final String PASSWORD_LINK = "password_link";
    /**
     * k08d 정책대로 자동 환불: a customer's cancel in the app refunds by the cancel policy at once. Off, the booking is
     * cancelled and what is paid waits as one refund request for an admin (RefundRequestRoutes). The admin sets it on the
     * 취소 정책 tab (AdminContentRoutes) as well as the developer here.
     */
    public static final String AUTO_REFUND = "auto_refund";
    /**
     * m28: the customer app in liquid glass (m36: with the flowing glass tab bar). On from the start since m36, the
     * owner's call; off is design v1.9's flat look. The app reads it from GET /v1/features.
     */
    public static final String CUSTOMER_GLASS = "customer_glass";
    public static final List<String> NAMES = List.of(TEAM_APP, STAFF_MFA, PHONE_ORDERS, OFFICE_MONEY, INTAKE_LINK, SMS_CUSTOMER, LEADS, SMS_WORKER, CALL_DESK,
            NATIVE_PASSKEYS, LEGACY_ADMIN_OFF, ACCOUNT_CONTROL, SIGN_IN_CHOICES, AUTOFILL_LINKS, ACCESS_REVIEW, BREACH_CHECK, COMPANY_VAULT,
            IMPORT_COUNSELOR, IMPORT_BRAIN, IMPORT_CLEANUS, CUSTOMER_WEB_EXPO, PAY_NOW_DISCOUNTS, CUTOVER_TOOLS,
            APP_INTAKE, BOOKING_TIMELINE, ALIAS_LOOKUP, PASSWORD_LINK, AUTO_REFUND, CUSTOMER_GLASS);

    /** Switches that read on until someone sets them; every other switch starts off. */
    static final Set<String> DEFAULT_ON = Set.of(CUSTOMER_GLASS);

    private Features() {}

    static String key(String name) { return "feature." + name; }

    public static boolean on(JdbcClient db, String name) {
        return Sql.on(db, "SELECT value = 'true'::jsonb FROM settings WHERE key = $1", key(name)).query(Boolean.class).optional().orElse(DEFAULT_ON.contains(name));
    }

    public static void set(JdbcClient db, String name, boolean on) {
        Sql.on(db, "INSERT INTO settings (key, value) VALUES ($1, $2) ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value, updated_at = now()",
                key(name), Sql.jsonb(on)).update();
    }
}
