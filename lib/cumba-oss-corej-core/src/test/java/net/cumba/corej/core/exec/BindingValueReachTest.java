package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.eval.Domain;
import net.cumba.corej.core.expr.eval.EvalRun;
import net.cumba.corej.core.model.CompiledBinding;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.MissingValue;
import org.junit.jupiter.api.Test;

/**
 * CJ-2 W6 (LOGIC / NULL): {@link BindingValue}'s dataset-level reads — a dataset-level binding is
 * judged over the whole table whatever range its reader spans (H1), and the value a finding reports
 * for a missing dataset-level value is the missing the evaluated cell carries, by its type.
 */
class BindingValueReachTest
{

    private static BindingValue datasetLevel(String name, String expression)
    {
        return new BindingValue(new CompiledBinding(name, CheckExpressionParser.parse(expression),
                List.of(), Domain.DATASET));
    }


    /**
     * H1: a reader spanning one row still evaluates a dataset-level binding over every row — so a
     * value that differs between rows is refused as not dataset-level, even from that one row.
     */
    @Test
    void aDatasetLevelBindingIsJudgedOverTheWholeTableFromAOneRowReader()
    {
        IDataTable t = RealTables.of("AE").str("AETERM", "a", "b", "c").build();
        EvaluationContext ctx = EvaluationContext.builder().table(t).build();
        BindingValue varying = datasetLevel("$t", "AETERM");
        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> varying.vector(new EvalRun(ctx, 0, 1)));
        assertTrue(refused.getMessage().contains("classified dataset-level"), refused.getMessage());
        IDataTable uniform = RealTables.of("AE").str("AETERM", "a", "a", "a").build();
        EvaluationContext same = EvaluationContext.builder().table(uniform).build();
        assertEquals("a",
                datasetLevel("$t", "AETERM").vector(new EvalRun(same, 0, 1)).value(2).resolved(),
                "the control: a uniform value reads on every row of the table");
    }


    /**
     * {@code reportedHandOver} of a missing dataset-level value read off a column: the column's own
     * missing identity for a numeric or boolean cell ({@code .A} stays {@code .A}), {@code ""} for
     * a character one.
     */
    @Test
    void aMissingDatasetLevelValueReportsTheMissingItsCellCarries()
    {
        IDataTable dbl = RealTables.of("ADSL").dbl("AGE", MissingValue.MIS_A.asDouble()).build();
        assertEquals(MissingValue.MIS_A, datasetLevel("$a", "AGE")
                .reportedHandOver(EvaluationContext.builder().table(dbl).build()));
        IDataTable lng = RealTables.of("ADSL").typed("N", DataValueType.LONG, MissingValue.MIS_B)
                .build();
        assertEquals(MissingValue.MIS_B, datasetLevel("$n", "N")
                .reportedHandOver(EvaluationContext.builder().table(lng).build()));
        IDataTable bool = RealTables.of("ADSL")
                .typed("FL", DataValueType.BOOLEAN, MissingValue.MIS_C).build();
        assertEquals(MissingValue.MIS_C, datasetLevel("$f", "FL")
                .reportedHandOver(EvaluationContext.builder().table(bool).build()));
        IDataTable str = RealTables.of("ADSL").str("ARM", (String) null).build();
        assertEquals("", datasetLevel("$s", "ARM")
                .reportedHandOver(EvaluationContext.builder().table(str).build()));
    }


    /**
     * CJ-2 W7 (MATH): a binding that reads itself — a cyclic reference stage A refuses at load —
     * fails loud on its re-entry, naming the binding, instead of recursing until the stack runs
     * out.
     */
    @Test
    void aBindingReadingItselfFailsLoudOnItsReEntry()
    {
        IDataTable t = RealTables.of("AE").str("AETERM", "a", "a").build();
        BindingValue cyclic = datasetLevel("$t", "$t");
        EvaluationContext ctx = EvaluationContext.builder().table(t)
                .variables(java.util.Map.of("$t", cyclic)).build();
        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> cyclic.vector(EvalRun.fullRange(ctx)));
        assertTrue(refused.getMessage().contains("binding $t reads itself"), refused.getMessage());
    }


    /**
     * CJ-2 W7 (BOUND): over an empty table a dataset-level column binding has no first cell to
     * read, so its reported value is the column type's default — {@code MIS} for a number,
     * {@code ""} for a character column.
     */
    @Test
    void anEmptyTableReportsTheColumnTypesDefault()
    {
        IDataTable dbl = RealTables.of("ADSL").dbl("AGE").build();
        assertEquals(0L, dbl.getRowCount(), "premise: no row");
        assertEquals(MissingValue.MIS, datasetLevel("$a", "AGE")
                .reportedHandOver(EvaluationContext.builder().table(dbl).build()));
        IDataTable str = RealTables.of("ADSL").str("ARM").build();
        assertEquals("", datasetLevel("$s", "ARM")
                .reportedHandOver(EvaluationContext.builder().table(str).build()));
    }
}
