package malkkeum.api.routes;

import malkkeum.api.core.Json;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The owner's `business` setting (brand profile, contacts, company facts). rust: setup.rs::business,
 * seo.rs::business_value, seller.rs::cached_business.
 */
public final class Business {
    static final String KEY = "business";
    /** rust: seller.rs::BUSINESS_TTL — website pages include several fragments, so the row is read from memory this long. */
    static final long TTL_NANOS = 60_000_000_000L;

    /** One entry, tagged with the database it was read from. */
    private record Cached(String db, long at, Object value) {}
    private static volatile Cached cache;

    private Business() {}

    /** The stored value, `{}` when unset. */
    static Object value(JdbcClient db) { return Json.settingOrEmpty(db, KEY); }

    /** {@link #value} from the 60 s cache when fresh. */
    static Object cached(JdbcClient db, String dbKey) {
        Cached c = cache;
        if (c != null && c.db.equals(dbKey) && System.nanoTime() - c.at < TTL_NANOS) return c.value;
        Object v = value(db);
        cache = new Cached(dbKey, System.nanoTime(), v);
        return v;
    }

    /** Forget the cached row; called when the owner saves it. */
    public static void invalidate() { cache = null; }
}
