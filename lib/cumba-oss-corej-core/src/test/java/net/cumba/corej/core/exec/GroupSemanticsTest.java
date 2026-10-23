package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Arrays;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.LoggerCapture;
import net.cumba.datatable.values.GroupKeyPolicy;
import org.junit.jupiter.api.Test;

/**
 * {@link GroupSemantics#group}'s EC-44 visibility: a partition widened because a declared
 * {@code within} column is absent from the dataset is a judgement call, so it is said at INFO — the
 * dropped columns and what the partition falls back to — and a partition that keeps every declared
 * column says nothing.
 */
class GroupSemanticsTest
{

    private static IDataTable ae()
    {
        return RealTables.of("AE").str("USUBJID", "S1", "S1", "S2").str("AETERM", "a", "b", "c")
                .build();
    }


    private static List<Object> widened(List<String> declared, int expectedGroups)
    {
        try (LoggerCapture log = LoggerCapture.attach(GroupSemantics.class.getName()))
        {
            assertEquals(expectedGroups,
                    GroupSemantics.group(ae(), declared, GroupKeyPolicy.DROP_MISSING_KEYS).size(),
                    declared::toString);
            List<LogRecord> records = log.records();
            assertEquals(1, records.size(), () -> declared + ": " + log.messages());
            assertEquals(Level.INFO, records.get(0).getLevel());
            return Arrays.asList(records.get(0).getParameters());
        }
    }


    @Test
    void aPartitionWidenedByAnAbsentColumnSaysWhichAndWhatItFallsBackTo()
    {
        assertEquals(List.of(List.of("EPOCH"), List.of("USUBJID")),
                widened(List.of("USUBJID", "EPOCH"), 2), "partitioned by the survivor");
        assertEquals(List.of(List.of("EPOCH", "VISIT"), "the whole dataset (one group)"),
                widened(List.of("EPOCH", "VISIT"), 1), "no survivor: one group");
    }


    @Test
    void aPartitionKeepingEveryDeclaredColumnSaysNothing()
    {
        try (LoggerCapture log = LoggerCapture.attach(GroupSemantics.class.getName()))
        {
            assertEquals(2, GroupSemantics
                    .group(ae(), List.of("USUBJID"), GroupKeyPolicy.DROP_MISSING_KEYS).size());
            assertEquals(List.of(), log.messages());
        }
    }
}
