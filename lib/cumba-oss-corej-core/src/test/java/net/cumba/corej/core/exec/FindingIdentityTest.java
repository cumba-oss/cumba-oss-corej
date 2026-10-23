package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import net.cumba.datatable.IDataTable;
import org.junit.jupiter.api.Test;

/**
 * CJ-2 W5 (RETVAL): {@link FindingIdentity} of a projection that reads no merged entry is the real
 * row alone — no cells — whether the Output_Variables are empty or name only primary columns.
 */
class FindingIdentityTest
{

    @Test
    void aProjectionReadingNoMergedEntryIsKeyedByTheRealRowAlone()
    {
        IDataTable ae = RealTables.of("AE").str("USUBJID", "01", "01").str("AETERM", "a", "b")
                .build();
        EvaluationContext ctx = EvaluationContext.builder().table(ae).build();
        assertEquals(new FindingIdentity.Key(7L, "AETERM", null),
                FindingIdentity.of(ctx, List.of()).at(ae, 1, 7L, "AETERM"));
        assertEquals(new FindingIdentity.Key(7L, null, null),
                FindingIdentity.of(ctx, List.of("USUBJID", "AETERM")).at(ae, 1, 7L, null));
    }
}
