package net.cumba.corej.ruletest.cdt.ruletest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.QualifierLabel;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.ruletest.cdt.ruletest.RunEnvironment.StoreAvailability;
import net.cumba.corej.ruletest.cdt.ruletest.ScenarioRunner.Outcome;
import net.cumba.corej.ruletest.cdt.ruletest.ScenarioRunner.ScenarioRunResult;
import org.junit.jupiter.api.Test;

/**
 * {@code #library model-qualifier-label FRAGMENT "LABEL"} — the {@code .cdt} channel behind
 * {@code model_qualifier_label(<fragment>)} ({@code PLAN-corej-engine-sdtm-increment-gaps} G-400,
 * unit-1 review (ii) M1): the parser and its refusals, the three answers (a declared label, an
 * undeclared fragment is not a qualifier, no line at all serves no model), the writer round trip,
 * and the end-to-end run of the {@code FA:R-FA-013} authoring form, which SKIPs without a line.
 */
class RuleTestCdtModelQualifierLabelTest
{

    private static final String DATA = """
            dataset FA class="FINDINGS ABOUT" label="Findings About"
            col USUBJID type=Char
            col FATESTCD type=Char
            col FATEST type=Char
            ---
            S1 | SEV | Severity/Intensity
            S2 | SEV | Severity
            S3 | XYZ | Anything
            ---
            """;

    private static final String PACKAGE = """
            {"rules":{"COREJ-XX0013":{"Core":{"Id":"COREJ-XX0013","Status":"Published",
            "Version":"1"},"Executability":"Fully Executable",
            "Scope":{"Domains":{"Include":["FA"]}},
            "Check":{"expression":"not empty(model_qualifier_label(FATESTCD)) and FATEST != model_qualifier_label(FATESTCD)"},
            "Outcome":{"Message":"FATEST is not the model qualifier's label"}}}}
            """;

    private static final StoreAvailability NO_STORE = StoreAvailability.unavailable("no store",
            "no CDISC metadata store in this test", false);

    private static RuleTestScenario parse(String aPrelude)
    {
        return RuleTestCdt.parse("#!RuleTest\n" + aPrelude + DATA, "inline.cdt", null);
    }


    private static MapBackedLibraryMetadataProvider library(RuleTestScenario aScenario)
    {
        MapBackedLibraryMetadataProvider library = aScenario.getLibrary();
        assertNotNull(library);
        return library;
    }


    private static Rule rule() throws IOException
    {
        Rule rule = RulePackageLoader.loadFromString(PACKAGE).getRules().get("COREJ-XX0013");
        assertNotNull(rule);
        assertNull(rule.getLoadError(), rule.getLoadError());
        return rule;
    }


    private static ScenarioRunResult run(String aPrelude) throws IOException
    {
        return ScenarioRunner.run(rule(), parse(aPrelude), null,
                new RunEnvironment(NO_STORE, null, null), null);
    }

    // ---- parser and the three answers ----------------------------------------------------------


    @Test
    void aDeclaredFragmentAnswersItsLabelAndAnUndeclaredOneIsNotAQualifier()
    {
        MapBackedLibraryMetadataProvider lib = library(parse("""
                #test COREJ-XX0013 expect=violation domain=FA
                #library model-qualifier-label SEV "Severity/Intensity"
                #library model-qualifier-label DOSE Dose
                """));
        assertEquals(new QualifierLabel.Label("Severity/Intensity"),
                lib.getModelQualifierLabel("SEV"));
        assertEquals(new QualifierLabel.Label("Dose"), lib.getModelQualifierLabel("DOSE"));
        assertSame(QualifierLabel.NOT_A_QUALIFIER, lib.getModelQualifierLabel("XYZ"));
        assertSame(QualifierLabel.NOT_A_QUALIFIER, lib.getModelQualifierLabel("sev"),
                "fragments are exact, as the model's names");
        assertEquals(Map.of("SEV", "Severity/Intensity", "DOSE", "Dose"),
                lib.getModelQualifierLabelsMap());
    }


