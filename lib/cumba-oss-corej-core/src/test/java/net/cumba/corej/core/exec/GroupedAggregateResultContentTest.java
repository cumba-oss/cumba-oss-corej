package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.datatable.values.DataValueMissing;
import net.cumba.datatable.values.DataValueSupport;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;
import net.cumba.datatable.values.MissingValue;
import org.junit.jupiter.api.Test;

/**
 * CJ-2 W5 (RETVAL / BOOLRET): {@link GroupedAggregate}'s small helpers answer their exact content —
 * the names a call reads on its target table, and the missing scan's absorb verdict.
 */
class GroupedAggregateResultContentTest
{

    @Test
    void theTargetNamesAreTheColumnTargetThenTheGroupNames()
    {
        assertEquals(List.of("AESEQ", "USUBJID", "AEDECOD"), GroupedAggregate
                .targetNames(CheckExpressionParser.parse("AESEQ"), List.of("USUBJID", "AEDECOD")));
        assertEquals(List.of("USUBJID"),
                GroupedAggregate.targetNames(CheckExpressionParser.parse("concat(AETERM, AEDECOD)"),
                        List.of("USUBJID")),
                "a computed target reads no name of its own");
        assertEquals(List.of("USUBJID"), GroupedAggregate.targetNames(null, List.of("USUBJID")));
    }


    @Test
    void aMissingCellIsAbsorbedAPresentOneIsSeen()
    {
        GroupedAggregate.MissingScan scan = new GroupedAggregate.MissingScan();
        IDataValue misA = new DataValueMissing(MissingValue.MIS_A);
        assertTrue(scan.absorb(misA));
        assertTrue(scan.absorb(new DataValueMissing(MissingValue.MIS_A)));
        assertSame(misA, scan.noCandidate(_ -> misA, new int[]
        {
                0
        }, null), "every read cell missing: the carried identity's first cell");
        assertFalse(scan.absorb(DataValueSupport.getAsDataValue("x", DataValueType.STRING)));
    }


    /**
     * CJ-2 W5 (RETVAL): a qualified name in a name position is the name as written without
     * {@code domain=}, and the bare column under a {@code domain=} its qualifier names.
     */
    @Test
    void aQualifiedNameIsWrittenWithoutDomainAndBareUnderItsOwn()
    {
        assertEquals("AE.AESEQ", GroupedAggregate.columnName("max", "name",
                CheckExpressionParser.parse("AE.AESEQ"), null));
        assertEquals("AESEQ", GroupedAggregate.columnName("max", "name",
                CheckExpressionParser.parse("AE.AESEQ"), "AE"));
    }
}
