package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import org.junit.jupiter.api.Test;

/**
 * Edge pins for {@link IsoDateComparison.SideMemo}'s slot spreading (HS-3): the slot mixes the
 * hash's HIGH half into its low bits, so two texts whose hashes agree in the low six bits only keep
 * separate slots and each is built once however often the two alternate.
 */
class IsoDateComparisonEdgesTest
{

    /**
     * {@code 2020-01-01} and {@code 2020-03-03} share their hashes' low six bits but not the mixed
     * slot: four alternating reads build two {@link IsoDateComparison.Side}s.
     */
    @Test
    void alternatingTextsWithEqualLowHashBitsBuildOnceEach()
    {
        String a = "2020-01-01";
        String b = "2020-03-03";
        int mask = IsoDateComparison.SideMemo.SLOTS - 1;
        assertEquals(a.hashCode() & mask, b.hashCode() & mask, "the low bits agree");
        assertNotEquals((a.hashCode() ^ (a.hashCode() >>> 16)) & mask,
                (b.hashCode() ^ (b.hashCode() >>> 16)) & mask, "the mixed slots differ");
        IsoDateComparison.SideMemo memo = new IsoDateComparison.SideMemo();
        for (int i = 0; i < 4; i++)
        {
            memo.side(a);
            memo.side(b);
        }
        assertEquals(8, memo.lookups());
        assertEquals(2, memo.builds());
    }
}
