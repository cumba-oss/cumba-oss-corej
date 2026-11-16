package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.model.CheckConditionExpression;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.report.Severity;
import net.cumba.datatable.testkit.LoggerCapture;
import org.junit.jupiter.api.Test;

/**
 * Edge pins of {@link RuleRunner} the mutation run found unasserted: each test names the arm it
 * pins and the observable outcome a broken arm changes.
 */
class RuleRunnerEdgesTest
{

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final ObjectMapper YAML = new ObjectMapper(new YAMLFactory());

    private static final String CT_CALL = "get_codelist_attributes(TSVCDREF, TSVCDVER,"
            + " ct_attribute=\"Term CCODE\")";

    /** Loads one rule from its authored parts; {@code aBindings} are name/expression pairs. */
    static Rule rule(String aId, String aCheck, List<String> aOutputs, String... aBindings)
    {
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("Core", Map.of("Id", aId));
        List<Map<String, String>> declared = new ArrayList<>();
        for (int i = 0; i < aBindings.length; i += 2)
        {
            declared.add(Map.of("name", aBindings[i], "expression", aBindings[i + 1]));
        }
        if (!declared.isEmpty())
        {
            rule.put("Bindings", declared);
        }
        rule.put("Check", Map.of("expression", aCheck));
        rule.put("Outcome", Map.of("Message", "m", "Output_Variables", aOutputs));
        try
        {
            String json = MAPPER.writeValueAsString(Map.of("rules", Map.of("x", rule)));
            Rule loaded = Objects
                    .requireNonNull(RulePackageLoader.loadFromString(json).getRules().get("x"));
            assertNull(loaded.getLoadError(), loaded.getLoadError());
            return loaded;
        }
        catch (java.io.IOException e)
        {
            throw new IllegalArgumentException(e);
        }
    }


    private static IDataTable ts(String aTarget)
    {
        return RealTables.of("TS").str("TSVCDREF", aTarget).str("TSVCDVER", "2024-09-27")
                .str("TSVALCD", "C1").build();
    }


    /**
     * The eager "answered but unusable" arm forces every binding with a provider need BEFORE any
     * row is read: a Library answer with nothing usable SKIPs the rule even when the Check never
     * reads the binding and fires on no row (the binding is only reported). Without the forcing the
     * verdict would depend on whether some row reached a read of the binding, and the rule would
     * report EXECUTED with no finding.
     */
    @Test
    void anUnusableBindingSkipsEvenWhenNoRowReadsIt()
    {
        Rule rule = rule("EDGE-EAGER", "TSVALCD == \"NOPE\"", List.of("TSVALCD", "$V"), "$V",
                CT_CALL);
        RuleExecutionResult result = RuleRunnerCalls.execute(rule, ts("CDISC"), _ -> null, null,
                new EmptyAttributes());
        assertEquals(RuleExecutionStatus.SKIPPED, result.getStatus(), result.getStatusMessage());
        assertTrue(result.getViolations().isEmpty());
        RuleExecutionResult control = RuleRunnerCalls.execute(rule, ts("CDISC"), _ -> null, null,
                new AnsweringAttributes(List.of("C9")));
        assertEquals(RuleExecutionStatus.EXECUTED, control.getStatus(),
                "control: a usable answer runs the rule: " + control.getStatusMessage());
        assertEquals(0, control.getViolationCount());
    }


    /**
     * A FALSE Precondition WITHOUT the loader's {@code library_available()} term is the plain
     * "precondition not met" SKIP — even on a run with no Library, which must not be reported as
     * the Library gate's "no Library access" (only a Precondition carrying that term is the gate).
     */
    @Test
    void aFalsePreconditionWithoutTheLibraryGateIsPreconditionNotMet()
    {
        Rule rule = rule("EDGE-PRE", "TSVALCD == \"C1\"", List.of("TSVALCD"));
        Expr no = CheckExpressionParser.parse("record_count() > 100");
        rule.setPrecondition(new CheckConditionExpression(no, "record_count() > 100"));
        rule.setPreconditionExpr(no);
        RuleExecutionResult result = RuleRunnerCalls.execute(rule, ts("CDISC"));
        assertEquals(RuleExecutionStatus.SKIPPED, result.getStatus(), result.getStatusMessage());
        assertEquals("Rule skipped — precondition not met", result.getStatusMessage());
        assertNull(result.getProviderSkipCause(), "no provider decided the SKIP");
    }


