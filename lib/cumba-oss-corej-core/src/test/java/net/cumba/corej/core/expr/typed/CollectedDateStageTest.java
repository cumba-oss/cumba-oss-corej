package net.cumba.corej.core.expr.typed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.SequencedMap;
import java.util.Set;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.expr.typed.ExprType.Primitive;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.report.Severity;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;

/**
 * Stage A and stage B over the collected-date keyword ({@code PLAN-corej-engine-cdash-dates-
 * scenarios} C-1b): {@code date(x, format=…)} / {@code time(x, format=…)} and the three date
 * predicates' {@code format=} are accepted — no {@code ARITY} finding — and typed as the conversion
 * they are, and neither stage reads the collected operand as ISO 8601 text: no {@code ISO_TEXT}
 * expectation, so no D55 observation over a numeric column.
 */
class CollectedDateStageTest
{

    private static final String F = "format=\"DD-MON-YYYY\"";

    private static StageAReport check(String expression)
    {
        SequencedMap<Severity, Expr> levels = new LinkedHashMap<>();
        levels.put(Severity.ERROR, CheckExpressionParser.parse(expression));
        return StageAChecker.check(new Rule(), levels);
    }


    private static List<StageAErrorKind> kinds(StageAReport report)
    {
        return report.findings().stream().map(StageAFinding::kind).distinct().toList();
    }


    private static StageBReport checkB(String expression, IDataTable table)
    {
        Rule rule = new Rule();
        rule.setCheckExpr(CheckExpressionParser.parse(expression));
        rule.setEffectiveOutputVariables(List.of());
        rule.setExcludedOutputVariables(Set.of());
        return StageBChecker.check(rule, table, true, null, Set.of());
    }


    @Test
    void theKeywordIsAcceptedOnTheConversionsAndThePredicates()
    {
        for (String expr : new String[]
        {
                "date(PCENDAT, " + F + ") < date(PCDAT, " + F + ")",
                "date(concat(PCENDAT, \" \", PCENTIM), format=\"DD-MON-YYYY HH:MM\") < date(PCDAT, "
                        + F + ")",
                "time(PCTIM, format=\"HH:MM\") < time(\"10:30\")",
                "not is_complete_date(MBDAT, " + F + ")",
                "is_valid_date(value(), " + F + ") and is_partial_date(value(), " + F + ")",
                "date(earliest_possible(date(MBDAT, " + F + "))) < date(\"2020-01-01\")"
        })
        {
            assertEquals(List.of(), kinds(check(expr)), expr);
        }
    }


    @Test
    void theDateOfThreeFieldsIsAcceptedAsTheTextOfADate()
    {
        // P2: date_from_parts answers ISO text (a --DTC is text), so the date predicates take it
        // and a date() comparison reads it
        assertEquals(List.of(), kinds(check(
                "not empty(BRTHDD) and not is_valid_date(date_from_parts(BRTHYY, BRTHMO, BRTHDD))")));
        // the text against a date is the observe-only mixed comparison (disarmed), never armed
        assertEquals(List.of(),
                check("date_from_parts(BRTHYY, BRTHMO, BRTHDD) < date(\"2000-01-01\")")
                        .armedFindings());
        assertEquals(Primitive.STRING,
                check("is_valid_date(date_from_parts(BRTHYY, BRTHMO, BRTHDD))").typedLevels()
                        .get(Severity.ERROR).children().get(0).type());
    }


    @Test
    void aConvertedPredicateOperandIsJudgedAsTheIsoConversionIs()
    {
        // date(…) is a DATE and the date predicates read text, with the keyword or without it:
        // the keyword adds no finding of its own, so a rule spells the direct form
        // is_valid_date(X, format=…) (DS-D2's agreement of the two forms is the evaluator's)
        assertEquals(kinds(check("not is_valid_date(date(MBDAT))")),
                kinds(check("not is_valid_date(date(MBDAT, " + F + "))")));
    }


    @Test
    void theConversionKeepsItsType()
    {
        TypedExpr root = check("date(PCENDAT, " + F + ") < date(PCDAT, " + F + ")").typedLevels()
                .get(Severity.ERROR);
        assertEquals(Primitive.DATE, root.children().get(0).type());
        assertEquals(Primitive.TIME, check("time(PCTIM, format=\"HH:MM\") < time(\"10:30\")")
                .typedLevels().get(Severity.ERROR).children().get(0).type());
    }


    @Test
    void aNumericColumnUnderTheKeywordIsNoIsoRead()
    {
        IDataTable table = MockTable.of().colDouble("ASTDT", 20000.0).col("PCDAT", "15-JAN-2020")
                .build();
        StageBReport iso = checkB("date(ASTDT) < date(\"2020-01-01\")", table);
        assertFalse(
                iso.findings().stream()
                        .noneMatch(f -> f.kind() == StageBErrorKind.DATE_CONVERSION_OVER_NUMERIC),
                "the ISO conversion over a numeric column is D55's observation");
        StageBReport collected = checkB("date(ASTDT, " + F + ") < date(PCDAT, " + F + ")", table);
        assertTrue(
                collected.findings().stream()
                        .noneMatch(f -> f.kind() == StageBErrorKind.DATE_CONVERSION_OVER_NUMERIC),
                "the collected conversion reads no ISO text: " + collected.findings());
    }

}
