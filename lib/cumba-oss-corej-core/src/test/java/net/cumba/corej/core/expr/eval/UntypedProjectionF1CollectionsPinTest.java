package net.cumba.corej.core.expr.eval;

import static net.cumba.corej.core.expr.eval.UntypedProjectionPins.constant;
import static net.cumba.corej.core.expr.eval.UntypedProjectionPins.invoke;
import static net.cumba.corej.core.expr.eval.UntypedProjectionPins.type;
import static net.cumba.corej.core.expr.eval.UntypedProjectionPins.unchecked;

import java.lang.reflect.Proxy;
import java.util.BitSet;
import java.util.List;
import java.util.Set;
import net.cumba.datatable.IDataTable;
import org.junit.jupiter.api.Test;

/**
 * ⭐ {@code PLAN-retire-untyped-resolved-view} F1 — the <b>collection probes</b>: sites that asked
 * the untyped projection {@code instanceof Collection} (a missing being "not a list") and now ask
 * {@code missing() == null && present() instanceof Collection}. Every site below is driven with
 * every shape in both vector forms ({@link UntypedProjectionPins}); the roster is today's answer,
 * recorded at {@code cumba-corej} {@code d275606e}.
 *
 * <p>
 * Reached here: {@code FindingIdentity.PerRowBinding.identityAt}, {@code ListArgument.holdsList}
 * (the constant and the per-row arm), the element-wise lift's constant-list and per-row list arms
 * ({@code upper}), {@code ExprCompiler.asMemberLists}, {@code decidePerRow} (constant and per-row),
 * {@code vlmListMembership}'s list operand, {@code listAccessorSet}, {@code anyElementMembership}'s
 * probe, {@code Primitives.membershipOperand}, {@code containsAny}'s refusal of a list at
 * {@code x}, {@code notContainsAllTokens}. ⚑ Not reached at unit level (a rule run is their only
 * entry): {@code GroupReadTable}'s value-key list refusal and {@code RuleRunner}'s per-row binding
 * rendering — their evidence is their existing suites and the findings snapshot.
 * </p>
 */
class UntypedProjectionF1CollectionsPinTest
{

    private static final EvalRun ONE = EvalRun.ofRowCount(1);

    @Test
    void theCollectionProbesKeepTheirAnswers() throws Exception
    {
        UntypedProjectionPins pins = new UntypedProjectionPins("F1Collections");
        Class<?> perRowBinding = type("net.cumba.corej.core.exec.FindingIdentity$PerRowBinding");
        pins.each("FindingIdentity.identityAt", v -> unchecked(() ->
        {
            var ctor = perRowBinding.getDeclaredConstructor(Vector.class);
            ctor.setAccessible(true);
            return invoke(perRowBinding, "identityAt", new Class<?>[]
            {
                    IDataTable.class, int.class
            }, ctor.newInstance(v), null, 0);
        }));
        pins.each("ListArgument.holdsList", v -> ListArgument.holdsList(v, 1));
        pins.each("ElementwiseLift[upper]",
                v -> FunctionRegistryCalls.resolve("upper").apply(ONE, List.of(v)));
        pins.each("ExprCompiler.asMemberLists", v -> unchecked(() ->
        {
            ExprCompiler.ValuePlan plan = _ -> v;
            ExprCompiler.ValuePlan lists = (ExprCompiler.ValuePlan) invoke(ExprCompiler.class,
                    "asMemberLists", new Class<?>[]
            {
                    ExprCompiler.ValuePlan.class
            }, null, plan);
            return java.util.Objects.requireNonNull(lists).eval(ONE);
        }));
        // the scalar plan answers {0}, the list plan {} — the answer names the arm chosen
        ExprProgram.BoolPlan scalar = _ -> bits(0);
        ExprProgram.BoolPlan list = _ -> new BitSet();
        pins.each("ExprCompiler.decidePerRow",
                v -> unchecked(() -> invoke(ExprCompiler.class, "decidePerRow", new Class<?>[]
                {
                        EvalRun.class, Vector.class, ExprProgram.BoolPlan.class,
                        ExprProgram.BoolPlan.class
                }, null, ONE, v, scalar, list)));
        pins.each("ExprCompiler.vlmListMembership[listVec]",
                v -> ExprCompiler.vlmListMembership(constant("a"), v, 1, false, false));
        pins.each("ExprCompiler.listAccessorSet", v -> ExprCompiler.listAccessorSet(_ -> v, ONE));
        Class<?> rowElementTest = type(
                "net.cumba.corej.core.expr.eval.ExprCompiler$RowElementTest");
        Object anyElement = Proxy.newProxyInstance(rowElementTest.getClassLoader(), new Class<?>[]
        {
                rowElementTest
        }, (_, m, _) -> "holds".equals(m.getName()));
        pins.each("ExprCompiler.anyElementMembership", v -> unchecked(
                () -> invoke(ExprCompiler.class, "anyElementMembership", new Class<?>[]
                {
                        Vector.class, int.class, boolean.class, rowElementTest
                }, null, v, 1, false, anyElement)));
        Class<?> mode = type("net.cumba.corej.core.expr.eval.Primitives$SubstringMode");
        Object contains = mode.getEnumConstants()[0];
        pins.each("Primitives.membershipOperand",
                v -> unchecked(() -> invoke(Primitives.class, "membershipOperand", new Class<?>[]
                {
                        Vector.class, int.class, mode
                }, null, v, 0, contains)));
        pins.each("Primitives.containsAny[x]",
                v -> Primitives.containsAny(v, constant(List.of("a")), 1, false));
        pins.each("Primitives.notContainsAllTokens",
                v -> Primitives.notContainsAllTokens(v, Set.of("a"), 1, false));
        pins.assertGolden();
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
}
