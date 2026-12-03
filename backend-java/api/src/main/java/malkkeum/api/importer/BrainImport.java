package malkkeum.api.importer;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import malkkeum.api.importer.CounselorImport.Ref;
import malkkeum.api.importer.CounselorImport.Row;
import malkkeum.api.importer.CounselorImport.Target;
import malkkeum.api.importer.Planner.Cur;
import malkkeum.api.importer.Planner.Staged;
import malkkeum.api.security.Codec;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * M7.4: what brain brings besides its orders, on the counselor import's entity engine (same re-diff, tombstones,
 * hold-backs and revert). Pricing: each region x service becomes one price_matrix row priced at its lowest size band,
 * every band a price_tiers row; estimate options become price_addons. Wallets become a read-only closing statement (never
 * paid out). The Drive listing becomes the photo index, linked to the imported bookings by brain's folder name.
 */
final class BrainImport {
    /** The grouped price entity: one source key per space type x cleaning type x region. */
    static final String PRICES = "price_matrix_rows";
    static final long MAX_ADDON_PRICE = 100_000_000;
    /** NUMERIC(9, 6) holds up to this. */
    private static final BigDecimal MAX_MULTIPLIER = new BigDecimal("999.999999");
    private static final int MULTIPLIER_SCALE = 6;
    /** brain's Drive folder names are cut to this many characters (GoogleDriveService.sanitizeFolderName). */
    static final int FOLDER_MAX = 50;
    private static final DateTimeFormatter FOLDER_DATE = DateTimeFormatter.ofPattern("yyyyMMdd");
    /** Name keywords to service codes, first hit wins (b-d3). A name with none is coded by its id. */
    static final List<String[]> CLEANING_CODES = List.of(new String[] {"입주", "move_in"}, new String[] {"이사", "move_out"},
            new String[] {"거주", "living"}, new String[] {"리모델링", "remodel"}, new String[] {"준공", "post_build"}, new String[] {"상가", "commercial"});
    /** Space keywords to the service suffix; an apartment is the base (no suffix). */
    static final List<String[]> SPACE_CODES = List.of(new String[] {"아파트", ""}, new String[] {"빌라", "villa"}, new String[] {"오피스텔", "officetel"},
            new String[] {"주택", "house"}, new String[] {"상가", "shop"}, new String[] {"사무실", "office"});

    private BrainImport() {}

    /** One brain pricing_policies row: sizes from {@code min} up to but not including {@code max}, {@code price} won per pyeong. */
    record Band(long min, long max, long price) {}

    /** A price row's base price and bands as (max_pyeong, multiplier), or why the bands cannot be imported. */
    record Tiers(long perPyeong, List<Object[]> tiers, String fail) {
        static Tiers failed(String why) { return new Tiers(0, null, why); }
    }

    /**
     * brain's bands of one region x service as Uzipsa price tiers. The row price is the lowest band's; each band's
     * multiplier is band price / row price at 6 decimals and must give back the band price to the won. brain's upper
     * bound is exclusive and ours inclusive, so max_pyeong = max_area - 1; the top band is open (b-d4). Bands must meet
     * end to start: a gap or an overlap fails.
     */
    static Tiers tiers(List<Band> bands) {
        if (bands.isEmpty()) return Tiers.failed("price_bands_empty");
        List<Band> sorted = new ArrayList<>(bands);
        sorted.sort(Comparator.comparingLong(Band::min).thenComparingLong(Band::max));
        long per = sorted.get(0).price();
        if (per <= 0 || per > CounselorImport.MAX_PRICE) return Tiers.failed("price_band_invalid");
        List<Object[]> out = new ArrayList<>();
        for (int i = 0; i < sorted.size(); i++) {
            Band b = sorted.get(i);
            if (b.price() <= 0 || b.price() > CounselorImport.MAX_PRICE || b.min() < 0 || b.min() >= b.max()) return Tiers.failed("price_band_invalid");
            if (i > 0 && b.min() > sorted.get(i - 1).max()) return Tiers.failed("price_bands_gap");
            if (i > 0 && b.min() < sorted.get(i - 1).max()) return Tiers.failed("price_bands_overlap");
            BigDecimal mult = BigDecimal.valueOf(b.price()).divide(BigDecimal.valueOf(per), MULTIPLIER_SCALE, RoundingMode.HALF_UP);
            if (mult.signum() <= 0 || mult.compareTo(MAX_MULTIPLIER) > 0) return Tiers.failed("price_band_invalid");
            if (BigDecimal.valueOf(per).multiply(mult).setScale(0, RoundingMode.HALF_UP).longValueExact() != b.price()) return Tiers.failed("price_band_inexact");
            Long max = i == sorted.size() - 1 && Decisions.Brain.TOP_BAND_OPEN ? null : b.max() - 1;
            if (max != null && max <= 0) return Tiers.failed("price_band_too_small");
            out.add(new Object[] {max, mult.toPlainString()});
        }
        return new Tiers(per, List.copyOf(out), null);
    }

