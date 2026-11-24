package malkkeum.domain.redact;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import malkkeum.domain.Text;

/**
 * Contact-number and e-mail masking shared by public review text and stored client error reports. Works on code points
 * (Rust chars). rust: redact.rs
 */
public final class Redact {
    /** Spaces allowed on each side of a separator between digit groups: "010  1234", "010 - 1234". */
    private static final int GAP_SPACES = 2;
    private static final int FULL_WIDTH_FIRST = 0xFF01;
    private static final int FULL_WIDTH_LAST = 0xFF5E;
    private static final int FULL_WIDTH_SHIFT = 0xFEE0;

    private Redact() {}

    /** Digit span {@code [start, end)} of one group in a run. */
    private record Group(int start, int end) {
        int len() { return end - start; }
    }

    /** Groups {@code [from, to)} of a run, and whether that piece is always kept. */
    private record Piece(int from, int to, boolean always) {}

    /**
     * Full-width ASCII (U+FF01..U+FF5E) reads as ASCII and other spaces as a space, as NFKC folds them, so "０１０-１２３４" is
     * a number and "kim＠mail．com" an address. Dashes, the minus sign and the middle dot read as a dash. Only the scan
     * folds: text that stays is kept as written.
     */
    private static int fold(int c) {
        if (c >= FULL_WIDTH_FIRST && c <= FULL_WIDTH_LAST) return c - FULL_WIDTH_SHIFT;
        if (c == 0x00A0 || (c >= 0x2000 && c <= 0x200A) || c == 0x202F || c == 0x205F || c == 0x3000) return ' ';
        if ((c >= 0x2010 && c <= 0x2015) || c == 0x2212 || c == 0x00B7) return '-';
        return c;
    }

    private static boolean isDigit(int c) { return c >= '0' && c <= '9'; }

    private static boolean digitAt(int[] f, int i) { return i >= 0 && i < f.length && isDigit(f[i]); }

    private static boolean charAt(int[] f, int i, int c) { return i >= 0 && i < f.length && f[i] == c; }

    /**
     * Replaces each whitespace-delimited word that {@code hit} accepts with {@code mask}. {@code hit} sees the word
     * folded, so "kim＠mail．com" reads as "kim@mail.com". Whitespace, line breaks included, is kept as written.
     */
    public static String maskWords(String text, String mask, Predicate<String> hit) {
        int[] cs = text.codePoints().toArray();
        StringBuilder out = new StringBuilder(text.length());
        int i = 0;
        while (i < cs.length) {
            while (i < cs.length && Text.isWhitespace(cs[i])) out.appendCodePoint(cs[i++]);
            int we = i;
            while (we < cs.length && !Text.isWhitespace(cs[we])) we++;
            if (we > i) {
                StringBuilder word = new StringBuilder();
                StringBuilder folded = new StringBuilder();
                for (int k = i; k < we; k++) {
                    word.appendCodePoint(cs[k]);
                    folded.appendCodePoint(fold(cs[k]));
                }
                out.append(hit.test(folded.toString()) ? mask : word);
            }
            i = we;
        }
        return out.toString();
    }

    private static int spacesAt(int[] f, int at) {
        int n = 0;
        while (n < GAP_SPACES && charAt(f, at + n, ' ')) n++;
        return n;
    }

    /**
     * Length of the separator at {@code at} that joins two digit groups: up to two spaces, or a dash, dot or slash with up
     * to two spaces on each side, after an optional closing paren and before an optional opening paren ("(010) 1234",
     * "010.1234", "010 - 1234"). -1 when no digit follows.
     */
    private static int gapLen(int[] f, int at) {
        int k = at;
        if (charAt(f, k, ')')) k++;
        k += spacesAt(f, k);
        if (charAt(f, k, '-') || charAt(f, k, '.') || charAt(f, k, '/')) {
            k++;
            k += spacesAt(f, k);
        }
        if (charAt(f, k, '(')) k++;
        return k > at && digitAt(f, k) ? k - at : -1;
    }

    /** The digit groups of the run that starts at {@code i}, joined by {@link #gapLen} separators. */
    private static List<Group> runGroups(int[] f, int i) {
        List<Group> groups = new ArrayList<>();
        int start = i;
        while (true) {
            int end = start;
            while (digitAt(f, end)) end++;
            groups.add(new Group(start, end));
            int len = gapLen(f, end);
            if (len < 0) return groups;
            start = end + len;
        }
    }

    /** Saturating u32 value of a digit group. */
    private static long value(int[] f, Group g) {
        long n = 0;
        for (int k = g.start(); k < g.end(); k++) n = Math.min(n * 10 + (f[k] - '0'), Text.U32_MAX);
        return n;
    }

    private static String sep(int[] f, Group a, Group b) {
        StringBuilder sb = new StringBuilder();
        for (int k = a.end(); k < b.start(); k++) if (f[k] != ' ') sb.appendCodePoint(f[k]);
        return sb.toString();
    }

    private static boolean isShort(Group g) { return g.len() >= 1 && g.len() <= 2; }

