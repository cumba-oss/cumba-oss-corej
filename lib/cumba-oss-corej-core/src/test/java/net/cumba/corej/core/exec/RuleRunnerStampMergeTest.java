package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.List;
import net.cumba.corej.core.model.Rule;
import org.junit.jupiter.api.Test;

/**
 * {@link RuleRunner#stampMerge} without a merged view (UNREACHABLE-AUDIT group 2): the producers
 * record no partner rows unless the execution ran on a merge, so no run reaches the strip — and a
 * result that did carry them must lose them: partner rows never travel without the descriptor that
 * names their parts ({@code PLAN-feature-finding-merge-view} FMV-D1).
 */
class RuleRunnerStampMergeTest
{

    private static RuleExecutionResult result(ViolationPartners aPartners)
    {
        return RuleExecutionResult.builder().ruleId("R1").violations(List.of()).totalRows(1)
                .partnerRows(aPartners).build();
    }


    @Test
    void withoutAViewPartnerRowsAreStripped()
    {
        RuleExecutionResult carrying = result(new ViolationPartners(1, new int[]
        {
                3
        }));
        assertNotNull(carrying.getPartnerRows(), "the control: the input carries partner rows");
        RuleExecutionResult stamped = RuleRunner.stampMerge(new Rule(), null, carrying);
        assertNull(stamped.getPartnerRows());
        assertNull(stamped.getMerge());
        assertEquals("R1", stamped.getRuleId(), "the rest of the result is kept");
    }


    @Test
    void withoutAViewAResultWithoutPartnerRowsIsReturnedAsIs()
    {
        RuleExecutionResult plain = RuleExecutionResult.builder().ruleId("R1").violations(List.of())
                .totalRows(1).build();
        assertSame(plain, RuleRunner.stampMerge(new Rule(), null, plain));
    }
}
