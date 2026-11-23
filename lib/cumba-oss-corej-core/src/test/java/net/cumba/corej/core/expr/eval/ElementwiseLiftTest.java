package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import net.cumba.corej.core.expr.RuleDefinitionException;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;
import net.cumba.datatable.values.MissingValue;
import org.junit.jupiter.api.Test;

/**
 * The mechanics of {@link ElementwiseLift} ({@code PLAN-elementwise-list-functions} §3.6, runbook
 * W1a E4), one test per case, on the {@code upper} kernel and on a synthetic two-argument kernel:
 * the K column-wide calls over a {@link ListVector} (input order — the planted control reverses
 * it), the one call over a broadcast list, the flattened per-row lift with its regrouping and
 * row-expanded other arguments, the scalar pass-through, the element representations (a missing
 * element's identity, a nested list's rendering) and purity (a context-free run).
 */
class ElementwiseLiftTest
{

    private static final EvalFunction UPPER = Objects
            .requireNonNull(Objects.requireNonNull(FunctionRegistry.descriptor("upper")).fn());

    /** {@code a/b}: a two-argument kernel reading both arguments per row. */
    private static final EvalFunction JOIN = (run, args) -> new ComputedVector(run.rowCount(),
            DataValueType.STRING, row ->
            {
                Vector x = args.get(0);
                Vector y = args.get(1);
                return x.value(row).missing() != null ? x.value(row).cell()
                        : x.asString(row) + "/" + y.asString(row);
            });

    private static ComputedVector rows(Object... values)
    {
        return new ComputedVector(values.length, DataValueType.STRING, row -> values[row]);
    }


    private static List<String> texts(TypedValue tv)
    {
        List<String> out = new ArrayList<>();
        for (Object o : (List<?>) Objects.requireNonNull(tv.present()))
        {
            out.add(o instanceof IDataValue cell ? cell.getValueAsString() : String.valueOf(o));
        }
        return out;
    }


    private static Vector apply(EvalFunction fn, int rows, Vector... args)
    {
        return (Vector) fn.apply(EvalRun.ofRowCount(rows), List.of(args));
    }

    // ------------------------------------------------------------------ case 2: ListVector


    @Test
    void aListVectorIsLiftedAsKColumnWideCallsInInputOrder()
    {
        AtomicInteger aCalls = new AtomicInteger();
        ComputedVector a = new ComputedVector(2, DataValueType.STRING, row ->
        {
            aCalls.incrementAndGet();
            return row == 0 ? "a1" : "a2";
        });
        ListVector in = new ListVector(2,
                List.of(a, rows("b1", DataValues.missing(MissingValue.MIS_A))));

        ListVector out = assertInstanceOf(ListVector.class, apply(UPPER, 2, in));

        assertEquals(2, out.size(), "K element vectors, one per input element vector");
        assertEquals(List.of("A1", "B1"), texts(out.value(0)), "input order");
        assertEquals("A2", texts(out.value(1)).get(0));
        // the missing member stays at its position as its own missing (Q5, identity kept)
        IDataValue member = (IDataValue) ((List<?>) Objects.requireNonNull(out.value(1).present()))
                .get(1);
        assertSame(MissingValue.MIS_A, TypedValue.missingIdentityOf(member));
        assertEquals(2, aCalls.get(), "each element row produced once — no per-row list built");
    }

    // ------------------------------------------------------------------ case 3: broadcast list


    @Test
    void aBroadcastListIsOneConstantWithEveryElementFoldedAndAMissingElementKept()
    {
        MissingValue missing = MissingValue.MIS_A;
        ConstVector out = assertInstanceOf(ConstVector.class,
                apply(UPPER, 0, ConstVector.of(List.of("a", missing, "b"))));
        List<?> folded = (List<?>) out.typed().present();
        assertEquals(List.of("A", missing, "B"), folded);
        assertSame(missing, folded.get(1), "the original element, not a re-wrapped missing");
        // an empty list folds to an empty list (Q6); a missing constant is handed through
        assertEquals(List.of(),
                ((ConstVector) apply(UPPER, 0, ConstVector.of(List.of()))).typed().present());
        ConstVector none = ConstVector.computedMissing();
        assertSame(none, apply(UPPER, 0, none));
        // a nested element is the rule's ERROR (Q7, runbook W4 E7a): a lift reaches one level
        // only - before, the fold applied to its rendering ("[A, B]")
        RuleDefinitionException nested = assertThrows(RuleDefinitionException.class,
                () -> apply(UPPER, 0, ConstVector.of(List.of(List.of("a", "b"), "c"))));
        assertTrue(nested.getMessage().contains("argument 'x' of 'upper'"), nested.getMessage());
        assertTrue(nested.getMessage().contains("one list level only"), nested.getMessage());
    }


