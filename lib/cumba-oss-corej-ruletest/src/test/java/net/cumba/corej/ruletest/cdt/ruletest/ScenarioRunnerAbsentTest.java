package net.cumba.corej.ruletest.cdt.ruletest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.ScopeAbsence;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.ruletest.cdt.ruletest.RunEnvironment.StoreAvailability;
import net.cumba.corej.ruletest.cdt.ruletest.ScenarioRunner.Outcome;
import net.cumba.corej.ruletest.cdt.ruletest.ScenarioRunner.ScenarioEvaluation;
import net.cumba.corej.ruletest.cdt.ruletest.ScenarioRunner.ScenarioRunResult;
import net.cumba.corej.ruletest.cdt.ruletest.ScenarioRunner.SkipReason;
import net.cumba.datatable.view.OverlayDataTable;
import org.junit.jupiter.api.Test;

/**
 * {@code #absent} judged by {@link ScenarioRunner}
 * ({@code PLAN-feature-engine-absent-dataset-record} D-AR-8, EG-C5; section 6 C6b, C10–C11): the
 * scope stop is kept, the PASS rests on the engine's absence record ({@link ScopeAbsence}) and
 * never on the {@code domain=} dataset's scope text, and an {@code #absent} scenario whose
 * {@code domain=} dataset the scope admits fails.
 */
class ScenarioRunnerAbsentTest
{

    private static final String EX_REASON = "dataset EX is not in the study";

    private static final StoreAvailability NO_STORE = StoreAvailability.unavailable("no store",
            "no CDISC metadata store in this test", false);

    private static final String DM = """
            dataset DM
            col STUDYID type=Char
            col USUBJID type=Char
            ---
            S1 | 01
            ---
            """;

    private static final String CM = """
            dataset CM
            col STUDYID type=Char
            col USUBJID type=Char
            col CMTRT type=Char
            ---
            S1 | 01 |
            ---
            """;

    private static Rule rule(String aId, String aScopeAndRequirements) throws IOException
    {
        String json = "{\"rules\":{\"" + aId + "\":{\"Core\":{\"Id\":\"" + aId
                + "\",\"Status\":\"Published\",\"Version\":\"1\"},"
                + "\"Executability\":\"Fully Executable\"," + aScopeAndRequirements
                + ",\"Check\":{\"expression\":\"empty(USUBJID) or empty(CMTRT)\"},"
                + "\"Outcome\":{\"Message\":\"m\"}}}}";
        Rule rule = RulePackageLoader.loadFromString(json).getRules().get(aId);
        assertNotNull(rule);
        assertNull(rule.getLoadError(), rule.getLoadError());
        return rule;
    }


    /** {@code COREJ-SDTM-5000}'s shape: {@code Include [EX]}. */
    private static Rule exOnly() throws IOException
    {
        return rule("T-5000", "\"Scope\":{\"Domains\":{\"Include\":[\"EX\"]}}");
    }


    private static ScenarioRunResult run(Rule aRule, String aText)
    {
        RuleTestScenario s = RuleTestCdt.parse("#!RuleTest\n" + aText, "absent.cdt", null);
        return ScenarioRunner.run(aRule, s, null, new RunEnvironment(NO_STORE, null, null), null);
    }


    @Test
    void c10TheRecordPassesAndTheDomainScopeTextNeverDoes() throws IOException
    {
        ScenarioRunResult pass = run(exOnly(), """
                #test T-5000 expect=skipped domain=DM
                #absent EX
                #expect-skip-reason "dataset EX is not in the study"
                """ + DM);
        assertEquals(Outcome.PASS, pass.outcome(), pass.code() + " " + pass.detail());

        // the domain= dataset's own scope text is what the old shortcut passed on: never evidence
        ScenarioRunResult shortcut = run(exOnly(), """
                #test T-5000 expect=skipped domain=DM
                #absent EX
                #expect-skip-reason "domain DM not in Scope.Domains.Include [EX]"
                """ + DM);
        assertEquals(Outcome.FAIL, shortcut.outcome(), shortcut.detail());
        assertEquals("VERDICT", shortcut.code());
        assertTrue(shortcut.detail().contains("does not occur in the reason"), shortcut.detail());
        assertTrue(shortcut.detail().contains(EX_REASON),
                "names what the record held: " + shortcut.detail());
    }