    @Test
    void noLineServesNoModel()
    {
        MapBackedLibraryMetadataProvider lib = library(parse("""
                #test COREJ-XX0013 expect=violation domain=FA
                #library model-class-variables EVENTS --SEV:Record
                """));
        assertSame(QualifierLabel.UNSERVABLE, lib.getModelQualifierLabel("SEV"));
    }


    @Test
    void aLineWithoutBothTokensOrWithABlankLabelIsRefused()
    {
        for (String line : List.of("#library model-qualifier-label SEV\n",
                "#library model-qualifier-label\n", "#library model-qualifier-label SEV \" \"\n",
                "#library model-qualifier-label SEV Severity Extra\n"))
        {
            RuleTestCdtException e = assertThrows(RuleTestCdtException.class,
                    () -> parse("#test COREJ-XX0013 expect=violation domain=FA\n" + line), line);
            assertTrue(String.valueOf(e.getMessage()).contains(
                    "model-qualifier-label: expected FRAGMENT \"LABEL\""), e.getMessage());
        }
    }

    // ---- writer --------------------------------------------------------------------------------


    @Test
    void theWriterRoundTripsTheLabelsSortedByFragment()
    {
        RuleTestScenario parsed = parse("""
                #test COREJ-XX0013 expect=violation domain=FA
                #library model-qualifier-label SEV "Severity/Intensity"
                #library model-qualifier-label DOSE Dose
                """);
        String written = RuleTestCdt.toString(parsed);
        assertTrue(written.contains("#library model-qualifier-label DOSE Dose\n"
                + "#library model-qualifier-label SEV Severity/Intensity\n"), written);
        RuleTestScenario reparsed = RuleTestCdt.parse(written, "written.cdt", null);
        assertEquals(library(parsed).getModelQualifierLabelsMap(),
                library(reparsed).getModelQualifierLabelsMap());
        assertEquals(written, RuleTestCdt.toString(reparsed),
                "the writer's output is a fixed point");
    }

    // ---- end to end ----------------------------------------------------------------------------


    @Test
    void theFaR013FormFindsTheWrongLabelAndSkipsWithoutALine() throws IOException
    {
        ScenarioRunResult r = run("""
                #test COREJ-XX0013 expect=violation domain=FA
                #expectViolationAt row=2 FATESTCD=SEV
                #library model-qualifier-label SEV "Severity/Intensity"
                """);
        assertEquals(Outcome.PASS, r.outcome(), r.detail());
        assertNotNull(r.evaluation());
        assertEquals(1, r.evaluation().totalCount(),
                "only the SEV record with the wrong label; XYZ is no qualifier");
        ScenarioRunResult skipped = run("""
                #test COREJ-XX0013 expect=skipped domain=FA
                """);
        assertEquals(Outcome.PASS, skipped.outcome(), skipped.detail());
    }


    @Test
    void aFirstRecordNamingNoQualifierDoesNotSkipTheHermeticRun() throws IOException
    {
        // G-415 (ENG-D31), red first under a hermetic #library: the first record names no
        // qualifier (LDIAM) and answers a MissingValue for its own row; the SEV record with the
        // wrong label still fires. Before the fix the loader's injected
        // available(model_qualifier_label(FATESTCD)) read row 0 and SKIPped the whole rule.
        RuleTestScenario scenario = RuleTestCdt.parse("""
                #!RuleTest
                #test COREJ-XX0013 expect=violation domain=FA
                #expectViolationCount 1
                #expectViolationAt row=2 FATESTCD=SEV
                #library model-qualifier-label SEV "Severity/Intensity"
                dataset FA class="FINDINGS ABOUT" label="Findings About"
                col USUBJID type=Char
                col FATESTCD type=Char
                col FATEST type=Char
                ---
                S1 | LDIAM | Longest Diameter
                S1 | SEV | Severity
                ---
                """, "inline.cdt", null);
        ScenarioRunResult r = ScenarioRunner.run(rule(), scenario, null,
                new RunEnvironment(NO_STORE, null, null), null);
        assertEquals(Outcome.PASS, r.outcome(), r.detail());
    }
}
