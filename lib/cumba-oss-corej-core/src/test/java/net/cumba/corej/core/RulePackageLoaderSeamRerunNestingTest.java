package net.cumba.corej.core;

import static net.cumba.corej.core.NoCheckAssertions.NEUTRAL_CHECK;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.model.Rule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * The re-run after a {@code CHECKER_FAILURE} ({@link RulePackageLoader#rerunSeamsUnjudged}) judges
 * a construct wherever it stands in a level, a compiled binding or a {@code Match_Datasets} Filter
 * (Pack CJ-2 W1, the WALK / WALKV survivors of {@code validateRegistryCallSeams},
 * {@code rerunSeamsUnjudged}, {@code rejectNonConditionBindings} and
 * {@code firstBindingReference}). {@code RulePackageLoaderSeamRerunTest} pins each refusal with the
 * construct at the top level; these tests nest it in every composite position ({@link ExprNesting})
 * and assert the same refusal.
 */
class RulePackageLoaderSeamRerunNestingTest
{

    /** A registry call the unjudged seam refuses: a literal at {@code dy}'s column slot. */
    private static final String SEAM_HIT = "dy(\"AESTDTC\", RFSTDTC)";

    private static final String SEAM_REFUSAL = "not the literal AESTDTC";

    private static final String NOT_A_CONDITION = "bare reference '$w' is not a boolean";

    private static final ObjectMapper JSON = new ObjectMapper();

    private static List<net.cumba.corej.core.expr.ast.Expr> levels(String text)
    {
        return List.of(CheckExpressionParser.parse(text));
    }


    private static Rule load(Map<String, Object> rule) throws Exception
    {
        String json = JSON.writeValueAsString(Map.of("rules", Map.of("x", rule)));
        Rule loaded = RulePackageLoader.loadFromString(json).getRules().get("x");
        assertNotNull(loaded, json);
        return loaded;
    }


    /** A rule that loads clean with a neutral Check and the given bindings. */
    private static Rule cleanRule(List<Map<String, String>> bindings) throws Exception
    {
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("Core", Map.of("Id", "CFX-RERUN-NEST"));
        if (!bindings.isEmpty())
        {
            rule.put("Bindings", bindings);
        }
        rule.put("Match_Datasets", List.of(Map.of("Name", "AE")));
        rule.put("Check", Map.of("expression", NEUTRAL_CHECK));
        rule.put("Outcome", Map.of("Message", "m"));
        Rule loaded = load(rule);
        assertNull(loaded.getLoadError(), loaded.getLoadError());
        return loaded;
    }

    // -----------------------------------------------------------------------
    // validateRegistryCallSeams
    // -----------------------------------------------------------------------


    static Stream<ExprNesting.Placed> seamPlacements()
    {
        List<ExprNesting.Placed> placed = new ArrayList<>(
                ExprNesting.operand(SEAM_HIT, "1", NEUTRAL_CHECK));
        // a keyword argument of another call
        placed.add(new ExprNesting.Placed("kwarg",
                "record_count(filter=(" + SEAM_HIT + " == 1)) > 0"));
        return placed.stream();
    }


    /**
     * The unjudged seams reach a registry call under every composite: {@code and} / {@code or}
     * parts, {@code not}, either comparison operand, a list item and a keyword argument.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("seamPlacements")
    void theUnjudgedSeamsReachACallWhereverItStands(ExprNesting.Placed placed) throws Exception
    {
        Rule rule = cleanRule(List.of());
        assertTrue(RulePackageLoader.rerunSeamsUnjudged(rule, levels(placed.text()), null),
                placed.position());
        assertTrue(String.valueOf(rule.getLoadError()).contains(SEAM_REFUSAL),
                placed.position() + ": " + rule.getLoadError());
    }


    /**
     * The re-run judges each compiled binding's expression too, not only the levels: with neutral
     * levels, only the binding's seam can make it report a refusal. (The binding's own compile
     * refuses it at load already; the re-run is tested directly.)
     */
    @Test
    void theUnjudgedSeamsReachACompiledBinding() throws Exception
    {
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("Core", Map.of("Id", "CFX-RERUN-NEST"));
        source.put("Bindings", List.of(Map.of("name", "$d", "expression", SEAM_HIT + " == 1")));
        source.put("Check", Map.of("expression", NEUTRAL_CHECK));
        source.put("Outcome", Map.of("Message", "m"));
        Rule rule = load(source);
        assertFalse(rule.getCompiledBindings().isEmpty(), "the binding is compiled");
        assertTrue(RulePackageLoader.rerunSeamsUnjudged(rule, levels(NEUTRAL_CHECK), null));
        Rule control = cleanRule(
                List.of(Map.of("name", "$d", "expression", "dy(AESTDTC, RFSTDTC)" + " == 1")));
        assertFalse(RulePackageLoader.rerunSeamsUnjudged(control, levels(NEUTRAL_CHECK), null),
                control.getLoadError());
    }

    // -----------------------------------------------------------------------
    // rejectNonConditionBindings
    // -----------------------------------------------------------------------


    /** A rule binding {@code $v: DTHFL} and the value alias {@code $w: $v}, loaded clean. */
    private static Rule aliasRule() throws Exception
    {
        return cleanRule(List.of(Map.of("name", "$v", "expression", "DTHFL"),
                Map.of("name", "$w", "expression", "$v")));
    }


    static Stream<ExprNesting.Placed> conditionPositionPlacements()
    {
        List<ExprNesting.Placed> placed = new ArrayList<>(
                ExprNesting.condition("$w", NEUTRAL_CHECK));
        // a condition context again inside a value position: a comparison operand, a call
        // argument, a keyword argument, a list item
        placed.add(new ExprNesting.Placed("operand-left", "(not $w) == true"));
        placed.add(new ExprNesting.Placed("operand-right", "true == (not $w)"));
        placed.add(new ExprNesting.Placed("call-arg", "empty((not $w))"));
        placed.add(new ExprNesting.Placed("list-item", "true in [(not $w), false]"));
        return placed.stream();
    }


    /**
     * A value binding read at a condition position is refused on the re-run at every condition
     * position: an {@code and} / {@code or} part, a {@code not}, and a condition context nested in
     * a comparison operand, a call argument or a list item.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("conditionPositionPlacements")
    void aValueBindingAtAConditionPositionIsRefusedWhereverItStands(ExprNesting.Placed placed)
        throws Exception
    {
        Rule rule = aliasRule();
        assertTrue(RulePackageLoader.rerunSeamsUnjudged(rule, levels(placed.text()), null),
                placed.position());
        assertTrue(String.valueOf(rule.getLoadError()).contains(NOT_A_CONDITION),
                placed.position() + ": " + rule.getLoadError());
    }


    /** A keyword argument is a value position whose logical connective is a condition context. */
    @Test
    void aValueBindingUnderAKeywordArgumentsConnectiveIsRefused() throws Exception
    {
        // a dataset-level value (a per-row one is the per-row seam's refusal inside a filter=)
        Rule rule = cleanRule(
                List.of(Map.of("name", "$n", "expression", "record_count(domain=\"AE\")")));
        assertTrue(RulePackageLoader.rerunSeamsUnjudged(rule,
                levels("record_count(filter=(not $n)) > 0"), null));
        assertTrue(String.valueOf(rule.getLoadError())
                .contains("the binding $n is not a boolean condition"), rule.getLoadError());
    }

    // -----------------------------------------------------------------------
    // firstBindingReference (the Match_Datasets Filter)
    // -----------------------------------------------------------------------


    static Stream<ExprNesting.Placed> filterReferencePlacements()
    {
        return ExprNesting.operand("$p", "AETERM", NEUTRAL_CHECK).stream();
    }


    /** A {@code $} in a Filter is refused on the re-run wherever it stands, list items included. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("filterReferencePlacements")
    void aBindingReferenceInAFilterIsRefusedWhereverItStands(ExprNesting.Placed placed)
        throws Exception
    {
        Rule rule = cleanRule(List.of(Map.of("name", "$p", "expression", "AETERM")));
        rule.getMatchDatasets().get(0).setFilter(placed.text());
        assertTrue(RulePackageLoader.rerunSeamsUnjudged(rule, levels(NEUTRAL_CHECK), null),
                placed.position());
        assertTrue(String.valueOf(rule.getLoadError()).contains("references '$p'"),
                placed.position() + ": " + rule.getLoadError());
    }


    /** The control: the same Filter shapes over a plain column are not refused. */
    @Test
    void aFilterWithoutABindingReferenceIsNotRefused() throws Exception
    {
        for (ExprNesting.Placed placed : ExprNesting.operand("\"y\"", "AETERM", NEUTRAL_CHECK))
        {
            Rule rule = cleanRule(List.of(Map.of("name", "$p", "expression", "AETERM")));
            rule.getMatchDatasets().get(0).setFilter(placed.text());
            assertFalse(RulePackageLoader.rerunSeamsUnjudged(rule, levels(NEUTRAL_CHECK), null),
                    placed.position() + ": " + rule.getLoadError());
        }
    }
}
