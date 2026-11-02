package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.BitSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.RuleDefinitionException;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

/**
 * ⭐ {@code NV11}, ruled by the owner (2026-11-02): <b>an operand that does not exist is a LOAD
 * ERROR, never an answer that depends on its position.</b> Before the ruling the engine answered
 * "no vector" for such an operand ({@code ExprCompiler.ValuePlan}), and the enclosing operator then
 * answered by the operand's POSITION — {@code AESEV != $sev} fired on every row while
 * {@code $sev != AESEV} fired on none ({@code AbsentOperandPositionPinsTest}, retired by this
 * class). Now:
 * <ul>
 * <li>class (i), a {@code $}-name that is no key of the context: the loader refuses it on every
 * surface that can name one (Check, Precondition, Bindings — {@code validateOperationReferences}; a
 * {@code Match_Datasets} Filter — stage A's armed {@code FILTER_LEFT_REFERENCE}, its context
 * carries no variables at all); a context that still lacks the key at run time ERRORs the rule,
 * naming the operand;</li>
 * <li>class (ii), a built-in word that is no column, no qualifier and no foldable column reference
 * (EC-43): one no evaluation context ever supplies is refused when the plan is built (a load
 * error); one only a per-variable context supplies ({@code variable_name}, the carry-over operands)
 * and a mixed-case column word ({@code getColumnIndex} matches case-insensitively, so it may still
 * be a column) cannot be decided statically and ERROR the rule at run time when nothing
 * matches;</li>
 * <li>a real column name absent from the dataset is NOT an absent operand: it stays the
 * absent-column constant of its type ({@code D34 #3/#4}), in either position.</li>
 * </ul>
 */
class AbsentOperandLoadErrorTest
{

    private static final IDataTable T = MockTable.of().name("AE").col("USUBJID", "S1", "S2")
            .col("AESEV", "MILD", "").build();

    private static final BitSet NONE = new BitSet();

    private static final BitSet EVERY = every();

    /** The thirteen spellings the retired position pins held, both operand positions each. */
    private static final List<String> DOLLAR_SPELLINGS = List.of("$sev != AESEV", "AESEV != $sev",
            "$sev == AESEV", "AESEV == $sev", "not ($sev == AESEV)", "not (AESEV == $sev)",
            "$sev in [\"MILD\"]", "$sev not in [\"MILD\"]", "AESEV in $sev", "AESEV not in $sev",
            "$sev > 1", "empty($sev)", "not empty($sev)");

    private static BitSet every()
    {
        BitSet b = new BitSet();
        b.set(0, 2);
        return b;
    }


    private static BitSet evaluate(String expression, Map<String, Object> variables)
    {
        return evaluate(T, expression, variables);
    }


    private static BitSet evaluate(IDataTable table, String expression,
            Map<String, Object> variables)
    {
        return ExprCompiler.compile(CheckExpressionParser.parse(expression))
                .evaluate(EvalRun.fullRange(EvaluationContext.builder().table(table)
                        .variables(variables).evaluationDomain(Domain.ROW).build()));
    }


    private static BitSet evaluate(String expression)
    {
        return evaluate(expression, new LinkedHashMap<>());
    }


    private static Executable errorsNaming(String expression, String operand)
    {
        return () ->
        {
            RuleDefinitionException ex = assertThrows(RuleDefinitionException.class,
                    () -> evaluate(expression), "NV11: " + expression + " must ERROR the rule");
            assertTrue(String.valueOf(ex.getMessage()).contains(operand),
                    () -> "the ERROR names the operand " + operand + ": " + ex.getMessage());
        };
    }


    private static Rule load(String ruleJson) throws IOException
    {
        return RulePackageLoader.loadFromString("{\"rules\":{\"R1\":" + ruleJson + "}}").getRules()
                .get("R1");
    }

    // ---------------------------------------------------------------------------------------
    // Class (i): a $-name that is no key of the context
    // ---------------------------------------------------------------------------------------


    @Test
    void anAbsentDollarOperandErrorsTheRuleInEitherPosition()
    {
        assertAll(DOLLAR_SPELLINGS.stream().map(e -> errorsNaming(e, "$sev")));
    }


    /**
     * The other half of the guard-residual D4 contract stands: a {@code $} that IS a key with no
     * value is the computed missing — a real value — and both positions judge it alike.
     */
    @Test
    void aDollarKeyWithNoValueIsTheComputedMissingInEitherPosition()
    {
        Map<String, Object> present = new HashMap<>();
        present.put("$sev", null);
        assertAll(() -> assertEquals(EVERY, evaluate("$sev != AESEV", present)),
                () -> assertEquals(EVERY, evaluate("AESEV != $sev", present)),
                () -> assertEquals(NONE, evaluate("$sev == AESEV", present)),
                () -> assertEquals(NONE, evaluate("AESEV == $sev", present)),
                () -> assertEquals(EVERY, evaluate("empty($sev)", present)));
    }


