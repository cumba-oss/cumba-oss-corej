package net.cumba.corej.core.expr.typed;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SequencedMap;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.model.CompiledBinding;
import net.cumba.corej.core.model.MatchDataset;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RuleCore;
import net.cumba.datatable.report.Severity;
import net.cumba.datatable.testkit.LoggerCapture;
import org.junit.jupiter.api.Test;

/**
 * Stage A's finding messages and log lines (Pack CJ-2 W4, the LOG / MSG survivors of
 * {@link StageAChecker}). A finding's message is what a load error names, so it is asserted as
 * exact text on both sides of every message ternary; the log lines are asserted by their level and
 * their arguments, the wording being incidental.
 */
class StageACheckerMessageTest
{

    private static final String ID = "T-STAGEA";

    private static Rule rule()
    {
        Rule rule = new Rule();
        RuleCore core = new RuleCore();
        core.setId(ID);
        rule.setCore(core);
        rule.setId(ID);
        return rule;
    }


    private static SequencedMap<Severity, Expr> levels(String expression)
    {
        SequencedMap<Severity, Expr> levels = new LinkedHashMap<>();
        levels.put(Severity.ERROR, CheckExpressionParser.parse(expression));
        return levels;
    }


    private static List<String> messages(Rule rule, String expression)
    {
        return StageAChecker.check(rule, levels(expression)).findings().stream()
                .map(StageAFinding::message).toList();
    }


    private static List<String> messages(String expression)
    {
        return messages(rule(), expression);
    }


    private static Rule joining(String name)
    {
        Rule rule = rule();
        MatchDataset match = new MatchDataset();
        match.setName(name);
        match.setKeys(List.of("USUBJID"));
        match.setJoinType("left");
        rule.setMatchDatasets(List.of(match));
        return rule;
    }

    // ------------------------------------------------------------------
    // Finding messages
    // ------------------------------------------------------------------


    /** The fold probe's literal-case finding names the probe's own case, upper or lower. */
    @Test
    void theFoldProbeFindingNamesTheProbesOwnCase()
    {
        assertEquals(List.of("the upper(…) probe can never match the literal \"abc\", which is not"
                + " upper-case — upper / lower are plain functions (SVY OQ6): write the literal as"
                + " \"ABC\", or fold both sides (upper(X) in upper($list)) (upper(AETERM) =="
                + " \"abc\")"), messages("upper(AETERM) == \"abc\""));
        assertEquals(List.of("the lower(…) probe can never match the literal \"ABC\", which is not"
                + " lower-case — upper / lower are plain functions (SVY OQ6): write the literal as"
                + " \"abc\", or fold both sides (upper(X) in upper($list)) (lower(AETERM) =="
                + " \"ABC\")"), messages("lower(AETERM) == \"ABC\""));
    }


    /**
     * A column-shaped accessor name offers the {@code variable_name} operand only where the
     * accessor reads a variable; a dataset accessor's name is a string literal only.
     */
    @Test
    void aColumnShapedAccessorNameOffersTheCursorOnlyForAVariableAccessor()
    {
        assertEquals(
                List.of("var_label name must be a string literal or the variable_name operand"
                        + " — a variable name is a string: write var_label(\"AESEV\", \"DATA\")"),
                messages("var_label(AESEV, \"DATA\") == \"L\""));
        assertEquals(
                List.of("ds_label name must be a string literal — a variable name is a string:"
                        + " write ds_label(\"AE\", \"DATA\")"),
                messages("ds_label(AE, \"DATA\") == \"L\""));
    }


    /** A temporal predicate's operand refusal names the conversion of the predicate's own base. */
    @Test
    void aTemporalPredicateNamesTheConversionOfItsOwnBase()
    {
        assertEquals(List.of(
                "Check (ERROR): date_contains takes date operands, not number — convert with"
                        + " date(...) (date_contains(1, AESTDTC))",
                "Check (ERROR): argument 'outer' of 'date_contains' takes date, not number"
                        + " (date_contains(1, AESTDTC))"),
                messages("date_contains(1, AESTDTC)"));
        assertEquals(List.of(
                "Check (ERROR): time_contains takes time operands, not number — convert with"
                        + " time(...) (time_contains(1, AESTTM))",
                "Check (ERROR): argument 'outer' of 'time_contains' takes time, not number"
                        + " (time_contains(1, AESTTM))"),
                messages("time_contains(1, AESTTM)"));
    }


