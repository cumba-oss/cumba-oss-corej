package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;
import java.util.Set;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.SyntheticDataTable;
import net.cumba.datatable.values.DataValueType;
import org.junit.jupiter.api.Test;

/**
 * {@link DynamicColumnRead#vector}'s literal-name gate (M4 / T4b) is resolved only when there is a
 * row to read: a 0-row evaluation resolves (and notes) nothing — the vector stays the plain STRING
 * dereference and no absent-column fold is noted — while one row resolves the literal name once and
 * declares the column's own type.
 */
class DynamicColumnReadZeroRowTest
{

    private static EvaluationContext ctx(int aRows)
    {
        IDataTable table = new SyntheticDataTable("DM", Map.of("AGE", DataValueType.DOUBLE), aRows);
        return EvaluationContext.builder().table(table).build();
    }


    /** One row: the literal name of a present numeric column declares DOUBLE. */
    @Test
    void aLiteralNameOverOneRowDeclaresItsColumn()
    {
        EvaluationContext c = ctx(1);
        Vector out = DynamicColumnRead.vector(EvalRun.fullRange(c), ConstVector.of("AGE"), false,
                true);
        assertEquals(DataValueType.DOUBLE, out.declaredType());
    }


    /** Zero rows: nothing is resolved — STRING declared, no absent fold noted. */
    @Test
    void aZeroRowEvaluationResolvesNothing()
    {
        EvaluationContext c = ctx(0);
        Vector present = DynamicColumnRead.vector(EvalRun.fullRange(c), ConstVector.of("AGE"),
                false, true);
        assertEquals(DataValueType.STRING, present.declaredType());
        DynamicColumnRead.vector(EvalRun.fullRange(c), ConstVector.of("AETERM"), false, true);
        assertEquals(Set.of(), c.getAbsentColumnFolds());
    }
}
