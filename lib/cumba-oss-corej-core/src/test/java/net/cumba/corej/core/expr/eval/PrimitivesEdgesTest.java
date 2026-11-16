package net.cumba.corej.core.expr.eval;

import static net.cumba.corej.core.expr.eval.VectorLayerTest.col;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.BitSet;
import java.util.List;
import java.util.Set;
import net.cumba.datatable.IColumnReader;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;
import net.cumba.datatable.values.MissingValue;
import org.junit.jupiter.api.Test;

/**
 * Edge pins for {@link Primitives}: the per-call date memo totals, the full-scan freeze of a
 * computed right operand, the leading-{@code T} date part, the STRING-typed list element that
 * {@code is_integer} / {@code is_numeric} judge as text, the confirmed textual fast path of numeric
 * membership, a list operand of {@code contains}, a tuple's component keys, the present-NaN box
 * fallback of the typed membership / equality reads, and {@link Primitives.CellNumbers}' value
 * semantics.
 */
class PrimitivesEdgesTest
{

    private static BitSet bits(int... rows)
    {
        BitSet bs = new BitSet();
        for (int r : rows)
        {
            bs.set(r);
        }
        return bs;
    }


    /**
     * The public {@code date_*} comparison adds BOTH of its per-call memos to the totals once it is
     * done (HS-T9): three rows of character dates against a character constant look each side up
     * three times, so the lookup total grows by exactly six and the build total by the distinct
     * texts of both sides.
     */
    @Test
    void dateComparisonRecordsBothSideMemos()
    {
        IDataTable t = MockTable.of().col("L", "2020-01-15", "2020-01-15", "2020-01-16").build();
        long lookups = IsoDateComparison.memoLookups();
        long builds = IsoDateComparison.memoBuilds();
        BitSet out = Primitives.dateComparison(col(t, "L"), ConstVector.of("2020-01-15"), 3, 1,
                false, false);
        assertEquals(bits(2), out);
        assertEquals(6, IsoDateComparison.memoLookups() - lookups,
                "both memos' lookups are recorded");
        assertEquals(3, IsoDateComparison.memoBuilds() - builds,
                "two left texts and one right text are built and recorded");
    }


    /**
     * {@code ==} prepares its LEFT operand for a full scan (unit 2): a lazy computed left side read
     * once per row in row order ends frozen, holding no row memo.
     */
    @Test
    void equalityFreezesAComputedLeftOperandInsteadOfMemoisingIt()
    {
        int rows = ComputedVector.FULL_SCAN_FREEZE_MIN_ROWS;
        ComputedVector lhs = new ComputedVector(rows, DataValueType.LONG, r -> (long) (r % 3));
        BitSet out = Primitives.equality(lhs, ConstVector.of(1L), rows, false, false, false, false);
        assertEquals(rows / 3, out.cardinality());
        assertTrue(out.get(1) && !out.get(0) && !out.get(2));
        assertNotNull(lhs.scanForm(), "the left operand froze as it was read");
        assertFalse(lhs.hasRowMemo(), "and kept no row memo");
    }


    /**
     * A bare time written with its leading {@code 'T'} has NO date part (the part before the
     * {@code 'T'} is empty): {@code date_part} on it is UNDEFINED — the plain operator stays silent
     * and the negated one fires — rather than the whole text read as a date part.
     */
    @Test
    void leadingTTimeHasNoDatePart()
    {
        ConstVector time = ConstVector.of("T10:00");
        assertEquals(bits(),
                Primitives.datePartComparison(time, ConstVector.of("T10:00"), 1, false, false));
        assertEquals(bits(0),
                Primitives.datePartComparison(time, ConstVector.of("T10:00"), 1, false, true));
    }


