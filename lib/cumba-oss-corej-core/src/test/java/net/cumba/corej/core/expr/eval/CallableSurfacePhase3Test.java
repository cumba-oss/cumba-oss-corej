package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.exec.ExpressionResultCache;
import net.cumba.corej.core.expr.OperandKind;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;

/**
 * Phase 3 of {@code plans/done/PLAN-unified-callable-surface.md} — the two features carried into
 * the unified callable ABI: §3.1 kwargs reach the function (raw {@link Expr} nodes, dropped before
 * for functions), and §3.2 pure VALUE subtrees memoise once per dataset run through
 * {@link net.cumba.corej.core.exec.ExpressionResultCache} (the replacement of the single execution
 * the since-retired {@code LazyValue} gave), shared across rules over the same table.
 */
class CallableSurfacePhase3Test
{

    private static Expr ref(String n)
    {
        return new Expr.Ref(n, OperandKind.COLUMN);
    }


    private static EvaluationContext ctx(IDataTable table, ExpressionResultCache cache)
    {
        return EvaluationContext.builder().table(table).exprCache(cache)
                .evaluationDomain(Domain.ROW).build();
    }


    private static BitSet eval(Expr e, EvaluationContext context)
    {
        return ExprCompiler.compile(e).evaluate(EvalRun.fullRange(context));
    }


    @Test
    void kwargsReachABooleanFunction()
    {
        AtomicReference<Map<String, Expr>> seen = new AtomicReference<>();
        EvalFunction fn = new EvalFunction()
        {

            @Override
            public Object apply(EvalRun run, List<Vector> args)
            {
                return apply(run, args, Map.of());
            }


            @Override
            public Object apply(EvalRun run, List<Vector> args, Map<String, Expr> kwargs)
            {
                seen.set(kwargs);
                return new BitSet();
            }
        };
        // Phase 6b (D19a): a kwarg must name a DECLARED parameter — the pass-through of raw
        // Expr kwargs survives, but only for parameters the descriptor declares.
        FunctionRegistry.register(new FunctionDescriptor("kwarg_probe", List.of(
                Parameter.required("x", net.cumba.corej.core.expr.typed.ExprType.Unknown.UNKNOWN),
                Parameter.optional("mark",
                        net.cumba.corej.core.expr.typed.ExprType.Unknown.UNKNOWN)),
                FunctionKind.BOOLEAN, fn));
        try
        {
            IDataTable table = MockTable.of().col("VAR1", "a", "b").build();
            Expr mark = new Expr.Lit(Expr.LitKind.STRING, "M1");
            Expr call = new Expr.Call("kwarg_probe", List.of(ref("VAR1")), Map.of("mark", mark));
            eval(call, ctx(table, new ExpressionResultCache()));
            assertNotNull(seen.get(), "the kwargs-aware apply form must be invoked");
            assertEquals(mark, seen.get().get("mark"),
                    "kwargs arrive as the call's raw Expr nodes");
        }
        finally
        {
            FunctionRegistry.unregister("kwarg_probe");
        }
    }


    @Test
    void undeclaredKwargsAreRejectedNotSilentlyDropped()
    {
        // Phase 6b (D19a/D91e): before the one-descriptor model an unknown kwarg on a registered
        // function was silently DROPPED — the silent-disarming shape behind the record_count
        // namespace collision. Now argument binding runs first and an undeclared name is an error.
        AtomicInteger positional = new AtomicInteger();
        EvalFunction fn = (_, _) ->
        {
            positional.incrementAndGet();
            return new BitSet();
        };
        FunctionRegistry.register(new FunctionDescriptor("kwarg_blind",
                List.of(Parameter.required("x",
                        net.cumba.corej.core.expr.typed.ExprType.Unknown.UNKNOWN)),
                FunctionKind.BOOLEAN, fn));
        try
        {
            IDataTable table = MockTable.of().col("VAR1", "a", "b").build();
            Expr call = new Expr.Call("kwarg_blind", List.of(ref("VAR1")),
                    Map.of("mark", new Expr.Lit(Expr.LitKind.STRING, "M1")));
            var ex = org.junit.jupiter.api.Assertions.assertThrows(
                    net.cumba.corej.core.expr.ExpressionException.class,
                    () -> eval(call, ctx(table, new ExpressionResultCache())));
            assertTrue(ex.getMessage().contains("no parameter 'mark'"), ex.getMessage());
            assertEquals(0, positional.get(), "the function must not run on a failed binding");
        }
        finally
        {
            FunctionRegistry.unregister("kwarg_blind");
        }
    }


    @Test
    void pureValueSubtreeIsSharedAcrossRulesOverTheSameTable()
    {
        IDataTable table = MockTable.of().col("VAR1", "a", "B", "c").build();
        ExpressionResultCache cache = new ExpressionResultCache();

        // Rule 1: trim(VAR1) == "a". Both the boolean root and the pure value subtree
        // trim(VAR1) are cache-keyed. (Not upper(VAR1): since PLAN-corej-case-insensitive-compare
        // CI-Q1 a fold compared with a literal builds no folded vector at all —
        // FoldComparisonRecognitionTest.)
        Expr upper = new Expr.Call("trim", List.of(ref("VAR1")), Map.of());
        Expr rule1 = new Expr.Binary(Expr.BinOp.EQ, upper, new Expr.Lit(Expr.LitKind.STRING, "a"));
        BitSet first = eval(rule1, ctx(table, cache));
        assertEquals(1, first.cardinality(), "row 0 ('a') violates trim(VAR1)=='a'");
        int afterRule1 = cache.size();
        assertTrue(afterRule1 >= 2,
                "boolean root AND the pure value subtree are both cached, got " + afterRule1);

        // Rule 2: a DIFFERENT boolean root sharing the same value subtree — the trim(VAR1)
        // entry is reused, so exactly one new (boolean) entry appears. This is the single
        // execution the retired LazyValue gave, across rules.
        Expr rule2 = new Expr.Binary(Expr.BinOp.EQ,
                new Expr.Call("trim", List.of(ref("VAR1")), Map.of()),
                new Expr.Lit(Expr.LitKind.STRING, "B"));
        BitSet second = eval(rule2, ctx(table, cache));
        assertEquals(1, second.cardinality(), "row 1 ('B') violates trim(VAR1)=='B'");
        assertEquals(afterRule1 + 1, cache.size(),
                "only the new boolean root is added - the value subtree entry is shared");
    }


    @Test
    void cachedAndUncachedValueRunsAgree()
    {
        IDataTable table = MockTable.of().col("VAR1", "x", "", "Z").build();
        Expr rule = new Expr.Binary(Expr.BinOp.EQ,
                new Expr.Call("upper", List.of(ref("VAR1")), Map.of()),
                new Expr.Lit(Expr.LitKind.STRING, "X"));
        BitSet cached = eval(rule, ctx(table, new ExpressionResultCache()));
        BitSet uncached = ExprCompiler.compile(rule)
                .evaluate(EvalRun.fullRange(EvaluationContext.builder().table(table).build()));
        assertEquals(uncached, cached, "the memoised path is behaviour-identical");
    }

}
