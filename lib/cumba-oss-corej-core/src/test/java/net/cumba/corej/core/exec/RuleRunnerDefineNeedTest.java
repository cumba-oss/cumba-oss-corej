package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import net.cumba.cdisc.define.DefineXmlParser;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.metadata.DefineXmlMetadataProvider;
import net.cumba.corej.core.metadata.OdmDefineXMLProvider;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.report.Severity;
import net.cumba.datatable.testkit.MockTable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-bugfix-engine-leftovers} EB4 (G-30) + EB5 (1), owner ruling EB-Q1 (c), 2026-10-24:
 * with no Define-XML a rule SKIPs by its provider NEED — an unguarded Define read skips it, a read
 * behind {@code define_available()} runs its no-Define arm — on the row, per-variable, broadcast
 * and per-(variable, row) paths alike, with one skip text, and the pre-run forecast lists exactly
 * the rules the run skips.
 *
 * <p>
 * Until EB4: the row path ran an unguarded {@code var_*("DEFINE")} reader against nothing, the
 * metadata paths SKIPPED a guarded rule (its no-Define arm never ran), the binding / operand / path
 * arms spoke three texts, and the forecast named every reader as skipped.
 * </p>
 */
class RuleRunnerDefineNeedTest
{

    /** AE: AESER Q (outside NY), U (unverifiable without a Define), Y. */
    private static IDataTable ae()
    {
        return MockTable.of().name("AE").col("STUDYID", "S1", "S1", "S1")
                .col("DOMAIN", "AE", "AE", "AE").col("USUBJID", "01", "02", "03")
                .col("AESEQ", "1", "2", "3").col("AESER", "Q", "U", "Y")
                .col("AETERM", "X", "HEADACHE", "NAUSEA").build();
    }


    private static Rule rule(String id, String members) throws IOException
    {
        Rule rule = RulePackageLoader
                .loadFromString("{\"rules\":{\"" + id + "\":{\"Core\":{" + "\"Id\":\"" + id
                        + "\"},\"Scope\":{\"Domains\":{\"Include\":[\"AE\"]}}," + members + "}}}")
                .getRules().get(id);
        assertNotNull(rule);
        assertNull(rule.getLoadError(), id + ": " + rule.getLoadError());
        return rule;
    }


    private static Rule check(String id, String expression) throws IOException
    {
        return rule(id, "\"Check\":{\"expression\":\"" + expression.replace("\"", "\\\"")
                + "\"},\"Outcome\":{\"Message\":\"m\"}");
    }


    private static RuleExecutionResult run(Rule rule, @Nullable MetadataProvider define,
            DefinePresence presence)
    {
        return RuleRunner.execute(rule, ae(), _ -> null, "AE", null, null, define,
                Integer.MAX_VALUE, null, null, null, presence, Set.of(), Set.of(),
                EngineLimits.DEFAULT_SEVERITY_THRESHOLD);
    }


    private static RuleExecutionResult noDefine(Rule rule)
    {
        return run(rule, null, DefinePresence.ABSENT);
    }


    private static MetadataProvider define() throws IOException
    {
        try (InputStream in = RuleRunnerDefineNeedTest.class
                .getResourceAsStream("/define/define-split-member-domain.xml"))
        {
            return new DefineXmlMetadataProvider(
                    new OdmDefineXMLProvider(new DefineXmlParser().parse(in)), null);
        }
    }


    private static void assertNoDefineSkip(RuleExecutionResult result, String why)
    {
        assertEquals(RuleExecutionStatus.SKIPPED, result.getStatus(), why);
        assertEquals(DefineNeed.SKIP_MESSAGE, result.getStatusMessage(), why + " — the one text");
    }


    private static void assertRuns(RuleExecutionResult result, String why)
    {
        assertNotEquals(RuleExecutionStatus.SKIPPED, result.getStatus(),
                why + ": " + result.getStatusMessage());
        assertNotEquals(RuleExecutionStatus.ERROR, result.getStatus(),
                why + ": " + result.getStatusMessage());
    }

