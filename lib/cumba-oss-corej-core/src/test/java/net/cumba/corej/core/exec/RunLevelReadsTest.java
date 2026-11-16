package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.eval.CollectedDateTokens;
import net.cumba.corej.core.expr.eval.UndeclaredRunOptionException;
import net.cumba.corej.core.model.CheckCondition;
import net.cumba.corej.core.model.CheckConditionAll;
import net.cumba.corej.core.model.CheckConditionAny;
import net.cumba.corej.core.model.CheckConditionExpression;
import net.cumba.corej.core.model.CheckConditionNot;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.report.Severity;
import org.junit.jupiter.api.Test;

/**
 * {@link RunLevelReads#decide}: the run-level read {@code collected_date_convention(part)} is
 * decided wherever it stands in the rule — a binding, the Precondition, a Check written as an
 * {@code all} / {@code any} / {@code not} tree, and at any depth of an expression (an {@code or}
 * part, a {@code not}, a call's keyword argument, a list literal's item). Each test places the read
 * in exactly one position, on a run that declares no convention, and asserts the SKIP's exception;
 * a walk that misses the position decides nothing and the rule would read "EXECUTED" whenever no
 * row reached the read.
 */
class RunLevelReadsTest
{

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String READ = "collected_date_convention(\"month_names\")";

    private static final Set<Severity> EVERY_LEVEL = EnumSet.allOf(Severity.class);

    /** A context of a run that declares no collected-date convention. */
    private static EvaluationContext undeclaredRun()
    {
        return EvaluationContext.builder().table(RealTables.of("DM").str("BRTHMO", "").build())
                .collectedDateTokens(CollectedDateTokens.DEFAULT).build();
    }


    private static CheckConditionExpression expr(String aSource)
    {
        return new CheckConditionExpression(CheckExpressionParser.parse(aSource), aSource);
    }


    private static Rule checking(CheckCondition aCheck)
    {
        Rule rule = new Rule();
        rule.setCheck(aCheck);
        return rule;
    }


    private static void assertSkips(Rule aRule)
    {
        UndeclaredRunOptionException e = assertThrows(UndeclaredRunOptionException.class,
                () -> RunLevelReads.decide(aRule, EVERY_LEVEL, undeclaredRun()));
        assertTrue(e.getMessage().contains("--date-month-names"), e.getMessage());
    }


    /** The control: a rule without the read decides nothing. */
    @Test
    void aRuleWithoutTheReadDecidesNothing()
    {
        Rule rule = checking(expr("not empty(BRTHMO)"));
        RunLevelReads.decide(rule, EVERY_LEVEL, undeclaredRun());
        assertEquals("not empty(BRTHMO)",
                ((CheckConditionExpression) Objects.requireNonNull(rule.getCheck())).source());
    }


    /** A binding's expression is walked (bindings are walked on their own declaration). */
    @Test
    void aReadInABindingIsDecided() throws Exception
    {
        String json = MAPPER.writeValueAsString(Map.of("rules",
                Map.of("x", Map.of("Core", Map.of("Id", "RLR"), "Bindings",
                        List.of(Map.of("name", "$m", "expression", READ)), "Check",
                        Map.of("expression", "not empty(BRTHMO) and BRTHMO in $m"), "Outcome",
                        Map.of("Message", "m", "Output_Variables", List.of("BRTHMO"))))));
        Rule rule = Objects
                .requireNonNull(RulePackageLoader.loadFromString(json).getRules().get("x"));
        assertNull(rule.getLoadError(), rule.getLoadError());
        assertSkips(rule);
    }


    /** The Precondition is walked. */
    @Test
    void aReadInThePreconditionIsDecided()
    {
        Rule rule = checking(expr("not empty(BRTHMO)"));
        rule.setPrecondition(expr("not empty(" + READ + ")"));
        assertSkips(rule);
    }


    /** Every part of an {@code all} Check is walked. */
    @Test
    void aReadInAnAllCheckIsDecided()
    {
        assertSkips(checking(new CheckConditionAll(
                List.of(expr("not empty(BRTHMO)"), expr("BRTHMO in " + READ)))));
    }


    /** Every part of an {@code any} Check is walked. */
    @Test
    void aReadInAnAnyCheckIsDecided()
    {
        assertSkips(checking(
                new CheckConditionAny(List.of(expr("empty(BRTHMO)"), expr("BRTHMO in " + READ)))));
    }


    /** The inner condition of a {@code not} Check is walked. */
    @Test
    void aReadInANotCheckIsDecided()
    {
        assertSkips(checking(new CheckConditionNot(expr("BRTHMO in " + READ))));
    }


    /** Every part of an {@code or} is walked, not only the first. */
    @Test
    void aReadInAnOrPartIsDecided()
    {
        assertSkips(checking(expr("empty(BRTHMO) or BRTHMO in " + READ)));
    }


    /** The operand of a {@code not} is walked. */
    @Test
    void aReadUnderANotIsDecided()
    {
        assertSkips(checking(expr("not (BRTHMO in " + READ + ")")));
    }


    /** A call's keyword arguments are walked, not only its positional ones. */
    @Test
    void aReadInAKeywordArgumentIsDecided()
    {
        assertSkips(checking(expr("not empty(index_of(BRTHMO, values=" + READ + "))")));
    }


    /** A list literal's items are walked. */
    @Test
    void aReadInAListLiteralItemIsDecided()
    {
        assertSkips(checking(expr("BRTHMO in [\"X\", " + READ + "]")));
    }


    /**
     * A read whose call does not bind (one positional argument too many — the compiler's own load
     * error) names no part, and the run-level arm decides nothing for it: the load gate, not this
     * arm, refuses the rule.
     */
    @Test
    void aReadThatDoesNotBindDecidesNothing()
    {
        Rule rule = checking(
                expr("BRTHMO in collected_date_convention(\"month_names\", \"x\", \"y\")"));
        RunLevelReads.decide(rule, EVERY_LEVEL, undeclaredRun());
        assertSkips(checking(expr("BRTHMO in " + READ)));
    }
}
