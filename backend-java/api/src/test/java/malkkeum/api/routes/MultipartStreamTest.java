package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Optional;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * The streamed multipart reader of POST /v1/uploads: the same first field as the whole-body byte search it replaced,
 * at most the image limit held, and nothing read past the first field (multer's next_field + bytes).
 */
class MultipartStreamTest {
    private static byte[] latin1(String s) { return s.getBytes(StandardCharsets.ISO_8859_1); }

    /** The whole-body byte search the reader replaced: the reference for every case. */
    private static Optional<byte[]> bufferedFirstField(byte[] body, String boundary) {
        byte[] dash = latin1("--" + boundary);
        int start = indexOf(body, dash, 0);
        if (start < 0) return Optional.empty();
        int p = start + dash.length;
        if (p + 2 > body.length || (body[p] == '-' && body[p + 1] == '-')) return Optional.empty();
        if (body[p] != '\r' || body[p + 1] != '\n') return Optional.empty();
        int headersEnd = indexOf(body, latin1("\r\n\r\n"), p);
        if (headersEnd < 0) return Optional.empty();
        int dataEnd = indexOf(body, latin1("\r\n--" + boundary), headersEnd + 4);
        return dataEnd < 0 ? Optional.empty() : Optional.of(Arrays.copyOfRange(body, headersEnd + 4, dataEnd));
    }

    private static int indexOf(byte[] hay, byte[] needle, int from) {
        outer:
        for (int i = from; i <= hay.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) if (hay[i + j] != needle[j]) continue outer;
            return i;
        }
        return -1;
    }

    @Test
    void matchesTheByteSearchOnNearMisses() {
        Random rnd = new Random(7);
        byte[] alphabet = latin1("\r\n-XBa");
        for (int i = 0; i < 20_000; i++) {
            byte[] body = new byte[rnd.nextInt(40)];
            for (int j = 0; j < body.length; j++) body[j] = alphabet[rnd.nextInt(alphabet.length)];
            String b = rnd.nextBoolean() ? "XB" : "X-X";
            String shown = new String(body, StandardCharsets.ISO_8859_1);
            Optional<byte[]> want = bufferedFirstField(body, b);
            Optional<byte[]> got = UploadRoutes.Multipart.firstField(body, b);
            assertEquals(want.isPresent(), got.isPresent(), shown);
            want.ifPresent(w -> assertArrayEquals(w, got.orElseThrow(), shown));
        }
    }

    private static byte[] part(byte[] data, boolean closed) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.writeBytes(latin1("--XB\r\nContent-Disposition: form-data; name=\"file\"\r\n\r\n"));
        o.writeBytes(data);
        if (closed) o.writeBytes(latin1("\r\n--XB--\r\n"));
        return o.toByteArray();
    }

    private static Optional<UploadRoutes.Multipart.Field> read(byte[] body, int max, OutputStream out) throws IOException {
        return UploadRoutes.Multipart.firstField(new ByteArrayInputStream(body), "XB", max, out);
    }

    @Test
    void anOversizedFieldIsReadToItsEndButOnlyItsLimitIsWritten() throws IOException {
        int max = 200_000;
        byte[] exact = new byte[max];
        Arrays.fill(exact, (byte) 'a');
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        UploadRoutes.Multipart.Field f = read(part(exact, true), max, out).orElseThrow();
        assertEquals(new UploadRoutes.Multipart.Field(max, false), f);
        assertArrayEquals(exact, out.toByteArray(), "exactly the maximum is written");
        out.reset();
        f = read(part(new byte[max + 1], true), max, out).orElseThrow();
        assertTrue(f.tooLarge(), "one byte more is too large");
        assertTrue(out.size() <= max, "and no more than the limit was written: " + out.size());
        assertEquals(Optional.empty(), read(part(new byte[max + 1], false), max, new ByteArrayOutputStream()), "a cut-off body is malformed, too large or not");
    }

    @Test
    void aFailedWriteIsOursNotTheClients() {
        OutputStream full = new OutputStream() {
            @Override
            public void write(int b) throws IOException { throw new IOException("disk full"); }

            @Override
            public void write(byte[] b, int off, int len) throws IOException { throw new IOException("disk full"); }
        };
        assertThrows(UploadRoutes.Multipart.SinkFailed.class, () -> read(part(new byte[10], true), 1000, full));
    }

    @Test
    void nothingAfterTheFirstFieldIsRead() throws IOException {
        byte[] head = part(latin1("DATA"), false);
        byte[] first = Arrays.copyOf(head, head.length + 6);
        System.arraycopy(latin1("\r\n--XB"), 0, first, head.length, 6);
        InputStream in = new InputStream() {
            private int at;

            @Override
            public int read() throws IOException {
                byte[] one = new byte[1];
                return read(one, 0, 1) < 0 ? -1 : one[0] & 0xFF;
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                if (at == first.length) throw new IOException("read past the first field");
                int n = Math.min(len, first.length - at);
                System.arraycopy(first, at, b, off, n);
                at += n;
                return n;
            }
        };
        UploadRoutes.Multipart.Field f = UploadRoutes.Multipart.firstField(in, "XB", 1000, OutputStream.nullOutputStream()).orElseThrow();
        assertEquals(4, f.length());
    }
}
