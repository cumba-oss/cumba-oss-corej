package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.RuleDefinitionException;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;

/**
 * Verdict pins for {@link ExprCompiler#compileMembership} and its operand classification: textual
 * vs numeric list literals (decision D2), the case-insensitive {@code upper(X)} surface, the
 * {@code $}-variable reference set, and the whole-tuple T3 membership. Each case asserts the exact
 * fired rows for BOTH polarities, so a mutant that swaps {@code in}/{@code not in}, drops the case
 * fold, or replaces the classified member set (the surviving mutants in {@code compileMembership},
 * {@code isUpperCall}, {@code numericMemberSet}, {@code compileTupleMembership}) moves an asserted
 * verdict.
 */
class ExprCompilerMembershipPlansTest
{

    private static BitSet eval(String expr, EvaluationContext ctx)
    {
        return NativeExprEvaluator.evaluate(CheckExpressionParser.parse(expr), ctx);
    }


    private static BitSet bits(int... set)
    {
        BitSet b = new BitSet();
        for (int i : set)
        {
            b.set(i);
        }
        return b;
    }


    private static EvaluationContext ctxOf(IDataTable t)
    {
        return EvaluationContext.builder().table(t).build();
    }

    // ---- textual list literal ------------------------------------------------


    @Test
    void textualMembershipBothPolarities()
    {
        IDataTable t = MockTable.of().name("DS").col("CD", "A", "B", "", "C").build();
        EvaluationContext c = ctxOf(t);
        assertEquals(bits(0, 3), eval("CD in [\"A\", \"C\"]", c),
                "in must fire exactly the member rows");
        assertEquals(bits(1, 2), eval("CD not in [\"A\", \"C\"]", c),
                "not in must fire the complement — including the blank row (probed as \"\")");
        // The empty-string member is the author's opt-out for blanks: it must actually suppress.
        assertEquals(bits(1), eval("CD not in [\"A\", \"C\", \"\"]", c),
                "an explicit \"\" member must stop not-in firing on the blank row");
    }

    // ---- case-insensitive surface ----------------------------------------------


    @Test
    void upperWrappedMembershipFoldsTheProbeOnly()
    {
        IDataTable t = MockTable.of().name("DS").col("UC", "abc", "ABC", "xyz", "").build();
        EvaluationContext c = ctxOf(t);
        // SVY OQ6 (B5 S6, 2026-10-16): upper is a plain function — the probe is folded, the
        // members are matched as written (a lower-case literal against an upper probe is the
        // load error FoldProbePlainFunctionTest pins; the evaluator itself answers as written).
        assertEquals(bits(0, 1), eval("upper(UC) in [\"ABC\"]", c),
                "the folded probe matches the member as written");
        assertEquals(bits(2, 3), eval("upper(UC) not in [\"ABC\"]", c),
                "the negated form is the exact complement");
        assertEquals(bits(), eval("upper(UC) in [\"abc\"]", c), "members are not folded");
    }

    // ---- numeric list literal (decision D2) --------------------------------------


    @Test
    void allNumericListLiteralComparesNumerically()
    {
        IDataTable t = MockTable.of().name("DS").col("NUM", "10.0", "010", "15", "").build();
        EvaluationContext c = ctxOf(t);
        // Phase 3 (R3): the raw Char probe against a numeric list errors — the authored form is
        // num(NUM), whose conversion parses the probe with the verdicts this test always pinned.
        assertThrows(ColumnTypeMismatchException.class, () -> eval("NUM in [10, 20]", c),
                "a raw Char probe against a numeric list errors (R3/R4)");
        assertEquals(bits(0, 1), eval("num(NUM) in [10, 20]", c),
                "an all-numeric list must parse the converted probe (10.0 and 010 are 10)");
        assertEquals(bits(2, 3), eval("num(NUM) not in [10, 20]", c),
                "not in fires non-members INCLUDING the unparseable blank");
    }


    @Test
    void mixedNumericAndStringListIsARuleDefinitionError()
    {
        IDataTable t = MockTable.of().name("DS").col("NUM", "10").build();
        EvaluationContext c = ctxOf(t);
        assertThrows(RuleDefinitionException.class, () -> eval("NUM in [10, \"A\"]", c),
                "a mixed numeric/string list literal must be rejected, not silently coerced");
    }

    // ---- $-variable reference set --------------------------------------------------


