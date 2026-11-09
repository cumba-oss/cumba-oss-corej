package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import net.cumba.corej.core.KeyedJoinFixtures;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.eval.CollectedDateTokens;
import net.cumba.corej.core.expr.eval.ConstVector;
import net.cumba.corej.core.expr.eval.EvalRun;
import net.cumba.corej.core.expr.eval.UndeclaredRunOptionException;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.report.Severity;
import org.junit.jupiter.api.Test;

/**
 * ⭐ G-511's rule-language read ({@code PLAN-corej-engine-pack-l-gaps} P10b, EP-Q1 (a), owner
 * 2026-11-07): {@code collected_date_convention(part)} answers the study's collected-date
 * convention as the run declares it — the month names or the layouts — and an undeclared part SKIPs
 * the rule, naming what the run did not declare, so a rule whose judgement needs the declaration
 * ({@code COREJ-CDASH-0228}, {@code COREJ-CDASH-6175}) is never judged on an undeclared run (the
 * data browser, a remote run) and never passes on an empty answer.
 */
class CollectedDateConventionTest
{

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final List<String> GERMAN = List.of("JAN", "FEB", "MÄR", "APR", "MAI", "JUN",
            "JUL", "AUG", "SEP", "OKT", "NOV", "DEZ");

    private static final List<String> SPANISH = List.of("ene", "feb", "mar", "abr", "may", "jun",
            "jul", "ago", "sep", "oct", "nov", "dic");

    private static final CollectedDateTokens DE = CollectedDateTokens.DEFAULT
            .withMonthNames(GERMAN);

    /** {@code COREJ-CDASH-0228}'s shape: a month of birth no declared or English name reads. */
    private static final String MONTH_CHECK = "not empty($month_names) and not empty(BRTHMO) and"
            + " not is_valid_date(date_from_parts(\"\", BRTHMO, \"\"))";

    // -----------------------------------------------------------------------
    // the read
    // -----------------------------------------------------------------------

    @Test
    void theDeclaredMonthNamesAreListedTableByTableJanuaryFirst()
    {
        CollectedDateTokens two = DE.withMonthNames(SPANISH);
        List<String> names = CollectedDateConvention.declared(two,
                CollectedDateConvention.MONTH_NAMES);
        assertEquals(24, names.size(), names.toString());
        assertEquals(GERMAN, names.subList(0, 12), "the first table, January first");
        assertEquals("ENE", names.get(12), "the second table, upper case");
        assertEquals("DIC", names.get(23));
        assertEquals(List.of(),
                CollectedDateConvention.declared(two, CollectedDateConvention.LAYOUTS),
                "month names declare no layout");
    }


    @Test
    void theDeclaredLayoutsAreListedByTheirSpellingTheHouseLayoutNever()
    {
        CollectedDateTokens layouts = CollectedDateTokens.DEFAULT.withLayout("dd.mm.yyyy")
                .withLayout("YYYY/MM/DD").withLayout("DD-MON-YYYY");
        assertEquals(List.of("DD.MM.YYYY", "YYYY/MM/DD"),
                CollectedDateConvention.declared(layouts, CollectedDateConvention.LAYOUTS));
        assertEquals(List.of(),
                CollectedDateConvention.declared(layouts, CollectedDateConvention.MONTH_NAMES));
    }


