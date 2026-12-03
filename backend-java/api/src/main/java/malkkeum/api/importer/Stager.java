package malkkeum.api.importer;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.time.temporal.TemporalAccessor;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Codec;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Reads a source database over JDBC (the throwaway MySQL container loaded from the dump; any JDBC database in tests)
 * and copies the listed columns of the mapped and pending tables into the source's staging table, one JSON object per
 * row with its checksum. Every source table is counted, so the report can list each one as mapped, pending or dropped.
 */
public final class Stager {
    private static final int CHUNK = 1000;

    private Stager() {}

    /** A schema the import cannot read as specified (a mapped column is missing). */
    public static final class Drift extends Exception {
        private static final long serialVersionUID = 1L;

        Drift(String detail) { super(detail, null, false, false); }
    }

    /**
     * Stages every known table of {@code src}; returns the row count of every table in the source schema. A scoped
     * table (CLEANUS) is counted and copied with its filter, {@code company} bound to each {@code ?}.
     */
    public static Map<String, Long> stage(Connection src, JdbcClient db, UUID batch, Source source, Long company) throws SQLException, Drift {
        DatabaseMetaData md = src.getMetaData();
        String q = md.getIdentifierQuoteString().trim();
        Map<String, Long> counts = new TreeMap<>();
        for (String table : tables(src)) {
            String name = table.toLowerCase(Locale.ROOT);
            Source.Table spec = source.table(name).orElse(null);
            String where = spec == null || spec.where() == null ? "" : " WHERE (" + spec.where() + ")";
            String from = quote(q, table) + where;
            counts.put(name, count(src, from, company));
            if (spec == null || spec.dropped()) continue;
            List<String> cols = columns(src, table, spec);
            copy(src, db, batch, source, name, from, company, cols, keyColumns(src, table, cols), q);
        }
        return counts;
    }

    /**
     * A source identifier quoted for SQL, the quote character doubled inside it. Table names come from the dump, so a
     * name holding the quote could otherwise break out of it (every source table is counted, known or not).
     */
    static String quote(String q, String name) {
        if (!q.isEmpty()) return q + name.replace(q, q + q) + q;
        if (!name.matches("[A-Za-z0-9_$]+")) throw new IllegalArgumentException("source identifier needs quoting");
        return name;
    }

    /** Binds {@code company} to every {@code ?} of a scope filter. */
    private static PreparedStatement prepare(Connection src, String sql, Long company) throws SQLException {
        PreparedStatement st = src.prepareStatement(sql);
        long marks = sql.chars().filter(c -> c == '?').count();
        for (int i = 1; i <= marks; i++) st.setLong(i, company);
        return st;
    }

    private static List<String> tables(Connection src) throws SQLException {
        List<String> out = new ArrayList<>();
        try (ResultSet rs = src.getMetaData().getTables(src.getCatalog(), src.getSchema(), "%", new String[] {"TABLE"})) {
            while (rs.next()) out.add(rs.getString("TABLE_NAME"));
        }
        return out;
    }

    private static long count(Connection src, String from, Long company) throws SQLException {
        try (PreparedStatement st = prepare(src, "SELECT COUNT(*) FROM " + from, company); ResultSet rs = st.executeQuery()) {
            rs.next();
            return rs.getLong(1);
        }
    }

    /** The listed columns: a mapped table must have all of them, a pending one gives those it has (never a credential). */
    private static List<String> columns(Connection src, String table, Source.Table spec) throws SQLException, Drift {
        Map<String, String> have = new LinkedHashMap<>();
        try (ResultSet rs = src.getMetaData().getColumns(src.getCatalog(), src.getSchema(), table, "%")) {
            while (rs.next()) {
                String c = rs.getString("COLUMN_NAME");
                have.put(c.toLowerCase(Locale.ROOT), c);
            }
        }
        List<String> out = new ArrayList<>();
        for (String c : spec.columns()) {
            String real = have.get(c);
            if (real == null && spec.mapped()) throw new Drift(spec.name() + "." + c);
            if (real != null && !Source.DENIED_COLUMN.matcher(real).matches()) out.add(real);
        }
        return out;
    }