    /**
     * review B MED-2: a Library SKIP on a run whose Library could not be consulted names the store
     * as the cause, whatever cause the function itself gave — here the function blames the input
     * (no row names a CT package: {@code INPUT_UNRESOLVED}), but the run's Library was degraded and
     * answered only through the opted-in Define-XML fallback.
     */
    @Test
    void aDegradedLibrarysSkipBlamesTheStoreWhateverTheFunctionSaid()
    {
        Rule rule = rule("EDGE-STORE", "TSVALCD not in $V", List.of("TSVALCD"), "$V", CT_CALL);
        IDataTable blank = RealTables.of("TS").str("TSVCDREF", "").str("TSVCDVER", "")
                .str("TSVALCD", "C1").build();
        String key = LibraryAnswerability.DEGRADED_DEFINE_FALLBACK_PROPERTY;
        String before = System.getProperty(key);
        System.setProperty(key, "true");
        try
        {
            RuleExecutionResult degraded = RuleRunnerCalls.execute(rule, blank, _ -> null, null,
                    new DegradedWithDefineFallback());
            assertEquals(RuleExecutionStatus.SKIPPED, degraded.getStatus(),
                    degraded.getStatusMessage());
            assertEquals(ProviderSkipCause.STORE_UNSERVABLE, degraded.getProviderSkipCause(),
                    degraded.getStatusMessage());
            RuleExecutionResult healthy = RuleRunnerCalls.execute(rule, blank, _ -> null, null,
                    new AnsweringAttributes(List.of("C9")));
            assertEquals(RuleExecutionStatus.SKIPPED, healthy.getStatus(),
                    healthy.getStatusMessage());
            assertEquals(ProviderSkipCause.INPUT_UNRESOLVED, healthy.getProviderSkipCause(),
                    "control: a healthy Library keeps the function's own cause");
        }
        finally
        {
            if (before == null)
            {
                System.clearProperty(key);
            }
            else
            {
                System.setProperty(key, before);
            }
        }
    }


    /**
     * A multi-level rule with no {@code Output_Variables} projects the Fix #15 inference over EVERY
     * level's condition: a finding of the weaker level reports the column only that level reads.
     */
    @Test
    void aLevelledRuleInfersItsOutputVariablesFromEveryLevel() throws Exception
    {
        Rule rule = YAML.readValue("""
                Core:
                  Id: "EDGE-LEVELS"
                Sensitivity: "Record"
                Check:
                  ERROR:
                    expression: >-
                      A == "a"
                  INFO:
                    expression: >-
                      B == "y"
                Outcome:
                  Message: "m"
                """, Rule.class);
        RulePackageLoader.installNativeExpr(rule);
        assertNull(rule.getLoadError(), rule.getLoadError());
        // the derivation answers nothing for this rule: the Fix #15 inference decides
        rule.setEffectiveOutputVariables(List.of());
        IDataTable ae = RealTables.of("AE").str("A", "a", "b").str("B", "x", "y").build();
        RuleExecutionResult result = RuleRunnerCalls.execute(rule, ae, _ -> null, "AE", null, null,
                null, Integer.MAX_VALUE, null, null, null, java.util.Set.of(), java.util.Set.of(),
                Severity.INFO);
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        assertEquals(2, result.getViolations().size(), result.getViolations()::toString);
        for (Violation v : result.getViolations())
        {
            assertEquals(java.util.Set.of("A", "B"), v.getValues().keySet(),
                    "every finding projects both levels' columns: " + v);
        }
    }


    /**
     * The level instrument's SINGLE-VALUE line (EL2, row 16): emitted once when the full Check fold
     * decided where the fold without the single-value arm did not (B holds "X" on every row), and
     * never when both folds agree — a varying column (both UNKNOWN) or an absent one (both decide).
     */
    @Test
    void theSingleValueFoldIsObservedExactlyWhenOnlyTheSingleValueArmDecided()
    {
        IDataTable ae = RealTables.of("AE").str("USUBJID", "01", "02").str("B", "X", "X")
                .str("C", "x", "y").build();
        LevelInstrument.setFoldObserver(_ ->
        {
            // only activates the instrument
        });
        try (LoggerCapture log = LoggerCapture.attach(LevelInstrument.class.getName()))
        {
            RuleExecutionResult single = RuleRunnerCalls.execute(
                    rule("EDGE-SV", "B == \"Y\"", List.of("USUBJID")), ae, _ -> null, "AE");
            assertEquals(0, single.getViolationCount(), "B is never Y");
            assertEquals(List.of("level-single-value rule=EDGE-SV dataset=AE verdict=FALSE"),
                    singleValueLines(log));
            log.clear();
            RuleRunnerCalls.execute(rule("EDGE-SV2", "C == \"y\"", List.of("USUBJID")), ae,
                    _ -> null, "AE");
            RuleRunnerCalls.execute(rule("EDGE-SV3", "NOSUCH == \"y\"", List.of("USUBJID")), ae,
                    _ -> null, "AE");
            assertEquals(List.of(), singleValueLines(log),
                    "a varying column and an absent one: both folds agree");
        }
        finally
        {
            LevelInstrument.setFoldObserver(null);
        }
    }


