package malkkeum.api.importer;

import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The three old company systems and what the import takes from each dump. A mapped table lands in an existing Uzipsa
 * table now; a pending table needs a Phase 1-3 table, so it is staged and reported as pending. Only the listed
 * columns are copied (never credentials, bank accounts or file contents); any other source table is only counted.
 */
public enum Source {
    // M7.4: orders onto bookings by the explicit flag table (Transform.BRAIN_FLAGS); pricing onto price_matrix, price_tiers
    // and price_addons, wallets onto the read-only closing statement and the Drive photo listing onto the photo index (BrainImport).
    // Every table of brain's ddl.sql is listed; Drive OAuth tokens and staff passwords are never staged.
    BRAIN("brain", "IB", List.of(
            Table.mapped("orders", "bookings", "id", "order_number", "name", "phone_number", "address", "clean_date", "clean_time",
                    "estimate_amount", "reservation_fee", "rest_fee", "additional_fee", "reservation_fee_paid", "rest_fee_paid",
                    "settlement", "settlement_status", "counselor_notes", "other_requirements", "customer_house_size",
                    "counselor_house_size", "assigned_team_leader_id", "is_completed", "created_at", "deleted_at"),
            Table.mapped("space_types", "price_matrix.service (names read)", "id", "name"),
            Table.mapped("cleaning_types", "price_matrix.service (names read)", "id", "name"),
            Table.mapped("regions", "regions", "id", "name"),
            Table.mapped("pricing_policies", "price_matrix + price_tiers", "id", "space_type_id", "cleaning_type_id", "region_id", "min_area",
                    "max_area", "price_per_area"),
            Table.mapped("additional_options", "price_addons", "id", "name", "price", "is_active"),
            // Read-only closing statement (9770): balances are reported for the office to settle by hand, never paid out.
            Table.mapped("wallets", "import_wallet_statements", "id", "user_id", "balance", "prev_balance"),
            Table.mapped("transaction_history", "import_wallet_statements (ledger total)", "id", "user_id", "change_amount", "balance_after",
                    "transaction_type", "created_at"),
            Table.mapped("settlement_requests", "import_wallet_statements (open and rejected requests)", "id", "user_id", "amount", "status",
                    "requested_at", "processed_at"),
            // Not a brain table: the read-only Drive listing loaded next to the dump, keyed by file_id (brain-schema-map.md, photos).
            // May be missing.
            Table.mapped("drive_files", "import_photo_index", "file_id", "folder_name", "sub_folder", "file_name", "mime_type", "created_time"),
            Table.pending("users", "staff / pros(kind=crew) / team_members", "id", "user_id", "role", "name", "business_name", "user_status",
                    "salary", "alias", "worker_display_order", "phone_number", "created_at", "deleted_at"),
            Table.pending("worker_daily_assignments", "crew_days", "id", "worker_id", "assignment_date", "work_date", "assignment_status",
                    "reason_for_reject", "daily_salary", "order_count", "is_settled", "settlement_date", "created_at", "deleted_at"),
            Table.pending("order_worker", "crew_day_bookings", "id", "order_id", "worker_id", "daily_assignment_id"),
            Table.pending("worker_holiday", "crew days off", "id", "worker_id", "day", "deleted_at"),
            Table.pending("after_service_orders", "cases(kind=complaint)", "id", "order_id", "assigned_team_leader", "after_service_reason",
                    "after_service_date", "clean_time", "completed", "created_at", "deleted_at"),
            Table.pending("additional_services", "services add-ons", "id", "service_name", "service_description"),
            Table.pending("order_additional_services", "booking_addons", "id", "order_id", "service_id"),
            Table.pending("consultation_requests", "leads", "id", "space_type_id", "cleaning_type_id", "region_id", "area_size",
                    "estimated_price", "customer_name", "customer_phone", "request_internet_package", "created_at"),
            Table.pending("consultation_request_options", "leads.options", "id", "consultation_request_id", "additional_option_id",
                    "estimated_price"),
            Table.pending("call_consultations", "leads", "id", "consultation_request_id", "preferred_date", "called", "called_at", "called_by",
                    "created_at"),
            Table.pending("message_consultations", "leads", "id", "consultation_request_id", "sent", "sent_at", "sent_by", "created_at"),
            Table.pending("commercial_clean_consultation", "leads(kind=commercial)", "id", "status", "handled_by", "clean_type", "customer_name",
                    "phone_number", "created_at", "deleted_at"),
            Table.pending("blind_consultation_request", "leads(kind=blind)", "id", "order_id", "customer_name", "phone_number", "address", "status",
                    "created_at"),
            Table.pending("notice_posts", "content_items(crew)", "id", "title", "content", "created_at", "deleted_at"),
            Table.pending("question_posts", "content_items(crew)", "id", "published", "author_id", "title", "content", "created_at", "deleted_at"),
            Table.pending("answer_posts", "content_items(crew)", "id", "question_id", "content", "created_at", "deleted_at"),
            Table.pending("faq_notices", "content_items(crew)", "id", "question_post_id", "title", "content", "created_at", "deleted_at"),
            Table.pending("faq_notice_answer", "content_items(crew)", "id", "faq_notice_id", "content", "created_at", "deleted_at"),
            Table.pending("tags", "tags", "id", "name", "deleted_at"),
            Table.pending("utm_sources", "inflow_sources", "id", "source", "deleted_at"),
            Table.dropped("user_google_drive_auth", "b1: Drive sign-in tokens of the old system, never copied; photos come by the listing"),
            Table.dropped("reservation_fee", "b2: history of the 예약금 setting; Uzipsa keeps its own deposit setting"),
            Table.dropped("notifications", "b3: in-app notices already shown to staff"),
            Table.dropped("ip_consultation_limits_weekly", "b4: spam limits keyed by visitor address"),
            Table.dropped("ad_visitor_log", "b4: ad click log with visitor addresses (plan Q4)"),
            Table.dropped("blog_ids", "b5: blog sync settings (plan Q4)"),
            Table.dropped("blog_posts", "b5: copies of the Naver blog posts (plan Q4)"),
            Table.dropped("youtube_videos", "b5: website video links (plan Q4)"),
            Table.dropped("questions", "b6: survey tree (plan Q4)"),
            Table.dropped("question_options", "b6: survey tree (plan Q4)"),
            Table.dropped("consultation_results", "b6: survey answers (plan Q4)"),
            Table.dropped("consultation_result_answers", "b6: survey answers (plan Q4)"))),
    // Every CLEANUS table is cut to DODA's company in the SELECT: no other company's row is ever staged.
    CLEANUS("cleanus", "IC", List.of(
            Table.mapped("orders", "bookings", "id", "uuid", "order_no", "owner_company_id", "executor_company_id", "status",
                    "customer_phone", "quote_amount", "deposit_amount", "extra_amount", "area_pyeong", "staff_note", "customer_name",
                    "road_address", "detail_address", "scheduled_date", "scheduled_time", "customer_request", "canceled_at",
                    "settled_at", "deleted_at", "created_at", "depositor_name", "legal_dong_code", "settle_kind", "contract_agreed_at",
                    "contract_agreed_title", "contract_id").where(Scope.ORDER),
            // Read onto the order's booking (intake and balance-request times); the request's account is never staged.
            Table.mapped("order_intakes", "bookings.intake_submitted_at", "id", "order_id", "submitted_at").where(Scope.ORDER_ROWS),
            Table.mapped("balance_requests", "bookings.balance_requested_at", "id", "order_id", "requested_at").where(Scope.ORDER_ROWS),
            // Two-level tags: a tag (group) holds values; each value becomes one tags row named within its group (9700).
            Table.mapped("company_tags", "tags.tag_group", "id", "uuid", "company_id", "name", "multi_select", "representative", "show_staff",
                    "show_manager", "show_branch_manager", "show_leader", "show_customer", "sort_order", "color", "deleted_at").where(Scope.COMPANY_ROWS),
            Table.mapped("company_tag_values", "tags", "id", "tag_id", "name", "sort_order", "deleted_at").where(Scope.TAG_VALUES),
            Table.mapped("order_tag_values", "booking_tags", "id", "order_id", "tag_value_id").where(Scope.ORDER_ROWS),
            Table.mapped("order_message_logs", "message_archive", "id", "order_id", "kind", "rendered_body", "created_at",
                    "bank_code", "account_number", "holder_name").where(Scope.ORDER_ROWS),
            // M7.3 people: active LEADER members become crew pros with their member uuid as alias (phone sign-in, no
            // password); office members are invited by hand. users is read for the name, phone (AES) and status only.
            Table.mapped("company_members", "pros(kind=crew) + pro_aliases", "id", "uuid", "company_id", "user_id", "status", "joined_at", "left_at")
                    .where(Scope.COMPANY_ROWS),
            Table.mapped("company_member_roles", "pros(kind=crew) (LEADER) / staff invite list", "id", "member_id", "role").where(Scope.MEMBER_ROLES),
            Table.mapped("users", "pros.name/phone/locale", "id", "uuid", "name", "phone", "preferred_language", "status", "deleted_at")
                    .where(Scope.MEMBER_USERS),
            Table.mapped("order_leader_assignments", "bookings.pro_id (crew pros)", "id", "order_id", "member_id", "created_at").where(Scope.ORDER_ROWS),
            Table.mapped("contracts", "contracts + bookings.contract_id", "id", "uuid", "company_id", "title", "file_id", "is_active").where(Scope.COMPANY_ROWS),
            // The sign and contract images stay on R2 until DODA gives read access (D7): indexed in import_files, copied then.
            Table.mapped("order_inspection_signs", "import_files (inspection_signs after the R2 copy)", "id", "uuid", "order_id", "captured_by", "file_id",
                    "notice", "signed_at").where(Scope.ORDER_ROWS),
            Table.mapped("files", "import_files (R2 key only, no file contents)", "id", "uuid", "storage_key", "content_type", "byte_size", "purpose",
                    "status", "deleted_at").where(Scope.FILES),
            // Account numbers and holders are not staged; Phase 3 asks for them again when payout accounts exist.
            Table.pending("user_bank_accounts", "payout_accounts", "id", "user_id", "bank_id", "is_active").where(Scope.MEMBER_ROWS),
            Table.pending("order_status_histories", "booking_events", "id", "order_id", "from_status", "to_status", "changed_by", "reason",
                    "created_at").where(Scope.ORDER_ROWS),
            Table.pending("settle_expenses", "settlements.expense_*", "id", "uuid", "company_id", "member_id", "settle_date", "amount",
                    "content", "recorded_at").where(Scope.COMPANY_ROWS),
            Table.pending("message_templates", "notify_templates", "id", "company_id", "kind", "body").where(Scope.COMPANY_ROWS))),
    // M7.2: mapped onto the call desk (9301, 9330) and price_matrix (9151) by Counselor; users are only read to link staff
    // by name (D3). The Centrex web password and the ring callback token are never listed, so never staged (D1).
    COUNSELOR("counselor", "IN", List.of(
            Table.mapped("users", "staff (linked by name, not created)", "id", "name"),
            Table.mapped("brands", "brands", "id", "name", "is_active"),
            Table.mapped("inflow_sources", "inflow_sources", "id", "name", "is_active"),
            Table.mapped("regions", "regions", "id", "name", "sort_order", "is_active"),
            Table.mapped("quick_tags", "call_quick_tags", "id", "name", "sort_order"),
            Table.mapped("price_adjustments", "price_adjustments", "id", "kind", "code", "multiplier"),
            Table.mapped("phones", "desk_phones", "id", "number_070", "exten", "label", "assigned_user_id", "is_active"),
            Table.mapped("virtual_numbers", "virtual_numbers", "id", "number", "brand_id", "region_id", "district", "inflow_source_id", "memo",
                    "is_active"),
            Table.mapped("price_policies", "price_matrix", "id", "brand_id", "region_id", "inflow_source_id", "price_per_pyeong"),
            Table.mapped("price_tiers", "price_tiers", "id", "price_policy_id", "max_pyeong", "multiplier", "sort_order"),
            Table.mapped("calls", "calls", "id", "caller_number", "virtual_number", "brand_id", "brand_name", "brand_source", "region_id",
                    "region_name", "district", "inflow_source_id", "inflow_source_name", "status", "started_at", "connected_at", "ended_at",
                    "in_duration_sec", "out_duration_sec", "closed_from", "end_cause", "answered_phone_id", "answered_by_user_id",
                    "answered_by_source", "answered_via", "program_answered_at", "picked_up", "last_signal_at", "delphicom_callid", "delphicom_seq",
                    "created_at"),
            Table.mapped("call_rings", "call_rings", "id", "call_id", "phone_id", "user_id", "rang_at"),
            Table.mapped("call_memos", "call_memos + call_memo_revisions", "call_id", "content", "updated_by", "updated_at"),
            Table.mapped("recordings", "call_recordings (file names only)", "id", "call_id", "phone_id", "file_name", "reported_at"),
            Table.dropped("refresh_tokens", "d9: sign-in sessions, staff sign in to Uzipsa"),
            Table.dropped("user_mobile_numbers", "d8: staff mobile numbers, not used by the Uzipsa desk"),
            Table.dropped("call_events", "d4: raw vendor signals (hold old callback tokens)"),
            Table.dropped("cleanus_orders", "d5: conversion data, rebuilt after the CLEANUS import"),
            Table.dropped("cleanus_order_events", "d5: conversion data, rebuilt after the CLEANUS import"),
            Table.dropped("cleanus_members", "d5: conversion data, rebuilt after the CLEANUS import"),
            Table.dropped("caller_keys", "d5: conversion data, rebuilt after the CLEANUS import"),
            Table.dropped("inquiries", "d5: conversion data, rebuilt after the CLEANUS import"),
            Table.dropped("conversion_state", "d5: conversion data, rebuilt after the CLEANUS import"),
            Table.dropped("flyway_schema_history", "schema history of the old system")));

