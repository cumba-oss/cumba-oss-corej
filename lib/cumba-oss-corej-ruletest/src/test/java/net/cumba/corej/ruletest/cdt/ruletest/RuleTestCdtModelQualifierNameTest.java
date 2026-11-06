package net.cumba.corej.ruletest.cdt.ruletest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.io.IOException;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.QualifierName;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.ruletest.cdt.ruletest.RunEnvironment.StoreAvailability;
import net.cumba.corej.ruletest.cdt.ruletest.ScenarioRunner.Outcome;
import net.cumba.corej.ruletest.cdt.ruletest.ScenarioRunner.ScenarioRunResult;
import org.junit.jupiter.api.Test;

/**
 * {@code model_qualifier_name(<label>)} under the {@code .cdt} harness
 * ({@code PLAN-engine-model-qualifier-fragment} G-414, FQ-D8, T7): no new directive — the
 * {@code #library model-qualifier-label NAME "LABEL"} lines are inverted. A label declared for one
 * name answers it; a label declared for two names answers none (the hermetic contract pin of a
 * shape no store model has); an undeclared label is none; no line serves no model (SKIP). End to
 * end, the converse arm of {@code FA:R-FA-013} fires on a wrong code only, and a first record
 * naming no label does not SKIP the rule.
 */
class RuleTestCdtModelQualifierNameTest
{

    private static final String DATA = """
            dataset FA class="FINDINGS ABOUT" label="Findings About"
            col USUBJID type=Char
            col FATESTCD type=Char
            col FATEST type=Char
            ---
            S1 | LDIAM | Longest Diameter
            S1 | SEVR | Severity/Intensity
            S2 | SEV | Severity/Intensity
            S3 | XYZ | Shared Label
            ---
            """;

    private static final String PACKAGE = """
            {"rules":{"COREJ-XX0014":{"Core":{"Id":"COREJ-XX0014","Status":"Published",
            "Version":"1"},"Executability":"Fully Executable",
            "Scope":{"Domains":{"Include":["FA"]}},
            "Check":{"expression":"not empty(model_qualifier_name(FATEST)) and FATESTCD != model_qualifier_name(FATEST)"},
            "Outcome":{"Message":"FATESTCD is not the name of the qualifier FATEST labels"}}}}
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


    private static ScenarioRunResult run(String aPrelude) throws IOException
    {
        Rule rule = RulePackageLoader.loadFromString(PACKAGE).getRules().get("COREJ-XX0014");
        assertNotNull(rule);
        assertNull(rule.getLoadError(), rule.getLoadError());
        return ScenarioRunner.run(rule, parse(aPrelude), null,
                new RunEnvironment(NO_STORE, null, null), null);
    }

    // ---- the inversion -------------------------------------------------------------------------


    @Test
    void aLabelDeclaredForOneNameAnswersItAndAnyOtherValueNone()
    {
        MapBackedLibraryMetadataProvider lib = library(parse("""
                #test COREJ-XX0014 expect=violation domain=FA
                #library model-qualifier-label SEV "Severity/Intensity"
                #library model-qualifier-label DOSE Dose
                """));
        assertEquals(new QualifierName.Name("SEV"),
                lib.getModelQualifierName("Severity/Intensity"));
        assertEquals(new QualifierName.Name("DOSE"), lib.getModelQualifierName("Dose"));
        assertSame(QualifierName.NOT_A_QUALIFIER_LABEL,
                lib.getModelQualifierName("Longest Diameter"));
        assertSame(QualifierName.NOT_A_QUALIFIER_LABEL, lib.getModelQualifierName("dose"),
                "labels are exact");
        assertSame(QualifierName.NOT_A_QUALIFIER_LABEL, lib.getModelQualifierName(""));
    }


    /** FQ-D3's ambiguity arm, a shape absent from every store model: a contract pin. */
    @Test
    void aLabelDeclaredForTwoNamesAnswersNone()
    {
        MapBackedLibraryMetadataProvider lib = library(parse("""
                #test COREJ-XX0014 expect=violation domain=FA
                #library model-qualifier-label TOXGR "Shared Label"
                #library model-qualifier-label OCCUR "Shared Label"
                #library model-qualifier-label SEV "Severity/Intensity"
                """));
        assertSame(QualifierName.NOT_A_QUALIFIER_LABEL, lib.getModelQualifierName("Shared Label"));
        assertEquals(new QualifierName.Name("SEV"),
                lib.getModelQualifierName("Severity/Intensity"));
    }


    @Test
    void noLineServesNoModel()
    {
        MapBackedLibraryMetadataProvider lib = library(parse("""
                #test COREJ-XX0014 expect=violation domain=FA
                #library model-class-variables EVENTS --SEV:Record
                """));
        assertSame(QualifierName.UNSERVABLE, lib.getModelQualifierName("Severity/Intensity"));
    }

    // ---- end to end ----------------------------------------------------------------------------


    @Test
    void theConverseFormFindsTheWrongCodeOnlyAndSkipsWithoutALine() throws IOException
    {
        // the first record names no label (LDIAM): the rule still runs (G-415's lesson); SEVR
        // fires; SEV is right; XYZ's label is declared for two names, so it names none
        ScenarioRunResult r = run("""
                #test COREJ-XX0014 expect=violation domain=FA
                #expectViolationCount 1
                #expectViolationAt row=2 FATESTCD=SEVR
                #library model-qualifier-label SEV "Severity/Intensity"
                #library model-qualifier-label TOXGR "Shared Label"
                #library model-qualifier-label OCCUR "Shared Label"
                """);
        assertEquals(Outcome.PASS, r.outcome(), r.detail());
        ScenarioRunResult skipped = run("""
                #test COREJ-XX0014 expect=skipped domain=FA
                """);
        assertEquals(Outcome.PASS, skipped.outcome(), skipped.detail());
    }


    @Test
    void noRecordCarryingADeclaredLabelIsSilent() throws IOException
    {
        ScenarioRunResult silent = run("""
                #test COREJ-XX0014 expect=noViolation domain=FA
                #library model-qualifier-label TOXGR "Some Other Label"
                """);
        assertEquals(Outcome.PASS, silent.outcome(), silent.detail());
    }
}
