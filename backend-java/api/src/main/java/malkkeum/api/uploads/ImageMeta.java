package malkkeum.api.uploads;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/**
 * Removes metadata (EXIF with GPS, XMP, comments, text chunks) from uploaded photos by rewriting the container; pixels
 * are never decoded. A JPEG keeps a one-tag EXIF with its orientation so the photo still shows upright. Empty when the
 * bytes are not a well-formed container of that kind (or HEIC, which cannot be rewritten). rust: image_meta.rs.
 */
public final class ImageMeta {
    private static final int MARKER_SOS = 0xDA;
    private static final int MARKER_EOI = 0xD9;
    private static final int MARKER_APP1 = 0xE1;
    private static final int MARKER_APP2 = 0xE2;
    private static final int MARKER_APP0 = 0xE0;
    private static final int MARKER_APP14 = 0xEE;
    private static final int MARKER_COM = 0xFE;
    static final byte[] ICC_ID = "ICC_PROFILE\0".getBytes(StandardCharsets.ISO_8859_1);
    static final byte[] EXIF_ID = "Exif\0\0".getBytes(StandardCharsets.ISO_8859_1);
    static final int TAG_ORIENTATION = 0x0112;
    static final byte[] PNG_SIG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
    private static final List<String> PNG_DROP = List.of("eXIf", "tEXt", "zTXt", "iTXt", "tIME");
    static final int WEBP_FLAG_EXIF_XMP = 0x0C;

    private ImageMeta() {}

    public static Optional<byte[]> strip(String ext, byte[] bytes) {
        return Optional.ofNullable(switch (ext) {
            case "jpg" -> stripJpeg(bytes);
            case "png" -> stripPng(bytes);
            case "webp" -> stripWebp(bytes);
            default -> null;
        });
    }

    private static int u8(byte[] b, int i) { return b[i] & 0xFF; }

    private static boolean startsWith(byte[] b, int at, byte[] prefix) {
        return at >= 0 && b.length - at >= prefix.length && Arrays.equals(b, at, at + prefix.length, prefix, 0, prefix.length);
    }

    static byte[] stripJpeg(byte[] src) {
        if (src.length < 2 || u8(src, 0) != 0xFF || u8(src, 1) != 0xD8) return null;
        ByteArrayOutputStream out = new ByteArrayOutputStream(src.length);
        out.write(0xFF);
        out.write(0xD8);
        Integer orientation = null;
        int pos = 2;
        while (true) {
            if (pos >= src.length || u8(src, pos) != 0xFF) return null;
            if (pos + 1 >= src.length) return null;
            int marker = u8(src, pos + 1);
            if (marker == 0xFF) {
                pos += 1; // fill byte
                continue;
            }
            if (marker == MARKER_EOI) return null; // no scan data
            if (pos + 3 >= src.length) return null;
            int len = (u8(src, pos + 2) << 8) | u8(src, pos + 3);
            if (len < 2 || (long) pos + 2 + len > src.length) return null;
            int bodyAt = pos + 4;
            boolean keep;
            if (marker == MARKER_APP1) {
                if (orientation == null && startsWith(src, bodyAt, EXIF_ID) && bodyAt + EXIF_ID.length <= pos + 2 + len) {
                    orientation = exifOrientation(Arrays.copyOfRange(src, bodyAt + EXIF_ID.length, pos + 2 + len));
                }
                keep = false;
            } else if (marker == MARKER_APP2) {
                keep = startsWith(Arrays.copyOfRange(src, bodyAt, pos + 2 + len), 0, ICC_ID);
            } else if (marker == MARKER_APP0 || marker == MARKER_APP14) {
                keep = true;
            } else {
                keep = !((marker >= 0xE3 && marker <= 0xED) || marker == 0xEF || marker == MARKER_COM);
            }
            if (keep) out.write(src, pos, 2 + len);
            pos += 2 + len;
            if (marker == MARKER_SOS) {
                out.write(src, pos, src.length - pos);
                break;
            }
        }
        byte[] stripped = out.toByteArray();
        if (orientation == null || orientation <= 1) return stripped;
        byte[] block = orientationBlock(orientation);
        byte[] res = new byte[stripped.length + block.length];
        System.arraycopy(stripped, 0, res, 0, 2);
        System.arraycopy(block, 0, res, 2, block.length);
        System.arraycopy(stripped, 2, res, 2 + block.length, stripped.length - 2);
        return res;
    }