    @Test
    void aNestedElementInAPerRowListIsTheRulesError()
    {
        // case 4 (and the predicate path share the adapter): a row's element that is itself a
        // list - distinct([A, B])'s tuples - is the Q7 ERROR, never its rendering (E7a)
        RuleDefinitionException nested = assertThrows(RuleDefinitionException.class,
                () -> texts(apply(UPPER, 2, rows(List.of(List.of("a", "b")), "c")).value(0)));
        assertTrue(nested.getMessage().contains("one list level only"), nested.getMessage());
    }


    /**
     * The element representations the readers see (Pack CJ-2 W5, the RETVAL rows of the element
     * adapter, the per-row reader and the result): a nested list is handed to the membership and
     * {@code contains_any} readers as its rendering; a per-row list that is no {@link List} (a set)
     * is read in its own order; and a kernel answering a typed cell is carried in the list as that
     * very cell.
     */
    @Test
    void theElementRepresentationsAreTheRenderingTheIterationOrderAndTheKernelsCell()
    {
        TypedValue nested = ElementwiseLift.element(List.of("a", "b"), DataValueType.STRING);
        assertEquals("[a, b]", nested.present());
        Vector out = apply(UPPER, 2,
                rows(new java.util.LinkedHashSet<>(List.of("yes", "n")), "scalar"));
        assertEquals(List.of("YES", "N"), out.value(0).present());
        assertEquals("SCALAR", out.value(1).present());
        IDataValue cell = DataValues.of("X");
        EvalFunction typed = ElementwiseLift.lift("upper", (run,
                args) -> new ComputedVector(run.rowCount(), DataValueType.STRING, row -> cell));
        List<?> folded = (List<?>) ((ConstVector) apply(typed, 0,
                ConstVector.of(List.of("a", "b")))).typed().present();
        assertEquals(2, folded.size());
        assertSame(cell, folded.get(0), "the kernel's typed cell, carried as it is");
        assertSame(cell, folded.get(1));
    }

    // ------------------------------------------------------------------ Q4: other parameters


    @Test
    void aListAtAnotherParameterIsTheRulesErrorAtRunTime()
    {
        // Q4 (runbook W4 E6): every other parameter of a lifted function is scalar per row - a
        // list there, known only at run time, is the rule's ERROR, never a zip or a rendering
        EvalFunction join = ElementwiseLift.lift("join", JOIN);
        RuleDefinitionException constant = assertThrows(RuleDefinitionException.class,
                () -> apply(join, 1, rows("a"), ConstVector.of(List.of("1", "2"))));
        assertTrue(constant.getMessage().contains("not a list"), constant.getMessage());
        assertTrue(constant.getMessage().contains("lifted only at"), constant.getMessage());
        RuleDefinitionException perRow = assertThrows(RuleDefinitionException.class,
                () -> apply(join, 2, rows("a", "b"), rows("1", List.of("1", "2"))));
        assertTrue(perRow.getMessage().contains("not a list"), perRow.getMessage());
        // over a list at parameter 0 too
        assertThrows(RuleDefinitionException.class, () -> apply(join, 1,
                ConstVector.of(List.of("a", "b")), ConstVector.of(List.of("1", "2"))));
        // a registered function names its parameter
        EvalFunction substring = Objects.requireNonNull(
                Objects.requireNonNull(FunctionRegistry.descriptor("substring")).fn());
        RuleDefinitionException named = assertThrows(RuleDefinitionException.class,
                () -> apply(substring, 1, rows("abc"), ConstVector.of(List.of(1, 2))));
        assertTrue(named.getMessage().contains("argument 'start' of 'substring'"),
                named.getMessage());
        // scalars at the other parameters are the unchanged call
        assertEquals("a/1", apply(join, 1, rows("a"), ConstVector.of("1")).asString(0));
        // a synthetic lift (no registered descriptor) labels its parameters by position: the
        // lifted one 'x', the others '#<1-based slot>' (Pack CJ-2 W4)
        assertNull(FunctionRegistry.descriptor("lift_probe"));
        EvalFunction probe = ElementwiseLift.lift("lift_probe", JOIN);
        RuleDefinitionException positional = assertThrows(RuleDefinitionException.class,
                () -> apply(probe, 1, rows("a"), ConstVector.of(List.of("1", "2"))));
        assertEquals(
                "argument '#2' of 'lift_probe' takes one value per row, not a list - a list"
                        + " is lifted only at 'x' (parameter 0, element by element)",
                positional.getMessage());
    }


