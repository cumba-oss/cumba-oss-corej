package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.model.Rule;
import org.junit.jupiter.api.Test;

/**
 * {@link AbsentDatasetSkip#conditionalPresenceDataset} answers {@code null} — never a blank name —
 * for no rule, for a rule with a load error, and for a conjunction asserting TWO absences (no
 * single dataset is reported).
 */
class AbsentDatasetSkipConditionalEdgesTest
{

    /** A hand-built rule whose Check is {@code check}. */
    private static Rule checking(String check)
    {
        Rule rule = new Rule();
        rule.setCheckExpr(CheckExpressionParser.parse(check));
        return rule;
    }


    @Test
    void noRuleAndALoadErrorRuleReportNoDataset()
    {
        assertNull(AbsentDatasetSkip.conditionalPresenceDataset(null));
        Rule broken = checking("ds_exists(\"TA\") and not ds_exists(\"EX\")");
        assertEquals("EX", AbsentDatasetSkip.conditionalPresenceDataset(broken),
                "control: the conjunction reports EX");
        broken.setLoadError("bad");
        assertNull(AbsentDatasetSkip.conditionalPresenceDataset(broken));
    }


    @Test
    void twoAssertedAbsencesReportNoDataset()
    {
        assertNull(AbsentDatasetSkip.conditionalPresenceDataset(
                checking("ds_exists(\"TA\") and not ds_exists(\"EX\") and not ds_exists(\"EC\")")));
    }
}
