package malkkeum.api.routes;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Sql;
import malkkeum.api.uploads.Uploads;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Icons of service groups and services: a key of the art the apps bundle ({@code svc_move}), or the office's own
 * picture. An own picture is a {@code /v1/uploads} file (magic bytes checked, metadata already stripped there) that
 * must be PNG or WebP, at most 512 KB, square and at least 192 px wide. SVG never passes: uploads refuse it.
 * Pictures in use are served without a signature (see {@link #inUse}), under their random name, so a new one shows at once.
 */
public final class ServiceIcons {
    static final int MAX_KEY_CHARS = 40;
    static final int MAX_BYTES = 512 * 1024;
    static final int MIN_SIDE = 192;
    private static final String FILES = "/files/";

    private ServiceIcons() {}

    /** A bundled art key: lowercase letters, digits and underscores, 1 to 40 characters. */
    static boolean isKey(String s) {
        return s.length() >= 1 && s.length() <= MAX_KEY_CHARS && s.chars().allMatch(c -> (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_');
    }

    /**
     * The form to store for an icon the console sent: a key as it is, or the {@code /files/<name>} path of the office's
     * own picture (the console sends the signed or public link it was shown). Refuses with a code the console explains.
     */
    static String stored(JdbcClient db, Config cfg, String value) {
        if (isKey(value)) return value;
        if (value.toLowerCase(Locale.ROOT).replaceFirst("[?#].*$", "").endsWith(".svg")) throw ApiError.badRequest("icon_wrong_type");
        List<String> ours = new ArrayList<>(Domains.formerBases);
        ours.addAll(cfg.allowedOrigins());
        Optional<String> own = Uploads.ownUpload(cfg.publicBaseUrl(), ours, value);
        if (own.isEmpty() || !Uploads.ownedByStaff(db, List.of(own.get()))) throw ApiError.badRequest("icon_unknown");
        String name = own.get().substring(FILES.length());
        check(name, read(cfg.uploadDir().resolve(name)));
        return own.get();
    }

    private static byte[] read(Path file) {
        try {
            // Size first: a 10 MB photo is refused without being read.
            if (Files.size(file) > MAX_BYTES) throw ApiError.badRequest("icon_too_big");
            return Files.readAllBytes(file);
        } catch (IOException e) {
            throw ApiError.badRequest("icon_unknown");
        }
    }

    /** Type, size and shape of a picture's bytes; {@code name} gives the stored extension. */
    static void check(String name, byte[] bytes) {
        boolean typed = name.endsWith(".png") || name.endsWith(".webp");
        int[] wh = typed ? dimensions(bytes) : null;
        if (wh == null) throw ApiError.badRequest("icon_wrong_type");
        if (bytes.length > MAX_BYTES) throw ApiError.badRequest("icon_too_big");
        if (wh[0] != wh[1]) throw ApiError.badRequest("icon_not_square");
        if (wh[0] < MIN_SIDE) throw ApiError.badRequest("icon_too_small");
    }

    private static int u8(byte[] b, int i) { return b[i] & 0xFF; }

    private static boolean ascii(byte[] b, int at, String s) {
        if (b.length < at + s.length()) return false;
        for (int i = 0; i < s.length(); i++) if (b[at + i] != s.charAt(i)) return false;
        return true;
    }

    /** Width and height from a PNG IHDR or a WebP VP8/VP8L/VP8X header, or null when the bytes are neither. */
    static int[] dimensions(byte[] b) {
        if (b.length >= 24 && u8(b, 0) == 0x89 && ascii(b, 1, "PNG") && ascii(b, 12, "IHDR")) {
            return new int[] {be32(b, 16), be32(b, 20)};
        }
        if (b.length < 30 || !ascii(b, 0, "RIFF") || !ascii(b, 8, "WEBP")) return null;
        if (ascii(b, 12, "VP8X")) return new int[] {le24(b, 24) + 1, le24(b, 27) + 1};
        if (ascii(b, 12, "VP8 ") && u8(b, 23) == 0x9D && u8(b, 24) == 0x01 && u8(b, 25) == 0x2A) {
            return new int[] {(u8(b, 26) | u8(b, 27) << 8) & 0x3FFF, (u8(b, 28) | u8(b, 29) << 8) & 0x3FFF};
        }
        if (ascii(b, 12, "VP8L") && u8(b, 20) == 0x2F) {
            long bits = u8(b, 21) | u8(b, 22) << 8 | u8(b, 23) << 16 | (long) u8(b, 24) << 24;
            return new int[] {(int) (bits & 0x3FFF) + 1, (int) (bits >> 14 & 0x3FFF) + 1};
        }
        return null;
    }

    private static int be32(byte[] b, int o) {
        long v = (long) u8(b, o) << 24 | u8(b, o + 1) << 16 | u8(b, o + 2) << 8 | u8(b, o + 3);
        return v > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) v;
    }

    private static int le24(byte[] b, int o) { return u8(b, o) | u8(b, o + 1) << 8 | u8(b, o + 2) << 16; }

    /** Whether {@code /files/<name>} is the icon of a group or a service right now: only those are public. */
    static boolean inUse(JdbcClient db, String name) {
        String path = FILES + name;
        return Sql.on(db, "SELECT EXISTS (SELECT 1 FROM service_groups WHERE icon = $1) OR EXISTS (SELECT 1 FROM services WHERE content->>'icon' = $1)", path)
                .query(Boolean.class).single();
    }
}
