package net.cumba.corej.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.model.CheckConditionExpression;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RuleCore;
import org.junit.jupiter.api.Test;

/**
 * {@link TupleJoinTokenLint} walks every node of the Check, a list literal's members included: a
 * tuple membership reached only through a call argument inside a list literal warns as one written
 * anywhere else does.
 */
class TupleJoinTokenLintEdgesTest
{

    private static List<String> lint(String aCheck)
    {
        Rule rule = new Rule();
        RuleCore core = new RuleCore();
        core.setId("T-TJ");
        rule.setCore(core);
        Expr check = CheckExpressionParser.parse(aCheck);
        rule.setCheck(new CheckConditionExpression(check, aCheck));
        List<String> warnings = new ArrayList<>();
        TupleJoinTokenLint.check(rule, warnings);
        return warnings;
    }


    /**
     * A tuple membership inside a call argument that is itself a list literal member is walked: the
     * bare {@code AESEQ} facing {@code IDVARVAL} warns, as it does written at the top.
     */
    @Test
    void aTupleMembershipInsideAListLiteralMemberWarns()
    {
        String membership = "tuple(USUBJID, AESEQ) not in distinct([USUBJID, IDVARVAL],"
                + " domain=\"SUPPAE\")";
        List<String> top = lint(membership);
        assertEquals(1, top.size(), top.toString());
        List<String> nested = lint("\"Y\" in [coalesce((" + membership + "), \"N\")]");
        assertEquals(top, nested);
        assertTrue(nested.get(0).startsWith("[T-TJ] tuple(…) compares the numeric column AESEQ"),
                nested.get(0));
    }
}
