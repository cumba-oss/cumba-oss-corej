package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.exec.ReferencedDatasetVariables;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.typed.ExprType;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;

/**
 * {@code NV11} class (iii), owner 2026-11-02: a flag expression at a per-call BOOLEAN parameter
 * ({@code case_sensitive=(…)}, {@code qualifiers=(…)}) read over an EMPTY dataset has no hand-over
 * value; its plan answers the reader's absent-flag default as a real value vector — it used to
 * answer no vector, and the reader applied its default to the {@code null}. The defaults are the
 * readers' own constants, so the two cannot drift.
 */
class PerCallFlagAbsentDefaultTest
{

    private static final IDataTable EMPTY = MockTable.of().name("AE").col("USUBJID").build();

    private static final IDataTable ONE = MockTable.of().name("AE").col("USUBJID", "S1").build();

    private static Vector flag(IDataTable table, String expression, boolean absentDefault)
    {
        ExprCompiler.ValuePlan plan = ExprCompiler
                .datasetLevelFlagPlan(CheckExpressionParser.parse(expression), absentDefault);
        return plan.eval(EvalRun.fullRange(EvaluationContext.builder().table(table).build()));
    }


    @Test
    void aFlagOverAnEmptyDatasetIsTheReadersDefaultAsAValue()
    {
        Vector caseSensitive = flag(EMPTY, "1 == 2", CaseFold.CASE_SENSITIVE_DEFAULT);
        Vector qualifiers = flag(EMPTY, "1 == 1", ReferencedDatasetVariables.QUALIFIERS_DEFAULT);
        assertAll(() -> assertNotNull(caseSensitive, "a value, never no vector"),
                () -> assertEquals((Object) true, caseSensitive.value(0).resolved(),
                        "case_sensitive's default, not the expression's false"),
                () -> assertEquals((Object) false, qualifiers.value(0).resolved(),
                        "qualifiers' default, not the expression's true"));
    }


    @Test
    void aFlagOverRowsIsItsOwnValue()
    {
        assertAll(
                () -> assertEquals((Object) false,
                        flag(ONE, "1 == 2", CaseFold.CASE_SENSITIVE_DEFAULT).value(0).resolved()),
                () -> assertEquals((Object) true,
                        flag(ONE, "1 == 1", ReferencedDatasetVariables.QUALIFIERS_DEFAULT).value(0)
                                .resolved()));
    }


    /** The readers apply the same constants to an absent flag. */
    @Test
    void theReadersDefaultsAreTheConstants()
    {
        assertAll(() -> assertTrue(CaseFold.CASE_SENSITIVE_DEFAULT),
                () -> assertEquals(CaseFold.CASE_SENSITIVE_DEFAULT,
                        CaseFold.caseSensitive(null, 3)),
                () -> assertFalse(ReferencedDatasetVariables.QUALIFIERS_DEFAULT));
    }


    /**
     * Every per-call BOOLEAN parameter declares its absent-flag default; a new one without it fails
     * here, not at the first rule that writes it.
     */
    @Test
    void everyPerCallBooleanParameterDeclaresItsDefault()
    {
        List<String> declared = new ArrayList<>();
        for (Map.Entry<String, Set<String>> e : ListOperandLevel.PER_CALL_PARAMETERS.entrySet())
        {
            FunctionDescriptor descriptor = FunctionRegistry.descriptor(e.getKey());
            assertNotNull(descriptor, e.getKey());
            List<Parameter> parameters = descriptor.parameters();
            for (int slot = 0; slot < parameters.size(); slot++)
            {
                Parameter p = parameters.get(slot);
                if (e.getValue().contains(p.name()) && p.type() == ExprType.Primitive.BOOLEAN)
                {
                    boolean d = ExprCompiler.perCallFlagDefault(descriptor, slot);
                    declared.add(descriptor.name() + "." + p.name() + "=" + d);
                }
            }
        }
        assertEquals(List.of("contains.case_sensitive=true", "contains_all.case_sensitive=true",
                "contains_any.case_sensitive=true", "dictionary_has_decode.case_sensitive=true",
                "ends_with.case_sensitive=true", "is_valid_duration.negative=false",
                "referenced_dataset_variables.qualifiers=false", "starts_with.case_sensitive=true",
                "valid_external_dictionary_code.case_sensitive=true",
                "valid_external_dictionary_code_term_pair.case_sensitive=true",
                "valid_external_dictionary_hierarchy.case_sensitive=true",
                "valid_external_dictionary_value.case_sensitive=true"),
                declared.stream().sorted().toList());
    }
}
