package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import net.cumba.datatable.IDataTable;
import org.junit.jupiter.api.Test;

/**
 * CJ-2 W5 (BOOLRET): {@link GroupKeyIdentity#allBlank}'s truth table — blank in every member that
 * carries the column, and at least one carries it.
 */
class GroupKeyIdentityAllBlankTest
{

    @Test
    void blankInEveryCarryingMemberAndCarriedByOne()
    {
        IDataTable blank = RealTables.of("LBCH").str("USUBJID", "01").str("LBORRES", "").build();
        IDataTable alsoBlank = RealTables.of("LBHE").str("USUBJID", "02").str("LBORRES", "")
                .build();
        IDataTable filled = RealTables.of("LBUR").str("USUBJID", "03").str("LBORRES", "5").build();
        IDataTable lacking = RealTables.of("LBXX").str("USUBJID", "04").build();
        assertTrue(GroupKeyIdentity.allBlank(List.of(blank, alsoBlank), "LBORRES"));
        assertTrue(GroupKeyIdentity.allBlank(List.of(lacking, blank), "LBORRES"),
                "a member without the column is not judged");
        assertFalse(GroupKeyIdentity.allBlank(List.of(blank, filled), "LBORRES"));
        assertFalse(GroupKeyIdentity.allBlank(List.of(lacking), "LBORRES"),
                "no member carries it: nothing to be blank");
        assertFalse(GroupKeyIdentity.allBlank(List.of(), "LBORRES"));
    }


    /**
     * CJ-2 W7 (IDX): the column is judged wherever it stands — at a member's first position too.
     */
    @Test
    void aColumnAtAMembersFirstPositionIsJudged()
    {
        IDataTable first = RealTables.of("LBCH").str("LBORRES", "").str("USUBJID", "01").build();
        assertTrue(GroupKeyIdentity.allBlank(List.of(first), "LBORRES"));
    }
}
