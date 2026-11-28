package malkkeum.api.core;

import java.util.Map;
import java.util.TreeMap;

/** serde_json::Value indexing on plain Java values (Map/List/String/...): a missing step is null, never an error. */
public final class Json {
    private Json() {}

    /** {@code v[k1][k2]...}: the value at the path, or null. */
    public static Object at(Object v, String... path) {
        Object cur = v;
        for (String k : path) cur = cur instanceof Map<?, ?> m ? m.get(k) : null;
        return cur;
    }

    /** {@code v[..].as_str()}. */
    public static String str(Object v, String... path) { return at(v, path) instanceof String s ? s : null; }

    /** {@code v[..].as_str().map(str::trim).filter(|s| !s.is_empty())}. */
    public static String text(Object v, String... path) {
        String s = str(v, path);
        if (s == null) return null;
        String t = RustStr.trim(s);
        return t.isEmpty() ? null : t;
    }

    /** An object from alternating keys and values (null values kept, as json! writes them). */
    public static Map<String, Object> obj(Object... kv) {
        Map<String, Object> m = new TreeMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    /** The settings row's value, or an empty object when there is none (rust: `unwrap_or_else(|| json!({}))`). */
    public static Object settingOrEmpty(org.springframework.jdbc.core.simple.JdbcClient db, String key) {
        return Sql.on(db, "SELECT value FROM settings WHERE key = $1", key).query(String.class).optional()
                .map(SerdeJson::parse).orElseGet(TreeMap::new);
    }

    /** The settings row's value, or null when there is none. */
    public static Object setting(org.springframework.jdbc.core.simple.JdbcClient db, String key) {
        return Sql.on(db, "SELECT value FROM settings WHERE key = $1", key).query(String.class).optional().map(SerdeJson::parse).orElse(null);
    }
}
