package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.ref.WeakReference;
import java.util.List;
import net.cumba.corej.core.exec.ScalarSemantics;
import net.cumba.datatable.help.CDT;
import net.cumba.datatable.values.DataValueBoolean;
import net.cumba.datatable.values.DataValueDouble;
import net.cumba.datatable.values.DataValueLong;
import net.cumba.datatable.values.DataValueMissing;
import net.cumba.datatable.values.DataValueString;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;
import net.cumba.datatable.values.MissingValue;
import org.junit.jupiter.api.Test;

/**
 * The store forms of {@link ComputedVector} ({@code PLAN-corej-memory-footprint} §2.4, sink C): a
 * channel-by-channel differential over every row — the frozen (or materialised) form against the
 * uncompacted vector it came from — on every channel a reader can see: the carrier's type, its
 * missing identity, whether it has a source cell, its resolved value, and its cell's value, type
 * and text. Doubles are compared on raw bits, so {@code -0.0} vs {@code 0.0} and two NaN payloads
 * count as different. Plus: the conservative key refuses what it cannot tell apart, the frozen
 * {@code isBlank()} is the store-time answer of the WHOLE-COLUMN supplier (never the cells), the
 * frozen read is bounds-checked, a level's string is the interned instance, the fallback form is
 * producer-free (an inner vector is collectable while the outer stored form lives), and a list is
 * stored over its elements' store forms.
 */
class ComputedVectorCompactionTest
{

    private static final int ROWS = 240;

    /** A NaN with a payload that is neither the canonical quiet NaN nor a SAS missing. */
    private static final double ODD_NAN = Double.longBitsToDouble(0x7FF8000000000123L);

    /**
     * Ten resolved payloads of every internable class, cycled over the rows — and the computed
     * missing, a cell since NF §1 (it was a {@code null} payload).
     */
    private static final Object[] RESOLVED =
    {
            "A", "", "B", 1L, 2.0, -0.0, 0.0, true, ScalarSemantics.computedMissing(), "A"
    };

    /** Ten cell payloads: every internable cell class, .A–.Z markers, NaN payloads. */
    private static final IDataValue[] CELLS =
    {
            new DataValueString("X"), new DataValueString(""),
            new DataValueMissing(MissingValue.MIS), new DataValueMissing(MissingValue.MIS_A),
            new DataValueMissing(MissingValue.forValue(".Z")), new DataValueDouble(-0.0),
            new DataValueDouble(0.0), new DataValueDouble(ODD_NAN), new DataValueLong(7L),
            new DataValueBoolean(false)
    };

    private static ComputedVector untyped(DataValueType type, ComputedVector.Producer producer)
    {
        return new ComputedVector(ROWS, type, producer);
    }


    @Test
    void aResolvedVectorFreezesAndEveryChannelOfEveryRowIsUnchanged()
    {
        ComputedVector original = untyped(DataValueType.STRING, r -> RESOLVED[r % RESOLVED.length]);
        ComputedVector reference = untyped(DataValueType.STRING,
                r -> RESOLVED[r % RESOLVED.length]);
        ComputedVector.Stored stored = ComputedVector.storeForm(original);
        assertEquals("compacted", stored.form());
        ComputedVector frozen = assertInstanceOf(ComputedVector.class, stored.vector());
        assertTrue(frozen.isFrozen());
        assertTrue(frozen.isStored());
        assertChannelsEqual(reference, frozen);
    }


    @Test
    void aCellVectorFreezesAndEveryChannelOfEveryRowIsUnchanged()
    {
        ComputedVector.Producer cells = r -> copyOf(CELLS[r % CELLS.length]);
        ComputedVector.Stored stored = ComputedVector
                .storeForm(untyped(DataValueType.DOUBLE, cells));
        assertEquals("compacted", stored.form());
        assertChannelsEqual(untyped(DataValueType.DOUBLE, cells), stored.vector());
    }


    @Test
    void aTypedVectorFreezesAndEveryChannelOfEveryRowIsUnchanged()
    {
        ComputedVector.CellProducer cells = r -> copyOf(CELLS[r % CELLS.length]);
        ComputedVector.Stored stored = ComputedVector
                .storeForm(ComputedVector.typed(ROWS, DataValueType.STRING, cells));
        assertEquals("compacted", stored.form());
        assertChannelsEqual(ComputedVector.typed(ROWS, DataValueType.STRING, cells),
                stored.vector());
    }


