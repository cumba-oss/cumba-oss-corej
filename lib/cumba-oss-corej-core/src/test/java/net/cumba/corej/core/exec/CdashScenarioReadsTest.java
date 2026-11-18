package net.cumba.corej.core.exec;

import static net.cumba.corej.core.exec.CdashScenarioFixtures.DM_SINGLE;
import static net.cumba.corej.core.exec.CdashScenarioFixtures.LB_CENTRAL;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.cumba.cdisc.metadata.store.StoredField;
import net.cumba.cdisc.metadata.store.StoredScenario;
import net.cumba.cdisc.metadata.store.standards.CdashDomain;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.report.LibraryValidator;
import net.cumba.corej.core.run.DatasetExecutionSummary;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code PLAN-corej-engine-cdash-scenarios} P2 (C-9 … C-10; DS-D5, DS-D14): the placed scenario
 * reaches the library reads. Driven through {@link LibraryValidator} over a real CDASH store
 * provider ({@link CdashScenarioFixtures}): the {@code LB} field {@code LBFAST} binds {@code NY}
 * only in its scenarios (LB has no domain-level field table), so {@code var_codelist("LIBRARY")}
 * answers exactly when the data set is placed in one scenario — at row level, inside
 * {@code record_count(filter=…)}, inside a grouped aggregate and in a {@code Match_Datasets} filter
 * over the joined data set (the fresh {@code EvaluationContext} sites) — and SKIPs with the reason
 * otherwise. No rule can tell a skipped read from an answered one but by its status, so every row
 * asserts the status and, for an executed rule, its finding count.
 */
class CdashScenarioReadsTest
{

    @TempDir
    Path temp;

    private MetadataProvider cdash;

    @BeforeEach
    void provider() throws IOException
    {
        cdash = CdashScenarioFixtures.provider(CdashScenarioFixtures.factory(temp));
    }


    private static Rule rule(String id, String domains, String extra, String check)
        throws IOException
    {
        String json = """
                {"rules":{"%s":{"Core":{"Id":"%s"},"Sensitivity":"Record",
                  "Scope":{"Domains":{"Include":[%s]}%s},
                  %s
                  "Outcome":{"Message":"m"},
                  "Check":{"expression":"%s"}}}}""".formatted(id, id, domains,
                extra.startsWith(",\"Scenarios\"") ? extra : "",
                extra.startsWith(",\"Scenarios\"") ? "" : extra, check.replace("\"", "\\\""));
        Rule r = RulePackageLoader.loadFromString(json).getRules().get(id);
        assertNotNull(r);
        assertEquals(null, r.getLoadError(), r.getLoadError());
        return r;
    }


    private static IDataTable lb(Map<String, Object> meta)
    {
        MockTable t = MockTable.of().name("LB").col("STUDYID", "S1", "S1")
                .col("SUBJID", "001", "002").col("LBREFID", "R1", "R2").col("LBFAST", "Y", "N");
        meta.forEach(t::metaValue);
        return t.build();
    }


