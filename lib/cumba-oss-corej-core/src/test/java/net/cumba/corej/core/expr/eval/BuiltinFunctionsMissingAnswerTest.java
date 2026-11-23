package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.ArrayList;
import java.util.List;
import net.cumba.corej.core.expr.eval.spi.BuiltinFunctions;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;
import net.cumba.datatable.values.MissingValue;
import org.junit.jupiter.api.Test;

/**
 * The missing answers of the VALUE functions (Pack CJ-2 W5, the RETVAL rows of
 * {@link BuiltinFunctions} and {@link Primitives#numConversion}): a missing input is answered with
 * that input's own missing, identity kept (D85c), and an input the function cannot read with the
 * computed {@code MIS} — in both cases a real missing CELL on the row, never {@code null} (the
 * never-null value doctrine; the javadocs say "never {@code null}"). A {@code null} answer would
 * read as a fresh {@code MIS} through {@link TypedValue#resolved}, so every row is asserted on its
 * {@link TypedValue#sourceCell()}.
 */
class BuiltinFunctionsMissingAnswerTest
{

    private static final IDataValue MIS_A = DataValues.missing(MissingValue.MIS_A);

    private static Vector cells(Object... values)
    {
        return new ComputedVector(values.length, DataValueType.STRING, row -> values[row]);
    }


    /** The registered function over {@code args}, an absent optional parameter as {@code null}. */
    private static Vector call(String name, int rows, Vector... args)
    {
        List<Vector> bound = new ArrayList<>(List.of(args));
        FunctionDescriptor d = java.util.Objects.requireNonNull(FunctionRegistry.descriptor(name));
        while (bound.size() < d.parameters().size())
        {
            bound.add(null);
        }
        return (Vector) FunctionRegistryCalls.resolve(name).apply(EvalRun.ofRowCount(rows), bound);
    }


    /** The missing identity of row {@code row}, read from the real cell the row carries. */
    private static MissingValue missingOf(Vector out, int row)
    {
        IDataValue cell = out.value(row).sourceCell();
        assertNotNull(cell,
                "row " + row + ": a missing answer is a real (missing) cell, never null");
        return TypedValue.missingIdentityOf(cell);
    }


    @Test
    void charOfAnEmptyTextIsTheComputedMissing()
    {
        assertSame(MissingValue.MIS, missingOf(call("char", 1, cells("")), 0));
    }


    @Test
    void aNumericFunctionOfUnreadableTextIsTheComputedMissing()
    {
        Vector out = call("abs", 2, cells("abc", -2.0));
        assertSame(MissingValue.MIS, missingOf(out, 0));
        assertEquals(2.0, out.asDouble(1));
    }


    @Test
    void aDateComponentOfAnEmptyTextIsTheComputedMissing()
    {
        Vector out = call("year", 2, cells("", "2020-05-01"));
        assertSame(MissingValue.MIS, missingOf(out, 0));
        assertEquals(2020.0, out.asDouble(1));
    }


    /** {@code substring}'s start before 1 and its non-integral length are the computed missing. */
    @Test
    void anUnusableSubstringBoundIsTheComputedMissing()
    {
        assertSame(MissingValue.MIS, missingOf(call("substring", 1, cells("abc"), cells(0L)), 0));
        assertSame(MissingValue.MIS,
                missingOf(call("substring", 1, cells("abc"), cells(1L), cells(1.5)), 0));
        assertEquals("ab", call("substring", 1, cells("abc"), cells(1L), cells(2L)).asString(0));
    }


    /**
     * {@code duration_between}: a missing instant is that missing, a blank one the computed
     * missing; the duration hull bound of a missing operand is that missing, of an unpositionable
     * one the computed missing.
     */
    @Test
    void theDurationFamilyKeepsAMissingAndAnswersAnUnreadableInstantWithMis()
    {
        Vector between = call("duration_between", 2, cells(MIS_A, ""),
                cells("2020-01-01", "2020-01-01"));
        assertSame(MissingValue.MIS_A, missingOf(between, 0));
        assertSame(MissingValue.MIS, missingOf(between, 1));
        Vector bound = BuiltinFunctions.durationHullBound(3, cells(MIS_A, "junk", "P1D"), true,
                false);
        assertSame(MissingValue.MIS_A, missingOf(bound, 0));
        assertSame(MissingValue.MIS, missingOf(bound, 1));
        assertEquals("P1D", bound.asString(2));
    }


    /** {@code len} in bytes under an encoding no charset names answers missing on every row. */
    @Test
    void aByteLengthUnderAnUnknownEncodingIsMissing()
    {
        Vector out = call("len", 2, cells("abc", "d"), ConstVector.of("bytes"),
                ConstVector.of("NO-SUCH-ENCODING"));
        ConstVector constant = assertInstanceOf(ConstVector.class, out);
        assertSame(MissingValue.MIS, constant.value(0).missing());
        assertEquals(3L, ((Number) call("len", 1, cells("abc"), ConstVector.of("bytes"),
                ConstVector.of("UTF-8")).value(0).present()).longValue());
    }


    @Test
    void numOfUnparsableTextIsTheComputedMissing()
    {
        Vector out = Primitives.numConversion(cells("abc", "5"), 2);
        assertSame(MissingValue.MIS, missingOf(out, 0));
        assertEquals(5.0, out.asDouble(1));
    }


    /**
     * An instant that cannot be placed on the calendar (present, non-blank, unreadable) answers the
     * computed missing — a real MIS cell, never a present empty text (CJ-2 W6).
     */
    @Test
    void aDurationBetweenAnUnpositionableInstantIsTheComputedMissing()
    {
        Vector between = call("duration_between", 3, cells("2020-XX", "2020-01-01", "2020-01-01"),
                cells("2020-01-02", "UNK", "2020-01-02"));
        assertSame(MissingValue.MIS, missingOf(between, 0));
        assertSame(MissingValue.MIS, missingOf(between, 1));
        assertEquals("PT1S/P1DT23H59M59S", between.asString(2));
    }


    /** A present empty text under a numeric function is the computed missing, never 0. */
    @Test
    void aNumericFunctionOfAPresentEmptyTextIsTheComputedMissing()
    {
        Vector out = call("abs", 2, cells("", -3.0));
        assertSame(MissingValue.MIS, missingOf(out, 0));
        assertEquals(3.0, out.asDouble(1));
    }
}
