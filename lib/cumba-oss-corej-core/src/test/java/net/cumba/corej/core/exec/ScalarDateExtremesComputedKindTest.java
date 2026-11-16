package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.values.MissingValue;
import org.junit.jupiter.api.Test;

/**
 * The computed-kind gate over an {@code earliest_date} selector (TN-2 / CTC R4): two numeric
 * operands give the selector the NUMERIC kind, so comparing it with a text literal is the rule's
 * column-type ERROR — unless both operands are blank in every row, which makes the selector blank
 * (ECT-Q5 ⓐ) and exempts the comparison.
 */
class ScalarDateExtremesComputedKindTest
{

    private static RuleExecutionResult run(IDataTable aTable) throws IOException
    {
        String body = "{\"rules\":{\"R1\":{\"Core\":{\"Id\":\"SDE-KIND\"},"
                + "\"Sensitivity\":\"Record\",\"Check\":{\"expression\":"
                + "\"earliest_date(N1, N2) == \\\"2024-01-01\\\"\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}}}}";
        Rule rule = RulePackageLoader.loadFromString(body).getRules().get("R1");
        assertNull(rule.getLoadError(), rule.getLoadError());
        return RuleRunnerCalls.execute(rule, aTable);
    }


    /** Populated numeric operands: the selector states NUMERIC, the text comparison ERRORs. */
    @Test
    void aNumericSelectorComparedWithTextIsTheComputedKindError() throws IOException
    {
        IDataTable ae = RealTables.of("AE").str("USUBJID", "S1", "S2").dbl("N1", 1.0, 2.0)
                .dbl("N2", 3.0, 4.0).build();
        RuleExecutionResult result = run(ae);
        assertEquals(RuleExecutionStatus.ERROR, result.getStatus(), result.getStatusMessage());
        assertTrue(String.valueOf(result.getStatusMessage()).contains("column-type mismatch"),
                result.getStatusMessage());
    }


    /** Both operands missing on every row: the selector is blank, the comparison is exempt. */
    @Test
    void aSelectorOverBlankOperandsIsExempt() throws IOException
    {
        Double mis = MissingValue.MIS.asDouble();
        IDataTable ae = RealTables.of("AE").str("USUBJID", "S1", "S2").dbl("N1", mis, mis)
                .dbl("N2", mis, mis).build();
        RuleExecutionResult result = run(ae);
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        assertEquals(0, result.getViolationCount());
    }
}
