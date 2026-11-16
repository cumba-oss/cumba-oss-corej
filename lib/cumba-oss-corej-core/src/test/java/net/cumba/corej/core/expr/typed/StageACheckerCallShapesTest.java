package net.cumba.corej.core.expr.typed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.SequencedMap;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.expr.eval.CollectedDates;
import net.cumba.corej.core.model.MatchDataset;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.report.Severity;
import org.junit.jupiter.api.Test;

/**
 * {@link StageAChecker} on call shapes its main test does not write: the temporal calls' arity and
 * {@code format=} findings, and the undeclared arm reading a {@code find_vars} name or the leading
 * literal of a {@code colref(concat(…))}.
 */
class StageACheckerCallShapesTest
{

    private static StageAReport check(Rule aRule, String aExpression)
    {
        SequencedMap<Severity, Expr> levels = new LinkedHashMap<>();
        levels.put(Severity.ERROR, CheckExpressionParser.parse(aExpression));
        return StageAChecker.check(aRule, levels);
    }


    private static StageAReport check(String aExpression)
    {
        return check(new Rule(), aExpression);
    }


    private static List<StageAErrorKind> kinds(StageAReport aReport)
    {
        return aReport.findings().stream().map(StageAFinding::kind).distinct().toList();
    }


    /** A rule whose one Match_Datasets entry is a Child {@code SUPP--} join. */
    private static Rule suppChild()
    {
        Rule rule = new Rule();
        MatchDataset match = new MatchDataset();
        match.setName("SUPP--");
        match.setKeys(List.of("USUBJID", "IDVAR", "IDVARVAL"));
        match.setChild(true);
        rule.setMatchDatasets(List.of(match));
        return rule;
    }


    /**
     * The temporal calls take one argument, and {@code date} / {@code time} at most the
     * collected-date keyword — a known string literal, never over a list, never reading a number.
     */
    @Test
    void theTemporalCallsArityAndFormatFindings()
    {
        assertEquals(
                List.of(new StageAFinding(StageAErrorKind.ARITY,
                        "date takes exactly one argument and at most the keyword format=")),
                check("date(AESTDTC, AEENDTC) == AESTDTC").findings());
        assertEquals(
                List.of(new StageAFinding(StageAErrorKind.ARITY,
                        "earliest_possible takes exactly one argument")),
                check("earliest_possible(AESTDTC, AEENDTC) == AESTDTC").findings());
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE),
                kinds(check("date(AESTDAT, format=\"YYYY\") == AESTDTC")));
        assertEquals(List.of(), kinds(check("date(AESTDAT, format=\"DD-MON-YYYY\") == AESTDTC")));
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE),
                kinds(check("date(1, format=\"DD-MON-YYYY\") == AESTDTC")), "a number");
        StageAReport overList = check("AESTDTC in date([\"01-JAN-2020\"], format=\"DD-MON-YYYY\")");
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE), kinds(overList), "a list");
        assertTrue(
                overList.findings().stream()
                        .anyMatch(f -> f.message().contains(CollectedDates.listRefusal("date"))),
                overList.findings()::toString);
    }


    /**
     * The undeclared arm reads a {@code find_vars} name and a {@code colref(concat(…))} leading
     * literal exactly as it reads {@code colref("SUPPAE.QVAL")}; a {@code find_vars} regex
     * ({@code /…/}) names no qualifier.
     */
    @Test
    void aFindVarsNameOrALeadingConcatLiteralIsJudgedLikeAColrefName()
    {
        for (String expression : List.of("count(find_vars(\"SUPPAE.Q*\")) > 0",
                "colref(concat(\"SUPPAE.\", \"QVAL\")) == \"x\""))
        {
            assertEquals(List.of(StageAErrorKind.DOTTED_REF_UNDECLARED),
                    kinds(check(suppChild(), expression)), expression);
        }
        assertEquals(List.of(),
                kinds(check(suppChild(), "count(find_vars(\"/^SUPPAE[.]Q/\")) > 0")));
    }
}
