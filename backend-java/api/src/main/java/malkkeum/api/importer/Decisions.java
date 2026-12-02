package malkkeum.api.importer;

import java.util.Map;
import java.util.TreeMap;

/**
 * The owner's open choices for the CLEANUS import (schema map M7.3, "Owner decisions"), each at its documented default.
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
        return m;
    }
}
