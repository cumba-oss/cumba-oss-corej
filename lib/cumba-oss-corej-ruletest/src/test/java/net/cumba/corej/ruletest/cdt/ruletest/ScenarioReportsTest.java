package net.cumba.corej.ruletest.cdt.ruletest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.report.ReportSections;
import net.cumba.corej.ruletest.cdt.ruletest.RunEnvironment.StoreAvailability;
import net.cumba.corej.ruletest.cdt.ruletest.ScenarioRunner.ScenarioRunResult;
import org.junit.jupiter.api.Test;

/** {@link ScenarioReports}: a run's results become the sections every report writer takes. */
class ScenarioReportsTest
{

    private static final String PACKAGE = """
            {"rules":{"CDISC-XX0001":{"Core":{"Id":"CDISC-XX0001","Status":"Published",
            "Version":"1"},"Executability":"Fully Executable",
            "Scope":{"Domains":{"Include":["AE"]}},
            "Check":{"expression":"AESEV == \\"MILD\\" and AESER == \\"Y\\""},
            "Outcome":{"Message":"a mild serious event"}}}}
            """;

    private static final String SCENARIO = """
            #!RuleTest
            #test CDISC-XX0001 expect=violation domain=AE
            #library standard=sdtmig version=3-4
            dataset AE label="Adverse Events"
            col STUDYID type=Char
            col USUBJID type=Char
            col AESEV type=Char
            col AESER type=Char
            ---
            S1 | 01 | MILD | Y
            S1 | 02 | SEVERE | N
            ---
            """;

    @Test
    void aRunBecomesReportSections() throws IOException
    {
        Rule rule = RulePackageLoader.loadFromString(PACKAGE).getRules().get("CDISC-XX0001");
        assertNotNull(rule);
        RuleTestScenario scenario = RuleTestCdt.parse(SCENARIO, "inline.cdt", null);
        ScenarioRunResult run = ScenarioRunner.run(rule, scenario, null, new RunEnvironment(
                StoreAvailability.unavailable("none", "no store", false), null, null), null);
        assertEquals(ScenarioRunner.Outcome.PASS, run.outcome(), run.detail());
        ReportSections sections = ScenarioReports.sections(rule, scenario, run.results(), "test");
        Map<String, Object> document = sections.toExportDocument();
        assertFalse(document.isEmpty());
        String rendered = document.toString();
        assertTrue(rendered.contains("CDISC-XX0001"), rendered);
        assertTrue(rendered.contains("a mild serious event") || rendered.contains("AESEV"),
                rendered);
        assertEquals(1, run.results().size());
    }


    /** CJ-2 ruletest: the conformance standard / version and the dataset row, from each source. */
    @Test
    void theConformanceAndDatasetSectionsComeFromTheScenario() throws IOException
    {
        Rule rule = RulePackageLoader.loadFromString(PACKAGE).getRules().get("CDISC-XX0001");
        RuleTestScenario inline = RuleTestCdt.parse(SCENARIO, "inline.cdt", null);
        ReportSections fromInline = ScenarioReports.sections(rule, inline, List.of(), "test");
        assertEquals("SDTMIG", fromInline.conformanceDetails().get("Standard"));
        assertEquals("V3.4", fromInline.conformanceDetails().get("Version"));
        Map<String, Object> dataset = fromInline.datasetDetails().get(0);
        assertEquals("inline.cdt", dataset.get("filename"));
        assertEquals("Adverse Events", dataset.get("label"));
        assertEquals(2L, dataset.get("length"));
        assertEquals(4, dataset.get("columns"));
        assertEquals("AE", dataset.get("domain"));

        RuleTestScenario ref = RuleTestCdt
                .parse(SCENARIO.replace("#library standard=sdtmig" + " version=3-4",
                        "#library-ref standard=sendig version=3-1-1"), "ref.cdt", null);
        ReportSections fromRef = ScenarioReports.sections(rule, ref, List.of(), "test");
        assertEquals("SENDIG", fromRef.conformanceDetails().get("Standard"));
        assertEquals("V3.1.1", fromRef.conformanceDetails().get("Version"));
        // only a TIG ref names a leg; any other ref reports no Sub_Standard
        assertFalse(fromRef.conformanceDetails().containsKey("Sub_Standard"));

        // PLAN-engine-tig-standard-runs: a TIG ref reports its leg as Sub_Standard, as a run does
        RuleTestScenario tig = RuleTestCdt
                .parse(SCENARIO.replace("#library standard=sdtmig" + " version=3-4",
                        "#library-ref standard=tig version=1-0 substandard=sdtm"), "tig.cdt", null);
        ReportSections fromTig = ScenarioReports.sections(rule, tig, List.of(), "test");
        assertEquals("sdtm", fromTig.conformanceDetails().get("Sub_Standard"));

        RuleTestScenario neither = RuleTestCdt.parse(
                SCENARIO.replace("#library standard=sdtmig" + " version=3-4\n", ""), "none.cdt",
                null);
        ReportSections fromNeither = ScenarioReports.sections(rule, neither, List.of(), "test");
        assertFalse(fromNeither.conformanceDetails().containsKey("Standard"));
        assertFalse(fromNeither.conformanceDetails().containsKey("Version"));

        // A scenario whose domain names none of its datasets has no primary to describe.
        ReportSections noPrimary = ScenarioReports.sections(rule,
                neither.toBuilder().domain("LB").build(), List.of(), "test");
        Map<String, Object> empty = noPrimary.datasetDetails().get(0);
        assertNull(empty.get("label"));
        assertEquals(0L, empty.get("length"));
        assertEquals(0, empty.get("columns"));
        assertEquals("LB", empty.get("domain"));
    }
}