    @Test
    void c10fAPassCarriesTheRecordNotTheScopeText() throws IOException
    {
        ScenarioRunResult pass = run(exOnly(), """
                #test T-5000 expect=skipped domain=DM
                #absent EX
                #expect-skip-reason "is not in the study"
                """ + DM);
        assertEquals(Outcome.PASS, pass.outcome(), pass.detail());
        String full = "dataset EX is not in the study; Scope.Domains.Include [EX] names it";
        assertNotNull(pass.skip());
        assertEquals(SkipReason.Kind.ABSENT, pass.skip().kind());
        assertEquals(full, pass.skip().text());
        assertEquals(full, pass.detail());
    }


    @Test
    void c10cTheScopeStopIsKeptTheRuleNeverRuns() throws IOException
    {
        // #library-ref with no store: library resolution runs before the scope gate and stops
        // (NO_STORE), but evaluate honours that stop only for an in-scope primary — had the rule
        // gone past the first scope stop, the scenario would have ended ABORTED NO_STORE instead
        // of passing
        ScenarioRunResult r = run(exOnly(), """
                #test T-5000 expect=skipped domain=DM
                #library-ref standard=sdtmig version=3-4
                #absent EX
                #expect-skip-reason "dataset EX is not in the study"
                """ + DM);
        assertEquals(Outcome.PASS, r.outcome(), r.code() + " " + r.detail());
        assertNull(r.evaluation(), "the rule was not executed");
        assertEquals(List.of(), r.results());
        assertFalse(r.scopeGate().inScope());
    }


    @Test
    void c10bAnInScopeDomainFailsWithTheExactMessage() throws IOException
    {
        // Include [CM, EX], a firing CM fixture: the rule runs on CM
        Rule r = rule("T-CMEX", "\"Scope\":{\"Domains\":{\"Include\":[\"CM\",\"EX\"]}}");
        ScenarioRunResult res = run(r, """
                #test T-CMEX expect=skipped domain=CM
                #absent EX
                #expect-skip-reason "dataset EX is not in the study"
                """ + CM);
        assertEquals(Outcome.FAIL, res.outcome());
        assertEquals("VERDICT", res.code());
        assertTrue(res.detail().contains(ScenarioRunner.ABSENT_IN_SCOPE), res.detail());
        assertEquals("#absent needs a domain= dataset outside the rule's scope",
                ScenarioRunner.ABSENT_IN_SCOPE);
        assertFalse(res.detail().contains("but the rule executed"), res.detail());
    }


    @Test
    void c10dAnInScopeDomainFailsEvenWhenTheRunsOwnSkipTextWouldMatch() throws IOException
    {
        // Requirements.Datasets [EX]: the rule SKIPs on CM with "Requirements.Datasets dataset EX
        // not available", which contains "EX" — without the in-scope check that would PASS
        Rule r = rule("T-REQ", "\"Scope\":{\"Domains\":{\"Include\":[\"CM\",\"EX\"]}},"
                + "\"Requirements\":{\"Datasets\":[\"EX\"]}");
        ScenarioRunResult res = run(r, """
                #test T-REQ expect=skipped domain=CM
                #absent EX
                #expect-skip-reason "EX"
                """ + CM);
        assertNotNull(res.evaluation(), "the premise: the scope did not stop the rule");
        assertFalse(res.evaluation().executed(), "the premise: the rule skipped by itself");
        assertEquals(Outcome.FAIL, res.outcome(), res.detail());
        assertTrue(res.detail().contains(ScenarioRunner.ABSENT_IN_SCOPE), res.detail());
    }


    @Test
    void c11ANameTheRecordLacksFails() throws IOException
    {
        ScenarioRunResult r = run(exOnly(), """
                #test T-5000 expect=skipped domain=DM
                #absent CM
                #expect-skip-reason "is not in the study"
                """ + DM);
        assertEquals(Outcome.FAIL, r.outcome());
        assertEquals("VERDICT", r.code());
        assertTrue(r.detail().contains("#absent CM: no record names CM; the record holds: EX"),
                r.detail());
    }


