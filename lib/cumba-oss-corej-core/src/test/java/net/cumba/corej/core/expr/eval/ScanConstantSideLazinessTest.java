package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.BitSet;
import java.util.List;
import java.util.Set;
import net.cumba.corej.core.exec.RealTables;
import net.cumba.corej.core.expr.eval.Primitives.MemberSet;
import net.cumba.datatable.IColumnReader;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.IDataTableColumn;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;
import net.cumba.datatable.values.MissingValue;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-merged-table-scan-operators} review M1 / L1: the constant side of {@code in} and
 * {@code ==} is prepared once per call <b>and only when a row needs it</b>. Parsing a text that is
 * not a number costs a {@code NumberFormatException} with its stack trace (0.87 % of the sdtm-big
 * R2 allocation at P5, all on STRING columns), and a STRING column's call never reads the parse:
 * its rows are judged by their text. So a STRING-only call parses no member and decodes no target
 * double — on the reader route and on the boxed scan — while a DOUBLE column's present row does
 * (the flag is read, not assumed). Byte-identical in both engine twins.
 */
class ScanConstantSideLazinessTest
{

    private static final int ROWS = 5;

    /** STRING, DOUBLE and an all-missing DOUBLE column, as buffers ({@code DIRECT} readers). */
    private static final IDataTable TABLE = RealTables.of("T").str("S", "A", "0", "", "5", "abc")
            .typed("D", DataValueType.DOUBLE, 0.0, 5.0, MissingValue.MIS, 1.5, 17.0)
            .typed("M", DataValueType.DOUBLE, MissingValue.MIS, MissingValue.MIS_A,
                    MissingValue.MIS, MissingValue.MIS, MissingValue.MIS)
            .build();

    /** Members that parse and members that do not. */
    private static final MemberSet MEMBERS = MemberSet.ofStrings(Set.of("A", "0", "Y", "5.0"));

    private static ColumnVector column(String name)
    {
        int index = TABLE.getMetaData().getColumnIndex(name);
        return new ColumnVector(name, TABLE.getColumn(index),
                TABLE.getMetaData().getColumn(index).getType());
    }


    /** The STRING column behind the default ({@code SLOW}) reader: the boxed scan. */
    private static ColumnVector boxedStrings()
    {
        IDataTableColumn real = TABLE.getColumn(0);
        IDataTableColumn slow = new IDataTableColumn()
        {

            @Override
            public long getRowCount()
            {
                return real.getRowCount();
            }


            @Override
            public Object getValue(long aRow)
            {
                return real.getValue(aRow);
            }


            @Override
            public IDataValue getDataValue(long aRow)
            {
                return real.getDataValue(aRow);
            }
        };
        assertNotEquals(IColumnReader.Kind.DIRECT, slow.reader().kind(),
                "the boxed scan is what this column exercises");
        return new ColumnVector("S", slow, DataValueType.STRING);
    }


    private static List<ColumnVector> stringColumns()
    {
        ColumnVector direct = column("S");
        assertEquals(IColumnReader.Kind.DIRECT, direct.column().reader().kind(),
                "the reader route is what this column exercises");
        return List.of(direct, boxedStrings());
    }


    @Test
    void aStringColumnsMembershipParsesNoMember()
    {
        for (ColumnVector strings : stringColumns())
        {
            for (boolean negate : new boolean[]
            {
                    false, true
            })
            {
                Primitives.MemberProbe probe = new Primitives.MemberProbe(MEMBERS);
                BitSet rows = Primitives.membership(strings, probe, ROWS, negate);
                assertEquals(Primitives.membership(strings, MEMBERS, ROWS, negate), rows,
                        "the same verdict through the seam");
                assertFalse(probe.isPrepared(), strings.column().reader().kind()
                        + " STRING: a STRING-only call parses no member");
            }
        }
        Primitives.MemberProbe allMissing = new Primitives.MemberProbe(MEMBERS);
        Primitives.membership(column("M"), allMissing, ROWS, false);
        assertFalse(allMissing.isPrepared(), "no present numeric probe, no parse");
        Primitives.MemberProbe numeric = new Primitives.MemberProbe(MEMBERS);
        assertEquals(BitSet.valueOf(new long[]
        {
                0b00011L
        }), Primitives.membership(column("D"), numeric, ROWS, false), "0 and 5 are members");
        assertTrue(numeric.isPrepared(), "a present DOUBLE row parses the members, once");
    }


    @Test
    void aStringColumnsEqualityDecodesNoTargetDouble()
    {
        for (ColumnVector strings : stringColumns())
        {
            for (String text : List.of("A", "abc", "", "INFINITY"))
            {
                for (boolean caseInsensitive : new boolean[]
                {
                        false, true
                })
                {
                    Primitives.ConstTarget target = new Primitives.ConstTarget(
                            ConstVector.of(text).typed(), caseInsensitive, false, false);
                    BitSet rows = Primitives.equality(strings, target, ROWS, false);
                    assertEquals(
                            Primitives.equality(strings, ConstVector.of(text), ROWS, false,
                                    caseInsensitive, false, false),
                            rows, "the same verdict through the seam");
                    assertFalse(target.isDecoded(),
                            strings.column().reader().kind() + " STRING == \"" + text + "\" ci="
                                    + caseInsensitive + ": no target double decoded");
                }
            }
        }
        Primitives.ConstTarget allMissing = new Primitives.ConstTarget(ConstVector.of("A").typed(),
                false, false, false);
        Primitives.equality(column("M"), allMissing, ROWS, false);
        assertFalse(allMissing.isDecoded(), "no present row, no decode");
        Primitives.ConstTarget numeric = new Primitives.ConstTarget(ConstVector.of("A").typed(),
                false, false, false);
        assertEquals(new BitSet(), Primitives.equality(column("D"), numeric, ROWS, false),
                "no number equals \"A\" (review L2)");
        assertTrue(numeric.isDecoded(), "a present DOUBLE row decodes the target, once");
    }
}
