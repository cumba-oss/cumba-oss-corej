package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.List;
import net.cumba.datatable.INumericBuffer;
import net.cumba.datatable.values.DataValueString;
import net.cumba.datatable.values.DataValueType;
import org.junit.jupiter.api.Test;

/**
 * Edge pins for {@link ComputedVector}: the full-scan freeze at exactly its row floor, an
 * out-of-order read during a freeze, the freeze of a typed and of a carried vector, the memoised
 * typed cell read, the store form's cardinality cap and byte limit at their boundaries, a list's
 * store form label, and the size estimate of a frozen form — its codes packed at the narrowest
 * width the level count needs, plus its levels.
 */
class ComputedVectorEdgesTest
{

    private static final int FLOOR = ComputedVector.FULL_SCAN_FREEZE_MIN_ROWS;

    /** The codes a frozen form of {@code rows} rows over {@code levels} levels holds. */
    private static long codesBytes(int levels, int rows)
    {
        INumericBuffer c = INumericBuffer.forRange(0, Math.max(0, levels - 1L));
        c.setExpectedSize(rows);
        for (int r = 0; r < rows; r++)
        {
            c.addValue(r % levels);
        }
        return c.getEstimatedMemoryBytes();
    }


    /** A vector's row count is the one it was built with. */
    @Test
    void rowCountIsTheBuiltOne()
    {
        assertEquals(7, new ComputedVector(7, DataValueType.LONG, r -> (long) r).rowCount());
    }


    /** A full scan of EXACTLY the floor's row count freezes (the floor is inclusive). */
    @Test
    void fullScanAtTheFloorFreezes()
    {
        ComputedVector v = new ComputedVector(FLOOR, DataValueType.LONG, r -> (long) (r % 2));
        ComputedVector.prepareFullScan(v, FLOOR);
        for (int r = 0; r < FLOOR; r++)
        {
            v.value(r);
        }
        assertNotNull(v.scanForm());
    }


    /**
     * A read out of row order during a freeze continues as a memoised vector and answers the row it
     * was asked for.
     */
    @Test
    void outOfOrderReadDuringAFreezeAnswersTheRow()
    {
        ComputedVector v = new ComputedVector(FLOOR, DataValueType.LONG, r -> (long) r);
        ComputedVector.prepareFullScan(v, FLOOR);
        assertEquals(0L, v.value(0).present());
        assertEquals(5L, v.value(5).present());
        assertEquals(1L, v.value(1).present());
        assertNull(v.scanForm());
    }


    /** A typed vector freezes under a full scan, value for value. */
    @Test
    void typedVectorFreezesUnderAFullScan()
    {
        ComputedVector v = ComputedVector.typed(FLOOR, DataValueType.STRING,
                r -> new DataValueString(r % 2 == 0 ? "E" : "O"));
        ComputedVector.prepareFullScan(v, FLOOR);
        for (int r = 0; r < FLOOR; r++)
        {
            assertEquals(r % 2 == 0 ? "E" : "O", v.value(r).cell().getValueAsString());
        }
        assertNotNull(v.scanForm());
    }


    /** A carried vector freezes under a full scan, value for value. */
    @Test
    void carriedVectorFreezesUnderAFullScan()
    {
        ComputedVector v = ComputedVector.carried(FLOOR, DataValueType.LONG,
                r -> TypedValue.resolved(DataValueType.LONG, (long) (r % 3)));
        ComputedVector.prepareFullScan(v, FLOOR);
        for (int r = 0; r < FLOOR; r++)
        {
            assertEquals((long) (r % 3), v.value(r).present());
        }
        assertNotNull(v.scanForm());
    }


    /** A memoised typed vector's cell read produces each row once, however often it is read. */
    @Test
    void memoisedTypedCellReadProducesOnce()
    {
        int[] produced = new int[3];
        ComputedVector v = ComputedVector.typed(3, DataValueType.STRING, r ->
        {
            produced[r]++;
            return DataValues.of("V" + r);
        });
        assertEquals("V1", v.cell(1).getValueAsString());
        assertEquals("V1", v.cell(1).getValueAsString());
        assertEquals(1, produced[1]);
    }


