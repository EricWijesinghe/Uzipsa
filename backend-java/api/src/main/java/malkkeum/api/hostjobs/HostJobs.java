package malkkeum.api.hostjobs;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.routes.Domains;
import malkkeum.api.security.Codec;

/**
 * Server jobs an owner queues from the console: the kinds the server agent runs, their argument rules, the job file
 * format {@code deploy/agent.sh} reads from the inbox, and the agent's status files read back. rust: host_jobs.rs,
 * host_status.rs.
 */
public final class HostJobs {
    private static final List<String> DAYS = List.of("daily", "mon", "tue", "wed", "thu", "fri", "sat", "sun");
    private static final int MAX_READ_BYTES = 64 * 1024;
    private static final int MAX_FIELD_CHARS = 4096;
    private static final List<String> STATES = List.of("queued", "awaiting_approval", "running", "ok", "failed", "rolled_back", "rejected", "cancelled");

    private HostJobs() {}

    /** Kinds the server agent runs today. Anything else is refused before a job file is written. */
    public enum Kind {
        STATUS_REFRESH("status-refresh", "상태 새로고침"),
        BACKUP_NOW("backup-now", "지금 백업"),
        UPDATE("update", "업데이트"),
        UPDATE_SKIP("update-skip", "업데이트 건너뛰기"),
        CHANNEL("channel", "업데이트 채널 변경"),
        RESTART("restart", "서버 재시작"),
        SCHEDULE("schedule", "자동 작업 일정 변경"),
        DOMAIN_CHECK("domain-check", "도메인 확인"),
        DOMAIN_SET("domain-set", "도메인 바꾸기"),
        /** WORK_HOST, the console and staff host ({@code off} clears it); `dahae workhost`. */
        WORKHOST_SET("workhost-set", "직원용 주소 정하기"),
        /** EDGE_SPLIT: {@code console}, {@code all} or {@code off}; `dahae edge` checks the work host first. */
        EDGE_SPLIT("edge-split", "직원용 주소 분리"),
        /** DEV_HOST, the developer console's own host ({@code off} clears it); `dahae devhost` (tailnet only from here). */
        DEVHOST_SET("devhost-set", "개발자 주소 정하기"),
        HEARTBEAT("heartbeat", "외부 가동 확인 주소 변경"),
        ROLLBACK("rollback", "이전 버전으로 되돌리기"),
        /** DATA_KEY and JWT_SECRET sealed with the owner's passphrase ({@code arg}, hex), handed out once through output. */
        KEYS_BACKUP("keys-backup", "비밀 키 사본 내려받기"),
        /** Queued by the server when the owner says the sealed copy is kept, never by a client. */
        KEYS_CONFIRM("keys-confirm", "비밀 키 사본 보관 확인"),
        /**
         * Old-system data import (PLAN-final §9): {@code brain|cleanus|counselor} starts a throwaway MySQL container from
         * that source's uploaded dump and publishes its connection (with a fresh password) to {@code out/<token>}, read
         * only by the import routes; {@code stop} removes every import container.
         */
        IMPORT("import", "옛 시스템 자료 가져오기");

        private final String wire;
        private final String label;

        Kind(String wire, String label) {
            this.wire = wire;
            this.label = label;
        }

        public String wire() { return wire; }

        /** Plain Korean name for owner texts. */
        public String label() { return label; }

        /** Kinds a client may ask for (keys-confirm is the server's own). */
        public static Optional<Kind> parse(String name) {
            for (Kind k : values()) if (k != KEYS_CONFIRM && k.wire.equals(name)) return Optional.of(k);
            return Optional.empty();
        }

        /** Owner kinds need the owner with a step-up; the status refresh and DNS check need only an admin. */
        public boolean needsOwner() { return this != STATUS_REFRESH && this != DOMAIN_CHECK; }

        /** The argument is a secret (the key copy's passphrase): job file only, never the database. */
        public boolean secretArg() { return this == KEYS_BACKUP; }
    }

    public record JobSpec(Kind kind, String arg) {}

    /** A refused kind or argument, with the stable error code for the response. */
    public static final class Invalid extends Exception {
        private static final long serialVersionUID = 1L;

        public Invalid(String code) { super(code, null, false, false); }

        public String code() { return getMessage(); }
    }

    /** Checks a kind and its argument the way the agent does. */
    public static JobSpec validate(String kind, String arg) throws Invalid {
        Kind k = Kind.parse(kind).orElseThrow(() -> new Invalid("unknown_job_kind"));
        boolean ok = switch (k) {
            case STATUS_REFRESH, BACKUP_NOW, UPDATE, UPDATE_SKIP, ROLLBACK, KEYS_CONFIRM -> arg.isEmpty();
            case KEYS_BACKUP -> validPassphraseHex(arg);
            case IMPORT -> List.of("brain", "cleanus", "counselor", "stop").contains(arg);
            case CHANNEL -> arg.equals("stable") || arg.equals("beta");
            case RESTART -> List.of("api", "web", "db", "all").contains(arg);
            case SCHEDULE -> validSchedule(arg);
            case DOMAIN_CHECK, DOMAIN_SET -> Domains.validDomain(arg);
            case HEARTBEAT -> arg.equals("off") || validHeartbeatUrl(arg);
            case WORKHOST_SET, DEVHOST_SET -> arg.equals("off") || Domains.validDomain(arg);
            case EDGE_SPLIT -> List.of("off", "console", "all").contains(arg);
        };
        if (!ok) throw new Invalid("invalid_job_arg");
        return new JobSpec(k, arg);
    }

