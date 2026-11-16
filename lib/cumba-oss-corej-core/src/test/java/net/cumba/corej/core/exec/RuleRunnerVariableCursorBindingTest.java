package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import org.junit.jupiter.api.Test;

/**
 * The eager "answered but unusable" arm ({@code PLAN-binding-expressions} R10 / §5.2 (c)) forces
 * only the provider-needing compiled bindings WITHOUT a variable cursor: a binding that reads the
 * variable cursor has no value before a variable is chosen, so it is answered where a variable
 * reads it — never forced up front.
 */
class RuleRunnerVariableCursorBindingTest
{

    private static final String CT_CALL = "get_codelist_attributes(TSVCDREF, TSVCDVER,"
            + " ct_attribute=\"Term CCODE\")";

    private static IDataTable ts()
    {
        return RealTables.of("TS").str("TSVCDREF", "CDISC").str("TSVCDVER", "2024-09-27")
                .str("TSVALCD", "C1").build();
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
     * A Library binding that also reads {@code varname()} (the variable cursor), reported by a row
     * rule whose Check fires on no row: nothing reads the binding, so the unusable Library answer
     * never decides the rule — EXECUTED with no finding. Control: a firing row reports the binding,
     * reads the unusable answer and SKIPs.
     */
    @Test
    void aVariableCursorBindingIsNotForcedBeforeAnyRead()
    {
        String binding = CT_CALL + " == varname()";
        Rule silent = RuleRunnerEdgesTest.rule("VC-SILENT", "TSVALCD == \"NOPE\"",
                List.of("TSVALCD", "$V"), "$V", binding);
        assertTrue(silent.getCompiledBindings().getFirst().domain().varCursor(),
                "the fixture binding reads the variable cursor");
        RuleExecutionResult result = RuleRunnerCalls.execute(silent, ts(), _ -> null, null,
                new EmptyAttributes());
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        assertEquals(0, result.getViolationCount());

        Rule firing = RuleRunnerEdgesTest.rule("VC-FIRING", "TSVALCD == \"C1\"",
                List.of("TSVALCD", "$V"), "$V", binding);
        RuleExecutionResult control = RuleRunnerCalls.execute(firing, ts(), _ -> null, null,
                new EmptyAttributes());
        assertEquals(RuleExecutionStatus.SKIPPED, control.getStatus(),
                "control: a reported read of the unusable answer skips: "
                        + control.getStatusMessage());
    }
}