    /**
     * A year-first date: "2026-11-17", "2026.11.17", "2026/11/17", "2026. 11. 17". A 19xx or 20xx year, a real month and
     * day, the same separator twice. Phone numbers start with 0, so none is read as a date.
     */
    private static boolean isDate(int[] f, Group y, Group m, Group d) {
        String one = sep(f, y, m);
        return (one.equals("-") || one.equals(".") || one.equals("/"))
                && one.equals(sep(f, m, d))
                && y.len() == 4 && isShort(m) && isShort(d)
                && value(f, y) >= 1900 && value(f, y) <= 2099
                && value(f, m) >= 1 && value(f, m) <= 12
                && value(f, d) >= 1 && value(f, d) <= 31;
    }

    /** The booking number format {@code BK} + YYMM + {@code -} + 5-digit sequence ("BK2611-00012"). */
    private static boolean isBookingNumber(int[] f, Group a, Group b) {
        return a.start() >= 2 && f[a.start() - 2] == 'B' && f[a.start() - 1] == 'K' && a.len() == 4
                && b.start() - a.end() == 1 && f[a.end()] == '-' && b.len() == 5;
    }

    /** One or two digits right before or after a colon with a digit on its other side: the "09" of "09:34". */
    private static boolean isTime(int[] f, Group g) {
        int s = g.start();
        int e = g.end();
        boolean after = charAt(f, e, ':') && digitAt(f, e + 1);
        boolean before = s >= 2 && charAt(f, s - 1, ':') && digitAt(f, s - 2);
        return g.len() <= 2 && (after || before);
    }

    /**
     * Splits a run's groups into pieces masked or kept on their own. A date or booking number starting a piece is always
     * kept, and a time group never joins its neighbours, so "2026-11-17 09:34:51" stays readable while
     * "2026-11-17 010 1234 5678" still masks the phone.
     */
    private static List<Piece> pieces(int[] f, List<Group> groups) {
        List<Piece> out = new ArrayList<>();
        int s = 0;
        int k = 0;
        int n = groups.size();
        while (k < n) {
            int fixed;
            if (k == s && n >= k + 3 && isDate(f, groups.get(k), groups.get(k + 1), groups.get(k + 2))) {
                fixed = 3;
            } else if (k == 0 && n >= 2 && isBookingNumber(f, groups.get(0), groups.get(1))) {
                fixed = 2;
            } else if (isTime(f, groups.get(k))) {
                fixed = 1;
            } else {
                k++;
                continue;
            }
            if (k > s) out.add(new Piece(s, k, false));
            out.add(new Piece(k, k + fixed, fixed > 1));
            k += fixed;
            s = k;
        }
        if (s < n) out.add(new Piece(s, n, false));
        return out;
    }

    /**
     * "2026년" and "60000원": a 19xx or 20xx year right before 년, or an amount under 9 digits that does not start with 0
     * right before 원. Phone numbers have 9+ digits and start with 0, so none passes.
     */
    private static boolean isYearOrPrice(int[] f, int s, int e) {
        if (charAt(f, e, '년')) return e - s == 4 && ((f[s] == '1' && f[s + 1] == '9') || (f[s] == '2' && f[s + 1] == '0'));
        if (charAt(f, e, '원')) return e - s < 9 && f[s] != '0';
        return false;
    }

    /**
     * True when the whole whitespace-delimited token around {@code [s, e)} is hex digits with a letter in it (a stack trace
     * address such as {@code 00000000001b2c3d}). "tel:a01012345678" is not: the token holds "tel:".
     */
    private static boolean inHexToken(int[] f, int s, int e) {
        int ws = s;
        while (ws > 0 && !Text.isWhitespace(f[ws - 1])) ws--;
        int we = e;
        while (we < f.length && !Text.isWhitespace(f[we])) we++;
        boolean letter = false;
        for (int k = ws; k < we; k++) {
            int c = f[k];
            boolean hexLetter = (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!isDigit(c) && !hexLetter) return false;
            letter |= hexLetter;
        }
        return letter;
    }

    /**
     * Replaces each run of {@code minDigits}+ digits with {@code mask}. Digit groups joined by a separator (see
     * {@link #gapLen}) are one run: "010 1234 5678", "(010) 1234-5678", "010/1234/5678". Kept whatever their length:
     * dates, times, booking numbers, a year before 년 or a price before 원, and with {@code keepHexWords} an unseparated run
     * in a hex token. Everything outside a masked run is kept as written.
     */
    public static String maskDigitRuns(String text, int minDigits, String mask, boolean keepHexWords) {
        int[] orig = text.codePoints().toArray();
        int[] f = new int[orig.length];
        for (int k = 0; k < orig.length; k++) f[k] = fold(orig[k]);
        StringBuilder out = new StringBuilder(text.length());
        int i = 0;
        while (i < f.length) {
            if (!isDigit(f[i])) {
                out.appendCodePoint(orig[i++]);
                continue;
            }
            List<Group> groups = runGroups(f, i);
            for (Piece p : pieces(f, groups)) {
                int s = groups.get(p.from()).start();
                int e = groups.get(p.to() - 1).end();
                int digits = 0;
                for (int g = p.from(); g < p.to(); g++) digits += groups.get(g).len();
                boolean single = p.to() - p.from() == 1;
                boolean keep = p.always() || digits < minDigits
                        || (single && (isYearOrPrice(f, s, e) || (keepHexWords && inHexToken(f, s, e))));
                for (int k = i; k < s; k++) out.appendCodePoint(orig[k]);
                if (keep) {
                    for (int k = s; k < e; k++) out.appendCodePoint(orig[k]);
                } else {
                    out.append(mask);
                }
                i = e;
            }
        }
        return out.toString();
    }
}