    // ---- the CG0387 pair: both arms stay live without a Define (catalog Q1 (e) / Q21 (c)) -----


    /** {@code CDISC-CG0387}'s two levels, as shipped. */
    private static Rule cg0387() throws IOException
    {
        return rule("CG0387-SHAPE",
                """
                        "Check": {
                          "ERROR": { "expression": "not empty(AESER) and (AESER not in [\\"Y\\", \\"N\\", \\"U\\", \\"NA\\"] or define_available() and var_has_codelist(\\"AESER\\", \\"DEFINE\\") == true and AESER not in var_codelist_coded_values(\\"AESER\\", \\"DEFINE\\"))" },
                          "WARNING": { "expression": "not empty(AESER) and AESER in [\\"U\\", \\"NA\\"] and (not define_available() or var_has_codelist(\\"AESER\\", \\"DEFINE\\") != true)", "Message": "unverifiable" }
                        },
                        "Outcome": { "Message": "outside (NY)" }
                        """);
    }


    @Test
    void theCg0387PairKeepsItsErrorAndWarningArmsWithoutADefine() throws IOException
    {
        RuleExecutionResult result = noDefine(cg0387());
        assertRuns(result, "every Define read sits behind define_available()");
        Map<Long, Severity> levels = new LinkedHashMap<>();
        for (Violation v : result.getViolations())
        {
            levels.put(v.getRow(), v.getLevel());
        }
        assertEquals(Map.of(0L, Severity.ERROR, 1L, Severity.WARNING), levels,
                "Q is outside (NY): ERROR; U is unverifiable without a Define: WARNING; Y passes");
        // a supplied Define that yielded no provider: define_available() is true, so the guarded
        // reads would answer nothing — the rule skips instead of half-running
        assertNoDefineSkip(run(cg0387(), null, DefinePresence.UNPARSEABLE),
                "supplied, unparseable, no fallback");
        assertRuns(run(cg0387(), define(), DefinePresence.PARSED), "with a Define it runs");
    }

    // ---- the four paths: a guarded rule runs its no-Define arm, an unguarded one skips
    // -----------


    @Test
    void theRowPathSkipsAnUnguardedAccessorRead() throws IOException
    {
        // COREJ-SDTM-0062's shape: ran against nothing until EB4 (the row gate saw bare operands)
        assertNoDefineSkip(
                noDefine(check("ROW-UNGUARDED",
                        "not empty(AESER) and AESER != \"Y\" and AESER not in"
                                + " var_codelist_coded_values(\"AESER\", \"DEFINE\")")),
                "row path, unguarded");
        // a read written BEFORE its guard is evaluated before it: unguarded
        assertNoDefineSkip(
                noDefine(check("ROW-AFTER",
                        "var_has_codelist(\"AESER\", \"DEFINE\") == true and define_available()")),
                "row path, guard after the read");
    }


    @Test
    void thePerVariablePathRunsAGuardedRulesNoDefineArm() throws IOException
    {
        Rule guarded = check("VAR-GUARDED", "define_available() and var_label(varname(),"
                + " \"DEFINE\") != var_label(varname(), \"DATA\") or not define_available() and"
                + " varname() == \"AESER\"");
        RuleExecutionResult result = noDefine(guarded);
        assertRuns(result, "per-variable, guarded: SKIPPED until EB4");
        assertEquals(1, result.getViolationCount(), "the no-Define arm fires for AESER");
        assertNoDefineSkip(
                noDefine(check("VAR-UNGUARDED",
                        "var_label(varname(), \"DEFINE\") != var_label(varname(), \"DATA\")")),
                "per-variable, unguarded");
    }


