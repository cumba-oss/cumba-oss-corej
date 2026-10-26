package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import net.cumba.corej.core.exec.group.GroupIndex;
import net.cumba.corej.core.exec.group.GroupingFixtures;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.GroupKeyPolicy;
import net.cumba.datatable.values.MissingValue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Review RB7b M1: under a discarding policy ({@code DROP_MISSING_KEYS}, the {@code within:}
 * default) every row asks each key column whether its cell is blank, and that question used to box
 * a {@code KeyCellReader.read} identity AND a data value per cell — about 70 million objects for
 * one CDISC-CG0562 grouping on FT, against the claim of {@code ad2ddcaf} (MO6 (b)) that a grouping
 * pass allocates nothing per cell. On the fast reader ({@code ColumnCachedDataTable}) the blank
 * question is now answered from the primitive read: the index build allocates its own arrays (a
 * group per row, the rows in CSR form, the small slot table) and nothing per cell.
 *
 * <p>
 * ⚑ A class of its own, measured in a fresh JVM, and excluded from Pitest
 * ({@code pitest.excludedTestClasses}): Pitest's line-coverage instrumentation allocates inside the
 * measured methods. Planted control: the old
 * {@code policy.isBlankKeyComponent(cellOf(reader.read(row)))} restored in
 * {@code ReaderColumn.blank} reds this test (it allocates two objects per cell and column).
 * </p>
 */
class GroupIndexAllocationTest
{

    private static final int ROWS = 20_000;

    /**
     * STRING, DOUBLE and LONG key columns of few distinct values, blanks and missings among them.
     */
    private static IDataTable table()
    {
        Object[] s = new Object[ROWS];
        Object[] d = new Object[ROWS];
        Object[] l = new Object[ROWS];
        for (int r = 0; r < ROWS; r++)
        {
            s[r] = r % 17 == 0 ? "" : r % 19 == 0 ? MissingValue.MIS : "S" + r % 7;
            d[r] = r % 23 == 0 ? MissingValue.MIS_A : (double) (r % 5);
            l[r] = r % 29 == 0 ? MissingValue.MIS : (long) (r % 3);
        }
        return GroupingFixtures.table("ALLOC", new String[]
        {
                "S", "D", "L"
        }, new DataValueType[]
        {
                DataValueType.STRING, DataValueType.DOUBLE, DataValueType.LONG
        }, s, d, l);
    }


    /**
     * The measurement runs in a FRESH JVM ({@link Probe}): this module's suite mocks
     * {@code IDataValue} / {@code IDataTableColumn} with Mockito's inline mock maker, which
     * retransforms the datatable classes so their methods allocate — measured in the shared fork,
     * the same build read 6–12 MB instead of the 0.2 MB of its own arrays.
     */
    @Test
    void aDiscardingIndexBuildAllocatesNothingPerCell(@TempDir Path dir) throws Exception
    {
        Path result = dir.resolve("allocated.txt");
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Process probe = new ProcessBuilder(java, "-Xmx512m",
                "-Duser.home=" + System.getProperty("user.home"), "-cp",
                System.getProperty("java.class.path"), Probe.class.getName(), result.toString())
                        .redirectErrorStream(true).redirectOutput(dir.resolve("probe.log").toFile())
                        .start();
        assertTrue(probe.waitFor(120, TimeUnit.SECONDS), "the probe JVM finished");
        assertEquals(0, probe.exitValue(), () -> read(dir.resolve("probe.log")));
        String measured = Files.readString(result).trim();
        int space = measured.indexOf(' ');
        long allocated = Long.parseLong(measured.substring(0, space));
        long excluded = Long.parseLong(measured.substring(space + 1));
        // the index's own arrays: a group per row and the CSR rows (8 B a row), the slot table and
        // the per-group arrays (few groups here); a boxed identity plus a data value per cell of
        // three key columns would be well above 100 B a row (measured at ad2ddcaf: 187 B a row)
        assertTrue(allocated < 16L * ROWS, () -> "the index build allocated " + allocated
                + " B for " + ROWS + " rows of three key columns");
        assertTrue(excluded > 0, "the discarding policy excluded the blank-keyed rows");
    }


    private static String read(Path p)
    {
        try
        {
            return Files.readString(p);
        }
        catch (java.io.IOException e)
        {
            return e.toString();
        }
    }

    /** The measurement, in its own JVM: allocated bytes and excluded rows into the given file. */
    static final class Probe
    {

        private Probe()
        {
        }


        /**
         * Measures one discarding index build after a warm-up.
         *
         * @param args
         *            the result file
         * @throws Exception
         *             on a failure to write it
         */
        public static void main(String[] args) throws Exception
        {
            com.sun.management.ThreadMXBean mx = (com.sun.management.ThreadMXBean) ManagementFactory
                    .getThreadMXBean();
            if (!mx.isThreadAllocatedMemorySupported() || !mx.isThreadAllocatedMemoryEnabled())
            {
                throw new IllegalStateException("this JVM cannot measure per-thread allocation");
            }
            IDataTable t = table();
            int[] columns =
            {
                    0, 1, 2
            };
            for (int i = 0; i < 3; i++)
            {
                IndexHelper.index(t, columns, null, GroupKeyPolicy.DROP_MISSING_KEYS, "alloc");
            }
            long before = mx.getCurrentThreadAllocatedBytes();
            GroupIndex index = IndexHelper.index(t, columns, null, GroupKeyPolicy.DROP_MISSING_KEYS,
                    "alloc");
            long allocated = mx.getCurrentThreadAllocatedBytes() - before;
            int excluded = 0;
            for (int r = 0; r < ROWS; r++)
            {
                if (index.groupOf(r) < 0)
                {
                    excluded++;
                }
            }
            Files.writeString(Path.of(args[0]), allocated + " " + excluded);
        }
    }
}
