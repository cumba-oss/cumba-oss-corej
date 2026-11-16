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
 * The computed-kind gate over a grouped aggregate of a COMPUTED target (typed-number terminal
 * review H1 / M2): {@code max(earliest_date(N1, N2), group=USUBJID)} over two numeric columns
 * answers the NUMERIC kind, so comparing it with a text literal is the rule's column-type ERROR —
 * unless the computed target is blank in every row (both operands missing everywhere), which makes
 * the answers blank (ECT-Q5 ⓐ) and exempts the comparison.
 */
class GroupedAggregateComputedTargetKindTest
{

    private static RuleExecutionResult run(IDataTable aTable) throws IOException
    {
        String body = "{\"rules\":{\"R1\":{\"Core\":{\"Id\":\"GA-KIND\"},"
                + "\"Sensitivity\":\"Record\",\"Check\":{\"expression\":"
                + "\"max(earliest_date(N1, N2), group=USUBJID) == \\\"1\\\"\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}}}}";
        Rule rule = RulePackageLoader.loadFromString(body).getRules().get("R1");
        assertNull(rule.getLoadError(), rule.getLoadError());
        return RuleRunnerCalls.execute(rule, aTable);
    }


    /** A populated computed target: the grouped answers are numbers, the text comparison ERRORs. */
    @Test
    void aNumericComputedTargetComparedWithTextIsTheComputedKindError() throws IOException
    {
        IDataTable ae = RealTables.of("AE").str("USUBJID", "S1", "S2").dbl("N1", 1.0, 2.0)
                .dbl("N2", 3.0, 4.0).build();
        RuleExecutionResult result = run(ae);
        assertEquals(RuleExecutionStatus.ERROR, result.getStatus(), result.getStatusMessage());
        assertTrue(String.valueOf(result.getStatusMessage()).contains("column-type mismatch"),
                result.getStatusMessage());
    }


    /** A computed target blank in every row: the answers are blank, the comparison is exempt. */
    @Test
    void aBlankComputedTargetIsExempt() throws IOException
    {
        Double mis = MissingValue.MIS.asDouble();
        IDataTable ae = RealTables.of("AE").str("USUBJID", "S1", "S2").dbl("N1", mis, mis)
                .dbl("N2", mis, mis).build();
        RuleExecutionResult result = run(ae);
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        assertEquals(0, result.getViolationCount());
    }
}
