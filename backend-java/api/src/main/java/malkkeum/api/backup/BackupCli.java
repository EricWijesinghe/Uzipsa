package malkkeum.api.backup;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import malkkeum.api.core.Config;
import malkkeum.api.core.Db;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Integrations;
import malkkeum.api.integrations.S3Config;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * The offsite backup subcommands of {@code api}: {@code backup-upload <file>} (run by `malkkeum backup` after the local
 * dump), {@code backup-fetch <object> <out>} and {@code backup-list} (for `malkkeum restore-offsite`), and
 * {@code backup-seal|backup-open <in> <out>} (the restore drill). Same arguments, output lines and exit codes as the
 * Rust binary. rust: backup.rs (store_status .. cli).
 */
public final class BackupCli {
    private static final DateTimeFormatter KST_MINUTE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneOffset.ofHours(9));
    private static final int BUF = 64 * 1024;

    private final Config cfg;
    private final PrintStream out;
    private final PrintStream err;

    BackupCli(Config cfg, PrintStream out, PrintStream err) {
        this.cfg = cfg;
        this.out = out;
        this.err = err;
    }

    /** Runs one backup subcommand ({@code args[0]} is the subcommand). Returns the process exit code. */
    public static int cli(String[] args, PrintStream out, PrintStream err) {
        Config cfg;
        try {
            cfg = Config.fromEnv();
        } catch (Exception e) {
            err.println("config: " + e.getMessage());
            return 1;
        }
        BackupCli c = new BackupCli(cfg, out, err);
        String cmd = args[0];
        if (args.length == 2 && cmd.equals("backup-upload")) return c.upload(args[1]);
        if (args.length == 3 && cmd.equals("backup-fetch")) return c.fetch(args[1], args[2]);
        if (args.length == 3 && cmd.equals("backup-seal")) return c.convertCmd(args[1], args[2], true);
        if (args.length == 3 && cmd.equals("backup-open")) return c.convertCmd(args[1], args[2], false);
        if (args.length == 1 && cmd.equals("backup-list")) return c.list();
        err.println("usage: api backup-upload <file> | backup-fetch <object> <out> | backup-list | backup-seal <in> <out> | backup-open <in> <out>");
        return 2;
    }

    private record Opened(JdbcClient db, Integrations integ) {}

    /** A small connection source (the Rust command opens a pool of two) and the live integration keys. */
    private Opened open() {
        Db.Target t = Db.target(cfg.databaseUrl(), cfg.db());
        DriverManagerDataSource ds = new DriverManagerDataSource(t.jdbcUrl());
        ds.setConnectionProperties(t.props());
        JdbcClient db = JdbcClient.create(ds);
        return new Opened(db, Integrations.load(db, cfg));
    }

    /** Stores the last backup status in settings (read by the status page and the alert rules). */
    static void storeStatus(JdbcClient db, Map<String, Object> status) {
        Sql.on(db, """
                INSERT INTO settings (key, value) VALUES ($1, $2)
                         ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value, updated_at = now()""", Ops.BACKUP_STATUS_KEY, Sql.jsonb(status)).update();
    }

    /** Ops record key for an offsite upload: the photo tar and the database dump are recorded apart. */
    static String offsiteIntegration(String name) { return name.startsWith("uploads-") ? Ops.PHOTOS_INTEGRATION : "backup"; }

    static Path tempDir() { return Path.of(System.getProperty("java.io.tmpdir")); }

    /** Encrypts {@code file}, uploads it as {@code malkkeum/<name>.enc}, then applies retention. */
    static void offsite(S3Config s3, byte[] dataKey, Path file) throws S3.Fail {
        Path fileName = file.getFileName();
        String name = S3.PREFIX_OBJECT + (fileName == null ? "backup" : fileName.toString()) + S3.SUFFIX;
        Path tmp = tempDir().resolve("malkkeum-" + ProcessHandle.current().pid() + ".enc");
        byte[] key = Mkb1.fileKey(dataKey);
        try {
            try (InputStream src = new BufferedInputStream(Files.newInputStream(file));
                 OutputStream dst = new BufferedOutputStream(Files.newOutputStream(tmp))) {
                Mkb1.encrypt(key, src, dst);
            } catch (IOException e) {
                throw S3.Fail.io(e);
            }
            S3.uploadAndPrune(s3, name, tmp);
        } finally {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // a leftover temp file is overwritten by the next run of this pid
            }
        }
    }

    /** The cron job's second step. Local status is recorded first, so a failing offsite target never hides a good local dump. */
    int upload(String file) {
        Path path = Path.of(file);
        long size;
        try {
            size = Files.size(path);
        } catch (IOException | RuntimeException e) {
            err.println("backup file not found: " + file);
            return 1;
        }
        Opened o;
        try {
            o = open();
        } catch (RuntimeException e) {
            err.println("database: " + e.getMessage());
            return 1;
        }
        String name = path.getFileName() == null ? file : path.getFileName().toString();
        // The photo tar is recorded under its own key: its failure must not be overwritten by the database upload.
        boolean photos = offsiteIntegration(name).equals(Ops.PHOTOS_INTEGRATION);
        Object prior;
        try {
            prior = Ops.backupStatus(o.db());
        } catch (RuntimeException e) {
            err.println("status: " + e.getMessage());
            return 1;
        }
        Instant now = Instant.now();
        boolean unset = o.integ().backup().isEmpty();
        Map<String, Object> status = new TreeMap<>();
        status.put("at", now.toString());
        status.put("file", name);
        status.put("size_bytes", size);
        status.put("offsite", null);
        status.put("offsite_unset_since", Ops.offsiteUnsetSince(prior, unset, now));
        if (!photos) {
            try {
                storeStatus(o.db(), status);
            } catch (RuntimeException e) {
                err.println("status: " + e.getMessage());
                return 1;
            }
        }
        if (unset) {
            out.println("offsite backup not set up (console: 설정 > 백업)");
            return 0;
        }
        String code = null;
        String reason = null;
        try {
            offsite(o.integ().backup().get(), cfg.dataKey(), path);
        } catch (S3.Fail e) {
            code = e.code();
            reason = e.getMessage();
        } catch (RuntimeException | Error e) {
            // Anything else still reaches the ops record and the status, so the offsite alert fires.
            code = "backup_failed";
            reason = "unexpected " + e.getClass().getSimpleName();
        }
        try {
            Ops.writeOutcome(o.db(), offsiteIntegration(name), code);
        } catch (RuntimeException e) {
            err.println("ops record: " + e.getMessage());
        }
        if (!photos) {
            Map<String, Object> offsite = new TreeMap<>();
            offsite.put("ok", code == null);
            offsite.put("at", Instant.now().toString());
            offsite.put("error", code);
            status.put("offsite", offsite);
            try {
                storeStatus(o.db(), status);
            } catch (RuntimeException e) {
                err.println("status: " + e.getMessage());
            }
        }
        if (code == null) {
            out.println("offsite backup uploaded: " + name);
            return 0;
        }
        err.println("offsite backup failed: " + name + ": " + reason);
        return 1;
    }

    /** Path::with_extension: the final component's extension (after its last dot, a leading dot excepted) replaced. */
    static Path withExtension(Path p, String ext) {
        Path name = p.getFileName();
        if (name == null) return p;
        String n = name.toString();
        int dot = n.lastIndexOf('.');
        String stem = dot <= 0 ? n : n.substring(0, dot);
        return p.resolveSibling(stem + "." + ext);
    }

    /**
     * Download and decrypt one offsite backup. The plaintext goes to {@code <out>.part} and replaces {@code out} only once
     * it is complete, so a failed fetch never removes a file already at that path (Rust deletes it: a deliberate difference).
     */
    int fetch(String name, String outPath) {
        Opened o;
        try {
            o = open();
        } catch (RuntimeException e) {
            err.println("database unavailable");
            return 1;
        }
        if (o.integ().backup().isEmpty()) {
            err.println("offsite backup is not set up");
            return 1;
        }
        return fetchFrom(o.integ().backup().get(), cfg.dataKey(), name, outPath, out, err);
    }

    /** The download and decrypt of {@link #fetch} once the target is known. */
    static int fetchFrom(S3Config s3, byte[] dataKey, String name, String outPath, PrintStream out, PrintStream err) {
        String object = name.startsWith(S3.PREFIX_OBJECT) ? name : S3.PREFIX_OBJECT + name;
        Path target = Path.of(outPath);
        Path cipher = withExtension(target, "enc.part");
        S3.Fail failure = null;
        try {
            S3.getFile(s3, object, cipher);
            convert(Mkb1.fileKey(dataKey), cipher, target, false);
        } catch (S3.Fail e) {
            failure = e;
        }
        deleteQuietly(cipher);
        if (failure == null) {
            out.println("restored file written: " + target);
            return 0;
        }
        err.println("fetch failed: " + failure.getMessage());
        return 1;
    }

    private static void deleteQuietly(Path p) {
        try {
            Files.deleteIfExists(p);
        } catch (IOException ignored) {
            // nothing left to clean up that matters for the exit code
        }
    }

    /** The offsite encryption without the upload. Output appears only once it is complete. */
    int convertCmd(String input, String output, boolean seal) {
        try {
            convert(Mkb1.fileKey(cfg.dataKey()), Path.of(input), Path.of(output), seal);
            out.println((seal ? "sealed" : "opened") + ": " + output);
            return 0;
        } catch (S3.Fail e) {
            err.println((seal ? "seal" : "open") + " failed: " + e.getMessage());
            return 1;
        }
    }

    /** Writes to {@code <output>.part} and renames it into place, so a failure never leaves a partial file under the final name. */
    static void convert(byte[] key, Path input, Path output, boolean seal) throws S3.Fail {
        Path part = Path.of(output + ".part");
        try {
            convertTo(key, input, part, seal);
            try {
                Files.move(part, output, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                throw S3.Fail.io(e);
            }
        } catch (S3.Fail e) {
            deleteQuietly(part);
            throw e;
        }
    }

    private static void convertTo(byte[] key, Path input, Path output, boolean seal) throws S3.Fail {
        try (InputStream src = new BufferedInputStream(Files.newInputStream(input), BUF);
             OutputStream dst = new BufferedOutputStream(Files.newOutputStream(output), BUF)) {
            if (seal) {
                Mkb1.encrypt(key, src, dst);
            } else {
                try {
                    Mkb1.decrypt(key, src, dst);
                } catch (IOException e) {
                    throw S3.Fail.of(S3.Fail.Kind.CORRUPT);
                }
            }
        } catch (IOException e) {
            throw S3.Fail.io(e);
        }
    }

    /** str::trim_start_matches: every leading repeat of the prefix. */
    static String trimPrefix(String s, String prefix) {
        String out = s;
        while (!prefix.isEmpty() && out.startsWith(prefix)) out = out.substring(prefix.length());
        return out;
    }

    /** Object names with their KST time, oldest first. */
    int list() {
        Opened o;
        try {
            o = open();
        } catch (RuntimeException e) {
            err.println("database unavailable");
            return 1;
        }
        if (o.integ().backup().isEmpty()) {
            err.println("offsite backup is not set up");
            return 1;
        }
        try {
            List<S3.Listed> objects = new ArrayList<>(S3.listObjects(o.integ().backup().get()));
            objects.sort(Comparator.comparing(S3.Listed::at));
            for (S3.Listed l : objects) out.println(trimPrefix(l.key(), S3.PREFIX_OBJECT) + "  " + KST_MINUTE.format(l.at()));
            return 0;
        } catch (S3.Fail e) {
            err.println("list failed: " + e.getMessage());
            return 1;
        }
    }
}
