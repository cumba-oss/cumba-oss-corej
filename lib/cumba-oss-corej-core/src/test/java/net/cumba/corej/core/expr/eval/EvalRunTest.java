package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;

/**
 * {@link EvalRun}'s range (Pack CJ-2 W5, the RETVAL survivor of {@code from()}): a run keeps the
 * range it was built over, and the whole-table run starts at row 0.
 */
class EvalRunTest
{

    @Test
    void aRunKeepsItsRangeAndTheWholeTableRunStartsAtZero()
    {
        EvaluationContext ctx = EvaluationContext.builder()
                .table(MockTable.of().col("X", "a", "b", "c", "d").build()).build();
        EvalRun part = new EvalRun(ctx, 2, 3);
        assertEquals(2, part.from());
        assertEquals(3, part.to());
        assertEquals(3, part.rowCount());
        EvalRun whole = part.wholeTable();
        assertNotSame(part, whole);
        assertEquals(0, whole.from());
        assertEquals(4, whole.to());
        assertSame(whole, whole.wholeTable(), "the whole-table run is its own whole table");
        assertEquals(0, EvalRun.fullRange(ctx).from());
    }
}
