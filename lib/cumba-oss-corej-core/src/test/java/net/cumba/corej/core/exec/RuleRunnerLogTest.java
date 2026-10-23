package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.stream.Stream;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.eval.ColumnTypeMismatchException;
import net.cumba.corej.core.expr.eval.FunctionDescriptor;
import net.cumba.corej.core.expr.eval.FunctionKind;
import net.cumba.corej.core.expr.eval.ReadValueAmbiguityException;
import net.cumba.corej.core.expr.eval.RegistryTestSeam;
import net.cumba.corej.core.expr.eval.UngatedProviderReachException;
import net.cumba.corej.core.expr.eval.UnresolvableCodelistException;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.merge.MergeException;
import net.cumba.datatable.testkit.LoggerCapture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * CJ-2 W4: the lines {@link RuleRunner} logs on its outcome channels. Each catch of
 * {@code RuleRunner.execute} turns one exception class into a SKIPPED or ERROR result AND logs the
 * outcome once — DEBUG for the visible skip, WARNING for an ERROR — naming the rule and carrying
 * the result's own status message. Without the line the outcome is still in the report, but the run
 * log (the operator's view while the run is in flight) says nothing.
 *
 * <p>
 * The exceptions are thrown by a synthetic registry function, as
 * {@code DictionaryFunctionsTest.aFunctionReachedPastItsGateMakesTheRuleReportError} does for the
 * tripwire: the catch is the subject, not the many evaluation sites that throw into it (each of
 * which has its own test).
 * </p>
 */
class RuleRunnerLogTest
{

    private static final String RULE_ID = "W4-LOG";

    private static IDataTable ts()
    {
        return RealTables.of("TS").str("TSPARMCD", "TRT").str("TSVAL", "ASPIRIN").build();
    }


    /** A one-rule package whose binding calls {@code function}. */
    private static Rule ruleCalling(String function) throws IOException
    {
        String pkg = "{\"rules\":{\"x\":{\"Core\":{\"Id\":\"" + RULE_ID + "\"},"
                + "\"Bindings\":[{\"name\":\"$v\",\"expression\":\"" + function + "()\"}],"
                + "\"Check\":{\"expression\":\"$v == 1\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"!$v\"]}}}}";
        Rule rule = RulePackageLoader.loadFromString(pkg).getRules().get("x");
        assertNotNull(rule);
        assertNull(rule.getLoadError(), rule.getLoadError());
        return rule;
    }


    static Stream<Arguments> catchSites()
    {
        return Stream.of(
                Arguments.of("unresolvable codelist",
                        (Supplier<RuntimeException>) () -> new UnresolvableCodelistException("VS",
                                "VSPOS", "C66742"),
                        RuleExecutionStatus.SKIPPED, Level.FINE),
                Arguments.of("invalid joined domain",
                        (Supplier<RuntimeException>) () -> new InvalidJoinedDomainException("LB",
                                "'LB' resolves to a split domain whose members clash"),
                        RuleExecutionStatus.ERROR, Level.WARNING),
                Arguments.of("ungated provider reach",
                        (Supplier<RuntimeException>) () -> new UngatedProviderReachException(
                                "__w4_log__", "with no provider at all"),
                        RuleExecutionStatus.ERROR, Level.WARNING),
                Arguments.of("read_value ambiguity",
                        (Supplier<RuntimeException>) () -> new ReadValueAmbiguityException("TSVAL",
                                "TS", 2),
                        RuleExecutionStatus.ERROR, Level.WARNING),
                Arguments.of("column type mismatch",
                        (Supplier<RuntimeException>) () -> new ColumnTypeMismatchException(
                                "column TSVAL is Char where a number is expected"),
                        RuleExecutionStatus.ERROR, Level.WARNING),
                Arguments.of("merge refused",
                        (Supplier<RuntimeException>) () -> new MergeException(
                                "the key USUBJID is degenerate"),
                        RuleExecutionStatus.ERROR, Level.WARNING),
                Arguments
                        .of("merge error read",
                                (Supplier<RuntimeException>) () -> new MergeErrorReadException(
                                        "DM.RACEOTH", "two rows qualify"),
                                RuleExecutionStatus.ERROR, Level.WARNING));
    }


    /**
     * Every catch logs exactly one rule line at its level, naming the rule and carrying the
     * result's status message verbatim.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("catchSites")
    void everyCatchLogsTheOutcomeOnceNamingTheRule(String aSite, Supplier<RuntimeException> aThrown,
            RuleExecutionStatus aStatus, Level aLevel)
        throws IOException
    {
        String function = "__w4_log_" + aSite.replace(' ', '_') + "__";
        FunctionDescriptor thrower = new FunctionDescriptor(function, List.of(), FunctionKind.VALUE,
                (run, args) ->
                {
                    throw aThrown.get();
                });
        try (var _ = RegistryTestSeam.register(thrower);
                LoggerCapture log = RuleRunnerLogLines.capture())
        {
            RuleExecutionResult result = RuleRunnerCalls.execute(ruleCalling(function), ts());
            assertEquals(aStatus, result.getStatus(), result.getStatusMessage());
            assertNotNull(result.getStatusMessage());
            assertEquals(List.of(List.of(RULE_ID, result.getStatusMessage())),
                    RuleRunnerLogLines.at(log, aLevel), log.messages()::toString);
        }
    }


    /**
     * CJ-2 W6 (NULL): every catch's result keeps the rule's Outcome message and the dataset's row
     * count — the SKIPPED / ERROR result is a result OF this rule over THIS dataset, never one with
     * the message dropped or zero rows.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("catchSites")
    void everyCatchKeepsTheRulesMessageAndTheDatasetsRowCount(String aSite,
            Supplier<RuntimeException> aThrown, RuleExecutionStatus aStatus, Level aLevel)
        throws IOException
    {
        String function = "__w6_shape_" + aSite.replace(' ', '_') + "__";
        FunctionDescriptor thrower = new FunctionDescriptor(function, List.of(), FunctionKind.VALUE,
                (run, args) ->
                {
                    throw aThrown.get();
                });
        IDataTable two = RealTables.of("TS").str("TSPARMCD", "TRT", "AGE")
                .str("TSVAL", "ASPIRIN", "5").build();
        try (var _ = RegistryTestSeam.register(thrower))
        {
            RuleExecutionResult result = RuleRunnerCalls.execute(ruleCalling(function), two);
            assertEquals(aStatus, result.getStatus(), result.getStatusMessage());
            assertEquals("m", result.getMessage(), aSite);
            assertEquals(2L, result.getTotalRows(), aSite);
        }
    }


    /**
     * A qualified {@code Requirements.Variables} entry under a resolver that cannot enumerate the
     * other datasets cannot be decided — and the rule's DEBUG line says why, naming the rule. With
     * an inventory the entry is decided and the line stays away.
     */
    @Test
    void anUndecidableQualifiedRequirementIsTracedNamingTheRule() throws IOException
    {
        String pattern = "[{0}] qualified Requirements.Variables entry cannot be decided — the"
                + " dataset resolver cannot enumerate other datasets";
        Rule rule = RulePackageLoader
                .loadFromString("{\"rules\":{\"x\":{\"Core\":{\"Id\":\"" + RULE_ID
                        + "\"},\"Sensitivity\":\"Record\","
                        + "\"Requirements\":{\"Variables\":{\"All\":[\"DM.ARM\"]}},"
                        + "\"Check\":{\"expression\":\"TSVAL == \\\"x\\\"\"},"
                        + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"TSVAL\"]}}}}")
                .getRules().get("x");
        assertNull(rule.getLoadError(), rule.getLoadError());
        IDataTable ts = ts();
        try (LoggerCapture log = RuleRunnerLogLines.capture())
        {
            RuleRunnerCalls.execute(rule, ts, _ -> null, null, null, null, null, Integer.MAX_VALUE,
                    null, null, null, Set.of());
            assertEquals(List.of(List.of(RULE_ID)), RuleRunnerLogLines.at(log, Level.FINE, pattern),
                    log.messages()::toString);
        }
        IDataTable dm = RealTables.of("DM").str("USUBJID", "1").str("ARM", "A").build();
        try (LoggerCapture log = RuleRunnerLogLines.capture())
        {
            RuleRunnerCalls.execute(rule, ts, RealTables.inventoryOf(ts, dm), null, null, null,
                    null, Integer.MAX_VALUE, null, null, null, Set.of());
            assertEquals(List.of(), RuleRunnerLogLines.at(log, Level.FINE, pattern),
                    "an inventory decides the entry: " + log.messages());
        }
    }
}
