package malkkeum.api;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.sql.Connection;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import malkkeum.api.core.Config;
import malkkeum.api.core.Db;
import malkkeum.api.migrate.SqlxMigrator;
import malkkeum.api.routes.Domains;
import malkkeum.api.security.Owner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.boot.support.EnvironmentPostProcessorApplicationListener;
import org.springframework.context.ApplicationListener;
import org.springframework.core.Ordered;
import org.springframework.core.env.MapPropertySource;

/**
 * Process entry: CLI subcommands are dispatched before Spring starts, then config → migrate → serve.
 * rust: main.rs and lib.rs::serve. Exit 1 on any fatal startup error, before binding.
 */
public final class Main {
    private static final Duration PROBE_TIMEOUT = Duration.ofSeconds(3);

    private Main() {}

    public static void main(String[] args) {
        Db.useUtc();
        String first = args.length > 0 ? args[0] : "";
        switch (first) {
            case "--health" -> System.exit(probe("/health"));
            case "--ready" -> System.exit(probe("/ready"));
            case "owner-reset" -> System.exit(ownerReset());
            default -> { }
        }
        // shortcut: keys-open, backup-* and demo are not ported yet (phases 6 and 8); they fail loudly.
        if (first.equals("keys-open") || first.startsWith("backup-") || first.equals("demo")) {
            System.err.println(first + ": not available in this build yet");
            System.exit(1);
        }
        Logger log = LoggerFactory.getLogger(Main.class);
        try {
            serve();
        } catch (Exception e) {
            // One line, like rust: main.rs (`fatal error=…`); the host agent masks the log line by line.
            log.error("fatal error={}", oneLine(e));
            System.exit(1);
        }
    }

    /**
     * {@code api owner-reset}: prints a one-time password reset code for the current owner. rust: owner.rs::reset_cli
     * (config, then a small pool, then migrations, then the code). There is no HTTP path that issues a code.
     */
    static int ownerReset() {
        Config cfg;
        try {
            cfg = Config.fromEnv();
        } catch (Exception e) {
            return cliFail("config: " + oneLine(e));
        }
        try (Connection c = Db.connect(Db.migrationTarget(cfg.databaseUrl(), cfg.db()))) {
            try {
                SqlxMigrator.run(c, SqlxMigrator.embedded());
            } catch (Exception e) {
                return cliFail("migrate: " + oneLine(e));
            }
        } catch (Exception e) {
            return cliFail("database: " + oneLine(e));
        }
        Db.Target t = Db.target(cfg.databaseUrl(), cfg.db());
        DriverManagerDataSource ds = new DriverManagerDataSource(t.jdbcUrl());
        ds.setConnectionProperties(t.props());
        return Owner.resetCli(JdbcClient.create(ds), new TransactionTemplate(new DataSourceTransactionManager(ds)), System.out, System.err);
    }

    private static int cliFail(String msg) {
        System.err.println("error: " + msg);
        return 1;
    }

    /** Container probe: GET 127.0.0.1:<port of BIND_ADDR><path>, exit 0 on 2xx. The image's sh wrapper probes without a JVM. */
    static int probe(String path) {
        String bind = System.getenv("BIND_ADDR");
        String port = bind == null ? "8080" : bind.substring(bind.lastIndexOf(':') + 1);
        try {
            HttpResponse<Void> r = HttpClient.newBuilder().connectTimeout(PROBE_TIMEOUT).build()
                    .send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(PROBE_TIMEOUT).build(),
                            HttpResponse.BodyHandlers.discarding());
            return r.statusCode() / 100 == 2 ? 0 : 1;
        } catch (Exception e) {
            return 1;
        }
    }

    /** RUST_LOG's default level (`info,sqlx=warn` → info) and LOG_FORMAT=json. */
    private static void putLogging(Map<String, Object> props) {
        String rustLog = System.getenv("RUST_LOG");
        if (rustLog != null) {
            for (String part : rustLog.split(",")) {
                String p = part.strip().toLowerCase(java.util.Locale.ROOT);
                if (p.matches("trace|debug|info|warn|error|off")) props.put("logging.level.root", p);
            }
        }
        String format = System.getenv("LOG_FORMAT");
        if (format != null && format.equalsIgnoreCase("json")) props.put("logging.structured.format.console", "logstash");
    }

    /**
     * Rust reads only BIND_ADDR, RUST_LOG and LOG_FORMAT, so their properties go in front of every other source
     * (SERVER_PORT-style environment, system properties, SPRING_APPLICATION_JSON, ./config/application.properties).
     * Ordered after the environment post-processors add those sources and before the logging system reads its levels.
     */
    record FirstProperties(Map<String, Object> props) implements ApplicationListener<ApplicationEnvironmentPreparedEvent>, Ordered {
        static final String NAME = "rust-config";

        @Override
        public void onApplicationEvent(ApplicationEnvironmentPreparedEvent e) {
            e.getEnvironment().getPropertySources().addFirst(new MapPropertySource(NAME, props));
        }

        @Override
        public int getOrder() { return EnvironmentPostProcessorApplicationListener.DEFAULT_ORDER + 1; }
    }

    // shortcut: startup steps seed, legacy-code encryption, billing-key sealing, setup code, recording the domain move
    // and the background jobs are not ported yet; each lands with its module (00-plan.md §11). Setup.ensureSetupCode
    // exists but must run after seed (a seeded admin means no code), so it is called from here once seed is ported.
    private static void serve() throws Exception {
        Config env = Config.fromEnv();
        Config cfg;
        // Migrations get their own single connection without the statement timeout (index builds can be slow).
        try (Connection c = Db.connect(Db.migrationTarget(env.databaseUrl(), env.db()))) {
            Db.requireUtc(c);
            SqlxMigrator.run(c, SqlxMigrator.embedded());
            cfg = Domains.withFormerOrigins(env, c);
        }
        Files.createDirectories(cfg.uploadDir());
        if (cfg.devMode()) LoggerFactory.getLogger(Main.class).warn("DEV_MODE on: fake SMS, payments and push");
        SpringApplication app = new SpringApplication(App.class);
        Map<String, Object> props = new HashMap<>();
        props.put("server.address", cfg.bind().getAddress().getHostAddress());
        props.put("server.port", cfg.bind().getPort());
        // Spring's own failure report is multi-line; the catch in main logs the one line instead.
        props.put("logging.level.org.springframework.boot.SpringApplication", "off");
        props.put("logging.level.org.springframework.boot.diagnostics.LoggingFailureAnalysisReporter", "off");
        props.put("logging.level.org.springframework.boot.autoconfigure.logging.ConditionEvaluationReportLogger", "off");
        props.put("logging.level.org.springframework.boot.web.server.servlet.context.AnnotationConfigServletWebServerApplicationContext", "error");
        putLogging(props);
        app.addListeners(new FirstProperties(props));
        app.addInitializers(ctx -> ctx.getBeanFactory().registerSingleton("config", cfg));
        app.run(); // never the CLI args: `--server.port=…` style arguments would override properties (Rust ignores them)
    }

    /** The error and its causes on one line, without a stack trace. */
    static String oneLine(Throwable e) {
        StringBuilder out = new StringBuilder();
        for (Throwable t = e; t != null; t = t.getCause() == t ? null : t.getCause()) {
            String msg = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
            if (out.indexOf(msg) >= 0) continue; // wrappers often repeat the cause's text
            if (!out.isEmpty()) out.append(": ");
            out.append(msg);
        }
        return out.toString().replaceAll("\\s*\\R\\s*", " ");
    }
}
