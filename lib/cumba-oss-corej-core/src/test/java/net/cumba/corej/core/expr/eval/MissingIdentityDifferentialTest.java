package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.values.DataValueBoolean;
import net.cumba.datatable.values.DataValueDouble;
import net.cumba.datatable.values.DataValueLong;
import net.cumba.datatable.values.DataValueMissing;
import net.cumba.datatable.values.DataValueString;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;
import net.cumba.datatable.values.MissingValue;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-bugfix-datavalues-missing-contract} T4 (B4, DM-D6, DM-D9):
 * {@link TypedValue#missingIdentityOf} asks {@code isMissingOrInvalid()} first and reads the value
 * only of a missing cell — exact against a frozen copy of the value-first order it replaced, for
 * every {@link MissingValue} constant ({@code MIS_ERROR}, {@code MIS_UNKNOWN} and the NaN kinds
 * named) through every encoding the engine reads, a bare {@code NaN}, the present cells, and the
 * test fakes' shapes.
 *
 * <p>
 * Sensitivity: the one input where the two orders differ is a cell that breaks
 * {@code IDataValue.isMissingOrInvalid()}'s obligation (a {@code MissingValue} value answering
 * {@code false}) — asserted, so a green here is the orders agreeing, not the test being unable to
 * see a difference. Such a cell no longer exists in the engine ({@code DataValues.of} refuses a
 * {@code MissingValue}; {@code IsMissingOrInvalidOverrideRosterTest}).
 * </p>
 */
class MissingIdentityDifferentialTest
{

    /** The value-first order before B4, frozen as the oracle. */
    private static @Nullable MissingValue oldOrder(IDataValue cell)
    {
        if (cell.getValue() instanceof MissingValue m)
        {
            return m;
        }
        if (cell.isMissingOrInvalid())
        {
            double d = cell.getValueAsDouble();
            return Double.isNaN(d) ? MissingValue.forNaN(d) : MissingValue.MIS;
        }
        return null;
    }


    /** A present text cell answering {@code isMissingOrInvalid()} false (VectorCellTest's fake). */
    private static IDataValue presentFake()
    {
        return new IDataValue()
        {

            @Override
            public Object getValue()
            {
                return "v";
            }


            @Override
            public DataValueType getType()
            {
                return DataValueType.STRING;
            }


            @Override
            public boolean isMissingOrInvalid()
            {
                return false;
            }
        };
    }


    /** A missing cell without a marker (ScanRouteFixtures' fake): {@code MIS} either way. */
    private static IDataValue markerlessMissingFake()
    {
        return new IDataValue()
        {

            @Override
            public Object getValue()
            {
                return "markerless";
            }


            @Override
            public DataValueType getType()
            {
                return DataValueType.DOUBLE;
            }


            @Override
            public double getValueAsDouble()
            {
                return 0.0;
            }


            @Override
            public boolean isMissingOrInvalid()
            {
                return true;
            }
        };
    }