    /**
     * A remapped and a carried vector read their cells through their carriers: row for row the
     * inner (or carried) value.
     */
    @Test
    void remappedAndCarriedCellReads()
    {
        ConstVector inner = ConstVector.of("X");
        ComputedVector remapped = ComputedVector.remapped(inner, 2, r -> 1 - r);
        assertEquals("X", remapped.cell(0).getValueAsString());
        ComputedVector carried = ComputedVector.carried(2, DataValueType.LONG,
                r -> TypedValue.resolved(DataValueType.LONG, (long) r));
        assertEquals(1.0, carried.cell(1).getValueAsDouble());
    }


    /**
     * The dictionary pays off up to half the rows as levels: four rows of two values compact, of
     * three values fall back on the cardinality.
     */
    @Test
    void cardinalityCapIsHalfTheRows()
    {
        ComputedVector two = new ComputedVector(4, DataValueType.LONG, r -> (long) (r % 2));
        assertEquals("compacted", ComputedVector.storeForm(two, Long.MAX_VALUE).form());
        ComputedVector three = new ComputedVector(4, DataValueType.LONG, r -> (long) (r % 3));
        assertEquals("fallback:cardinality",
                ComputedVector.storeForm(three, Long.MAX_VALUE).form());
    }


    /**
     * The materialised fallback is stored while its estimate plus the entry overhead is AT MOST the
     * limit ({@code 4 × 110 + 64} bytes plus {@code 64}): one byte less hands the vector back
     * uncached.
     */
    @Test
    void materialisedFallbackLimitIsInclusive()
    {
        long fits = 4 * 110L + 64 + 64;
        ComputedVector v = new ComputedVector(4, DataValueType.LONG, r -> (long) r);
        assertEquals("fallback:cardinality", ComputedVector.storeForm(v, fits).form());
        ComputedVector.Stored over = ComputedVector.storeForm(v, fits - 1);
        assertEquals("uncached:fallback:cardinality", over.form());
        assertSame(v, over.vector());
    }


    /**
     * A list's store form is {@code list} while every element is compacted or kept as it is, and
     * names the first other element form otherwise.
     */
    @Test
    void listStoreFormNamesAnElementFallback()
    {
        ComputedVector compactable = new ComputedVector(4, DataValueType.LONG, r -> (long) (r % 2));
        ComputedVector fallback = new ComputedVector(4, DataValueType.LONG, r -> (long) r);
        assertEquals("list",
                ComputedVector.storeForm(
                        ListVector.unmemoised(4, List.of(compactable, ConstVector.of("A"))),
                        Long.MAX_VALUE).form());
        assertEquals("list:fallback:cardinality", ComputedVector
                .storeForm(ListVector.unmemoised(4, List.of(compactable, fallback)), Long.MAX_VALUE)
                .form());
    }


    /**
     * A compacted form's estimate is its codes — packed for its level count — plus 96 bytes a level
     * plus 64; two levels pack at one bit a row, in a buffer sized for exactly the rows (1 000 rows
     * outgrow the buffer's initial capacity, so a grown buffer would be estimated larger).
     */
    @Test
    void compactedEstimateIsCodesPlusLevels()
    {
        int rows = 1000;
        ComputedVector v = new ComputedVector(rows, DataValueType.LONG, r -> (long) (r % 2));
        Vector stored = ComputedVector.storeForm(v, Long.MAX_VALUE).vector();
        assertEquals(codesBytes(2, rows) + 2 * 96 + 64, ((ComputedVector) stored).estimatedBytes());
    }


    /** A full scan's frozen form is estimated alike: its codes packed for two levels. */
    @Test
    void scanFrozenEstimateIsCodesPlusLevels()
    {
        ComputedVector v = new ComputedVector(FLOOR, DataValueType.LONG, r -> (long) (r % 2));
        ComputedVector.prepareFullScan(v, FLOOR);
        for (int r = 0; r < FLOOR; r++)
        {
            v.value(r);
        }
        ComputedVector frozen = v.scanForm();
        assertNotNull(frozen);
        assertEquals(codesBytes(2, FLOOR) + 2 * 96 + 64, frozen.estimatedBytes());
    }
}
