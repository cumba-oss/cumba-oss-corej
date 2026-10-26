package net.cumba.corej.core.exec;

import java.util.BitSet;
import net.cumba.corej.core.expr.eval.BoolListVector;
import net.cumba.corej.core.expr.eval.ColumnVector;
import net.cumba.corej.core.expr.eval.ComputedVector;
import net.cumba.corej.core.expr.eval.ConstVector;
import net.cumba.corej.core.expr.eval.ListVector;
import net.cumba.corej.core.expr.eval.Vector;

/**
 * The retained-size estimate of one cross-rule cache entry, for the soft cache's byte budget
 * ({@code PLAN-corej-memory-footprint} §2.3, review MED-3). An estimate, not a measurement: what it
 * must get right is the order of magnitude, so an FT-sized materialised vector is never stored
 * against a 512 MB budget and a frozen one is.
 *
 * <ul>
 * <li>a {@link BitSet}: its words;</li>
 * <li>a {@link ColumnVector} / {@link ConstVector} (a pure call that answered its argument): a
 * constant, the vector holds no rows;</li>
 * <li>a {@link ListVector}: the sum of its elements;</li>
 * <li>a {@link ComputedVector}: {@link ComputedVector#estimatedBytes()} — codes plus levels when
 * frozen, otherwise {@code rows × 110} (the top of the measured 52–110 B per row), plus 80 per row
 * for a STRING vector's interner entries;</li>
 * <li>a {@link BoolListVector}: {@link BoolListVector#estimatedBytes()} — its bit sets and row
 * offsets;</li>
 * <li>anything else stored (no other kind is): a constant.</li>
 * </ul>
 * <p>
 * {@link Vector} is sealed, so the vector arm is an exhaustive switch: a new vector shape fails to
 * compile here until it is estimated (review RB7a L6 — an unknown shape used to cost the constant).
 * </p>
 */
final class SizeEstimate
{

    /** The fixed overhead counted for any entry: its slot, its reference, its key. */
    static final long ENTRY_OVERHEAD = 64;

    private SizeEstimate()
    {
    }


    /**
     * The estimate for {@code v}.
     *
     * @param v
     *            a stored entry: a {@code Vector} or a {@code BitSet}
     * @return the estimated retained bytes, never negative
     */
    static long of(Object v)
    {
        if (v instanceof BitSet bits)
        {
            return ENTRY_OVERHEAD + bits.size() / 8L;
        }
        if (v instanceof Vector vector)
        {
            return switch (vector)
            {
            case ColumnVector _,ConstVector _ -> ENTRY_OVERHEAD;
            case ComputedVector cv -> ENTRY_OVERHEAD + cv.estimatedBytes();
            case BoolListVector bools -> ENTRY_OVERHEAD + bools.estimatedBytes();
            case ListVector list ->
            {
                long sum = ENTRY_OVERHEAD;
                for (Vector element : list.elements())
                {
                    sum += of(element);
                }
                yield sum;
            }
            };
        }
        return ENTRY_OVERHEAD;
    }

}
