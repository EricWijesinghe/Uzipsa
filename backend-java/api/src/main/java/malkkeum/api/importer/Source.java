package malkkeum.api.importer;

import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The three old company systems and what the import takes from each dump. A mapped table lands in an existing Uzipsa
 * table now (only the listed columns are copied); a pending table needs a Phase 1-3 table, so it is staged (every
 * column but credentials) and reported as pending; any other source table is counted and reported as dropped.
 */
public enum Source {
    BRAIN("brain", "IB", List.of(
            Table.mapped("orders", "bookings", "id", "order_number", "name", "phone_number", "address", "clean_date", "clean_time",
                    "estimate_amount", "reservation_fee", "rest_fee", "additional_fee", "reservation_fee_paid", "rest_fee_paid",
                    "settlement", "settlement_status", "counselor_notes", "other_requirements", "customer_house_size",
                    "counselor_house_size", "assigned_team_leader_id", "created_at", "deleted_at"),
            Table.pending("users", "staff / pros(kind=crew) / team_members"),
            Table.pending("worker_daily_assignments", "crew_days"),
            Table.pending("order_worker", "crew_day_bookings"),
            Table.pending("after_service_orders", "cases(kind=complaint)"),
            Table.pending("additional_services", "services add-ons"),
            Table.pending("order_additional_services", "booking_addons"),
            Table.pending("settlement_requests", "closing statement (crew_days + audit)"),
            Table.pending("transaction_history", "closing statement (crew_days + audit)"),
            Table.pending("consultation_requests", "leads"),
            Table.pending("consultation_request_options", "leads.options"),
            Table.pending("call_consultations", "leads"),
            Table.pending("tags", "tags"),
            Table.pending("utm_sources", "inflow_sources"))),
    CLEANUS("cleanus", "IC", List.of(
            Table.mapped("orders", "bookings", "id", "uuid", "order_no", "owner_company_id", "executor_company_id", "status",
                    "customer_phone", "quote_amount", "deposit_amount", "extra_amount", "area_pyeong", "staff_note", "customer_name",
                    "road_address", "detail_address", "scheduled_date", "scheduled_time", "customer_request", "canceled_at",
                    "settled_at", "deleted_at", "created_at"),
            Table.mapped("order_message_logs", "message_archive", "id", "order_id", "kind", "rendered_body", "created_at",
                    "bank_code", "account_number", "holder_name"),
            Table.pending("company_members", "staff"),
            Table.pending("order_leader_assignments", "bookings.pro_id (crew pros)"),
            Table.pending("user_bank_accounts", "payout_accounts"),
            Table.pending("order_status_histories", "booking_events"),
            Table.pending("settle_expenses", "settlements.expense_*"),
            Table.pending("order_inspection_signs", "completion_reports"),
            Table.pending("files", "uploads"),
            Table.pending("message_templates", "notify_templates"),
            Table.pending("company_tags", "tags / brands"))),
    COUNSELOR("counselor", "IN", List.of(
            Table.pending("calls", "calls"),
            Table.pending("call_rings", "call_rings"),
            Table.pending("call_memos", "call_memo_revisions"),
            Table.pending("call_events", "call_events"),
            Table.pending("recordings", "recordings (names only)"),
            Table.pending("cleanus_orders", "cleanus_order_links"),
            Table.pending("caller_keys", "inquiries.customer_key"),
            Table.pending("inquiries", "inquiries"),
            Table.pending("users", "staff"),
            Table.pending("brands", "brands"),
            Table.pending("regions", "regions"),
            Table.pending("inflow_sources", "inflow_sources"),
            Table.pending("virtual_numbers", "virtual_numbers"),
            Table.pending("phones", "desk_phones"),
            Table.pending("price_policies", "price_matrix"),
            Table.pending("price_tiers", "price_tiers"),
            Table.pending("price_adjustments", "price_adjustments"),
            Table.pending("quick_tags", "tags")));

    /** Credential columns are never staged, whatever the table. */
    static final Pattern DENIED_COLUMN = Pattern.compile("(?i).*(password|secret|token|ci_hash|_enc|pass_hash).*");

    /** One source table: mapped (target exists now, listed columns) or pending (target comes in Phase 1-3). */
    public record Table(String name, String target, boolean mapped, List<String> columns) {
        static Table mapped(String name, String target, String... columns) { return new Table(name, target, true, List.of(columns)); }

        static Table pending(String name, String target) { return new Table(name, target, false, List.of()); }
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
