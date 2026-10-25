package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import java.util.BitSet;
import java.util.List;
import java.util.Map;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.exec.ExecCalls;
import net.cumba.corej.core.exec.ExpressionResultCache;
import net.cumba.corej.core.exec.JoinLookup;
import net.cumba.corej.core.expr.OperandKind;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * Phase 3 of {@code plans/done/PLAN-dataset-expression-cache.md}: the {@link ExprCompiler} caching
 * decorator. Verifies that a pure boolean leaf is cached, that the stored {@link BitSet} is cloned
 * on read (so an enclosing in-place flip cannot corrupt it), that the §3.6 gate and the
 * {@code null}-cache fast path disable caching, and — the correctness gate — that a cached run and
 * a cache-disabled run produce <b>identical</b> results.
 */
class ExprCompilerCacheTest
{

    private static Expr ref(String n)
    {
        return new Expr.Ref(n, OperandKind.COLUMN);
    }


    private static Expr call(String n, Expr... a)
    {
        return new Expr.Call(n, List.of(a), Map.of());
    }


    private static EvaluationContext ctx(IDataTable table, @Nullable ExpressionResultCache cache,
            Domain domain, Map<String, JoinLookup> joins)
    {
        return EvaluationContext.builder().table(table).exprCache(cache).evaluationDomain(domain)
                .mergedView(ExecCalls.joinsView(joins)).build();
    }


    private static BitSet eval(Expr e, EvaluationContext context)
    {
        return ExprCompiler.compile(e).evaluate(EvalRun.fullRange(context));
    }


    @Test
    void purePredicateIsCachedAndClonedOnRead()
    {
        IDataTable table = MockTable.of().col("VAR1", "a", "", "c").build();
        ExpressionResultCache cache = new ExpressionResultCache();
        Expr leaf = call("empty", ref("VAR1"));

        BitSet first = eval(leaf, ctx(table, cache, Domain.ROW, Map.of()));
        assertEquals(1, cache.size(), "the pure leaf should be cached once");

        // Corrupt the returned BitSet — a clone-on-read cache must shrug this off.
        BitSet expected = (BitSet) first.clone();
        first.flip(0, 3);

        BitSet second = eval(leaf, ctx(table, cache, Domain.ROW, Map.of()));
        assertEquals(expected, second, "the cached entry must not be corrupted by a consumer");
        assertEquals(1, cache.size());
    }


    @Test
    void cachedRunEqualsCacheDisabledRun()
    {
        IDataTable table = MockTable.of().col("VAR1", "a", "", "c").colDouble("N", 1.0, 5.0, 9.0)
                .build();
        List<Expr> leaves = List.of(call("empty", ref("VAR1")),
                new Expr.Not(call("empty", ref("VAR1"))),
                new Expr.Binary(Expr.BinOp.GT, ref("N"), new Expr.Lit(Expr.LitKind.NUMBER, 4.0)),
                new Expr.And(List.of(new Expr.Not(call("empty", ref("VAR1"))),
                        new Expr.Binary(Expr.BinOp.GT, ref("N"),
                                new Expr.Lit(Expr.LitKind.NUMBER, 4.0)))),
                new Expr.Not(call("empty", ref("VAR1"))));
        for (Expr leaf : leaves)
        {
            BitSet cached = eval(leaf,
                    ctx(table, new ExpressionResultCache(), Domain.ROW, Map.of()));
            BitSet uncached = eval(leaf, ctx(table, null, Domain.ROW, Map.of()));
            assertEquals(uncached, cached, "cached vs uncached must match for " + leaf);
        }
    }


    @Test
    void gateDeclinesAVariableCursorDomain()
    {
        IDataTable table = MockTable.of().col("VAR1", "a", "", "c").build();
        ExpressionResultCache cache = new ExpressionResultCache();
        Expr leaf = call("empty", ref("VAR1"));
        BitSet result = eval(leaf, ctx(table, cache, Domain.VARIABLE, Map.of()));
        assertEquals(0, cache.size(), "a variable-cursor domain must not populate the cache");
        assertEquals(eval(leaf, ctx(table, null, Domain.VARIABLE, Map.of())), result);
    }


    @Test
    void gateDeclinesWhenJoinsPresent()
    {
        IDataTable table = MockTable.of().col("VAR1", "a", "", "c").build();
        ExpressionResultCache cache = new ExpressionResultCache();
        BitSet result = eval(call("empty", ref("VAR1")),
                ctx(table, cache, Domain.ROW, Map.of("DM", mock(JoinLookup.class))));
        assertEquals(0, cache.size(), "a join-bearing rule must not populate the cache");
        assertEquals(
                eval(call("empty", ref("VAR1")),
                        ctx(table, null, Domain.ROW, Map.of("DM", mock(JoinLookup.class)))),
                result);
    }