    /**
     * G-206: a STRING-typed list element ({@code DataValues.of}) whose double parses is judged as
     * TEXT — {@code " 150"} is neither an integer nor numeric — while the same element without the
     * blank is both.
     */
    @Test
    void stringTypedElementIsJudgedAsText()
    {
        ConstVector padded = ConstVector.of(" 150");
        assertEquals(DataValueType.STRING, padded.value(0).cell().getType());
        assertEquals(bits(), Primitives.isInteger(padded, 1));
        assertEquals(bits(), Primitives.isNumeric(padded, 1, false));
        assertEquals(bits(0), Primitives.isNumeric(padded, 1, true));
        assertEquals(bits(0), Primitives.isInteger(ConstVector.of("150"), 1));
        assertEquals(bits(0), Primitives.isNumeric(ConstVector.of("150"), 1, false));
    }


    /**
     * The textual fast path of numeric membership is only CONFIRMED: {@code 5e-14} renders
     * {@code "0"}, so its rendering hits the member {@code "0"}, yet the number does not equal 0 —
     * it is no member. A value that does equal its rendering's member stays one.
     */
    @Test
    void renderingHitIsConfirmedNumerically()
    {
        IDataTable t = MockTable.of().colDouble("D", 5e-14, 1.0).build();
        ColumnVector d = col(t, "D");
        assertEquals("0", d.cell(0).getValueAsString());
        assertFalse(Primitives.isMember(d.cell(0), Set.of("0")));
        assertTrue(Primitives.isMember(d.cell(1), Set.of("1")));
    }


    /**
     * A numeric-typed cell is judged by its NUMBER, never by its rendering:
     * {@code 4.99999999999999} renders {@code "5"} (the 12-digit cleaning), yet it is not an
     * integer; it is numeric.
     */
    @Test
    void numericCellIsJudgedByItsNumberNotItsRendering()
    {
        IDataTable t = MockTable.of().colDouble("D", 4.99999999999999, 5.0).build();
        ColumnVector d = col(t, "D");
        assertEquals("5", d.cell(0).getValueAsString());
        assertEquals(bits(1), Primitives.isInteger(d, 2));
        assertEquals(bits(0, 1), Primitives.isNumeric(d, 2, false));
    }


    /**
     * A present numeric-typed NaN (a {@code DataValues.of} element; no column holds one) takes the
     * text path, which rejects {@code "NaN"}: neither an integer nor numeric.
     */
    @Test
    void presentNumericNaNIsNeitherIntegerNorNumeric()
    {
        ConstVector nan = ConstVector.ofCell(DataValueType.DOUBLE, DataValues.of(Double.NaN));
        assertEquals(bits(), Primitives.isInteger(nan, 1));
        assertEquals(bits(), Primitives.isNumeric(nan, 1, false));
        assertEquals(bits(0), Primitives.isNumeric(nan, 1, true));
    }


    /**
     * {@code upper(X) in L} with a per-row list {@code L}: each row is probed against ITS OWN row's
     * members — a second, different list is folded afresh, never answered by the previous row's
     * set.
     */
    @Test
    void foldMembershipProbesEachRowsOwnList()
    {
        ComputedVector bound = new ComputedVector(3, DataValueType.STRING,
                r -> r == 1 ? List.of("B") : List.of("A"));
        assertEquals(bits(0, 2),
                Primitives.foldMembership(ConstVector.of("a"), bound, true, 3, false));
        assertEquals(bits(1), Primitives.foldMembership(ConstVector.of("a"), bound, true, 3, true));
    }


    /** A tuple member is the list of its components' keys, nested lists included. */
    @Test
    void tupleComponentKeysEachComponent()
    {
        Object key = Primitives.tupleComponent(List.of("A", List.of("B", "C")));
        assertEquals(List.of(Primitives.keyComponent("A"),
                List.of(Primitives.keyComponent("B"), Primitives.keyComponent("C"))), key);
    }

    // -------------------------------------------------------------------------
    // The typed reads' present-NaN fallback
    // -------------------------------------------------------------------------