    @Test
    void theComputedMissingFreezesAsItsOwnLevel()
    {
        ComputedVector.Producer p = r -> r % 3 == 0 ? ScalarSemantics.computedMissing() : "V";
        ComputedVector.Stored stored = ComputedVector.storeForm(untyped(DataValueType.STRING, p));
        assertChannelsEqual(untyped(DataValueType.STRING, p), stored.vector());
    }


    /**
     * The conservative key (§2.4 item 3): -0.0 and 0.0, two NaN payloads, "" and a missing, a Long
     * 1 and a Double 1.0 are different levels — the differential above would not see a merge of two
     * values that render alike, so the level count is asserted too.
     */
    @Test
    void valuesThatRenderAlikeStayDifferentLevels()
    {
        Object[] alike =
        {
                -0.0, 0.0, Double.NaN, ODD_NAN, 1L, 1.0, "", ScalarSemantics.computedMissing()
        };
        ComputedVector frozen = (ComputedVector) ComputedVector
                .storeForm(untyped(DataValueType.DOUBLE, r -> alike[r % alike.length])).vector();
        java.util.Set<TypedValue> levels = java.util.Collections
                .newSetFromMap(new java.util.IdentityHashMap<>());
        for (int r = 0; r < ROWS; r++)
        {
            levels.add(frozen.value(r));
        }
        assertEquals(alike.length, levels.size(), "one level per distinguishable value");
        assertEquals(Double.doubleToRawLongBits(ODD_NAN),
                Double.doubleToRawLongBits((Double) frozen.value(3).present()));
    }


    @Test
    void aRowThatIsNotInternableKeepsTheMaterialisedForm()
    {
        // a list payload, and the engine's NumberCell (equals compares text only): no key
        ComputedVector.Producer p = r -> r % 2 == 0 ? List.of("a", "b") : DataValues.number(r % 4);
        ComputedVector.Stored stored = ComputedVector.storeForm(untyped(DataValueType.STRING, p));
        assertEquals("fallback:not-internable", stored.form());
        ComputedVector fallback = (ComputedVector) stored.vector();
        assertTrue(fallback.isStored());
        assertFalse(fallback.isFrozen());
        assertChannelsEqual(untyped(DataValueType.STRING, p), fallback);
    }


    @Test
    void aHighCardinalityVectorKeepsTheMaterialisedFormAndInternsItsStrings()
    {
        String loaded = CDT.intern(fresh("SUBJ-7")); // a "loaded" string, interned
        ComputedVector.Producer p = r -> fresh("SUBJ-" + r);
        ComputedVector.Stored stored = ComputedVector.storeForm(untyped(DataValueType.STRING, p));
        assertEquals("fallback:cardinality", stored.form(), "k > rows / 2");
        ComputedVector fallback = (ComputedVector) stored.vector();
        assertChannelsEqual(untyped(DataValueType.STRING, p), fallback);
        assertSame(loaded, fallback.value(7).present(),
                "a fallback string is the interned instance (MO1)");
    }


    @Test
    void aLevelStringIsTheInternedInstanceOfAnEqualLoadedString()
    {
        String loaded = CDT.intern(fresh("HEMATOLOGY"));
        ComputedVector frozen = (ComputedVector) ComputedVector.storeForm(
                untyped(DataValueType.STRING, r -> r % 2 == 0 ? fresh("HEMATOLOGY") : "OTHER"))
                .vector();
        assertTrue(frozen.isFrozen());
        assertSame(loaded, frozen.value(0).present());
        assertSame(frozen.value(0), frozen.value(2), "a level is one carrier for all its rows");
    }


    /**
     * MED-6 of the confirmation look: {@code blank} is the WHOLE-COLUMN supplier (a joined vector
     * asks its source column), never derivable from the cells. A vector whose cells are all missing
     * while its supplier says "not blank" keeps "not blank"; the opposite case keeps "blank".
     */
    @Test
    void theFrozenBlanknessIsTheSuppliersStoreTimeAnswerNotTheCells()
    {
        ComputedVector.CellProducer allMissing = _ -> new DataValueMissing(MissingValue.MIS);
        ComputedVector notBlank = ComputedVector.typed(ROWS, DataValueType.STRING, allMissing,
                "X.COL", () -> false);
        ComputedVector blank = ComputedVector.typed(ROWS, DataValueType.STRING,
                _ -> new DataValueString("present"), "X.COL", () -> true);
        Vector frozenNotBlank = ComputedVector.storeForm(notBlank).vector();
        Vector frozenBlank = ComputedVector.storeForm(blank).vector();
        assertFalse(frozenNotBlank.isBlank());
        assertTrue(frozenBlank.isBlank());
        assertEquals("X.COL", frozenBlank.gatedName(), "the gated name survives");
        assertEquals(DataValueType.STRING, frozenBlank.declaredType());
    }