    private static List<String> singleValueLines(LoggerCapture aLog)
    {
        return aLog.records().stream().filter(r -> "{0}".equals(r.getMessage()))
                .map(r -> String.valueOf(r.getParameters()[0]))
                .filter(line -> line.startsWith("level-single-value")).toList();
    }


    /**
     * The present-but-empty COLLAPSE never applies to a zero-row dataset (C5): an opted-in rule
     * ({@code Message_Folded}) over an empty dataset is EXECUTED with no finding under its per-row
     * message, never the folded one.
     */
    @Test
    void aZeroRowDatasetNeverCollapses() throws Exception
    {
        Rule rule = YAML.readValue("""
                Core:
                  Id: "EDGE-C5"
                Sensitivity: "Record"
                Check:
                  expression: >-
                    empty(A) and B == "x"
                Outcome:
                  Message: "per-row message"
                  Message_Folded: "A is not populated in this dataset"
                  Output_Variables: ["B"]
                """, Rule.class);
        RulePackageLoader.installNativeExpr(rule);
        assertNull(rule.getLoadError(), rule.getLoadError());
        IDataTable empty = RealTables.of("AE").str("A").str("B").build();
        RuleExecutionResult result = RuleRunnerCalls.execute(rule, empty, _ -> null, "AE");
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        assertEquals(0, result.getViolationCount());
        assertEquals("per-row message", result.getMessage());
        IDataTable emptyWithoutA = RealTables.of("AE").str("B").build();
        RuleExecutionResult absent = RuleRunnerCalls.execute(rule, emptyWithoutA, _ -> null, "AE");
        assertEquals(0, absent.getViolationCount());
        assertEquals("per-row message", absent.getMessage(),
                "an ABSENT trigger column does not collapse a zero-row dataset either");
        IDataTable blankA = RealTables.of("AE").str("A", "", "").str("B", "x", "x").build();
        assertEquals("A is not populated in this dataset",
                RuleRunnerCalls.execute(rule, blankA, _ -> null, "AE").getMessage(),
                "control: with rows the blank A collapses");
    }


    /**
     * A view of the primary's supplemental dataset that serves NO qualifier (an empty SUPPAE)
     * merged nothing the rule reads: the rule's findings carry no merge.
     */
    @Test
    void anEmptySuppDatasetIsNoMergeOfTheRule()
    {
        IDataTable ae = keyDropAe();
        IDataTable emptySupp = RealTables.of("SUPPAE").str("STUDYID").str("RDOMAIN").str("USUBJID")
                .str("IDVAR").str("IDVARVAL").str("QNAM").str("QVAL").build();
        RuleExecutionResult result = RuleRunnerCalls.execute(
                rule("EDGE-SUPP", "AETERM == \"X\"", List.of("AETERM")), ae,
                RealTables.inventoryOf(ae, emptySupp));
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        assertEquals(1, result.getViolationCount());
        assertNull(result.getMerge(), "no qualifier was served, so nothing was merged");
        assertNull(result.getPartnerRows());
    }

    // ------------------------------------------------------------------ REG-Q3 key-drop timing


    /**
     * An AE rule keyed to SV on {@code [USUBJID, VISITNUM]} — VISITNUM is SV's alone, so the join
     * drops it with one WARNING — ungated (its {@code All_Or_None} removed after load, as
     * {@code JoinKeyDropWarningTest} does), with an optional SV {@code Filter} and bindings.
     */
    static Rule keyDropRule(String aCheck, String aFilter, String... aBindings)
    {
        StringBuilder bindings = new StringBuilder();
        for (int i = 0; i < aBindings.length; i += 2)
        {
            bindings.append(i == 0 ? "\"Bindings\":[" : ",").append("{\"name\":\"")
                    .append(aBindings[i]).append("\",\"expression\":")
                    .append(quote(aBindings[i + 1])).append('}');
        }
        if (bindings.length() > 0)
        {
            bindings.append("],");
        }
        String json = "{\"rules\":{\"T\":{\"Core\":{\"Id\":\"T-KD\"},\"Sensitivity\":\"Record\","
                + bindings + "\"Requirements\":{\"Variables\":{\"All\":[\"USUBJID\"],"
                + "\"All_Or_None\":[[\"USUBJID\",\"SV.USUBJID\"],[\"VISITNUM\",\"SV.VISITNUM\"]]}},"
                + "\"Match_Datasets\":[{\"Name\":\"SV\",\"Keys\":[\"USUBJID\",\"VISITNUM\"],"
                + "\"Join_Type\":\"left\""
                + (aFilter == null ? "" : ",\"Filter\":" + quote(aFilter))
                + "}],\"Check\":{\"expression\":" + quote(aCheck) + "},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}}}}";
        try
        {
            Rule rule = RulePackageLoader.loadFromString(json).getRules().get("T");
            assertNull(rule.getLoadError(), rule.getLoadError());
            rule.setRequirements(null);
            return rule;
        }
        catch (java.io.IOException e)
        {
            throw new IllegalArgumentException(e);
        }
    }