    @Test
    void impureLeafIsNotCached()
    {
        IDataTable table = MockTable.of().col("VAR1", "a", "", "c").build();
        ExpressionResultCache cache = new ExpressionResultCache();
        // var_exists(...) reads the table schema -> not in the pure allow-list -> never cached.
        eval(call("var_exists", ref("VAR1")), ctx(table, cache, Domain.ROW, Map.of()));
        assertEquals(0, cache.size());
    }


    @Test
    void cacheIsReusedAcrossSeparatelyCompiledPrograms()
    {
        // Mirrors two different rules authoring the same pure leaf against one dataset: the second
        // program must hit the first's entry and return a correct, independent (cloned) BitSet.
        IDataTable table = MockTable.of().col("VAR1", "a", "", "c").build();
        ExpressionResultCache cache = new ExpressionResultCache();
        BitSet a = ExprCompiler.compile(call("empty", ref("VAR1")))
                .evaluate(EvalRun.fullRange(ctx(table, cache, Domain.ROW, Map.of())));
        BitSet b = ExprCompiler.compile(call("empty", ref("VAR1")))
                .evaluate(EvalRun.fullRange(ctx(table, cache, Domain.ROW, Map.of())));
        assertEquals(1, cache.size(), "the two programs must share one cache entry");
        assertEquals(a, b);
        a.flip(0, 3); // corrupt the first result -> the second (already returned) is independent
        assertEquals(eval(call("empty", ref("VAR1")), ctx(table, null, Domain.ROW, Map.of())), b);
    }


    /**
     * {@code PLAN-corej-memory-footprint} §2.3, latent defect 1: the key carries no run range, and
     * a broadcast fold ({@code NativeExprEvaluator.evaluateBroadcast}, one synthetic row) of a pure
     * subtree stored its one-row result under the whole-table key, which the next whole-table
     * reader was then served: {@code {0}} instead of {@code {0, 1, 2}}.
     */
    @Test
    void aBroadcastFoldNeverServesAWholeTableReader()
    {
        IDataTable table = MockTable.of().col("VAR1", "a", "b", "c").build();
        ExpressionResultCache cache = new ExpressionResultCache();
        EvaluationContext context = ctx(table, cache, Domain.ROW, Map.of());
        Expr leaf = new Expr.Binary(Expr.BinOp.EQ, call("upper", str("a")), str("A"));
        assertTrue(NativeExprEvaluator.evaluateBroadcast(leaf, context));
        BitSet all = new BitSet();
        all.set(0, 3);
        assertEquals(all, NativeExprEvaluator.evaluate(leaf, context),
                "the whole-table run reads every row, not the fold's synthetic one");
    }


    /**
     * The value side of the same defect: a one-row computed vector stored by the fold was served to
     * a whole-table reader, which read past its end.
     */
    @Test
    void aBroadcastFoldNeverServesAWholeTableValueReader()
    {
        IDataTable table = MockTable.of().col("VAR1", "a", "b", "c").build();
        ExpressionResultCache cache = new ExpressionResultCache();
        EvaluationContext context = ctx(table, cache, Domain.ROW, Map.of());
        // trim, not upper: `upper(X) == "A"` compiles to the case-fold comparison, which never
        // evaluates upper(X) as a vector
        Expr trimmed = call("trim", ref("VAR1"));
        assertTrue(NativeExprEvaluator
                .evaluateBroadcast(new Expr.Binary(Expr.BinOp.EQ, trimmed, str("a")), context));
        BitSet expected = new BitSet();
        expected.set(1);
        assertEquals(expected, NativeExprEvaluator
                .evaluate(new Expr.Binary(Expr.BinOp.EQ, trimmed, str("b")), context));
    }


    /** A whole-table reader still caches: the bypass is for partial runs only. */
    @Test
    void aWholeTableRunIsStillCached()
    {
        IDataTable table = MockTable.of().col("VAR1", "a", "b", "c").build();
        ExpressionResultCache cache = new ExpressionResultCache();
        EvaluationContext context = ctx(table, cache, Domain.ROW, Map.of());
        NativeExprEvaluator.evaluate(
                new Expr.Binary(Expr.BinOp.EQ, call("upper", ref("VAR1")), str("B")), context);
        assertTrue(cache.size() >= 1, "the whole-table run stores its pure subtree");
    }


    private static Expr str(String s)
    {
        return new Expr.Lit(Expr.LitKind.STRING, s);
    }


    @Test
    void nullCacheIsANoOp()
    {
        IDataTable table = MockTable.of().col("VAR1", "a", "", "c").build();
        // Must not throw; behaves exactly like the uncached engine.
        BitSet result = eval(call("empty", ref("VAR1")), ctx(table, null, Domain.ROW, Map.of()));
        assertEquals(eval(call("empty", ref("VAR1")), ctx(table, null, Domain.ROW, Map.of())),
                result);
    }

}
