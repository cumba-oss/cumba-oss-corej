package net.cumba.corej.core.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import net.cumba.corej.core.KeyedJoinFixtures;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.AbsentDatasetSkip;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.metadata.MetadataKeys;
import net.cumba.corej.core.metadata.MetadataLibraryProvider;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.run.DatasetExecutionSummary;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.metadata.IMetadataLibrary;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.testkit.TestMetadataFixtures;
import net.cumba.datatable.values.DataValueType;
import org.junit.jupiter.api.Test;

/**
 * {@code ds_class("DATA")} answers the class the dataset's {@code Scope.Classes} was matched
 * against — EG-CG-W5S-1 (rule round W5-SEND): {@code ExprCompiler.readDataLevel} read
 * {@code EvaluationContext.className}, which no context builder ever set, so the read was missing
 * on every dataset while the rule guide promised the class.
 *
 * <p>
 * Every assertion runs {@link LibraryValidator}, the production entry point that resolves the class
 * once per dataset ({@code ScopeClassLadder.classOf}) for the scope match: the study class (tier 1,
 * {@code VS} declared {@code Findings}, {@code DM} declared {@code Special-Purpose}), the curated
 * map ({@code AE}, not in the library), the column sniffer (custom {@code XX} with {@code XXTERM}),
 * and a dataset no tier places ({@code ZZ}). The answer is upper-cased
 * ({@code SdtmObservationClasses.normalise}). Each probe rule fires on every row when its
 * expectation holds, so a silent rule can never pass for a matching one.
 * </p>
 */
class DsClassDataLevelTest
{

    /** Fires on every row of a dataset whose DATA-level class is {@code FINDINGS}. */
    private static final String FINDINGS = "TEST-DSCLASS-FINDINGS";

    /** Fires on every row of a dataset whose DATA-level class is {@code EVENTS}. */
    private static final String EVENTS = "TEST-DSCLASS-EVENTS";

    /** Fires on every row of a dataset whose DATA-level class is {@code SPECIAL PURPOSE}. */
    private static final String SPECIAL = "TEST-DSCLASS-SPECIAL";

    /** Fires on every row of a dataset whose DATA-level class is missing. */
    private static final String MISSING = "TEST-DSCLASS-MISSING";

    /**
     * Fires on every row where a {@code filter=} over the evaluated dataset itself (no
     * {@code domain=}: {@code GroupedAggregate.targetContext}) reads {@code FINDINGS}.
     */
    private static final String FILTER = "TEST-DSCLASS-FILTER";

    /** Rows per dataset: every firing probe reports exactly this many findings. */
    private static final int ROWS = 2;

    private static MetadataProvider provider()
    {
        IMetadataLibrary lib = TestMetadataFixtures.lib("study")
                .meta(MetadataKeys.STANDARD_NAME, "sdtmig")
                .meta(MetadataKeys.STANDARD_VERSION, "3-4")
                .table(TestMetadataFixtures.table("VS").label("Vital Signs").className("Findings")
                        .column(TestMetadataFixtures.column("STUDYID", 0, DataValueType.STRING)
                                .label("Study Identifier").build())
                        .build())
                .table(TestMetadataFixtures.table("DM").label("Demographics")
                        .className("Special-Purpose")
                        .column(TestMetadataFixtures.column("STUDYID", 0, DataValueType.STRING)
                                .label("Study Identifier").build())
                        .build())
                .build();
        return new MetadataLibraryProvider(lib);
    }


    private static IDataTable table(String aName, String aTopic)
    {
        MockTable b = MockTable.of().name(aName).col("STUDYID", "S1", "S1").col("USUBJID", "S1-001",
                "S1-002");
        if (!"ZZ".equals(aName))
        {
            // ZZ carries no DOMAIN column, so the sniffer cannot place it either
            b = b.col("DOMAIN", aName, aName);
        }
        return b.col(aTopic, "A", "B").build();
    }


