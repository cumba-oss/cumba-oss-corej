package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import net.cumba.corej.core.expr.eval.ConstVector;
import net.cumba.corej.core.expr.eval.TypedValue;
import net.cumba.datatable.values.DataValueMissing;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;
import net.cumba.datatable.values.MissingValue;
import org.junit.jupiter.api.Test;

/**
 * {@link GroupedAggregate} edges: an all-missing block whose identities collapse answers the
 * computed missing (no cell carries the combined identity — D85c); the key-drop warnings are logged
 * once and the list emptied; the shared-key tripwire names the function and the key; and a constant
 * cell keeps the cell's missing identity.
 */
class GroupedAggregateEdgesTest
{

    @Test
    void anAllMissingBlockWhoseIdentitiesCollapseAnswersTheComputedMissing()
    {
        IDataValue[] missing =
        {
                new DataValueMissing(MissingValue.MIS_A), new DataValueMissing(MissingValue.MIS_B)
        };
        IDataValue answer = GroupedAggregate.maxOf(r -> missing[r], IndexHelper.Rows.all(2), null);
        assertEquals(MissingValue.MIS, TypedValue.missingIdentityOf(answer),
                "two identities collapse to MIS, which neither cell carries");
    }


    @Test
    void theKeyDropWarningsAreLoggedOnceAndTheListEmptied()
    {
        List<String> warnings = new ArrayList<>(List.of("[R] w1", "[R] w2"));
        GroupedAggregate.logKeyDropWarnings(warnings);
        assertTrue(warnings.isEmpty(), warnings::toString);
    }


    @Test
    void theSharedKeyTripwireNamesTheFunctionAndTheKey()
    {
        IllegalStateException e = GroupedAggregate.sharedKey("record_count", "K1");
        assertEquals("record_count: two groups share the key K1 — the grouping is not the identity",
                e.getMessage());
    }


    @Test
    void aConstantCellKeepsTheCellsMissingIdentity()
    {
        ConstVector v = GroupedAggregate.constantCell(DataValueType.DOUBLE,
                new DataValueMissing(MissingValue.MIS_A));
        assertEquals(MissingValue.MIS_A, v.value(0).missing());
    }
}
