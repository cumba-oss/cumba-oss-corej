package net.cumba.corej.core.expr.eval;

import static net.cumba.corej.core.expr.eval.VectorLayerTest.col;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.BitSet;
import java.util.List;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;

/**
 * Edge pins for the small vectors: a {@link ListVector}'s row count, a {@link ColumnVector} as a
 * cell carrier ({@link Vector#carriesCells}), and {@link BoolListVector}'s size estimate — 64 bytes
 * plus each bit set's words and 16, plus a flattened vector's offsets (4 bytes each) and 16 (review
 * RB7a L6).
 */
class VectorEdgesTest
{

    /** A list vector spans the rows it was built for. */
    @Test
    void listVectorRowCount()
    {
        assertEquals(3, ListVector.unmemoised(3, List.of(ConstVector.of("A"))).rowCount());
    }


    /** A column vector's every carrier is its column's cell carrier. */
    @Test
    void columnVectorCarriesCells()
    {
        IDataTable t = MockTable.of().col("X", "a").build();
        assertTrue(col(t, "X").carriesCells());
    }


    /** Columns form: 64 plus, per column, its words and 16. */
    @Test
    void boolListColumnsEstimate()
    {
        BitSet a = new BitSet(128);
        a.set(100);
        BitSet b = new BitSet(1024);
        b.set(1000);
        long expected = 64 + a.size() / 8L + 16 + b.size() / 8L + 16;
        assertEquals(expected, BoolListVector.ofColumns(2, List.of(a, b)).estimatedBytes());
    }


    /** Flattened form: 64 plus the elements' words and 16 plus four bytes an offset and 16. */
    @Test
    void boolListFlattenedEstimate()
    {
        BitSet elements = new BitSet(256);
        elements.set(0);
        elements.set(3);
        int[] offsets =
        {
                0, 2, 4
        };
        long expected = 64 + elements.size() / 8L + 16 + offsets.length * 4L + 16;
        assertEquals(expected, BoolListVector.flattened(2, offsets, elements).estimatedBytes());
    }
}