    @Test
    void anUndeclaredPartIsRefusedNamingWhatTheRunDidNotDeclare()
    {
        EvalRun undeclared = run(dm(), CollectedDateTokens.DEFAULT);
        UndeclaredRunOptionException months = assertThrows(UndeclaredRunOptionException.class,
                () -> CollectedDateConvention.evaluate(undeclared,
                        List.of(ConstVector.of("month_names"))));
        assertTrue(months.getMessage().startsWith("collected_date_convention: "),
                months.getMessage());
        assertTrue(months.getMessage().contains("--date-month-names"), months.getMessage());
        assertTrue(months.getMessage().contains("collectedDates"), months.getMessage());
        UndeclaredRunOptionException layouts = assertThrows(UndeclaredRunOptionException.class,
                () -> CollectedDateConvention.evaluate(run(dm(), DE),
                        List.of(ConstVector.of("layouts"))));
        assertTrue(layouts.getMessage().contains("--date-layout"),
                "a run that declares month names only declares no layout: " + layouts.getMessage());
        assertEquals("collected_date_convention: the run declares no collected-date layouts (CLI"
                + " --date-layout, REST collectedDates, data browser \"Collected Date Layouts\") —"
                + " a rule that needs the study's declared convention is not judged on a run that"
                + " declares none", layouts.getMessage());
        CollectedDateTokens tokensOnly = CollectedDateTokens.DEFAULT.with("day", Set.of("NK"));
        assertThrows(UndeclaredRunOptionException.class,
                () -> CollectedDateConvention.evaluate(run(dm(), tokensOnly),
                        List.of(ConstVector.of("month_names"))),
                "unknown-part tokens alone declare no month names");
    }


    @Test
    void aDeclaredPartIsOneListBroadcastToEveryRow()
    {
        IDataTable dm = dm();
        Vector v = CollectedDateConvention.evaluate(run(dm, DE),
                List.of(ConstVector.of("month_names")));
        for (int r = 0; r < dm.getRowCount(); r++)
        {
            assertEquals(GERMAN, v.value(r).cell().getValue(), "row " + r);
        }
    }

    // -----------------------------------------------------------------------
    // the rule: SKIPPED on an undeclared run, judged on a declared one
    // -----------------------------------------------------------------------


    @Test
    void anUndeclaredRunSkipsTheRuleWithTheReadsReason() throws Exception
    {
        Rule rule = load(Map.of("$month_names", "collected_date_convention(\"month_names\")"),
                MONTH_CHECK);
        assertNull(rule.getLoadError(), rule.getLoadError());
        RuleExecutionResult r = execute(rule, dm(), CollectedDateTokens.DEFAULT);
        assertTrue(r.isSkipped(), r.getStatus() + " " + r.getStatusMessage());
        // CDC-D6: the reason names every surface that declares it, the data browser's field too
        assertEquals("Rule skipped — collected_date_convention: the run declares no local-language"
                + " month names for its collected dates (CLI --date-month-names, REST"
                + " collectedDates, data browser \"Collected Date Month Names\") — a rule that"
                + " needs the study's declared convention is not judged on a run that declares"
                + " none", r.getStatusMessage());
        assertNull(r.getProviderSkipCause(), "no provider was consulted");
        assertEquals(0, r.getViolationCount());
    }


    @Test
    void aDeclaredRunJudgesTheRule() throws Exception
    {
        Rule rule = load(Map.of("$month_names", "collected_date_convention(\"month_names\")"),
                MONTH_CHECK);
        RuleExecutionResult r = execute(rule, dm(), DE);
        assertFalse(r.isSkipped(), r.getStatusMessage());
        assertFalse(r.isError(), r.getStatusMessage());
        // rows: MÄR (declared), Dez (declared, any case), XYZ (no month), MAR (English), 03
        // (a number), UNK (the unknown-month token), "" (blank) — only XYZ is no month
        assertEquals(1, r.getViolationCount(), String.valueOf(r.getViolations()));
        assertEquals("XYZ", r.getViolations().get(0).getValues().get("BRTHMO"),
                String.valueOf(r.getViolations()));
    }


    @Test
    void anInlineReadSkipsAsTheBindingDoes() throws Exception
    {
        Rule rule = load(Map.of(), "not empty(collected_date_convention(part=\"layouts\")) and"
                + " not empty(BRTHMO)");
        assertNull(rule.getLoadError(), rule.getLoadError());
        RuleExecutionResult undeclared = execute(rule, dm(), DE);
        assertTrue(undeclared.isSkipped(), undeclared.getStatusMessage());
        assertTrue(undeclared.getStatusMessage().contains("--date-layout"),
                undeclared.getStatusMessage());
        RuleExecutionResult declared = execute(rule, dm(),
                CollectedDateTokens.DEFAULT.withLayout("DD.MM.YYYY"));
        assertFalse(declared.isSkipped(), declared.getStatusMessage());
        assertEquals(6, declared.getViolationCount(), "every populated BRTHMO");
    }