    @Test
    void theBroadcastPathRunsAGuardedRulesNoDefineArm() throws IOException
    {
        Rule guarded = check("DS-GUARDED", "define_available() and ds_label(\"DEFINE\") !="
                + " ds_label(\"DATA\") or not define_available() and ds_name(\"DATA\") == \"AE\"");
        RuleExecutionResult result = noDefine(guarded);
        assertRuns(result, "broadcast, guarded: SKIPPED until EB4");
        assertEquals(1, result.getViolationCount(), "the no-Define arm fires once for AE");
        assertNoDefineSkip(
                noDefine(check("DS-UNGUARDED", "ds_label(\"DEFINE\") != ds_label(\"DATA\")")),
                "broadcast, unguarded");
    }


    @Test
    void thePerVariableRowPathRunsAGuardedRulesNoDefineArm() throws IOException
    {
        Rule guarded = check("VR-GUARDED", "define_available() and value() not in"
                + " var_codelist_coded_values(varname(), \"DEFINE\") or not define_available()"
                + " and varname() == \"AESER\" and value() == \"Q\"");
        RuleExecutionResult result = noDefine(guarded);
        assertRuns(result, "per-(variable, row), guarded: SKIPPED until EB4");
        assertEquals(1, result.getViolationCount(), "the no-Define arm fires on AESER = Q");
        assertNoDefineSkip(
                noDefine(check("VR-UNGUARDED",
                        "value() not in var_codelist_coded_values(varname(), \"DEFINE\")")),
                "per-(variable, row), unguarded");
    }

    // ---- a registry function's DEFINE capability, in a binding ----------------------------------


    private static Rule namesBinding(String id, String expression) throws IOException
    {
        return rule(id,
                "\"Bindings\":[{\"name\":\"$names\",\"expression\":"
                        + "\"define_variable_names()\"}],\"Check\":{\"expression\":\""
                        + expression.replace("\"", "\\\"") + "\"},\"Outcome\":{\"Message\":\"m\"}");
    }


    @Test
    void aBindingsDefineCapabilityFollowsTheSameDecision() throws IOException
    {
        // unguarded: "(rule requires define_* operations)" until EB4, the one text now
        assertNoDefineSkip(noDefine(namesBinding("BIND-UNGUARDED", "AETERM not in $names")),
                "a registry DEFINE binding, unguarded");
        // guarded: the eager arm must not force it either — it would SKIP the guarded rule
        RuleExecutionResult guarded = noDefine(namesBinding("BIND-GUARDED",
                "define_available() and AETERM not in $names or not define_available() and"
                        + " AETERM == \"X\""));
        assertRuns(guarded, "a guarded registry binding is never forced without a Define");
        assertEquals(1, guarded.getViolationCount(), "the no-Define arm fires on AETERM = X");
    }


    @Test
    void anInlineDefineCallsAvailabilityGateHonoursTheGuard() throws IOException
    {
        // the loader gates an inline registry DEFINE call with available(<call>); behind the guard
        // the gate is `not define_available() or available(<call>)`, so the no-Define arm runs
        Rule guarded = check("INLINE-GUARDED", "define_available() and AETERM not in"
                + " define_variable_names() or not define_available() and AETERM == \"X\"");
        assertEquals("not define_available() or available(define_variable_names())",
                guarded.getInjectedPreconditionGates());
        RuleExecutionResult result = noDefine(guarded);
        assertRuns(result, "a guarded inline DEFINE call");
        assertEquals(1, result.getViolationCount(), "the no-Define arm fires on AETERM = X");
        Rule unguarded = check("INLINE-UNGUARDED", "AETERM not in define_variable_names()");
        assertEquals("available(define_variable_names())",
                unguarded.getInjectedPreconditionGates());
        assertNoDefineSkip(noDefine(unguarded), "an unguarded inline DEFINE call");
    }


