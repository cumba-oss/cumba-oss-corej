package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.logging.LogRecord;
import net.cumba.corej.core.KeyedJoinFixtures;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.LoggerCapture;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * The Stage B gate consulted inside a refused merge build (T2 L3, D40): it judges the rule with the
 * same inputs as the main gate — the run's foreign-dataset inventory, in which an un-unionable
 * split domain is UNRESOLVABLE, and the D77b wildcard contract only where specialisation applied.
 */
class RuleRunnerMergeRefusalStageBTest
{

    private static Rule load(String aBody) throws IOException
    {
        Rule rule = RulePackageLoader.loadFromString(KeyedJoinFixtures.declared(aBody)).getRules()
                .get("R1");
        assertNotNull(rule);
        assertNull(rule.getLoadError(), rule.getLoadError());
        return rule;
    }


    private static IDataTable dm()
    {
        return RealTables.of("DM").str("USUBJID", "P1", "P2").build();
    }


    /** AE with a NUMERIC key: the view build refuses the join (KeyGates, D4) before LB is read. */
    private static IDataTable aeNumericKey()
    {
        return RealTables.of("AE").lng("USUBJID", 1L, 1L, 2L).str("AEOUT", "A", "B", "C").build();
    }


    /**
     * {@code LB._matched_} names a split domain whose members clash on a column type, and the rule
     * declares LB in {@code Requirements.Datasets}. The view build refuses the AE join first, so
     * the inventory is asked about LB in the refusal's catch: the clash makes LB unresolvable, and
     * the declared skip wins over the refusal (D89a + D40). Were LB answered as a resolvable
     * dataset with no columns, no skip would be declared and the AE refusal would stand as an
     * ERROR.
     */
    @Test
    void anUnunionableSplitIsUnresolvableForTheDeclaredSkipOfARefusedMerge() throws IOException
    {
        Rule rule = load("{\"rules\":{\"R1\":{\"Core\":{\"Id\":\"TEST-SPLIT-FLAG\"},"
                + "\"Sensitivity\":\"Record\",\"Requirements\":{\"Datasets\":[\"LB\"]},"
                + "\"Match_Datasets\":[{\"Name\":\"AE\",\"Keys\":[\"USUBJID\"],"
                + "\"Join_Type\":\"left\"},"
                + "{\"Name\":\"LB\",\"Keys\":[\"USUBJID\"],\"Join_Type\":\"left\"}],"
                + "\"Check\":{\"expression\":\"not AE._matched_ and not LB._matched_\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}}}}");
        IDataTable lbch = RealTables.of("lbch").str("DOMAIN", "LB").str("USUBJID", "P1")
                .lng("LBSTRESN", 1L).build();
        IDataTable lbhe = RealTables.of("lbhe").str("DOMAIN", "LB").str("USUBJID", "P2")
                .str("LBSTRESN", "high").build();
        RuleExecutionResult result = RuleRunnerCalls.execute(rule, dm(),
                RealTables.inventoryOf(dm(), aeNumericKey(), lbch, lbhe), "DM", null, null, null);
        assertEquals(RuleExecutionStatus.SKIPPED, result.getStatus(), result.getStatusMessage());
        assertTrue(String.valueOf(result.getStatusMessage()).contains("LB._matched_"),
                result.getStatusMessage());
    }


    /**
     * A refused merge of a rule run WITHOUT a domain context (no {@code --} specialisation was
     * applicable) logs no Stage B finding for the {@code --} entry it still carries: the D77b "no
     * {@code --} survives" contract is asserted only where specialisation applied. Control: the
     * same refusal with the DM context resolves {@code --OUT} and logs none either; both runs
     * report the refusal as the rule's ERROR.
     */
    @Test
    void aRefusedMergeWithoutADomainContextAssertsNoWildcardContract() throws IOException
    {
        Rule rule = load("{\"rules\":{\"R1\":{\"Core\":{\"Id\":\"TEST-NO-CONTRACT\"},"
                + "\"Sensitivity\":\"Record\","
                + "\"Match_Datasets\":[{\"Name\":\"AE\",\"Keys\":[\"USUBJID\"],"
                + "\"Join_Type\":\"left\"}]," + "\"Check\":{\"expression\":\"not AE._matched_\"},"
                + "\"Outcome\":{\"Message\":\"m\","
                + "\"Output_Variables\":[\"USUBJID\",\"--OUT\"]}}}}");
        for (String domain : new String[]
        {
                null, "DM"
        })
        {
            assertNoStageBLine(rule, domain);
        }
    }


    private static void assertNoStageBLine(Rule aRule, @Nullable String aDomain)
    {
        try (LoggerCapture capture = LoggerCapture.attach(RuleRunner.class.getName()))
        {
            RuleExecutionResult result = RuleRunnerCalls.execute(aRule, dm(),
                    RealTables.inventoryOf(dm(), aeNumericKey()), aDomain, null, null, null);
            assertEquals(RuleExecutionStatus.ERROR, result.getStatus(), result.getStatusMessage());
            assertTrue(String.valueOf(result.getStatusMessage()).contains("join key USUBJID"),
                    result.getStatusMessage());
            List<String> stageB = capture.records().stream()
                    .map(RuleRunnerMergeRefusalStageBTest::text).filter(t -> t.contains("stage B"))
                    .toList();
            assertEquals(List.of(), stageB, "domain " + aDomain);
        }
    }


    private static String text(LogRecord aRecord)
    {
        Object[] parameters = aRecord.getParameters();
        return aRecord.getMessage() + java.util.Arrays.toString(parameters);
    }
}