    /** The orientation tag (1..=8) of the first IFD, or null. */
    static Integer exifOrientation(byte[] tiff) {
        if (tiff.length < 2) return null;
        boolean little;
        if (tiff[0] == 'I' && tiff[1] == 'I') little = true;
        else if (tiff[0] == 'M' && tiff[1] == 'M') little = false;
        else return null;
        Long ifd = u32at(tiff, 4, little);
        Integer count = ifd == null || ifd > Integer.MAX_VALUE ? null : u16at(tiff, ifd.intValue(), little);
        if (count == null) return null;
        for (int i = 0; i < count; i++) {
            long entry = ifd + 2 + (long) i * 12;
            if (entry > Integer.MAX_VALUE - 10) return null;
            Integer tag = u16at(tiff, (int) entry, little);
            if (tag == null) return null;
            if (tag != TAG_ORIENTATION) continue;
            Integer o = u16at(tiff, (int) entry + 8, little);
            if (o != null && o >= 1 && o <= 8) return o;
        }
        return null;
    }

    private static Integer u16at(byte[] b, int o, boolean little) {
        if (o < 0 || o + 1 >= b.length) return null;
        return little ? (u8(b, o) | (u8(b, o + 1) << 8)) : ((u8(b, o) << 8) | u8(b, o + 1));
    }

    private static Long u32at(byte[] b, int o, boolean little) {
        if (o < 0 || o + 3 >= b.length) return null;
        long v = 0;
        for (int i = 0; i < 4; i++) v |= (long) u8(b, o + (little ? i : 3 - i)) << (8 * i);
        return v;
    }

    /** APP1 segment with a big-endian EXIF holding only the orientation. */
    static byte[] orientationBlock(int orientation) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.writeBytes(new byte[] {(byte) 0xFF, (byte) MARKER_APP1, 0x00, 0x22});
        b.writeBytes(EXIF_ID);
        b.writeBytes(new byte[] {'M', 'M', 0x00, 0x2A, 0x00, 0x00, 0x00, 0x08, 0x00, 0x01});
        b.writeBytes(new byte[] {(byte) (TAG_ORIENTATION >> 8), (byte) TAG_ORIENTATION});
        b.writeBytes(new byte[] {0x00, 0x03, 0x00, 0x00, 0x00, 0x01});
        b.writeBytes(new byte[] {(byte) (orientation >> 8), (byte) orientation});
        b.writeBytes(new byte[6]);
        return b.toByteArray();
    }

    static byte[] stripPng(byte[] src) {
        if (!startsWith(src, 0, PNG_SIG)) return null;
        ByteArrayOutputStream out = new ByteArrayOutputStream(src.length);
        out.writeBytes(PNG_SIG);
        boolean ended = false;
        int pos = PNG_SIG.length;
        while (pos < src.length) {
            if (src.length - pos < 8) return null;
            long len = ((long) u8(src, pos) << 24) | (u8(src, pos + 1) << 16) | (u8(src, pos + 2) << 8) | u8(src, pos + 3);
            String kind = new String(src, pos + 4, 4, StandardCharsets.ISO_8859_1);
            long total = len + 12;
            if (total > src.length - pos) return null;
            if (!PNG_DROP.contains(kind)) out.write(src, pos, (int) total);
            ended = kind.equals("IEND");
            pos += (int) total;
            if (ended) break;
        }
        return ended ? out.toByteArray() : null;
    }

    private static long le32(byte[] b, int o) { return u8(b, o) | (u8(b, o + 1) << 8) | (u8(b, o + 2) << 16) | ((long) u8(b, o + 3) << 24); }

    static byte[] stripWebp(byte[] src) {
        if (src.length < 12 || !new String(src, 0, 4, StandardCharsets.ISO_8859_1).equals("RIFF") || !new String(src, 8, 4, StandardCharsets.ISO_8859_1).equals("WEBP")) return null;
        long riffLen = le32(src, 4);
        if (riffLen + 8 > src.length || riffLen + 8 < 12) return null;
        int end = (int) (riffLen + 8);
        ByteArrayOutputStream out = new ByteArrayOutputStream(src.length);
        out.writeBytes("RIFF\0\0\0\0WEBP".getBytes(StandardCharsets.ISO_8859_1));
        int pos = 12;
        while (pos < end) {
            int rest = end - pos;
            if (rest < 8) return null;
            String kind = new String(src, pos, 4, StandardCharsets.ISO_8859_1);
            long len = le32(src, pos + 4);
            long padded = len + 8 + (len & 1);
            long total = padded > rest && rest == len + 8 ? len + 8 : padded;
            if (total > rest) return null;
            int t = (int) total;
            switch (kind) {
                case "EXIF", "XMP " -> { }
                case "VP8X" -> {
                    if (t <= 8) return null;
                    byte[] c = Arrays.copyOfRange(src, pos, pos + t);
                    c[8] &= (byte) ~WEBP_FLAG_EXIF_XMP;
                    out.writeBytes(c);
                }
                default -> out.write(src, pos, t);
            }
            pos += t;
        }
        byte[] res = out.toByteArray();
        long size = res.length - 8L;
        if (size > 0xFFFF_FFFFL) return null;
        for (int i = 0; i < 4; i++) res[4 + i] = (byte) (size >> (8 * i));
        return res;
    }
}