    private static List<Rule> rules() throws Exception
    {
        StringBuilder json = new StringBuilder("{\"rules\":{");
        json.append(rule(FINDINGS, "ds_class() == \\\"FINDINGS\\\"")).append(',');
        json.append(rule(EVENTS, "ds_class(\\\"DATA\\\") == \\\"EVENTS\\\"")).append(',');
        json.append(rule(SPECIAL, "ds_class() == \\\"SPECIAL PURPOSE\\\"")).append(',');
        json.append(rule(MISSING, "empty(ds_class())")).append(',');
        json.append(
                rule(FILTER, "record_count(filter=(ds_class() == \\\"FINDINGS\\\")) == " + ROWS));
        json.append("}}");
        Map<String, Rule> loaded = RulePackageLoader.loadFromString(json.toString()).getRules();
        for (Rule r : loaded.values())
        {
            assertNull(r.getLoadError(), r.effectiveId() + ": " + r.getLoadError());
        }
        return List.copyOf(loaded.values());
    }


    private static String rule(String aId, String aClassTest)
    {
        return "\"" + aId + "\":{\"Core\":{\"Id\":\"" + aId + "\",\"Status\":\"Published\","
                + "\"Version\":\"1\"},\"Executability\":\"Fully Executable\","
                + "\"Sensitivity\":\"Record\",\"Scope\":{\"Domains\":{\"Include\":[\"ALL\"]}},"
                + "\"Check\":{\"expression\":\"not empty(STUDYID) and " + aClassTest + "\"},"
                + "\"Outcome\":{\"Message\":\"" + aId + "\"}}";
    }


    /** dataset → (probe rule → findings), through one validation run. */
    private static Map<String, Map<String, Integer>> validate(int aRuleThreads) throws Exception
    {
        return validate(aRuleThreads, ConcurrentHashMap.newKeySet());
    }


    /**
     * As {@link #validate(int)}, recording the name of every thread a probe rule ran on, so the
     * parallel test can prove the fan-out was taken (review LOW-3: the builder clamps the rule
     * thread count to the host's processors, and a one-way fan-out runs the sequential loop).
     */
    private static Map<String, Map<String, Integer>> validate(int aRuleThreads,
            Set<String> aThreads)
        throws Exception
    {
        LibraryValidator.Builder b = LibraryValidator.builder().provider(provider()).rules(rules())
                .ruleThreads(aRuleThreads)
                .runtimeListener(e -> aThreads.add(Thread.currentThread().getName()));
        for (String[] ds : new String[][]
        {
                {
                        "VS", "VSTESTCD"
                },
                {
                        "AE", "AETERM"
                },
                {
                        "DM", "AGE"
                },
                {
                        "XX", "XXTERM"
                },
                {
                        "ZZ", "ZZVAL"
                }
        })
        {
            b.targetDataset(ds[0], ds[0].toLowerCase(Locale.ROOT) + ".xpt", table(ds[0], ds[1]));
        }
        LibraryValidator validator = b.build();
        validator.validate();
        Map<String, Map<String, Integer>> out = new TreeMap<>();
        for (DatasetExecutionSummary summary : validator.getExecutionSummaries())
        {
            Map<String, Integer> byRule = new LinkedHashMap<>();
            for (DatasetExecutionSummary.RuleExecution rx : summary.ruleExecutions())
            {
                assertEquals("EXECUTED", rx.status(),
                        rx.coreId() + " on " + summary.domain() + ": " + rx.notExecutedReason());
                byRule.put(rx.coreId(), rx.violations());
            }
            out.put(summary.domain(), byRule);
        }
        return out;
    }


    private static Map<String, Integer> firing(String... aFiring)
    {
        Map<String, Integer> m = new LinkedHashMap<>();
        for (String id : List.of(FINDINGS, EVENTS, SPECIAL, MISSING, FILTER))
        {
            m.put(id, List.of(aFiring).contains(id) ? ROWS : 0);
        }
        return m;
    }


    private static void assertClasses(Map<String, Map<String, Integer>> aActual)
    {
        Map<String, Map<String, Integer>> expected = new TreeMap<>();
        expected.put("VS", firing(FINDINGS, FILTER));
        expected.put("AE", firing(EVENTS));
        expected.put("DM", firing(SPECIAL));
        expected.put("XX", firing(EVENTS));
        expected.put("ZZ", firing(MISSING));
        assertEquals(expected, aActual,
                "ds_class(\"DATA\") must answer the class the scope matcher resolved, upper-cased:"
                        + " VS FINDINGS (study class), AE EVENTS (curated map), DM SPECIAL PURPOSE"
                        + " (study class Special-Purpose), XX EVENTS (sniffer), ZZ missing");
    }


