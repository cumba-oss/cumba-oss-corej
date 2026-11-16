package net.cumba.corej.ruletest.cdt.ruletest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import net.cumba.cdisc.metadata.store.MetadataStoreWriter;
import net.cumba.cdisc.metadata.store.StoredClass;
import net.cumba.cdisc.metadata.store.StoredDomain;
import net.cumba.cdisc.metadata.store.StoredField;
import net.cumba.cdisc.metadata.store.StoredProduct;
import net.cumba.cdisc.metadata.store.StoredScenario;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.ruletest.cdt.ruletest.RunEnvironment.StoreAvailability;
import net.cumba.corej.ruletest.cdt.ruletest.ScenarioRunner.Outcome;
import net.cumba.corej.ruletest.cdt.ruletest.ScenarioRunner.ScenarioRunResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code PLAN-corej-engine-cdash-scenarios} C-7 / C-8 — the harness judges {@code Scope.Scenarios}
 * where production judges it: a {@code .cdt} dataset's {@code cdash_scenario=} declares its
 * scenario ({@code CdashPlacement.DECLARED_SCENARIO_KEY}), a {@code #library-ref} CDASHIG scenario
 * infers it from the columns, and a fixture out of the rule's scenario is a non-execution — only
 * {@code expect=skipped} passes it, as for every other scope axis.
 */
class ScenarioCdashScenarioScopeTest
{

    private static final String INV = "Central Reading with Investigator Assessment";

    private static final String CENTRAL = "Central Reading";

    private static final String REF = "#library-ref standard=cdashig version=2-3\n";

    @TempDir
    Path tempDir;

    private static StoredField field(String aName, String aOrdinal, String aCore)
    {
        return StoredField.builder().name(aName).label(aName).ordinal(aOrdinal).core(aCore)
                .simpleDatatype("Char").build();
    }


    /** CDASHIG 2.3 with EG as in the IG: no field table, three scenarios. */
    private StoreMetadataProviderFactory store() throws IOException
    {
        StoredDomain eg = new StoredDomain("EG", "ECG", "1", null, List.of());
        StoredScenario central = new StoredScenario(CENTRAL, "ECG", "EG", "1",
                List.of(field("STUDYID", "1", "HR"), field("EGTESTCD", "2", "HR")));
        StoredScenario local = new StoredScenario("Local Reading", "ECG", "EG", "2",
                List.of(field("STUDYID", "1", "HR"), field("EGTESTCD", "2", "HR"),
                        field("EGORRES", "3", "HR")));
        StoredScenario inv = new StoredScenario(INV, "ECG Test Results", "EG", "3",
                List.of(field("STUDYID", "1", "HR"), field("EGTESTCD", "2", "HR"),
                        field("EGEVAL", "3", "O"), field("INTP_EGORRES", "4", "O"),
                        field("EGMHNO", "5", "O"), field("EGAENO", "6", "O")));
        StoredProduct cdashig = StoredProduct.builder().key("standards/cdashig/2-3")
                .name("CDASHIG v2.3").version("2-3").modelHref("/mdr/cdash/1-3")
                .classes(List.of(new StoredClass("Findings", "Findings", "3", List.of(), List.of(),
                        null, List.of(eg), List.of(central, local, inv), List.of())))
                .build();
        Path file = tempDir.resolve("store.zip");
        new MetadataStoreWriter().addProduct(cdashig).publishedCtPackages(List.of())
                .productCatalogue(List.of("standards/cdashig/2-3")).write(file);
        return StoreMetadataProviderFactory.open(file);
    }


    private static Rule rule(String aScenario) throws IOException
    {
        String json = """
                {"rules":{"SCN-1":{"Core":{"Id":"SCN-1","Status":"Published","Version":"1"},
                "Executability":"Fully Executable",
                "Scope":{"Domains":{"Include":["EG"]},
                  "Scenarios":[{"Domain":"EG","Scenario":"%s"}]},
                "Check":{"expression":"not empty(STUDYID)"},
                "Outcome":{"Message":"m"}}}}
                """.formatted(aScenario);
        Rule rule = RulePackageLoader.loadFromString(json).getRules().get("SCN-1");
        assertNotNull(rule);
        assertNull(rule.getLoadError(), rule.getLoadError());
        return rule;
    }


    private ScenarioRunResult run(Rule aRule, String aDirectives, String aDatasetLine,
            String aColumns)
        throws IOException
    {
        StringBuilder cols = new StringBuilder();
        StringBuilder row = new StringBuilder();
        for (String c : List.of(aColumns.split(",", -1)))
        {
            cols.append("col ").append(c).append(" type=Char\n");
            row.append(row.isEmpty() ? "" : " | ").append("x");
        }
        String text = "#!RuleTest\n" + aDirectives + aDatasetLine + "\n" + cols + "---\n" + row
                + "\n---\n";
        RuleTestScenario scenario = RuleTestCdt.parse(text, "s.cdt", null);
        return ScenarioRunner.run(aRule, scenario, null,
                new RunEnvironment(StoreAvailability.of(store(), "the test store"), null, null),
                null);
    }


    @Test
    void aDeclaredScenarioRunsTheRule() throws IOException
    {
        ScenarioRunResult r = run(rule(CENTRAL), "#test SCN-1 expect=violation domain=EG\n",
                "dataset EG cdash_scenario=\"" + CENTRAL + "\"", "STUDYID,EGTESTCD");
        assertEquals(Outcome.PASS, r.outcome(), r.code() + " " + r.detail());
    }


    @Test
    void anUndeclaredFixtureOutOfScenarioSkipsAsProductionDoes() throws IOException
    {
        // no declaration, no #library-ref: the inline provider binds no CDASHIG roster
        ScenarioRunResult wrong = run(rule(CENTRAL), "#test SCN-1 expect=violation domain=EG\n",
                "dataset EG", "STUDYID,EGTESTCD");
        assertEquals(Outcome.FAIL, wrong.outcome(), wrong.code() + " " + wrong.detail());
        assertEquals("SCOPE", wrong.code());
        assertTrue(wrong.detail().contains("needs a CDASHIG run"), wrong.detail());
        ScenarioRunResult skipped = run(rule(CENTRAL),
                "#test SCN-1 expect=skipped domain=EG\n" + REF, "dataset EG", "STUDYID,EGTESTCD");
        assertEquals(Outcome.PASS, skipped.outcome(), skipped.code() + " " + skipped.detail());
        // declared into another scenario: skipped too
        ScenarioRunResult other = run(rule(CENTRAL), "#test SCN-1 expect=violation domain=EG\n",
                "dataset EG cdash_scenario=\"Local Reading\"", "STUDYID,EGTESTCD");
        assertEquals("SCOPE", other.code(), other.detail());
        assertTrue(other.detail().contains("declared in scenario \"Local Reading\""),
                other.detail());
    }


    @Test
    void aDeclaredScenarioTheBoundRosterLacksFailsLoudly_asProductionAborts() throws IOException
    {
        // pack review M2 (DS-D5): a misspelt cdash_scenario= is no "declared in another scenario"
        // SKIP — production aborts the run, so even expect=skipped fails, for every rule
        String misspelt = "dataset EG cdash_scenario=\"Central Readng\"";
        ScenarioRunResult skipped = run(rule(CENTRAL),
                "#test SCN-1 expect=skipped domain=EG\n" + REF, misspelt, "STUDYID,EGTESTCD");
        assertEquals(Outcome.FAIL, skipped.outcome(), skipped.code() + " " + skipped.detail());
        assertEquals("SCENARIO", skipped.code(), skipped.detail());
        assertTrue(skipped.detail().contains("has no EG scenario \"Central Readng\""),
                skipped.detail());
        assertTrue(skipped.detail().contains(CENTRAL), "names the roster: " + skipped.detail());
        Rule unscoped = RulePackageLoader.loadFromString("""
                {"rules":{"SCN-2":{"Core":{"Id":"SCN-2","Status":"Published","Version":"1"},
                "Executability":"Fully Executable","Scope":{"Domains":{"Include":["EG"]}},
                "Check":{"expression":"not empty(STUDYID)"},"Outcome":{"Message":"m"}}}}
                """).getRules().get("SCN-2");
        assertNotNull(unscoped);
        ScenarioRunResult plain = run(unscoped, "#test SCN-2 expect=violation domain=EG\n" + REF,
                misspelt, "STUDYID,EGTESTCD");
        assertEquals("SCENARIO", plain.code(),
                "a rule without Scope.Scenarios fails too: " + plain.code() + " " + plain.detail());
        // without a roster the name is taken at its word (nothing to check it against)
        ScenarioRunResult noRoster = run(rule(CENTRAL), "#test SCN-1 expect=skipped domain=EG\n",
                misspelt, "STUDYID,EGTESTCD");
        assertEquals(Outcome.PASS, noRoster.outcome(), noRoster.code() + " " + noRoster.detail());
    }


    /**
     * The positive arm of the roster check: a {@code cdash_scenario=} the BOUND roster has (a
     * {@code #library-ref} run) is no undeclarable scenario — the rule runs in it.
     */
    @Test
    void aDeclaredScenarioTheBoundRosterHasRunsTheRule() throws IOException
    {
        ScenarioRunResult r = run(rule(CENTRAL), "#test SCN-1 expect=violation domain=EG\n" + REF,
                "dataset EG cdash_scenario=\"" + CENTRAL + "\"", "STUDYID,EGTESTCD");
        assertEquals(Outcome.PASS, r.outcome(), r.code() + " " + r.detail());
    }


    @Test
    void aLibraryRefScenarioInfersFromTheColumns() throws IOException
    {
        ScenarioRunResult in = run(rule(INV), "#test SCN-1 expect=violation domain=EG\n" + REF,
                "dataset EG", "STUDYID,EGTESTCD,EGEVAL,INTP_EGORRES,EGMHNO,EGAENO");
        assertEquals(Outcome.PASS, in.outcome(), in.code() + " " + in.detail());
        ScenarioRunResult sparse = run(rule(INV), "#test SCN-1 expect=violation domain=EG\n" + REF,
                "dataset EG", "STUDYID,EGTESTCD,EGEVAL");
        assertEquals("SCOPE", sparse.code(), sparse.detail());
        assertTrue(sparse.detail().contains("scenario not inferable"), sparse.detail());
    }
}
