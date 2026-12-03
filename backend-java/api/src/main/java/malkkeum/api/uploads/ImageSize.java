package malkkeum.api.uploads;

import java.util.Arrays;

/**
 * Width and height read from a JPEG, PNG or WebP header (no pixel is decoded), as the photo shows: a JPEG whose EXIF
 * orientation turns it a quarter turn comes back with the sides swapped. Null when the header is not readable.
 */
public final class ImageSize {
    public record Size(int width, int height) {}

    private ImageSize() {}

    public static Size of(String ext, byte[] b) {
        return switch (ext) {
            case "png" -> png(b);
            case "jpg" -> jpeg(b);
            case "webp" -> webp(b);
            default -> null;
        };
    }

    /** True when both photos have the same shape, within {@code tolerance} (0.02 = 2 %). */
    public static boolean sameAspect(Size a, Size b, double tolerance) {
        double ra = (double) a.width() / a.height();
        double rb = (double) b.width() / b.height();
        return Math.abs(ra - rb) <= ra * tolerance;
    }

    private static int u8(byte[] b, int i) { return b[i] & 0xFF; }

    private static int be16(byte[] b, int i) { return (u8(b, i) << 8) | u8(b, i + 1); }

    private static int le16(byte[] b, int i) { return u8(b, i) | (u8(b, i + 1) << 8); }

    private static int le24(byte[] b, int i) { return le16(b, i) | (u8(b, i + 2) << 16); }

    private static Size sized(long w, long h) { return w > 0 && h > 0 && w <= Integer.MAX_VALUE && h <= Integer.MAX_VALUE ? new Size((int) w, (int) h) : null; }

    static Size png(byte[] b) {
        if (b.length < 24 || !Arrays.equals(b, 0, 8, ImageMeta.PNG_SIG, 0, 8) || b[12] != 'I' || b[13] != 'H' || b[14] != 'D' || b[15] != 'R') return null;
        long w = ((long) u8(b, 16) << 24) | (u8(b, 17) << 16) | (u8(b, 18) << 8) | u8(b, 19);
        long h = ((long) u8(b, 20) << 24) | (u8(b, 21) << 16) | (u8(b, 22) << 8) | u8(b, 23);
        return sized(w, h);
    }

    /** The first SOF frame header; an EXIF orientation of 5..8 (a quarter turn) swaps the sides. */
    static Size jpeg(byte[] b) {
        if (b.length < 4 || u8(b, 0) != 0xFF || u8(b, 1) != 0xD8) return null;
        Integer orientation = null;
        int pos = 2;
        while (pos + 4 <= b.length && u8(b, pos) == 0xFF) {
            int marker = u8(b, pos + 1);
            if (marker == 0xFF) { pos++; continue; }
            int len = be16(b, pos + 2);
            if (len < 2 || pos + 2 + len > b.length) return null;
            int body = pos + 4;
            if (marker == 0xE1 && orientation == null && len >= 8 && Arrays.equals(b, body, body + 6, ImageMeta.EXIF_ID, 0, 6)) {
                orientation = ImageMeta.exifOrientation(Arrays.copyOfRange(b, body + 6, pos + 2 + len));
            }
            boolean sof = marker >= 0xC0 && marker <= 0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC;
            if (sof) {
                if (len < 7) return null;
                int h = be16(b, body + 1);
                int w = be16(b, body + 3);
                return orientation != null && orientation >= 5 ? sized(h, w) : sized(w, h);
            }
            if (marker == 0xDA || marker == 0xD9) return null; // scan data before any frame header
            pos += 2 + len;
        }
        return null;
    }

    static Size webp(byte[] b) {
        if (b.length < 30 || b[0] != 'R' || b[1] != 'I' || b[2] != 'F' || b[3] != 'F' || b[8] != 'W' || b[9] != 'E' || b[10] != 'B' || b[11] != 'P') return null;
        String kind = new String(b, 12, 4, java.nio.charset.StandardCharsets.ISO_8859_1);
        return switch (kind) {
            // Lossy: frame tag (3), start code 9d 01 2a, then 14-bit width and height.
            case "VP8 " -> u8(b, 23) == 0x9D && u8(b, 24) == 0x01 && u8(b, 25) == 0x2A ? sized(le16(b, 26) & 0x3FFF, le16(b, 28) & 0x3FFF) : null;
            // Lossless: signature 0x2f, then width-1 and height-1 in 14 bits each.
            case "VP8L" -> {
                if (u8(b, 20) != 0x2F) yield null;
                long bits = u8(b, 21) | (u8(b, 22) << 8) | (u8(b, 23) << 16) | ((long) u8(b, 24) << 24);
                yield sized((bits & 0x3FFF) + 1, ((bits >> 14) & 0x3FFF) + 1);
            }
            // Extended: canvas width-1 and height-1, 24 bits each.
            case "VP8X" -> sized(le24(b, 24) + 1L, le24(b, 27) + 1L);
            default -> null;
        };
    }
}
