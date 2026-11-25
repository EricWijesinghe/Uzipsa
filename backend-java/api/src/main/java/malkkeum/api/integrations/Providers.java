package malkkeum.api.integrations;

import malkkeum.api.core.Config;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The live integration snapshot. Rust loads it at startup and every 60 s (lib.rs::spawn_settings_refresh, so other
 * replicas pick up a console save within that period); here the first use loads it and a use after 60 s reloads it.
 * A failed reload keeps the previous snapshot, as the Rust refresh job does. rust: providers.rs::{integ, dev, billing_ready}.
 */
@Component
public class Providers {
    private static final Logger LOG = LoggerFactory.getLogger(Providers.class);
    /** rust: lib.rs::SETTINGS_REFRESH. */
    static final long REFRESH_NANOS = 60_000_000_000L;

    private record Snapshot(long at, Integrations integ) {}

    private final JdbcClient db;
    private final Config cfg;
    private volatile Snapshot snapshot;

    public Providers(JdbcClient db, Config cfg) {
        this.db = db;
        this.cfg = cfg;
    }

    public Integrations integ() {
        Snapshot s = snapshot;
        if (s != null && System.nanoTime() - s.at < REFRESH_NANOS) return s.integ;
        synchronized (this) {
            s = snapshot;
            if (s != null && System.nanoTime() - s.at < REFRESH_NANOS) return s.integ;
            try {
                snapshot = new Snapshot(System.nanoTime(), Integrations.load(db, cfg));
            } catch (RuntimeException e) {
                if (s == null) throw e;
                LOG.warn("settings refresh failed: {}", e.toString());
                snapshot = new Snapshot(System.nanoTime(), s.integ);
            }
            return snapshot.integ;
        }
    }

    /** Called after a console save so this node switches keys at once. */
    public void reload() { snapshot = null; }

    /** Dev mode: every provider call is answered by the in-process fake. */
    public boolean dev() { return cfg.devMode(); }

    /** Whether some gateway can save cards. */
    public boolean billingReady() { return integ().billingGateway() != null; }
}
