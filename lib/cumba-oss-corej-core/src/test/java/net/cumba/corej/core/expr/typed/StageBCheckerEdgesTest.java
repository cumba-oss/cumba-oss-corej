package net.cumba.corej.core.expr.typed;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import java.util.Set;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.model.MatchDataset;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;

/**
 * {@link StageBChecker}'s Filter binding over the names a written {@code colref} spells: a bare
 * name is a plain column of the joined dataset, a name holding a dot anywhere — its first character
 * included — is not.
 */
class StageBCheckerEdgesTest
{

    /** A rule joining AE under the given Filter, its Check reading the primary only. */
    private static Rule filtered(String aFilter)
    {
        Rule rule = new Rule();
        rule.setCheckExpr(CheckExpressionParser.parse("not empty(USUBJID)"));
        rule.setEffectiveOutputVariables(List.of());
        rule.setExcludedOutputVariables(Set.of());
        MatchDataset match = new MatchDataset();
        match.setName("AE");
        match.setKeys(List.of("USUBJID"));
        match.setFilter(aFilter);
        rule.setMatchDatasets(List.of(match));
        return rule;
    }


    private static List<String> filterBindings(String aFilter)
    {
        IDataTable primary = MockTable.of().col("USUBJID", "S1").build();
        Map<String, Set<String>> inventory = Map.of("AE", Set.of("USUBJID", "AETERM"));
        return StageBChecker.check(filtered(aFilter), primary, true, inventory::get, Set.of())
                .findings().stream().filter(f -> f.kind() == StageBErrorKind.FILTER_UNRESOLVABLE)
                .map(StageBFinding::binding).toList();
    }


    /**
     * D89: a written {@code colref} name with no dot is a plain column of the joined dataset, bound
     * like any other ({@code AESEV} is absent from AE: unresolvable); a name whose dot is its first
     * character is no plain column and is not bound here (stage A owns the dotted names).
     */
    @Test
    void aLeadingDotColrefNameIsNoPlainFilterColumn()
    {
        assertEquals(List.of("AE.AESEV"), filterBindings("colref(\"AESEV\") == \"x\""));
        assertEquals(List.of(), filterBindings("colref(\"AETERM\") == \"x\""));
        assertEquals(List.of(), filterBindings("colref(\".AESEV\") == \"x\""));
        assertEquals(List.of(), filterBindings("colref([\".AESEV\", \"AETERM\"]) == \"x\""));
    }
}
