package net.cumba.corej.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import net.cumba.corej.core.exec.RuleExecutionResult;
import net.cumba.corej.core.exec.RuleExecutionStatus;
import net.cumba.corej.core.exec.RuleRunnerCalls;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;

/**
 * §9.C: an inlined library operation guarded by a {@code library_available() and available(<op>)}
 * Precondition loads native (the inline op compiles, the gate raises to a broadcast verdict) and,
 * when no Library {@link net.cumba.corej.core.exec.MetadataProvider} is configured, the rule is
 * reported SKIPPED — exactly the legacy {@code $}-ref + Operations early-skip, not a false PASS.
 */
class LibrarySkipGateTest
{

    private static Rule load(String check, String precondition) throws Exception
    {
        String pkg = "{\"rules\":{\"x\":{\"Core\":{\"Id\":\"T\"}," + "\"Check\":{\"expression\":\""
                + check + "\"}}}}";
        Rule r = RulePackageLoader.loadFromString(pkg).getRules().get("x");
        assertNotNull(r);
        // the gate the retired OperationInliner baked offline is engine-written now: gate R8
        // refuses an authored one (review RB3 M2), so it is installed through the engine's door
        RulePackageLoader.installEngineInternalPrecondition(r,
                new net.cumba.corej.core.model.CheckConditionExpression(
                        net.cumba.corej.core.expr.CheckExpressionParser.parse(precondition),
                        precondition));
        return r;
    }


    @Test
    void inlinedLibraryOpWithGateLoadsNativeAndRaisesPrecondition() throws Exception
    {
        Rule r = load("domain_is_custom() == true",
                "library_available() and available(domain_is_custom())");
        assertNull(r.getLoadError());
        assertNotNull(r.getCheckExpr(), "inline library op compiles native");
        assertNotNull(r.getPreconditionExpr(), "precondition gate raised to a broadcast verdict");
    }


    @Test
    void skipsWhenNoLibraryProvider() throws Exception
    {
        Rule r = load("domain_is_custom() == true",
                "library_available() and available(domain_is_custom())");
        IDataTable dm = MockTable.of().col("STUDYID", "S1").col("DOMAIN", "DM").name("DM").build();

        // No library provider (the 6th argument is null) → the precondition gate folds FALSE.
        RuleExecutionResult result = RuleRunnerCalls.execute(r, dm,
                name -> name.equals("DM") ? dm : null, "DM", null, null, null);

        assertEquals(RuleExecutionStatus.SKIPPED, result.getStatus(),
                "no Library provider → the gate skips the rule (not a false PASS)");
    }
}