    @Test
    void anEmptyDatasetSkipsAsLoudlyAsAPopulatedOne() throws Exception
    {
        Rule rule = load(Map.of("$month_names", "collected_date_convention(\"month_names\")"),
                MONTH_CHECK);
        IDataTable empty = RealTables.of("DM").str("BRTHMO").build();
        assertEquals(0, empty.getRowCount());
        RuleExecutionResult r = execute(rule, empty, CollectedDateTokens.DEFAULT);
        assertTrue(r.isSkipped(), r.getStatus() + " " + r.getStatusMessage());
    }


    /**
     * T2 E-L1 ({@code PLAN-corej-engine-pack-l-gaps}): the SKIP is decided before any row, so it
     * does not depend on the data — a rule whose earlier {@code and} part leaves no row (here every
     * BRTHMO is blank) SKIPs on an undeclared run exactly as a populated one does. Before the fix
     * the lazy binding was never forced and the rule read "EXECUTED, 0 findings".
     */
    @Test
    void theSkipDoesNotDependOnTheDataWhateverTheConjunctOrder() throws Exception
    {
        IDataTable blanks = RealTables.of("DM").str("BRTHMO", "", "").build();
        // the read in a ROW-level part behind a part that leaves no row (here: every BRTHMO blank)
        Rule reordered = load(Map.of("$month_names", "collected_date_convention(\"month_names\")"),
                "not empty(BRTHMO) and upper(BRTHMO) not in upper($month_names)");
        assertNull(reordered.getLoadError(), reordered.getLoadError());
        RuleExecutionResult bound = execute(reordered, blanks, CollectedDateTokens.DEFAULT);
        assertTrue(bound.isSkipped(), "a lazy binding behind a part that leaves no row: "
                + bound.getStatus() + " " + bound.getStatusMessage());
        assertTrue(bound.getStatusMessage().contains("--date-month-names"),
                bound.getStatusMessage());
        assertTrue(execute(reordered, dm(), CollectedDateTokens.DEFAULT).isSkipped(),
                "and with data");
        Rule inline = load(Map.of(),
                "not empty(BRTHMO) and BRTHMO in collected_date_convention(part=\"layouts\")");
        RuleExecutionResult behind = execute(inline, blanks, DE);
        assertTrue(behind.isSkipped(), "an inline read behind a part that leaves no row: "
                + behind.getStatus() + " " + behind.getStatusMessage());
        assertTrue(behind.getStatusMessage().contains("--date-layout"), behind.getStatusMessage());
        // the dataset-level spelling (COREJ-CDASH-0228's not empty($month_names)) was decided
        // before any row already; it stays so
        Rule datasetLevel = load(
                Map.of("$month_names", "collected_date_convention(\"month_names\")"),
                "not empty(BRTHMO) and not empty($month_names)");
        assertTrue(execute(datasetLevel, blanks, CollectedDateTokens.DEFAULT).isSkipped());
        RuleExecutionResult declared = execute(reordered, blanks, DE);
        assertFalse(declared.isSkipped(), "a declared run judges: " + declared.getStatusMessage());
        assertEquals(0, declared.getViolationCount());
        assertEquals(4, execute(reordered, dm(), DE).getViolationCount(),
                "XYZ, MAR, 03 and UNK are no declared German name: the rule is judged");
    }


