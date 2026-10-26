package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.BitSet;
import java.util.List;
import net.cumba.corej.core.expr.eval.BoolListVector;
import net.cumba.corej.core.expr.eval.ComputedVector;
import net.cumba.corej.core.expr.eval.ConstVector;
import net.cumba.corej.core.expr.eval.ListVector;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.datatable.values.DataValueType;
import org.junit.jupiter.api.Test;

/**
 * The soft cache's size estimate ({@code PLAN-corej-memory-footprint} §2.3, review MED-3): what it
 * must get right is the order of magnitude per entry kind — a BitSet its words, a constant nothing
 * per row, a materialised computed vector {@code rows × 110} (+80 for a STRING one's interner
 * entries), a frozen one far less, a list the sum of its elements.
 */
class SizeEstimateTest
{

    private static final long OVERHEAD = SizeEstimate.ENTRY_OVERHEAD;

    @Test
    void aBitSetIsItsWords()
    {
        BitSet bits = new BitSet(1 << 16);
        bits.set((1 << 16) - 1);
        assertEquals(OVERHEAD + bits.size() / 8L, SizeEstimate.of(bits));
    }


    @Test
    void aConstantOrAnUnknownObjectIsTheOverheadOnly()
    {
        assertEquals(OVERHEAD, SizeEstimate.of(ConstVector.of("x")));
        assertEquals(OVERHEAD, SizeEstimate.of(new Object()));
    }


    @Test
    void aComputedVectorIsPerRowUnlessFrozen()
    {
        int rows = 10_000;
        ComputedVector numbers = new ComputedVector(rows, DataValueType.DOUBLE, r -> (double) r);
        ComputedVector text = new ComputedVector(rows, DataValueType.STRING, r -> "v" + r);
        assertEquals(OVERHEAD + rows * 110L + 64, SizeEstimate.of(numbers));
        assertEquals(OVERHEAD + rows * 190L + 64, SizeEstimate.of(text), "+80 per STRING row");
        Vector frozen = ComputedVector
                .storeForm(new ComputedVector(rows, DataValueType.STRING, r -> "v" + (r % 4)))
                .vector();
        long estimate = SizeEstimate.of(frozen);
        assertTrue(estimate < SizeEstimate.of(text) / 20,
                () -> "a frozen vector is its codes + levels: " + estimate);
    }


    @Test
    void aListIsTheSumOfItsElements()
    {
        ComputedVector a = new ComputedVector(100, DataValueType.DOUBLE, r -> (double) r);
        ComputedVector b = new ComputedVector(100, DataValueType.STRING, r -> "b" + r);
        ListVector list = new ListVector(100, List.of(a, b));
        assertEquals(OVERHEAD + SizeEstimate.of(a) + SizeEstimate.of(b), SizeEstimate.of(list));
    }


    /**
     * Review RB7a L6: a {@code list<boolean>} costs its bit sets (and, flattened, its row offsets),
     * never the bare overhead — {@link Vector} is sealed, and every shape is estimated. Red-first:
     * at {@code ad2ddcaf} a {@link BoolListVector} of 64 Ki rows was estimated at the 64 B
     * overhead.
     */
    @Test
    void aBooleanListIsItsBits()
    {
        int rows = 1 << 16;
        BitSet one = new BitSet(rows);
        one.set(rows - 1);
        BitSet two = new BitSet(rows);
        two.set(rows - 1);
        long estimate = SizeEstimate.of(BoolListVector.ofColumns(rows, List.of(one, two)));
        assertTrue(estimate >= OVERHEAD + 2L * (rows / 8),
                () -> "two 64 Ki-bit sets are estimated at " + estimate);
    }
}