    @Test
    void aDanglingDollarIsALoadErrorOnEverySurfaceThatCanNameOne() throws IOException
    {
        String tail = ",\"Outcome\":{\"Message\":\"m\"}}";
        Rule check = load("{\"Core\":{\"Id\":\"R1\"},\"Sensitivity\":\"Record\","
                + "\"Check\":{\"expression\":\"AESEV != $sev\"}" + tail);
        Rule precondition = load("{\"Core\":{\"Id\":\"R1\"},\"Sensitivity\":\"Record\","
                + "\"Precondition\":{\"all\":[{\"expression\":\"$gate != AESEV\"}]},"
                + "\"Check\":{\"expression\":\"AESEV == \\\"X\\\"\"}" + tail);
        Rule binding = load("{\"Core\":{\"Id\":\"R1\"},\"Sensitivity\":\"Record\","
                + "\"Bindings\":[{\"name\":\"$b\",\"expression\":\"upper($nowhere)\"}],"
                + "\"Check\":{\"expression\":\"AESEV != $b\"}" + tail);
        // a Filter runs on a context with no variables at all, so even a DEFINED $ never resolves
        Rule filter = load("{\"Core\":{\"Id\":\"R1\"},\"Sensitivity\":\"Record\","
                + "\"Requirements\":{\"Variables\":{\"All\":[\"USUBJID\"],"
                + "\"All_Or_None\":[[\"USUBJID\",\"DM.USUBJID\"]]}},"
                + "\"Bindings\":[{\"name\":\"$n\",\"expression\":\"record_count()\"}],"
                + "\"Match_Datasets\":[{\"Name\":\"DM\",\"Keys\":[\"USUBJID\"],"
                + "\"Filter\":\"$n > 0\"}]," + "\"Check\":{\"expression\":\"DM.AGE > $n\"}" + tail);
        // the control: the same Filter without the $ loads clean, so the load error is the $'s
        Rule clean = load("{\"Core\":{\"Id\":\"R1\"},\"Sensitivity\":\"Record\","
                + "\"Requirements\":{\"Variables\":{\"All\":[\"USUBJID\"],"
                + "\"All_Or_None\":[[\"USUBJID\",\"DM.USUBJID\"]]}},"
                + "\"Bindings\":[{\"name\":\"$n\",\"expression\":\"record_count()\"}],"
                + "\"Match_Datasets\":[{\"Name\":\"DM\",\"Keys\":[\"USUBJID\"],"
                + "\"Filter\":\"AGE > 0\"}]," + "\"Check\":{\"expression\":\"DM.AGE > $n\"}"
                + tail);
        assertEquals(null, clean.getLoadError(), "control: the Filter without a $ loads clean");
        assertAll(() -> assertLoadErrorNames(check, "$sev"),
                () -> assertLoadErrorNames(precondition, "$gate"),
                () -> assertLoadErrorNames(binding, "$nowhere"),
                () -> assertLoadErrorNames(filter, "$n"));
    }


    private static void assertLoadErrorNames(Rule rule, String operand)
    {
        assertNotNull(rule.getLoadError(), "a load error, never a position-dependent answer");
        assertTrue(rule.getLoadError().contains(operand), rule.getLoadError());
    }

    // ---------------------------------------------------------------------------------------
    // Class (ii): a name-position word that is no column, no qualifier, no foldable reference
    // ---------------------------------------------------------------------------------------


    /**
     * A built-in no evaluation context ever supplies (a retired metadata alias, the non-executable
     * {@code dataset_metadata}) can never resolve — so the plan refuses it when it is BUILT, in
     * either position: through the loader that is the rule's load error.
     */
    @Test
    void aBuiltinNoContextSuppliesIsRefusedWhenThePlanIsBuilt()
    {
        assertAll(List.of("dataset_metadata != AESEV", "AESEV != dataset_metadata",
                "variable_label == AESEV", "AESEV in variable_label",
                "empty(library_variable_role)").stream().map(e -> (Executable) () ->
                {
                    Expr parsed = CheckExpressionParser.parse(e);
                    RuleDefinitionException ex = assertThrows(RuleDefinitionException.class,
                            () -> ExprCompiler.compile(parsed), e);
                    assertTrue(ex.getMessage().contains("no evaluation context supplies"),
                            ex.getMessage());
                }));
    }


    /**
     * A built-in only a per-variable context supplies cannot be refused statically; read where no
     * context supplies it, it ERRORs the rule, in either position (the retired pin: left no row,
     * right every row).
     */
    @Test
    void aContextSuppliedBuiltinOutsideItsContextErrorsTheRule()
    {
        assertAll(
                errorsNaming("library_variable_label_values != AESEV",
                        "library_variable_label_values"),
                errorsNaming("AESEV != library_variable_label_values",
                        "library_variable_label_values"),
                errorsNaming("empty(library_variable_data_type_values)",
                        "library_variable_data_type_values"));
    }


    /**
     * {@code getColumnIndex} matches case-insensitively, so a mixed-case column word is undecidable
     * statically: it reads the column when one matches, and ERRORs the rule when nothing does.
     */
    @Test
    void aMixedCaseColumnWordReadsItsColumnOrErrorsTheRule()
    {
        // a loaded table matches column names case-insensitively (columnNameCaseSensitive false)
        IDataTable loaded = MockTable.of().name("AE").caseInsensitiveColumnNames()
                .col("USUBJID", "S1", "S2").col("AESEV", "MILD", "").build();
        assertAll(
                () -> assertEquals(bits(0),
                        evaluate(loaded, "Aesev == \"MILD\"", new LinkedHashMap<>())),
                errorsNaming("Aetoxgr == \"MILD\"", "Aetoxgr"),
                errorsNaming("\"MILD\" == Aetoxgr", "Aetoxgr"));
    }


    /** ⚠ A real column name absent from the dataset is the absent-column CONSTANT, unchanged. */
    @Test
    void aRealColumnAbsentFromTheDatasetStaysItsTypeDefaultInEitherPosition()
    {
        assertAll(() -> assertEquals(EVERY, evaluate("AETOXGR != \"A\"")),
                () -> assertEquals(EVERY, evaluate("\"A\" != AETOXGR")),
                () -> assertEquals(NONE, evaluate("AETOXGR == \"A\"")),
                () -> assertEquals(EVERY, evaluate("empty(AETOXGR)")),
                () -> assertEquals(NONE, evaluate("not empty(AETOXGR)")));
    }


    private static BitSet bits(int... rows)
    {
        BitSet b = new BitSet();
        for (int r : rows)
        {
            b.set(r);
        }
        return b;
    }
}