    /** The price row's service code from the type names (b-d3); a name with no known keyword is coded by its id. */
    static String service(String cleaning, long cleaningId, String space, long spaceId) {
        String c = code(CLEANING_CODES, cleaning).orElse("c" + cleaningId);
        String s = code(SPACE_CODES, space).orElse("s" + spaceId);
        return s.isEmpty() ? c : c + "_" + s;
    }

    /** Whether {@link #service} had to code a name by its id. */
    static boolean codedById(String cleaning, String space) { return code(CLEANING_CODES, cleaning).isEmpty() || code(SPACE_CODES, space).isEmpty(); }

    private static Optional<String> code(List<String[]> table, String name) {
        String n = name == null ? "" : name;
        for (String[] kv : table) if (n.contains(kv[0])) return Optional.of(kv[1]);
        return Optional.empty();
    }

    /** brain's Drive folder for a job, {@code yyyyMMdd_<address>} cleaned the way brain cleaned it; empty without an address. */
    static Optional<String> folder(LocalDate date, String address) {
        if (date == null || address == null || address.isBlank()) return Optional.empty();
        String s = (date.format(FOLDER_DATE) + "_" + address).trim().replaceAll("[<>:\"/\\\\|?*]", "").replaceAll("\\s+", "_").replaceAll("_{2,}", "_");
        return Optional.of(s.length() > FOLDER_MAX ? s.substring(0, FOLDER_MAX) : s);
    }

    /** Whether a staged number has no fraction (a missing value counts as whole: it reads as 0 and fails the band checks). */
    static boolean whole(Object v) { return v == null || v instanceof Long || new BigDecimal(v.toString()).stripTrailingZeros().scale() <= 0; }

    /** A ledger row's effect on the balance: a withdrawal is stored as a positive amount (SettlementService) and takes away. */
    static long signed(Object type, Object amount) {
        long a = Transform.num(amount);
        return "withdrawal".equalsIgnoreCase(Transform.text(type)) ? -Math.abs(a) : a;
    }

    // ---- the dry run ----

