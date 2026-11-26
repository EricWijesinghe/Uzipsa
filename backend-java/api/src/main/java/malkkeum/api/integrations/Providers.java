package malkkeum.api.integrations;

import malkkeum.api.core.Config;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The live integration snapshot. Loaded at startup and every 60 s by the settings_refresh job (so other replicas pick
 * up a console save within that period), and at once after a save on this node. A failed refresh keeps the previous
 * snapshot. Without the job (tests, one-off commands) the first use loads it. rust: providers.rs::{integ, dev,
 * billing_ready, set_integrations}, routes/setup.rs::reload.
 */
@Component
public class Providers {

    private final JdbcClient db;
    private final Config cfg;
    private volatile Integrations snapshot;

    public Providers(JdbcClient db, Config cfg) {
        this.db = db;
        this.cfg = cfg;
    }

    public Integrations integ() {
        Integrations s = snapshot;
        if (s != null) return s;
        synchronized (this) {
            if (snapshot == null) snapshot = Integrations.load(db, cfg);
            return snapshot;
        }
    }

    /** Loads the keys again and switches to them; on a database error the previous snapshot stays and the error is thrown. */
    public void refresh() {
        Integrations fresh = Integrations.load(db, cfg);
        snapshot = fresh;
    }

    /** Called after a console save so this node switches keys at once. */
    public void reload() { snapshot = null; }

    /** Dev mode: every provider call is answered by the in-process fake. */
    public boolean dev() { return cfg.devMode(); }

    /** Whether some gateway can save cards. */
    public boolean billingReady() { return integ().billingGateway() != null; }
}
