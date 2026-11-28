package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.marketing.Marketing;
import malkkeum.api.uploads.Uploads;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

/** rust: routes/chat.rs tests, uploads.rs (sniff), util.rs::own_upload, marketing.rs quiet hours, and the multipart reading. */
class ChatUploadUnitTest {
    private static final long SEC = 1_000_000_000L;
    private static final String BASE = "https://x.test";
    private static final String NAME = "0123456789abcdef0123456789abcdef.jpg";

    @Test
    void burstToOneThreadPushesOncePerGap() {
        Map<UUID, Long> map = new HashMap<>();
        UUID thread = new UUID(0, 1);
        assertTrue(ChatRoutes.claimStaffPush(map, thread, 0));
        assertFalse(ChatRoutes.claimStaffPush(map, thread, 30 * SEC));
        assertTrue(ChatRoutes.claimStaffPush(map, thread, ChatRoutes.STAFF_PUSH_GAP_NANOS));
    }

    @Test
    void aFailedPushReopensTheWindow() {
        Map<UUID, Long> map = new HashMap<>();
        UUID thread = new UUID(0, 1);
        assertTrue(ChatRoutes.claimStaffPush(map, thread, 0));
        map.remove(thread);
        assertTrue(ChatRoutes.claimStaffPush(map, thread, SEC));
    }

    @Test
    void threadsAreThrottledIndependently() {
        Map<UUID, Long> map = new HashMap<>();
        assertTrue(ChatRoutes.claimStaffPush(map, new UUID(0, 1), 0));
        assertTrue(ChatRoutes.claimStaffPush(map, new UUID(0, 2), 0));
    }

    @Test
    void outgoingTextIsTrimmedAndBounded() {
        assertArrayEquals(new Object[] {"text", Map.of("text", "hi")}, ChatRoutes.validateOutgoing("text", "  hi \n", BASE, List.of()));
        assertEquals("invalid_message", assertThrows(ApiError.class, () -> ChatRoutes.validateOutgoing("text", " \t", BASE, List.of())).code());
        ChatRoutes.validateOutgoing("text", "가".repeat(ChatRoutes.MAX_TEXT), BASE, List.of());
        assertEquals("invalid_message", assertThrows(ApiError.class, () -> ChatRoutes.validateOutgoing("text", "가".repeat(ChatRoutes.MAX_TEXT + 1), BASE, List.of())).code());
    }

    @Test
    void outgoingPhotoMustBeOneOfOurUploads() {
        assertArrayEquals(new Object[] {"photo", Map.of("url", "/files/" + NAME)},
                ChatRoutes.validateOutgoing("photo", BASE + "/v1/files/" + NAME + "?exp=1&sig=ab", BASE, List.of()));
        assertEquals("invalid_message", assertThrows(ApiError.class, () -> ChatRoutes.validateOutgoing("photo", "https://evil.test/x.jpg", BASE, List.of())).code());
    }

    @Test
    void ownUploadAcceptsOurFormsOnly() {
        assertEquals(Optional.of("/files/" + NAME), Uploads.ownUpload(BASE, List.of(), "/files/" + NAME));
        assertEquals(Optional.of("/files/" + NAME), Uploads.ownUpload(BASE, List.of(), BASE + "/v1/files/" + NAME + "?exp=1&sig=2"));
        assertEquals(Optional.of("/files/" + NAME), Uploads.ownUpload(BASE, List.of("https://old.test"), "https://old.test/v1/files/" + NAME));
        assertEquals(Optional.empty(), Uploads.ownUpload(BASE, List.of(), "https://old.test/v1/files/" + NAME), "a foreign host");
        assertEquals(Optional.empty(), Uploads.ownUpload(BASE, List.of(), "/files/../" + NAME));
        assertEquals(Optional.empty(), Uploads.ownUpload(BASE, List.of(), "/files/0123.jpg"), "not 32 hex");
        assertEquals(Optional.empty(), Uploads.ownUpload(BASE, List.of(), "/files/0123456789abcdef0123456789abcdef.svg"));
        assertEquals(Optional.empty(), Uploads.ownUpload(BASE, List.of(), "/files/0123456789abcdef0123456789abcdef.jpg.png"));
        assertEquals(Optional.of("/files/0123456789ABCDEF0123456789abcdef.heic"), Uploads.ownUpload(BASE, List.of(), "/files/0123456789ABCDEF0123456789abcdef.heic"));
    }