    /** {@code orders}: every kept order's booking by source key, for the photo folders. */
    static CounselorImport.Result plan(JdbcClient db, Map<String, List<Staged>> staged, Map<String, Map<String, Cur>> current, Map<String, Long> tables,
            Map<String, Object> flagged, Map<String, Object> unmapped, Map<String, Transform.Booking> orders) {
        Map<String, List<Staged>> all = new HashMap<>(staged);
        Map<String, Staged> groups = groups(staged.getOrDefault("pricing_policies", List.of()));
        all.put(PRICES, new ArrayList<>(groups.values()));
        CounselorImport e = new CounselorImport(db, Source.BRAIN, all, current, tables, flagged, unmapped);
        e.known(Planner.ORDERS, orders.keySet());
        // A region Uzipsa already has keeps its order and on/off (brain has neither); a new one comes in first and on.
        Map<String, Object[]> live = new HashMap<>();
        db.sql("SELECT name, sort, active FROM regions ORDER BY name, code")
                .query((rs, i) -> live.putIfAbsent(rs.getString(1), new Object[] {rs.getLong(2), rs.getBoolean(3)})).list();
        e.entity("regions", Target.REGIONS, e.pairs("SELECT name, code FROM regions ORDER BY name, code"), d -> {
            String name = Transform.text(d.get("name")).strip();
            if (name.isEmpty()) return Row.drop("name_blank");
            Object[] l = live.getOrDefault(name, new Object[] {0L, true});
            return Row.of(new Object[] {name, l[0], l[1]}, new Object[] {"brain-" + Transform.num(d.get("id"))}, name, "");
        });
        prices(e, staged, flagged, groups.size());
        e.entity("additional_options", Target.ADDONS, e.pairs("SELECT name, code FROM price_addons"), d -> {
            String name = Transform.text(d.get("name")).strip();
            long price = Transform.num(d.get("price"));
            if (name.isEmpty()) return Row.drop("name_blank");
            if (price < 0 || price > MAX_ADDON_PRICE) return Row.drop("price_invalid");
            boolean active = d.get("is_active") == null || Transform.bool(d.get("is_active"));
            return Row.of(new Object[] {name, price, active}, new Object[] {"brain_opt_" + Transform.num(d.get("id"))}, name, "");
        });
        Map<String, Object> extra = new TreeMap<>();
        extra.put("wallets", wallets(e, staged, flagged));
        extra.put("settlements_by_leader", settlements(staged));
        photos(e, staged, flagged, orders);
        return e.result(extra, Planner.ORDERS);
    }

    /** pricing_policies rows grouped by space type x cleaning type x region; the group's checksum covers every band. */
    private static Map<String, Staged> groups(List<Staged> rows) {
        Map<String, List<Staged>> by = new TreeMap<>();
        for (Staged s : rows) {
            Map<String, Object> d = s.data();
            by.computeIfAbsent(Transform.num(d.get("space_type_id")) + "/" + Transform.num(d.get("cleaning_type_id")) + "/" + Transform.num(d.get("region_id")),
                    k -> new ArrayList<>()).add(s);
        }
        Map<String, Staged> out = new TreeMap<>();
        by.forEach((key, members) -> {
            Map<String, Object> d = new HashMap<>(members.get(0).data());
            d.put("bands", members.stream().map(Staged::data).toList());
            String sum = String.join(",", members.stream().map(Staged::checksum).sorted().toList());
            out.put(key, new Staged(key, d, Codec.sha256Hex(Codec.utf8(sum))));
        });
        return out;
    }

