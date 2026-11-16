package net.cumba.corej.core.exec;

import static net.cumba.corej.core.exec.QualifiedNameFixture.check;
import static net.cumba.corej.core.exec.QualifiedNameFixture.exactInventory;
import static net.cumba.corej.core.exec.QualifiedNameFixture.executed;
import static net.cumba.corej.core.exec.QualifiedNameFixture.loadClean;
import static net.cumba.corej.core.exec.QualifiedNameFixture.outcome;
import static net.cumba.corej.core.exec.QualifiedNameFixture.ruleJson;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import org.junit.jupiter.api.Test;

/**
 * OD-6 (W3e) for a uniqueness operator written BARE, not under {@code not}
 * ({@code ExprCompiler.compileBoolCall}'s real-row arm): on a table a one-to-many merge expanded,
 * {@code is_unique_set} over primary columns counts each primary record once, so a record the merge
 * repeats is still unique.
 */
class RealRowBareOperatorTest
{

    @Test
    void aBareIsUniqueSetCountsEachRecordOnce()
    {
        // TM carries ECHO twice: the SM ECHO record expands to two evaluation rows
        IDataTable tm = RealTables.of("TM").str("MIDSTYPE", "ECHO", "ECHO", "MRI")
                .str("TMRPT", "N", "N", "N").build();
        IDataTable sm = RealTables.of("SM").str("USUBJID", "S1", "S1")
                .str("MIDSTYPE", "ECHO", "MRI").build();
        String match = "\"Match_Datasets\":[{\"Name\":\"TM\",\"Keys\":[\"MIDSTYPE\"],"
                + "\"Join_Type\":\"inner\"}]";
        Rule r = loadClean(ruleJson("Record",
                match + "," + check("TM.TMRPT == \"N\" and is_unique_set([MIDSTYPE, USUBJID])")
                        + "," + outcome("USUBJID", "MIDSTYPE")),
                true);
        RuleExecutionResult result = executed(r, sm, exactInventory(sm, tm));
        assertEquals(
                List.of(Map.of("USUBJID", "S1", "MIDSTYPE", "ECHO", "TM.TMRPT", "N"),
                        Map.of("USUBJID", "S1", "MIDSTYPE", "MRI", "TM.TMRPT", "N")),
                QualifiedNameFixture.values(result),
                "both SM records are unique by real row; the merge's ECHO repeat is no duplicate");
    }

}