    /** The primary key columns that were copied; none means the row's checksum is its key. */
    private static List<String> keyColumns(Connection src, String table, List<String> cols) throws SQLException {
        Map<Integer, String> pk = new TreeMap<>();
        try (ResultSet rs = src.getMetaData().getPrimaryKeys(src.getCatalog(), src.getSchema(), table)) {
            while (rs.next()) pk.put(rs.getInt("KEY_SEQ"), rs.getString("COLUMN_NAME"));
        }
        List<String> keys = new ArrayList<>(pk.values());
        if (keys.isEmpty() && cols.contains("id")) keys.add("id");
        return cols.containsAll(keys) ? keys : List.of();
    }

    private static void copy(Connection src, JdbcClient db, UUID batch, Source source, String name, String from, Long company, List<String> cols,
            List<String> keys, String q) throws SQLException {
        if (cols.isEmpty()) return;
        StringBuilder sql = new StringBuilder("SELECT ");
        for (int i = 0; i < cols.size(); i++) sql.append(i == 0 ? "" : ", ").append(quote(q, cols.get(i)));
        sql.append(" FROM ").append(from);
        List<Map<String, Object>> chunk = new ArrayList<>();
        try (PreparedStatement st = prepare(src, sql.toString(), company)) {
            st.setFetchSize(CHUNK);
            try (ResultSet rs = st.executeQuery()) {
                ResultSetMetaData m = rs.getMetaData();
                while (rs.next()) {
                    Map<String, Object> data = new TreeMap<>();
                    for (int i = 1; i <= m.getColumnCount(); i++) data.put(m.getColumnLabel(i).toLowerCase(Locale.ROOT), value(rs.getObject(i)));
                    String checksum = checksum(data);
                    StringBuilder key = new StringBuilder();
                    for (String k : keys) key.append(key.isEmpty() ? "" : "/").append(data.get(k.toLowerCase(Locale.ROOT)));
                    chunk.add(Map.of("k", keys.isEmpty() ? checksum : key.toString(), "d", data, "c", checksum));
                    if (chunk.size() == CHUNK) flush(db, batch, source, name, chunk);
                }
            }
        }
        flush(db, batch, source, name, chunk);
    }

    private static void flush(JdbcClient db, UUID batch, Source source, String name, List<Map<String, Object>> chunk) {
        if (chunk.isEmpty()) return;
        // Identical keyless rows collapse into one: their key is the checksum.
        Sql.on(db, "INSERT INTO " + source.stageTable() + " (batch_id, src_table, src_key, data, checksum)"
                + " SELECT $1, $2, x->>'k', x->'d', x->>'c' FROM jsonb_array_elements($3) x ON CONFLICT DO NOTHING",
                batch, name, Sql.jsonb(new ArrayList<>(chunk))).update();
        chunk.clear();
    }

    /** sha256 of the row's canonical JSON (keys sorted), the re-diff's change detector. */
    static String checksum(Map<String, Object> data) { return Codec.sha256Hex(Codec.utf8(SerdeJson.write(data))); }

    /** A JDBC value as JSON: integers as numbers, decimals as plain text, dates and times as ISO text. */
    static Object value(Object v) {
        return switch (v) {
            case null -> null;
            case Boolean b -> b;
            case Integer n -> n.longValue();
            case Short n -> n.longValue();
            case Byte n -> n.longValue();
            case Long n -> n;
            case BigInteger n -> n.bitLength() < 64 ? n.longValue() : n.toString();
            case BigDecimal d -> d.stripTrailingZeros().toPlainString();
            case Double d -> BigDecimal.valueOf(d).stripTrailingZeros().toPlainString();
            case Float f -> BigDecimal.valueOf(f).stripTrailingZeros().toPlainString();
            case java.sql.Timestamp t -> t.toLocalDateTime().toString();
            case java.sql.Date d -> d.toLocalDate().toString();
            case TemporalAccessor t -> t.toString();
            case byte[] b -> Codec.b64(b);
            default -> v.toString();
        };
    }
}
