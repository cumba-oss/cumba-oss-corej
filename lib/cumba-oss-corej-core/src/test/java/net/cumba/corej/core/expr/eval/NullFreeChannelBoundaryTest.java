package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import net.cumba.corej.core.exec.ColumnTypedAbsence;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.exec.RealTables;
import net.cumba.corej.core.exec.ScalarSemantics;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.MissingValue;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

/**
 * {@code PLAN-feature-null-free-value-channel-target} P1 (E1–E6): <b>nothing in a rule's value
 * channel is null</b> ({@code NF §1}, {@code NV1} (a)) — every site that used to broadcast or
 * produce {@code null} hands back a {@code MissingValue} CELL, and the entry points that folded a
 * {@code null} to a missing refuse it.
 *
 * <p>
 * ⭐ Asserted on the <b>carrier</b>, never only on a verdict (pre-go review H2): a missing that
 * became a present text ({@code ConstVector.of(cell)} would box a cell as a STRING) can produce the
 * same verdict on many rows. The roster is a {@code List.of} whose size is asserted, so a site
 * dropped from it reds here instead of shrinking the population unseen.
 * </p>
 */
class NullFreeChannelBoundaryTest
{

    /** The former-{@code null} sites the census names, reached through public surfaces. */
    private static final int ROSTER_SIZE = 13;

    /** CHARCOL Char, NUMCOL Num; no encoding metadata, no providers. */
    private static IDataTable table()
    {
        return MockTable.of().name("AE").col("CHARCOL", "a", "bb").colLong("NUMCOL", 1L, 2L)
                .col("CODE", "C1", "C2").build();
    }


    private static EvaluationContext ctx()
    {
        return EvaluationContext.builder().table(table()).build();
    }


    private static Vector value(String expression, EvaluationContext c)
    {
        Vector v = ExprCompiler.evaluateValueExpression(CheckExpressionParser.parse(expression), c);
        assertNotNull(v, expression);
        return v;
    }


    private static BitSet eval(String expression, EvaluationContext c)
    {
        return NativeExprEvaluator.evaluate(CheckExpressionParser.parse(expression), c);
    }

    private record Site(String name, DataValueType declared, Supplier<Vector> vector)
    {
    }

    private static List<Site> roster()
    {
        EvaluationContext plain = ctx();
        EvaluationContext cursor = EvaluationContext.builder().table(table())
                .variables(Map.of("variable_name", "CODE")).build();
        Map<String, Object> nullVariable = new HashMap<>();
        nullVariable.put("$x", null);
        EvaluationContext presentNull = EvaluationContext.builder().table(table())
                .variables(nullVariable).build();
        EvaluationContext numericAbsent = EvaluationContext.builder().table(table())
                .numericExpectedColumns(Set.of("ABSENTN")).build();
        return List.of(
                // E2's two named examples: an absent numeric column's D34 #4 default
                // (ExprCompiler.ALL_MISSING) and max_value_length's unknowable byte count
                new Site("absent numeric column (ALL_MISSING)", DataValueType.MISSING,
                        () -> value("ABSENTN", numericAbsent)),
                new Site("max_value_length bytes, no encoding", DataValueType.MISSING,
                        () -> value("max_value_length(CHARCOL, unit=\"bytes\")", plain)),
                new Site("len bytes, no charset", DataValueType.MISSING,
                        () -> value("len(CHARCOL, unit=\"bytes\")", plain)),
                new Site("extract_metadata, no such key", DataValueType.MISSING,
                        () -> value("extract_metadata(\"no_such_key\")", plain)),
                new Site("value(), no cursor", DataValueType.MISSING,
                        () -> value("value()", plain)),
                new Site("varname(), no cursor", DataValueType.MISSING,
                        () -> value("varname()", plain)),
                new Site("$x present with no value", DataValueType.MISSING,
                        () -> value("$x", presentNull)),
                // NV1 (a): an ungated provider call answers a MissingValue broadcast
                new Site("codelist_decode, no define", DataValueType.MISSING,
                        () -> value("codelist_decode()", cursor)),
                new Site("define_variable_decode_matches, no define", DataValueType.MISSING,
                        () -> value("define_variable_decode_matches()", cursor)),
                new Site("library_variable_code_pair_matches, no library", DataValueType.MISSING,
                        () -> value("library_variable_code_pair_matches()", cursor)),
                new Site("vlm_data_type, no resolver", DataValueType.MISSING,
                        () -> value("vlm_data_type(varname())", cursor)),
                // the shared sentinel (an identity the call site resolves) and the factory
                new Site("ColumnTypedAbsence.ABSENT_CURSOR_COLUMN", DataValueType.MISSING,
                        () -> ColumnTypedAbsence.ABSENT_CURSOR_COLUMN),
                new Site("ConstVector.computedMissing()", DataValueType.MISSING,
                        ConstVector::computedMissing));
    }


