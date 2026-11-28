package malkkeum.api.security;

import java.util.Arrays;
import java.util.Optional;

/**
 * An IP address with Rust's {@code std::net::IpAddr} text rules: the strict parser of {@code FromStr} (no leading
 * zeros in IPv4 octets, no zone ids or brackets, embedded IPv4 only at the end) and {@code Display} (RFC 5952: lowercase,
 * longest zero run of two or more groups as {@code ::}, IPv4-mapped shown dotted). An IPv4-mapped IPv6 address stays
 * IPv6 (Java's InetAddress would turn it into IPv4), so lockout and rate-limit keys read exactly as Rust writes them.
 */
public final class Ip {
    public static final Ip UNSPECIFIED_V4 = new Ip(new byte[4]);
    private static final int V6_GROUPS = 8;

    private final byte[] octets;

    private Ip(byte[] octets) { this.octets = octets; }

    public boolean isV4() { return octets.length == 4; }

    public byte[] octets() { return octets.clone(); }

    public static Optional<Ip> parse(String s) {
        Optional<byte[]> v4 = parseV4(s);
        if (v4.isPresent()) return Optional.of(new Ip(v4.get()));
        return parseV6(s).map(Ip::new);
    }

    /** IpAddr::to_canonical: an IPv4-mapped IPv6 address becomes IPv4; everything else is unchanged. */
    public Ip toCanonical() { return mappedV4().map(Ip::new).orElse(this); }

    /** IpAddr::is_loopback: 127.0.0.0/8 or ::1. */
    public boolean isLoopback() {
        if (isV4()) return (octets[0] & 0xff) == 127;
        for (int i = 0; i < 15; i++) if (octets[i] != 0) return false;
        return octets[15] == 1;
    }

    private Optional<byte[]> mappedV4() {
        if (isV4()) return Optional.empty();
        for (int i = 0; i < 10; i++) if (octets[i] != 0) return Optional.empty();
        if ((octets[10] & 0xff) != 0xff || (octets[11] & 0xff) != 0xff) return Optional.empty();
        return Optional.of(Arrays.copyOfRange(octets, 12, 16));
    }

    private int group(int i) { return ((octets[2 * i] & 0xff) << 8) | (octets[2 * i + 1] & 0xff); }

    @Override
    public String toString() {
        if (isV4()) return dotted(octets);
        Optional<byte[]> mapped = mappedV4();
        if (mapped.isPresent()) return "::ffff:" + dotted(mapped.get());
        int bestStart = 0;
        int bestLen = 0;
        int curStart = 0;
        int curLen = 0;
        for (int i = 0; i < V6_GROUPS; i++) {
            if (group(i) == 0) {
                if (curLen == 0) curStart = i;
                curLen++;
                if (curLen > bestLen) {
                    bestStart = curStart;
                    bestLen = curLen;
                }
            } else {
                curLen = 0;
            }
        }
        if (bestLen > 1) return groups(0, bestStart) + "::" + groups(bestStart + bestLen, V6_GROUPS);
        return groups(0, V6_GROUPS);
    }

    private String groups(int from, int to) {
        StringBuilder out = new StringBuilder();
        for (int i = from; i < to; i++) {
            if (i > from) out.append(':');
            out.append(Integer.toHexString(group(i)));
        }
        return out.toString();
    }

    private static String dotted(byte[] b) { return (b[0] & 0xff) + "." + (b[1] & 0xff) + "." + (b[2] & 0xff) + "." + (b[3] & 0xff); }

    @Override
    public boolean equals(Object o) { return o instanceof Ip other && Arrays.equals(octets, other.octets); }

    @Override
    public int hashCode() { return Arrays.hashCode(octets); }

    // ---- parser (mirrors core::net::parser)

    private static final class Cursor {
        final String s;
        int pos;

        Cursor(String s, int pos) {
            this.s = s;
            this.pos = pos;
        }

        boolean eat(char c) {
            if (pos < s.length() && s.charAt(pos) == c) {
                pos++;
                return true;
            }
            return false;
        }

        /** read_number: up to {@code max} digits in {@code radix}, at least one; -1 when absent or invalid. */
        long number(int radix, int max, boolean allowZeroPrefix) {
            int start = pos;
            long v = 0;
            int n = 0;
            while (n < max && pos < s.length() && digit(s.charAt(pos), radix) >= 0) {
                v = v * radix + digit(s.charAt(pos), radix);
                pos++;
                n++;
            }
            if (n == 0 || (!allowZeroPrefix && n > 1 && s.charAt(start) == '0')) {
                pos = start;
                return -1;
            }
            return v;
        }
    }

    private static int digit(char c, int radix) {
        if (c >= '0' && c <= '9') return c - '0';
        if (radix == 16 && c >= 'a' && c <= 'f') return c - 'a' + 10;
        if (radix == 16 && c >= 'A' && c <= 'F') return c - 'A' + 10;
        return -1;
    }

    private static Optional<byte[]> parseV4(String s) {
        Cursor c = new Cursor(s, 0);
        byte[] out = readV4(c);
        return out != null && c.pos == s.length() ? Optional.of(out) : Optional.empty();
    }

    /** read_ipv4_addr; restores the cursor on failure. */
    private static byte[] readV4(Cursor c) {
        int start = c.pos;
        byte[] out = new byte[4];
        for (int i = 0; i < 4; i++) {
            if (i > 0 && !c.eat('.')) {
                c.pos = start;
                return null;
            }
            long v = c.number(10, 3, false);
            if (v < 0 || v > 255) {
                c.pos = start;
                return null;
            }
            out[i] = (byte) v;
        }
        return out;
    }

    /** read_groups: fills {@code groups}, returns {count, 1 if it ended in an embedded IPv4}. */
    private static int[] readGroups(Cursor c, int[] groups, int limit) {
        for (int i = 0; i < limit; i++) {
            if (i < limit - 1) {
                int save = c.pos;
                byte[] v4 = (i == 0 || c.eat(':')) ? readV4(c) : null;
                if (v4 != null) {
                    groups[i] = ((v4[0] & 0xff) << 8) | (v4[1] & 0xff);
                    groups[i + 1] = ((v4[2] & 0xff) << 8) | (v4[3] & 0xff);
                    return new int[] {i + 2, 1};
                }
                c.pos = save;
            }
            int save = c.pos;
            long g = (i == 0 || c.eat(':')) ? c.number(16, 4, true) : -1;
            if (g < 0) {
                c.pos = save;
                return new int[] {i, 0};
            }
            groups[i] = (int) g;
        }
        return new int[] {limit, 0};
    }

    private static Optional<byte[]> parseV6(String s) {
        Cursor c = new Cursor(s, 0);
        int[] head = new int[V6_GROUPS];
        int[] h = readGroups(c, head, V6_GROUPS);
        if (h[0] < V6_GROUPS) {
            if (h[1] == 1 || !c.eat(':') || !c.eat(':')) return Optional.empty();
            int[] tail = new int[V6_GROUPS - 1];
            int[] t = readGroups(c, tail, V6_GROUPS - (h[0] + 1));
            System.arraycopy(tail, 0, head, V6_GROUPS - t[0], t[0]);
        }
        if (c.pos != s.length()) return Optional.empty();
        byte[] out = new byte[16];
        for (int i = 0; i < V6_GROUPS; i++) {
            out[2 * i] = (byte) (head[i] >> 8);
            out[2 * i + 1] = (byte) head[i];
        }
        return Optional.of(out);
    }
}
