package net.cumba.corej.core.expr.eval;

import static net.cumba.corej.core.expr.eval.UntypedProjectionPins.constant;
import static net.cumba.corej.core.expr.eval.UntypedProjectionPins.invoke;
import static net.cumba.corej.core.expr.eval.UntypedProjectionPins.type;
import static net.cumba.corej.core.expr.eval.UntypedProjectionPins.unchecked;

import java.util.List;
import net.cumba.corej.core.exec.JoinedRowFold;
import org.junit.jupiter.api.Test;

/**
 * ⭐ {@code PLAN-retire-untyped-resolved-view} F6 — the <b>SPI / builtin / scalar payloads</b>:
 * registry functions and helpers that test or pass on a present payload ({@code Number},
 * {@code Boolean}, a list, a label template, a substring needle); they now read {@code present()}
 * behind the missing gate (a {@code requireNonNull} site's gate is {@code present()} itself). Every
 * site below is driven with every shape in both vector forms; roster recorded at
 * {@code cumba-corej} {@code d275606e}.
 *
 * <p>
 * Reached here: {@code count} and {@code available} (registry), {@code BuiltinFunctions.selected} /
 * {@code constString} / {@code scalarText}, the element-wise lift's layout and folded result
 * ({@code upper}, {@code ElementwiseLift.Flat.of}), {@code ExprCompiler.reduceBoundAnswer},
 * {@code ListVector.memberCell}, {@code Primitives.isNumberPayload} / {@code targetAsDouble} /
 * {@code targetString}, the label-template scan and the substring needle scan. ⚑ Not reached at
 * unit level: {@code ExprCompiler.compileStringPart} (an expression's string-part plan) — its
 * evidence is its suite and the findings snapshot.
 * </p>
 */
class UntypedProjectionF6PayloadsPinTest
{

    private static final EvalRun ONE = EvalRun.ofRowCount(1);

    @Test
    void thePayloadReadersKeepTheirAnswers() throws Exception
    {
        UntypedProjectionPins pins = new UntypedProjectionPins("F6Payloads");
        pins.each("BuiltinFunctions[count]",
                v -> FunctionRegistryCalls.resolve("count").apply(ONE, List.of(v)));
        pins.each("BuiltinFunctions[available]",
                v -> FunctionRegistryCalls.resolve("available").apply(ONE, List.of(v)));
        Class<?> builtins = type("net.cumba.corej.core.expr.eval.spi.BuiltinFunctions");
        pins.eachCarrier("BuiltinFunctions.selected",
                tv -> unchecked(() -> invoke(builtins, "selected", new Class<?>[]
                {
                        TypedValue.class
                }, null, tv)));
        pins.each("BuiltinFunctions.constString",
                v -> unchecked(() -> invoke(builtins, "constString", new Class<?>[]
                {
                        Vector.class
                }, null, v)));
        pins.each("BuiltinFunctions.scalarText",
                v -> unchecked(() -> invoke(builtins, "scalarText", new Class<?>[]
                {
                        Vector.class
                }, null, v)));
        pins.each("ElementwiseLift[upper]",
                v -> FunctionRegistryCalls.resolve("upper").apply(ONE, List.of(v)));
        Class<?> flat = type("net.cumba.corej.core.expr.eval.ElementwiseLift$Flat");
        pins.each("ElementwiseLift.Flat.of", v -> unchecked(() ->
        {
            Object layout = invoke(flat, "of", new Class<?>[]
            {
                    Vector.class, int.class, String.class
            }, null, v, 1, "f");
            return layout == null ? "no list row" : "a list row";
        }));
        Class<?> lift = type("net.cumba.corej.core.expr.eval.ElementwiseLift");
        pins.eachCarrier("ElementwiseLift.result",
                tv -> unchecked(() -> invoke(lift, "result", new Class<?>[]
                {
                        TypedValue.class, Object.class
                }, null, tv, "original")));
        pins.each("ExprCompiler.reduceBoundAnswer",
                v -> unchecked(() -> invoke(ExprCompiler.class, "reduceBoundAnswer", new Class<?>[]
                {
                        JoinedRowFold.Quantifier.class, Vector.class, String.class, String.class,
                        int.class
                }, null, JoinedRowFold.Quantifier.ANY, v, "$b", "any", 1)));
        pins.eachCarrier("ListVector.memberCell",
                tv -> unchecked(() -> invoke(ListVector.class, "memberCell", new Class<?>[]
                {
                        TypedValue.class
                }, null, tv)));
        pins.eachCarrier("Primitives.isNumberPayload",
                tv -> unchecked(() -> invoke(Primitives.class, "isNumberPayload", new Class<?>[]
                {
                        TypedValue.class
                }, null, tv)));
        pins.eachCarrier("Primitives.targetAsDouble", Primitives::targetAsDouble);
        pins.eachCarrier("Primitives.targetString", Primitives::targetString);
        Vector label = constant("Visit 1");
        pins.each("Primitives.matchesLabelTemplate[template]",
                v -> Primitives.matchesLabelTemplate(label, v, 1));
        Class<?> mode = type("net.cumba.corej.core.expr.eval.Primitives$SubstringMode");
        Vector text = constant("xabcx");
        for (Object m : mode.getEnumConstants())
        {
            pins.each("Primitives.substring[" + m + ",needle]",
                    v -> unchecked(() -> invoke(Primitives.class, "substring", new Class<?>[]
                    {
                            Vector.class, Vector.class, int.class, mode, boolean.class
                    }, null, text, v, 1, m, false)));
        }
        pins.assertGolden();
    }
}