    @Test
    @DisplayName("E1/E2/E6: every former null site carries the computed-missing CELL, its type kept")
    void everyFormerNullSiteCarriesTheComputedMissingCell()
    {
        List<Site> sites = roster();
        assertEquals(ROSTER_SIZE, sites.size(), "the roster is the census population");
        List<Executable> checks = new ArrayList<>();
        for (Site site : sites)
        {
            checks.add(() ->
            {
                Vector v = site.vector().get();
                TypedValue carrier = v.value(0);
                assertSame(MissingValue.MIS, carrier.missing(), site.name() + ": missing()");
                assertEquals(DataValueType.MISSING, carrier.cell().getType(),
                        site.name() + ": the cell is a missing, never a present STRING");
                assertTrue(carrier.cell().isMissingOrInvalid(), site.name());
                assertThrows(IllegalStateException.class, carrier::present,
                        site.name() + ": present() refuses the missing");
                assertEquals(site.declared(), v.declaredType(),
                        site.name() + ": the declared type is kept (typed-number T4a)");
                assertNull(v.definiteKind(), site.name() + ": no definite kind");
                if (v instanceof ConstVector constant)
                {
                    assertTrue(constant.typed().isMissing(),
                            site.name() + ": NV9 — the carrier is the missing");
                }
            });
        }
        assertAll(checks);
    }


    @Test
    @DisplayName("E2: RowMax's no-matching-column sentinel keeps STRING and carries the missing cell")
    void rowMaxSentinelKeepsItsTypeAndCarriesTheMissingCell()
    {
        // row_max over a pattern nothing matches answers the call site's default (A1): here a
        // character-expected position, so the sentinel itself never reaches the comparison; its
        // carrier is asserted through the factory it is built from
        ConstVector sentinel = ConstVector.ofCell(DataValueType.STRING,
                ScalarSemantics.computedMissing());
        assertEquals(DataValueType.STRING, sentinel.declaredType());
        assertSame(MissingValue.MIS, sentinel.typed().missing());
        assertNull(sentinel.definiteKind(), "ofCell(type, cell) states no kind");
    }


    @Test
    @DisplayName("E1/E2/E3: a cell is never boxed as a present value; null is refused")
    void aCellIsNeverBoxedAsAPresentValueAndNullIsRefused()
    {
        var cell = ScalarSemantics.computedMissing();
        assertAll(
                () -> assertThrows(IllegalArgumentException.class,
                        () -> TypedValue.resolved(DataValueType.STRING, cell)),
                () -> assertThrows(IllegalArgumentException.class, () -> ConstVector.of(cell)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> ConstVector.of(cell, () -> "a producer")),
                () -> assertThrows(IllegalArgumentException.class, () -> DataValues.of(cell)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> TypedValue.resolved(DataValueType.STRING, null)),
                () -> assertThrows(IllegalArgumentException.class, () -> ConstVector.of(null)),
                () -> assertThrows(IllegalArgumentException.class, () -> DataValues.of(null)),
                // nor a MissingValue (PLAN-bugfix-datavalues-missing-contract DM-D1): it would be a
                // present carrier; its cell is DataValues.missing
                () -> assertThrows(IllegalArgumentException.class,
                        () -> TypedValue.resolved(DataValueType.STRING, MissingValue.MIS_A)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> ConstVector.of(MissingValue.MIS_A)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> DataValues.of(MissingValue.MIS_A)));
        // ofCell carries the cell's own identity — .A stays .A (D85c)
        ConstVector a = ConstVector.ofCell(DataValueType.DOUBLE,
                new net.cumba.datatable.values.DataValueMissing(MissingValue.MIS_A));
        assertSame(MissingValue.MIS_A, a.typed().missing());
        // NV9's projection component is retired (PLAN-retire-untyped-resolved-view P7): the record
        // is its carrier, so no projection can disagree with it
        assertSame(a.typed(), a.value(0));
    }