    @Test
    void aBroadcastListWithAPerRowOtherArgumentIsLiftedPerRow()
    {
        Vector out = apply(ElementwiseLift.lift("join", JOIN), 2, ConstVector.of(List.of("a", "b")),
                rows("1", "2"));
        assertInstanceOf(ComputedVector.class, out);
        assertEquals(List.of("a/1", "b/1"), texts(out.value(0)));
        assertEquals(List.of("a/2", "b/2"), texts(out.value(1)));
    }

    // ------------------------------------------------------------------ case 4: per-row list


    @Test
    void aPerRowListIsFlattenedLiftedOnceAndRegroupedPerRow()
    {
        AtomicInteger kernelCalls = new AtomicInteger();
        EvalFunction counting = ElementwiseLift.lift("upper", (run, args) ->
        {
            kernelCalls.incrementAndGet();
            return ElementwiseLift.kernelOf(UPPER).apply(run, args);
        });
        Vector in = rows(List.of("yes", "n"), "scalar", DataValues.missing(MissingValue.MIS_A),
                List.of("q", MissingValue.MIS), List.of());

        Vector out = apply(counting, 5, in);

        assertEquals(1, kernelCalls.get(), "the kernel runs once over the flattened range");
        assertEquals(List.of("YES", "N"), out.value(0).present());
        assertEquals("SCALAR", out.value(1).present(), "a scalar row answers as the scalar call");
        assertSame(MissingValue.MIS_A, out.value(2).missing(), "a missing row is that missing");
        List<?> row3 = (List<?>) Objects.requireNonNull(out.value(3).present());
        assertEquals("Q", row3.get(0));
        assertSame(MissingValue.MIS, row3.get(1), "a missing element is the original element");
        assertEquals(List.of(), out.value(4).present());
        assertEquals(DataValueType.STRING, out.declaredType());
    }


    @Test
    void theOtherArgumentsAreRowExpandedSoEveryElementReadsItsRowsValue()
    {
        Vector out = apply(ElementwiseLift.lift("join", JOIN), 3,
                rows(List.of("a", "b"), "s", List.of("c")), rows("1", "2", "3"));
        assertEquals(List.of("a/1", "b/1"), texts(out.value(0)));
        assertEquals("s/2", out.value(1).present());
        assertEquals(List.of("c/3"), texts(out.value(2)));
    }


