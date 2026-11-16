package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import net.cumba.corej.core.ShallowStackExtension;
import net.cumba.corej.core.exec.ScalarSemantics;
import net.cumba.datatable.help.CDT;
import net.cumba.datatable.values.DataValueMissing;
import net.cumba.datatable.values.DataValueString;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;
import net.cumba.datatable.values.MissingValue;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * {@code PLAN-engine-operand-carrier-allocation} §8 (b) — the semantic proof of FZ-1 (OC-Q1 (a)):
 * the scan freeze ({@link ComputedVector#prepareFullScan}) codes a row of an untyped producer whose
 * payload is a {@code String}, {@code Long} or {@code Boolean} through a payload-keyed probe,
 * without the per-row carrier and {@link InternKey} its dictionary probe built. Nothing a reader
 * sees may move, so every assertion holds at the start HEAD (where this test was first run green,
 * recording that HEAD's behaviour) and after: per row the value channels of an <b>unfrozen memoised
 * twin</b> over the same producer; the producer called the start HEAD's number of times per row;
 * the <b>identity partition</b> — rows answer the same carrier instance iff their
 * {@code InternKey.of} (unchanged by the plan) of the twin's carriers are equal, over the rows the
 * freeze coded, and a distinct memo carrier per row after it ended; the level count, the published
 * frozen form and its code per row, the memo; a {@code String} level the {@link CDT#intern}
 * instance; a {@code null} from the producer refused with the producer-naming exception.
 *
 * <p>
 * Producers ({@value #ROWS} rows, twice the freeze threshold): {@code String} payloads of 1, 17,
 * cap − 1, cap and cap + 1 distinct values; {@code Long} payloads inside and outside the
 * {@code Long} cache; {@code Boolean}; {@code Double} with two NaN bit patterns and both zeros (its
 * key stays the raw bits); a mixed producer ({@code "1"}, {@code 1L}, {@code true},
 * {@code DataValueString("1")}, {@code 1.0}); cell payloads (the computed missing, a missing
 * input's own cell); list payloads (not internable: the freeze ends into the memo); a typed
 * producer (the cell arm, unchanged under (a)). Read orders: in row order; out of order at a row; a
 * second reader interleaved; a {@code storeForm} while the freeze is armed.
 * </p>
 */
@ExtendWith(ShallowStackExtension.class)
class ScanFreezeProbeDifferentialTest
{

    /** Twice the freeze threshold: every vector here is frozen when scanned. */
    static final int ROWS = 2 * ComputedVector.FULL_SCAN_FREEZE_MIN_ROWS;

    /** The freeze's dictionary cap for {@link #ROWS} rows. */
    static final int CAP = Math.min(ComputedVector.MAX_LEVELS, ROWS / 2);

    /** A producer whose rows are produced afresh per call, counting its calls per row. */
    static final class Counted implements ComputedVector.Producer
    {

        final int[] calls = new int[ROWS];

        private final ComputedVector.Producer payload;

        Counted(ComputedVector.Producer aPayload)
        {
            payload = aPayload;
        }


        @Override
        public Object apply(int row)
        {
            calls[row]++;
            return payload.apply(row);
        }
    }


    /** A typed producer counting its calls per row. */
    static final class CountedCells implements ComputedVector.CellProducer
    {

        final int[] calls = new int[ROWS];

        private final ComputedVector.CellProducer cells;

        CountedCells(ComputedVector.CellProducer aCells)
        {
            cells = aCells;
        }


        @Override
        public IDataValue apply(int row)
        {
            calls[row]++;
            return cells.apply(row);
        }
    }


    /** One producer of the population. */
    record Case(String name, ComputedVector.@Nullable Producer untyped,
            ComputedVector.@Nullable CellProducer typed)
    {

        static Case untyped(String name, ComputedVector.Producer p)
        {
            return new Case(name, p, null);
        }


        /** A fresh vector over a fresh counting producer; the counter is handed back. */
        ComputedVector vector(int[][] calls)
        {
            if (typed != null)
            {
                CountedCells c = new CountedCells(typed);
                calls[0] = c.calls;
                return ComputedVector.typed(ROWS, DataValueType.STRING, c);
            }
            Counted c = new Counted(Objects.requireNonNull(untyped));
            calls[0] = c.calls;
            return new ComputedVector(ROWS, DataValueType.STRING, c);
        }
    }

    private static final MissingValue[] MISSINGS =
    {
            MissingValue.MIS, MissingValue.MIS_A, MissingValue.MIS__
    };

    /** A fresh cell per row, as a real producer hands one. */
    private static final IDataValue[] MISSING_INPUTS =
    {
            new DataValueMissing(MissingValue.MIS_A), new DataValueMissing(MissingValue.MIS_B)
    };

    static List<Case> cases()
    {
        List<Case> out = new ArrayList<>();
        out.add(Case.untyped("String x1", r -> "ONLY"));
        out.add(Case.untyped("String x17", r -> "V" + r % 17));
        for (int distinct : new int[]
        {
                CAP - 1, CAP, CAP + 1
        })
        {
            out.add(Case.untyped("String x" + distinct, r -> "D" + r % distinct));
        }
        out.add(Case.untyped("Long cached", r -> (long) (r % 200 - 100)));
        out.add(Case.untyped("Long uncached", r -> 1_000_000_000_000L + r % 23));
        out.add(Case.untyped("Boolean", r -> r % 3 == 0));
        double nan2 = Double.longBitsToDouble(0x7ff8_0000_0000_0001L);
        out.add(Case.untyped("Double", r -> switch (r % 6)
        {
        case 0 -> Double.NaN;
        case 1 -> nan2;
        case 2 -> -0.0;
        case 3 -> 0.0;
        default -> r % 11 / 4.0;
        }));
        out.add(Case.untyped("mixed", r -> switch (r % 5)
        {
        case 0 -> "1";
        case 1 -> 1L;
        case 2 -> true;
        case 3 -> new DataValueString("1");
        default -> 1.0;
        }));
        out.add(Case.untyped("cells", r -> switch (r % 4)
        {
        case 0 -> ScalarSemantics.computedMissing();
        case 1 -> MISSING_INPUTS[r % 2];
        case 2 -> new DataValueMissing(MISSINGS[r % 3]);
        default -> "P" + r % 5;
        }));
        out.add(Case.untyped("lists", r -> r == 70_001 ? List.of("a", "b") : "L" + r % 9));
        out.add(new Case("typed", null, r -> r % 7 == 0 ? new DataValueMissing(MissingValue.MIS_A)
                : new DataValueString("T" + r % 13)));
        return out;
    }


    /** Everything a reader can ask of a carrier. */
    static String channels(TypedValue tv)
    {
        String present = tv.missing() != null ? "-" : spell(tv.present());
        return tv.type() + "|" + tv.missing() + "|"
                + (tv.sourceCell() == null ? "resolved" : "cell") + "|" + present + "|"
                + OperandCellChannelDifferentialTest.fingerprint(tv.cell());
    }


    private static String spell(Object o)
    {
        if (o instanceof Double d)
        {
            return "Double(" + Long.toHexString(Double.doubleToRawLongBits(d)) + ")";
        }
        return o.getClass().getName() + "(" + o + ")";
    }

    /** The read orders. */
    enum Order
    {
        IN_ROW_ORDER, OUT_OF_ORDER, SECOND_READER, STORE_FORM_WHILE_ARMED
    }

    /**
     * The row at which {@link Order#OUT_OF_ORDER} skips and {@link Order#STORE_FORM_WHILE_ARMED}
     * stores.
     */
    static final int J = 70_000;

    /**
     * Reads {@code v} in {@code order} after arming the freeze; answers the carrier each row ended
     * on (the read the test compares) — every row read at least once.
     */
    static TypedValue[] read(ComputedVector v, Order order)
    {
        ComputedVector.prepareFullScan(v, ROWS);
        TypedValue[] out = new TypedValue[ROWS];
        switch (order)
        {
        case IN_ROW_ORDER ->
        {
            for (int r = 0; r < ROWS; r++)
            {
                out[r] = v.value(r);
            }
        }
        case OUT_OF_ORDER ->
        {
            for (int r = 0; r < J; r++)
            {
                v.value(r);
            }
            v.value(J + 5); // a skip ends the freeze into the memo
            for (int r = 0; r < ROWS; r++)
            {
                out[r] = v.value(r);
            }
        }
        case SECOND_READER ->
        {
            for (int r = 0; r < ROWS; r++)
            {
                TypedValue first = v.value(r);
                if (r > 0)
                {
                    // a second reader one row behind re-reads a coded row
                    v.value(r - 1);
                }
                out[r] = first;
            }
        }
        case STORE_FORM_WHILE_ARMED ->
        {
            for (int r = 0; r < J; r++)
            {
                v.value(r);
            }
            ComputedVector.storeForm(v);
            for (int r = 0; r < ROWS; r++)
            {
                out[r] = v.value(r);
            }
        }
        }
        return out;
    }


    /**
     * The start HEAD's productions per row for {@code order}: once, but a {@code storeForm} at row
     * {@link #J} produces every row it has not read yet without keeping it — the freeze's uncoded
     * rows, or a memo's unread ones once the freeze ended — so a later read produces those rows
     * again ({@link ComputedVector#prepareFullScan}, "What it does not keep";
     * {@code ComputedVector.compacted}).
     */
    static int expectedCalls(Order order, int row)
    {
        return order == Order.STORE_FORM_WHILE_ARMED && row >= J ? 2 : 1;
    }


    /**
     * The rows the freeze codes under the start HEAD's rule, from the twin's carriers: up to the
     * first non-internable carrier or the first new key past the cap.
     */
    static int codedPrefix(TypedValue[] twin)
    {
        Set<InternKey> keys = new java.util.HashSet<>();
        for (int r = 0; r < twin.length; r++)
        {
            InternKey key = InternKey.of(twin[r]);
            if (key == null || (!keys.contains(key) && keys.size() + 1 > CAP))
            {
                return r;
            }
            keys.add(key);
        }
        return twin.length;
    }


    @Test
    void theFreezeAnswersTheStartHeadsCarriersPartitionAndProductions()
    {
        List<String> problems = new ArrayList<>();
        int vectors = 0;
        int frozen = 0;
        int memo = 0;
        int stringLevels = 0;
        for (Case c : cases())
        {
            int[][] twinCalls = new int[1][];
            ComputedVector twinVector = c.vector(twinCalls);
            TypedValue[] twin = new TypedValue[ROWS];
            for (int r = 0; r < ROWS; r++)
            {
                twin[r] = twinVector.value(r);
            }
            int coded = codedPrefix(twin);
            for (Order order : Order.values())
            {
                vectors++;
                int[][] calls = new int[1][];
                ComputedVector v = c.vector(calls);
                TypedValue[] got = read(v, order);
                String where = c.name() + " / " + order;
                // value channels, row by row, against the unfrozen memoised twin
                for (int r = 0; r < ROWS; r++)
                {
                    if (!channels(got[r]).equals(channels(twin[r])))
                    {
                        problems.add(where + " row " + r + ": " + channels(got[r]) + " vs "
                                + channels(twin[r]));
                        break;
                    }
                }
                // productions
                for (int r = 0; r < ROWS; r++)
                {
                    int expected = expectedCalls(order, r);
                    if (calls[0][r] != expected)
                    {
                        problems.add(where + " row " + r + ": produced " + calls[0][r]
                                + ", the start" + " HEAD produces it " + expected + " time(s)");
                        break;
                    }
                }
                // the identity partition over the coded rows (OUT_OF_ORDER codes up to J only)
                int prefix = order == Order.OUT_OF_ORDER ? Math.min(coded, J) : coded;
                Map<InternKey, TypedValue> levelOf = new HashMap<>();
                IdentityHashMap<TypedValue, Boolean> levels = new IdentityHashMap<>();
                for (int r = 0; r < prefix; r++)
                {
                    InternKey key = Objects.requireNonNull(InternKey.of(twin[r]));
                    TypedValue first = levelOf.putIfAbsent(key, got[r]);
                    if (first != null && first != got[r])
                    {
                        problems.add(where + " row " + r + ": not the level instance of its key");
                        break;
                    }
                    levels.put(got[r], Boolean.TRUE);
                }
                if (levels.size() != levelOf.size())
                {
                    problems.add(where + ": " + levelOf.size() + " keys answered by "
                            + levels.size() + " instances");
                }
                // after the coded prefix: a memo carrier per row, none of them a level, stable
                for (int r = prefix; r < ROWS; r++)
                {
                    if (levels.containsKey(got[r]) || v.value(r) != got[r])
                    {
                        problems.add(where + " row " + r + ": past the coded rows, not its own memo"
                                + " carrier");
                        break;
                    }
                }
                // the forms
                boolean publishes = coded == ROWS && order != Order.OUT_OF_ORDER;
                ComputedVector form = v.scanForm();
                if (publishes)
                {
                    frozen++;
                    if (form == null || v.hasRowMemo() || form.levelCount() != levelOf.size())
                    {
                        problems.add(
                                where + ": published " + (form != null) + ", memo " + v.hasRowMemo()
                                        + ", levels " + (form == null ? -1 : form.levelCount())
                                        + " vs keys " + levelOf.size());
                    }
                    else
                    {
                        for (int r = 0; r < ROWS; r++)
                        {
                            if (form.value(r) != got[r])
                            {
                                problems.add(where + " row " + r + ": the frozen form's code");
                                break;
                            }
                        }
                    }
                }
                else
                {
                    memo++;
                    if (form != null || !v.hasRowMemo())
                    {
                        problems.add(where + ": expected the memo, published " + (form != null)
                                + ", memo " + v.hasRowMemo());
                    }
                }
                // a String level is the interned instance
                for (TypedValue level : levels.keySet())
                {
                    if (level.sourceCell() == null && level.present() instanceof String s)
                    {
                        stringLevels++;
                        if (!isInterned(s))
                        {
                            problems.add(where + ": a String level not the interned instance");
                            break;
                        }
                    }
                }
            }
        }
        assertEquals(List.of(), problems);
        assertEquals(cases().size() * Order.values().length, vectors);
        int f = frozen;
        int m = memo;
        assertTrue(f >= 20 && m >= 10, () -> "published " + f + ", memo " + m);
        assertTrue(stringLevels > CAP, "String levels checked: " + stringLevels);
    }


    /** Whether {@code s} is the application interner's own instance (an identity question). */
    @SuppressWarnings("PMD.UseEqualsToCompareStrings")
    private static boolean isInterned(String s)
    {
        return CDT.intern(s) == s;
    }


    /**
     * The cap: {@code cap} distinct payloads freeze, {@code cap + 1} end into the memo at the row
     * of the first payload past it.
     */
    @Test
    void theCapHoldsForPayloadsOnEitherSideOfIt()
    {
        for (int distinct : new int[]
        {
                CAP - 1, CAP, CAP + 1
        })
        {
            Counted c = new Counted(r -> "D" + r % distinct);
            ComputedVector v = new ComputedVector(ROWS, DataValueType.STRING, c);
            read(v, Order.IN_ROW_ORDER);
            if (distinct <= CAP)
            {
                ComputedVector form = v.scanForm();
                assertNotNull(form, distinct + " distinct: published");
                assertEquals(distinct, form.levelCount());
            }
            else
            {
                assertNull(v.scanForm(), distinct + " distinct: no frozen form past the cap");
                assertTrue(v.hasRowMemo());
            }
        }
    }


    /** Several vectors in turn see the same payloads in different orders: no code leaks across. */
    @Test
    void eachVectorCodesItsOwnPayloads()
    {
        String[] a =
        {
                "X", "Y", "Z"
        };
        for (int shift = 0; shift < 3; shift++)
        {
            int s = shift;
            ComputedVector v = new ComputedVector(ROWS, DataValueType.STRING,
                    r -> a[(r + s) % a.length]);
            TypedValue[] got = read(v, Order.IN_ROW_ORDER);
            for (int r = 0; r < ROWS; r++)
            {
                assertEquals(a[(r + s) % a.length], got[r].present(), "shift " + s + " row " + r);
            }
            assertEquals(3, Objects.requireNonNull(v.scanForm()).levelCount());
        }
    }


    @SuppressWarnings("NullAway") // a producer breaking its contract: the backstop's case
    private static Object brokenPayload(int r)
    {
        return r == 9 ? null : "N" + r % 4;
    }


    /** A {@code null} payload is refused naming the producer, frozen or not. */
    @Test
    void aNullPayloadIsRefusedNamingTheProducerAsTheMemoisedReadRefusesIt()
    {
        ComputedVector twin = new ComputedVector(ROWS, DataValueType.STRING,
                ScanFreezeProbeDifferentialTest::brokenPayload);
        IllegalStateException expected = org.junit.jupiter.api.Assertions
                .assertThrows(IllegalStateException.class, () -> twin.value(9));
        ComputedVector v = new ComputedVector(ROWS, DataValueType.STRING,
                ScanFreezeProbeDifferentialTest::brokenPayload);
        ComputedVector.prepareFullScan(v, ROWS);
        for (int r = 0; r < 9; r++)
        {
            v.value(r);
        }
        IllegalStateException got = org.junit.jupiter.api.Assertions
                .assertThrows(IllegalStateException.class, () -> v.value(9));
        assertEquals(expected.getMessage(), got.getMessage());
        assertTrue(got.getMessage().contains("answered null at row 9"), got.getMessage());
    }


    /** The same payload class and value share a level; equal text of another class does not. */
    @Test
    void aPayloadSharesALevelOnlyWithTheSameClassAndValue()
    {
        Object[] payloads =
        {
                "1", 1L, true, "true", 1.0, new DataValueString("1")
        };
        ComputedVector v = new ComputedVector(ROWS, DataValueType.STRING,
                r -> payloads[r % payloads.length]);
        TypedValue[] got = read(v, Order.IN_ROW_ORDER);
        Set<String> seen = new TreeSet<>();
        for (int r = 0; r < payloads.length; r++)
        {
            assertSame(got[r], got[r + payloads.length], "row " + r + " shares its level");
            for (int q = 0; q < r; q++)
            {
                assertTrue(got[q] != got[r], "rows " + q + " and " + r + " keep apart");
            }
            seen.add(channels(got[r]));
        }
        assertEquals(payloads.length, seen.size(), "six observably different carriers: " + seen);
        assertEquals(payloads.length, Objects.requireNonNull(v.scanForm()).levelCount());
    }
}
