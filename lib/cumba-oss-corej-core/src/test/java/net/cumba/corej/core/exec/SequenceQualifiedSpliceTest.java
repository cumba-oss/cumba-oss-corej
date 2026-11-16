package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.IOException;
import net.cumba.corej.core.KeyedJoinFixtures;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import org.junit.jupiter.api.Test;

/**
 * A {@code sequence} WITHOUT {@code domain=} reads one table — the evaluated dataset with its
 * declared joins — so a name its run-time splice yields is a column of that table: a qualified name
 * of a declared {@code Match_Datasets} entry in {@code by=}, a {@code --} name (resolved against
 * the evaluated dataset) in {@code group=}. The under-{@code domain=} refusals of such a splice
 * (its two sides would read different datasets) do not apply.
 */
class SequenceQualifiedSpliceTest
{

    private static RuleExecutionResult run(String aCheck, String aBinding, String aKeyName)
        throws IOException
    {
        String body = "{\"rules\":{\"R1\":{\"Core\":{\"Id\":\"SEQ-SPLICE\"},"
                + "\"Sensitivity\":\"Record\","
                + "\"Match_Datasets\":[{\"Name\":\"D\",\"Keys\":[\"USUBJID\"],"
                + "\"Join_Type\":\"left\"}]," + "\"Bindings\":[{\"name\":\"" + aBinding
                + "\",\"expression\":\"distinct(KEYNAME)\"}]," + "\"Check\":{\"expression\":\""
                + aCheck.replace("\"", "\\\"") + "\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}}}}";
        Rule rule = RulePackageLoader.loadFromString(KeyedJoinFixtures.declared(body)).getRules()
                .get("R1");
        assertNull(rule.getLoadError(), rule.getLoadError());
        IDataTable p = RealTables.of("P").str("USUBJID", "S1", "S2", "S1")
                .str("PSEQ", "1", "2", "3").str("KEYNAME", aKeyName, aKeyName, aKeyName).build();
        IDataTable d = RealTables.of("D").str("USUBJID", "S1", "S2").str("VAL", "A", "B").build();
        return RuleRunnerCalls.execute(rule, p, RealTables.inventoryOf(p, d), "P");
    }


    /** {@code by=$k}, {@code $k} yielding {@code D.VAL}: every record has a sequence. */
    @Test
    void aQualifiedSortKeySpliceWithoutDomainIsAColumnOfTheEvaluatedTable() throws IOException
    {
        RuleExecutionResult result = run("not empty(sequence(PSEQ, group=[USUBJID], by=$k))", "$k",
                "D.VAL");
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        assertEquals(3, result.getViolationCount());
    }


    /** {@code group=$g}, {@code $g} yielding {@code --SEQ}: every record has a sequence. */
    @Test
    void aDashDashGroupSpliceWithoutDomainResolvesAgainstTheEvaluatedTable() throws IOException
    {
        RuleExecutionResult result = run("not empty(sequence(PSEQ, group=$g, by=[desc(PSEQ)]))",
                "$g", "--SEQ");
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        assertEquals(3, result.getViolationCount());
    }
}