    /**
     * The row-expanded other argument reads each element's own row whatever order the consumer
     * reads the rows in (Pack CJ-2 W6, the LOGIC rows of {@code Flat.rowOf}'s two cursor fast paths
     * and of {@code Flat.of}'s layout before the first list row): a backward read from the second
     * and from the last row, a forward read that skips a row, and a scalar row before the first
     * list row, which is one element wide.
     */
    @Test
    void theOtherArgumentReadsTheElementsOwnRowInAnyReadOrder()
    {
        EvalFunction join = ElementwiseLift.lift("join", JOIN);
        Vector backFromLast = apply(join, 3, rows(List.of("a", "b"), "s", List.of("c")),
                rows("1", "2", "3"));
        assertEquals(List.of("c/3"), texts(backFromLast.value(2)));
        assertEquals(List.of("a/1", "b/1"), texts(backFromLast.value(0)));
        Vector backFromSecond = apply(join, 3, rows(List.of("a", "b"), "s", List.of("c")),
                rows("1", "2", "3"));
        assertEquals("s/2", backFromSecond.value(1).present());
        assertEquals(List.of("a/1", "b/1"), texts(backFromSecond.value(0)));
        Vector skipping = apply(join, 3, rows(List.of("a", "b"), "s", List.of("c")),
                rows("1", "2", "3"));
        assertEquals(List.of("a/1", "b/1"), texts(skipping.value(0)));
        assertEquals(List.of("c/3"), texts(skipping.value(2)));
        assertEquals("s/2", skipping.value(1).present());
        Vector scalarFirst = apply(join, 2, rows("s", List.of("a", "b")), rows("1", "2"));
        assertEquals("s/1", scalarFirst.value(0).present());
        assertEquals(List.of("a/2", "b/2"), texts(scalarFirst.value(1)));
    }


    @Test
    void aPerRowVectorWithoutAnyListRowIsTheUnchangedKernelCall()
    {
        AtomicInteger kernelCalls = new AtomicInteger();
        EvalFunction counting = ElementwiseLift.lift("upper", (run, args) ->
        {
            kernelCalls.incrementAndGet();
            return ElementwiseLift.kernelOf(UPPER).apply(run, args);
        });
        Vector out = apply(counting, 3, rows("a", DataValues.missing(MissingValue.MIS), "c"));
        assertEquals(1, kernelCalls.get());
        assertEquals("A", out.value(0).present());
        assertSame(MissingValue.MIS, out.value(1).missing());
        assertEquals("C", out.value(2).present());
    }

    // ------------------------------------------------------------------ case 1 and the wrapper


    @Test
    void aScalarConstantIsTheUnchangedKernelCallAndTheWrapperIsIdempotent()
    {
        ConstVector folded = assertInstanceOf(ConstVector.class,
                apply(UPPER, 0, ConstVector.of("ab")));
        assertEquals("AB", folded.typed().present());
        assertTrue(ElementwiseLift.isLifted(UPPER), "the registry publishes the lifted function");
        EvalFunction kernel = ElementwiseLift.kernelOf(UPPER);
        assertFalse(ElementwiseLift.isLifted(kernel));
        assertSame(UPPER, ElementwiseLift.lift("upper", UPPER), "lifting a lifted function");
        assertSame(kernel, ElementwiseLift.kernelOf(kernel));
        // the kernel alone does NOT fold a list — the collection branch lives in the lift now
        ConstVector raw = assertInstanceOf(ConstVector.class,
                apply(kernel, 0, ConstVector.of(List.of("a", "b"))));
        assertEquals("[A, B]", raw.typed().present());
    }


    @Test
    void theLiftedCallIsContextFree()
    {
        // every case above ran under EvalRun.ofRowCount (a null context): a flagged kernel reads
        // run.rowCount() and its arguments only (§3.4 purity) — asserted once more on the K-call
        // path, which builds its own runs
        ListVector in = new ListVector(1, List.of(rows("x"), rows("y")));
        assertNull(EvalRun.ofRowCount(1).ctx());
        assertEquals(List.of("X", "Y"), texts(apply(UPPER, 1, in).value(0)));
    }