    /**
     * CJ-2 CB3: the overload without a presence argument derives it from the define provider —
     * {@code ABSENT} with none, {@code PARSED} with one — and {@code define_available()} reads
     * exactly that, so the guard's no-Define arm fires only without a Define (a swapped derivation
     * inverts both verdicts).
     */
    @Test
    void theDerivingOverloadTakesThePresenceFromTheProvider() throws IOException
    {
        Rule rule = check("CB3-DERIVED", "not define_available() and AETERM == \"X\"");
        RuleExecutionResult none = RuleRunner.execute(rule, ae(), _ -> null, "AE", null, null, null,
                Integer.MAX_VALUE, null, null, null, Set.of(), Set.of(),
                EngineLimits.DEFAULT_SEVERITY_THRESHOLD);
        assertRuns(none, "no Define: the guarded arm runs");
        assertEquals(1, none.getViolationCount(), "no Define: ABSENT, the no-Define arm fires");
        RuleExecutionResult with = RuleRunner.execute(rule, ae(), _ -> null, "AE", null, null,
                define(), Integer.MAX_VALUE, null, null, null, Set.of(), Set.of(),
                EngineLimits.DEFAULT_SEVERITY_THRESHOLD);
        assertRuns(with, "with a Define");
        assertEquals(0, with.getViolationCount(), "with a Define: PARSED, define_available()");
    }

    // ---- the forecast IS the run ----------------------------------------------------------------


    @Test
    void theForecastListsExactlyTheRulesTheRunSkips() throws IOException
    {
        List<Rule> rules = new ArrayList<>(List.of(cg0387(),
                check("ROW-UNGUARDED",
                        "not empty(AESER) and AESER not in var_codelist_coded_values(\"AESER\","
                                + " \"DEFINE\")"),
                check("ROW-AFTER",
                        "var_has_codelist(\"AESER\", \"DEFINE\") == true and define_available()"),
                check("VAR-GUARDED",
                        "define_available() and var_label(varname(), \"DEFINE\") != \"x\" or not"
                                + " define_available() and varname() == \"AESER\""),
                check("VAR-UNGUARDED", "var_label(varname(), \"DEFINE\") != \"x\""),
                check("DS-GUARDED",
                        "define_available() and ds_label(\"DEFINE\") != \"x\" or not"
                                + " define_available() and ds_name(\"DATA\") == \"AE\""),
                check("DS-UNGUARDED", "ds_label(\"DEFINE\") != \"x\""),
                namesBinding("BIND-UNGUARDED", "AETERM not in $names"),
                namesBinding("BIND-GUARDED",
                        "define_available() and AETERM not in $names or not define_available()"
                                + " and AETERM == \"X\""),
                check("INLINE-GUARDED",
                        "define_available() and AETERM not in define_variable_names() or not"
                                + " define_available() and AETERM == \"X\""),
                check("INLINE-UNGUARDED", "AETERM not in define_variable_names()"),
                check("NO-READ", "AESER == \"Q\"")));
        for (DefinePresence presence : List.of(DefinePresence.ABSENT, DefinePresence.UNPARSEABLE))
        {
            Set<String> skipped = new TreeSet<>();
            for (Rule rule : rules)
            {
                RuleExecutionResult result = run(rule, null, presence);
                if (DefineNeed.SKIP_MESSAGE.equals(result.getStatusMessage()))
                {
                    skipped.add(rule.effectiveId());
                }
                else
                {
                    assertRuns(result, rule.effectiveId() + " (" + presence + ")");
                }
            }
            ProviderRequirements.SkipForecast forecast = ProviderRequirements.forecast(rules, true,
                    false, presence);
            assertEquals(List.copyOf(skipped), forecast.define(),
                    "forecast = run time (" + presence + ")");
            assertEquals(11, forecast.defineDependent(), "every rule but NO-READ reads the Define");
        }
        assertEquals(
                List.of("BIND-UNGUARDED", "DS-UNGUARDED", "INLINE-UNGUARDED", "ROW-AFTER",
                        "ROW-UNGUARDED", "VAR-UNGUARDED"),
                ProviderRequirements.forecast(rules, true, false, DefinePresence.ABSENT).define(),
                "with no Define supplied the guarded five run");
    }

