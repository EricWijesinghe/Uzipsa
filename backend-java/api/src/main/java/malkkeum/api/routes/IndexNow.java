package malkkeum.api.routes;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import malkkeum.api.core.Config;
import malkkeum.api.core.Json;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.settingsregistry.SettingsRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * IndexNow (Naver, Bing and the other engines that share it): when the public pages change (a service, its price or
 * text, a region), tells the engines which addresses to crawl again, so a change shows in search in hours, not weeks.
 * The change test is the served sitemap (it carries every page and each service's last change). At most one call an
 * hour; the key is made once and served at /KEY.txt (Seo.verificationFile). Off with the setting seo.indexnow, which is
 * on by default only when the server has a public address the engines can reach.
 */
@Component
public class IndexNow {
    private static final Logger LOG = LoggerFactory.getLogger(IndexNow.class);
    public static final String JOB = "indexnow";
    public static final long EVERY_SECS = 600;
    public static final String SETTING = "seo.indexnow";
    /** settings row: {"key", "hash" (sitemap last sent), "at" (last attempt)}. */
    static final String STATE_KEY = "seo_indexnow";
    static final Duration MIN_GAP = Duration.ofHours(1);
    static final String ENDPOINT = "https://api.indexnow.org/indexnow";
    private static final int MAX_URLS = 10_000;
    private static final Duration TIMEOUT = Duration.ofSeconds(15);

    private final JdbcClient db;
    private final Config cfg;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();

    public IndexNow(JdbcClient db, Config cfg) {
        this.db = db;
        this.cfg = cfg;
    }

    record State(String key, String hash, Instant at) {}

    static State state(JdbcClient db) {
        Object v = Sql.on(db, "SELECT value::text FROM settings WHERE key = $1", STATE_KEY).query(String.class).optional().map(SerdeJson::parse).orElse(null);
        String at = Json.text(v, "at");
        return new State(Json.text(v, "key"), Json.text(v, "hash"), at == null ? null : Instant.parse(at));
    }

    /** The key the key file answers with; null until the first ping made one. */
    static String key(JdbcClient db) { return state(db).key(); }

    /** A call is due when the pages changed since the last one that went through, and the last attempt is an hour old. */
    static boolean due(State st, String hash, Instant now) {
        if (hash.equals(st.hash())) return false;
        return st.at() == null || !now.isBefore(st.at().plus(MIN_GAP));
    }

    /** The request body; the engines take at most 10,000 addresses, all on the key's host. */
    static Map<String, Object> body(String base, String key, List<String> paths) {
        List<Object> urls = paths.stream().limit(MAX_URLS).map(p -> (Object) (base + p)).toList();
        return Json.obj("host", URI.create(base).getHost(), "key", key, "keyLocation", base + "/" + key + ".txt", "urlList", urls);
    }

    static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 32 hex characters (IndexNow takes 8 to 128 of a-z, A-Z, 0-9 and -). */
    static String newKey() {
        byte[] b = new byte[16];
        new SecureRandom().nextBytes(b);
        return HexFormat.of().formatHex(b);
    }

    private void save(State st) {
        Sql.on(db, """
                INSERT INTO settings (key, value) VALUES ($1, $2::jsonb)
                ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value, updated_at = now()""", STATE_KEY,
                SerdeJson.write(Json.obj("key", st.key(), "hash", st.hash(), "at", st.at().toString()))).update();
    }

    /** One pass of the job (leader-locked by the scheduler). */
    public void pass() throws Exception {
        if (!SettingsRegistry.getFlag(db, cfg, SETTING)) return;
        String base = Brand.stripTrailingSlashes(cfg.publicBaseUrl());
        // The engines fetch the key file from this address; a private one would only earn a refusal.
        if (Config.isPrivateUrl(base) || !base.startsWith("https://")) return;
        List<String> paths = List.copyOf(Seo.sitemapEntries(Seo.services(db), Seo.places(db, Business.value(db))).keySet());
        String hash = sha256(Seo.sitemapOf(db, base));
        State st = state(db);
        Instant now = Instant.now();
        if (!due(st, hash, now)) return;
        String key = st.key() != null ? st.key() : newKey();
        // The attempt is recorded first: a failing call waits out the gap like a good one, so the engines are never flooded.
        save(new State(key, st.hash(), now));
        HttpRequest req = HttpRequest.newBuilder(URI.create(ENDPOINT)).timeout(TIMEOUT).header("content-type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(SerdeJson.write(body(base, key, paths)))).build();
        int status = http.send(req, HttpResponse.BodyHandlers.discarding()).statusCode();
        if (status == 200 || status == 202) {
            save(new State(key, hash, now));
            LOG.info("indexnow sent the changed pages urls={} status={}", Math.min(paths.size(), MAX_URLS), status);
        } else {
            LOG.warn("indexnow refused the ping status={} (next try in an hour)", status);
        }
    }
}