    /**
     * E4 — the row-read backstop: a producer outside NullAway's reach (this test source) that
     * answers {@code null} raises an engine error naming the producer, where the vector used to
     * fold it to {@code MIS} silently. A {@code RuntimeException} out of {@code RuleRunner.execute}
     * is the rule's ERROR ({@code LibraryValidator}'s per-rule catch).
     */
    @Test
    @DisplayName("E4: a null row from a producer errors, naming the producer — never folded")
    void aNullRowFromAProducerErrorsNamingIt()
    {
        ComputedVector v = new ComputedVector(2, DataValueType.STRING,
                row -> row == 0 ? "a" : null);
        assertEquals("a", v.value(0).present());
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> v.value(1));
        assertTrue(e.getMessage().contains(NullFreeChannelBoundaryTest.class.getName()),
                e.getMessage());
        assertTrue(e.getMessage().contains("row 1"), e.getMessage());
        // and through a predicate: the evaluation raises it, it does not answer a verdict
        IllegalStateException viaPredicate = assertThrows(IllegalStateException.class,
                () -> Primitives.equality(v, ConstVector.of("a"), 2, false, false, false, false));
        assertInstanceOf(RuntimeException.class, viaPredicate);
    }


    /**
     * Null-free terminal review M2: the TYPED and CARRIER producers take E4's backstop too — a
     * {@code null} cell or carrier from a producer outside NullAway's reach (this test source)
     * raises an engine error naming the producer at the row read, where it used to NPE later with
     * no producer named.
     */
    @Test
    @DisplayName("M2: a null from a typed or carrier producer errors, naming the producer")
    void aNullFromATypedOrCarrierProducerErrorsNamingIt()
    {
        ComputedVector typed = ComputedVector.typed(2, DataValueType.STRING,
                row -> row == 0 ? DataValues.of("a") : null);
        assertEquals("a", typed.value(0).present());
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> typed.value(1));
        assertTrue(e.getMessage().contains(NullFreeChannelBoundaryTest.class.getName()),
                e.getMessage());
        assertTrue(e.getMessage().contains("row 1"), e.getMessage());

        ComputedVector carried = ComputedVector.remapped(typed, 2, row -> row == 0 ? 0 : -1);
        assertEquals("a", carried.value(0).present());
        ComputedVector nullCarrier = ComputedVector.carried(1, DataValueType.STRING, _ -> null);
        IllegalStateException c = assertThrows(IllegalStateException.class,
                () -> nullCarrier.value(0));
        assertTrue(c.getMessage().contains(NullFreeChannelBoundaryTest.class.getName()),
                c.getMessage());
    }


    /**
     * E5 / NV1 (a): an ungated provider call compares as the {@code MissingValue} it broadcasts —
     * {@code D34 #5-2}: a missing and a present value are not equal, two identical missings are.
     */
    @Test
    @DisplayName("E5 (NV1 a, D34 #5-2): an ungated provider call compares as a missing value")
    void anUngatedProviderCallComparesAsAMissingValue()
    {
        IDataTable t = RealTables.of("AE").str("CODE", "C1", "C2").str("PRESENT", "a", "b")
                .str("MIXED", null, "b").build();
        EvaluationContext c = EvaluationContext.builder().table(t)
                .variables(Map.of("variable_name", "CODE")).build();
        BitSet all = new BitSet();
        all.set(0, 2);
        assertEquals(all, eval("codelist_decode() != PRESENT", c), "!= fires on every row");
        assertEquals(new BitSet(), eval("codelist_decode() == PRESENT", c), "== on none");
        BitSet row1 = new BitSet();
        row1.set(1);
        BitSet row0 = new BitSet();
        row0.set(0);
        assertEquals(row1, eval("codelist_decode() != MIXED", c),
                "same missing on row 0: != is false; a present value on row 1: true");
        assertEquals(row0, eval("codelist_decode() == MIXED", c),
                "two identical missings are equal (D34 #5-2)");
    }

}
