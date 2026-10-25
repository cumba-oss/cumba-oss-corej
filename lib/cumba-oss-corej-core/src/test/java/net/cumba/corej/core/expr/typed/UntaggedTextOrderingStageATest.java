package net.cumba.corej.core.expr.typed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.SequencedMap;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.report.Severity;
import org.junit.jupiter.api.Test;

/**
 * {@code SVY OQ5} ({@code PLAN-value-semantics-ruled-unbuilt} VS1, VS-Q1 (b)): an order comparison
 * whose two operands are statically non-numeric (string, date, time, duration) and carry no routing
 * marker is {@link StageAErrorKind#UNTAGGED_TEXT_ORDERING} — the compiled route for it is the plain
 * numeric comparison, which never holds for dates or words.
 *
 * <p>
 * The planted controls are the arms of the predicate: each positive is one operand-type pair the
 * kind must see; each negative is one way out of it (a marker on either side, a column operand, a
 * number, an equality operator). A predicate that dropped any conjunct turns one of them.
 * </p>
 */
class UntaggedTextOrderingStageATest
{

    private static List<StageAErrorKind> kinds(String expression)
    {
        SequencedMap<Severity, Expr> levels = new LinkedHashMap<>();
        levels.put(Severity.ERROR, CheckExpressionParser.parse(expression));
        return StageAChecker.check(new Rule(), levels).findings().stream().map(StageAFinding::kind)
                .distinct().toList();
    }


    private static List<String> messages(String expression)
    {
        SequencedMap<Severity, Expr> levels = new LinkedHashMap<>();
        levels.put(Severity.ERROR, CheckExpressionParser.parse(expression));
        return StageAChecker.check(new Rule(), levels).findings().stream()
                .filter(f -> f.kind() == StageAErrorKind.UNTAGGED_TEXT_ORDERING)
                .map(StageAFinding::message).toList();
    }


    @Test
    void anUntaggedOrderingBetweenTwoStringsIsTheFinding()
    {
        for (String op : List.of("<", ">", "<=", ">="))
        {
            assertEquals(List.of(StageAErrorKind.UNTAGGED_TEXT_ORDERING),
                    kinds("upper(AETERM) " + op + " \"M\""), op);
        }
        assertEquals(List.of(StageAErrorKind.UNTAGGED_TEXT_ORDERING), kinds("\"a\" < \"b\""));
        assertEquals(List.of(StageAErrorKind.UNTAGGED_TEXT_ORDERING),
                kinds("substring(AESTDTC, 1, 4) > \"2010\""),
                "digit text too: the numeric route orders it as numbers nobody asked for");
    }


    @Test
    void theSurveysOwnHullShapeIsTheFinding()
    {
        // the survey's example: both hull bounds type DATE at stage A but carry no runtime marker
        assertEquals(List.of(StageAErrorKind.UNTAGGED_TEXT_ORDERING),
                kinds("earliest_possible(MHENDTC) >= latest_possible(RFSTDTC)"));
        assertEquals(List.of(StageAErrorKind.UNTAGGED_TEXT_ORDERING),
                kinds("min_date(AESTDTC, domain=\"AE\", group=[USUBJID])"
                        + " > max_date(AEENDTC, domain=\"AE\", group=[USUBJID])"));
        assertEquals(List.of(StageAErrorKind.UNTAGGED_TEXT_ORDERING),
                kinds("earliest_date(AESTDTC, AEENDTC) < latest_date(AESTDTC, AEENDTC)"));
    }


    @Test
    void aDateAgainstAStringIsTheFindingBesideTheObservedMix()
    {
        // the §5.2 mix stays its own (observe-only) finding; the untagged order is the load error
        assertEquals(
                List.of(StageAErrorKind.UNTAGGED_TEXT_ORDERING,
                        StageAErrorKind.MIXED_DATE_STRING_COMPARISON),
                kinds("earliest_possible(MHENDTC) > \"2012-06-15\""));
    }


    @Test
    void oneMarkedSideIsEnough()
    {
        for (String expression : List.of(
                "date(earliest_possible(MHENDTC)) >= latest_possible(RFSTDTC)",
                "earliest_possible(MHENDTC) >= date(latest_possible(RFSTDTC))",
                "date(MHENDTC) > earliest_possible(RFSTDTC)",
                "num(substring(AESTDTC, 1, 4)) > 2010", "time(AESTTM) < time(\"10:00\")",
                "duration(AEDUR) > duration(\"PT9H\")",
                "duration_between(AESTDTC, AEENDTC) > duration(\"P1D\")"))
        {
            assertEquals(List.of(), messages(expression), expression);
        }
    }


    @Test
    void columnsNumbersAndEqualityStayOut()
    {
        for (String expression : List.of("AESTDTC > RFSTDTC", "AESTDTC > \"2012\"",
                "earliest_possible(MHENDTC) > RFSTDTC", "AESEQ > 5", "len(AETERM) > 200",
                "upper(AETERM) == \"M\"", "upper(AETERM) != \"M\"",
                "earliest_possible(MHENDTC) == latest_possible(RFSTDTC)"))
        {
            assertEquals(List.of(), messages(expression), expression);
        }
    }


    @Test
    void theMessageSaysHowToRepairIt()
    {
        List<String> found = messages("earliest_possible(MHENDTC) >= latest_possible(RFSTDTC)");
        assertEquals(1, found.size(), String.valueOf(found));
        assertTrue(found.get(0).contains("date(…)") && found.get(0).contains("SVY OQ5")
                && found.get(0).contains("earliest_possible(MHENDTC)"), found.get(0));
    }


    private static Rule load(String check, String extra) throws Exception
    {
        return RulePackageLoader.loadFromString("{\"rules\":{\"R\":{\"Core\":{\"Id\":\"T-OQ5\"}"
                + extra + ",\"Check\":{\"expression\":\"" + check.replace("\"", "\\\"")
                + "\"},\"Outcome\":{\"Message\":\"m\"}}}}").getRules().get("R");
    }


    @Test
    void theKindIsArmedAndParksTheRuleAtLoad() throws Exception
    {
        assertTrue(StageAErrorKind.UNTAGGED_TEXT_ORDERING.armed());
        Rule parked = load("earliest_possible(MHENDTC) >= latest_possible(RFSTDTC)", "");
        assertNotNull(parked.getLoadError());
        assertTrue(parked.getLoadError().contains("stage A")
                && parked.getLoadError().contains("SVY OQ5"), parked.getLoadError());
        assertNull(parked.getCheckExpr(), "a parked rule installs no Check");
        // the Precondition and a binding are roots too
        Rule pre = load("AESEQ > 0",
                ",\"Precondition\":{\"expression\":\"upper(AETERM) < \\\"M\\\"\"}");
        assertNotNull(pre.getLoadError(), "the Precondition is judged as a root");
        Rule bound = load("$late", ",\"Bindings\":[{\"name\":\"$late\",\"expression\":"
                + "\"earliest_possible(AESTDTC) > latest_possible(AEENDTC)\"}]");
        assertNotNull(bound.getLoadError(), "a binding expression is judged too");
        // the tagged repair loads
        Rule repaired = load("date(earliest_possible(MHENDTC)) >= latest_possible(RFSTDTC)", "");
        assertNull(repaired.getLoadError(), repaired.getLoadError());
        assertNotNull(repaired.getCheckExpr());
    }
}
