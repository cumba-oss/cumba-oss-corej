package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.List;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import org.junit.jupiter.api.Test;

/**
 * {@code is_last_in_group(by=num(X), group=[…])} over a MISSING key cell (EL1): the missing cell
 * ranks as itself, below every number — the group's largest converted value is last, and a group
 * whose every key cell is missing has them all tie for last.
 */
class GroupedPredicatesMissingKeyTest
{

    /** S1: a missing key and "3"; S2: two missing keys. */
    private static IDataTable vs()
    {
        return RealTableFixture.of("VS").str("DOMAIN", "VS", "VS", "VS", "VS")
                .str("USUBJID", "S1", "S1", "S2", "S2").str("VISITNMC", null, "3", null, null)
                .build();
    }


    @Test
    void aMissingKeyCellRanksBelowEveryNumber() throws java.io.IOException
    {
        Rule r = RulePackageLoader.loadFromString("{\"rules\":{\"R\":{\"Core\":{\"Id\":\"R\"},"
                + "\"Check\":{\"expression\":\"is_last_in_group(by=num(VISITNMC),"
                + " group=[USUBJID])\"},\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":"
                + "[\"USUBJID\"]}}}}").getRules().get("R");
        assertNotNull(r);
        assertNull(r.getLoadError(), r.getLoadError());
        RuleExecutionResult result = RuleRunnerCalls.execute(r, vs(), RealTables.inventoryOf(vs()),
                "VS", null);
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        List<Long> rows = new ArrayList<>();
        result.getViolations().forEach(v -> rows.add(v.getRowNumber()));
        assertEquals(List.of(2L, 3L, 4L), rows);
    }
}
