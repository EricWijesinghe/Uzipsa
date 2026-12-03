package malkkeum.api.importer;

import java.util.Map;
import java.util.TreeMap;

/**
 * The owner's open choices for the CLEANUS import (schema map M7.3, "Owner decisions") and, nested, the counselor import
 * (M7.2), each at its documented default.
 * Only the default is built; picking the other choice means changing this value and the code that reads it. The dry-run
 * report lists them, so the owner signs off on the choices together with the counts.
 */
final class Decisions {
    /** D1: soft-deleted orders are dropped ({@code deleted_in_source}), not imported as hidden cancelled bookings. */
    static final boolean IMPORT_SOFT_DELETED_ORDERS = false;
    /** D2: office collection accounts are not imported (Toss deposit link instead of bank transfer). */
    static final boolean IMPORT_OFFICE_ACCOUNTS = false;
    /** D2: leaders enter their payout account again in the app; no account number is staged. */
    static final boolean IMPORT_LEADER_ACCOUNTS = false;
    /** D3: account digits inside archived text messages are cut to their last 4 digits, not kept as sent. */
    static final boolean REDACT_ACCOUNT_DIGITS_IN_SMS = true;
    /** D4: closed CLEANUS orders write no settlements rows (CLEANUS never paid leaders). */
    static final boolean WRITE_SETTLEMENTS_FOR_CLOSED = false;
    /** D5: DODA's edited CLEANUS texts replace the seeded ones once their import is built (staged until then). */
    static final boolean REPLACE_SEEDED_SMS_TEXTS = true;
    /** D6: the canonical region list is CLEANUS's city/county table. */
    static final String CANONICAL_REGIONS = "cleanus";
    /**
     * D7: inspection sign and contract images stay on CLEANUS's R2 until DODA gives read access; the import writes an
     * import_files row with the object key now and the copy fills the file in then.
     */
    static final String SIGN_FILES = "index_now_copy_after_r2_access";
    /** D8: subcontracted orders still open at the freeze finish in CLEANUS and are not imported (done ones: Q3, dropped). */
    static final String SUBCONTRACT_IN_FLIGHT = "keep_in_cleanus_until_done";
    /**
     * D9: active LEADER members become crew pros (M1.3 roles; CLEANUS has no workers since its V9, and no marketplace
     * partners), signing in by phone code; office members are invited to the console by hand.
     */
    static final String LEADERS = "crew_pros_phone_sign_in";

    /** Counselor (M7.2, schema map counselor-schema-map.md "Decisions"), at the defaults the dry run reports. */
    static final class Counselor {
        /** D1: the Centrex web passwords are not imported; the admin enters each again (encrypted under our key). */
        static final boolean IMPORT_CENTREX_PASSWORDS = false;
        /** D2: recordings come as file names only; the audio stays on the seat PCs. */
        static final boolean RECORDING_FILES = false;
        /** D3: counselor accounts are not created; calls, rings, memos and phones link to the one active staff member of the same name. */
        static final String STAFF_LINK = "same_name";
        /** D4: raw vendor signals (call_events) are not imported: the calls hold their merged result. */
        static final boolean IMPORT_CALL_EVENTS = false;
        /** D5: the CLEANUS conversion tables are not imported; they are rebuilt from calls and the imported CLEANUS bookings. */
        static final boolean IMPORT_CONVERSION = false;
        /** D6: a counselor region joins the Uzipsa region of the same name, else it is added as counselor-<id>. */
        static final String REGIONS = "join_by_name";
        /** D7: a call Uzipsa already holds (same Delphicom id) keeps the Uzipsa copy. */
        static final String CALL_IN_BOTH = "keep_uzipsa";
        /** D8: answered-on-mobile (answered_via MOBILE) and staff mobile numbers are not kept; the report counts them. */
        static final boolean KEEP_MOBILE_ANSWERS = false;
        /** D9: sign-in sessions are not imported; staff sign in to Uzipsa. */
        static final boolean IMPORT_SESSIONS = false;
        /** D10: a memo over 2000 characters is cut on the call; its revision keeps the full text. */
        static final int MEMO_MAX = 2000;

        private Counselor() {}

        static Map<String, Object> json() {
            Map<String, Object> m = new TreeMap<>();
            m.put("d1_import_centrex_passwords", IMPORT_CENTREX_PASSWORDS);
            m.put("d2_recording_files", RECORDING_FILES);
            m.put("d3_staff_link", STAFF_LINK);
            m.put("d4_import_call_events", IMPORT_CALL_EVENTS);
            m.put("d5_import_conversion", IMPORT_CONVERSION);
            m.put("d6_regions", REGIONS);
            m.put("d7_call_in_both", CALL_IN_BOTH);
            m.put("d8_keep_mobile_answers", KEEP_MOBILE_ANSWERS);
            m.put("d9_import_sessions", IMPORT_SESSIONS);
            m.put("d10_memo_max", (long) MEMO_MAX);
            return m;
        }
    }

    private Decisions() {}

    static Map<String, Object> json() {
        Map<String, Object> m = new TreeMap<>();
        m.put("d1_import_soft_deleted_orders", IMPORT_SOFT_DELETED_ORDERS);
        m.put("d2_import_office_accounts", IMPORT_OFFICE_ACCOUNTS);
        m.put("d2_import_leader_accounts", IMPORT_LEADER_ACCOUNTS);
        m.put("d3_redact_account_digits_in_sms", REDACT_ACCOUNT_DIGITS_IN_SMS);
        m.put("d4_write_settlements_for_closed", WRITE_SETTLEMENTS_FOR_CLOSED);
        m.put("d5_replace_seeded_sms_texts", REPLACE_SEEDED_SMS_TEXTS);
        m.put("d6_canonical_regions", CANONICAL_REGIONS);
        m.put("d7_sign_files", SIGN_FILES);
        m.put("d8_subcontract_in_flight", SUBCONTRACT_IN_FLIGHT);
        m.put("d9_leaders", LEADERS);
        return m;
    }
}