    /** A DIRECT DOUBLE reader that reads a present NaN — boxed as the given cell. */
    private static IColumnReader presentNaN(IDataValue box)
    {
        return new IColumnReader()
        {

            @Override
            public DataValueType type()
            {
                return DataValueType.DOUBLE;
            }


            @Override
            public boolean isMissing(long aRow)
            {
                return false;
            }


            @Override
            public MissingValue missingValue(long aRow)
            {
                throw new IllegalStateException("present");
            }


            @Override
            public double doubleValue(long aRow)
            {
                return Double.NaN;
            }


            @Override
            public long longValue(long aRow)
            {
                throw new IllegalStateException("a DOUBLE reader");
            }


            @Override
            public String stringValue(long aRow)
            {
                throw new IllegalStateException("a DOUBLE reader");
            }


            @Override
            public IDataValue value(long aRow)
            {
                return box;
            }


            @Override
            public Kind kind()
            {
                return Kind.DIRECT;
            }
        };
    }


    /**
     * A present NaN no value class holds is judged from its BOX by the typed membership read, in
     * both directions: the box {@code "A"} is a member of {@code {A}} and not of {@code {B}}.
     */
    @Test
    void memberRowJudgesAPresentNaNByItsBox()
    {
        IColumnReader reader = presentNaN(DataValues.of("A"));
        assertTrue(new Primitives.MemberProbe(Primitives.MemberSet.ofStrings(Set.of("A")))
                .memberRow(reader, DataValueType.DOUBLE, 0));
        assertFalse(new Primitives.MemberProbe(Primitives.MemberSet.ofStrings(Set.of("B")))
                .memberRow(reader, DataValueType.DOUBLE, 0));
    }


    /** The same fallback in the typed {@code ==} read: the box decides, both directions. */
    @Test
    void equalsRowJudgesAPresentNaNByItsBox()
    {
        IColumnReader reader = presentNaN(DataValues.of("A"));
        assertTrue(new Primitives.ConstTarget(TypedValue.resolved(DataValueType.STRING, "A"), false,
                false, false).equalsRow(reader, DataValueType.DOUBLE, 0));
        assertFalse(new Primitives.ConstTarget(TypedValue.resolved(DataValueType.STRING, "B"),
                false, false, false).equalsRow(reader, DataValueType.DOUBLE, 0));
    }

    // -------------------------------------------------------------------------
    // CellNumbers — a value
    // -------------------------------------------------------------------------


    /**
     * The numeric cell members are sorted and de-duplicated once, so two sets built from the same
     * numbers in another order, or with repeats, are EQUAL, hash alike and print alike.
     */
    @Test
    void cellNumbersAreSortedAndDeduplicated()
    {
        Primitives.CellNumbers a = Primitives.CellNumbers.of(List.of(2.0, 1.0, 2.0, 1.0),
                Set.of("x"));
        Primitives.CellNumbers b = Primitives.CellNumbers.of(List.of(1.0, 2.0), Set.of("x"));
        assertEquals(b, a);
        assertEquals(b.hashCode(), a.hashCode());
        assertEquals("CellNumbers[1.0, 2.0][x]", a.toString());
    }


    /** Equality is by value, number for number AND text for text. */
    @Test
    void cellNumbersEqualityComparesValuesAndTexts()
    {
        Primitives.CellNumbers a = Primitives.CellNumbers.of(List.of(1.0), Set.of("x"));
        assertEquals(a, a);
        assertNotEquals(a, Primitives.CellNumbers.of(List.of(3.0), Set.of("x")));
        assertNotEquals(a, Primitives.CellNumbers.of(List.of(1.0), Set.of("y")));
        assertNotEquals(a, "CellNumbers[1.0][x]");
    }


    /**
     * {@code hashCode} is total: a member whose array hash is exactly zero (the subnormal whose
     * bits are {@code 0xFFFFFFE1}, element hash {@code -31}) still hashes, and the set holding it
     * is found in a hash set.
     */
    @Test
    void cellNumbersHashIsTotal()
    {
        double subnormal = Double.longBitsToDouble(0xFFFFFFE1L);
        assertEquals(0, java.util.Arrays.hashCode(new double[]
        {
                subnormal
        }));
        Primitives.CellNumbers a = Primitives.CellNumbers.of(List.of(subnormal), Set.of());
        Primitives.CellNumbers b = Primitives.CellNumbers.of(List.of(subnormal), Set.of());
        assertEquals(a.hashCode(), b.hashCode());
        assertTrue(new java.util.HashSet<>(List.of(a)).contains(b));
    }
}
