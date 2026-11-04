package net.cumba.corej.core.expr.eval;

import static net.cumba.corej.core.expr.eval.UntypedProjectionPins.invoke;
import static net.cumba.corej.core.expr.eval.UntypedProjectionPins.perRow;
import static net.cumba.corej.core.expr.eval.UntypedProjectionPins.type;
import static net.cumba.corej.core.expr.eval.UntypedProjectionPins.unchecked;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import net.cumba.datatable.values.DataValueDouble;
import net.cumba.datatable.values.DataValueString;
import org.junit.jupiter.api.Test;

/**
 * ⭐ {@code PLAN-retire-untyped-resolved-view} F3 — the <b>temporal comparisons</b>: the right
 * operand of the {@code date_*} / {@code time} / duration / date-part comparisons and of
 * {@code date_contains} / {@code time_contains}, and the {@code ties=} flag of the date extremes.
 * Every site read {@code missing()} first; its comparand is the ISO text of a cell (D102) and a
 * payload {@code Number} stays a number. Driven with every shape in both vector forms against a
 * textual and a NUMERIC left operand — the numeric one equal to the cleaned TEXT of
 * {@code cD:1000000.0000001} but not to its raw double, so a site that switches the comparand from
 * the text to the number (or back) moves a line. Roster recorded at {@code cumba-corej}
 * {@code d275606e}.
 */
class UntypedProjectionF3TemporalPinTest
{

    /** The cleaned text of {@code cD:1000000.0000001}, as a raw left double. */
    private static final double CLEANED = Double
            .parseDouble(new DataValueDouble(1000000.0000001).getValueAsString());

    @Test
    void theNumericLeftOperandSeparatesTheTextFromTheRawDouble()
    {
        // the pin's premise, asserted so a wrong pair reds here and not as a silent green
        assertNotEquals(1000000.0000001, CLEANED);
        assertEquals(new DataValueDouble(CLEANED).getValueAsString(),
                new DataValueDouble(1000000.0000001).getValueAsString());
    }


    @Test
    void theTemporalComparisonsKeepTheirAnswers() throws Exception
    {
        UntypedProjectionPins pins = new UntypedProjectionPins("F3Temporal");
        Vector date = perRow(new DataValueString("2020-01-15"));
        Vector time = perRow(new DataValueString("10:30"));
        Vector number = perRow(new DataValueDouble(CLEANED));
        for (int direction : new int[]
        {
                0, 1
        })
        {
            String d = direction == 0 ? "==" : ">";
            pins.each("Primitives.dateComparison[text" + d + "]",
                    v -> Primitives.dateComparison(date, v, 1, direction, false, false));
            pins.each("Primitives.dateComparison[number" + d + "]",
                    v -> Primitives.dateComparison(number, v, 1, direction, false, false));
            pins.each("Primitives.timeComparison[text" + d + "]",
                    v -> Primitives.timeComparison(time, v, 1, direction, false, false));
            pins.each("Primitives.timeComparison[number" + d + "]",
                    v -> Primitives.timeComparison(number, v, 1, direction, false, false));
        }
        Vector duration = perRow(new DataValueString("P1D"));
        // per-row rhs: the scan's present read; a constant rhs: HullSide.of's constant hull
        pins.each("Primitives.durationComparison[==]",
                v -> Primitives.durationComparison(duration, v, 1, 0, false, false, false, false));
        pins.each("Primitives.durationComparison[<=]",
                v -> Primitives.durationComparison(duration, v, 1, -1, true, false, false, false));
        Vector dateTime = perRow(new DataValueString("2020-01-15T10:30"));
        Vector seconds = perRow(new DataValueDouble(2 * 86_400.0 + 37_800.0));
        for (boolean timePart : new boolean[]
        {
                false, true
        })
        {
            String p = timePart ? "time" : "date";
            pins.each("Primitives.datePartComparison[text," + p + "]",
                    v -> Primitives.datePartComparison(dateTime, v, 1, timePart, false));
            pins.each("Primitives.datePartComparison[number," + p + "]",
                    v -> Primitives.datePartComparison(seconds, v, 1, timePart, false));
        }
        Vector month = perRow(new DataValueString("2020-01"));
        Vector hour = perRow(new DataValueString("10"));
        pins.each("TemporalPredicates.dateContains",
                v -> TemporalPredicates.dateContains(month, v, 1));
        pins.each("TemporalPredicates.timeContains",
                v -> TemporalPredicates.timeContains(hour, v, 1));
        Class<?> extremes = type("net.cumba.corej.core.exec.ScalarDateExtremes");
        pins.each("ScalarDateExtremes.precise",
                v -> unchecked(() -> invoke(extremes, "precise", new Class<?>[]
                {
                        Vector.class
                }, null, v)));
        pins.assertGolden();
    }
}