    private Map<String, DatasetExecutionSummary.RuleExecution> run(List<Rule> rules, String domain,
            IDataTable target, Map<String, IDataTable> references)
    {
        LibraryValidator.Builder b = LibraryValidator.builder().provider(cdash).rules(rules)
                .targetDataset(domain, domain.toLowerCase(java.util.Locale.ROOT) + ".csv", target);
        references.forEach(b::referenceDataset);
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

    private static final String ROW = "var_codelist(\"LBFAST\", \"LIBRARY\") == \"NY\"";

    private static final String FILTER = "record_count(filter=(var_codelist(\"LBFAST\", \"LIBRARY\")"
            + " == \"NY\")) == 2";

    private static final String GROUPED = "record_count(filter=(var_codelist(\"LBFAST\", \"LIBRARY\")"
            + " == \"NY\"), group=[SUBJID]) == 1";

    /**
     * G-514 ({@code PLAN-corej-engine-cdash-codelist-synonyms} section 4 row 16): the new list
     * accessor inherits the per-call scenario refusal of every LIBRARY variable read — answered in
     * a declared scenario, SKIPPED with the reason otherwise; no refusal was edited for it.
     */
    private static final String TERM_LIST = "not empty(var_codelist_term_pref_terms(\"LBFAST\","
            + " \"LIBRARY\"))";

    private List<Rule> lbRules() throws IOException
    {
        return List.of(rule("T-ROW", "\"LB\"",
                ",\"Scenarios\":[{\"Domain\":\"LB\",\"Scenario\":\"" + LB_CENTRAL + "\"}]", ROW),
                rule("T-FILTER", "\"LB\"", "", FILTER), rule("T-GROUPED", "\"LB\"", "", GROUPED),
                rule("T-TERMS", "\"LB\"", "", TERM_LIST));
    }


    @Test
    void aDeclaredCentralLbRunsItsRules_andTheScenarioCodelistAnswersEverywhere() throws IOException
    {
        Map<String, DatasetExecutionSummary.RuleExecution> r = run(lbRules(), "LB",
                lb(Map.of(CdashPlacement.DECLARED_SCENARIO_KEY, LB_CENTRAL)), Map.of());
        // a dataset-constant check fires once, the grouped count once per subject group
        Map<String, Integer> expected = Map.of("T-ROW", 1, "T-FILTER", 1, "T-GROUPED", 2, "T-TERMS",
                1);
        expected.forEach((id, n) ->
        {
            assertEquals("EXECUTED", r.get(id).status(), id + ": " + r.get(id).notExecutedReason());
            assertEquals(n, r.get(id).violations(), id);
        });
    }


    @Test
    void undeclaredTheScenarioOnlyReadSkipsWithTheReason() throws IOException
    {
        // LB Central has an empty distinguishing set: nothing places this data set
        Map<String, DatasetExecutionSummary.RuleExecution> r = run(lbRules(), "LB", lb(Map.of()),
                Map.of());
        assertEquals("SKIPPED", r.get("T-ROW").status());
        assertTrue(r.get("T-ROW").notExecutedReason().contains("only a declared scenario"),
                r.get("T-ROW").notExecutedReason());
        for (String id : List.of("T-FILTER", "T-GROUPED", "T-TERMS"))
        {
            assertEquals("SKIPPED", r.get(id).status(), id);
            assertTrue(r.get(id).notExecutedReason().contains("placed in no scenario"),
                    id + ": " + r.get(id).notExecutedReason());
        }
    }


    @Test
    void aMatchDatasetsFilterPlacesTheJoinedDataset_notThePrimary() throws IOException
    {
        // the primary VS has a field table; the filter reads the JOINED LB's scenario codelist
        Rule match = rule("T-MATCH", "\"VS\"",
                "\"Match_Datasets\":[{\"Name\":\"LB\",\"Keys\":[\"SUBJID\"],"
                        + "\"Filter\":\"var_codelist(\\\"LBFAST\\\", \\\"LIBRARY\\\") == \\\"NY\\\"\"}],"
                        + "\"Requirements\":{\"Variables\":{\"All\":[\"SUBJID\"],"
                        + "\"All_Or_None\":[[\"SUBJID\",\"LB.SUBJID\"]]}},",
                "not empty(LB.LBREFID)");
        IDataTable vs = MockTable.of().name("VS").col("STUDYID", "S1", "S1")
                .col("SUBJID", "001", "002").col("VSTEST", "SYSBP", "SYSBP").build();
        Map<String, DatasetExecutionSummary.RuleExecution> declared = run(List.of(match), "VS", vs,
                Map.of("LB", lb(Map.of(CdashPlacement.DECLARED_SCENARIO_KEY, LB_CENTRAL))));
        assertEquals("EXECUTED", declared.get("T-MATCH").status(),
                declared.get("T-MATCH").notExecutedReason());
        assertEquals(2, declared.get("T-MATCH").violations());
        Map<String, DatasetExecutionSummary.RuleExecution> undeclared = run(List.of(match), "VS",
                vs, Map.of("LB", lb(Map.of())));
        assertEquals("SKIPPED", undeclared.get("T-MATCH").status(),
                "the joined LB is placed in no scenario: its read refuses");
    }


    @Test
    void twoPlacedScenariosSkipTheRead_oneDeclaredAnswersIt() throws IOException
    {
        Rule order = rule("T-ORD", "\"DM\"", "",
                "not contains_all(get_column_order_from_library(), [\"STUDYID\", \"BRTHDAT\"])"
                        + " or empty(STUDYID)");
        Rule inverse = rule("T-INV", "\"DM\"", "",
                "contains_all(get_column_order_from_library(), [\"STUDYID\", \"BRTHDAT\"])");
        MockTable both = MockTable.of().name("DM").col("STUDYID", "S1").col("BRTHDAT", "x")
                .col("BRTHYY", "1970").col("BRTHMO", "1").col("BRTHDD", "2");
        Map<String, DatasetExecutionSummary.RuleExecution> ambiguous = run(List.of(order, inverse),
                "DM", both.build(), Map.of());
        assertEquals("SKIPPED", ambiguous.get("T-INV").status());
        assertTrue(
                ambiguous.get("T-INV").notExecutedReason()
                        .contains("is placed in 2 of its scenarios"),
                ambiguous.get("T-INV").notExecutedReason());
        Map<String, DatasetExecutionSummary.RuleExecution> declared = run(List.of(order, inverse),
                "DM", both.metaValue(CdashPlacement.DECLARED_SCENARIO_KEY, DM_SINGLE).build(),
                Map.of());
        assertEquals("EXECUTED", declared.get("T-INV").status(),
                declared.get("T-INV").notExecutedReason());
        assertEquals(1, declared.get("T-INV").violations(),
                "the single-date scenario's order is [STUDYID, BRTHDAT]");
        assertEquals(0, declared.get("T-ORD").violations());
    }


    /**
     * DS-D14's other half (UNREACHABLE-AUDIT, the refuted {@code MetadataLibraryProvider} claim): a
     * dataset placed in ONE scenario whose field table the study library does not hold is no
     * ambiguity — it refuses as the unplaced form does ({@code libraryReadRefusal}'s javadoc:
     * "every other read refuses as the unplaced form does"), never with the two-or-more message.
     * The placed scenario is one the roster names and the store's library lacks; the declared
     * single-date scenario, which the library holds, is the control that answers.
     */
    @Test
    void onePlacedScenarioWithoutATableRefusesAsUnplaced()
    {
        CdashScenarioRoster real = cdash.cdashScenarioRoster();
        StoredScenario phantom = new StoredScenario("Phantom", "Demographics", "DM", "9",
                List.of(StoredField.builder().name("STUDYID").ordinal("1").core("HR").build(),
                        StoredField.builder().name("BRTHDAT").ordinal("2").core("R/C").build()));
        CdashScenarioRoster roster = CdashScenarioRoster.of(real.igName(),
                List.of(new CdashDomain("DM", "Demographics", "Special-Purpose", List.of(),
                        List.of(phantom))));
        MockTable dm = MockTable.of().name("DM").col("STUDYID", "S1").col("BRTHDAT", "x");
        CdashPlacement one = CdashPlacement.of(
                dm.metaValue(CdashPlacement.DECLARED_SCENARIO_KEY, "Phantom").build(), "DM",
                roster);
        assertEquals(1, one.placed().size(), "the premise: placed in exactly one scenario");
        String unplaced = cdash.libraryReadRefusal(LibraryRead.DOMAIN_FIELDS, "DM");
        assertNotNull(unplaced);
        assertEquals(unplaced, cdash.libraryReadRefusal(LibraryRead.DOMAIN_FIELDS, "DM", one));
        CdashPlacement declared = CdashPlacement.of(
                MockTable.of().name("DM").col("STUDYID", "S1").col("BRTHDAT", "x")
                        .metaValue(CdashPlacement.DECLARED_SCENARIO_KEY, DM_SINGLE).build(),
                "DM", real);
        assertEquals(1, declared.placed().size());
        assertNull(cdash.libraryReadRefusal(LibraryRead.DOMAIN_FIELDS, "DM", declared),
                "the control: a placed scenario the library holds answers");
    }
}
