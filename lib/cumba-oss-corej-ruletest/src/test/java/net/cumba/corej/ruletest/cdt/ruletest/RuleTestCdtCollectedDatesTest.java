package net.cumba.corej.ruletest.cdt.ruletest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.eval.CollectedDateTokens;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.ruletest.cdt.ruletest.RunEnvironment.StoreAvailability;
import net.cumba.corej.ruletest.cdt.ruletest.ScenarioRunner.Outcome;
import net.cumba.corej.ruletest.cdt.ruletest.ScenarioRunner.ScenarioRunResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-corej-engine-pack-l-gaps} P10b (G-511, EP-Q1 (a)) — the {@code #collected-dates}
 * scenario directive: the study's collected-date convention a scenario's run declares, the
 * {@code .cdt} face of the CLI's {@code --date-month-names} / {@code --date-layout} /
 * {@code --date-unknown-token} and the REST request's {@code collectedDates}. A scenario that
 * declares none is an undeclared run (the house convention), so every existing scenario keeps its
 * verdict and a rule that needs the declaration ({@code collected_date_convention}) SKIPs there.
 */
class RuleTestCdtCollectedDatesTest
{

    private static final String DM = """
            dataset DM
            col STUDYID type=Char
            col USUBJID type=Char
            col BRTHMO type=Char
            ---
            S1 | 01 | MÄR
            S1 | 02 | XYZ
            ---
            """;

    private static final String GERMAN = "JAN,FEB,MÄR,APR,MAI,JUN,JUL,AUG,SEP,OKT,NOV,DEZ";

    private static String scenario(String aDirectives)
    {
        return "#!RuleTest\n" + aDirectives + "\n" + DM;
    }


    private static RuleTestScenario parse(String aDirectives)
    {
        return RuleTestCdt.parse(
                scenario("#test CDISC-XX0001 expect=violation domain=DM\n" + aDirectives), "t",
                null);
    }

    // ---- the parser ----------------------------------------------------------------------


    @Test
    @DisplayName("absent #collected-dates is an undeclared run — the directive never invents one")
    void absentIsNull()
    {
        assertNull(parse("").getCollectedDates());
    }


    @Test
    @DisplayName("month-names, layout and the part tokens build the engine's own convention")
    void theDeclarationIsTheEnginesConvention()
    {
        RuleTestScenario s = parse("#collected-dates month-names=" + GERMAN
                + " layout=dd.mm.yyyy layout=YYYY/MM/DD day=NK,UN month= year=UNKN");
        CollectedDateTokens expected = CollectedDateTokens.DEFAULT
                .withMonthNames(List.of(GERMAN.split(","))).withLayout("DD.MM.YYYY")
                .withLayout("YYYY/MM/DD").with("day", Set.of("NK", "UN")).with("month", Set.of())
                .with("year", Set.of("UNKN"));
        assertEquals(expected, s.getCollectedDates());
        assertEquals(Set.of(), s.getCollectedDates().month(), "an empty value declares no token");
    }


    @Test
    @DisplayName("two month-names keys are two tables, in the order written")
    void eachMonthNamesKeyIsOneTable()
    {
        String spanish = "ENE,FEB,MAR,ABR,MAY,JUN,JUL,AGO,SEP,OCT,NOV,DIC";
        CollectedDateTokens c = parse(
                "#collected-dates month-names=" + GERMAN + " month-names=" + spanish)
                        .getCollectedDates();
        assertNotNull(c);
        assertEquals(2, c.monthNames().size());
        assertEquals("MÄR", c.monthNames().get(0).get(2));
        assertEquals("ABR", c.monthNames().get(1).get(3));
    }


    @Test
    @DisplayName("a declaration the engine refuses is the directive's parse error, in its words")
    void anEngineRefusalIsAParseError()
    {
        for (String bad : List.of("month-names=ENE,FEB,MAR", "layout=DD-MM-YY",
                "month-names=ENE,FEB,MAR,ABR,MAY,JUN,JUL,AGO,SEP,OCT,DIC,NOV",
                "day=N/K layout=DD/MM/YYYY"))
        {
            RuleTestCdtException e = assertThrows(RuleTestCdtException.class,
                    () -> parse("#collected-dates " + bad), bad);
            // line 3: the shebang, the #test line, then the directive
            assertTrue(e.getMessage().startsWith("t:3: #collected-dates "), e.getMessage());
        }
    }


    @Test
    @DisplayName("an empty payload, a bare token, an unknown key and a duplicate are refused")
    void malformedDirectivesAreRefused()
    {
        assertTrue(assertThrows(RuleTestCdtException.class, () -> parse("#collected-dates"))
                .getMessage().contains("one or more key=value"));
        assertTrue(
                assertThrows(RuleTestCdtException.class, () -> parse("#collected-dates DD.MM.YYYY"))
                        .getMessage().contains("expected key=value"));
        assertTrue(assertThrows(RuleTestCdtException.class,
                () -> parse("#collected-dates format=DD.MM.YYYY")).getMessage()
                        .contains("unknown key 'format'"));
        assertTrue(assertThrows(RuleTestCdtException.class,
                () -> parse("#collected-dates layout=DD.MM.YYYY\n#collected-dates"
                        + " layout=YYYY/MM/DD")).getMessage()
                                .contains("duplicate #collected-dates"));
    }


    @Test
    @DisplayName("#collected-dates round-trips through the writer")
    void roundTrips()
    {
        for (String declared : List.of("month-names=" + GERMAN + " layout=DD.MM.YYYY",
                "layout=YYYY/MM/DD day=NK,UN", "month=", "day=UN,UNK"))
        {
            RuleTestScenario s = parse("#collected-dates " + declared);
            String written = RuleTestCdt.toString(s);
            assertTrue(written.contains("#collected-dates "), written);
            assertEquals(s.getCollectedDates(),
                    RuleTestCdt.parse(written, "roundtrip", null).getCollectedDates(), written);
        }
        assertTrue(!RuleTestCdt.toString(parse("")).contains("#collected-dates"),
                "an undeclared scenario writes no directive");
    }

    // ---- the runner ----------------------------------------------------------------------

    private static final String PACKAGE = """
            {"rules":{"CDISC-XX0001":{"Core":{"Id":"CDISC-XX0001","Status":"Published",
            "Version":"1"},"Executability":"Fully Executable",
            "Scope":{"Domains":{"Include":["DM"]}},
            "Bindings":[{"name":"$month_names",
            "expression":"collected_date_convention(\\"month_names\\")"}],
            "Check":{"expression":"not empty($month_names) and not empty(BRTHMO) and not is_valid_date(date_from_parts(\\"\\", BRTHMO, \\"\\"))"},
            "Outcome":{"Message":"not a month","Output_Variables":["BRTHMO"]}}}}
            """;

    private static final StoreAvailability NO_STORE = StoreAvailability.unavailable("no store",
            "no CDISC metadata store in this test", false);

    private static Rule rule() throws IOException
    {
        Rule rule = RulePackageLoader.loadFromString(PACKAGE).getRules().get("CDISC-XX0001");
        assertNotNull(rule);
        assertNull(rule.getLoadError(), rule.getLoadError());
        return rule;
    }


    private static ScenarioRunResult run(String aTest, String aDirectives) throws IOException
    {
        return ScenarioRunner.run(rule(),
                RuleTestCdt.parse(scenario(aTest + "\n" + aDirectives), "inline.cdt", null), null,
                new RunEnvironment(NO_STORE, null, null), null);
    }


    @Test
    @DisplayName("the declared convention reaches the engine: only the non-month fires")
    void aDeclaredScenarioIsJudged() throws IOException
    {
        ScenarioRunResult r = run("#test CDISC-XX0001 expect=violation domain=DM",
                "#collected-dates month-names=" + GERMAN + "\n#expectViolationCount 1");
        assertEquals(Outcome.PASS, r.outcome(), r.detail());
        assertNotNull(r.evaluation());
        assertEquals(1, r.evaluation().totalCount());
    }


    @Test
    @DisplayName("an undeclared scenario SKIPs the rule, naming what the run did not declare")
    void anUndeclaredScenarioSkips() throws IOException
    {
        ScenarioRunResult r = run("#test CDISC-XX0001 expect=skipped domain=DM",
                "#expect-skip-reason \"declares no local-language month names\"");
        assertEquals(Outcome.PASS, r.outcome(), r.detail());
        ScenarioRunResult wrong = run("#test CDISC-XX0001 expect=violation domain=DM", "");
        assertEquals(Outcome.FAIL, wrong.outcome(), "an undeclared run is never judged");
    }
}
