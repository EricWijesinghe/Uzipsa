package malkkeum.api;

import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.sql.Connection;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import malkkeum.api.backup.BackupCli;
import malkkeum.api.core.Config;
import malkkeum.api.keys.KeysBundle;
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
    /** Subcommand output is UTF-8 bytes like Rust's, whatever the locale (a container's POSIX locale would print '?'). */
    static final PrintStream UTF8_OUT = new PrintStream(new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8);
    static final PrintStream UTF8_ERR = new PrintStream(new FileOutputStream(FileDescriptor.err), true, StandardCharsets.UTF_8);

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
        // No logging here: stdout carries the two restored keys.
        if (first.equals("keys-open")) {
            cliLogging(Level.OFF);
            System.exit(KeysBundle.cli(args, UTF8_OUT, UTF8_ERR));
        }
        if (first.startsWith("backup-")) {
            cliLogging(Level.WARN);
            System.exit(BackupCli.cli(args, UTF8_OUT, UTF8_ERR));
        }
        if (first.equals("demo")) {
            cliLogging(Level.WARN);
            System.exit(demo(java.util.Arrays.copyOfRange(args, 1, args.length)));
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
        return Owner.resetCli(JdbcClient.create(ds), new TransactionTemplate(new DataSourceTransactionManager(ds)), UTF8_OUT, UTF8_ERR);
    }

    /**
     * {@code api demo load [--force] | api demo clear | api demo review-accounts}: config, migrations and the first-run seed (so a load works before
     * the server ever started on this database), then the demo command. rust: demo/mod.rs::cli.
     */
    static int demo(String[] args) {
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
        JdbcClient db = JdbcClient.create(ds);
        TransactionTemplate tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        try {
            malkkeum.api.seed.Seed.run(db, cfg);
        } catch (RuntimeException e) {
            return cliFail("seed: " + oneLine(e));
        }
        String cmd = args.length > 0 ? args[0] : "";
        try {
            return switch (cmd) {
                case "load" -> malkkeum.api.demo.Demo.print(malkkeum.api.demo.Demo.load(db, tx, cfg, java.util.Arrays.asList(args).contains("--force")), UTF8_OUT);
                case "clear" -> malkkeum.api.demo.Demo.print(malkkeum.api.demo.Demo.clear(db, tx, cfg), UTF8_OUT);
                case "review-accounts" -> malkkeum.api.demo.DemoReview.print(malkkeum.api.demo.DemoReview.seed(db, tx, cfg), UTF8_OUT);
                default -> cliFail("usage: api demo load [--force] | api demo clear | api demo review-accounts");
            };
        } catch (malkkeum.api.demo.Demo.DemoError e) {
            return cliFail(e.getMessage());
        }
    }

    /** A subcommand runs before Spring sets up logging: without this, logback's default prints DEBUG lines on stdout. */
    static void cliLogging(Level level) {
        if (LoggerFactory.getILoggerFactory() instanceof LoggerContext ctx) ctx.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME).setLevel(level);
    }

    private static int cliFail(String msg) {
        UTF8_ERR.println("error: " + msg);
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

    // Startup steps in lib.rs::serve order: migrate, seed, legacy entry codes, billing keys, setup code (after seed: a seeded
    // admin means no code), uploads dir, domain move. The jobs start with Spring (jobs.Scheduler).
    private static void serve() throws Exception {
        exitZeroOnSignal(); // first, so a stop during the migrations or Spring's start also exits 0
        Config env = Config.fromEnv();
        Config cfg;
        // Migrations get their own single connection without the statement timeout (index builds can be slow).
        try (Connection c = Db.connect(Db.migrationTarget(env.databaseUrl(), env.db()))) {
            Db.requireUtc(c);
            SqlxMigrator.run(c, SqlxMigrator.embedded());
            JdbcClient db = JdbcClient.create(new org.springframework.jdbc.datasource.SingleConnectionDataSource(c, true));
            malkkeum.api.seed.Seed.run(db, env);
            long moved = malkkeum.api.routes.Safety.encryptLegacyCodes(db, env.dataKey());
            if (moved > 0) LoggerFactory.getLogger(Main.class).warn("entry codes moved into encrypted storage moved={}", moved);
            long sealed = malkkeum.api.privacy.BillingKeys.sealStored(db, env.dataKey());
            if (sealed > 0) LoggerFactory.getLogger(Main.class).warn("saved-card billing keys moved into encrypted storage sealed={}", sealed);
            malkkeum.api.routes.Setup.ensureSetupCode(db, env.setupCode(), env.setupCodeAt());
            cfg = Domains.withFormerOrigins(env, c);
        }
        Files.createDirectories(cfg.uploadDir());
        if (cfg.devMode()) LoggerFactory.getLogger(Main.class).warn("DEV_MODE on: fake SMS, payments and push");
        SpringApplication app = new SpringApplication(App.class);
        Map<String, Object> props = new HashMap<>();
        props.put("server.address", cfg.bind().getAddress().getHostAddress());
        props.put("server.port", cfg.bind().getPort());
        props.put("malkkeum.jobs", "on");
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

    /**
     * SIGTERM and Ctrl+C run the graceful close (Spring's shutdown hook: sockets 1012, in-flight requests, jobs) and then
     * exit 0, as lib.rs::serve does; the JVM's own handlers would exit 143 / 130 after the same hooks. sun.misc.Signal is
     * reached by reflection because javac's internal-API warning cannot be suppressed under -Werror.
     */
    static void exitZeroOnSignal() {
        try {
            Class<?> signal = Class.forName("sun.misc.Signal");
            Class<?> handlerType = Class.forName("sun.misc.SignalHandler");
            Object handler = java.lang.reflect.Proxy.newProxyInstance(handlerType.getClassLoader(), new Class<?>[] {handlerType}, (proxy, m, a) ->
                    switch (m.getName()) {
                        case "handle" -> {
                            System.exit(0); // runs the shutdown hooks on this thread, then exits with 0
                            yield null;
                        }
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == a[0];
                        default -> "exit-zero-on-signal";
                    });
            for (String name : java.util.List.of("TERM", "INT")) {
                signal.getMethod("handle", signal, handlerType).invoke(null, signal.getConstructor(String.class).newInstance(name), handler);
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            LoggerFactory.getLogger(Main.class).warn("signal handler not installed (SIGTERM exits 143) error={}", oneLine(e));
        }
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
