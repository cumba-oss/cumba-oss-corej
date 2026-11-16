package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import org.junit.jupiter.api.Test;

/**
 * CJ-2 C59 (RuleRunner.executeResolved): the REG-Q3 key-drop WARNINGs are "logged once the rule
 * evaluates or ends in an ERROR, never for a rule a skip stopped" — also for the run-level SKIP an
 * undeclared {@code collected_date_convention} raises (UndeclaredRunOptionException, turned into
 * SKIPPED by execute()). Red before PF-cumba-corej round 2: the outer catch logged the drop and
 * rethrew.
 */
class RuleRunnerKeyDropOnRunLevelSkipTest
{

    @Test
    void anUndeclaredConventionSkipLogsNoKeyDrop()
    {
        Rule rule = RuleRunnerEdgesTest.keyDropRule(
                "AETERM == \"NOPE\" and AETERM in collected_date_convention(\"month_names\")",
                null);
        IDataTable ae = RuleRunnerEdgesTest.keyDropAe();
        List<RuleExecutionResult> out = new ArrayList<>();
        List<String> lines = JoinKeyDropWarningTest.warnings(RuleRunner.class,
                () -> out.add(RuleRunnerCalls.execute(rule, ae,
                        RealTables.inventoryOf(ae, RuleRunnerEdgesTest.sv()))));
        assertEquals(RuleExecutionStatus.SKIPPED, out.get(0).getStatus(),
                out.get(0).getStatusMessage());
        assertEquals(List.of(),
                lines.stream().filter(l -> l.contains("Match_Datasets SV")).toList(),
                "C59: a rule a skip stopped reports no key it ignored");
    }

    /** A Library whose codelist-attribute answer is empty — nothing usable. */
    private static final class EmptyAttributes extends RuleRunnerEdgesTest.BaseProvider
    {

        @Override
        public List<String> getCodelistAttribute(String aCtPackageId, String aCtAttribute)
        {
            return List.of();
        }
    }

    /**
     * C59 for a skip raised DURING evaluation: an inline per-record Library call whose provider
     * answers nothing usable skips the rule (G-415) after the Check began — no key drop is logged
     * (RV-PF2 LOW-1: the drops were logged before evaluation).
     */
    @Test
    void anEvaluationTimeSkipLogsNoKeyDrop()
    {
        Rule rule = RuleRunnerEdgesTest.keyDropRule("TSVALCD not in get_codelist_attributes("
                + "TSVCDREF, TSVCDVER, ct_attribute=\"Term CCODE\")", null);
        IDataTable ae = RuleRunnerEdgesTest.keyDropAe();
        List<RuleExecutionResult> out = new ArrayList<>();
        List<String> lines = JoinKeyDropWarningTest.warnings(RuleRunner.class,
                () -> out.add(RuleRunnerCalls.execute(rule, ae,
                        RealTables.inventoryOf(ae, RuleRunnerEdgesTest.sv()), null,
                        new EmptyAttributes())));
        assertEquals(RuleExecutionStatus.SKIPPED, out.get(0).getStatus(),
                out.get(0).getStatusMessage());
        assertEquals(List.of(),
                lines.stream().filter(l -> l.contains("Match_Datasets SV")).toList(),
                "C59: a rule a skip stopped reports no key it ignored");
    }
}
