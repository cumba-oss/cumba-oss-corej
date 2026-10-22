package net.cumba.corej.ruletest.cdt.ruletest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.RuleExecutionResult;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.ruletest.cdt.CdtLoader;
import net.cumba.corej.ruletest.cdt.ruletest.RunEnvironment.StoreAvailability;
import net.cumba.corej.ruletest.cdt.ruletest.ScenarioRunner.EvalOutcome;
import net.cumba.corej.ruletest.cdt.ruletest.ScenarioRunner.Outcome;
import net.cumba.corej.ruletest.cdt.ruletest.ScenarioRunner.ScenarioRunResult;
import net.cumba.corej.ruletest.cdt.ruletest.ScenarioRunner.ScopeGate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link ScenarioRunner} paths {@code ScenarioRunnerTest} does not reach (CJ-2 ruletest): the
 * folding of a wildcard rule's concrete expansions, the text entry's happy path and its internal
 * failure (with the log record that carries the cause), a {@code #define-xml} sidecar that parses
 * and one that does not, and {@link ScenarioRunResult#passed()}.
 */
class ScenarioRunnerEdgesTest
{

    private static final StoreAvailability NO_STORE = StoreAvailability.unavailable("no store",
            "no CDISC metadata store in this test", false);

    private static final String AE_RULE = """
            {"rules":{"CDISC-XX0001":{"Core":{"Id":"CDISC-XX0001","Status":"Published",
            "Version":"1"},"Executability":"Fully Executable",
            "Scope":{"Domains":{"Include":["AE"]}},
            "Check":{"expression":"AESER == \\"Y\\""},
            "Outcome":{"Message":"a serious event"}}}}
            """;

    private static final String AE = """
            dataset AE
            col USUBJID type=Char
            col AESER type=Char
            ---
            01 | Y
            02 | N
            ---
            """;

    private static Rule load(String aPackage, String aId) throws IOException
    {
        Rule rule = RulePackageLoader.loadFromString(aPackage).getRules().get(aId);
        assertNotNull(rule);
        assertNull(rule.getLoadError(), rule.getLoadError());
        return rule;
    }


    /** {@code abs(TRTxxP) > 1}, expanded over every {@code TRTxxP} column of ADSL. */
    private static Rule wildcardRule() throws IOException
    {
        return load("""
                {"rules":{"CDISC-XX0002":{"Core":{"Id":"CDISC-XX0002","Status":"Published",
                "Version":"1"},"Executability":"Fully Executable","Sensitivity":"Record",
                "Scope":{"Domains":{"Include":["ADSL"]}},
                "wildcards":{"xx":{"min":1,"max":9}},
                "Check":{"expression":"abs(TRTxxP) > 1"},
                "Outcome":{"Message":"m"}}}}
                """, "CDISC-XX0002");
    }


    private static EvalOutcome evaluate(Rule aRule, String aDataset, List<RuleExecutionResult> aOut)
    {
        RuleTestScenario s = RuleTestCdt.parse(
                "#!RuleTest\n#test CDISC-XX0002 expect=violation domain=ADSL\n" + aDataset, "s.cdt",
                null);
        return ScenarioRunner.evaluate(aRule, s.primaryTable(), s.resolver(), "ADSL", null, null,
                null, null, null, Set.of(), null, aOut);
    }


    @Test
    void expansionsFoldIntoOneOutcome() throws IOException
    {
        // TRT01P is Char (abs() over it ERRORS); TRT02P / TRT03P are Num, one row violating each.
        List<RuleExecutionResult> results = new ArrayList<>();
        EvalOutcome o = evaluate(wildcardRule(), """
                dataset ADSL
                col USUBJID type=Char
                col TRT01P type=Char
                col TRT02P type=Num
                col TRT03P type=Num
                ---
                01 | A | 5 | 0
                02 | B | 0 | 7
                ---
                """, results);
        assertEquals(3, results.size(), "one engine run per expansion");
        assertTrue(o.violated());
        assertTrue(o.executed());
        assertTrue(o.errored(), "an errored expansion taints the set");
        // Every expansion's findings, in expansion order — the errored one's error carrier
        // included — and their summed count.
        assertEquals(results.stream().flatMap(r -> r.getViolations().stream()).toList(),
                o.violations());
        assertEquals(List.of("5", "7"), o.violations().stream().skip(1)
                .flatMap(v -> v.getValues().values().stream()).toList());
        assertEquals(results.stream().mapToLong(RuleExecutionResult::getViolationCount).sum(),
                o.totalCount());
        assertTrue(o.totalCount() >= 2, "both executed expansions count");
        assertFalse(o.truncated());
        assertNull(o.notExecutedReason());
    }


    @Test
    void anExpansionSetThatNeverExecutesIsExplainedByItsFirstFailure() throws IOException
    {
        List<RuleExecutionResult> results = new ArrayList<>();
        EvalOutcome o = evaluate(wildcardRule(), """
                dataset ADSL
                col USUBJID type=Char
                col TRT01P type=Char
                col TRT02P type=Char
                ---
                01 | A | B
                ---
                """, results);
        assertEquals(2, results.size());
        assertTrue(results.stream().allMatch(RuleExecutionResult::isError));
        assertFalse(o.executed());
        assertTrue(o.errored());
        // An errored run carries its error as a finding; the fold keeps the engine's words.
        assertEquals(results.stream().anyMatch(RuleExecutionResult::hasViolations), o.violated());
        assertEquals(results.stream().flatMap(r -> r.getViolations().stream()).toList(),
                o.violations());
        assertEquals(results.stream().mapToLong(RuleExecutionResult::getViolationCount).sum(),
                o.totalCount());
        RuleExecutionResult first = results.get(0);
        assertTrue(first.isError());
        assertEquals(first.getStatus() + ": " + first.getStatusMessage(), o.notExecutedReason());
    }


    @Test
    void runTextRunsAScenarioThatParses(@TempDir Path aDir) throws IOException
    {
        ScenarioRunResult r = ScenarioRunner.runText(load(AE_RULE, "CDISC-XX0001"),
                "#!RuleTest\n#test CDISC-XX0001 expect=violation domain=AE\n" + AE,
                aDir.resolve("s.cdt"), new RunEnvironment(NO_STORE, null, null), null);
        assertEquals(Outcome.PASS, r.outcome(), r.detail());
        assertTrue(r.passed());
        assertEquals(1L, r.evaluation().totalCount());
    }


    @Test
    void aRuntimeFailureWhileParsingTextIsInternalAndLogsItsCause(@TempDir Path aDir)
        throws IOException
    {
        Logger jul = Logger.getLogger(ScenarioRunner.class.getName());
        List<LogRecord> records = new ArrayList<>();
        Handler handler = new Handler()
        {

            @Override
            public void publish(LogRecord aRecord)
            {
                records.add(aRecord);
            }


            @Override
            public void flush()
            {
                // nothing buffered
            }


            @Override
            public void close()
            {
                // nothing held
            }
        };
        jul.addHandler(handler);
        ScenarioRunResult r;
        try
        {
            // Directives only: the empty dataset region is a CdtParseException (a runtime
            // exception, not a RuleTestCdtException), which the text entry must not let escape.
            r = ScenarioRunner.runText(load(AE_RULE, "CDISC-XX0001"),
                    "#!RuleTest\n#test CDISC-XX0001 expect=violation domain=AE\n",
                    aDir.resolve("s.cdt"), new RunEnvironment(NO_STORE, null, null), null);
        }
        finally
        {
            jul.removeHandler(handler);
        }
        assertEquals(Outcome.FAIL, r.outcome());
        assertFalse(r.passed());
        assertEquals("INTERNAL", r.code());
        assertEquals("the scenario s.cdt could not be run: an internal error (CdtParseException)"
                + " — the host's log has the cause", r.detail());
        assertEquals(1, records.size(), records.toString());
        LogRecord record = records.get(0);
        assertEquals(Level.WARNING, record.getLevel());
        assertEquals("scenario s.cdt could not be run", record.getMessage());
        assertInstanceOf(CdtLoader.CdtParseException.class, record.getThrown());
    }


    @Test
    void aDefineXmlSidecarThatParsesBecomesTheDefineProvider(@TempDir Path aDir) throws IOException
    {
        Path dir = Files.createDirectories(aDir.resolve("suites").resolve("fam"));
        try (InputStream in = ScenarioRunnerEdgesTest.class.getResourceAsStream(
                "/net/cumba/corej/ruletest/ctselection_fixtures/define-21-sdtm-2024-09-27.xml"))
        {
            assertNotNull(in);
            Files.copy(in, dir.resolve("define.xml"));
        }
        ScenarioRunResult r = ScenarioRunner.runText(load(AE_RULE, "CDISC-XX0001"),
                "#!RuleTest\n#test CDISC-XX0001 expect=violation domain=AE\n#define-xml define.xml\n"
                        + AE,
                dir.resolve("s.cdt"), new RunEnvironment(NO_STORE, null,
                        SidecarResolver.rootedAt(aDir.resolve("suites"))),
                null);
        assertEquals(Outcome.PASS, r.outcome(), r.code() + " " + r.detail());
    }


    @Test
    void aDefineXmlSidecarThatDoesNotParseIsNamedWithTheParsersWords(@TempDir Path aDir)
        throws IOException
    {
        Path dir = Files.createDirectories(aDir.resolve("suites").resolve("fam"));
        Files.writeString(dir.resolve("define.xml"), "this is not XML", StandardCharsets.UTF_8);
        ScenarioRunResult r = ScenarioRunner.runText(load(AE_RULE, "CDISC-XX0001"),
                "#!RuleTest\n#test CDISC-XX0001 expect=violation domain=AE\n#define-xml define.xml\n"
                        + AE,
                dir.resolve("s.cdt"), new RunEnvironment(NO_STORE, null,
                        SidecarResolver.rootedAt(aDir.resolve("suites"))),
                null);
        assertEquals("SIDECAR", r.code());
        String head = "could not parse #define-xml sidecar define.xml: ";
        assertTrue(r.detail().startsWith(head), r.detail());
        String reason = r.detail().substring(head.length());
        assertTrue(reason.contains(" "), "the parser's message, not a bare class name: " + reason);
    }


    @Test
    void anUnresolvableDefineXmlSidecarIsReportedInItsOwnWords(@TempDir Path aDir)
        throws IOException
    {
        ScenarioRunResult r = ScenarioRunner.runText(load(AE_RULE, "CDISC-XX0001"),
                "#!RuleTest\n#test CDISC-XX0001 expect=violation domain=AE\n#define-xml define.xml\n"
                        + AE,
                aDir.resolve("s.cdt"), new RunEnvironment(NO_STORE, null, null), null);
        assertEquals("SIDECAR", r.code());
        assertEquals("#define-xml define.xml cannot be resolved: the scenario has no file or no"
                + " sidecar tree", r.detail());
    }


    @Test
    void aDictionaryScenarioRunsAgainstTheBundleInTheRunsDirectory(@TempDir Path aDir)
        throws IOException
    {
        Path bundle = Files.createDirectories(aDir.resolve("dictionaries"));
        Files.writeString(bundle.resolve("meddra.json"),
                "{\"type\":\"meddra\",\"levels\":{\"PT\":{\"HEADACHE\":\"Headache\"}}}",
                StandardCharsets.UTF_8);
        Rule rule = load("""
                {"rules":{"CDISC-XX0003":{"Core":{"Id":"CDISC-XX0003","Status":"Published",
                "Version":"1"},"Executability":"Fully Executable",
                "Scope":{"Domains":{"Include":["AE"]}},
                "Check":{"expression":"not valid_external_dictionary_value(AEDECOD,\
                 external_dictionary_type=\\"meddra\\", dictionary_term_type=\\"PT\\")"},
                "Outcome":{"Message":"not a MedDRA PT"}}}}
                """, "CDISC-XX0003");
        ScenarioRunResult r = ScenarioRunner.runText(rule, """
                #!RuleTest
                #test CDISC-XX0003 expect=violation domain=AE
                #dictionaries dummy
                #expectViolationAt row=2
                dataset AE
                col USUBJID type=Char
                col AEDECOD type=Char
                ---
                01 | Headache
                02 | Nope
                ---
                """, aDir.resolve("s.cdt"), new RunEnvironment(NO_STORE, bundle, null), null);
        assertEquals(Outcome.PASS, r.outcome(), r.code() + " " + r.detail());
        assertEquals(1L, r.evaluation().totalCount());
    }


    @Test
    void passedIsThePassOutcomeOnly()
    {
        assertTrue(new ScenarioRunResult(Outcome.PASS, "OK", "", ScopeGate.IN, null, List.of(),
                null, null, null).passed());
        for (Outcome other : Outcome.values())
        {
            if (other != Outcome.PASS)
            {
                assertFalse(new ScenarioRunResult(other, "X", "", ScopeGate.IN, null, List.of(),
                        null, null, null).passed(), other.toString());
            }
        }
    }
}