    /**
     * T2fix2 ({@code PLAN-corej-engine-pack-l-gaps}, confirmation look L2): a
     * {@code Match_Datasets} Filter is evaluated while the merged view is built, before the Check,
     * and its {@code and} short-circuits like the Check's — so a read behind a part that leaves no
     * partner row was never reached and the rule read "EXECUTED" on such data. The run-level arm
     * walks every Filter too.
     */
    @Test
    void theSkipReachesAMatchDatasetsFilterBehindAPartThatLeavesNoRow() throws Exception
    {
        Rule rule = loadMatched("AECAT == \"X\" and upper(AETERM) in"
                + " upper(collected_date_convention(\"month_names\"))");
        assertNull(rule.getLoadError(), rule.getLoadError());
        IDataTable dm = RealTables.of("DM").str("USUBJID", "P1", "P2").build();
        IDataTable ae = RealTables.of("AE").str("USUBJID", "P1", "P2").str("AECAT", "Y", "Y")
                .str("AETERM", "MÄR", "HEADACHE").build();
        RuleExecutionResult undeclared = executeMatched(rule, dm, ae, CollectedDateTokens.DEFAULT,
                Severity.WARNING);
        assertTrue(undeclared.isSkipped(), "a Filter read behind a part that leaves no row: "
                + undeclared.getStatus() + " " + undeclared.getStatusMessage());
        assertTrue(undeclared.getStatusMessage().contains("--date-month-names"),
                undeclared.getStatusMessage());
        RuleExecutionResult declared = executeMatched(rule, dm, ae, DE, Severity.WARNING);
        assertFalse(declared.isSkipped(), "a declared run judges: " + declared.getStatusMessage());
    }


    /**
     * T2fix2 ({@code PLAN-corej-engine-pack-l-gaps}, confirmation look L3): the run-level arm walks
     * every check level the run asks, not only the strictest ({@code getCheck()}) — a weaker level
     * reading the convention behind a part that leaves no row SKIPs the rule as the read itself
     * does when a row reaches it (it propagates past {@code executeLevels}). A level below the
     * run's severity threshold is never evaluated, so its read decides nothing (PACK I E4's
     * precedent in {@code dictionaryCapabilitySkip}): the rule is judged on the levels the run
     * asks.
     */
    @Test
    void theSkipReachesAWeakerCheckLevelTheRunAsks() throws Exception
    {
        Map<String, Object> levels = new LinkedHashMap<>();
        levels.put("ERROR", Map.of("expression", "BRTHMO == \"XYZ\""));
        levels.put("WARNING",
                Map.of("expression",
                        "not empty(BRTHMO) and upper(BRTHMO) not in"
                                + " upper(collected_date_convention(\"month_names\"))",
                        "Message", "weaker"));
        Rule rule = loadRule(Map.of(), levels);
        assertNull(rule.getLoadError(), rule.getLoadError());
        IDataTable blanks = RealTables.of("DM").str("BRTHMO", "", "").build();
        RuleExecutionResult asked = execute(rule, blanks, CollectedDateTokens.DEFAULT,
                Severity.WARNING);
        assertTrue(asked.isSkipped(), "the WARNING level's read behind a part that leaves no row: "
                + asked.getStatus() + " " + asked.getStatusMessage());
        assertTrue(asked.getStatusMessage().contains("--date-month-names"),
                asked.getStatusMessage());
        assertTrue(execute(rule, dm(), CollectedDateTokens.DEFAULT, Severity.WARNING).isSkipped(),
                "and with data that reaches the read");
        RuleExecutionResult notAsked = execute(rule, blanks, CollectedDateTokens.DEFAULT,
                Severity.ERROR);
        assertFalse(notAsked.isSkipped(), "a level below the threshold is not asked: "
                + notAsked.getStatus() + " " + notAsked.getStatusMessage());
        assertEquals(1, execute(rule, dm(), CollectedDateTokens.DEFAULT, Severity.ERROR)
                .getViolationCount(), "the ERROR level judges XYZ alone");
        assertFalse(execute(rule, blanks, DE, Severity.WARNING).isSkipped(),
                "a declared run judges every level");
    }


    @Test
    void aPartOutsideTheVocabularyIsTheRulesLoadError() throws Exception
    {
        for (String bad : List.of("collected_date_convention(\"tokens\")",
                "collected_date_convention(part=BRTHMO)"))
        {
            Rule rule = load(Map.of("$x", bad), "not empty($x)");
            assertNotNull(rule.getLoadError(), bad);
            assertTrue(rule.getLoadError().contains("part"), rule.getLoadError());
        }
    }

