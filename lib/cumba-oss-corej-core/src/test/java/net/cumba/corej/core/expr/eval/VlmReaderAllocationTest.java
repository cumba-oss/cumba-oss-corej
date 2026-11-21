package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import net.cumba.cdisc.define.DefineXmlParser;
import net.cumba.cdisc.define.ODM;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.exec.group.GroupingFixtures;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.metadata.OdmDefineXMLProvider;
import net.cumba.corej.core.metadata.VlmResolver;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.values.DataValueType;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * PLAN-bugfix-vlm-matcher-missing-ne, owner ruling 2026-11-21 on M5 (BF-C10, option (b)): the
 * value-level where-clause reader allocates <b>nothing per resolve</b>. M5 measured the reader
 * shape {@code Function<String, ValueLevelCell>} at +63 B per resolve over sdtm-big's value-listed
 * columns: its present-cell path built one {@code ValueLevelCell.Text} per check per row. The
 * allocation-free shape reads a cell's state (a shared constant) and, for a present value, its
 * stored text.
 *
 * <p>
 * ⚑ <b>The subject is measured as the difference to a twin</b> (the shape of
 * {@code OperandCarrierAllocationTest}): the evaluation allocates its own objects whatever the
 * reader does (the result {@code BitSet}, the accessor vector's per-row carrier). The subject reads
 * a <b>present</b> where-clause cell on every row ({@code LBTESTCD = "XXX"}), the twin the same
 * value list over a table <b>without</b> {@code LBTESTCD} (an absent column, a shared state at
 * every HEAD). Both select the same entry after the same three checks ({@code EQ GLUC},
 * {@code EQ HGB}, {@code NE SODIUM}), so the only per-row difference left is what reading the
 * present cell allocates. The allowance beyond the twin is {@value #ALLOWANCE_PER_RESOLVE} B per
 * resolve on average: the old shape allocated 16 B per present check, three per row.
 * </p>
 *
 * <p>
 * ⚑ <b>Without escape analysis</b> ({@code -XX:-DoEscapeAnalysis} in the probe JVM): the owner's
 * option (c), relying on escape analysis to scalar-replace the per-check cell, was "not guardable".
 * This test guards the SHAPE: a reader that allocates nothing allocates nothing in the interpreter,
 * in C1 and in C2 alike, so the bound does not depend on how far the JIT inlined, nor on load.
 * </p>
 *
 * <p>
 * A class of its own, measured in a fresh JVM ({@link Probe}), and excluded from Pitest
 * ({@code pitest.excludedTestClasses}), the shape of {@code GroupIndexAllocationTest}: this
 * module's suite uses Mockito's inline mock maker, which retransforms classes so they allocate, and
 * Pitest's coverage instrumentation allocates inside the measured methods. Planted control: a
 * reader that copies the present text ({@code new String(s)}) reds it.
 * </p>
 */
class VlmReaderAllocationTest
{

    /** Rows per evaluation; one resolve per row. */
    static final int ROWS = 50_000;

    /** The bytes beyond the twin allowed per resolve, on average. */
    static final double ALLOWANCE_PER_RESOLVE = 1.0;

    /** The accessor whose value list both tables resolve; every row answers {@code float}. */
    static final String EXPRESSION = "vlm_data_type(varname()) == \"float\"";

    private static Map<String, long[]> measured = Map.of();

    /**
     * Runs the probe JVM once; each test asserts one fact of its output.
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
        Process probe = new ProcessBuilder(java, "-Xmx512m", "-XX:-DoEscapeAnalysis",
                "-Duser.home=" + System.getProperty("user.home"), "-cp",
                System.getProperty("java.class.path"), Probe.class.getName(), result.toString())
                        .redirectErrorStream(true).redirectOutput(dir.resolve("probe.log").toFile())
                        .start();
        assertTrue(probe.waitFor(300, TimeUnit.SECONDS), "the probe JVM finished");
        assertEquals(0, probe.exitValue(), () -> read(dir.resolve("probe.log")));
        Map<String, long[]> bytes = new HashMap<>();
        for (String line : Files.readAllLines(result))
        {
            String[] parts = line.split(" ", -1);
            bytes.put(parts[0], new long[]
            {
                    Long.parseLong(parts[1]), Long.parseLong(parts[2])
            });
        }
        measured = bytes;
        long[] subject = bytes.get("subject");
        long[] twin = bytes.get("twin");
        System.out.printf(
                "VlmReaderAllocationTest measured (%d resolves each, no escape analysis):"
                        + " subject %d B (%.2f B per resolve), twin %d B (%.2f B per resolve),"
                        + " beyond the twin %.2f B per resolve%n",
                ROWS, subject[0], subject[0] / (double) ROWS, twin[0], twin[0] / (double) ROWS,
                (subject[0] - twin[0]) / (double) ROWS);
    }


    /** The premise: both tables select the SODIUM entry ({@code float}) on every row. */
    @Test
    void bothTablesSelectTheSameEntryOnEveryRow()
    {
        assertEquals(ROWS, measured.get("subject")[1], "the present LBTESTCD XXX is NE SODIUM");
        assertEquals(ROWS, measured.get("twin")[1], "the absent LBTESTCD reads \"\", NE SODIUM");
    }


    /** Reading a present where-clause cell allocates nothing beyond reading an absent one. */
    @Test
    void aPresentWhereClauseCellAllocatesNothingPerResolve()
    {
        long beyond = measured.get("subject")[0] - measured.get("twin")[0];
        assertTrue(beyond < ALLOWANCE_PER_RESOLVE * ROWS,
                () -> String.format(
                        "reading a present where-clause cell allocated %d B beyond the twin over %d"
                                + " resolves (%.2f B per resolve)",
                        beyond, ROWS, beyond / (double) ROWS));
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

    /** The measurement, in its own JVM: per arm the allocated bytes and the rows that hold. */
    static final class Probe
    {

        private Probe()
        {
        }


        /**
         * Evaluates the accessor over both tables, warmed up, and writes the least allocation of
         * three measured evaluations per arm.
         *
         * @param args
         *            the result file
         * @throws Exception
         *             on a failure to read the fixture or write the result
         */
        public static void main(String[] args) throws Exception
        {
            com.sun.management.ThreadMXBean mx = (com.sun.management.ThreadMXBean) ManagementFactory
                    .getThreadMXBean();
            if (!mx.isThreadAllocatedMemorySupported() || !mx.isThreadAllocatedMemoryEnabled())
            {
                throw new IllegalStateException("this JVM cannot measure per-thread allocation");
            }
            VlmResolver resolver = resolver();
            Expr expr = CheckExpressionParser.parse(EXPRESSION);
            IDataTable subject = lb(true);
            IDataTable twin = lb(false);
            for (int i = 0; i < 3; i++)
            {
                NativeExprEvaluator.evaluate(expr, ctx(subject, resolver));
                NativeExprEvaluator.evaluate(expr, ctx(twin, resolver));
            }
            long[] s = least(mx, expr, subject, resolver);
            long[] t = least(mx, expr, twin, resolver);
            Files.writeString(Path.of(args[0]),
                    "subject " + s[0] + " " + s[1] + "\ntwin " + t[0] + " " + t[1] + "\n");
        }


        private static long[] least(com.sun.management.ThreadMXBean aMx, Expr aExpr,
                IDataTable aTable, VlmResolver aResolver)
        {
            long least = Long.MAX_VALUE;
            int hits = -1;
            for (int i = 0; i < 3; i++)
            {
                EvaluationContext c = ctx(aTable, aResolver);
                long before = aMx.getCurrentThreadAllocatedBytes();
                BitSet holds = NativeExprEvaluator.evaluate(aExpr, c);
                long allocated = aMx.getCurrentThreadAllocatedBytes() - before;
                least = Math.min(least, allocated);
                hits = holds.cardinality();
            }
            return new long[]
            {
                    least, hits
            };
        }


        /**
         * The fixture's value list with its third where clause turned to {@code NE SODIUM}: a row
         * whose LBTESTCD is neither GLUC nor HGB selects the SODIUM entry after three checks.
         */
        private static VlmResolver resolver() throws IOException
        {
            String xml;
            try (InputStream in = VlmReaderAllocationTest.class
                    .getResourceAsStream("/define/define-vlm-method.xml"))
            {
                assertNotNull(in, "fixture");
                xml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
            String ne = xml.replace(
                    "def:ItemOID=\"IT.LB.LBTESTCD\" Comparator=\"EQ\">\n"
                            + "          <CheckValue>SODIUM",
                    "def:ItemOID=\"IT.LB.LBTESTCD\" Comparator=\"NE\">\n"
                            + "          <CheckValue>SODIUM");
            if (ne.equals(xml))
            {
                throw new IllegalStateException("the fixture's SODIUM clause was not found");
            }
            ODM odm = new DefineXmlParser()
                    .parse(new ByteArrayInputStream(ne.getBytes(StandardCharsets.UTF_8)));
            VlmResolver r = VlmResolver.from(new OdmDefineXMLProvider(odm).metaDataVersion());
            assertNotNull(r, "the fixture carries value-level metadata");
            return r;
        }


        /** LB with ({@code aPresent}) or without the where-clause column LBTESTCD. */
        private static IDataTable lb(boolean aPresent)
        {
            Object[] code = new Object[ROWS];
            Object[] result = new Object[ROWS];
            Arrays.fill(code, "XXX");
            Arrays.fill(result, "1");
            if (aPresent)
            {
                return GroupingFixtures.table("LB", new String[]
                {
                        "LBTESTCD", "LBSTRESC"
                }, new DataValueType[]
                {
                        DataValueType.STRING, DataValueType.STRING
                }, code, result);
            }
            return GroupingFixtures.table("LB", new String[]
            {
                    "LBSTRESC"
            }, new DataValueType[]
            {
                    DataValueType.STRING
            }, result);
        }


        private static EvaluationContext ctx(IDataTable aTable, VlmResolver aResolver)
        {
            return EvaluationContext.builder().table(aTable).datasetResolver(_ -> null)
                    .domainName("LB").vlmResolver(aResolver)
                    .variables(Map.of("variable_name", "LBSTRESC")).build();
        }
    }
}