    private static String quote(String aText)
    {
        try
        {
            return MAPPER.writeValueAsString(aText);
        }
        catch (com.fasterxml.jackson.core.JsonProcessingException e)
        {
            throw new IllegalArgumentException(e);
        }
    }


    /** AE P1 record AESEQ 1, with the CT columns a Library call reads. */
    static IDataTable keyDropAe()
    {
        return RealTables.of("AE").str("STUDYID", "S1").str("DOMAIN", "AE").str("USUBJID", "P1")
                .lng("AESEQ", 1L).str("AETERM", "X").str("TSVCDREF", "CDISC")
                .str("TSVCDVER", "2024-09-27").str("TSVALCD", "C1").build();
    }


    /** SUPPAE qualifying AE P1 / AESEQ 1 with AETRTEM twice: the qualifier is a MERGE_ERROR. */
    private static IDataTable conflictingSuppae()
    {
        return RealTables.of("SUPPAE").str("STUDYID", "S1", "S1").str("RDOMAIN", "AE", "AE")
                .str("USUBJID", "P1", "P1").str("IDVAR", "AESEQ", "AESEQ").str("IDVARVAL", "1", "1")
                .str("QNAM", "AETRTEM", "AETRTEM").str("QVAL", "Y", "N").build();
    }


    static IDataTable sv()
    {
        return RealTables.of("SV").str("USUBJID", "P1").lng("VISITNUM", 1L)
                .str("SVSTDTC", "2024-01-01").build();
    }

    private static final String DROP_WARNING = "[T-KD] Match_Datasets SV: "
            + net.cumba.datatable.merge.KeyDropWarning.format("SV", "VISITNUM", "SV");

    /** One execution and the RuleRunner WARNING lines it logged. */
    private record Logged(RuleExecutionResult result, List<String> warnings)
    {
    }

    private static Logged runLogged(Rule aRule, MetadataProvider aLibrary, IDataTable... aOthers)
    {
        IDataTable ae = keyDropAe();
        IDataTable[] all = new IDataTable[aOthers.length + 1];
        all[0] = ae;
        System.arraycopy(aOthers, 0, all, 1, aOthers.length);
        List<RuleExecutionResult> out = new ArrayList<>();
        List<String> lines = JoinKeyDropWarningTest.warnings(RuleRunner.class, () -> out.add(
                RuleRunnerCalls.execute(aRule, ae, RealTables.inventoryOf(all), null, aLibrary)));
        return new Logged(out.get(0),
                lines.stream().filter(l -> l.contains("Match_Datasets SV")).toList());
    }


    /** The control: an evaluated rule logs the drop exactly once. */
    @Test
    void anEvaluatedRuleLogsTheKeyDropOnce()
    {
        Logged run = runLogged(keyDropRule("AETERM == \"X\"", null), null, sv());
        assertEquals(RuleExecutionStatus.EXECUTED, run.result().getStatus(),
                run.result().getStatusMessage());
        assertEquals(List.of(DROP_WARNING), run.warnings());
    }


    /**
     * C59: a Stage-B bind ERROR (an undeclared Filter column SV lacks — FILTER_UNRESOLVABLE) is an
     * ERROR, not a skip, so the drop is logged.
     */
    @Test
    void aStageBErrorLogsTheKeyDrop()
    {
        Logged run = runLogged(keyDropRule("AETERM == \"X\"", "SVXX == \"a\""), null, sv());
        assertEquals(RuleExecutionStatus.ERROR, run.result().getStatus(),
                run.result().getStatusMessage());
        assertTrue(run.result().getStatusMessage().startsWith("stage B: "),
                run.result().getStatusMessage());
        assertEquals(List.of(DROP_WARNING), run.warnings());
    }


