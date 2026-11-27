package malkkeum.api.core;

import java.util.LinkedHashMap;

/**
 * A value serde derives Serialize for: fields are written in declaration order (a {@code #[serde(flatten)]} field's
 * own fields in its place), unlike a serde_json Map, whose keys come out sorted. {@link SerdeJson} keeps this order.
 */
public final class Struct extends LinkedHashMap<String, Object> {
    private static final long serialVersionUID = 1L;

    /** Fields from alternating names and values, in order. */
    public static Struct of(Object... kv) {
        Struct s = new Struct();
        for (int i = 0; i + 1 < kv.length; i += 2) s.put((String) kv[i], kv[i + 1]);
        return s;
    }

    /** Adds every field of {@code other} here, in its order (serde flatten). */
    public Struct with(Struct other) {
        putAll(other);
        return this;
    }
}
