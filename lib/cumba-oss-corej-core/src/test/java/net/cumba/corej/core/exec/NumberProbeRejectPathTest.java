package net.cumba.corej.core.exec;

import static net.cumba.corej.core.testsupport.RejectPathCost.assertProbeRefusesWithoutThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.BitSet;
import java.util.List;
import java.util.Locale;
import net.cumba.datatable.IDataTable;
import org.junit.jupiter.api.Test;

/**
 * The reject-path pins of this package's sites (PLAN-engine-exceptions-as-control-flow EX-A2, EX-A3
 * and tier B, table 2 "a reject-path pin"): each answers a text the {@code NumberText} probe
 * refuses without reaching its kept JDK parse. Behind the exact double probe no text reaches that
 * parse only to be refused, so each control is a text the JDK reads plus one direct throw
 * ({@link #jdkRefusesDouble}). The answer is the same on both paths;
 * {@link net.cumba.corej.core.testsupport.RejectPathCost} tells the paths apart by what they
 * allocate.
 */
class NumberProbeRejectPathTest
{

    private static final int CALLS = 500;

    /**
     * {@code ScalarSemantics.parseDoubleOrNull} (EX-A3), behind {@code tryNumericRhs}: HS-2's own
     * grammar let letters through to the parse.
     */
    @Test
    void numericRhsRefusesALetterTextWithoutAThrow()
    {
        assertNull(ScalarSemantics.tryNumericRhs("Y123"));
        assertNull(ScalarSemantics.tryNumericRhs("1.2."), "two points: the probe refuses them");
        assertEquals(1234.0, ScalarSemantics.tryNumericRhs("1234"));
        Object[] sink = new Object[1];
        assertProbeRefusesWithoutThrow("ScalarSemantics.parseDoubleOrNull", CALLS,
                () -> callsOf(() -> sink[0] = ScalarSemantics.tryNumericRhs("Y123")),
                () -> callsOf(() ->
                {
                    sink[0] = ScalarSemantics.tryNumericRhs("1234");
                    sink[0] = jdkRefusesDouble("1.2.");
                }));
    }


    /**
     * {@code CellOrder.parse} (EX-A2): an ISO date passes its first / last character guard and the
     * JDK-only-form check, so it reached the parse.
     */
    @Test
    void cellOrderRefusesAnIsoDateWithoutAThrow()
    {
        assertFalse(CellOrder.isNumeric("2012-01-01"));
        assertFalse(CellOrder.isNumeric("1.2.3.4.56"), "points only: the probe refuses them");
        assertTrue(CellOrder.isNumeric("2012010100"));
        boolean[] sink = new boolean[1];
        assertProbeRefusesWithoutThrow("CellOrder.parse", CALLS,
                () -> callsOf(() -> sink[0] ^= CellOrder.isNumeric("2012-01-01")),
                () -> callsOf(() ->
                {
                    sink[0] ^= CellOrder.isNumeric("2012010100");
                    sink[0] ^= jdkRefusesDouble("1.2.3.4.56");
                }));
    }


    /** {@code ScalarSemantics.isIntegerString} (tier B). */
    @Test
    void isIntegerStringRefusesALetterTextWithoutAThrow()
    {
        assertFalse(ScalarSemantics.isIntegerString("Y123"));
        assertFalse(ScalarSemantics.isIntegerString("1.2."));
        assertTrue(ScalarSemantics.isIntegerString("1234"));
        boolean[] sink = new boolean[1];
        assertProbeRefusesWithoutThrow("ScalarSemantics.isIntegerString", CALLS,
                () -> callsOf(() -> sink[0] ^= ScalarSemantics.isIntegerString("Y123")),
                () -> callsOf(() ->
                {
                    sink[0] ^= ScalarSemantics.isIntegerString("1234");
                    sink[0] ^= jdkRefusesDouble("1.2.");
                }));
    }


    /**
     * {@code GroupSemantics.compareNumericFirstStringFallback} (tier B), the target comparator of
     * {@code not is_sorted_by}: one comparison per consecutive pair of a group.
     */
    @Test
    void sortTargetComparatorRefusesTextWithoutAThrow()
    {
        IDataTable refused = sortedBy("Y123");
        IDataTable read = sortedBy("1234");
        assertEquals(new BitSet(), GroupSemanticsCalls.targetIsNotSortedByViolations(refused,
                CALLS + 1, "AESPID", List.of("AESTDTC"), null));
        assertEquals(new BitSet(), GroupSemanticsCalls.targetIsNotSortedByViolations(
                sortedBy("1.2."), CALLS + 1, "AESPID", List.of("AESTDTC"), null));
        assertEquals(new BitSet(), GroupSemanticsCalls.targetIsNotSortedByViolations(read,
                CALLS + 1, "AESPID", List.of("AESTDTC"), null));
        BitSet[] sink = new BitSet[1];
        boolean[] thrown = new boolean[1];
        assertProbeRefusesWithoutThrow("GroupSemantics.compareNumericFirstStringFallback", CALLS,
                () -> sink[0] = GroupSemanticsCalls.targetIsNotSortedByViolations(refused,
                        CALLS + 1, "AESPID", List.of("AESTDTC"), null),
                () ->
                {
                    sink[0] = GroupSemanticsCalls.targetIsNotSortedByViolations(read, CALLS + 1,
                            "AESPID", List.of("AESTDTC"), null);
                    callsOf(() -> thrown[0] ^= jdkRefusesDouble("1.2."));
                });
    }


    /** {@link #CALLS} + 1 rows in date order, every target {@code aTarget} (equal: sorted). */
    private static IDataTable sortedBy(String aTarget)
    {
        String[] dates = new String[CALLS + 1];
        String[] targets = new String[CALLS + 1];
        for (int r = 0; r <= CALLS; r++)
        {
            dates[r] = String.format(Locale.ROOT, "%04d-01-01", 1000 + r);
            targets[r] = aTarget;
        }
        return RealTables.of("AE").str("AESTDTC", dates).str("AESPID", targets).build();
    }


    private static void callsOf(Runnable aCall)
    {
        for (int i = 0; i < CALLS; i++)
        {
            aCall.run();
        }
    }


    /**
     * One JDK refusal of the kind the site's kept catch meets, for the controls of these pins.
     * {@code NumberText.cannotBeJavaDouble} is exact, so no text reaches a double parse only to be
     * refused: each pin's control is a text that leaves the site on the same route without a throw
     * (one the JDK reads), plus one such direct throw per text. The refused text must cost a throw
     * less; without the probe both arms throw once per text and the gap is about zero, so each pin
     * is red-first.
     */
    private static boolean jdkRefusesDouble(String aText)
    {
        try
        {
            Double.parseDouble(aText);
            return false;
        }
        catch (NumberFormatException e)
        {
            return true;
        }
    }
}
