package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.IOException;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;

/**
 * {@link ScopeMatcher#describeScenarioMismatch} on a run that binds no CDASHIG roster
 * ({@link CdashScenarioRoster#NONE}, a {@code .cdt} scenario without {@code #library-ref}): a
 * DECLARED scenario is taken at its word, exactly as named (DS-D5) — in scope when the rule's
 * {@code Scope.Scenarios} names it for the dataset's domain, else the mismatch naming the
 * declaration and the rule's entries.
 */
class ScopeMatcherUnboundRosterTest
{

    private static Rule rule() throws IOException
    {
        Rule r = RulePackageLoader.loadFromString("""
                {"rules":{"T-1":{"Core":{"Id":"T-1"},"Sensitivity":"Record",
                  "Scope":{"Domains":{"Include":["LB"]},
                    "Scenarios":[{"Domain":"LB","Scenario":"Central"}]},
                  "Outcome":{"Message":"m"},
                  "Check":{"expression":"not empty(STUDYID)"}}}}""").getRules().get("T-1");
        assertNotNull(r);
        assertNull(r.getLoadError(), r.getLoadError());
        return r;
    }


    private static CdashPlacement declared(String aScenario)
    {
        IDataTable lb = MockTable.of().name("LB").col("STUDYID", "S1")
                .metaValue(CdashPlacement.DECLARED_SCENARIO_KEY, aScenario).build();
        return CdashPlacement.of(lb, "LB", CdashScenarioRoster.NONE);
    }


    /** A declaration the rule's entries name is in scope: no mismatch. */
    @Test
    void aDeclarationTheRuleNamesIsInScope() throws IOException
    {
        assertNull(ScopeMatcher.describeScenarioMismatch(rule(), declared("Central")));
    }


    /** A declaration the rule's entries do not name is the mismatch, naming both. */
    @Test
    void aDeclarationTheRuleDoesNotNameIsTheMismatch() throws IOException
    {
        String reason = ScopeMatcher.describeScenarioMismatch(rule(), declared("Local"));
        assertNotNull(reason);
        assertEquals("dataset declared in scenario \"Local\", not in Scope.Scenarios ", reason
                .substring(0, reason.indexOf("Scope.Scenarios ") + "Scope.Scenarios ".length()));
        assertEquals(true, reason.contains("Central"), reason);
    }
}
