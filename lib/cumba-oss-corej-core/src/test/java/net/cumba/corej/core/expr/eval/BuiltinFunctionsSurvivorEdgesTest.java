package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.exec.RealTables;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.eval.spi.BuiltinFunctions;
import net.cumba.corej.core.expr.eval.spi.CompilerDispatchedCalls;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.DataValueType;
import org.junit.jupiter.api.Test;

/**
 * Edge pins for {@link BuiltinFunctions} and {@link CompilerDispatchedCalls}: the registry bodies
 * of {@code date} / {@code time} with and without {@code format=}, the selector's declared type and
 * blank exemption, and the descriptors the two providers build — read from a FRESH
 * {@code functions()} call, never the JVM-wide registry built once.
 */
class BuiltinFunctionsSurvivorEdgesTest
{

    private static FunctionDescriptor fresh(String aName)
    {
        for (FunctionDescriptor d : new BuiltinFunctions().functions())
        {
            if (d.name().equals(aName))
            {
                return d;
            }
        }
        throw new AssertionError("no descriptor " + aName);
    }


    private static EvalRun run(IDataTable aTable)
    {
        return new EvalRun(EvaluationContext.builder().table(aTable).build(), 0,
                (int) aTable.getRowCount());
    }


    /**
     * The {@code date} / {@code time} registry bodies read a written {@code format=} through the
     * collected-date reader — an unreadable value keeps its {@link CollectedDate} record — and with
     * no format slot passed, or an absent one, the ISO conversion (no record).
     */
    @Test
    void theTemporalBodiesReadAWrittenFormatAsACollectedValue()
    {
        IDataTable t = MockTable.of().name("EG").col("D", "15-JNA-2020").col("T", "1x:30").build();
        Vector d = new ColumnVector("D", t.getColumn(0), DataValueType.STRING);
        Vector tm = new ColumnVector("T", t.getColumn(1), DataValueType.STRING);
        List<Vector> withFormat = List.of(d, ConstVector.of("DD-MON-YYYY"));
        Vector collected = (Vector) fresh("date").fn().apply(run(t), withFormat);
        assertNotNull(CollectedDate.of(collected.value(0).cell()), "date: the collected reader");
        Vector collectedTime = (Vector) fresh("time").fn().apply(run(t),
                List.of(tm, ConstVector.of("HH:MM")));
        assertNotNull(CollectedDate.of(collectedTime.value(0).cell()),
                "time: the collected reader");
        for (String fn : List.of("date", "time"))
        {
            Vector x = "date".equals(fn) ? d : tm;
            List<Vector> absent = new ArrayList<>();
            absent.add(x);
            absent.add(null);
            Vector iso = (Vector) fresh(fn).fn().apply(run(t), absent);
            assertNull(CollectedDate.of(iso.value(0).cell()), fn + ": an absent format is ISO");
            Vector bare = (Vector) fresh(fn).fn().apply(run(t), List.of(x));
            assertNull(CollectedDate.of(bare.value(0).cell()), fn + ": no format slot is ISO");
        }
    }


    /**
     * {@code coalesce} over operands of one declared type is declared that type — two LONG columns
     * stay LONG, never widened to DOUBLE.
     */
    @Test
    void aSelectorOverOneDeclaredTypeKeepsIt()
    {
        IDataTable t = RealTables.of("DS").lng("A", 1L, null).lng("B", 5L, 6L).lng("C", 7L, 8L)
                .build();
        EvaluationContext c = EvaluationContext.builder().table(t).build();
        for (String e : List.of("coalesce(A, B)", "coalesce(A, B, C)"))
        {
            Vector v = ExprCompiler.evaluateValueExpression(CheckExpressionParser.parse(e), c);
            assertEquals(DataValueType.LONG, v.declaredType(), e);
        }
    }


    /**
     * The selector's blank exemption from the column-type gate holds only when EVERY operand is
     * blank: two blank character operands compare with a number as blank, a third populated one is
     * the type mismatch.
     */
    @Test
    void aSelectorIsExemptFromTheTypeGateOnlyWhenEveryOperandIsBlank()
    {
        IDataTable t = MockTable.of().name("DS").col("A", "", "").col("B", "", "")
                .col("C", "x", "y").build();
        EvaluationContext c = EvaluationContext.builder().table(t).build();
        assertEquals(new BitSet(), NativeExprEvaluator
                .evaluate(CheckExpressionParser.parse("coalesce(A, B) == 5"), c));
        assertThrows(ColumnTypeMismatchException.class, () -> NativeExprEvaluator
                .evaluate(CheckExpressionParser.parse("coalesce(A, B, C) == 5"), c));
    }


    /**
     * A dataset-level list function declares the provider it needs exactly when it has one: a
     * Library walk needs the Library, {@code minus} needs none.
     */
    @Test
    void aListFunctionDeclaresItsProvider()
    {
        assertEquals(ProviderNeed.LIBRARY,
                fresh(net.cumba.corej.core.exec.LibraryLists.REQUIRED_VARIABLES).provider());
        assertNull(fresh(net.cumba.corej.core.exec.Minus.NAME).provider());
    }


    /** The compiler-dispatched provider hands every one of its descriptors over, once. */
    @Test
    void theCompilerDispatchedProviderListsEveryDescriptorOnce()
    {
        List<FunctionDescriptor> all = new CompilerDispatchedCalls().functions();
        assertEquals(all.size(), all.stream().map(FunctionDescriptor::name).distinct().count());
        assertEquals(FunctionKind.VALUE,
                all.stream().filter(d -> CompilerDispatchedCalls.CODELIST_DECODE.equals(d.name()))
                        .findFirst().orElseThrow().kind());
    }


    /**
     * A comparing predicate called with its {@code case_sensitive} slot not passed at all reads the
     * case-sensitive default, exactly as an absent slot does.
     */
    @Test
    void anUnpassedCaseSensitiveSlotIsTheCaseSensitiveDefault()
    {
        IDataTable t = MockTable.of().name("DS").col("X", "Abc", "abc").build();
        Vector x = new ColumnVector("X", t.getColumn(0), DataValueType.STRING);
        Object out = fresh("contains").fn().apply(run(t), List.of(x, ConstVector.of("A")));
        BitSet expected = new BitSet();
        expected.set(0);
        assertEquals(expected, out, "only Abc holds an upper-case A");
    }


    /**
     * DP-C4 reads a masked start half's components at their own positions; GS4 (b) (owner
     * 2026-10-25: a leading blank stays non-numeric) — a padded value is no masked date, so its
     * component is missing, as every shape-checked reader answers a padded value.
     */
    @Test
    void aMaskedDateReadsItsComponentsAndAPaddedOneNone()
    {
        IDataTable t = MockTable.of().name("DS").col("X", "a").build();
        EvaluationContext c = EvaluationContext.builder().table(t).build();
        assertEquals(6L, ExprCompiler
                .evaluateValueExpression(CheckExpressionParser.parse("month(\"--06-15\")"), c)
                .value(0).present());
        assertEquals(15L, ExprCompiler
                .evaluateValueExpression(CheckExpressionParser.parse("day(\"2012---15\")"), c)
                .value(0).present());
        for (String e : List.of("month(\" --06-15\")", "day(\" 2012---15\")"))
        {
            assertTrue(ExprCompiler.evaluateValueExpression(CheckExpressionParser.parse(e), c)
                    .value(0).isMissing(), e);
        }
    }
}
