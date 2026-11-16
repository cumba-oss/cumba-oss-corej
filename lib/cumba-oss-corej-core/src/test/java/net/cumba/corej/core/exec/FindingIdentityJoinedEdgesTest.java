package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.util.List;
import java.util.Map;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.values.IDataValue;
import org.junit.jupiter.api.Test;

/**
 * {@link FindingIdentity} of a qualified {@code J.X} entry the row's merge does not carry: its
 * identity is the ABSENT marker — a real object, never {@code null} (the never-null value doctrine)
 * — and differs from a carried cell's identity.
 */
class FindingIdentityJoinedEdgesTest
{

    /** DM carries SEX on merged row 0 only. */
    private static JoinLookup dm()
    {
        return new JoinLookup()
        {

            @Override
            public IDataValue lookupValue(IDataTable primaryTable, long row, String columnName,
                    boolean numericExpected)
            {
                return TextJoinLookups.cell("F");
            }


            @Override
            public String getDatasetName()
            {
                return "DM";
            }


            @Override
            public boolean hasColumn(IDataTable primaryTable, long row, String columnName)
            {
                return "SEX".equals(columnName) && row == 0;
            }
        };
    }


    @Test
    void anEntryTheRowsMergeLacksHasTheAbsentIdentity()
    {
        IDataTable ae = RealTables.of("AE").str("USUBJID", "01", "01").build();
        EvaluationContext ctx = EvaluationContext.builder().table(ae)
                .mergedView(ExecCalls.joinsView(Map.of("DM", dm()))).build();
        FindingIdentity identity = FindingIdentity.of(ctx, List.of("DM.SEX"));
        List<Object> carried = identity.at(ae, 0, 0L, null).cells();
        List<Object> lacking = identity.at(ae, 1, 0L, null).cells();
        assertNotNull(carried);
        assertNotNull(lacking);
        assertEquals(1, lacking.size());
        assertNotNull(lacking.get(0), "the absent identity is a real object");
        assertNotEquals(carried.get(0), lacking.get(0));
    }
}
