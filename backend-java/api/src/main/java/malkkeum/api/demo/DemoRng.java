package malkkeum.api.demo;

import java.util.List;

/**
 * rand 0.10's {@code StdRng} (ChaCha12, 64-bit counter, zero nonce, four blocks per refill) seeded with
 * {@code seed_from_u64}, plus the {@code RngExt} / {@code IndexedRandom} / {@code SliceRandom} calls the demo uses, each
 * drawing exactly what rand draws (widening-multiply ranges, Bernoulli on a u64, IncreasingUniform shuffles), so a
 * Java load writes the same names, amounts and choices as the Rust one. rust: rand_core seed_from_u64 (pcg32),
 * chacha20 rng.rs, rand distr/uniform_int.rs, distr/bernoulli.rs, seq/slice.rs, seq/increasing_uniform.rs.
 */
final class DemoRng {
    private static final int BLOCK_WORDS = 16;
    private static final int BUF_BLOCKS = 4;
    private static final int BUF = BLOCK_WORDS * BUF_BLOCKS;
    private static final int DOUBLE_ROUNDS = 6; // ChaCha12
    private static final long PCG_MUL = 0x5851_F42D_4C95_7F2DL;
    private static final long PCG_INC = 0xA176_54E4_6FBE_17F3L;
    /** 2^64 as a double (bernoulli.rs SCALE). */
    private static final double SCALE = 2.0 * (double) (1L << 62) * 2.0;

    private final int[] key = new int[8];
    private long counter;
    private final int[] results = new int[BUF];
    private int index = BUF;

    private DemoRng(byte[] seed) {
        for (int i = 0; i < 8; i++) key[i] = le32(seed, i * 4);
    }

    /** {@code StdRng::from_seed}. */
    static DemoRng fromSeed(byte[] seed) { return new DemoRng(seed); }

    /** {@code SeedableRng::seed_from_u64}: the 32-byte seed from eight pcg32 outputs. */
    static DemoRng seedFromU64(long state) {
        byte[] seed = new byte[32];
        long s = state;
        for (int i = 0; i < 8; i++) {
            s = s * PCG_MUL + PCG_INC;
            int xorshifted = (int) (((s >>> 18) ^ s) >>> 27);
            int rot = (int) (s >>> 59);
            int x = Integer.rotateRight(xorshifted, rot);
            seed[i * 4] = (byte) x;
            seed[i * 4 + 1] = (byte) (x >>> 8);
            seed[i * 4 + 2] = (byte) (x >>> 16);
            seed[i * 4 + 3] = (byte) (x >>> 24);
        }
        return new DemoRng(seed);
    }

    private static int le32(byte[] b, int o) { return (b[o] & 0xff) | (b[o + 1] & 0xff) << 8 | (b[o + 2] & 0xff) << 16 | (b[o + 3] & 0xff) << 24; }

    private void generate() {
        int[] x = new int[BLOCK_WORDS];
        for (int blk = 0; blk < BUF_BLOCKS; blk++) {
            int[] s = {0x61707865, 0x3320646e, 0x79622d32, 0x6b206574, key[0], key[1], key[2], key[3], key[4], key[5], key[6], key[7],
                (int) counter, (int) (counter >>> 32), 0, 0};
            System.arraycopy(s, 0, x, 0, BLOCK_WORDS);
            for (int r = 0; r < DOUBLE_ROUNDS; r++) {
                quarter(x, 0, 4, 8, 12);
                quarter(x, 1, 5, 9, 13);
                quarter(x, 2, 6, 10, 14);
                quarter(x, 3, 7, 11, 15);
                quarter(x, 0, 5, 10, 15);
                quarter(x, 1, 6, 11, 12);
                quarter(x, 2, 7, 8, 13);
                quarter(x, 3, 4, 9, 14);
            }
            for (int i = 0; i < BLOCK_WORDS; i++) results[blk * BLOCK_WORDS + i] = x[i] + s[i];
            counter++;
        }
    }

    private static void quarter(int[] x, int a, int b, int c, int d) {
        x[a] += x[b];
        x[d] = Integer.rotateLeft(x[d] ^ x[a], 16);
        x[c] += x[d];
        x[b] = Integer.rotateLeft(x[b] ^ x[c], 12);
        x[a] += x[b];
        x[d] = Integer.rotateLeft(x[d] ^ x[a], 8);
        x[c] += x[d];
        x[b] = Integer.rotateLeft(x[b] ^ x[c], 7);
    }

    /** {@code next_u32} (BlockRng::next_word), as an unsigned value in a long. */
    long nextU32() {
        if (index >= BUF) {
            generate();
            index = 0;
        }
        return results[index++] & 0xFFFF_FFFFL;
    }

