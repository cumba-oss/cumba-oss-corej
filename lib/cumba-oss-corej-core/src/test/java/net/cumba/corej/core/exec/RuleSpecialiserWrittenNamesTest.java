package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.List;
import java.util.Objects;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ExpressionPrinter;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.model.CheckConditionExpression;
import net.cumba.corej.core.model.CompiledBinding;
import net.cumba.corej.core.model.GroupingSpec;
import net.cumba.corej.core.model.Outcome;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RuleCore;
import net.cumba.corej.core.model.Sensitivity;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;

/**
 * {@link RuleSpecialiser}'s splice-member inlining keeps a {@code $} member whose binding holds no
 * WRITTEN name a run-time splice — a binding of a non-name literal, a string that does not classify
 * as a name, a string literal not carrying text — so the member stays in its list as written; and a
 * {@code Grouping} block without {@code Variables} is no change.
 */
class RuleSpecialiserWrittenNamesTest
{

    private static final String CHECK = "record_count(group=[USUBJID, $k]) > 1";

    private static IDataTable ae()
    {
        return MockTable.of().name("AE").col("USUBJID", "A").col("AESTDTC", "2020-01-01").build();
    }


    private static Rule exprRule(String expression)
    {
        Rule rule = new Rule();
        RuleCore core = new RuleCore();
        core.setId("TEST-WN");
        rule.setCore(core);
        rule.setSensitivity(Sensitivity.RECORD);
        rule.setCheck(
                new CheckConditionExpression(CheckExpressionParser.parse(expression), expression));
        Outcome outcome = new Outcome();
        outcome.setMessage("m");
        rule.setOutcome(outcome);
        net.cumba.corej.core.RulePackageLoader.installNativeExpr(rule);
        return rule;
    }


    /** The specialised Check of {@link #CHECK} with {@code $k} bound to {@code held}. */
    private static String specialisedCheck(Expr held)
    {
        Rule rule = exprRule(CHECK);
        rule.setCompiledBindings(List.of(new CompiledBinding("$k", held, List.of(), null)));
        Rule specialised = Objects.requireNonNull(RuleSpecialiser.specialise(rule, ae(), "AE"));
        return ExpressionPrinter.print(Objects.requireNonNull(specialised.getCheckExpr()));
    }


    /** A binding of a number writes no name: the member stays the run-time splice. */
    @Test
    void aNonNameLiteralBindingStaysASplice()
    {
        assertEquals(CHECK, specialisedCheck(CheckExpressionParser.parse("3")));
    }


    /** A string that does not classify as an operand (the empty one) stays the splice. */
    @Test
    void aStringThatIsNoNameStaysASplice()
    {
        assertEquals(CHECK, specialisedCheck(new Expr.Lit(Expr.LitKind.STRING, "")));
    }


    /** A string literal whose payload is not text writes no name either. */
    @Test
    void aStringLiteralWithoutTextStaysASplice()
    {
        assertEquals(CHECK, specialisedCheck(new Expr.Lit(Expr.LitKind.STRING, 7L)));
    }


    /** Control: a written name is inlined at its place in the list. */
    @Test
    void controlAWrittenNameIsInlined()
    {
        assertEquals("record_count(group=[USUBJID, AESEQ]) > 1",
                specialisedCheck(CheckExpressionParser.parse("\"--SEQ\"")));
    }


    /**
     * A {@code Grouping} without {@code Variables} is kept as the very block (its variables stay
     * unset) while the rest of the rule is specialised.
     */
    @Test
    void aGroupingWithoutVariablesIsNoChange()
    {
        Rule rule = exprRule("--STDTC == \"X\"");
        GroupingSpec grouping = new GroupingSpec();
        rule.setGrouping(grouping);
        Rule specialised = Objects.requireNonNull(RuleSpecialiser.specialise(rule, ae(), "AE"));
        assertNotSame(rule, specialised, "premise: the Check is specialised");
        assertSame(grouping, specialised.getGrouping());
        assertNull(specialised.getGrouping().getVariables());
    }
}
