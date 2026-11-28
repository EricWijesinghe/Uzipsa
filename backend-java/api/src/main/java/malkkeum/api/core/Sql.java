package malkkeum.api.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Runs SQL written exactly as in the Rust file ({@code $1}, {@code $2}, … placeholders) on JDBC. {@code $n} becomes
 * {@code ?} outside string literals, quoted identifiers, dollar-quoted bodies and comments; a repeated {@code $n}
 * binds the value again. Keeping the text unchanged lets a reviewer diff each query against the Rust source.
 */
public final class Sql {
    /** JDBC text and, for each {@code ?} in order, the 1-based Rust parameter it stands for. */
    public record Rewritten(String jdbc, int[] order) {}

    private static final Map<String, Rewritten> CACHE = new ConcurrentHashMap<>();

    private Sql() {}

    /** {@code db.sql(...)} for Rust SQL, with {@code args} bound as $1, $2, …. */
    public static JdbcClient.StatementSpec on(JdbcClient db, String rustSql, Object... args) {
        Rewritten r = rewrite(rustSql);
        List<Object> params = new ArrayList<>(r.order().length);
        for (int n : r.order()) {
            if (n > args.length) throw new IllegalArgumentException("$" + n + " has no argument");
            params.add(args[n - 1]);
        }
        return db.sql(r.jdbc()).params(params);
    }

    /** A jsonb parameter holding {@code value} in serde_json form (sqlx binds serde_json::Value as jsonb); null binds SQL NULL. */
    public static org.postgresql.util.PGobject jsonb(Object value) {
        org.postgresql.util.PGobject o = new org.postgresql.util.PGobject();
        o.setType("jsonb");
        try {
            o.setValue(value == null ? null : SerdeJson.write(value)); // null is SQL NULL (Option::None), not JSON null
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException(e);
        }
        return o;
    }

    public static Rewritten rewrite(String sql) { return CACHE.computeIfAbsent(sql, Sql::tokenize); }

    private static Rewritten tokenize(String sql) {
        StringBuilder out = new StringBuilder(sql.length());
        List<Integer> order = new ArrayList<>();
        int i = 0;
        int n = sql.length();
        while (i < n) {
            char c = sql.charAt(i);
            int end;
            if (c == '\'' || c == '"') {
                end = quoted(sql, i, c);
            } else if (c == '-' && i + 1 < n && sql.charAt(i + 1) == '-') {
                int nl = sql.indexOf('\n', i);
                end = nl < 0 ? n : nl;
            } else if (c == '/' && i + 1 < n && sql.charAt(i + 1) == '*') {
                end = blockComment(sql, i);
            } else if (c == '$' && i + 1 < n && Character.isDigit(sql.charAt(i + 1)) && !identChar(sql, i - 1)) {
                int j = i + 1;
                while (j < n && Character.isDigit(sql.charAt(j))) j++;
                order.add(Integer.parseInt(sql.substring(i + 1, j)));
                out.append('?');
                i = j;
                continue;
            } else if (c == '$' && !identChar(sql, i - 1)) {
                end = dollarQuoted(sql, i);
            } else {
                end = i + 1;
            }
            out.append(sql, i, end);
            i = end;
        }
        return new Rewritten(out.toString(), order.stream().mapToInt(Integer::intValue).toArray());
    }

    private static boolean identChar(String s, int i) {
        if (i < 0) return false;
        char c = s.charAt(i);
        return Character.isLetterOrDigit(c) || c == '_';
    }

    /** End of a '…' or "…" token ('' and "" are escapes inside). */
    private static int quoted(String s, int start, char q) {
        int i = start + 1;
        while (i < s.length()) {
            if (s.charAt(i) == q) {
                if (i + 1 < s.length() && s.charAt(i + 1) == q) {
                    i += 2;
                    continue;
                }
                return i + 1;
            }
            i++;
        }
        return s.length();
    }

    private static int blockComment(String s, int start) {
        int depth = 0;
        int i = start;
        while (i < s.length()) {
            if (s.startsWith("/*", i)) {
                depth++;
                i += 2;
            } else if (s.startsWith("*/", i)) {
                depth--;
                i += 2;
                if (depth == 0) return i;
            } else {
                i++;
            }
        }
        return s.length();
    }

    /** End of a $tag$…$tag$ body, or just past the '$' when it does not open one. */
    private static int dollarQuoted(String s, int start) {
        int j = start + 1;
        while (j < s.length() && (Character.isLetterOrDigit(s.charAt(j)) || s.charAt(j) == '_')) j++;
        if (j >= s.length() || s.charAt(j) != '$') return start + 1;
        String tag = s.substring(start, j + 1);
        int close = s.indexOf(tag, j + 1);
        return close < 0 ? s.length() : close + tag.length();
    }
}