    @Test
    void severalNamesEachNeedTheReason() throws IOException
    {
        Rule r = rule("T-2", "\"Scope\":{\"Domains\":{\"Include\":[\"EX\",\"TX\"]}}");
        ScenarioRunResult pass = run(r, """
                #test T-2 expect=skipped domain=DM
                #absent EX TX
                #expect-skip-reason "is not in the study"
                """ + DM);
        assertEquals(Outcome.PASS, pass.outcome(), pass.detail());
        assertEquals("dataset EX is not in the study; Scope.Domains.Include [EX, TX] names it;"
                + " dataset TX is not in the study; Scope.Domains.Include [EX, TX] names it",
                pass.detail());
        ScenarioRunResult one = run(r, """
                #test T-2 expect=skipped domain=DM
                #absent EX TX
                #expect-skip-reason "dataset EX"
                """ + DM);
        assertEquals(Outcome.FAIL, one.outcome(), "the text must occur in EACH entry");
    }


    @Test
    void c6bTheScenarioUseCaseFiltersTheRecordAsProductionDoes() throws IOException
    {
        // a NONCLIN-only rule in an INDH run: production writes no absent row, so #absent fails
        Rule r = rule("T-UC",
                "\"Scope\":{\"Use_Case\":\"NONCLIN\"," + "\"Domains\":{\"Include\":[\"EX\"]}}");
        ScenarioRunResult res = run(r, """
                #test T-UC expect=skipped domain=DM
                #use-case INDH
                #absent EX
                #expect-skip-reason "dataset EX is not in the study"
                """ + DM);
        assertEquals(Outcome.FAIL, res.outcome(), res.detail());
        assertTrue(res.detail().contains("the record holds: nothing"), res.detail());
    }


    @Test
    void c10eNoRecordIsAFailNeverAPassOnTheMismatchText() throws IOException
    {
        RuleTestScenario s = RuleTestCdt.parse("""
                #!RuleTest
                #test T-5000 expect=skipped domain=DM
                #absent EX
                #expect-skip-reason "not in"
                """ + DM, "absent.cdt", null);
        OverlayDataTable primary = s.primaryTable();
        assertNotNull(primary);
        ScenarioEvaluation noRecord = new ScenarioEvaluation(
                new ScenarioRunner.ScopeGate(false, "domain DM not in Scope.Domains.Include [EX]"),
                null, List.of(), null);
        ScenarioRunResult r = ScenarioRunner.judge(s, noRecord, primary);
        assertEquals(Outcome.FAIL, r.outcome());
        assertEquals("VERDICT", r.code());
        assertTrue(r.detail().contains(ScenarioRunner.ABSENT_NO_RECORD), r.detail());
    }


    @Test
    void c10eTheScenariosStopFillsTheRecordToo() throws IOException
    {
        // Include [EG, EX] + Scope.Scenarios: EG passes the first stop, the declared scenario
        // stops it at the second (after library resolution); that site must carry the record
        Rule r = rule("T-SCN", "\"Scope\":{\"Domains\":{\"Include\":[\"EG\",\"EX\"]},"
                + "\"Scenarios\":[{\"Domain\":\"EG\",\"Scenario\":\"Central Reading\"}]}");
        ScenarioRunResult res = run(r, """
                #test T-SCN expect=skipped domain=EG
                #absent EX
                #expect-skip-reason "dataset EX is not in the study"
                dataset EG cdash_scenario="Local Reading"
                col STUDYID type=Char
                col USUBJID type=Char
                ---
                S1 | 01
                ---
                """);
        assertEquals(Outcome.PASS, res.outcome(), res.code() + " " + res.detail());
        assertTrue(String.valueOf(res.scopeGate().mismatch()).contains("Local Reading"),
                "the premise: the Scope.Scenarios stop fired: " + res.scopeGate().mismatch());
    }
}