    /** The sequential path: one rule after another on each dataset. */
    @Test
    void theDataLevelClassIsTheScopeMatchersClass() throws Exception
    {
        assertClasses(validate(1));
    }


    /**
     * The parallel path: the rules of one dataset fan out over worker threads — proved taken, not
     * assumed: every probe ran on a {@code cdisc-rule-<dataset>} worker. A one-processor host
     * clamps the rule thread count to 1 (the sequential loop), where this test cannot say anything
     * and is skipped, visibly.
     */
    @Test
    void theParallelPathSeesTheSameClass() throws Exception
    {
        assumeTrue(Runtime.getRuntime().availableProcessors() > 1,
                "one processor: ruleThreads clamps to 1 and the fan-out is never taken");
        Set<String> threads = ConcurrentHashMap.newKeySet();
        Map<String, Map<String, Integer>> actual = validate(4, threads);
        assertTrue(
                !threads.isEmpty() && threads.stream().allMatch(t -> t.startsWith("cdisc-rule-")),
                "every probe must run on a rule worker thread, or this test measures the sequential"
                        + " loop: " + threads);
        assertClasses(actual);
    }


    /**
     * The conditional-presence coverage run ({@code LibraryValidator.reporterRun}, EL7-ADS) is
     * handed the class with everything else, but no authored reporter can observe it — pinned here,
     * so a change that lets one (and then needs a coverage test reading the class) reds this first.
     * A reporter's Check is a conjunction that may not read the evaluated dataset
     * ({@code AbsentDatasetSkip.conditionalPresenceDataset}), and {@code ds_class()} reads it, so a
     * Check naming the class is no reporter; a {@code Precondition} is not an authorable field; and
     * the coverage decision reads only whether the reporter fired, never a finding's values. The
     * control without the class is a reporter, so the first assertion is not vacuous.
     */
    @Test
    void aPresenceReporterCannotReadTheClass() throws Exception
    {
        String reporter = """
                {"rules": {"REP-DSCLASS": {
                  "Core": { "Id": "REP-DSCLASS", "Status": "Published" },
                  "Sensitivity": "Dataset",
                  "Scope": { "Domains": { "Include": ["TS"] } },
                  "Description": "DM must be present",
                  %s
                  "Check": { "expression": "not ds_exists(\\"DM\\") and %s" },
                  "Outcome": { "Message": "DM is not present." }
                }}}
                """;
        assertEquals("DM",
                AbsentDatasetSkip.conditionalPresenceDataset(
                        one(reporter.formatted("", "not define_available()"), "REP-DSCLASS")),
                "control: a condition that reads no dataset makes a conditional reporter");
        assertNull(AbsentDatasetSkip.conditionalPresenceDataset(
                one(reporter.formatted("", "ds_class() == \\\"TRIAL DESIGN\\\""), "REP-DSCLASS")),
                "a Check reading ds_class() reads the evaluated dataset: no reporter");
        Rule viaPrecondition = RulePackageLoader
                .loadFromString(
                        KeyedJoinFixtures
                                .declared(reporter.formatted(
                                        "\"Precondition\": { \"expression\": \"ds_class() =="
                                                + " \\\"TRIAL DESIGN\\\"\" },",
                                        "not define_available()")))
                .getRules().get("REP-DSCLASS");
        assertTrue(
                viaPrecondition.getLoadError() != null
                        && viaPrecondition.getLoadError().contains("Precondition"),
                "a Precondition is not authorable: " + viaPrecondition.getLoadError());
    }


    private static Rule one(String aJson, String aId) throws Exception
    {
        Rule rule = RulePackageLoader.loadFromString(KeyedJoinFixtures.declared(aJson)).getRules()
                .get(aId);
        assertNull(rule.getLoadError(), rule.getLoadError());
        return rule;
    }

}
