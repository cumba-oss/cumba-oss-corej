package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import net.cumba.corej.core.expr.eval.ColumnVector;
import net.cumba.corej.core.expr.eval.ComputedVector;
import net.cumba.corej.core.expr.eval.ConstVector;
import net.cumba.corej.core.expr.eval.EvalFunction;
import net.cumba.corej.core.expr.eval.EvalRun;
import net.cumba.corej.core.expr.eval.FunctionRegistry;
import net.cumba.corej.core.expr.eval.Primitives;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.IDataTableColumn;
import net.cumba.datatable.values.DataValueMissing;
import net.cumba.datatable.values.DataValueString;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;
import net.cumba.datatable.values.MissingValue;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code PLAN-engine-operand-carrier-allocation} §8 (c): the operand reads the plan converts build
 * no per-row {@code TypedValue} carrier. Before the plan a scan over a joined dotted reference (a
 * {@code ComputedVector.typedLookup}) built one carrier per row only for {@code Vector.cell} to
 * hand its cell back (CC-1), and {@code upper} / {@code lower}, {@code len}, {@code dy} and
 * {@code date_diff_days} read {@code x.value(row)} for a cell and its missing identity (CC-2) — on
 * the sdtm-big R2 run 3.98 % and 5.31 % of everything the engine allocated.
 *
 * <p>
 * ⚑ <b>Every subject is measured as the difference to a twin</b> (pre-go review H1): the consumer
 * allocates its own objects whatever the operand read does — a scan its result {@code BitSet}, the
 * outer {@code upper(X)} / {@code dy(...)} vector its own carrier per row (its memo below 65 536
 * rows, the scan freeze's carrier and key at or above) — so a twin runs the same consumer over an
 * operand that reads nothing: for a scan subject a {@link ColumnVector} over the same pre-built
 * cells (its {@code cell(row)} hands the column's cell over, MP-T5 (a)); for a function subject an
 * untyped {@link ComputedVector} of the same row count whose producer returns the subject's
 * expected per-row results, built before the measurement, without reading the operand. The
 * allowance beyond the twin is zero: under 1 KB in total per subject.
 * </p>
 *
 * <p>
 * ⚑ <b>Mixed call sites first</b> (pre-go review M1): escape analysis can scalar-replace a carrier
 * at a monomorphic call site (R2 held {@code StudyDay:77} at 0.002 % against {@code :78} at 1.103
 * %), so before any measurement {@link Probe#warmUp} drives several {@code Vector} kinds, each
 * through several producer lambdas, through the scan predicates, the case folds, {@code len} and
 * both date kernels; the warm-up's population is written out and asserted here, not trusted.
 * </p>
 *
 * <p>
 * A class of its own, measured in a fresh JVM ({@link Probe}), and excluded from Pitest
 * ({@code pitest.excludedTestClasses}), the shape of {@link GroupIndexAllocationTest}: this
 * module's suite uses Mockito's inline mock maker, which retransforms classes so they allocate, and
 * Pitest's coverage instrumentation allocates inside the measured methods.
 * </p>
 */
class OperandCarrierAllocationTest
{

    /** Row reads per subject inside the measured window. */
    static final int ROWS = 1_000_000;

    /** The fewest rows the mixed warm-up's producers produce before any measurement. */
    static final int WARM_UP_ROWS = 200_000;

    /** The rows of each warm-up vector: above the scan freeze's threshold, so it is warmed too. */
    static final int WARM_UP_VECTOR_ROWS = 70_000;

    /** The allowance beyond the twin, in bytes, per subject. */
    static final long ALLOWANCE = 1024;

    private static Map<String, long[]> measured;

    private static Map<String, String> warmUp;

    private static long a4Productions = -1;

    /**
     * Runs the probe JVM once; each test asserts one subject.
     *
     * @param dir
     *            a scratch directory for the result and the log
     * @throws Exception
     *             on a failure to start or read the probe
     */
    @BeforeAll
    static void measure(@TempDir Path dir) throws Exception
    {
        Path result = dir.resolve("allocated.txt");
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Process probe = new ProcessBuilder(java, "-Xmx768m",
                "-Duser.home=" + System.getProperty("user.home"), "-cp",
                System.getProperty("java.class.path"), Probe.class.getName(), result.toString())
                        .redirectErrorStream(true).redirectOutput(dir.resolve("probe.log").toFile())
                        .start();
        assertTrue(probe.waitFor(300, TimeUnit.SECONDS), "the probe JVM finished");
        assertEquals(0, probe.exitValue(), () -> read(dir.resolve("probe.log")));
        Map<String, long[]> bytes = new HashMap<>();
        Map<String, String> facts = new HashMap<>();
        for (String line : Files.readAllLines(result))
        {
            if (line.startsWith("# warmup "))
            {
                for (String kv : line.substring("# warmup ".length()).split(" ", -1))
                {
                    int eq = kv.indexOf('=');
                    facts.put(kv.substring(0, eq), kv.substring(eq + 1));
                }
                continue;
            }
            if (line.startsWith("# a4productions "))
            {
                a4Productions = Long.parseLong(line.substring("# a4productions ".length()));
                continue;
            }
            if (line.startsWith("#"))
            {
                continue;
            }
            String[] parts = line.split(" ", -1);
            bytes.put(parts[0], new long[]
            {
                    Long.parseLong(parts[1]), Long.parseLong(parts[2])
            });
        }
        measured = bytes;
        warmUp = facts;
        StringBuilder report = new StringBuilder();
        for (Map.Entry<String, long[]> e : new java.util.TreeMap<>(bytes).entrySet())
        {
            long[] st = e.getValue();
            report.append(String.format(
                    "%n  %s: subject %d B, twin %d B, beyond the twin %d B" + " (%.2f B per row)",
                    e.getKey(), st[0], st[1], st[0] - st[1], (st[0] - st[1]) / (double) ROWS));
        }
        System.out.println("OperandCarrierAllocationTest measured (" + ROWS + " rows per subject):"
                + report + "\n  warm-up: " + facts);
    }


    @Test
    void theWarmUpDroveMixedCallSites()
    {
        Set<String> kinds = Set.of(warmUp.get("kinds").split(",", -1));
        assertTrue(kinds.containsAll(Set.of("ColumnVector", "ComputedVector", "ConstVector")),
                "Vector kinds through the scan: " + kinds);
        assertTrue(Long.parseLong(warmUp.get("columnTypes")) >= 3,
                "ColumnVector over STRING, DOUBLE and LONG");
        for (String producerKind : List.of("lookupLambdas", "typedLambdas", "untypedLambdas"))
        {
            assertTrue(Long.parseLong(warmUp.get(producerKind)) >= 3,
                    producerKind + ": at least three distinct producer lambda classes");
        }
        // recorded at each call site, never a constant (pack review lane 2 L2)
        assertEquals(Set.of("isCompleteDatePart", "starts_with", "contains", "empty", "membership"),
                Set.of(warmUp.get("predicates").split(",", -1)),
                "the scan predicates the subjects reach");
        assertEquals(Set.of("upper", "lower", "len", "dy", "date_diff_days"),
                Set.of(warmUp.get("functions").split(",", -1)), "the kernels the subjects reach");
        // the producers' own row count, not a product of constants
        assertTrue(Long.parseLong(warmUp.get("rows")) >= WARM_UP_ROWS,
                () -> "warm-up rows produced " + warmUp.get("rows"));
    }


    /** A1: {@code is_complete_date_part} over a joined dotted reference (CC-1). */
    @Test
    void a1IsCompleteDatePartOverATypedLookupBuildsNoCarrier()
    {
        assertNoCarrierBeyondTheTwin("A1-isCompleteDatePart");
    }


    /** A1: {@code empty} over a joined dotted reference (CC-1). */
    @Test
    void a1EmptyOverATypedLookupBuildsNoCarrier()
    {
        assertNoCarrierBeyondTheTwin("A1-empty");
    }


    /** A2: {@code upper} over a column (CC-2). */
    @Test
    void a2UpperOverAColumnReadsNoCarrier()
    {
        assertNoCarrierBeyondTheTwin("A2-upper");
    }


    /** A2b: {@code len} over a column (CC-2, the ride-along of review L3). */
    @Test
    void a2bLenOverAColumnReadsNoCarrier()
    {
        assertNoCarrierBeyondTheTwin("A2b-len");
    }


    /** A3: {@code dy} over a column date and a joined dotted reference (CC-2 with CC-1). */
    @Test
    void a3StudyDayReadsNoCarrier()
    {
        assertNoCarrierBeyondTheTwin("A3-dy");
    }


    /** A3b: {@code date_diff_days}, {@code dy}'s twin kernel (OC-T4). */
    @Test
    void a3bDateDiffDaysReadsNoCarrier()
    {
        assertNoCarrierBeyondTheTwin("A3b-date_diff_days");
    }


    /**
     * A4′ (review L5): {@code starts_with} over a joined dotted reference — CC-1 alone: the second
     * read of {@code membershipOperand} happens only for {@code contains}.
     */
    @Test
    void a4PrimeStartsWithOverATypedLookupBuildsNoCarrier()
    {
        assertNoCarrierBeyondTheTwin("A4p-starts_with");
    }


    /**
     * A4 (P3, CC-3): {@code contains} over a joined dotted reference reads each row once — one
     * production per row, no carrier for a second read.
     */
    @Test
    void a4ContainsOverATypedLookupReadsEachRowOnceWithoutACarrier()
    {
        assertEquals(ROWS, a4Productions, "the lookup's productions in the measured run");
        assertNoCarrierBeyondTheTwin("A4-contains");
    }


    /**
     * A5 (P2, FZ-1, OC-Q1 (a)): the scan freeze codes a row of an untyped {@code String}-payload
     * producer it has seen before with neither a carrier nor an {@code InternKey}.
     */
    @Test
    void a5TheScanFreezeProbesASeenPayloadWithoutACarrierOrAKey()
    {
        assertNoCarrierBeyondTheTwin("A5-freeze");
    }


    private static void assertNoCarrierBeyondTheTwin(String subject)
    {
        long[] st = Objects.requireNonNull(measured.get(subject), subject + " was measured");
        long beyond = st[0] - st[1];
        assertTrue(beyond < ALLOWANCE,
                () -> subject + " allocated " + st[0] + " B against its twin's " + st[1] + " B: "
                        + beyond + " B beyond the twin in " + ROWS + " rows ("
                        + String.format("%.2f", beyond / (double) ROWS)
                        + " B per row; under 1 KB in total is allowed)");
    }


    private static String read(Path p)
    {
        try
        {
            return Files.readString(p);
        }
        catch (IOException e)
        {
            return e.toString();
        }
    }

    /** A column over pre-built cells: its read hands the very cell over and allocates nothing. */
    static final class PreBuiltColumn implements IDataTableColumn
    {

        private final IDataValue[] cells;

        private final int rows;

        PreBuiltColumn(IDataValue[] aCells, int aRows)
        {
            cells = aCells;
            rows = aRows;
        }


        @Override
        public long getRowCount()
        {
            return rows;
        }


        @Override
        public Object getValue(long aRow)
        {
            return cells[(int) (aRow % cells.length)].getValue();
        }


        @Override
        public IDataValue getDataValue(long aRow)
        {
            return cells[(int) (aRow % cells.length)];
        }
    }


    /** The measurement, in its own JVM: one line {@code subject subjectBytes twinBytes} each. */
    static final class Probe
    {

        private static final EvalFunction UPPER = Objects
                .requireNonNull(Objects.requireNonNull(FunctionRegistry.descriptor("upper")).fn());

        private static final EvalFunction LOWER = Objects
                .requireNonNull(Objects.requireNonNull(FunctionRegistry.descriptor("lower")).fn());

        private static final EvalFunction LEN = Objects
                .requireNonNull(Objects.requireNonNull(FunctionRegistry.descriptor("len")).fn());

        private static long sink;

        /** The warm-up producers' calls: each producer lambda counts the rows it produces. */
        private static long warmUpProduced;

        /** A4's productions in its last run: one per row. */
        private static long a4Productions;

        /** Date texts: complete with and without time parts, partial, malformed, blank. */
        private static final String[] DATE_TEXTS =
        {
                "2012-06-15", "2012-06-15T10:30", "2013-02-28", "2016-02-29T00:00", "2012-06",
                "2012", "", "banana", "2014-04-31", "2012-06-15T10:30:45", "2012-11-30",
                "2015-07-04T12:00:00"
        };

        private Probe()
        {
        }


        /** The joined column's blankness for the column-type gate: never asked here. */
        private static boolean notBlank()
        {
            return false;
        }


        /** 64 pre-built date cells, missings among them. */
        static IDataValue[] dateCells()
        {
            IDataValue[] out = new IDataValue[64];
            for (int i = 0; i < out.length; i++)
            {
                out[i] = i % 13 == 5 ? new DataValueMissing(MissingValue.MIS_A)
                        : new DataValueString(DATE_TEXTS[i % DATE_TEXTS.length]);
            }
            return out;
        }


        /**
         * Runs the warm-up and each subject with its twin.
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
            StringBuilder out = new StringBuilder();
            out.append(warmUp()).append('\n');
            List<Subject> subjects = subjects();
            // every subject and twin once at full size before any measurement
            for (Subject s : subjects)
            {
                s.subject.get().run();
                s.twin.get().run();
            }
            for (Subject s : subjects)
            {
                // each side's set-up runs outside its measured window
                Runnable twinRun = s.twin.get();
                long before = mx.getCurrentThreadAllocatedBytes();
                twinRun.run();
                long twin = mx.getCurrentThreadAllocatedBytes() - before;
                Runnable subjectRun = s.subject.get();
                before = mx.getCurrentThreadAllocatedBytes();
                subjectRun.run();
                long subject = mx.getCurrentThreadAllocatedBytes() - before;
                out.append(s.name).append(' ').append(subject).append(' ').append(twin)
                        .append('\n');
            }
            out.append("# a4productions ").append(a4Productions).append('\n');
            Files.writeString(Path.of(args[0]), out.toString() + "# sink " + sink + "\n");
        }

        /**
         * A measured subject and its twin: each supplier sets its side up (outside the measured
         * window) and hands back the measured run.
         */
        record Subject(String name, Supplier<Runnable> subject, Supplier<Runnable> twin)
        {

            /** A subject whose runs build their vectors afresh inside the window. */
            static Subject of(String name, Runnable subject, Runnable twin)
            {
                return new Subject(name, () -> subject, () -> twin);
            }
        }

        static List<Subject> subjects()
        {
            List<Subject> out = new ArrayList<>();
            IDataValue[] dates = dateCells();
            // A1 / A4': a scan over a typed lookup of pre-built cells; the twin the same scan over
            // a
            // column vector of the same cells
            out.add(Subject.of("A1-isCompleteDatePart",
                    () -> sink += Primitives.isCompleteDatePart(lookup(dates, ROWS), ROWS)
                            .cardinality(),
                    () -> sink += Primitives.isCompleteDatePart(column(dates, ROWS), ROWS)
                            .cardinality()));
            out.add(Subject.of("A1-empty",
                    () -> sink += Primitives.empty(lookup(dates, ROWS), ROWS).cardinality(),
                    () -> sink += Primitives.empty(column(dates, ROWS), ROWS).cardinality()));
            out.add(Subject.of("A4p-starts_with", () -> sink += Primitives
                    .startsWith(lookup(dates, ROWS), ConstVector.of("2012"), ROWS).cardinality(),
                    () -> sink += Primitives
                            .startsWith(column(dates, ROWS), ConstVector.of("2012"), ROWS)
                            .cardinality()));
            // A2: upper over a column of upper-case values (toUpperCase answers the same string);
            // the twin an untyped vector of those strings, the same membership scan over both
            IDataValue[] upperCells = new IDataValue[64];
            Object[] upperResults = new Object[64];
            for (int i = 0; i < upperCells.length; i++)
            {
                String s = "VALUE" + i % 17;
                upperCells[i] = new DataValueString(s);
                upperResults[i] = s;
            }
            Primitives.MemberSet members = Primitives.MemberSet
                    .ofStrings(Set.of("VALUE3", "VALUE5"));
            out.add(Subject
                    .of("A2-upper",
                            () -> sink += Primitives.membership(
                                    (Vector) UPPER.apply(EvalRun.ofRowCount(ROWS),
                                            List.of(column(upperCells, ROWS))),
                                    members, ROWS, false).cardinality(),
                            () -> sink += Primitives
                                    .membership(results(upperResults, ROWS), members, ROWS, false)
                                    .cardinality()));
            // A2b: len over the same column; its results are the Long lengths, cached boxes
            Object[] lengths = new Object[64];
            for (int i = 0; i < lengths.length; i++)
            {
                lengths[i] = (long) ((String) upperResults[i]).length();
            }
            out.add(Subject.of("A2b-len",
                    () -> sink += Primitives.empty((Vector) LEN.apply(EvalRun.ofRowCount(ROWS),
                            List.of(column(upperCells, ROWS))), ROWS).cardinality(),
                    () -> sink += Primitives.empty(results(lengths, ROWS), ROWS).cardinality()));
            // A3 / A3b: dy and date_diff_days over a column date and a typed-lookup reference;
            // complete dates only, every day count in -128..127 (Long.valueOf's cache)
            IDataValue[] dyDates = new IDataValue[64];
            IDataValue[] dyRefs = new IDataValue[64];
            Object[] days = new Object[64];
            Object[] diffs = new Object[64];
            java.time.LocalDate base = java.time.LocalDate.of(2012, 6, 15);
            for (int i = 0; i < 64; i++)
            {
                java.time.LocalDate d = base.plusDays(i - 30L);
                java.time.LocalDate ref = base.plusDays(i % 5 - 2L);
                dyDates[i] = new DataValueString(i % 3 == 0 ? d + "T10:30" : d.toString());
                dyRefs[i] = new DataValueString(i % 2 == 0 ? ref + "T08:00" : ref.toString());
                long between = d.toEpochDay() - ref.toEpochDay();
                days[i] = between >= 0 ? between + 1 : between;
                diffs[i] = between;
            }
            out.add(Subject.of("A3-dy",
                    () -> sink += Primitives
                            .empty(StudyDay.evaluate(EvalRun.ofRowCount(ROWS),
                                    List.of(column(dyDates, ROWS), lookup(dyRefs, ROWS))), ROWS)
                            .cardinality(),
                    () -> sink += Primitives.empty(results(days, ROWS), ROWS).cardinality()));
            out.add(Subject.of("A3b-date_diff_days",
                    () -> sink += Primitives
                            .empty(DateDiffDays.evaluate(EvalRun.ofRowCount(ROWS),
                                    List.of(column(dyDates, ROWS), lookup(dyRefs, ROWS))), ROWS)
                            .cardinality(),
                    () -> sink += Primitives.empty(results(diffs, ROWS), ROWS).cardinality()));
            // A4 (P3, CC-3): contains over a typed lookup reads each row once — no second read, no
            // carrier; its twin is starts_with over the same lookup, which never reads twice
            out.add(new Subject("A4-contains", () ->
            {
                int[] produced = new int[1];
                ComputedVector v = ComputedVector.typedLookup(ROWS, DataValueType.STRING, r ->
                {
                    produced[0]++;
                    return dates[r & 63];
                }, "DM.RFSTDTC", Probe::notBlank);
                return () ->
                {
                    sink += Primitives.contains(v, ConstVector.of("-"), ROWS).cardinality();
                    a4Productions = produced[0];
                };
            }, () ->
            {
                ComputedVector v = lookup(dates, ROWS);
                return () -> sink += Primitives.startsWith(v, ConstVector.of("-"), ROWS)
                        .cardinality();
            }));
            // A5 (P2, FZ-1): the scan freeze over an untyped producer of 17 pre-built String
            // payloads, read through cell() with a membership test per row. Set up outside the
            // window: the freeze armed (its per-row code array) and rows 0..99 read (the 17 levels
            // and their probe entries). Measured: rows 100 .. n-2 (the last row's read publishes
            // the
            // frozen form, building its codes buffer). The twin reads the same rows of a second
            // such
            // vector whose scan completed before its window: its frozen form answers from codes.
            String[] seventeen = new String[17];
            for (int i = 0; i < seventeen.length; i++)
            {
                seventeen[i] = "M" + i;
            }
            Primitives.MemberSet m17 = Primitives.MemberSet.ofStrings(Set.of("M3", "M9"));
            out.add(new Subject("A5-freeze", () ->
            {
                ComputedVector v = new ComputedVector(ROWS, DataValueType.STRING,
                        r -> seventeen[r % 17]);
                ComputedVector.prepareFullScan(v, ROWS);
                for (int r = 0; r < 100; r++)
                {
                    sink += v.cell(r).getValueAsString().length();
                }
                return () -> readRows(v, m17);
            }, () ->
            {
                ComputedVector w = new ComputedVector(ROWS, DataValueType.STRING,
                        r -> seventeen[(r + 17) % 17]);
                ComputedVector.prepareFullScan(w, ROWS);
                for (int r = 0; r < ROWS; r++)
                {
                    sink += w.cell(r).getValueAsString().length();
                }
                return () -> readRows(w, m17);
            }));
            return out;
        }


        /** A5's measured reads: rows 100 .. n-2, a membership test per row. */
        static void readRows(Vector v, Primitives.MemberSet members)
        {
            for (int r = 100; r < ROWS - 1; r++)
            {
                if (Primitives.isMember(v.cell(r), members))
                {
                    sink++;
                }
            }
        }


        static ComputedVector lookup(IDataValue[] cells, int rows)
        {
            return ComputedVector.typedLookup(rows, DataValueType.STRING, r -> cells[r & 63],
                    "DM.RFSTDTC", Probe::notBlank);
        }


        static ColumnVector column(IDataValue[] cells, int rows)
        {
            return new ColumnVector("C", new PreBuiltColumn(cells, rows), DataValueType.STRING);
        }


        static ComputedVector results(Object[] payloads, int rows)
        {
            return new ComputedVector(rows, DataValueType.STRING, r -> payloads[r & 63]);
        }


        /**
         * The mixed-call-site warm-up (review M1): several vector kinds, each through several
         * producer lambdas, through the scan predicates, the case folds, {@code len} and both date
         * kernels. Answers the population line the test asserts.
         */
        static String warmUp()
        {
            int n = WARM_UP_VECTOR_ROWS;
            IDataValue[] dates = dateCells();
            Object[] s = new Object[n];
            Object[] d = new Object[n];
            Object[] l = new Object[n];
            for (int r = 0; r < n; r++)
            {
                s[r] = r % 17 == 0 ? MissingValue.MIS : DATE_TEXTS[r % DATE_TEXTS.length];
                d[r] = r % 23 == 0 ? MissingValue.MIS_A : (double) (r % 5);
                l[r] = r % 29 == 0 ? MissingValue.MIS : (long) (r % 3);
            }
            IDataTable table = RealTables.of("W").typed("S", DataValueType.STRING, s)
                    .typed("D", DataValueType.DOUBLE, d).typed("L", DataValueType.LONG, l).build();
            List<IDataTableColumn> columns = List.of(table.getColumn(0), table.getColumn(1),
                    table.getColumn(2));
            // every producer counts its own rows (pack review lane 2 L2); each stays a lambda class
            // of its own, so the call sites stay mixed
            List<ComputedVector.CellProducer> lookups = List.of(r ->
            {
                warmUpProduced++;
                return dates[r & 63];
            }, r ->
            {
                warmUpProduced++;
                return dates[(r * 7) & 63];
            }, r ->
            {
                warmUpProduced++;
                return dates[r % 61];
            });
            List<ComputedVector.CellProducer> typeds = List.of(r ->
            {
                warmUpProduced++;
                return dates[(r + 3) & 63];
            }, r ->
            {
                warmUpProduced++;
                return dates[(r * 5) & 63];
            }, r ->
            {
                warmUpProduced++;
                return dates[r % 59];
            });
            List<ComputedVector.Producer> untypeds = List.of(r ->
            {
                warmUpProduced++;
                return DATE_TEXTS[r % 12];
            }, r ->
            {
                warmUpProduced++;
                return r % 11 == 0 ? dates[5] : DATE_TEXTS[r * 3 % 12];
            }, r ->
            {
                warmUpProduced++;
                return DATE_TEXTS[r % 7];
            });
            Set<String> kinds = new TreeSet<>();
            Set<String> functions = new LinkedHashSet<>();
            Set<String> predicates = new TreeSet<>();
            Set<Class<?>> lookupClasses = new java.util.HashSet<>();
            Set<Class<?>> typedClasses = new java.util.HashSet<>();
            Set<Class<?>> untypedClasses = new java.util.HashSet<>();
            Set<DataValueType> columnTypes = java.util.EnumSet.noneOf(DataValueType.class);
            warmUpProduced = 0;
            for (int round = 0; round < 3; round++)
            {
                List<Vector> vectors = new ArrayList<>();
                for (IDataTableColumn c : columns)
                {
                    DataValueType type = table.getMetaData().getColumn(columns.indexOf(c))
                            .getType();
                    vectors.add(new ColumnVector("C", c, type));
                    columnTypes.add(type);
                }
                vectors.add(column(dates, n));
                for (ComputedVector.CellProducer p : lookups)
                {
                    vectors.add(ComputedVector.typedLookup(n, DataValueType.STRING, p, "DM.X",
                            Probe::notBlank));
                    lookupClasses.add(p.getClass());
                }
                for (ComputedVector.CellProducer p : typeds)
                {
                    vectors.add(ComputedVector.typed(n, DataValueType.STRING, p));
                    typedClasses.add(p.getClass());
                }
                for (ComputedVector.Producer p : untypeds)
                {
                    vectors.add(new ComputedVector(n, DataValueType.STRING, p));
                    untypedClasses.add(p.getClass());
                }
                vectors.add(ConstVector.of("2012-06-15"));
                for (Vector v : vectors)
                {
                    kinds.add(v.getClass().getSimpleName());
                    // each predicate records its name in the expression that calls it (pack
                    // review lane 2 L2): a call removed takes its record with it
                    sink += ran(predicates, "isCompleteDatePart",
                            Primitives.isCompleteDatePart(v, n).cardinality());
                    sink += ran(predicates, "starts_with",
                            Primitives.startsWith(v, ConstVector.of("2012"), n).cardinality());
                    sink += ran(predicates, "contains",
                            Primitives.contains(v, ConstVector.of("-"), n).cardinality());
                    sink += ran(predicates, "empty", Primitives.empty(v, n).cardinality());
                    sink += ran(predicates, "membership",
                            Primitives.membership(v,
                                    Primitives.MemberSet.ofStrings(Set.of("2012-06-15")), n, false)
                                    .cardinality());
                }
                // the kernels over fresh vectors of every kind (a computed vector is per
                // evaluation)
                for (int i = 0; i < vectors.size(); i++)
                {
                    Vector x = fresh(vectors.get(i), lookups, typeds, untypeds, i, n);
                    Vector y = fresh(vectors.get((i + 4) % vectors.size()), lookups, typeds,
                            untypeds, (i + 4) % vectors.size(), n);
                    EvalRun run = EvalRun.ofRowCount(n);
                    sink += ran(functions, "upper", Primitives
                            .empty((Vector) UPPER.apply(run, List.of(x)), n).cardinality());
                    x = fresh(vectors.get(i), lookups, typeds, untypeds, i, n);
                    sink += ran(functions, "lower", Primitives
                            .empty((Vector) LOWER.apply(run, List.of(x)), n).cardinality());
                    x = fresh(vectors.get(i), lookups, typeds, untypeds, i, n);
                    sink += ran(functions, "len",
                            Primitives.empty((Vector) LEN.apply(run, List.of(x)), n).cardinality());
                    x = fresh(vectors.get(i), lookups, typeds, untypeds, i, n);
                    sink += ran(functions, "dy", Primitives
                            .empty(StudyDay.evaluate(run, List.of(x, y)), n).cardinality());
                    x = fresh(vectors.get(i), lookups, typeds, untypeds, i, n);
                    y = fresh(vectors.get((i + 4) % vectors.size()), lookups, typeds, untypeds,
                            (i + 4) % vectors.size(), n);
                    sink += ran(functions, "date_diff_days", Primitives
                            .empty(DateDiffDays.evaluate(run, List.of(x, y)), n).cardinality());
                }
            }
            return "# warmup kinds=" + String.join(",", kinds) + " columnTypes="
                    + columnTypes.size() + " lookupLambdas=" + lookupClasses.size()
                    + " typedLambdas=" + typedClasses.size() + " untypedLambdas="
                    + untypedClasses.size() + " predicates=" + String.join(",", predicates)
                    + " functions=" + String.join(",", functions) + " rows=" + warmUpProduced;
        }


        /** Records {@code name} as run and answers {@code result}: one expression with the call. */
        private static long ran(Set<String> names, String name, long result)
        {
            names.add(name);
            return result;
        }


        /**
         * A fresh vector of the same kind and producer as {@code template} (a computed vector is
         * stateful per evaluation: memo, freeze); column and constant vectors as they are.
         */
        private static Vector fresh(Vector template, List<ComputedVector.CellProducer> lookups,
                List<ComputedVector.CellProducer> typeds, List<ComputedVector.Producer> untypeds,
                int index, int n)
        {
            if (!(template instanceof ComputedVector))
            {
                return template;
            }
            // the vectors list: 4 columns, then 3 lookups, 3 typed, 3 untyped, 1 constant
            int k = index - 4;
            if (k < 3)
            {
                return ComputedVector.typedLookup(n, DataValueType.STRING, lookups.get(k), "DM.X",
                        Probe::notBlank);
            }
            if (k < 6)
            {
                return ComputedVector.typed(n, DataValueType.STRING, typeds.get(k - 3));
            }
            return new ComputedVector(n, DataValueType.STRING, untypeds.get(k - 6));
        }

    }
}