    /** A literal that is no column at a column-list slot carries no splice remark. */
    @Test
    void aLiteralAtAColumnListSlotCarriesNoSpliceRemark()
    {
        // the element's number is matched as either spelling: today it renders as 1.0, which is
        // cj2-main-bugs.md C38 (lit.value() bypasses canonicalNumberText) - not pinned; the
        // whole rest of the message, and the absence of any splice remark, stays exact
        List<String> messages = messages("is_inconsistent_across_dataset(AETERM, keys=[1])");
        assertEquals(1, messages.size(), messages.toString());
        assertTrue(java.util.regex.Pattern
                .compile(java.util.regex.Pattern.quote(
                        "Check (ERROR): argument 'keys' of 'is_inconsistent_across_dataset' takes"
                                + " list<column-reference>, not number at element 1 (")
                        + "1(\\.0)?"
                        + java.util.regex.Pattern
                                .quote(") (is_inconsistent_across_dataset(AETERM, keys=[1]))"))
                .matcher(messages.get(0)).matches(), messages.get(0));
    }


    /**
     * The qualifier-case lint spells the corrected reference: the entry's name, then the column.
     */
    @Test
    void theQualifierCaseLintSpellsTheCorrectedReference()
    {
        assertEquals(
                List.of("ae.AETERM spells the qualifier ae where the Match_Datasets entry is"
                        + " named AE — a dataset name is matched ignoring case (MET #6), upper case"
                        + " expected: write AE.AETERM"),
                messages(joining("AE"), "ae.AETERM == \"x\""));
    }


    /** An arity refusal is the binder's own message, not the exception's {@code toString()}. */
    @Test
    void anArityFindingIsTheBindersMessage()
    {
        assertEquals(List.of("'upper' accepts at most 1 argument(s) (parameters: x), got 2"
                + " positional argument(s)"), messages("upper(AETERM, AESEV) == \"x\""));
    }

    // ------------------------------------------------------------------
    // runAndApply's log lines
    // ------------------------------------------------------------------


    /** A rule whose Match_Datasets cannot be read: the checker fails inside its walk. */
    private static Rule failingRule()
    {
        Rule rule = new Rule()
        {

            @Override
            public List<MatchDataset> getMatchDatasets()
            {
                throw new IllegalStateException("boom");
            }
        };
        RuleCore core = new RuleCore();
        core.setId(ID);
        rule.setCore(core);
        rule.setId(ID);
        return rule;
    }


    private static List<LogRecord> applied(Rule rule, String expression)
    {
        try (LoggerCapture log = LoggerCapture.attach(StageAChecker.class.getName()))
        {
            StageAChecker.runAndApply(rule, levels(expression), null);
            return log.records();
        }
    }


    /** A checker failure is never silent: one WARNING naming the rule and the failure. */
    @Test
    void aCheckerFailureIsLoggedAsAWarningNamingTheRuleAndTheFailure()
    {
        // the failure is never armed, so the DEBUG observations line names it as well
        List<LogRecord> records = applied(failingRule(), "AETERM == \"x\"").stream()
                .filter(r -> r.getLevel() == Level.WARNING).toList();
        assertEquals(1, records.size(), records::toString);
        LogRecord warning = records.getFirst();
        assertEquals(Level.WARNING, warning.getLevel());
        assertArrayEquals(new Object[]
        {
                ID,
                "stage-A checker failed on rule " + ID + ": java.lang.IllegalStateException: boom"
        }, warning.getParameters());
    }


    /** An ordinary armed finding is the rule's load error and logs nothing. */
    @Test
    void anArmedFindingIsALoadErrorAndLogsNothing()
    {
        Rule rule = rule();
        assertEquals(List.of(), applied(rule, "upper(AETERM, AESEV) == \"x\""));
        assertEquals("stage A: ARITY: 'upper' accepts at most 1 argument(s) (parameters: x), got 2"
                + " positional argument(s)", rule.getLoadError());
    }