    /** The agent's KEYS_PASS_HEX_RE: 12 to 256 bytes of passphrase as lowercase hex. */
    static boolean validPassphraseHex(String arg) {
        return arg.length() % 2 == 0 && arg.length() >= 24 && arg.length() <= 512
                && arg.chars().allMatch(c -> (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'));
    }

    /** {@code off}, or {@code daily} or a weekday and a 24-hour time such as {@code mon@04:00} or {@code daily@04:00}. */
    static boolean validSchedule(String arg) {
        if (arg.equals("off")) return true;
        int at = arg.indexOf('@');
        if (at < 0) return false;
        String day = arg.substring(0, at);
        String time = arg.substring(at + 1);
        int colon = time.indexOf(':');
        if (colon < 0) return false;
        int h = twoDigits(time.substring(0, colon));
        int m = twoDigits(time.substring(colon + 1));
        return DAYS.contains(day) && h >= 0 && h <= 23 && m >= 0 && m <= 59;
    }

    /** The agent's HB_URL_RE: {@code https://host[:port][/path]} with no {@code &}, {@code =}, quotes or spaces. */
    static boolean validHeartbeatUrl(String url) {
        if (!url.startsWith("https://")) return false;
        String rest = url.substring("https://".length());
        int slash = rest.indexOf('/');
        String authority = slash < 0 ? rest : rest.substring(0, slash);
        String path = slash < 0 ? "" : rest.substring(slash);
        int colon = authority.indexOf(':');
        String host = colon < 0 ? authority : authority.substring(0, colon);
        String port = colon < 0 ? null : authority.substring(colon + 1);
        boolean hostOk = !host.isEmpty() && host.chars().allMatch(c -> asciiAlnum(c) || c == '.' || c == '-');
        boolean portOk = port == null || (port.length() >= 1 && port.length() <= 5 && port.chars().allMatch(c -> c >= '0' && c <= '9'));
        // No '=': the agent's job_parse refuses it in any value, so the job would fail after the owner gate.
        boolean pathOk = path.chars().allMatch(c -> asciiAlnum(c) || "._~%/:@+?-".indexOf(c) >= 0);
        return hostOk && portOk && pathOk;
    }

    private static boolean asciiAlnum(int c) { return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z'); }

    /** Two ASCII digits as a number, else -1. */
    private static int twoDigits(String s) {
        if (s.length() != 2 || !s.chars().allMatch(c -> c >= '0' && c <= '9')) return -1;
        return Integer.parseInt(s);
    }

    /** A fresh 128-bit public progress token, as 32 lowercase hex digits (the agent's token format). */
    public static String newProgressToken() { return Codec.hex(Codec.random(16)); }

    /** The job file the agent reads: {@code id}, {@code kind}, optional {@code arg}, {@code token}, one per line. */
    public static String jobFile(UUID id, JobSpec spec, String token) {
        String arg = spec.arg().isEmpty() ? "" : "arg=" + spec.arg() + "\n";
        return "id=" + id + "\nkind=" + spec.kind().wire() + "\n" + arg + "token=" + token + "\n";
    }

    /** One job's live state as the agent wrote it. */
    public record HostStatus(String state, String step) {}

    /** {@code status/<id>.json}: null when there is no file; a file that does not read as UTF-8 text is unknown. */
    public static HostStatus readStatus(Path dir, UUID id) {
        Path path = dir.resolve("status").resolve(id + ".json");
        byte[] bytes;
        try (InputStream in = Files.newInputStream(path)) {
            bytes = in.readNBytes(MAX_READ_BYTES);
        } catch (IOException e) {
            // rust: File::open failing is None; a failed read after opening (a directory, say) is unknown.
            return Files.exists(path) ? unknown() : null;
        }
        try {
            return parseStatus(StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString());
        } catch (CharacterCodingException e) {
            return unknown();
        }
    }

    public static HostStatus parseStatus(String text) {
        Object v;
        try {
            v = SerdeJson.parse(text);
        } catch (IllegalArgumentException e) {
            return unknown();
        }
        if (!(v instanceof Map<?, ?> m) || !(m.get("state") instanceof String state) || !STATES.contains(state)) return unknown();
        return new HostStatus(state, m.get("step") instanceof String s ? capChars(s, MAX_FIELD_CHARS) : null);
    }

    private static HostStatus unknown() { return new HostStatus("unknown", null); }

    /** The first {@code max} Unicode scalar values of {@code s} (rust: chars().take(max)). */
    public static String capChars(String s, int max) {
        int end = s.offsetByCodePoints(0, Math.min(max, s.codePointCount(0, s.length())));
        return s.substring(0, end);
    }
}
