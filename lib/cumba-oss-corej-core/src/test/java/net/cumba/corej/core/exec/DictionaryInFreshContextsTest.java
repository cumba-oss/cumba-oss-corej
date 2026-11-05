package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.IOException;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.report.LibraryValidator;
import net.cumba.corej.core.run.DatasetExecutionSummary;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.dictionary.house.RuntimeDictionaryProvider;
import net.cumba.datatable.dictionary.house.ValueMapDictionary;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;

/**
 * A dictionary function evaluated in a <b>fresh</b> {@link EvaluationContext} — a {@code filter=}
 * of an aggregate over the evaluated dataset, a grouped aggregate, an aggregate over another
 * dataset, a {@code Match_Datasets} Filter — reads the run's external-dictionary provider exactly
 * as the same call in the Check does. The same class as the CDISC Library (E9c plant B) and the
 * define ({@code PLAN-corej-engine-cdash-scenarios} pack review L4): the fresh builders dropped the
 * dictionary provider, so {@code dictionary_available(...)} answered {@code false} there — a silent
 * no-fire — and a {@code valid_external_dictionary_*} call reached its loud no-provider tripwire
 * (the rule reported ERROR) while the run held the dictionary.
 *
 * <p>
 * Every rule asserts EXECUTED and its finding count. The UNII fixture
 * ({@code dictionaries/unii.json}) holds the SRS terms {@code ASPIRIN} and {@code IBUPROFEN}.
 * </p>
 */
class DictionaryInFreshContextsTest
{

    private static final String VALID = "valid_external_dictionary_value(%s,"
            + " external_dictionary_type=\"unii\", dictionary_term_type=\"SRS\")";

    private static final String AVAILABLE = "dictionary_available(\"unii\")";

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


    /** CM: two UNII terms for subject 001, an unknown drug for 002. */
    private static IDataTable cm()
    {
        return MockTable.of().name("CM").col("STUDYID", "S1", "S1", "S1")
                .col("USUBJID", "001", "001", "002").col("CMTRT", "ASPIRIN", "IBUPROFEN", "FOO")
                .build();
    }


    private static IDataTable ae()
    {
        return MockTable.of().name("AE").col("STUDYID", "S1", "S1", "S1")
                .col("USUBJID", "001", "001", "002").col("AETERM", "A", "B", "C").build();
    }


