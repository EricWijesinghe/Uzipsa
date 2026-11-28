package malkkeum.api.backup;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import malkkeum.api.security.Codec;

/**
 * Offsite backup file format, byte-compatible with the Rust server. "MKB1" | 8-byte random nonce prefix | frames of
 * [flag u8 (1 = last)][len u32 BE][AES-256-GCM ciphertext+tag], 64 KiB plaintext per frame. Nonce = prefix || frame
 * index (u32 BE); the flag is the AAD, so truncation and reordering fail. rust: backup.rs::{file_key, encrypt_stream,
 * decrypt_stream}.
 */
public final class Mkb1 {
    static final byte[] MAGIC = Codec.utf8("MKB1");
    static final int CHUNK = 64 * 1024;
    static final int TAG_LEN = 16;
    private static final int PREFIX_LEN = 8;
    private static final int HEAD_LEN = MAGIC.length + PREFIX_LEN;
    private static final int FRAME_HEAD = 5;
    private static final byte[] KEY_CONTEXT = Codec.utf8("malkkeum offsite backup v1");

    private Mkb1() {}

    /** A changed byte, wrong key, foreign format, reordered or trailing frames. */
    public static final class CorruptException extends IOException {
        private static final long serialVersionUID = 1L;

        CorruptException() { super("backup file damaged or wrong key"); }
    }

    /** Key for the backup files, derived from DATA_KEY so the owner keeps one secret to protect. */
    public static byte[] fileKey(byte[] dataKey) { return Codec.hmacSha256(dataKey, KEY_CONTEXT); }

    private static byte[] nonce(byte[] prefix, int index) {
        return ByteBuffer.allocate(PREFIX_LEN + Integer.BYTES).put(prefix).putInt(index).array();
    }

    private static Cipher cipher(int mode, byte[] key, byte[] prefix, int index, byte flag) throws IOException {
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(TAG_LEN * Byte.SIZE, nonce(prefix, index)));
            c.updateAAD(new byte[] {flag});
            return c;
        } catch (GeneralSecurityException e) {
            throw new IOException("encryption unavailable", e);
        }
    }

    /** Reads up to one chunk; a short result means end of input. */
    private static byte[] readChunk(InputStream in) throws IOException { return in.readNBytes(CHUNK); }

    /** Streams {@code in} into the format with a random prefix. Each frame is written once the next is read, so only the final frame carries the last flag. */
    public static void encrypt(byte[] key, InputStream in, OutputStream out) throws IOException {
        encrypt(key, Codec.random(PREFIX_LEN), in, out);
    }

    static void encrypt(byte[] key, byte[] prefix, InputStream in, OutputStream out) throws IOException {
        out.write(MAGIC);
        out.write(prefix);
        byte[] current = readChunk(in);
        int index = 0;
        while (true) {
            byte[] next = readChunk(in);
            boolean last = next.length == 0;
            byte flag = (byte) (last ? 1 : 0);
            byte[] ct;
            try {
                ct = cipher(Cipher.ENCRYPT_MODE, key, prefix, index, flag).doFinal(current);
            } catch (GeneralSecurityException e) {
                throw new IOException("encryption failed", e);
            }
            out.write(flag);
            out.write(ByteBuffer.allocate(Integer.BYTES).putInt(ct.length).array());
            out.write(ct);
            if (last) return;
            current = next;
            if (index == -1) throw new IOException("backup too large"); // u32 index wrapped (0xFFFFFFFF + 1)
            index++;
        }
    }

    private static void readExact(InputStream in, byte[] buf) throws IOException {
        if (in.readNBytes(buf, 0, buf.length) != buf.length) throw new java.io.EOFException("failed to fill whole buffer");
    }

    /** Reverses {@link #encrypt}. Fails on a wrong key, any changed byte, reordered frames, trailing bytes or a missing last frame. */
    public static void decrypt(byte[] key, InputStream in, OutputStream out) throws IOException {
        byte[] head = new byte[HEAD_LEN];
        readExact(in, head);
        if (!Arrays.equals(head, 0, MAGIC.length, MAGIC, 0, MAGIC.length)) throw new CorruptException();
        byte[] prefix = Arrays.copyOfRange(head, MAGIC.length, HEAD_LEN);
        int index = 0;
        while (true) {
            byte[] frame = new byte[FRAME_HEAD];
            readExact(in, frame);
            byte flag = frame[0];
            long len = ByteBuffer.wrap(frame, 1, Integer.BYTES).getInt() & 0xFFFF_FFFFL;
            if ((flag & 0xFF) > 1 || len > CHUNK + TAG_LEN) throw new CorruptException();
            byte[] ct = new byte[(int) len];
            readExact(in, ct);
            byte[] plain;
            try {
                plain = cipher(Cipher.DECRYPT_MODE, key, prefix, index, flag).doFinal(ct);
            } catch (GeneralSecurityException e) {
                throw new CorruptException();
            }
            out.write(plain);
            if (flag == 1) {
                if (in.read() != -1) throw new CorruptException();
                return;
            }
            if (index == -1) throw new CorruptException();
            index++;
        }
    }
}
