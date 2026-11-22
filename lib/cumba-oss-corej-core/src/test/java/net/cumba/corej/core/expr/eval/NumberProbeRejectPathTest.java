package net.cumba.corej.core.expr.eval;

import static net.cumba.corej.core.testsupport.RejectPathCost.assertProbeRefusesWithoutThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.Arrays;
import java.util.BitSet;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;
import org.junit.jupiter.api.Test;

/**
 * The reject-path pins of this package's sites (PLAN-engine-exceptions-as-control-flow EX-A1, EX-A6
 * and EX-A9, table 2 "a reject-path pin"): each answers a text the {@code NumberText} probe refuses
 * without reaching its kept JDK parse. Behind the exact double probe no text reaches that parse
 * only to be refused, so each control is a text the JDK reads plus one direct throw
 * ({@link #jdkRefusesDouble}). The answer is the same on both paths;
 * {@link net.cumba.corej.core.testsupport.RejectPathCost} tells the paths apart by what they
 * allocate.
 */
class NumberProbeRejectPathTest
{

    private static final int CALLS = 500;

    /** {@code DataValues$1.getValueAsDouble} (EX-A6): the engine's own text cell. */
    @Test
    void engineTextCellRefusesALetterTextWithoutAThrow()
    {
        IDataValue refused = DataValues.of("Y123");
        IDataValue read = DataValues.of("1234");
        assertEquals(Double.doubleToRawLongBits(Double.NaN),
                Double.doubleToRawLongBits(refused.getValueAsDouble()));
        assertEquals(Double.doubleToRawLongBits(Double.NaN),
                Double.doubleToRawLongBits(DataValues.of("1.2.").getValueAsDouble()));
        assertEquals(1234.0, read.getValueAsDouble());
        double[] sink = new double[1];
        assertProbeRefusesWithoutThrow("DataValues.getValueAsDouble", CALLS,
                () -> callsOf(() -> sink[0] += refused.getValueAsDouble()), () -> callsOf(() ->
                {
                    sink[0] += read.getValueAsDouble();
                    sink[0] += jdkRefusesDouble("1.2.") ? 1 : 0;
                }));
    }


    /** {@code Primitives.parseOrNull} (EX-A9), behind {@code targetAsDouble}. */
    @Test
    void targetAsDoubleRefusesALetterTextWithoutAThrow()
    {
        TypedValue refused = TypedValue.resolved(DataValueType.STRING, "Y123");
        TypedValue read = TypedValue.resolved(DataValueType.STRING, "1234");
        assertNull(Primitives.targetAsDouble(refused));
        assertNull(Primitives.targetAsDouble(TypedValue.resolved(DataValueType.STRING, "1.2.")));
        assertEquals(1234.0, Primitives.targetAsDouble(read));
        Object[] sink = new Object[1];
        assertProbeRefusesWithoutThrow("Primitives.parseOrNull", CALLS,
                () -> callsOf(() -> sink[0] = Primitives.targetAsDouble(refused)),
                () -> callsOf(() ->
                {
                    sink[0] = Primitives.targetAsDouble(read);
                    sink[0] = jdkRefusesDouble("1.2.");
                }));
    }


    /**
     * {@code Primitives.isParsableNumber} (EX-A1), behind {@code is_numeric} over a text column:
     * the largest value-parse site of the real-data census (one-letter texts).
     */
    @Test
    void isNumericRefusesALetterColumnWithoutAThrow()
    {
        IDataTable refused = column("Y123");
        IDataTable read = column("1234");
        assertEquals(new BitSet(),
                Primitives.isNumeric(VectorLayerTest.col(refused, "X"), CALLS, false));
        assertEquals(new BitSet(),
                Primitives.isNumeric(VectorLayerTest.col(column("1.2."), "X"), CALLS, false));
        assertEquals(CALLS,
                Primitives.isNumeric(VectorLayerTest.col(read, "X"), CALLS, false).cardinality());
        BitSet[] sink = new BitSet[1];
        boolean[] thrown = new boolean[1];
        assertProbeRefusesWithoutThrow("Primitives.isParsableNumber", CALLS,
                () -> sink[0] = Primitives.isNumeric(VectorLayerTest.col(refused, "X"), CALLS,
                        false),
                () ->
                {
                    sink[0] = Primitives.isNumeric(VectorLayerTest.col(read, "X"), CALLS, false);
                    callsOf(() -> thrown[0] ^= jdkRefusesDouble("1.2."));
                });
    }


    private static IDataTable column(String aCell)
    {
        String[] cells = new String[CALLS];
        Arrays.fill(cells, aCell);
        return MockTable.of().col("X", cells).build();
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
