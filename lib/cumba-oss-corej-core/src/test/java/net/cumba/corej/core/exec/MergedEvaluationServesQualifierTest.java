package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.util.List;
import net.cumba.corej.core.model.MatchDataset;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import org.junit.jupiter.api.Test;

/**
 * {@link MergedEvaluation.Built#servesQualifier} answers {@code true} for a SUPP part's qualifier
 * only: a keyed (non-SUPP) partner's column, the primary's own column and a name the view lacks are
 * no qualifier the view serves.
 */
class MergedEvaluationServesQualifierTest
{

    /** XX keyed to DM by USUBJID: no SUPP part, so nothing is a served qualifier. */
    @Test
    void aKeyedPartnersColumnIsNoServedQualifier()
    {
        IDataTable xx = RealTables.of("XX").str("USUBJID", "S1", "S2").str("XXVAL", "a", "b")
                .build();
        IDataTable dm = RealTables.of("DM").str("USUBJID", "S1", "S2").str("AGE", "3", "4").build();
        MatchDataset entry = new MatchDataset();
        entry.setName("DM");
        entry.setKeys(List.of("USUBJID"));
        entry.setJoinType("left");
        Rule rule = new Rule();
        rule.setMatchDatasets(List.of(entry));
        MergedEvaluation.Built built = MergedEvaluation.build(rule, xx, xx,
                RealTables.inventoryOf(xx, dm), null, "R", "XX");
        assertNotNull(built);
        assertFalse(built.servesQualifier("AGE"), "the keyed partner's column");
        assertFalse(built.servesQualifier("XXVAL"), "the primary's own column");
        assertFalse(built.servesQualifier("NOSUCH"), "a name the view lacks");
    }

}
