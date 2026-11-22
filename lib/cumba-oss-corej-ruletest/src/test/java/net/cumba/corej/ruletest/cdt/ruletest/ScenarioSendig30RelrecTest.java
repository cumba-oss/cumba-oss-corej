package net.cumba.corej.ruletest.cdt.ruletest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.IOException;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.ruletest.cdt.ruletest.RuleTestScenario.Verdict;
import net.cumba.corej.ruletest.cdt.ruletest.RunEnvironment.StoreAvailability;
import net.cumba.corej.ruletest.cdt.ruletest.ScenarioRunner.ScenarioRunResult;
import net.cumba.datatable.view.OverlayDataTable;
import org.junit.jupiter.api.Test;

/**
 * EG-CG-W5R-1 (RV-RELREC LOW-5): the {@code .cdt} harness reads a scenario's RELREC under the
 * standard and the version its {@code #library} declares, as a validation run does. SENDIG 3.0's
 * {@code RELID} is unique within {@code USUBJID} (sec. 8.3.1): two animals reusing RELID 1 never
 * pair each other's records, while a pool's record pairs every subject's record of its relationship
 * (sec. 8.3.2 Example 3). A harness that read the library's name alone ({@link ScenarioRunner},
 * {@link ScenarioCapture}) would read SENDIG 3.0 as SENDIG 3.1.1 and pair the two animals.
 */
class ScenarioSendig30RelrecTest
{

    /** PP whose specimen differs from a related PC record's. */
    private static final String PP_RULE = """
            {"rules":{"COREJ-XX9001":{"Core":{"Id":"COREJ-XX9001","Status":"Published",
            "Version":"1"},"Executability":"Fully Executable","Sensitivity":"Record",
            "Scope":{"Domains":{"Include":["PP"]}},
            "Requirements":{"Variables":{"All":["PPSPEC"]}},
            "Match_Datasets":[{"Name":"RELREC"}],
            "Check":{"expression":"PC._matched_ and PPSPEC != PC.PCSPEC"},
            "Outcome":{"Message":"m","Output_Variables":["PPSPEC","PC.PCSPEC"]}}}}
            """;

    /** A CL record related to the LB record of subject {@code aSubject}. */
    private static String clRule(String aSubject)
    {
        return """
                {"rules":{"COREJ-XX9002":{"Core":{"Id":"COREJ-XX9002","Status":"Published",
                "Version":"1"},"Executability":"Fully Executable","Sensitivity":"Record",
                "Scope":{"Domains":{"Include":["CL"]}},
                "Requirements":{"Variables":{"All":["CLTEST"]}},
                "Match_Datasets":[{"Name":"RELREC"}],
                "Check":{"expression":"LB._matched_ and LB.USUBJID == \\"%s\\""},
                "Outcome":{"Message":"m","Output_Variables":["CLTEST","LB.LBTESTCD"]}}}}
                """.formatted(aSubject);
    }


    /** Two animals, each PP record related (RELID 1) to its own PC record of its own specimen. */
    private static String twoAnimals(String aVersion, String aExpect, int aCount)
    {
        return """
                #!RuleTest
                #test COREJ-XX9001 expect=%s domain=PP
                #library standard=sendig version=%s
                #expectViolationCount %d
                dataset PP
                col STUDYID type=Char
                col DOMAIN type=Char
                col USUBJID type=Char
                col POOLID type=Char
                col PPSEQ type=Num
                col PPSPEC type=Char
                ---
                S1 | PP | A1 |  | 1 | SERUM
                S1 | PP | A2 |  | 1 | URINE
                ---

                dataset PC
                col STUDYID type=Char
                col DOMAIN type=Char
                col USUBJID type=Char
                col POOLID type=Char
                col PCSEQ type=Num
                col PCSPEC type=Char
                ---
                S1 | PC | A1 |  | 1 | SERUM
                S1 | PC | A2 |  | 1 | URINE
                ---

                dataset RELREC
                col STUDYID type=Char
                col RDOMAIN type=Char
                col USUBJID type=Char
                col POOLID type=Char
                col IDVAR type=Char
                col IDVARVAL type=Char
                col RELID type=Char
                ---
                S1 | PP | A1 |  | PPSEQ | 1 | 1
                S1 | PC | A1 |  | PCSEQ | 1 | 1
                S1 | PP | A2 |  | PPSEQ | 1 | 1
                S1 | PC | A2 |  | PCSEQ | 1 | 1
                ---
                """.formatted(aExpect, aVersion, aCount);
    }


    private static Rule rule(String aPackage, String aId) throws IOException
    {
        Rule rule = RulePackageLoader.loadFromString(aPackage).getRules().get(aId);
        assertNotNull(rule);
        assertNull(rule.getLoadError(), rule.getLoadError());
        return rule;
    }