    /**
     * CLEANUS row filters, each {@code ?} bound to DODA's company id. Fixed text, never built from input; plain SQL that
     * MySQL and PostgreSQL both read.
     */
    static final class Scope {
        private static final String ORDERS = "SELECT id FROM orders WHERE owner_company_id = ? OR executor_company_id = ?";
        static final String ORDER = "owner_company_id = ? OR executor_company_id = ?";
        static final String ORDER_ROWS = "order_id IN (" + ORDERS + ")";
        static final String COMPANY_ROWS = "company_id = ?";
        static final String MEMBER_ROWS = "user_id IN (SELECT user_id FROM company_members WHERE company_id = ?)";
        static final String TAG_VALUES = "tag_id IN (SELECT id FROM company_tags WHERE company_id = ?)";
        static final String MEMBER_ROLES = "member_id IN (SELECT id FROM company_members WHERE company_id = ?)";
        static final String MEMBER_USERS = "id IN (SELECT user_id FROM company_members WHERE company_id = ?)";
        static final String FILES = "id IN (SELECT file_id FROM order_inspection_signs WHERE " + ORDER_ROWS + ")"
                + " OR id IN (SELECT file_id FROM contracts WHERE company_id = ?)";

        private Scope() {}
    }

    /** Credential columns are never staged, whatever the table. */
    static final Pattern DENIED_COLUMN = Pattern.compile("(?i).*(password|secret|token|ci_hash|_enc|pass_hash).*");

