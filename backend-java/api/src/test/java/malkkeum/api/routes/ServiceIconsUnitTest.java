package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import malkkeum.api.core.ApiError;
import malkkeum.api.uploads.Uploads;
import org.junit.jupiter.api.Test;

/** M14.1: the office's own service icons: type, size and shape, and the public link they get. */
class ServiceIconsUnitTest {
    private static final String NAME = "0123456789abcdef0123456789abcdef";

    static byte[] png(int w, int h, int pad) {
        byte[] b = new byte[33 + pad];
        byte[] head = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13, 'I', 'H', 'D', 'R'};
        System.arraycopy(head, 0, b, 0, head.length);
        for (int i = 0; i < 4; i++) {
            b[16 + i] = (byte) (w >> (24 - 8 * i));
            b[20 + i] = (byte) (h >> (24 - 8 * i));
        }
        return b;
    }

    private static byte[] riff(String chunk, byte[] data) {
        byte[] b = new byte[20 + data.length];
        System.arraycopy("RIFF".getBytes(StandardCharsets.ISO_8859_1), 0, b, 0, 4);
        System.arraycopy("WEBP".getBytes(StandardCharsets.ISO_8859_1), 0, b, 8, 4);
        System.arraycopy(chunk.getBytes(StandardCharsets.ISO_8859_1), 0, b, 12, 4);
        b[16] = (byte) data.length;
        System.arraycopy(data, 0, b, 20, data.length);
        return b;
    }

    static byte[] webpX(int w, int h) {
        int a = w - 1;
        int c = h - 1;
        return riff("VP8X", new byte[] {0, 0, 0, 0, (byte) a, (byte) (a >> 8), (byte) (a >> 16), (byte) c, (byte) (c >> 8), (byte) (c >> 16)});
    }

    @Test
    void readsPngAndEveryWebpHeader() {
        assertArrayEquals(new int[] {256, 256}, ServiceIcons.dimensions(png(256, 256, 0)));
        assertArrayEquals(new int[] {512, 300}, ServiceIcons.dimensions(webpX(512, 300)));
        byte[] lossy = riff("VP8 ", new byte[] {0, 0, 0, (byte) 0x9D, 0x01, 0x2A, (byte) 200, 0, (byte) 200, 0});
        assertArrayEquals(new int[] {200, 200}, ServiceIcons.dimensions(lossy));
        long bits = 191 | (191L << 14);
        byte[] lossless = riff("VP8L", new byte[] {0x2F, (byte) bits, (byte) (bits >> 8), (byte) (bits >> 16), (byte) (bits >> 24), 0, 0, 0, 0, 0});
        assertArrayEquals(new int[] {192, 192}, ServiceIcons.dimensions(lossless));
        assertNull(ServiceIcons.dimensions("<svg xmlns='http://www.w3.org/2000/svg'></svg>".getBytes(StandardCharsets.UTF_8)));
        assertNull(ServiceIcons.dimensions(new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0}));
    }

    private static String refusal(String name, byte[] bytes) {
        return assertThrows(ApiError.class, () -> ServiceIcons.check(name, bytes)).code();
    }

    @Test
    void refusesWrongTypeTooBigNotSquareAndTooSmall() {
        ServiceIcons.check(NAME + ".png", png(192, 192, 0));
        ServiceIcons.check(NAME + ".webp", webpX(512, 512));
        assertEquals("icon_wrong_type", refusal(NAME + ".jpg", png(256, 256, 0)), "a photo, even with PNG bytes inside");
        assertEquals("icon_wrong_type", refusal(NAME + ".png", "<svg/>".getBytes(StandardCharsets.UTF_8)));
        assertEquals("icon_too_big", refusal(NAME + ".png", png(256, 256, ServiceIcons.MAX_BYTES)));
        assertEquals("icon_not_square", refusal(NAME + ".webp", webpX(512, 300)));
        assertEquals("icon_too_small", refusal(NAME + ".png", png(191, 191, 0)));
    }

    @Test
    void bundledKeysAreLowercaseWords() {
        assertTrue(ServiceIcons.isKey("svc_move"));
        assertFalse(ServiceIcons.isKey(""));
        assertFalse(ServiceIcons.isKey("Svc"));
        assertFalse(ServiceIcons.isKey("/files/" + NAME + ".png"));
        assertFalse(ServiceIcons.isKey("x".repeat(ServiceIcons.MAX_KEY_CHARS + 1)));
    }

    @Test
    void iconsGetAPublicLinkAndPhotosStaySigned() {
        Object in = Map.of("icon", "/files/" + NAME + ".png", "content", Map.of("icon", "svc_move", "image_url", "/files/" + NAME + ".jpg"));
        @SuppressWarnings("unchecked")
        Map<String, Object> out = (Map<String, Object>) Uploads.signUrls(in, new byte[32], "https://api.test", "https://api.test", 0);
        assertEquals("https://api.test/v1/files/" + NAME + ".png", out.get("icon"), "no signature, no expiry: a public, cacheable link");
        @SuppressWarnings("unchecked")
        Map<String, Object> content = (Map<String, Object>) out.get("content");
        assertEquals("svc_move", content.get("icon"), "a bundled key stays a key");
        assertTrue(((String) content.get("image_url")).contains("&sig="));
    }
}