    private static void prices(CounselorImport e, Map<String, List<Staged>> staged, Map<String, Object> flagged, long groups) {
        Map<String, String> spaces = names(staged.get("space_types"));
        Map<String, String> cleanings = names(staged.get("cleaning_types"));
        Set<String> seen = new HashSet<>();
        e.entity(PRICES, Target.PRICES, e.pairs("""
                SELECT COALESCE(brand_id::text, '') || '/' || COALESCE(region_code, '') || '/' || COALESCE(inflow_source_id::text, '') || '/' || service,
                       id::text FROM price_matrix"""), d -> {
            Ref region = e.soft("regions", d.get("region_id"));
            String space = spaces.get(Transform.text(d.get("space_type_id")));
            String cleaning = cleanings.get(Transform.text(d.get("cleaning_type_id")));
            if (region == null || space == null || cleaning == null) return Row.drop("parent_not_imported");
            String service = service(cleaning, Transform.num(d.get("cleaning_type_id")), space, Transform.num(d.get("space_type_id")));
            // Two brain regions joined to one Uzipsa region would price one combination twice.
            String rk = CounselorImport.natural(e.dstOf(region));
            if (!seen.add((rk == null ? "brain:" + region.key() : rk) + "/" + service)) return Row.unknown("price_service_duplicate:" + service);
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> rows = (List<Map<String, Object>>) d.get("bands");
            // The entity maps sizes as DECIMAL(5,1): a half pyeong would be cut silently, so it stops the dry run instead.
            if (rows.stream().anyMatch(b -> !whole(b.get("min_area")) || !whole(b.get("max_area")) || !whole(b.get("price_per_area")))) {
                return Row.unknown("price_band_fractional");
            }
            List<Band> bands = rows.stream().map(b -> new Band(Transform.num(b.get("min_area")), Transform.num(b.get("max_area")),
                    Transform.num(b.get("price_per_area")))).toList();
            Tiers t = tiers(bands);
            if (t.fail() != null) return Row.unknown(t.fail());
            if (codedById(cleaning, space)) flagged.merge("price_service_coded_by_id", 1L, BrainImport::sum);
            if (bands.stream().mapToLong(Band::min).min().orElse(0) > 0) flagged.merge("price_lowest_band_starts_above_zero", 1L, BrainImport::sum);
            StringBuilder sum = new StringBuilder(service).append(';');
            for (Object[] b : t.tiers()) sum.append(b[0]).append('x').append(b[1]).append(';');
            String natural = CounselorImport.natural("/" + e.dstOf(region) + "//" + service);
            return Row.of(new Object[] {null, region, null, t.perPyeong(), true}, new Object[] {service}, natural, sum.toString()).tiers(t.tiers());
        }, groups);
    }

    private static Map<String, String> names(List<Staged> rows) {
        Map<String, String> out = new HashMap<>();
        for (Staged s : rows == null ? List.<Staged>of() : rows) out.put(Transform.text(s.data().get("id")), Transform.text(s.data().get("name")).strip());
        return out;
    }

    /** The closing statement rows and the report's wallet totals (sums and counts only, no names). */
    private static Map<String, Object> wallets(CounselorImport e, Map<String, List<Staged>> staged, Map<String, Object> flagged) {
        Map<String, Map<String, Object>> users = new HashMap<>();
        for (Staged s : staged.getOrDefault("users", List.of())) users.put(Transform.text(s.data().get("id")), s.data());
        Map<String, long[]> ledger = new HashMap<>();
        for (Staged s : staged.getOrDefault("transaction_history", List.of())) {
            long[] l = ledger.computeIfAbsent(Transform.text(s.data().get("user_id")), k -> new long[2]);
            l[0] += signed(s.data().get("transaction_type"), s.data().get("change_amount"));
            l[1]++;
        }
        Map<String, long[]> requests = new HashMap<>();
        for (Staged s : staged.getOrDefault("settlement_requests", List.of())) {
            long[] r = requests.computeIfAbsent(Transform.text(s.data().get("user_id")), k -> new long[3]);
            String status = Transform.text(s.data().get("status")).toLowerCase(Locale.ROOT);
            if ("pending".equals(status)) {
                r[0]++;
                r[1] += Transform.num(s.data().get("amount"));
            } else if ("rejected".equals(status)) r[2] += Transform.num(s.data().get("amount"));
        }
        long[] totals = new long[6];
        e.entity("wallets", Target.STATEMENTS, Map.of(), d -> {
            String user = d.get("user_id") == null ? "" : Transform.text(d.get("user_id"));
            if (user.isBlank()) return Row.drop("no_user");
            Map<String, Object> u = users.getOrDefault(user, Map.of());
            long balance = Transform.num(d.get("balance"));
            long[] l = ledger.getOrDefault(user, new long[2]);
            long[] r = requests.getOrDefault(user, new long[3]);
            boolean mismatch = l[0] != balance;
            boolean closed = balance == 0 && r[0] == 0;
            totals[0]++;
            if (!closed) totals[1]++;
            totals[2] += balance;
            if (mismatch) totals[3]++;
            totals[4] += r[1];
            if (r[2] > 0) totals[5]++;
            return Row.of(new Object[] {u.get("name"), u.get("role"), balance, Transform.num(d.get("prev_balance")), l[0], l[1], r[0], r[1], r[2], mismatch, closed},
                    new Object[] {user}, null, "");
        });
        if (totals[1] > 0) flagged.put("wallet_balance_open", totals[1]);
        if (totals[3] > 0) flagged.put("wallet_ledger_mismatch", totals[3]);
        if (totals[5] > 0) flagged.put("wallet_rejected_not_refunded", totals[5]);
        Map<String, Object> m = new TreeMap<>();
        m.put("wallets", totals[0]);
        m.put("open", totals[1]);
        m.put("balance_total", totals[2]);
        m.put("ledger_mismatches", totals[3]);
        m.put("pending_amount", totals[4]);
        m.put("rejected_not_refunded", totals[5]);
        m.put("paid_out", 0L);
        return m;
    }