    private static Map<String, DatasetExecutionSummary.RuleExecution> run(List<Rule> aRules,
            String aDomain, IDataTable aTarget, Map<String, IDataTable> aReferences)
        throws IOException
    {
        RuntimeDictionaryProvider dictionaries = new RuntimeDictionaryProvider(
                Map.of("unii", ValueMapDictionary.load(Paths.get("dictionaries/unii.json"))));
        LibraryValidator.Builder b = LibraryValidator.builder().provider(new StubMetadataProvider())
                .dictionaryProvider(dictionaries).rules(aRules).targetDataset(aDomain,
                        aDomain.toLowerCase(java.util.Locale.ROOT) + ".csv", aTarget);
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


    /**
     * Every rule's outcome as {@code ID STATUS violations}, so a red names each site that moved,
     * not only the first.
     */
    private static void assertOutcomes(Map<String, DatasetExecutionSummary.RuleExecution> aRun,
            Map<String, Integer> aExpected)
    {
        Map<String, String> expected = new LinkedHashMap<>();
        Map<String, String> actual = new LinkedHashMap<>();
        aExpected.forEach((id, count) ->
        {
            expected.put(id, "EXECUTED " + count);
            DatasetExecutionSummary.RuleExecution rx = aRun.get(id);
            actual.put(id,
                    rx == null ? "ABSENT"
                            : "EXECUTED".equals(rx.status()) ? rx.status() + " " + rx.violations()
                                    : rx.status() + " (" + rx.notExecutedReason() + ")");
        });
        assertEquals(expected, actual);
    }


    @Test
    void aDictionaryCallInsideFilterAndGroupedAggregatesReadsTheRunsDictionary() throws IOException
    {
        String valid = VALID.formatted("CMTRT");
        List<Rule> rules = List.of(
                // the control: the same call in the Check answers (the row level never lost it)
                rule("X-ROW", "CM", "", "not " + valid),
                // targetContext: filter= over the evaluated dataset — 2 of 3 rows kept
                rule("X-FILTER", "CM", "", "record_count(filter=(" + valid + ")) == 2"),
                // targetContext under group=: 001 keeps 2 rows, 002 none — fires on 001's rows
                rule("X-GROUPED", "CM", "",
                        "record_count(filter=(" + valid + "), group=[USUBJID]) == 2"),
                // the silent arm: dictionary_available() inside filter= keeps every row
                rule("X-AVAILABLE", "CM", "", "record_count(filter=(" + AVAILABLE + ")) == 3"),
                rule("X-AVAILABLE-GROUPED", "CM", "",
                        "record_count(filter=(" + AVAILABLE + "), group=[USUBJID]) == 2"));
        Map<String, DatasetExecutionSummary.RuleExecution> r = run(rules, "CM", cm(), Map.of());
        // a dataset-constant Check fires once; the grouped count fires on 001's two rows
        Map<String, Integer> expected = new LinkedHashMap<>();
        expected.put("X-ROW", 1);
        expected.put("X-FILTER", 1);
        expected.put("X-GROUPED", 2);
        expected.put("X-AVAILABLE", 1);
        expected.put("X-AVAILABLE-GROUPED", 2);
        assertOutcomes(r, expected);
    }


    @Test
    void aDictionaryCallInAnAggregateOverAnotherDatasetReadsTheRunsDictionary() throws IOException
    {
        // tableContext: an aggregate over CM evaluated from AE
        List<Rule> rules = List.of(
                rule("X-FOREIGN", "AE", "",
                        "record_count(domain=\"CM\", filter=(" + VALID.formatted("CMTRT")
                                + ")) == 2"),
                rule("X-FOREIGN-AVAILABLE", "AE", "",
                        "record_count(domain=\"CM\", filter=(" + AVAILABLE + ")) == 3"));
        Map<String, DatasetExecutionSummary.RuleExecution> r = run(rules, "AE", ae(),
                Map.of("CM", cm()));
        Map<String, Integer> expected = new LinkedHashMap<>();
        expected.put("X-FOREIGN", 1);
        expected.put("X-FOREIGN-AVAILABLE", 1);
        assertOutcomes(r, expected);
    }


    @Test
    void aMatchDatasetsFilterReadsTheRunsDictionary() throws IOException
    {
        // The Filter keeps DM's rows only while the run holds UNII: with the dictionary every AE
        // row finds its subject; a dropped provider keeps no DM row and no row has a partner.
        // dictionary_available() is the one dictionary read a Filter may author: a
        // valid_external_dictionary_* / dictionary_has_decode call there stays a load error
        // (PLAN-bugfix-engine-define BD6' (beta), owner 2026-10-16), because the Filter runs before
        // the runner's dictionary skip arms.
        IDataTable dm = MockTable.of().name("DM").col("STUDYID", "S1", "S1")
                .col("USUBJID", "001", "002").col("ARM", "ASPIRIN", "FOO").build();
        Rule match = rule("X-MATCH", "AE",
                "\"Match_Datasets\":[{\"Name\":\"DM\",\"Keys\":[\"USUBJID\"],\"Filter\":\""
                        + AVAILABLE.replace("\"", "\\\"") + "\"}],"
                        + "\"Requirements\":{\"Variables\":{\"All\":[\"USUBJID\"],"
                        + "\"All_Or_None\":[[\"USUBJID\",\"DM.USUBJID\"]]}},",
                "not empty(DM.ARM)");
        Map<String, DatasetExecutionSummary.RuleExecution> r = run(List.of(match), "AE", ae(),
                Map.of("DM", dm));
        assertOutcomes(r, Map.of("X-MATCH", 3));
    }
}
