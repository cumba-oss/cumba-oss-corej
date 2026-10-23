package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.DatasetResolver;
import net.cumba.corej.core.exec.RealTables;
import net.cumba.corej.core.exec.RuleExecutionResult;
import net.cumba.corej.core.exec.RuleExecutionStatus;
import net.cumba.corej.core.exec.RuleRunnerCalls;
import net.cumba.corej.core.exec.Violation;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.values.MissingValue;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * {@code colref} over a supplemental qualifier reads it as the authored name reads it (Pack CJ-2
 * W6, the LOGIC row of {@code DynamicColumnRead.Qualifier.read};
 * {@code PLAN-merged-evaluation-table} W3d, MQ7): a present qualifier value is the same member, the
 * same text and the same missing-ness whether the Check names the column or reads it dynamically.
 */
class DynamicColumnReadReachTest
{

    private static Rule load(String check) throws java.io.IOException
    {
        String json = "{\"rules\":{\"X-1\":{\"Core\":{\"Id\":\"X-1\"},\"Check\":{\"expression\":\""
                + check.replace("\"", "\\\"") + "\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"PCSTRESC\"]}}}}";
        Rule rule = RulePackageLoader.loadFromString(json).getRules().get("X-1");
        assertNull(rule.getLoadError(), rule.getLoadError());
        return rule;
    }


    /** Three PC records; SUPPPC qualifies S1/1 with 0.5 and S2/1 with a blank value. */
    private static List<Long> rows(String check) throws java.io.IOException
    {
        return rows(check, false);
    }


    /**
     * As {@link #rows(String)}; {@code numeric} types QVAL as a number (S1/1 = 0.5, S2/1 a missing
     * number).
     */
    private static List<Long> rows(String check, boolean numeric) throws java.io.IOException
    {
        IDataTable pc = RealTables.of("PC").str("DOMAIN", "PC", "PC", "PC")
                .str("USUBJID", "S1", "S1", "S2").lng("PCSEQ", 1L, 2L, 1L)
                .str("PCSTRESC", "BLQ", "BLQ", "BLQ").build();
        RealTables suppBuilder = RealTables.of("SUPPPC").str("RDOMAIN", "PC", "PC")
                .str("USUBJID", "S1", "S2").str("IDVAR", "PCSEQ", "PCSEQ").str("IDVARVAL", "1", "1")
                .str("QNAM", "PCCALCN", "PCCALCN");
        IDataTable supp = (numeric
                ? suppBuilder.dbl("QVAL", 0.5, MissingValue.MIS_UNKNOWN.asDouble())
                : suppBuilder.str("QVAL", "0.5", "")).build();
        DatasetResolver.WithInventory inventory = new DatasetResolver.WithInventory()
        {

            @Override
            public @Nullable IDataTable resolve(String domainName)
            {
                return "SUPPPC".equalsIgnoreCase(domainName) ? supp
                        : "PC".equalsIgnoreCase(domainName) ? pc : null;
            }


            @Override
            public Set<String> availableDatasets()
            {
                return new LinkedHashSet<>(List.of("PC", "SUPPPC"));
            }
        };
        RuleExecutionResult result = RuleRunnerCalls.execute(load(check), pc, inventory);
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        return result.getViolations().stream().map(Violation::getRowNumber).toList();
    }


    @Test
    void aQualifierReadDynamicallyIsTheQualifierTheAuthoredNameReads() throws java.io.IOException
    {
        assertEquals(List.of(1L), rows("colref(\"PCCALCN\") in [\"0.5\"]"));
        for (String predicate : List.of("% in [\"0.5\"]", "% == \"0.5\"", "is_missing(%)",
                "empty(%)", "% in [\"\"]"))
        {
            assertEquals(rows(predicate.replace("%", "PCCALCN")),
                    rows(predicate.replace("%", "colref(\"PCCALCN\")")), predicate);
        }
        for (String predicate : List.of("is_missing(%)", "empty(%)", "% == \"0.5\""))
        {
            assertEquals(rows(predicate.replace("%", "PCCALCN"), true),
                    rows(predicate.replace("%", "colref(\"PCCALCN\")"), true),
                    "numeric QVAL: " + predicate);
        }
        assertEquals(List.of(2L, 3L), rows("is_missing(colref(\"PCCALCN\"))", true),
                "a missing qualifier value, and a record no row qualifies, read missing");
    }
}