    // ---- review RB2 L1 / L2 / L6 ------------------------------------------------------------


    /**
     * Review RB2 L2 (precedent PACK I E4 / PI-C13: per RUNNABLE level): a Define read in a level
     * the run's threshold does not ask must not SKIP the rule — the asked level needs no Define.
     * Red-first: at {@code ad2ddcaf} the gate walked every declared level, so the INFO level's read
     * skipped the rule on a WARNING run.
     */
    @Test
    void aDefineReadInALevelTheRunDoesNotAskSkipsNothing() throws IOException
    {
        Rule rule = rule("BELOW-THRESHOLD", """
                "Check": {
                  "ERROR": { "expression": "AETERM == \\"X\\"" },
                  "INFO": { "expression": "var_has_codelist(\\"AESER\\", \\"DEFINE\\") == true" }
                },
                "Outcome": { "Message": "m" }
                """);
        RuleExecutionResult result = RuleRunner.execute(rule, ae(), _ -> null, "AE", null, null,
                null, Integer.MAX_VALUE, null, null, null, DefinePresence.ABSENT, Set.of(),
                Set.of(), Severity.WARNING);
        assertRuns(result, "the WARNING run asks only the ERROR level");
        assertEquals(1, result.getViolationCount());
        assertEquals(
                List.of(), ProviderRequirements.forecast(List.of(rule), true, false,
                        DefinePresence.ABSENT, Severity.WARNING).define(),
                "the forecast follows the threshold");
        assertNoDefineSkip(
                RuleRunner.execute(rule, ae(), _ -> null, "AE", null, null, null, Integer.MAX_VALUE,
                        null, null, null, DefinePresence.ABSENT, Set.of(), Set.of(), Severity.INFO),
                "an INFO run asks the reading level");
    }


    /**
     * Review RB2 L6: a Define binding the Check reads guarded but {@code Output_Variables} reports
     * is evaluated by the projection whatever the guard — an unguarded read, so the rule SKIPs
     * without a Define instead of ERRORing in the projection. Red-first: at {@code ad2ddcaf} the
     * rule ran its no-Define arm and the projection's {@code define_variable_names()} threw.
     */
    @Test
    void aReportedDefineBindingIsAnUnguardedRead() throws IOException
    {
        Rule rule = rule("REPORTED", "\"Bindings\":[{\"name\":\"$names\",\"expression\":"
                + "\"define_variable_names()\"}],\"Check\":{\"expression\":\"define_available()"
                + " and AETERM not in $names or not define_available() and AETERM == \\\"X\\\"\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"AETERM\",\"$names\"]}");
        assertNoDefineSkip(noDefine(rule), "the projection reads $names");
    }


    /**
     * Review RB2 L1: a {@code Match_Datasets} {@code Filter} is evaluated before the Check on every
     * path, so a Define read in it is a read of the rule — one SKIP text, and the forecast follows.
     * Red-first: at {@code ad2ddcaf} {@link DefineNeed} never walked a Filter, so the rule was not
     * Define-dependent at all.
     */
    @Test
    void aDefineReadInAFilterIsARead() throws IOException
    {
        Rule rule = rule("FILTER", """
                "Requirements": { "Variables": { "All": ["USUBJID"],
                  "All_Or_None": [["USUBJID", "DM.USUBJID"]] } },
                "Match_Datasets": [ { "Name": "DM", "Keys": ["USUBJID"], "Join_Type": "left",
                  "Filter": "var_has_codelist(\\"ARM\\", \\"DEFINE\\") == true" } ],
                "Check": { "expression": "AETERM == \\"X\\"" },
                "Outcome": { "Message": "m" }
                """);
        assertTrue(DefineNeed.of(rule).reads(), "the Filter reads the Define");
        assertTrue(DefineNeed.of(rule).unguarded());
        assertEquals(List.of("FILTER"), ProviderRequirements
                .forecast(List.of(rule), true, false, DefinePresence.ABSENT).define());
    }
}