    private static ScenarioRunResult run(Rule aRule, String aScenario) throws IOException
    {
        return ScenarioRunner.run(aRule, RuleTestCdt.parse(aScenario, "inline.cdt", null), null,
                new RunEnvironment(StoreAvailability.unavailable("none", "no store", false), null,
                        null),
                null);
    }


    @Test
    void theRunnerReadsSendig30Relrec_withinTheAnimal_andSendig311StudyWide() throws IOException
    {
        Rule rule = rule(PP_RULE, "COREJ-XX9001");
        ScenarioRunResult v30 = run(rule, twoAnimals("3-0", "noViolation", 0));
        assertEquals(ScenarioRunner.Outcome.PASS, v30.outcome(), v30.detail());
        ScenarioRunResult v311 = run(rule, twoAnimals("3-1-1", "violation", 2));
        assertEquals(ScenarioRunner.Outcome.PASS, v311.outcome(),
                "3.1.1: the two cross-animal pairs fire: " + v311.detail());
    }


    @Test
    void theCaptureReadsTheLibrarysVersion_too() throws IOException
    {
        Rule rule = rule(PP_RULE, "COREJ-XX9001");
        for (String version : new String[]
        {
                "3-0", "3-1-1"
        })
        {
            RuleTestScenario scenario = RuleTestCdt.parse(twoAnimals(version, "violation", 1),
                    "capture.cdt", null);
            OverlayDataTable pp = scenario.primaryTable();
            assertNotNull(pp);
            ViolationLocationCheck.Expectations e = ScenarioCapture.locationExpectations(rule,
                    Verdict.VIOLATION, pp, "PP", scenario.getDatasets(), scenario.getLibrary());
            if ("3-0".equals(version))
            {
                assertNull(e, "3.0: no cross-animal pair, nothing to capture as a violation");
            }
            else
            {
                assertNotNull(e);
                assertEquals(2, e.count(), "3.1.1: the two cross-animal pairs");
            }
        }
    }


    /**
     * SENDIG 3.0 sec. 8.3.2 Example 3 (p. 231): a cage's CL record (POOLID CAGE1, CLGRPID FECES1)
     * related to two subjects' LB records under one RELID pairs both — the record is related to
     * B00001's LB record and to B00002's — at 3.0 as at 3.1.1.
     */
    @Test
    void sendig30Example3_aPoolsRecordPairsBothSubjects() throws IOException
    {
        for (String[] run : new String[][]
        {
                {
                        "3-0", "B00001"
                },
                {
                        "3-0", "B00002"
                },
                {
                        "3-1-1", "B00001"
                },
                {
                        "3-1-1", "B00002"
                }
        })
        {
            String version = run[0];
            Rule rule = rule(clRule(run[1]), "COREJ-XX9002");
            String scenario = """
                    #!RuleTest
                    #test COREJ-XX9002 expect=violation domain=CL
                    #library standard=sendig version=%s
                    #expectViolationCount 1
                    dataset CL
                    col STUDYID type=Char
                    col DOMAIN type=Char
                    col USUBJID type=Char
                    col POOLID type=Char
                    col CLSEQ type=Num
                    col CLGRPID type=Char
                    col CLTEST type=Char
                    ---
                    EFC1234 | CL |  | CAGE1 | 1 | FECES1 | FECES
                    ---

                    dataset LB
                    col STUDYID type=Char
                    col DOMAIN type=Char
                    col USUBJID type=Char
                    col POOLID type=Char
                    col LBSEQ type=Num
                    col LBTESTCD type=Char
                    ---
                    EFC1234 | LB | B00001 |  | 47 | OCCBLD
                    EFC1234 | LB | B00002 |  | 48 | OCCBLD
                    ---

                    dataset RELREC
                    col STUDYID type=Char
                    col RDOMAIN type=Char
                    col USUBJID type=Char
                    col POOLID type=Char
                    col IDVAR type=Char
                    col IDVARVAL type=Char
                    col RELID type=Char
                    ---
                    EFC1234 | CL |  | CAGE1 | CLGRPID | FECES1 | 1
                    EFC1234 | LB | B00001 |  | LBSEQ | 47 | 1
                    EFC1234 | LB | B00002 |  | LBSEQ | 48 | 1
                    ---
                    """.formatted(version);
            ScenarioRunResult r = run(rule, scenario);
            assertEquals(ScenarioRunner.Outcome.PASS, r.outcome(),
                    version + " pairs the cage's record with " + run[1] + ": " + r.detail());
        }
    }
}