    /** {@code next_u64} (BlockRng::next_u64_from_u32): low word first, across a refill as rand_core does. */
    long nextU64() {
        long lo;
        long hi;
        if (index < BUF - 1) {
            lo = results[index] & 0xFFFF_FFFFL;
            hi = results[index + 1] & 0xFFFF_FFFFL;
            index += 2;
        } else if (index == BUF - 1) {
            lo = results[BUF - 1] & 0xFFFF_FFFFL;
            generate();
            hi = results[0] & 0xFFFF_FFFFL;
            index = 1;
        } else {
            generate();
            lo = results[0] & 0xFFFF_FFFFL;
            hi = results[1] & 0xFFFF_FFFFL;
            index = 2;
        }
        return hi << 32 | lo;
    }

    /** UniformInt::<u32>::sample_single_inclusive(0, high): a u32 in 0..=high. */
    private long u32Inclusive(long high) {
        long range = (high + 1) & 0xFFFF_FFFFL;
        if (range == 0) return nextU32();
        long m = nextU32() * range; // u32 x u32 fits a u64
        long result = m >>> 32;
        long lo = m & 0xFFFF_FFFFL;
        if (lo > ((-range) & 0xFFFF_FFFFL)) {
            long newHi = (nextU32() * range) >>> 32;
            if (lo + newHi > 0xFFFF_FFFFL) result++;
        }
        return result;
    }

    /** {@code random_range(lo..=hi)} for i64 (sample type u64). */
    long range(long low, long high) {
        if (low > high) throw new IllegalArgumentException("cannot sample empty range");
        long range = high - low + 1; // wrapping, as u64
        if (range == 0) return nextU64();
        long v = nextU64();
        long result = Math.unsignedMultiplyHigh(v, range);
        long lo = v * range;
        if (Long.compareUnsigned(lo, -range) > 0) {
            long newHi = Math.unsignedMultiplyHigh(nextU64(), range);
            if (Long.compareUnsigned(lo + newHi, lo) < 0) result++; // lo.checked_add(new_hi) overflowed
        }
        return low + result;
    }

    /** {@code random_range(..len)} for usize, which samples a u32 while the bound fits one. */
    int index(int len) {
        if (len <= 0) throw new IllegalArgumentException("cannot sample empty range");
        return (int) u32Inclusive(len - 1L);
    }

    /** {@code random_bool(p)}. */
    boolean chance(double p) {
        if (p == 1.0) return true;
        if (!(p >= 0.0 && p < 1.0)) throw new IllegalArgumentException("p is outside [0.0, 1.0]");
        long pInt = toU64(p * SCALE);
        return Long.compareUnsigned(nextU64(), pInt) < 0;
    }

    /** Rust's saturating {@code f64 as u64}. */
    private static long toU64(double d) {
        if (d <= 0) return 0;
        if (d >= SCALE) return -1L;
        if (d < 0x1p63) return (long) d;
        return (long) (d - 0x1p63) ^ Long.MIN_VALUE;
    }

    /** {@code IndexedRandom::choose}. */
    <T> T pick(List<T> items) { return items.get(index(items.size())); }

    <T> T pick(T[] items) { return items[index(items.length)]; }

    /** {@code SliceRandom::shuffle}: Durstenfeld with IncreasingUniform's batched draws. */
    <T> void shuffle(List<T> items) {
        int len = items.size();
        if (len <= 1) return;
        long n = 0; // IncreasingUniform::new(rng, 0): chunk_remaining starts at 1
        long chunk = 0;
        int chunkRemaining = 1;
        for (int i = 0; i < len; i++) {
            long nextN = n + 1;
            int nextRemaining;
            if (chunkRemaining == 0) {
                long[] bound = bound(nextN);
                chunk = u32Inclusive(bound[0] - 1);
                nextRemaining = (int) bound[1] - 1;
            } else {
                nextRemaining = chunkRemaining - 1;
            }
            int pickIndex;
            if (nextRemaining == 0) {
                pickIndex = (int) chunk;
            } else {
                pickIndex = (int) (chunk % nextN);
                chunk /= nextN;
            }
            chunkRemaining = nextRemaining;
            n = nextN;
            java.util.Collections.swap(items, i, pickIndex);
        }
    }

    /** increasing_uniform.rs calculate_bound_u32: the largest product m*(m+1)*... that fits a u32, and its factor count. */
    private static long[] bound(long m) {
        long product = m;
        long current = m + 1;
        while (true) {
            long p = product * current;
            if (p > 0xFFFF_FFFFL) return new long[] {product, current - m};
            product = p;
            current++;
        }
    }

    /** {@code (0..bytes).map(|_| format!("{:02x}", next_u32() as u8))}. */
    String hex(int bytes) {
        StringBuilder sb = new StringBuilder(bytes * 2);
        for (int i = 0; i < bytes; i++) sb.append(String.format("%02x", nextU32() & 0xff));
        return sb.toString();
    }
}