    @Test
    void aFrozenReadPastTheLastRowThrows()
    {
        ComputedVector frozen = (ComputedVector) ComputedVector
                .storeForm(untyped(DataValueType.STRING, _ -> "same")).vector();
        assertTrue(frozen.isFrozen());
        assertThrows(IndexOutOfBoundsException.class, () -> frozen.value(ROWS));
        assertThrows(IndexOutOfBoundsException.class, () -> frozen.value(-1));
    }


    @Test
    void zeroRowsAndOneRowStoreCleanly()
    {
        Vector none = ComputedVector
                .storeForm(new ComputedVector(0, DataValueType.STRING, _ -> "x")).vector();
        assertThrows(IndexOutOfBoundsException.class, () -> none.value(0));
        Vector one = ComputedVector.storeForm(new ComputedVector(1, DataValueType.STRING, _ -> "x"))
                .vector();
        assertEquals("x", one.value(0).present());
    }


    /**
     * MED-1 of the confirmation look: a stored form — frozen or the materialised fallback — keeps
     * no producer, so an outer vector computed from an inner one does not pin the inner one: once
     * nothing else holds it, the inner vector is collectable while the outer stored form lives.
     */
    @Test
    // the claim is reachability, which only a collection can show; the loop is bounded
    @SuppressWarnings("PMD.DoNotCallGarbageCollectionExplicitly")
    void aStoredFormPinsNothingItWasComputedFrom()
    {
        for (boolean highCardinality : new boolean[]
        {
                false, true
        })
        {
            List<Object> pair = storedOuterAndWeakInner(highCardinality);
            Vector stored = (Vector) pair.get(0);
            @SuppressWarnings("unchecked")
            WeakReference<ComputedVector> innerRef = (WeakReference<ComputedVector>) pair.get(1);
            for (int i = 0; i < 50 && innerRef.get() != null; i++)
            {
                System.gc();
                byte[] churn = new byte[1 << 20];
                assertEquals(0, churn[0]);
            }
            assertNull(innerRef.get(), "the inner vector is unreachable once only the stored"
                    + " outer form holds the result (highCardinality=" + highCardinality + ")");
            assertEquals("v1!", stored.value(1).present(), "the stored form still answers");
        }
    }


    /** The stored outer form and a weak reference to the inner vector; no strong one survives. */
    private static List<Object> storedOuterAndWeakInner(boolean highCardinality)
    {
        ComputedVector inner = untyped(DataValueType.STRING,
                highCardinality ? r -> "v" + r : r -> "v" + (r % 3));
        ComputedVector outer = untyped(DataValueType.STRING, r -> inner.value(r).present() + "!");
        return List.of(ComputedVector.storeForm(outer).vector(), new WeakReference<>(inner));
    }


    @Test
    void aListIsStoredOverItsElementsStoreFormsWithoutARowMemo()
    {
        ComputedVector a = untyped(DataValueType.STRING, r -> "a" + (r % 2));
        ComputedVector b = untyped(DataValueType.STRING, r -> "b" + (r % 4));
        ListVector list = new ListVector(ROWS, List.of(a, b));
        ComputedVector.Stored stored = ComputedVector.storeForm(list);
        ListVector storedList = assertInstanceOf(ListVector.class, stored.vector());
        assertNotSame(list, storedList);
        for (Vector element : storedList.elements())
        {
            assertTrue(((ComputedVector) element).isStored(), "every element is a store form");
        }
        ListVector reference = new ListVector(ROWS,
                List.of(untyped(DataValueType.STRING, r -> "a" + (r % 2)),
                        untyped(DataValueType.STRING, r -> "b" + (r % 4))));
        for (int r = 0; r < ROWS; r++)
        {
            assertEquals(String.valueOf(reference.value(r).present()),
                    String.valueOf(storedList.value(r).present()));
            assertNotSame(storedList.value(r), storedList.value(r), "no row memo is kept");
        }
    }


