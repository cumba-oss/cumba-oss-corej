package net.cumba.corej.core.exec;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.BitSet;
import java.util.List;
import java.util.Locale;
import java.util.function.IntFunction;
import java.util.function.LongSupplier;
import net.cumba.corej.core.expr.eval.ColumnVector;
import net.cumba.corej.core.expr.eval.ExprCompiler;
import net.cumba.corej.core.expr.eval.Primitives;
import net.cumba.datatable.IDataTable;

/**
 * The EX-C8 constructed workloads of this module's sites that no section-5 test class reaches
 * (PLAN-engine-exceptions-as-control-flow section 5, EX-C8): EX-A1 and EX-A2, whose only evidence
 * is the real-run census, and the tier-B sites. A column of texts in each site's own reject shape,
 * driven through the site's entry point. Not a Surefire test: the quiet-window script runs it as a
 * plain JVM against the base jars and against the after jars, alternating, median of 3. It uses
 * only API both have (the private {@code ExprCompiler.parsesAsNumber} by reflection, as its pin
 * does).
 *
 * <p>
 * Usage: {@code ExC8Workload <site> [cells]} (default 10^6). One warm-up pass over a tenth of the
 * cells, then the timed pass; prints
 * {@code EXC8 site=<site> cells=<n> ms=<timed> digest=<answers>}. The digest summarises the answers
 * and must be equal for both bundles (no semantic change). Sites:
 * </p>
 * <ul>
 * <li>{@code is-numeric} &mdash; EX-A1 {@code Primitives.isParsableNumber}: one-letter texts under
 * {@code is_numeric} (the largest value-parse site of the real-data census);</li>
 * <li>{@code sort-key-iso} &mdash; EX-A2 {@code CellOrder.parse}: ISO dates compared as sort
 * keys;</li>
 * <li>{@code is-integer-string} &mdash; tier B {@code ScalarSemantics.isIntegerString};</li>
 * <li>{@code sort-comparator} &mdash; tier B
 * {@code GroupSemantics.compareNumericFirstStringFallback}, the target comparator of
 * {@code not is_sorted_by};</li>
 * <li>{@code parses-as-number} &mdash; tier B {@code ExprCompiler.parsesAsNumber}.</li>
 * </ul>
 */
public final class ExC8Workload
{

    private ExC8Workload()
    {
    }


    /**
     * Runs one site's workload and prints its line.
     *
     * @param aArgs
     *            the site, then optionally the cell count.
     */
    public static void main(String[] aArgs)
    {
        String site = aArgs[0];
        int cells = aArgs.length > 1 ? Integer.parseInt(aArgs[1]) : 1_000_000;
        long warm = workload(site, Math.max(2, cells / 10)).getAsLong();
        LongSupplier timed = workload(site, cells);
        long start = System.nanoTime();
        long digest = timed.getAsLong();
        long ms = (System.nanoTime() - start) / 1_000_000;
        System.out.println(
                String.format(Locale.ROOT, "EXC8 site=%s cells=%d ms=%d digest=%016x warm=%016x",
                        site, cells, ms, digest, warm));
    }


    /** The prepared workload of a site; running it answers the digest of its answers. */
    static LongSupplier workload(String aSite, int aCells)
    {
        return switch (aSite)
        {
        case "is-numeric" ->
        {
            IDataTable table = RealTables.of("T")
                    .str("X", cells(aCells, i -> String.valueOf((char) ('A' + i % 26)))).build();
            int column = table.getMetaData().getColumnIndex("X");
            ColumnVector vector = new ColumnVector("X", table.getColumn(column),
                    table.getMetaData().getColumn(column).getType());
            yield () -> digestOf(Primitives.isNumeric(vector, aCells, false));
        }
        case "sort-key-iso" ->
        {
            String[] keys = cells(aCells, i -> String.format(Locale.ROOT, "%04d-%02d-%02d",
                    1900 + i % 200, 1 + i % 12, 1 + i % 28));
            yield () ->
            {
                long d = 0;
                for (int i = 1; i < keys.length; i++)
                {
                    d = 31 * d + CellOrder.compareNumeric(keys[i - 1], keys[i]);
                }
                return d;
            };
        }
        case "is-integer-string" ->
        {
            String[] texts = cells(aCells, i -> "Y" + i);
            yield () ->
            {
                long d = 0;
                for (String t : texts)
                {
                    d = 31 * d + (ScalarSemantics.isIntegerString(t) ? 1 : 2);
                }
                return d;
            };
        }
        case "sort-comparator" ->
        {
            // strictly ascending, calendar-valid sort keys and non-numeric targets ascending in the
            // same order: no pair is out of order, so the loop never breaks and the comparator
            // meets every adjacent pair (one parse refusal each). Targets out of order end the
            // group's loop at the first violation and leave the site unmeasured (RV-P10c MED-1).
            String[] dates = cells(aCells, i -> String.format(Locale.ROOT, "%04d-%02d-%02d",
                    1000 + i / 336, 1 + i / 28 % 12, 1 + i % 28));
            String[] targets = cells(aCells, i -> String.format(Locale.ROOT, "AE%07d", i));
            IDataTable table = RealTables.of("AE").str("AESTDTC", dates).str("AESPID", targets)
                    .build();
            yield () -> digestOf(GroupSemanticsCalls.targetIsNotSortedByViolations(table, aCells,
                    "AESPID", List.of("AESTDTC"), null));
        }
        case "parses-as-number" ->
        {
            Method parses = parsesAsNumber();
            String[] texts = cells(aCells, i -> "Y" + i);
            yield () ->
            {
                long d = 0;
                for (String t : texts)
                {
                    d = 31 * d + (invoke(parses, t) ? 1 : 2);
                }
                return d;
            };
        }
        default -> throw new IllegalArgumentException("unknown site " + aSite);
        };
    }


    private static Method parsesAsNumber()
    {
        try
        {
            Method parses = ExprCompiler.class.getDeclaredMethod("parsesAsNumber", String.class);
            parses.setAccessible(true);
            return parses;
        }
        catch (NoSuchMethodException e)
        {
            throw new IllegalStateException(e);
        }
    }


    private static boolean invoke(Method aMethod, String aText)
    {
        try
        {
            return (Boolean) aMethod.invoke(null, aText);
        }
        catch (IllegalAccessException | InvocationTargetException e)
        {
            throw new IllegalStateException(e);
        }
    }


    private static long digestOf(BitSet aBits)
    {
        return ((long) aBits.cardinality() << 32) ^ aBits.hashCode();
    }


    static String[] cells(int aCells, IntFunction<String> aCell)
    {
        String[] out = new String[aCells];
        for (int i = 0; i < aCells; i++)
        {
            out[i] = aCell.apply(i);
        }
        return out;
    }
}
