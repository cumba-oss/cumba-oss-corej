package net.cumba.corej.core.expr.eval;

import static net.cumba.corej.core.expr.eval.UntypedProjectionPins.constant;
import static net.cumba.corej.core.expr.eval.UntypedProjectionPins.invoke;
import static net.cumba.corej.core.expr.eval.UntypedProjectionPins.perRow;
import static net.cumba.corej.core.expr.eval.UntypedProjectionPins.type;
import static net.cumba.corej.core.expr.eval.UntypedProjectionPins.unchecked;

import java.util.List;
import net.cumba.datatable.values.DataValueDouble;
import net.cumba.datatable.values.DataValueString;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.MissingValue;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * ⭐ {@code PLAN-retire-untyped-resolved-view} F2 — <b>membership and member sets</b>: the member
 * folds over a constant's member value or a row's value (a missing member keeps its identity, a
 * missing operand is "no member"), and the readers of the retired wrapper {@code Minus.rawOperand}
 * — each driven here through its caller with every shape in both vector forms, plus the absent
 * operand ({@code null}) and the zero-row non-constant table the wrapper answered {@code null} for
 * (residue (3): an absent optional parameter is the reader's default). Roster recorded at
 * {@code cumba-corej} {@code d275606e}.
 *
 * <p>
 * Reached here: {@code Minus.listOnly}, {@code ListFunctionSupport.staticStrings} /
 * {@code staticString} (both overloads), {@code CaseFold.caseSensitive},
 * {@code BuiltinFunctions.negativeFlag}, {@code ScalarMetadataFunctions.staticInteger},
 * {@code DictionaryFunctions.typeOf}, {@code OrderedLists.collapseRuns} / {@code isIncreasing},
 * {@code ExprCompiler.boundMembership} (scalar and list probe), {@code temporalBoundMembership}
 * (its per-row {@code RowMembers.at}), {@code vlmListMembership}'s probe,
 * {@code Primitives.foldMembership}, {@code containsAny}'s needle list,
 * {@code Primitives.listMembership}. ⚑ Not reached at unit level (an expression is their only
 * entry): {@code compileTupleMembership}'s tuple key and its {@code ConstVector} member read, and
 * {@code temporalListMembership}'s constant member set — the factory proof (recorded at
 * {@code d275606e} before the projections' retirement, plan status file) showed that a constant's
 * member value was exactly its carrier's projection for every factory, so their migration to the
 * carrier keeps the set.
 * </p>
 *
 * <p>
 * ⭐ <b>The numeric cell member keeps its exact value</b> ({@code PLAN-in-cell-member-exact-value},
 * D84, D81): a sub-floor member cell {@code 5e-14} (rendered {@code "0"}) against a probe
 * {@code 0.0} answers {@code in} false, as {@code ==} does — the {@code subFloor} line, which
 * pinned the text answer as that plan's residual until it landed; the DOUBLE {@code 42} line agrees
 * under both readings and stays the green control, and the member set still holds the cell's text
 * {@code "0"} for its textual readers.
 * </p>
 */
class UntypedProjectionF2MembersPinTest
{

    @Test
    void theMemberFoldsAndTheWrapperReadersKeepTheirAnswers() throws Exception
    {
        UntypedProjectionPins pins = new UntypedProjectionPins("F2Members");
        Class<?> minus = type("net.cumba.corej.core.exec.Minus");
        Class<?> support = type("net.cumba.corej.core.exec.ListFunctionSupport");
        Class<?> scalarMeta = type("net.cumba.corej.core.exec.ScalarMetadataFunctions");
        Class<?> dictionary = type("net.cumba.corej.core.exec.DictionaryFunctions");
        Class<?> builtins = type("net.cumba.corej.core.expr.eval.spi.BuiltinFunctions");
        Class<?>[] vr =
        {
                Vector.class, int.class
        };
        Class<?>[] vrss =
        {
                Vector.class, int.class, String.class, String.class
        };
        wrapper(pins, "Minus.listOnly",
                (v, rows) -> unchecked(() -> invoke(minus, "listOnly", new Class<?>[]
                {
                        Vector.class, int.class, String.class, String.class, String.class
                }, null, v, rows, "f", "x", "set difference")));
        wrapper(pins, "ListFunctionSupport.staticStrings",
                (v, rows) -> unchecked(() -> invoke(support, "staticStrings", vr, null, v, rows)));
        wrapper(pins, "ListFunctionSupport.staticStrings[checked]", (v, rows) -> unchecked(
                () -> invoke(support, "staticStrings", vrss, null, v, rows, "f", "p")));
        wrapper(pins, "ListFunctionSupport.staticString",
                (v, rows) -> unchecked(() -> invoke(support, "staticString", vr, null, v, rows)));
        wrapper(pins, "ListFunctionSupport.staticString[checked]", (v, rows) -> unchecked(
                () -> invoke(support, "staticString", vrss, null, v, rows, "f", "p")));
        wrapper(pins, "CaseFold.caseSensitive", CaseFold::caseSensitive);
        wrapper(pins, "BuiltinFunctions.negativeFlag",
                (v, rows) -> unchecked(() -> invoke(builtins, "negativeFlag", vr, null, v, rows)));
        wrapper(pins, "ScalarMetadataFunctions.staticInteger", (v,
                rows) -> unchecked(() -> invoke(scalarMeta, "staticInteger", vr, null, v, rows)));
        wrapper(pins, "DictionaryFunctions.typeOf",
                (v, rows) -> unchecked(() -> invoke(dictionary, "typeOf", vr, null, v, rows)));
        Class<?> ordered = type("net.cumba.corej.core.exec.OrderedLists");
        pins.each("OrderedLists.collapseRuns",
                v -> unchecked(() -> invoke(ordered, "collapseRuns", new Class<?>[]
                {
                        Vector.class, int.class
                }, null, v, 1)));
        pins.each("OrderedLists.isIncreasing",
                v -> unchecked(() -> invoke(ordered, "isIncreasing", new Class<?>[]
                {
                        Vector.class, int.class
                }, null, v, 1)));
        Vector probe = constant("a");
        Vector listProbe = constant(List.of("a"));
        pins.each("ExprCompiler.boundMembership[scalar]",
                v -> ExprCompiler.boundMembership(probe, v, 1, false, false));
        pins.each("ExprCompiler.boundMembership[list]",
                v -> ExprCompiler.boundMembership(listProbe, v, 1, false, true));
        Vector datum = perRow(new DataValueString("2020-01-15"));
        pins.each("ExprCompiler.temporalBoundMembership[date]",
                v -> ExprCompiler.temporalBoundMembership(datum, v, 1, false, false));
        pins.each("ExprCompiler.vlmListMembership[probe]",
                v -> ExprCompiler.vlmListMembership(v, constant(List.of("a")), 1, false, true));
        pins.each("Primitives.foldMembership",
                v -> Primitives.foldMembership(constant("A"), v, true, 1, false));
        pins.each("Primitives.containsAny[list]",
                v -> Primitives.containsAny(constant("xabc"), v, 1, false));
        Primitives.MemberSet members = Primitives.MemberSet.of(List.of("a", MissingValue.MIS_A));
        pins.each("Primitives.listMembership",
                v -> Primitives.listMembership(v, members, 1, false));
        // PLAN-in-cell-member-exact-value (class javadoc): a numeric cell member against a numeric
        // probe by its exact value — the sub-floor pair (false, as ==) and the agreeing DOUBLE 42
        for (double[] pair : new double[][]
        {
                {
                        5e-14, 0.0
                },
                {
                        42.0, 42.0
                }
        })
        {
            String tag = pair[0] == 42.0 ? "double42" : "subFloor";
            ConstVector member = ConstVector.ofCell(DataValueType.DOUBLE,
                    new DataValueDouble(pair[0]));
            Vector numericProbe = perRow(new DataValueDouble(pair[1]));
            pins.line("ExprCompiler.boundMembership[" + tag + "]", "member cell in probe",
                    () -> ExprCompiler.boundMembership(numericProbe, member, 1, false, false));
        }
        // CM-3: the member set keeps the sub-floor cell's text; only the numeric arm reads its
        // value
        org.junit.jupiter.api.Assertions.assertEquals(java.util.Set.of("0"),
                ExprCompiler
                        .memberSetOf(ConstVector
                                .ofCell(DataValueType.DOUBLE, new DataValueDouble(5e-14)).typed())
                        .present(),
                "present() still holds the cell's text \"0\"");
        pins.assertGolden();
    }


    /** A reader of the retired wrapper: every shape, the absent operand and a zero-row table. */
    private static void wrapper(UntypedProjectionPins pins, String site,
            java.util.function.BiFunction<@Nullable Vector, Integer, @Nullable Object> reader)
    {
        pins.each(site, v -> reader.apply(v, 1));
        pins.line(site, "absent", () -> reader.apply(null, 1));
        pins.line(site, "zero-row:s:abc", () -> reader.apply(UntypedProjectionPins.rows("abc"), 0));
        pins.line(site, "zero-row-const:s:abc", () -> reader.apply(constant("abc"), 0));
    }
}
