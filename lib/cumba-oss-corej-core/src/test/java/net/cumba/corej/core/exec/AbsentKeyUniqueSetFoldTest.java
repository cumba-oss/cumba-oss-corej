package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;

/**
 * PACK J J-b (TAKEN by precedent — an absent column is a CONSTANT, and a declared
 * {@code Message_Folded} that does nothing at run time is a silent guard): {@code not
 * is_unique_set([…])} whose every key member is absent — written or spliced from a {@code $} name
 * list — is decided once at dataset level, so {@code FDA-SD1117} / {@code PMDA-SD1117} /
 * {@code PMDA-SD1152} report ONE folded finding on a dataset without their key columns. Red-first:
 * at {@code ad2ddcaf} the SPLICED form (the three rules splice {@code $natural_key} /
 * {@code $define_keys}) reported one finding per record, three here; the written form already
 * folded through the D39a level calculus, which reads a {@code $} name list as row-level.
 */
class AbsentKeyUniqueSetFoldTest
{

    private static Rule rule(String bindings, String check) throws Exception
    {
        String json = "{\"rules\":{\"R\":{\"Core\":{\"Id\":\"R\"},\"Sensitivity\":\"Record\","
                + bindings + "\"Check\":{\"expression\":\"" + check + "\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Message_Folded\":\"keys absent: m\"}}}}";
        Rule r = RulePackageLoader.loadFromString(json).getRules().get("R");
        assertNotNull(r);
        assertNull(r.getLoadError(), r.getLoadError());
        return r;
    }


    private static IDataTable lb(int rows)
    {
        String[] seq = new String[rows];
        for (int i = 0; i < rows; i++)
        {
            seq[i] = Integer.toString(i + 1);
        }
        return MockTable.of().name("LB").col("LBSEQ", seq).build();
    }


    @Test
    void everyKeyMemberAbsentFoldsToOneFinding() throws Exception
    {
        Rule written = rule("", "not is_unique_set([USUBJID, LBTESTCD])");
        RuleExecutionResult three = RuleRunnerCalls.execute(written, lb(3));
        assertEquals(1, three.getViolations().size(), "one dataset-level finding, not three");
        assertEquals(0, RuleRunnerCalls.execute(written, lb(1)).getViolations().size(),
                "one record is unique");
        Rule spliced = rule("\"Bindings\":[{\"name\":\"$k\",\"expression\":\"[LBDY, LBTPT]\"}],",
                "not is_unique_set([USUBJID, LBTESTCD, $k])");
        assertEquals(1, RuleRunnerCalls.execute(spliced, lb(3)).getViolations().size(),
                "the spliced names are absent too");
    }


    @Test
    void aPresentKeyMemberKeepsThePerRecordReading() throws Exception
    {
        Rule partly = rule("", "not is_unique_set([USUBJID, LBSEQ])");
        assertEquals(0, RuleRunnerCalls.execute(partly, lb(3)).getViolations().size(),
                "LBSEQ is present and unique per record");
        IDataTable dup = MockTable.of().name("LB").col("LBSEQ", "1", "1", "2").build();
        assertEquals(2, RuleRunnerCalls.execute(partly, dup).getViolations().size(),
                "the duplicated records, one finding each");
    }
}
