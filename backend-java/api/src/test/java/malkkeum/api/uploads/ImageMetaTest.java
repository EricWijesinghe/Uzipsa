package malkkeum.api.uploads;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** rust: image_meta.rs tests. */
class ImageMetaTest {
    static byte[] b(String s) { return s.getBytes(StandardCharsets.ISO_8859_1); }

    static byte[] segment(int marker, byte[] body) {
        ByteArrayOutputStream s = new ByteArrayOutputStream();
        s.write(0xFF);
        s.write(marker);
        int len = body.length + 2;
        s.write(len >> 8);
        s.write(len);
        s.writeBytes(body);
        return s.toByteArray();
    }

    private static byte[] exifWith(int orientation) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.writeBytes(ImageMeta.EXIF_ID);
        b.writeBytes(new byte[] {'I', 'I', 0x2A, 0, 8, 0, 0, 0, 1, 0});
        b.write(ImageMeta.TAG_ORIENTATION & 0xFF);
        b.write(ImageMeta.TAG_ORIENTATION >> 8);
        b.writeBytes(new byte[] {3, 0, 1, 0, 0, 0});
        b.write(orientation & 0xFF);
        b.write(orientation >> 8);
        b.writeBytes(new byte[6]);
        b.writeBytes(b("GPSLatitude37.5"));
        return b.toByteArray();
    }

    private static final byte[] SCAN_TAIL = {0x12, 0x34, (byte) 0xFF, 0x00, 0x56, (byte) 0xFF, (byte) 0xD9};

    private static byte[] jpeg(byte[] app1) {
        ByteArrayOutputStream j = new ByteArrayOutputStream();
        j.writeBytes(new byte[] {(byte) 0xFF, (byte) 0xD8});
        j.writeBytes(segment(0xE0, new byte[] {'J', 'F', 'I', 'F', 0, 1, 1, 0, 0, 1, 0, 1, 0, 0}));
        if (app1 != null) j.writeBytes(segment(0xE1, app1));
        j.writeBytes(segment(0xFE, b("made by phone")));
        j.writeBytes(segment(0xDB, new byte[65]));
        j.writeBytes(segment(0xDA, new byte[] {1, 1, 0, 0, 63, 0}));
        j.writeBytes(SCAN_TAIL);
        return j.toByteArray();
    }

    static boolean has(byte[] hay, byte[] needle) {
        for (int i = 0; i + needle.length <= hay.length; i++) if (Arrays.equals(hay, i, i + needle.length, needle, 0, needle.length)) return true;
        return false;
    }

    @Test
    void jpegLosesGpsAndCommentButKeepsPixels() {
        byte[] out = ImageMeta.strip("jpg", jpeg(exifWith(1))).orElseThrow();
        assertFalse(has(out, b("GPSLatitude")) || has(out, b("made by phone")) || has(out, ImageMeta.EXIF_ID));
        assertArrayEquals(SCAN_TAIL, Arrays.copyOfRange(out, out.length - SCAN_TAIL.length, out.length), "scan data untouched");
        assertTrue(has(out, b("JFIF")));
    }

    @Test
    void jpegKeepsOnlyTheOrientation() {
        byte[] out = ImageMeta.strip("jpg", jpeg(exifWith(6))).orElseThrow();
        assertFalse(has(out, b("GPSLatitude")));
        assertEquals(0xFF, out[2] & 0xFF);
        assertEquals(0xE1, out[3] & 0xFF);
        assertEquals(6, ImageMeta.exifOrientation(Arrays.copyOfRange(out, 12, out.length)), "orientation survives");
        assertArrayEquals(out, ImageMeta.strip("jpg", out).orElseThrow());
    }

    @Test
    void malformedJpegIsRefused() {
        assertEquals(Optional.empty(), ImageMeta.strip("jpg", Arrays.copyOf(jpeg(null), 10)));
        assertEquals(Optional.empty(), ImageMeta.strip("jpg", new byte[] {0, 1}));
    }

    private static byte[] chunk(String kind, byte[] data) {
        ByteArrayOutputStream c = new ByteArrayOutputStream();
        int n = data.length;
        c.writeBytes(new byte[] {(byte) (n >> 24), (byte) (n >> 16), (byte) (n >> 8), (byte) n});
        c.writeBytes(b(kind));
        c.writeBytes(data);
        c.writeBytes(new byte[4]);
        return c.toByteArray();
    }

    @Test
    void pngDropsExifAndTextChunks() {
        ByteArrayOutputStream p = new ByteArrayOutputStream();
        p.writeBytes(ImageMeta.PNG_SIG);
        p.writeBytes(chunk("IHDR", new byte[13]));
        p.writeBytes(chunk("eXIf", b("GPSLatitude")));
        p.writeBytes(chunk("iTXt", b("XML:com.adobe.xmp")));
        p.writeBytes(chunk("IDAT", new byte[] {1, 2, 3}));
        p.writeBytes(chunk("IEND", new byte[0]));
        byte[] png = p.toByteArray();
        byte[] out = ImageMeta.strip("png", png).orElseThrow();
        assertFalse(has(out, b("GPSLatitude")) || has(out, b("adobe")));
        assertTrue(has(out, b("IDAT")) && has(out, b("IHDR")) && out.length < png.length);
        assertEquals(Optional.empty(), ImageMeta.strip("png", Arrays.copyOf(png, png.length - 5)), "truncated before IEND");
    }

    private static byte[] webpChunk(String kind, byte[] data) {
        ByteArrayOutputStream c = new ByteArrayOutputStream();
        c.writeBytes(b(kind));
        int n = data.length;
        c.writeBytes(new byte[] {(byte) n, (byte) (n >> 8), (byte) (n >> 16), (byte) (n >> 24)});
        c.writeBytes(data);
        if (n % 2 == 1) c.write(0);
        return c.toByteArray();
    }

    @Test
    void webpDropsExifAndXmpAndClearsFlags() {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.writeBytes(b("WEBP"));
        body.writeBytes(webpChunk("VP8X", new byte[] {0x2C, 0, 0, 0, 0, 0, 0, 0, 0, 0}));
        body.writeBytes(webpChunk("VP8 ", new byte[] {9, 9, 9}));
        body.writeBytes(webpChunk("EXIF", b("GPSLatitude")));
        body.writeBytes(webpChunk("XMP ", b("<x:xmpmeta/>")));
        byte[] bd = body.toByteArray();
        ByteArrayOutputStream w = new ByteArrayOutputStream();
        w.writeBytes(b("RIFF"));
        int n = bd.length;
        w.writeBytes(new byte[] {(byte) n, (byte) (n >> 8), (byte) (n >> 16), (byte) (n >> 24)});
        w.writeBytes(bd);
        byte[] out = ImageMeta.strip("webp", w.toByteArray()).orElseThrow();
        assertFalse(has(out, b("GPSLatitude")) || has(out, b("xmpmeta")));
        assertEquals(0, out[20] & ImageMeta.WEBP_FLAG_EXIF_XMP, "flags cleared");
        assertEquals(0x20, out[20] & 0x20, "ICC flag kept");
        long riff = (out[4] & 0xFF) | ((out[5] & 0xFF) << 8) | ((out[6] & 0xFF) << 16) | ((long) (out[7] & 0xFF) << 24);
        assertEquals(out.length, riff + 8, "RIFF size rewritten");
    }

    @Test
    void heicIsNotRewritable() { assertEquals(Optional.empty(), ImageMeta.strip("heic", new byte[] {0, 0, 0, 0x18, 'f', 't', 'y', 'p', 'h', 'e', 'i', 'c'})); }
}