    /**
     * OD-7 / MET #15: a rule reading a MERGE_ERROR qualifier ERRORs at the merge-error gate — an
     * ERROR, so the drop is logged.
     */
    @Test
    void aMergeErrorGateErrorLogsTheKeyDrop()
    {
        Logged run = runLogged(keyDropRule("AETRTEM == \"Y\"", null), null, sv(),
                conflictingSuppae());
        assertEquals(RuleExecutionStatus.ERROR, run.result().getStatus(),
                run.result().getStatusMessage());
        assertEquals(List.of(DROP_WARNING), run.warnings());
    }


    /**
     * An evaluation error raised once the rule began to evaluate (a dynamic {@code colref} read of
     * the MERGE_ERROR qualifier) logs the drop exactly ONCE: the list is emptied after its first
     * logging, so the error path does not log it again.
     */
    @Test
    void anErrorAfterEvaluationBeganLogsTheKeyDropOnlyOnce()
    {
        Logged run = runLogged(keyDropRule("colref(\"AETRTEM\") == \"Y\"", null), null, sv(),
                conflictingSuppae());
        assertEquals(RuleExecutionStatus.ERROR, run.result().getStatus(),
                run.result().getStatusMessage());
        assertEquals(List.of(DROP_WARNING), run.warnings());
    }


    /**
     * An error raised BEFORE the rule's evaluation logged the drops (the eager binding arm forcing
     * a Library binding whose provider fails outright) still logs them on its way out: the rule
     * ends in an error, never in a skip.
     */
    @Test
    void anErrorOfTheEagerBindingArmLogsTheKeyDrop()
    {
        Rule rule = keyDropRule("TSVALCD not in $V", null, "$V", CT_CALL);
        IDataTable ae = keyDropAe();
        List<String> lines = JoinKeyDropWarningTest.warnings(RuleRunner.class,
                () -> assertEquals("the Library failed",
                        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                                () -> RuleRunnerCalls.execute(rule, ae,
                                        RealTables.inventoryOf(ae, sv()), null,
                                        new FailingAttributes()))
                                .getMessage()));
        assertEquals(List.of(DROP_WARNING),
                lines.stream().filter(l -> l.contains("Match_Datasets SV")).toList());
    }

    /** A Library whose codelist-attribute read fails outright (not an unusable answer). */
    private static final class FailingAttributes extends BaseProvider
    {

        @Override
        public List<String> getCodelistAttribute(String aCtPackageId, String aCtAttribute)
        {
            throw new IllegalStateException("the Library failed");
        }
    }


    /** A Library whose codelist-attribute answer is empty — nothing usable. */
    private static class EmptyAttributes extends BaseProvider
    {

        @Override
        public List<String> getCodelistAttribute(String aCtPackageId, String aCtAttribute)
        {
            return List.of();
        }
    }


    /** A Library answering a fixed attribute list for every package. */
    private static final class AnsweringAttributes extends BaseProvider
    {

        private final List<String> answer;

        AnsweringAttributes(List<String> aAnswer)
        {
            answer = aAnswer;
        }


        @Override
        public List<String> getCodelistAttribute(String aCtPackageId, String aCtAttribute)
        {
            return answer;
        }
    }


    /** A degraded Library (not consulted) that a Define-XML 2.1 fallback may stand in for. */
    private static final class DegradedWithDefineFallback extends EmptyAttributes
    {

        @Override
        public boolean isLibraryUnavailable()
        {
            return true;
        }


        @Override
        public String getDefineVersion()
        {
            return "2.1.0";
        }
    }


    /** Empty implementations of the interface's abstract methods; tests override what they need. */
    abstract static class BaseProvider implements MetadataProvider
    {

        @Override
        public List<String> getRequiredVariables(String aDomain)
        {
            return List.of();
        }


        @Override
        public List<String> getExpectedVariables(String aDomain)
        {
            return List.of();
        }


        @Override
        public List<String> getColumnOrder(String aDomain)
        {
            return List.of();
        }


        @Override
        public boolean isDomainCustom(String aDomain)
        {
            return false;
        }


        @Override
        public List<String> getCodelistTerms(String aCodelistCode)
        {
            return List.of();
        }


        @Override
        public Map<String, String> getVariableMetadata(String aDomain, String aVariable)
        {
            return Map.of();
        }


        @Override
        public List<Map<String, String>> getDomainVariables(String aDomain)
        {
            return List.of();
        }


        @Override
        public Map<String, String> getDatasetMetadata(String aDomain)
        {
            return Map.of();
        }


        @Override
        public Optional<Boolean> isCodelistExtensible(String aCodelistName)
        {
            return Optional.of(false);
        }


        @Override
        public String getStandard()
        {
            return "sdtmig";
        }
    }
}