    /** Every cell of every encoding, present and missing. */
    private static List<IDataValue> cells()
    {
        List<IDataValue> out = new ArrayList<>();
        MissingValue[] all = MissingValue.values();
        Object[] dbl = new Object[all.length];
        Object[] lng = new Object[all.length];
        Object[] str = new Object[all.length];
        Object[] nan = new Object[all.length];
        for (int i = 0; i < all.length; i++)
        {
            MissingValue m = all[i];
            out.add(new DataValueMissing(m));
            out.add(new DataValueDouble(m.asDouble()));
            out.add(DataValues.missing(m));
            dbl[i] = m;
            lng[i] = m;
            str[i] = m;
            nan[i] = m.asDouble();
        }
        // a real datatable column of each type, through the public API (an overlay view)
        IDataTable t = MissingCellTables.of("T").dbl("D", dbl).lng("L", lng).str("S", str)
                .dbl("N", nan).build();
        for (int c = 0; c < 4; c++)
        {
            for (int r = 0; r < all.length; r++)
            {
                out.add(t.getDataValue(r, c));
            }
        }
        out.add(new DataValueDouble(Double.NaN));
        // present cells
        out.add(new DataValueDouble(1.5));
        out.add(new DataValueDouble(Double.POSITIVE_INFINITY));
        out.add(new DataValueLong(7L));
        out.add(new DataValueLong(100_000L));
        out.add(new DataValueString("x"));
        out.add(new DataValueString(""));
        out.add(new DataValueString(".A"));
        out.add(new DataValueBoolean(true));
        out.add(DataValues.number(3L));
        out.add(DataValues.number(2.5));
        out.add(DataValues.rendered(4.0, "4"));
        out.add(DataValues.of("NA"));
        out.add(DataValues.of(false));
        out.add(DataValues.of(List.of("a", MissingValue.MIS_A)));
        IDataTable present = MissingCellTables.of("P").dbl("D", 2.5).lng("L", 3L).str("S", "s")
                .build();
        for (int c = 0; c < 3; c++)
        {
            out.add(present.getDataValue(0, c));
        }
        out.add(presentFake());
        out.add(markerlessMissingFake());
        return out;
    }


    @Test
    void theReorderAnswersTheOldIdentityForEveryEncoding()
    {
        List<IDataValue> cells = cells();
        int missing = 0;
        for (IDataValue cell : cells)
        {
            MissingValue expected = oldOrder(cell);
            assertSame(expected, TypedValue.missingIdentityOf(cell),
                    () -> cell.getClass().getName() + " " + cell);
            if (expected != null)
            {
                missing++;
            }
        }
        // 3 encodings + 4 table columns per constant, the bare NaN, the markerless fake
        assertEquals(7 * MissingValue.values().length + 2, missing);
    }


    /** DM-D9, named: the error, the unknown and the non-finite kinds keep their identity. */
    @Test
    void theDoctrineConstantsKeepTheirIdentity()
    {
        for (MissingValue m : List.of(MissingValue.MIS_ERROR, MissingValue.MIS_UNKNOWN,
                MissingValue.NAN, MissingValue.NA, MissingValue.POS_INF, MissingValue.NEG_INF,
                MissingValue.MIS))
        {
            assertSame(m, TypedValue.missingIdentityOf(new DataValueMissing(m)), m::name);
            assertSame(m, TypedValue.missingIdentityOf(DataValues.missing(m)), m::name);
            assertSame(MissingValue.forNaN(m.asDouble()),
                    TypedValue.missingIdentityOf(new DataValueDouble(m.asDouble())), m::name);
        }
        assertSame(MissingValue.MIS, TypedValue.missingIdentityOf(new DataValueDouble(Double.NaN)),
                "a bare NaN is the generic missing (BNM N1)");
        assertNull(TypedValue.missingIdentityOf(new DataValueDouble(1.5)));
    }


    /**
     * Sensitivity arm: a cell breaking the obligation (value {@code MIS_A}, "not missing") is where
     * the two orders differ — the value-first oracle answers {@code MIS_A}, the reorder present.
     */
    @Test
    void theOrdersDifferOnlyOnACellBreakingTheObligation()
    {
        IDataValue breach = new IDataValue()
        {

            @Override
            public Object getValue()
            {
                return MissingValue.MIS_A;
            }


            @Override
            public DataValueType getType()
            {
                return DataValueType.STRING;
            }


            @Override
            public boolean isMissingOrInvalid()
            {
                return false;
            }
        };
        assertSame(MissingValue.MIS_A, oldOrder(breach));
        assertNotEquals(oldOrder(breach), TypedValue.missingIdentityOf(breach));
        assertTrue(
                cells().stream().noneMatch(
                        c -> c.getValue() instanceof MissingValue && !c.isMissingOrInvalid()),
                "no input of the differential breaks the obligation");
    }
}
