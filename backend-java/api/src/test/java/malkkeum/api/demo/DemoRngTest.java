package malkkeum.api.demo;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/**
 * Vectors printed by rand 0.10.3 itself (a scratch crate: StdRng::seed_from_u64(DEMO_SEED), then the same calls in the
 * same order), plus rand's own StdRng::from_seed test vector. A Java demo load draws exactly what a Rust load draws.
 */
class DemoRngTest {
    @Test
    void fromSeedMatchesRandsOwnVector() {
        byte[] seed = new byte[32];
        byte[] head = {1, 0, 0, 0, 23, 0, 0, 0, (byte) 200, 1, 0, 0, (byte) 210, 30, 0, 0};
        System.arraycopy(head, 0, seed, 0, head.length);
        assertEquals(Long.parseUnsignedLong("10719222850664546238"), DemoRng.fromSeed(seed).nextU64());
    }

    @Test
    void everyDrawMatchesRustInOrder() {
        DemoRng r = DemoRng.seedFromU64(Demo.DEMO_SEED);
        long[] u32 = {2149729562L, 985985535L, 236371685L, 3856781270L, 4209632797L};
        for (long v : u32) assertEquals(v, r.nextU32());
        String[] u64 = {"5789261942143481779", "5839111458588934232", "13326478596754983524"};
        for (String v : u64) assertEquals(Long.parseUnsignedLong(v), r.nextU64());
        long[] small = {1, 2, -2, 2, 2, -1, -1, 1};
        for (long v : small) assertEquals(v, r.range(-2, 3));
        long[] big = {51009135117L, 645411855122L, 966424838536L, 606610933918L, 983944112865L, 425753883836L};
        for (long v : big) assertEquals(v, r.range(1, 999_999_999_999L));
        List<Integer> pool = IntStream.range(0, 13).boxed().toList();
        int[] picks = {0, 10, 9, 4, 9, 4, 2, 1, 8, 0};
        for (int v : picks) assertEquals(v, r.pick(pool));
        boolean[] bools = {true, false, false, true, false, true, false, true, true, false, false, true};
        for (boolean v : bools) assertEquals(v, r.chance(0.35));
        List<Integer> s25 = new ArrayList<>(IntStream.range(0, 25).boxed().toList());
        r.shuffle(s25);
        assertEquals(List.of(23, 0, 5, 9, 17, 8, 1, 21, 20, 14, 19, 22, 10, 16, 7, 18, 13, 12, 15, 3, 24, 4, 2, 11, 6), s25);
        List<Integer> s8 = new ArrayList<>(IntStream.range(0, 8).boxed().toList());
        r.shuffle(s8);
        assertEquals(List.of(7, 6, 2, 1, 0, 4, 3, 5), s8);
        assertEquals("5624bdd9cb066551f88fe08c", r.hex(12));
        long acc = 0;
        for (int i = 0; i < 1000; i++) {
            long v = i % 3 == 0 ? r.nextU32() : r.nextU64();
            acc = acc * 31 + v;
        }
        assertEquals(Long.parseUnsignedLong("2070436779313564932"), acc, "mixed widths across many refills");
    }
}
