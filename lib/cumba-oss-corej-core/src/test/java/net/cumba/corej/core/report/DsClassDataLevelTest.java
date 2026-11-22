package net.cumba.corej.core.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import net.cumba.corej.core.RulePackageLoader;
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
        LibraryValidator.Builder b = LibraryValidator.builder().provider(provider()).rules(rules())
                .ruleThreads(aRuleThreads);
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


    /** The parallel path: the rules of one dataset fan out over worker threads. */
    @Test
    void theParallelPathSeesTheSameClass() throws Exception
    {
        Map<String, Map<String, Integer>> actual = validate(4);
        assertNotNull(actual.get("VS"));
        assertClasses(actual);
    }

}