    /** Orders brain shows as settled, per leader (brain's user id) and settlement status; settlements rows wait for crew pros (b-d10). */
    private static Map<String, Object> settlements(Map<String, List<Staged>> staged) {
        Map<String, Object> out = new TreeMap<>();
        for (Staged s : staged.getOrDefault(Planner.ORDERS, List.of())) {
            String status = Transform.text(s.data().get("settlement_status")).toLowerCase(Locale.ROOT);
            if (s.data().get("deleted_at") != null || !List.of("paid", "office_paid").contains(status)) continue;
            String leader = s.data().get("assigned_team_leader_id") == null ? "none" : Transform.text(s.data().get("assigned_team_leader_id"));
            @SuppressWarnings("unchecked")
            Map<String, Object> m = (Map<String, Object>) out.computeIfAbsent(leader, k -> new TreeMap<String, Object>());
            m.merge(status, 1L, BrainImport::sum);
        }
        return out;
    }

    /** The Drive listing as index rows of the booking whose folder name it sits in, kept for the retention period (b-d5). */
    private static void photos(CounselorImport e, Map<String, List<Staged>> staged, Map<String, Object> flagged, Map<String, Transform.Booking> orders) {
        Map<String, List<String>> byFolder = new HashMap<>();
        new TreeMap<>(orders).forEach((key, b) -> {
            if (!b.dateDefaulted()) folder(b.visitDate(), b.road()).ifPresent(f -> byFolder.computeIfAbsent(f, k -> new ArrayList<>()).add(key));
        });
        Set<String> files = new HashSet<>();
        // A file Uzipsa already indexes (a listing made again) is joined by its Drive id, never indexed twice.
        e.entity("drive_files", Target.PHOTOS, e.pairs("SELECT drive_file_id, id::text FROM import_photo_index"), d -> {
            String kind = Transform.text(d.get("sub_folder")).strip().toLowerCase(Locale.ROOT);
            if (!List.of("before", "after").contains(kind)) return Row.drop("not_before_after");
            String file = Transform.text(d.get("file_id")).strip();
            if (!file.matches("[A-Za-z0-9_-]{1,200}")) return Row.drop("file_id_invalid");
            List<String> hit = byFolder.getOrDefault(Transform.text(d.get("folder_name")).strip(), List.of());
            if (hit.isEmpty()) return Row.drop("folder_unmatched");
            if (hit.size() > 1) return Row.drop("folder_ambiguous");
            if (!files.add(file)) return Row.drop("same_file");
            Ref booking = e.soft(Planner.ORDERS, hit.get(0));
            LocalDate keep = orders.get(hit.get(0)).visitDate().plusYears(Decisions.Brain.PHOTO_YEARS);
            return Row.of(new Object[] {booking, kind, file, Transform.text(d.get("file_name")), d.get("mime_type"), d.get("created_time"), keep.toString()},
                    new Object[0], file, hit.get(0) + "/" + keep);
        });
    }

    private static Object sum(Object a, Object b) { return (Long) a + (Long) b; }
}
