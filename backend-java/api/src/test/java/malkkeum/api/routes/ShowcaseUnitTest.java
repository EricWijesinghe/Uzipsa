package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import malkkeum.api.core.ApiError;
import malkkeum.api.uploads.ImageMeta;
import malkkeum.api.uploads.ImageSize;
import org.junit.jupiter.api.Test;

/** M14.4: photo sizes read from the headers, the slider's shape and caption rules, and GPS gone after the rewrite. */
class ShowcaseUnitTest {
    static final String GPS_MARK = "GPSLatitude37.5665N";

    /** A tiny baseline JPEG of the given size; {@code exif} adds an EXIF block holding a GPS marker (and orientation 6 when asked). */
    static byte[] jpeg(int w, int h, boolean exif, boolean quarterTurn, int padTo) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.writeBytes(new byte[] {(byte) 0xFF, (byte) 0xD8});
        if (exif) {
            ByteArrayOutputStream e = new ByteArrayOutputStream();
            e.writeBytes("Exif\0\0".getBytes(StandardCharsets.ISO_8859_1));
            // Big-endian TIFF, IFD0 at 8 with one entry: orientation (6 = a quarter turn) or 1.
            e.writeBytes(new byte[] {'M', 'M', 0, 0x2A, 0, 0, 0, 8, 0, 1, 0x01, 0x12, 0, 3, 0, 0, 0, 1, 0, (byte) (quarterTurn ? 6 : 1), 0, 0, 0, 0, 0, 0});
            e.writeBytes(GPS_MARK.getBytes(StandardCharsets.ISO_8859_1));
            int len = e.size() + 2;
            b.writeBytes(new byte[] {(byte) 0xFF, (byte) 0xE1, (byte) (len >> 8), (byte) len});
            b.writeBytes(e.toByteArray());
        }
        b.writeBytes(new byte[] {(byte) 0xFF, (byte) 0xC0, 0, 11, 8, (byte) (h >> 8), (byte) h, (byte) (w >> 8), (byte) w, 1, 1, 0x11, 0});
        b.writeBytes(new byte[] {(byte) 0xFF, (byte) 0xDA, 0, 8, 1, 1, 0, 0, 0x3F, 0, 0});
        while (b.size() < padTo - 2) b.write(0);
        b.writeBytes(new byte[] {(byte) 0xFF, (byte) 0xD9});
        return b.toByteArray();
    }

    static boolean contains(byte[] hay, String needle) { return new String(hay, StandardCharsets.ISO_8859_1).contains(needle); }

    @Test
    void readsJpegSizeAndTurnsItByOrientation() {
        assertEquals(new ImageSize.Size(1600, 900), ImageSize.of("jpg", jpeg(1600, 900, false, false, 0)));
        assertEquals(new ImageSize.Size(900, 1600), ImageSize.of("jpg", jpeg(1600, 900, true, true, 0)));
        assertNull(ImageSize.of("jpg", "not a photo".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void readsPngAndEveryWebpKind() {
        byte[] png = new byte[33];
        System.arraycopy(new byte[] {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13, 'I', 'H', 'D', 'R', 0, 0, 0x06, 0x40, 0, 0, 0x03, (byte) 0x84}, 0, png, 0, 24);
        assertEquals(new ImageSize.Size(1600, 900), ImageSize.of("png", png));

        assertEquals(new ImageSize.Size(1600, 900), ImageSize.of("webp", webp("VP8 ", new byte[] {0, 0, 0, (byte) 0x9D, 0x01, 0x2A, 0x40, 0x06, (byte) 0x84, 0x03})));
        // VP8L: 0x2f, then width-1 (1599) and height-1 (899) packed in 14 bits each, little-endian.
        long bits = 1599 | (899L << 14);
        assertEquals(new ImageSize.Size(1600, 900),
                ImageSize.of("webp", webp("VP8L", new byte[] {0x2F, (byte) bits, (byte) (bits >> 8), (byte) (bits >> 16), (byte) (bits >> 24)})));
        assertEquals(new ImageSize.Size(1600, 900),
                ImageSize.of("webp", webp("VP8X", new byte[] {0, 0, 0, 0, 0x3F, 0x06, 0, (byte) 0x83, 0x03, 0})));
        assertNull(ImageSize.of("webp", webp("ALPH", new byte[10])));
    }

    private static byte[] webp(String kind, byte[] payload) {
        byte[] b = new byte[40];
        System.arraycopy("RIFF".getBytes(StandardCharsets.ISO_8859_1), 0, b, 0, 4);
        System.arraycopy("WEBP".getBytes(StandardCharsets.ISO_8859_1), 0, b, 8, 4);
        System.arraycopy(kind.getBytes(StandardCharsets.ISO_8859_1), 0, b, 12, 4);
        System.arraycopy(payload, 0, b, 20, payload.length);
        return b;
    }

    @Test
    void beforeAndAfterMustHaveTheSameShape() {
        assertTrue(ImageSize.sameAspect(new ImageSize.Size(1600, 900), new ImageSize.Size(1920, 1080), ShowcaseRoutes.ASPECT_TOLERANCE));
        assertTrue(ImageSize.sameAspect(new ImageSize.Size(1600, 900), new ImageSize.Size(1600, 910), ShowcaseRoutes.ASPECT_TOLERANCE));
        assertFalse(ImageSize.sameAspect(new ImageSize.Size(1600, 900), new ImageSize.Size(1200, 900), ShowcaseRoutes.ASPECT_TOLERANCE));
        assertFalse(ImageSize.sameAspect(new ImageSize.Size(1600, 900), new ImageSize.Size(900, 1600), ShowcaseRoutes.ASPECT_TOLERANCE));
    }

    @Test
    void sizesOutsideTheLimitsAreRefused() {
        assertEquals("invalid_dimensions", assertThrows(ApiError.class, () -> ShowcaseRoutes.check(jpeg(400, 300, false, false, 0), "jpg")).code());
        assertEquals("invalid_dimensions", assertThrows(ApiError.class, () -> ShowcaseRoutes.check(jpeg(9000, 5000, false, false, 0), "jpg")).code());
        assertEquals("unsupported_image", assertThrows(ApiError.class, () -> ShowcaseRoutes.check(new byte[] {1, 2, 3}, "jpg")).code());
        assertEquals(new ImageSize.Size(1600, 900), ShowcaseRoutes.check(jpeg(1600, 900, false, false, 0), "jpg"));
    }

    @Test
    void captionsAreTrimmedAndCapped() {
        assertEquals("거실 전후", ShowcaseRoutes.caption("  거실 전후 "));
        assertEquals("", ShowcaseRoutes.caption(null));
        assertEquals("가".repeat(120), ShowcaseRoutes.caption("가".repeat(120)));
        assertEquals("invalid_caption", assertThrows(ApiError.class, () -> ShowcaseRoutes.caption("가".repeat(121))).code());
    }

    @Test
    void theRewriteDropsGpsAndKeepsTheSize() {
        byte[] withGps = jpeg(1600, 900, true, true, 0);
        byte[] clean = ImageMeta.strip("jpg", withGps).orElseThrow();
        assertTrue(contains(withGps, GPS_MARK));
        assertFalse(contains(clean, GPS_MARK));
        assertEquals(new ImageSize.Size(900, 1600), ImageSize.of("jpg", clean), "the orientation survives, so the photo still shows upright");
    }
}
