package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.report.LibraryValidator;
import net.cumba.corej.core.run.DatasetExecutionSummary;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-corej-engine-cdash-scenarios} pack review L4 — a {@code var_*("DEFINE")} read
 * evaluated in a <b>fresh</b> {@link EvaluationContext} (a {@code filter=} of an aggregate, a
 * grouped aggregate, an aggregate over another dataset, a {@code Match_Datasets} Filter) reads the
 * run's define exactly as the same read in the Check does. Before the fold those builders dropped
 * the define (as they dropped the CDISC Library before E9c plant B), so the read answered missing —
 * a silent no-fire — inside them while it answered at row level.
 *
 * <p>
 * Every rule asserts EXECUTED and its finding count; a dropped define keeps no row in the filter,
 * so each aggregate's count — and the finding count — moves to 0.
 * </p>
 */
class DefineInFreshContextsTest
{

    private static final String LABEL = "Reported Term";

    private static Rule rule(String aId, String aDomain, String aExtra, String aCheck)
        throws IOException
    {
        String json = """
                {"rules":{"%s":{"Core":{"Id":"%s"},"Sensitivity":"Record",
                  "Scope":{"Domains":{"Include":["%s"]}},%s
                  "Outcome":{"Message":"m"},
                  "Check":{"expression":"%s"}}}}""".formatted(aId, aId, aDomain, aExtra,
                aCheck.replace("\"", "\\\""));
        Rule r = RulePackageLoader.loadFromString(json).getRules().get(aId);
        assertNotNull(r);
        assertNull(r.getLoadError(), r.getLoadError());
        return r;
    }


    private static IDataTable ae()
    {
        return MockTable.of().name("AE").col("STUDYID", "S1", "S1", "S1")
                .col("USUBJID", "001", "001", "002").col("AETERM", "A", "B", "C").build();
    }


    private static Map<String, DatasetExecutionSummary.RuleExecution> run(List<Rule> aRules,
            String aDomain, IDataTable aTarget, Map<String, IDataTable> aReferences)
    {
        Labels define = new Labels(Map.of("AE.AETERM", LABEL, "DM.AGE", "Age"));
        LibraryValidator.Builder b = LibraryValidator.builder().provider(new Labels(Map.of()))
                .defineProvider(define).definePresence(DefinePresence.PARSED).rules(aRules)
                .targetDataset(aDomain, aDomain.toLowerCase(java.util.Locale.ROOT) + ".csv",
                        aTarget);
        aReferences.forEach(b::referenceDataset);
        LibraryValidator v = b.build();
        v.validate();
        Map<String, DatasetExecutionSummary.RuleExecution> out = new LinkedHashMap<>();
        for (DatasetExecutionSummary.RuleExecution rx : v.getExecutionSummaries().getFirst()
                .ruleExecutions())
        {
            out.put(rx.coreId(), rx);
        }
        return out;
    }


    private static void assertRan(Map<String, DatasetExecutionSummary.RuleExecution> aRun,
            String aId, int aViolations)
    {
        DatasetExecutionSummary.RuleExecution rx = aRun.get(aId);
        assertNotNull(rx, aId);
        assertEquals("EXECUTED", rx.status(), aId + ": " + rx.notExecutedReason());
        assertEquals(aViolations, rx.violations(), aId);
    }


    @Test
    void aDefineReadInsideFilterAndGroupedAggregatesReadsTheRunsDefine() throws IOException
    {
        String keep = "var_label(\"AETERM\", \"DEFINE\") == \"" + LABEL + "\"";
        List<Rule> rules = List.of(
                // the control: the same read in the Check answers (the row level never lost it)
                rule("D-ROW", "AE", "", keep),
                // targetContext: filter= over the evaluated dataset — all 3 rows kept
                rule("D-FILTER", "AE", "", "record_count(filter=(" + keep + ")) == 3"),
                // targetContext under group=: 2 kept rows for 001, 1 for 002 — fires on 001's rows
                rule("D-GROUPED", "AE", "",
                        "record_count(filter=(" + keep + "), group=[USUBJID]) == 2"),
                // tableContext: an aggregate over another dataset (DM) reads DM's define
                rule("D-FOREIGN", "AE", "",
                        "record_count(domain=\"DM\", filter=(var_label(\"AGE\", \"DEFINE\")"
                                + " == \"Age\")) == 2"));
        Map<String, DatasetExecutionSummary.RuleExecution> r = run(rules, "AE", ae(),
                Map.of("DM", MockTable.of().name("DM").col("STUDYID", "S1", "S1")
                        .col("USUBJID", "001", "002").col("AGE", "30", "40").build()));
        // a dataset-constant Check fires once; the grouped count fires on 001's two rows
        assertRan(r, "D-ROW", 1);
        assertRan(r, "D-FILTER", 1);
        assertRan(r, "D-GROUPED", 2);
        assertRan(r, "D-FOREIGN", 1);
    }


    @Test
    void aMatchDatasetsFilterReadsTheRunsDefine() throws IOException
    {
        // the Filter keeps DM's rows only when the define labels AGE "Age": with the define every
        // AE row finds its subject; a dropped define keeps no DM row and no row has a partner
        Rule match = rule("D-MATCH", "AE",
                "\"Match_Datasets\":[{\"Name\":\"DM\",\"Keys\":[\"USUBJID\"],"
                        + "\"Filter\":\"var_label(\\\"AGE\\\", \\\"DEFINE\\\") == \\\"Age\\\"\"}],"
                        + "\"Requirements\":{\"Variables\":{\"All\":[\"USUBJID\"],"
                        + "\"All_Or_None\":[[\"USUBJID\",\"DM.USUBJID\"]]}},",
                "not empty(DM.AGE)");
        Map<String, DatasetExecutionSummary.RuleExecution> r = run(List.of(match), "AE", ae(),
                Map.of("DM", MockTable.of().name("DM").col("STUDYID", "S1", "S1")
                        .col("USUBJID", "001", "002").col("AGE", "30", "40").build()));
        assertRan(r, "D-MATCH", 3);
    }

    /** A provider answering only variable labels, keyed {@code DOMAIN.VARIABLE}. */
    private static final class Labels implements MetadataProvider
    {

        private final Map<String, String> byVariable;

        Labels(Map<String, String> aLabels)
        {
            byVariable = aLabels;
        }


        @Override
        public Map<String, String> getVariableMetadata(String domain, String variable)
        {
            String label = byVariable.get(domain + "." + variable);
            return label == null ? Map.of() : Map.of("label", label);
        }


        @Override
        public List<String> getRequiredVariables(String domain)
        {
            return List.of();
        }


        @Override
        public List<String> getExpectedVariables(String domain)
        {
            return List.of();
        }


        @Override
        public List<String> getColumnOrder(String domain)
        {
            return List.of();
        }


        @Override
        public boolean isDomainCustom(String domain)
        {
            return false;
        }


        @Override
        public List<String> getCodelistTerms(String codelistCode)
        {
            return List.of();
        }


        @Override
        public List<Map<String, String>> getDomainVariables(String domain)
        {
            return List.of();
        }


        @Override
        public Map<String, String> getDatasetMetadata(String domain)
        {
            return Map.of();
        }


        @Override
        public Optional<Boolean> isCodelistExtensible(String codelistName)
        {
            return Optional.empty();
        }


        @Override
        public String getStandard()
        {
            return "sdtmig";
        }
    }
}