    @Test
    void sniffsImagesOnly() {
        assertEquals("jpg", UploadRoutes.sniff(new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0}));
        assertEquals("png", UploadRoutes.sniff(new byte[] {(byte) 0x89, 'P', 'N', 'G', '\r', '\n'}));
        assertEquals("webp", UploadRoutes.sniff("RIFF\0\0\0\0WEBP".getBytes(StandardCharsets.ISO_8859_1)));
        assertEquals("heic", UploadRoutes.sniff("\0\0\0\u0018ftypheic".getBytes(StandardCharsets.ISO_8859_1)));
        assertEquals(null, UploadRoutes.sniff("<html>".getBytes(StandardCharsets.ISO_8859_1)));
        assertEquals("image/jpeg", UploadRoutes.mime(NAME));
        assertEquals("application/octet-stream", UploadRoutes.mime("x"));
    }

    @Test
    void multipartGivesTheFirstFieldOrNothing() {
        String b = "XB";
        byte[] body = ("pre\r\n--XB\r\nContent-Disposition: form-data; name=\"file\"\r\n\r\nDATA\r\n--XB\r\nContent-Disposition: form-data; name=\"x\"\r\n\r\nother\r\n--XB--\r\n")
                .getBytes(StandardCharsets.ISO_8859_1);
        assertArrayEquals("DATA".getBytes(StandardCharsets.ISO_8859_1), UploadRoutes.Multipart.firstField(body, b).orElseThrow());
        assertEquals(Optional.empty(), UploadRoutes.Multipart.firstField("--XB--\r\n".getBytes(StandardCharsets.ISO_8859_1), b), "no field");
        assertEquals(Optional.empty(), UploadRoutes.Multipart.firstField("--XB\r\nA: b\r\n\r\nunterminated".getBytes(StandardCharsets.ISO_8859_1), b));
        assertEquals("XB", UploadRoutes.Multipart.boundary("multipart/form-data; boundary=XB"));
        assertEquals("a b", UploadRoutes.Multipart.boundary("Multipart/Form-Data; charset=x; boundary=\"a b\""));
        for (String bad : new String[] {null, "application/json", "multipart/form-data", "multipart/mixed; boundary=x"}) {
            assertThrows(ResponseStatusException.class, () -> UploadRoutes.Multipart.boundary(bad), String.valueOf(bad));
        }
    }

    private static Instant kst(int h, int m) { return Instant.parse("2026-11-26T00:00:00Z").plusSeconds((h - 9L) * 3600 + m * 60L); }

    @Test
    void quietHoursAre21To08KstAndNothingElse() {
        assertFalse(Marketing.quietHours(kst(20, 59)));
        assertTrue(Marketing.quietHours(kst(21, 0)));
        assertTrue(Marketing.quietHours(kst(23, 30)));
        assertTrue(Marketing.quietHours(kst(24, 0)));
        assertTrue(Marketing.quietHours(kst(31, 59)));
        assertFalse(Marketing.quietHours(kst(32, 0)));
        assertFalse(Marketing.quietHours(kst(12, 0)));
    }

    @Test
    void marketingIsSuppressedInQuietHoursAndTransactionalIsNot() {
        assertTrue(Marketing.adSuppressed("marketing.campaign", kst(22, 0)));
        assertFalse(Marketing.adSuppressed("marketing.campaign", kst(12, 0)));
        assertFalse(Marketing.adSuppressed("booking.confirmed", kst(22, 0)));
        assertEquals(kst(32, 0), Marketing.nextSendTime(kst(22, 0)), "evening: tomorrow 08:00");
        assertEquals(kst(32, 0), Marketing.nextSendTime(kst(26, 30)), "after midnight: the same day's 08:00");
        assertEquals(kst(12, 0), Marketing.nextSendTime(kst(12, 0)));
    }
}
