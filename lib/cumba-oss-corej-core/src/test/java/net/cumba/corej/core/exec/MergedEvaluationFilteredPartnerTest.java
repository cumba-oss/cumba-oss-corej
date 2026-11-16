package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.util.List;
import net.cumba.corej.core.model.MatchDataset;
import net.cumba.datatable.IDataTable;
import org.junit.jupiter.api.Test;

/**
 * A {@code Match_Datasets} entry with a {@code Filter}, merged through the library-only build
 * ({@link MergedEvaluation#build} with a run naming no define, dictionary or shared cache —
 * {@code RunFacts.ofLibrary}): the filter narrows the partner before the join, so a record whose
 * only partner row the filter drops reads unmatched.
 */
class MergedEvaluationFilteredPartnerTest
{

    @Test
    void theFilterNarrowsThePartnerBeforeTheJoin()
    {
        IDataTable ae = RealTables.of("AE").str("USUBJID", "A", "B").str("AETERM", "x", "y")
                .build();
        IDataTable dm = RealTables.of("DM").str("USUBJID", "A", "B").str("SEX", "F", "M").build();
        MatchDataset md = new MatchDataset();
        md.setName("DM");
        md.setKeys(List.of("USUBJID"));
        md.setJoinType("left");
        md.setFilter("SEX == \"F\"");
        MergedEvaluation.Built built = ExecCalls.expand(ae, List.of(md),
                name -> "DM".equalsIgnoreCase(name) ? dm : null, "R");
        assertNotNull(built);
        JoinLookup lookup = built.lookups().get("DM");
        assertNotNull(lookup);
        assertEquals("F", lookup.lookupValue(ae, 0, "SEX", false).getValueAsString());
        assertEquals(false, lookup.matchedRow(ae, 1), "B's only DM row is filtered out");
    }
}