    // -----------------------------------------------------------------------
    // fixtures
    // -----------------------------------------------------------------------


    private static IDataTable dm()
    {
        return RealTables.of("DM").str("BRTHMO", "MÄR", "Dez", "XYZ", "MAR", "03", "UNK", "")
                .build();
    }


    private static EvalRun run(IDataTable aTable, CollectedDateTokens aTokens)
    {
        return EvalRun.fullRange(
                EvaluationContext.builder().table(aTable).collectedDateTokens(aTokens).build());
    }


    private static RuleExecutionResult execute(Rule aRule, IDataTable aTable,
            CollectedDateTokens aTokens)
    {
        return execute(aRule, aTable, aTokens, Severity.WARNING);
    }


    private static RuleExecutionResult execute(Rule aRule, IDataTable aTable,
            CollectedDateTokens aTokens, Severity aThreshold)
    {
        return RuleRunner.execute(aRule, aTable, _ -> null, "DM", null, null, null,
                Integer.MAX_VALUE, null, null, null, DefinePresence.ABSENT, Set.of(), Set.of(),
                aThreshold, null, aTokens);
    }


    /** {@code aDm} as the primary, {@code aAe} its keyed partner (USUBJID). */
    private static RuleExecutionResult executeMatched(Rule aRule, IDataTable aDm, IDataTable aAe,
            CollectedDateTokens aTokens, Severity aThreshold)
    {
        Map<String, IDataTable> byName = Map.of("DM", aDm, "AE", aAe);
        DatasetResolver.WithInventory resolver = new DatasetResolver.WithInventory()
        {

            @Override
            public IDataTable resolve(String aName)
            {
                return aName == null ? null : byName.get(aName);
            }


            @Override
            public Set<String> availableDatasets()
            {
                return byName.keySet();
            }
        };
        return RuleRunner.execute(aRule, aDm, resolver, "DM", null, null, null, Integer.MAX_VALUE,
                null, null, null, DefinePresence.ABSENT, Set.of(), Set.of(), aThreshold, null,
                aTokens);
    }


    /** A DM rule matching AE by USUBJID through {@code aFilter}, reporting a matched subject. */
    private static Rule loadMatched(String aFilter) throws Exception
    {
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("Core", Map.of("Id", "CONVENTION"));
        rule.put("Sensitivity", "Record");
        rule.put("Match_Datasets", List.of(Map.of("Name", "AE", "Keys", List.of("USUBJID"),
                "Join_Type", "left", "Filter", aFilter)));
        rule.put("Check", Map.of("expression", "AE._matched_"));
        rule.put("Outcome", Map.of("Message", "m", "Output_Variables", List.of("USUBJID")));
        String json = KeyedJoinFixtures
                .declared(MAPPER.writeValueAsString(Map.of("rules", Map.of("x", rule))));
        return Objects.requireNonNull(RulePackageLoader.loadFromString(json).getRules().get("x"));
    }


    private static Rule load(Map<String, String> aBindings, String aCheck) throws Exception
    {
        return loadRule(aBindings, Map.of("expression", aCheck));
    }


    private static Rule loadRule(Map<String, String> aBindings, Map<String, Object> aCheck)
        throws Exception
    {
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("Core", Map.of("Id", "CONVENTION"));
        if (!aBindings.isEmpty())
        {
            List<Map<String, String>> bindings = new ArrayList<>();
            aBindings.forEach((k, v) -> bindings.add(Map.of("name", k, "expression", v)));
            rule.put("Bindings", bindings);
        }
        rule.put("Check", aCheck);
        rule.put("Outcome", Map.of("Message", "m", "Output_Variables", List.of("BRTHMO")));
        String json = MAPPER.writeValueAsString(Map.of("rules", Map.of("x", rule)));
        return Objects.requireNonNull(RulePackageLoader.loadFromString(json).getRules().get("x"));
    }
}