    /**
     * One source table: mapped (target exists now), pending (target comes in Phase 1-3) or dropped with a reason. Only
     * the listed columns are staged; a mapped table must have all of them, a pending one stages those it has.
     * {@code where}: the rows to take.
     */
    public record Table(String name, String target, boolean mapped, List<String> columns, String where) {
        static Table mapped(String name, String target, String... columns) { return new Table(name, target, true, List.of(columns), null); }

        static Table pending(String name, String target, String... columns) { return new Table(name, target, false, List.of(columns), null); }

        /** Counted, never staged; {@code why} is the owner decision the report shows for it. */
        static Table dropped(String name, String why) { return new Table(name, why, false, List.of(), null); }

        boolean dropped() { return !mapped && columns.isEmpty(); }

        Table where(String filter) { return new Table(name, target, mapped, columns, filter); }
    }

    private final String wire;
    private final String numberPrefix;
    private final List<Table> tables;

    Source(String wire, String numberPrefix, List<Table> tables) {
        this.wire = wire;
        this.numberPrefix = numberPrefix;
        this.tables = tables;
    }

    public String wire() { return wire; }

    /** Booking number prefix for imported rows ({@code IB-<source id>}), apart from the app's {@code BK…} numbers. */
    String numberPrefix() { return numberPrefix; }

    public List<Table> tables() { return tables; }

    public Optional<Table> table(String name) { return tables.stream().filter(t -> t.name().equals(name)).findFirst(); }

    /** The staging table: a fixed name per source, never built from input. */
    String stageTable() { return "import_stage_" + wire + "_rows"; }

    public static Optional<Source> parse(String s) {
        for (Source x : values()) if (x.wire.equals(s)) return Optional.of(x);
        return Optional.empty();
    }
}