    @Test
    void dollarReferenceSetMembership()
    {
        IDataTable t = MockTable.of().name("DS").col("CD", "A", "B", "", "C").build();
        EvaluationContext c = EvaluationContext.builder().table(t)
                .variables(Map.of("$ref", List.of("A", "C"))).build();
        assertEquals(bits(0, 3), eval("CD in $ref", c),
                "a $-list reference must resolve to the membership set");
        assertEquals(bits(1, 2), eval("CD not in $ref", c),
                "not in over a $-list reference is the exact complement");
    }


    /**
     * Runbook W2 fold (R5 A-LOW-4): a dynamic probe — a lifted call over a {@code $} value, decided
     * per row (BS4) — is evaluated ONCE per run, and the per-row decision and its element-wise half
     * read that one vector. Before, the decision evaluated it and the half evaluated it again (a
     * third time on a mixed scalar / list vector). A counting element-wise probe function shows it.
     */
    @Test
    void aDynamicProbeIsEvaluatedOncePerRun()
    {
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        FunctionRegistry.register(new FunctionDescriptor("__w2_fold_count__",
                List.of(Parameter.required("x",
                        net.cumba.corej.core.expr.typed.ExprType.Unknown.UNKNOWN)),
                FunctionKind.VALUE, (_, args) ->
                {
                    calls.incrementAndGet();
                    return args.get(0);
                }).liftingElementwise());
        try
        {
            IDataTable t = MockTable.of().name("DS").col("CD", "A", "B").build();
            EvaluationContext c = EvaluationContext.builder().table(t)
                    .variables(Map.of("$ref", List.of("A", "C"))).build();
            assertEquals(bits(0, 1), eval("__w2_fold_count__($ref) in [\"A\"]", c),
                    "the dataset-level list holds A: every row's probe has a member");
            assertEquals(1, calls.get(), "one evaluation of the probe for the run");
        }
        finally
        {
            FunctionRegistry.unregister("__w2_fold_count__");
        }
    }

    // ---- T3 whole-tuple membership ---------------------------------------------------


    @Test
    void tupleMembershipIsWholeTupleNotElementWise()
    {
        IDataTable t = MockTable.of().name("SV").col("VISIT", "W1", "W1", "W2")
                .col("VISITNUM", "1", "2", "1").build();
        // The reference set holds the PAIRS (W1,1) and (W2,2): row 1 (W1,2) and row 2 (W2,1)
        // re-combine seen components, so only whole-tuple matching keeps them firing.
        EvaluationContext c = EvaluationContext.builder().table(t)
                .variables(Map.of("$tuples", Set.of(List.of("W1", "1"), List.of("W2", "2"))))
                .build();
        assertEquals(bits(1, 2), eval("tuple(VISIT, VISITNUM) not in $tuples", c),
                "tuple not-in must fire rows whose PAIR is absent, not rows whose parts are");
        assertEquals(bits(0), eval("tuple(VISIT, VISITNUM) in $tuples", c),
                "tuple in must fire only the exact-pair row");
    }


    @Test
    void tupleMembershipAbsentReferenceSetIsAnErrorAndAValuelessOneIsEmpty()
    {
        IDataTable t = MockTable.of().name("SV").col("VISIT", "W1").col("VISITNUM", "1").build();
        // No $missing in the context: NV11 (owner, 2026-11-02) — an operand that does not exist
        // is the rule's error in either polarity, never an answer.
        EvaluationContext c = ctxOf(t);
        for (String e : List.of("tuple(VISIT, VISITNUM) not in $missing",
                "tuple(VISIT, VISITNUM) in $missing"))
        {
            RuleDefinitionException ex = assertThrows(RuleDefinitionException.class,
                    () -> eval(e, c), "NV11: " + e);
            assertTrue(String.valueOf(ex.getMessage()).contains("$missing"), ex::getMessage);
        }
        // $missing a key with no value: the reference tuple set is EMPTY, so `not in` fires every
        // row and `in` none — the single-column membership contract, not an error.
        Map<String, Object> valueless = new HashMap<>();
        valueless.put("$missing", null);
        EvaluationContext withKey = EvaluationContext.builder().table(t).variables(valueless)
                .build();
        assertEquals(bits(0), eval("tuple(VISIT, VISITNUM) not in $missing", withKey),
                "a valueless reference set contains nothing, so not-in fires");
        assertEquals(bits(), eval("tuple(VISIT, VISITNUM) in $missing", withKey),
                "a valueless reference set contains nothing, so in never fires");
    }

}