    /**
     * Runbook W2 fold (R5 B-LOW-2): a bare builtin operand whose static type is a list
     * ({@code library_variable_label_values}, stage A's {@code _values} / {@code _codes} row,
     * {@code StageAChecker.builtinOperandType}) survives the load-time canonicalisation as a
     * reference and reaches the compiler as a list value — so a lifted call over it is decided on
     * the vector (the element-wise lift), like its bound {@code $c} twin, never through the scalar
     * kernel that folded the list's rendering as one string.
     */
    @Test
    void aLiftedCallOverAListTypedBuiltinOperandLiftsLikeItsBoundTwin()
    {
        net.cumba.datatable.IDataTable t = net.cumba.datatable.testkit.MockTable.of().name("DS")
                .col("X", "1", "2").build();
        net.cumba.corej.core.exec.EvaluationContext ctx = net.cumba.corej.core.exec.EvaluationContext
                .builder().table(t).variables(java.util.Map.of("library_variable_label_values",
                        List.of("Ab", "Cd"), "$c", List.of("Ab", "Cd")))
                .build();
        net.cumba.corej.core.expr.ast.Expr builtin = net.cumba.corej.core.expr.MetadataOperandMapping
                .canonicalizeMetadataOperands(net.cumba.corej.core.expr.CheckExpressionParser
                        .parse("lower(library_variable_label_values)"));
        assertInstanceOf(net.cumba.corej.core.expr.ast.Expr.Ref.class,
                ((net.cumba.corej.core.expr.ast.Expr.Call) builtin).args().get(0),
                "the operand stays a reference after canonicalisation");
        Vector lifted = Objects.requireNonNull(ExprCompiler.evaluateValueExpression(builtin, ctx));
        Vector twin = Objects.requireNonNull(ExprCompiler.evaluateValueExpression(
                net.cumba.corej.core.expr.CheckExpressionParser.parse("lower($c)"), ctx));
        assertEquals(List.of("ab", "cd"), texts(twin.value(0)));
        assertEquals(texts(twin.value(0)), texts(lifted.value(0)),
                "each element folded, as the bound twin's");
    }

    // ------------------------------------------------------------------ NNL §1 at the lift


    /**
     * Register NNL §1 at the three places the lift reads a list it did not build (Pack CJ-2 W3): a
     * broadcast constant list — for a VALUE kernel and for a predicate — and a per-row list. A
     * {@code null} element is a producer defect and throws there, naming the lifted argument. The
     * constant lists are built with the record constructor, which skips {@link ConstVector#of}'s
     * own guard: the lift's guard is the one under test.
     */
    @Test
    void aNullElementInTheListArgumentIsRefusedNamingTheLiftedArgument()
    {
        List<Object> defective = java.util.Arrays.asList("a", null);
        String expected = "the list argument of %s produced a list with a null element at index 1"
                + " — nothing is ever null (register NNL §1)";
        ConstVector constant = new ConstVector(DataValueType.STRING,
                TypedValue.resolved(DataValueType.STRING, defective));
        IllegalStateException value = assertThrows(IllegalStateException.class,
                () -> apply(UPPER, 2, constant));
        assertEquals(String.format(expected, "upper"), value.getMessage(),
                "case 3, a VALUE kernel");
        EvalFunction isNumeric = Objects.requireNonNull(
                Objects.requireNonNull(FunctionRegistry.descriptor("is_numeric")).fn());
        IllegalStateException predicate = assertThrows(IllegalStateException.class,
                () -> isNumeric.apply(EvalRun.ofRowCount(2), List.of(constant)));
        assertEquals(String.format(expected, "is_numeric"), predicate.getMessage(),
                "case 3, a predicate");
        IllegalStateException perRow = assertThrows(IllegalStateException.class,
                () -> apply(UPPER, 2, rows("b", defective)));
        assertEquals(String.format(expected, "upper"), perRow.getMessage(), "case 4, a row's list");
    }


    /**
     * A row whose list is EMPTY between two list rows owns no element, so the element after it
     * belongs to the next row (Pack CJ-2 W7, written for {@code Flat.rowOf}'s second cursor fast
     * path, whose surviving boundary proved equivalent): the other argument is read from row 2 for
     * {@code c}, never from the empty row 1.
     */
    @Test
    void anEmptyListRowOwnsNoElementAndTheNextElementReadsTheNextRow()
    {
        EvalFunction join = ElementwiseLift.lift("join", JOIN);
        Vector out = apply(join, 3, rows(List.of("a"), List.of(), List.of("c")),
                rows("1", "2", "3"));
        assertEquals(List.of("a/1"), texts(out.value(0)));
        assertEquals(List.of(), texts(out.value(1)), "an empty list stays empty");
        assertEquals(List.of("c/3"), texts(out.value(2)));
    }
}
