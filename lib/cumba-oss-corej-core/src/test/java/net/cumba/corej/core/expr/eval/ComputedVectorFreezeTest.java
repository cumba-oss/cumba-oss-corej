package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.BitSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongFunction;
import net.cumba.corej.core.exec.DatasetResolver;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.exec.ExecCalls;
import net.cumba.corej.core.exec.JoinLookup;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.datatable.ColumnCachedDataTable;
import net.cumba.datatable.DataTableColumnMeta;
import net.cumba.datatable.DataTableMeta;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.impl.CachedDataTableColumn;
import net.cumba.datatable.values.DataValueMissing;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;
import net.cumba.datatable.values.MissingValue;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-corej-memory-footprint-followups} unit 2 — the {@code CDISC-CG0006} memo: a full scan
 * freezes a lazy computed vector AS IT IS READ ({@link ComputedVector#prepareFullScan}, trigger
 * (ii)), each row produced exactly once, in the reader's own order; and a joined dotted column
 * ({@link ComputedVector#typedLookup}) keeps no row memo at all. Every read answers, channel for
 * channel, what the memoised path answers. Red at {@code adec1bbd}: the memo stayed (both memos of
 * {@code dy(FTDTC, DM.RFSTDTC)} and its joined {@code DM.RFSTDTC} held every row).
 */
class ComputedVectorFreezeTest
{

    /** Above {@link ComputedVector#FULL_SCAN_FREEZE_MIN_ROWS}, as the frozen path requires. */
    private static final int ROWS = 200_000;

    /**
     * Seven levels: values and the missing kinds ({@code MIS} is also what the computed missing
     * carries, so it is one level).
     */
    private static final Object[] SEVEN =
    {
            1L, 2L, new DataValueMissing(MissingValue.MIS),
            new DataValueMissing(MissingValue.MIS_A),
            new DataValueMissing(MissingValue.MIS_UNKNOWN), -5L,
            new DataValueMissing(MissingValue.MIS__)
    };

    /** A lazy vector over {@code payload}, counting its productions per row. */
    private static ComputedVector counted(int rows, int[] produced, Producer payload)
    {
        return new ComputedVector(rows, DataValueType.LONG, r ->
        {
            produced[r]++;
            return payload.apply(r);
        });
    }

    @FunctionalInterface
    private interface Producer
    {

        Object apply(int row);
    }

    private static Object seven(int r)
    {
        Object o = SEVEN[r % SEVEN.length];
        // a fresh cell per row, as a real producer hands one
        return o instanceof DataValueMissing m ? new DataValueMissing(m.getValue()) : o;
    }


    private static void assertEachRowProducedOnce(int[] produced)
    {
        for (int r = 0; r < produced.length; r++)
        {
            assertEquals(1, produced[r], "row " + r + " produced");
        }
    }


    @Test
    void aLazyReaderMemoisesAndNeverFreezes()
    {
        int[] produced = new int[ROWS];
        ComputedVector v = counted(ROWS, produced, ComputedVectorFreezeTest::seven);
        for (int r = 0; r < 1000; r++)
        {
            v.value(r);
            v.value(r);
        }
        assertTrue(v.hasRowMemo(), "the lazy path memoises");
        assertNull(v.scanForm(), "a reader that did not ask for a full scan never freezes");
        assertEquals(1000, java.util.Arrays.stream(produced).sum(),
                "exactly the rows read are produced, each once");
    }


    @Test
    void aFullScanProducesEachRowOnceAndEndsFrozenWithoutAMemo()
    {
        int[] produced = new int[ROWS];
        ComputedVector v = counted(ROWS, produced, ComputedVectorFreezeTest::seven);
        ComputedVector.prepareFullScan(v, ROWS);
        for (int r = 0; r < ROWS; r++)
        {
            v.value(r);
        }
        assertEachRowProducedOnce(produced);
        ComputedVector frozen = v.scanForm();
        assertNotNull(frozen, "the completed scan published the frozen form");
        assertTrue(frozen.isFrozen());
        assertEquals(7, frozen.levelCount(), "seven distinct carriers, seven levels");
        assertFalse(v.hasRowMemo(), "no per-row memo was built");
        // every later read answers from the frozen form: nothing is produced again
        assertChannelsEqual(counted(ROWS, new int[ROWS], ComputedVectorFreezeTest::seven), v);
        assertEachRowProducedOnce(produced);
        // and the cross-rule store keeps that frozen form as it is
        ComputedVector.Stored stored = ComputedVector.storeForm(v);
        assertEquals("compacted", stored.form());
        assertSame(frozen, stored.vector());
    }


    @Test
    void overTheCapTheScanContinuesInTheMemoAndNoRowIsProducedTwice()
    {
        int[] produced = new int[ROWS];
        ComputedVector v = counted(ROWS, produced, r -> "S" + r);
        ComputedVector.prepareFullScan(v, ROWS);
        for (int r = 0; r < ROWS; r++)
        {
            v.value(r);
        }
        assertEachRowProducedOnce(produced);
        assertNull(v.scanForm(), "a dictionary over the cap is not kept");
        assertTrue(v.hasRowMemo(), "over the cap the vector is the memoised one");
        assertChannelsEqual(counted(ROWS, new int[ROWS], r -> "S" + r), v);
        assertEachRowProducedOnce(produced);
    }


    @Test
    void aCarrierThatIsNotInternableEndsTheFreezeIntoTheMemo()
    {
        int[] produced = new int[ROWS];
        Producer p = r -> r == 10 ? List.of("a", "b") : seven(r);
        ComputedVector v = counted(ROWS, produced, p);
        ComputedVector.prepareFullScan(v, ROWS);
        for (int r = 0; r < ROWS; r++)
        {
            v.value(r);
        }
        assertEachRowProducedOnce(produced);
        assertNull(v.scanForm());
        assertTrue(v.hasRowMemo());
        assertChannelsEqual(counted(ROWS, new int[ROWS], p), v);
    }


    @Test
    void aReadOutOfRowOrderEndsTheFreezeWithoutASecondProduction()
    {
        int[] produced = new int[ROWS];
        ComputedVector v = counted(ROWS, produced, ComputedVectorFreezeTest::seven);
        ComputedVector.prepareFullScan(v, ROWS);
        for (int r = 0; r < 10; r++)
        {
            v.value(r);
        }
        v.value(3); // a re-read of a coded row: answered from its level
        assertFalse(v.hasRowMemo(), "a re-read keeps the freeze");
        v.value(20); // a skip: the freeze ends into the memo
        assertTrue(v.hasRowMemo());
        for (int r = 0; r < ROWS; r++)
        {
            v.value(r);
        }
        assertEachRowProducedOnce(produced);
        assertNull(v.scanForm());
        assertChannelsEqual(counted(ROWS, new int[ROWS], ComputedVectorFreezeTest::seven), v);
    }


    @Test
    void equalityFreezesBothComputedSidesAndItsVerdictIsTheMemoisedOne()
    {
        int[] lp = new int[ROWS];
        int[] rp = new int[ROWS];
        Producer left = ComputedVectorFreezeTest::seven;
        Producer right = r -> r % 5 == 0 ? new DataValueMissing(MissingValue.MIS) : 1L + r % 3;
        ComputedVector l = counted(ROWS, lp, left);
        ComputedVector rv = counted(ROWS, rp, right);
        BitSet verdict = Primitives.equality(l, rv, ROWS, true, false, false, false);
        assertEachRowProducedOnce(lp);
        assertEachRowProducedOnce(rp);
        assertNotNull(l.scanForm(), "the left side froze");
        assertNotNull(rv.scanForm(), "the right side froze");
        assertFalse(l.hasRowMemo() || rv.hasRowMemo(), "neither side memoised its rows");
        // the reference: the same comparison over vectors already read (memoised, so never frozen)
        ComputedVector lm = counted(ROWS, new int[ROWS], left);
        ComputedVector rm = counted(ROWS, new int[ROWS], right);
        for (int r = 0; r < ROWS; r++)
        {
            lm.value(r);
            rm.value(r);
        }
        assertEquals(Primitives.equality(lm, rm, ROWS, true, false, false, false), verdict);
        assertNull(lm.scanForm(), "a read vector is never frozen");
    }


    /**
     * The fold equality reads both sides once per row too ({@code CDISC-CG0413}'s
     * {@code upper(prefix(ds_name(), 2)) != upper(DOMAIN)}: after CG0006 the next 1 GB peak, a 13.5
     * M-carrier memo of one dataset-constant value on FT).
     */
    @Test
    void theFoldEqualityFreezesBothComputedSides()
    {
        int[] xp = new int[ROWS];
        int[] op = new int[ROWS];
        Producer x = r -> r % 3 == 0 ? "ab" : "AB";
        Producer o = r -> r % 7 == 0 ? "aB" : "cd";
        ComputedVector xv = counted(ROWS, xp, x);
        ComputedVector ov = counted(ROWS, op, o);
        BitSet verdict = Primitives.foldEquality(xv, ov, true, true, ROWS, true);
        assertEachRowProducedOnce(xp);
        assertEachRowProducedOnce(op);
        assertNotNull(xv.scanForm(), "the folded side froze");
        assertNotNull(ov.scanForm(), "the other side froze");
        ComputedVector xm = counted(ROWS, new int[ROWS], x);
        ComputedVector om = counted(ROWS, new int[ROWS], o);
        for (int r = 0; r < ROWS; r++)
        {
            xm.value(r);
            om.value(r);
        }
        assertEquals(Primitives.foldEquality(xm, om, true, true, ROWS, true), verdict);
    }


    /** Every row predicate scans its operand once, in row order: the operand freezes. */
    @Test
    void aRowPredicateFreezesTheVectorItScans()
    {
        int[] produced = new int[ROWS];
        Producer p = r -> r % 4 == 0 ? new DataValueMissing(MissingValue.MIS) : "v" + r % 5;
        ComputedVector v = counted(ROWS, produced, p);
        BitSet fired = Primitives.stringPredicate(v, ROWS, s -> s.endsWith("3"));
        assertEachRowProducedOnce(produced);
        assertNotNull(v.scanForm(), "the scanned operand froze");
        assertFalse(v.hasRowMemo());
        ComputedVector m = counted(ROWS, new int[ROWS], p);
        for (int r = 0; r < ROWS; r++)
        {
            m.value(r);
        }
        assertEquals(Primitives.stringPredicate(m, ROWS, s -> s.endsWith("3")), fired);
    }


    /**
     * A lifted function scans its first argument for list rows before its kernel reads it again
     * ({@code ElementwiseLift}'s flattening): {@code CDISC-CG0413}'s {@code prefix(ds_name(), 2)}
     * kept {@code ds_name()}'s 13.5 M-carrier memo on FT through that pre-scan.
     */
    @Test
    void aLiftedFunctionsListScanFreezesItsArgument()
    {
        int[] produced = new int[ROWS];
        ComputedVector x = counted(ROWS, produced, ComputedVectorFreezeTest::seven);
        EvalFunction lifted = ElementwiseLift.lift("t", (run, args) -> args.get(0));
        EvaluationContext ctx = EvaluationContext.builder()
                .table(net.cumba.datatable.testkit.MockTable.of().name("T").col("A", "a").build())
                .build();
        Object out = lifted.apply(new EvalRun(ctx, 0, ROWS), List.of(x));
        assertSame(x, out, "no list row: the kernel's own answer");
        assertNotNull(x.scanForm(), "the list scan froze the argument");
        assertFalse(x.hasRowMemo());
        assertChannelsEqual(counted(ROWS, new int[ROWS], ComputedVectorFreezeTest::seven), x);
        assertEachRowProducedOnce(produced);
    }


    /** The list-argument guard scans a computed argument once, in row order: it freezes. */
    @Test
    void theListArgumentGuardFreezesTheVectorItScans()
    {
        int[] produced = new int[ROWS];
        ComputedVector v = counted(ROWS, produced, ComputedVectorFreezeTest::seven);
        assertFalse(ListArgument.holdsList(v, ROWS));
        assertNotNull(v.scanForm(), "the guard's scan froze the vector");
        assertChannelsEqual(counted(ROWS, new int[ROWS], ComputedVectorFreezeTest::seven), v);
        assertEachRowProducedOnce(produced);
    }

    // -----------------------------------------------------------------------
    // the joined dotted column: no memo (CDISC-CG0006's DM.RFSTDTC)
    // -----------------------------------------------------------------------


    @Test
    void aJoinedDottedColumnKeepsNoMemoAndDyOverItRetainsNoRow()
    {
        int n = ComputedVector.FULL_SCAN_FREEZE_MIN_ROWS + 4_000;
        Object[] usubjid = new Object[n];
        Object[] dtc = new Object[n];
        Object[] dy = new Object[n];
        for (int r = 0; r < n; r++)
        {
            usubjid[r] = "S" + (1 + r % 4);
            int day = 1 + r % 17;
            dtc[r] = r % 11 == 0 ? "2024-01" : String.format("2024-01-%02d", day);
            dy[r] = r % 13 == 0 ? 99L : (long) day;
        }
        IDataTable ft = table("FT", new String[]
        {
                "USUBJID", "FTDTC", "FTDY"
        }, new DataValueType[]
        {
                DataValueType.STRING, DataValueType.STRING, DataValueType.LONG
        }, usubjid, dtc, dy);
        IDataTable dm = table("DM", new String[]
        {
                "USUBJID", "RFSTDTC"
        }, new DataValueType[]
        {
                DataValueType.STRING, DataValueType.STRING
        }, new Object[]
        {
                "S1", "S2", "S3", "S4"
        }, new Object[]
        {
                "2024-01-01", "2024-01-01", "", "2024-01-01T08:00"
        });
        CountingLookup lookup = new CountingLookup(
                ExecCalls.viewLookup(ft, "DM", dm, List.of("USUBJID")));
        DatasetResolver res = name -> "DM".equals(name) ? dm : null;
        EvaluationContext ctx = EvaluationContext.builder().table(ft).datasetResolver(res)
                .mergedView(ExecCalls.joinsView(java.util.Map.of("DM", lookup))).build();

        // the dotted column alone: two full reads, two lookups per row, no memo
        ComputedVector rf = assertInstanceOf(ComputedVector.class, ExprCompiler
                .evaluateValueExpression(CheckExpressionParser.parse("DM.RFSTDTC"), ctx));
        for (int pass = 0; pass < 2; pass++)
        {
            for (int r = 0; r < n; r++)
            {
                rf.value(r);
            }
        }
        assertFalse(rf.hasRowMemo(), "a joined dotted column keeps no row memo");
        assertEquals(2L * n, lookup.reads.get(), "each read is one lookup");

        // CG0006's comparison: FTDY != dy(FTDTC, DM.RFSTDTC) — dy freezes, its join reads once
        lookup.reads.set(0);
        ComputedVector studyDay = assertInstanceOf(ComputedVector.class,
                ExprCompiler.evaluateValueExpression(
                        CheckExpressionParser.parse("dy(FTDTC, DM.RFSTDTC)"), ctx));
        Vector ftdy = java.util.Objects.requireNonNull(
                ExprCompiler.evaluateValueExpression(CheckExpressionParser.parse("FTDY"), ctx));
        BitSet fired = Primitives.equality(ftdy, studyDay, n, true, false, false, false);
        assertEquals(n, lookup.reads.get(), "the joined column is read once per row");
        assertNotNull(studyDay.scanForm(), "dy froze during the scan");
        assertFalse(studyDay.hasRowMemo(), "dy kept no per-row memo");
        // the verdict is the authored check's
        assertEquals(NativeExprEvaluator.evaluate(
                CheckExpressionParser.parse("FTDY != dy(FTDTC, DM.RFSTDTC)"), ctx), fired);
        assertFalse(fired.isEmpty(), "the fixture's planted wrong study days fire");
    }

    /** A lookup counting every cell it serves, the reader's included. */
    private static final class CountingLookup implements JoinLookup
    {

        private final JoinLookup delegate;

        final AtomicLong reads = new AtomicLong();

        CountingLookup(JoinLookup aDelegate)
        {
            delegate = aDelegate;
        }


        @Override
        public IDataValue lookupValue(IDataTable primaryTable, long row, String columnName,
                boolean numericExpected)
        {
            reads.incrementAndGet();
            return delegate.lookupValue(primaryTable, row, columnName, numericExpected);
        }


        @Override
        public LongFunction<IDataValue> columnReader(IDataTable primaryTable, String columnName,
                boolean numericExpected)
        {
            LongFunction<IDataValue> inner = delegate.columnReader(primaryTable, columnName,
                    numericExpected);
            return row ->
            {
                reads.incrementAndGet();
                return inner.apply(row);
            };
        }


        @Override
        public boolean hasColumn(IDataTable primaryTable, long row, String columnName)
        {
            return delegate.hasColumn(primaryTable, row, columnName);
        }


        @Override
        public @Nullable String declaredEncoding()
        {
            return delegate.declaredEncoding();
        }


        @Override
        public boolean lacksColumnOnEveryRow(String columnName)
        {
            return delegate.lacksColumnOnEveryRow(columnName);
        }


        @Override
        public DataValueType declaredTypeOf(String columnName)
        {
            return delegate.declaredTypeOf(columnName);
        }


        @Override
        public boolean sourceColumnIsBlank(String columnName)
        {
            return delegate.sourceColumnIsBlank(columnName);
        }


        @Override
        public boolean matchedRow(IDataTable primaryTable, long row)
        {
            return delegate.matchedRow(primaryTable, row);
        }


        @Override
        public String getDatasetName()
        {
            return delegate.getDatasetName();
        }


        @Override
        public List<DataTableColumnMeta> columns()
        {
            return delegate.columns();
        }


        @Override
        public @Nullable DataTableColumnMeta columnMeta(String columnName)
        {
            return delegate.columnMeta(columnName);
        }
    }

    /** A {@code ColumnCachedDataTable} (the production fast reader) of the given columns. */
    private static IDataTable table(String name, String[] names, DataValueType[] types,
            Object[]... data)
    {
        int rows = data[0].length;
        CachedDataTableColumn[] columns = new CachedDataTableColumn[names.length];
        DataTableColumnMeta[] metas = new DataTableColumnMeta[names.length];
        for (int c = 0; c < names.length; c++)
        {
            columns[c] = new CachedDataTableColumn(c, types[c]);
            metas[c] = DataTableColumnMeta.builder().index(c).name(names[c]).label(names[c])
                    .type(types[c]).build();
            for (int r = 0; r < rows; r++)
            {
                columns[c].addElement(data[c][r]);
            }
            columns[c].complete();
        }
        DataTableMeta meta = DataTableMeta.builder().name(name).label(name).columns(metas)
                .rowCount(rows).totalRowCount(rows).build();
        return new ColumnCachedDataTable(meta, columns);
    }


    /** Every channel of every row equal (the {@code ComputedVectorCompactionTest} set). */
    private static void assertChannelsEqual(Vector expected, Vector actual)
    {
        assertEquals(expected.declaredType(), actual.declaredType());
        for (int r = 0; r < ROWS; r++)
        {
            TypedValue e = expected.value(r);
            TypedValue a = actual.value(r);
            String at = "row " + r;
            assertEquals(e.type(), a.type(), at + " type");
            assertEquals(e.missing(), a.missing(), at + " missing identity");
            assertEquals(e.isMissing(), a.isMissing(), at + " isMissing");
            assertEquals(e.sourceCell() == null, a.sourceCell() == null, at + " cell-backed");
            if (!e.isMissing())
            {
                // the missing identity is compared above; a present row compares its payload
                assertEquals(key(e.present()), key(a.present()), at + " present payload");
            }
            IDataValue ec = e.cell();
            IDataValue ac = a.cell();
            assertEquals(ec.getClass(), ac.getClass(), at + " cell class");
            assertEquals(ec.getType(), ac.getType(), at + " cell type");
            assertEquals(key(ec.getValue()), key(ac.getValue()), at + " cell value");
            assertEquals(ec.getValueAsString(), ac.getValueAsString(), at + " cell text");
        }
    }


    private static Object key(@Nullable Object o)
    {
        return o instanceof Double d ? "D" + Double.doubleToRawLongBits(d)
                : o == null ? "null" : List.of(o.getClass().getName(), o.toString());
    }

}