    /** An observe-only finding is logged at DEBUG with the rule and the findings; none, nothing. */
    @Test
    void anObserveOnlyFindingIsLoggedAtDebug()
    {
        Rule rule = joining("AE");
        List<LogRecord> records = applied(rule, "ae.AETERM == \"x\"");
        assertNull(rule.getLoadError(), rule.getLoadError());
        assertEquals(1, records.size(), records::toString);
        LogRecord debug = records.getFirst();
        assertEquals(Level.FINE, debug.getLevel(), "System.Logger DEBUG is JUL FINE");
        assertEquals(ID, debug.getParameters()[0]);
        List<?> observed = (List<?>) debug.getParameters()[1];
        assertEquals(1, observed.size(), observed::toString);
        assertEquals(StageAErrorKind.QUALIFIER_CASE, ((StageAFinding) observed.getFirst()).kind());
        assertEquals(List.of(), applied(joining("AE"), "AE.AETERM == \"x\""));
    }

    // ------------------------------------------------------------------
    // The static walks' fallbacks
    // ------------------------------------------------------------------


    /** A rule whose bindings cannot be read: every walk entry fails at its first step. */
    private static Rule unreadableBindings()
    {
        Rule rule = new Rule()
        {

            @Override
            public List<CompiledBinding> bindingOrder()
            {
                throw new IllegalStateException("no bindings");
            }
        };
        rule.setId(ID);
        return rule;
    }


    /** A failed binding-type walk is an empty map and a WARNING naming the rule and the failure. */
    @Test
    void aFailedBindingTypeWalkIsAnEmptyMapAndAWarning()
    {
        Map<String, ExprType> types;
        List<LogRecord> records;
        try (LoggerCapture log = LoggerCapture.attach(StageAChecker.class.getName()))
        {
            types = StageAChecker.bindingTypes(unreadableBindings());
            records = log.records();
        }
        assertEquals(Map.of(), types);
        assertEquals(1, records.size(), records::toString);
        assertEquals(Level.WARNING, records.getFirst().getLevel());
        assertArrayEquals(new Object[]
        {
                ID, "java.lang.IllegalStateException: no bindings"
        }, records.getFirst().getParameters());
    }


    /** A failed level derivation is no typed root and a TRACE line naming the rule and failure. */
    @Test
    void aFailedLevelDerivationIsNoRootAndATraceLine()
    {
        TypedExpr typed;
        List<LogRecord> records;
        try (LoggerCapture log = LoggerCapture.attach(StageAChecker.class.getName()))
        {
            typed = StageAChecker.deriveTyped(unreadableBindings(),
                    CheckExpressionParser.parse("AETERM == \"x\""), ColumnLevelResolver.STAGE_A);
            records = log.records();
        }
        assertNull(typed);
        assertEquals(1, records.size(), records::toString);
        assertEquals(Level.FINER, records.getFirst().getLevel(),
                "System.Logger TRACE is JUL FINER");
        assertArrayEquals(new Object[]
        {
                ID, "java.lang.IllegalStateException: no bindings"
        }, records.getFirst().getParameters());
    }


    /**
     * A failing column-level resolver falls back to the record level and leaves a TRACE line per
     * reference naming the column and the failure.
     */
    @Test
    void aFailingColumnLevelResolverFallsBackToRecordAndTraces()
    {
        TypedExpr typed;
        List<LogRecord> records;
        try (LoggerCapture log = LoggerCapture.attach(StageAChecker.class.getName()))
        {
            typed = StageAChecker.deriveTyped(rule(),
                    CheckExpressionParser.parse("AETERM == \"x\""), ref ->
                    {
                        throw new IllegalStateException("resolver down");
                    });
            records = log.records();
        }
        assertNotNull(typed);
        assertEquals(net.cumba.corej.core.expr.typed.Level.RECORD, typed.level());
        assertEquals(1, records.size(), records::toString);
        assertEquals(Level.FINER, records.getFirst().getLevel());
        assertArrayEquals(new Object[]
        {
                "AETERM", "java.lang.IllegalStateException: resolver down"
        }, records.getFirst().getParameters());
    }
}