    @Test
    void anAlreadyStoredOrNonComputedVectorIsStoredAsItIs()
    {
        Vector frozen = ComputedVector.storeForm(untyped(DataValueType.STRING, _ -> "x")).vector();
        ComputedVector.Stored again = ComputedVector.storeForm(frozen);
        assertSame(frozen, again.vector());
        assertEquals("as-is", again.form());
        ConstVector constant = ConstVector.of("c");
        assertSame(constant, ComputedVector.storeForm(constant).vector());
    }


    @Test
    void theEstimateOfAFrozenFormIsFarBelowThePerRowEstimate()
    {
        ComputedVector big = new ComputedVector(100_000, DataValueType.STRING, r -> "L" + (r % 10));
        long perRow = big.estimatedBytes();
        ComputedVector frozen = (ComputedVector) ComputedVector.storeForm(big).vector();
        assertTrue(frozen.isFrozen());
        assertTrue(frozen.estimatedBytes() * 20 < perRow,
                () -> "frozen " + frozen.estimatedBytes() + " vs per-row " + perRow);
    }

    // -----------------------------------------------------------------------
    // the differential
    // -----------------------------------------------------------------------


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
            assertEquals(Double.doubleToRawLongBits(ec.getValueAsDouble()),
                    Double.doubleToRawLongBits(ac.getValueAsDouble()), at + " cell double");
        }
    }


    /** A comparison key: a Double by its raw bits, anything else by itself. */
    private static Object key(Object o)
    {
        return o instanceof Double d ? "D" + Double.doubleToRawLongBits(d)
                : o == null ? "null" : List.of(o.getClass().getName(), o.toString());
    }


    /** A fresh cell equal to {@code c}: each row of a real producer has its own instance. */
    private static IDataValue copyOf(IDataValue c)
    {
        return switch (c)
        {
        case DataValueString s -> new DataValueString(s.getValue());
        case DataValueDouble d -> new DataValueDouble(d.getValueAsDouble());
        case DataValueLong l -> new DataValueLong(l.getValue());
        case DataValueBoolean b -> new DataValueBoolean(b.getValue());
        case DataValueMissing m -> new DataValueMissing(m.getValue());
        default -> c;
        };
    }


    /**
     * Review RB7a L8: the row that decides the materialised fallback is produced ONCE — the scan
     * reads it, and the fallback reuses the scanned carrier. Red-first: at {@code ad2ddcaf} the
     * trigger row was produced twice (ROWS + 1 productions).
     */
    @Test
    void theRowThatDecidesTheFallbackIsProducedOnce()
    {
        int[] productions = new int[ROWS];
        ComputedVector v = untyped(DataValueType.STRING, r ->
        {
            productions[r]++;
            return "SUBJ-" + r;
        });
        assertEquals("fallback:cardinality", ComputedVector.storeForm(v).form());
        for (int r = 0; r < ROWS; r++)
        {
            assertEquals(1, productions[r], "row " + r);
        }
    }


    /**
     * Review RB7a L2: a vector whose materialised fallback would be estimated above the cache's
     * store limit is handed back as it is — lazy, nothing interned or forced, form
     * {@code uncached:<reason>} — since the cache would return that form uncached anyway; a list
     * holding such an element is handed back as it is too.
     */
    @Test
    void aFallbackAboveTheStoreLimitIsHandedBackLazy()
    {
        ComputedVector v = untyped(DataValueType.STRING, r -> "SUBJ-" + r);
        ComputedVector.Stored stored = ComputedVector.storeForm(v, 1_000);
        assertSame(v, stored.vector(), "the lazy vector itself");
        assertEquals("uncached:fallback:cardinality", stored.form());
        assertFalse(v.isStored());
        ListVector list = ListVector.unmemoised(ROWS, List.of(v));
        assertSame(list, ComputedVector.storeForm(list, 1_000).vector());
        assertTrue(
                ((ComputedVector) ComputedVector.storeForm(v, Long.MAX_VALUE).vector()).isStored(),
                "below the limit the materialised form is built");
    }


    /** A new String instance equal to {@code s} — never the literal's interned one. */
    private static String fresh(String s)
    {
        return String.valueOf(s.toCharArray());
    }

}
