package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ⭐ {@code PLAN-feature-null-free-value-channel-target} E13 (NV9, owner NV10 (a)): the CEILING of
 * the untyped {@code null} projections' consumers in this module's main sources.
 *
 * <p>
 * After NF §1 the value carrier is never {@code null}; what still answers {@code null} is a
 * <b>projection</b> of a carrier that holds a {@code MissingValue} — {@code TypedValue.resolved()}
 * (and its {@code ConstVector.value} / {@code memberValue()} forms), asserted to mean exactly that.
 * Its consumers are the untyped transport the typed descriptor model has not replaced; the owner
 * ruled (NV10 (a), 2026-10-31) that the target counts as reached with the view in place and that
 * its retirement is a plan of its own, migrating each consumer to {@code cell()} /
 * {@code missing()}. This census keeps that population from growing meanwhile: <b>code</b> lines
 * (comments stripped) reading {@code .resolved()} or {@code .memberValue()}, per file, exactly.
 * </p>
 *
 * <p>
 * ⛔ Exact equality, and deliberately directional in its message: a RISE reds naming the file — new
 * code reads the carrier ({@code cell()} / {@code missing()}), never the projection; a FALL reds
 * too, so the ceiling follows the migration down and cannot be re-filled unseen. The count is per
 * LINE, the measure the plan's census used (69 lines at {@code edba28d9}, 67 on 21 files after
 * {@code PLAN-corej-typed-number-carriers} and P1 of this plan).
 * </p>
 */
class UntypedProjectionConsumerCensusTest
{

    /** {@code .resolved()} — the untyped projection of {@code TypedValue}. */
    private static final Pattern RESOLVED = Pattern.compile("\\.\\s*resolved\\s*\\(\\s*\\)");

    /** {@code .memberValue()} — {@code ConstVector}'s fold of the same projection. */
    private static final Pattern MEMBER_VALUE = Pattern.compile("\\.\\s*memberValue\\s*\\(\\s*\\)");

    /** The main sources, from the module directory Surefire runs in. */
    private static final Path MAIN = Path.of("src", "main", "java", "net", "cumba", "corej",
            "core");

    /** A walk that sees materially fewer files has gone wrong (365 main files 2026-11-01). */
    private static final int MIN_MAIN_FILES = 300;

    /** The ceiling of {@code .resolved()} code lines, per file (package-relative), 2026-11-01. */
    private static final Map<String, Integer> RESOLVED_CEILING = ceiling("exec/BindingValue.java=3",
            "exec/FindVars.java=2", "exec/FindingIdentity.java=1", "exec/GroupReadTable.java=1",
            "exec/Minus.java=1", "exec/OrderedLists.java=1",
            "exec/ReferencedDatasetVariables.java=1", "exec/RuleRunner.java=2",
            "exec/ScalarDateExtremes.java=1", "expr/eval/ComputedVector.java=1",
            "expr/eval/ConstVector.java=2", "expr/eval/DynamicColumnRead.java=1",
            "expr/eval/ElementwiseLift.java=3", "expr/eval/ExprCompiler.java=17",
            "expr/eval/InternKey.java=1", "expr/eval/ListArgument.java=1",
            "expr/eval/ListVector.java=1", "expr/eval/Primitives.java=17",
            "expr/eval/TemporalPredicates.java=2", "expr/eval/TextFunctions.java=3",
            "expr/eval/spi/BuiltinFunctions.java=5");

    /** The ceiling of {@code .memberValue()} code lines, per file, 2026-11-01. */
    private static final Map<String, Integer> MEMBER_VALUE_CEILING = ceiling("exec/Minus.java=1",
            "exec/OrderedLists.java=1", "expr/eval/ExprCompiler.java=3",
            "expr/eval/Primitives.java=1");

    /**
     * The ceiling of {@code ConstVector.value()} code lines, per file, 2026-11-01 (null-free
     * terminal review L2: the same projection, read on the broadcast form). Counted on a receiver
     * the file declares as a {@code ConstVector} and as no other type ({@link #constValueScan}).
     */
    private static final Map<String, Integer> CONST_VALUE_CEILING = ceiling(
            "exec/BindingValue.java=1", "expr/eval/DynamicColumnRead.java=1",
            "expr/eval/ElementwiseLift.java=1", "expr/eval/ExprCompiler.java=1",
            "expr/eval/ListArgument.java=1");

    /** The totals the rosters add up to — asserted, so a roster edit cannot drift from them. */
    private static final int RESOLVED_TOTAL = 67;

    private static final int MEMBER_VALUE_TOTAL = 6;

    private static final int CONST_VALUE_TOTAL = 5;

    /** A no-argument {@code x.value()} read on a lower-case receiver. */
    private static final Pattern VALUE_READ = Pattern
            .compile("\\b([a-z]\\w*)\\s*\\.\\s*value\\s*\\(\\s*\\)");

    private static Map<String, Integer> ceiling(String... entries)
    {
        Map<String, Integer> out = new TreeMap<>();
        for (String e : entries)
        {
            int eq = e.indexOf('=');
            out.put(e.substring(0, eq), Integer.parseInt(e.substring(eq + 1)));
        }
        return out;
    }


    @Test
    void theUntypedProjectionsConsumersOnlyFall() throws IOException
    {
        assertTrue(Files.isDirectory(MAIN), "the main sources are not where Surefire runs: " + MAIN
                + " under " + Path.of("").toAbsolutePath());
        assertEquals(RESOLVED_TOTAL, sum(RESOLVED_CEILING), "the .resolved() roster's total");
        assertEquals(MEMBER_VALUE_TOTAL, sum(MEMBER_VALUE_CEILING),
                "the .memberValue() roster's total");
        int[] scanned = new int[1];
        Map<String, Integer> resolved = scan(MAIN, RESOLVED, scanned);
        assertTrue(scanned[0] >= MIN_MAIN_FILES, "only " + scanned[0] + " main files scanned — the"
                + " walk is not seeing the module, and its zero would be meaningless");
        Map<String, Integer> memberValue = scan(MAIN, MEMBER_VALUE, new int[1]);
        assertEquals(List.of(), movement(RESOLVED_CEILING, resolved, ".resolved()"),
                "the untyped projection's consumers moved");
        assertEquals(List.of(), movement(MEMBER_VALUE_CEILING, memberValue, ".memberValue()"),
                "the member projection's consumers moved");
        assertEquals(CONST_VALUE_TOTAL, sum(CONST_VALUE_CEILING),
                "the ConstVector.value() roster's total");
        assertEquals(List.of(),
                movement(CONST_VALUE_CEILING, constValueScan(MAIN), "ConstVector.value()"),
                "the broadcast projection's consumers moved");
    }


    /**
     * The code lines reading {@code x.value()} where the NEAREST preceding declaration of {@code x}
     * in the file ({@code Type x}, a pattern variable included) declares a {@code ConstVector} — so
     * an {@code Expr.Lit list} read beside a {@code ConstVector list} elsewhere in one file is not
     * counted (the scan is textual: a heuristic, held to the roster exactly and to the sensitivity
     * arm below).
     */
    static Map<String, Integer> constValueScan(Path root) throws IOException
    {
        Map<String, Integer> out = new TreeMap<>();
        try (Stream<Path> files = Files.walk(root))
        {
            for (Path p : files.filter(f -> f.toString().endsWith(".java")).sorted().toList())
            {
                String code = stripComments(Files.readString(p, StandardCharsets.UTF_8));
                java.util.Set<Integer> lines = new java.util.TreeSet<>();
                java.util.regex.Matcher read = VALUE_READ.matcher(code);
                while (read.find())
                {
                    String name = read.group(1);
                    java.util.regex.Matcher decl = Pattern
                            .compile("\\b([A-Z][\\w.]*(?:<[^>]*>)?)\\s+" + name + "\\b")
                            .matcher(code.substring(0, read.start()));
                    String type = null;
                    while (decl.find())
                    {
                        type = decl.group(1);
                    }
                    if ("ConstVector".equals(type))
                    {
                        lines.add(lineOf(code, read.start()));
                    }
                }
                if (!lines.isEmpty())
                {
                    out.put(root.relativize(p).toString().replace('\\', '/'), lines.size());
                }
            }
        }
        return out;
    }


    private static int lineOf(String code, int offset)
    {
        int line = 0;
        for (int k = 0; k < offset; k++)
        {
            if (code.charAt(k) == '\n')
            {
                line++;
            }
        }
        return line;
    }


    /** L2's sensitivity arm: the broadcast scan counts a planted reader, not a same-named other. */
    @Test
    void theConstValueScanCountsAPlantedReaderAndNotAnotherType(@TempDir Path fixture)
        throws IOException
    {
        Path pkg = Files.createDirectories(fixture.resolve("expr/eval"));
        Files.writeString(pkg.resolve("Planted.java"), String.join("\n", "package x;",
                "class Planted {",
                "  Object a(Vector v) { return v instanceof ConstVector cv ? cv.value() : null; }",
                "  // cv.value() in a comment", "}"), StandardCharsets.UTF_8);
        Files.writeString(pkg.resolve("Shadowed.java"),
                String.join("\n", "package x;", "class Shadowed {",
                        "  void a() { ConstVector list = null; }",
                        "  Object b(Expr.Lit list) { return list.value(); }", "}"),
                StandardCharsets.UTF_8);
        assertEquals(Map.of("expr/eval/Planted.java", 1), constValueScan(fixture));
    }


    /**
     * ⭐ Sensitivity arm: the scanner counts a planted consumer in CODE, once per line, and ignores
     * the same text in a comment, a javadoc and a string — so a stripped-to-nothing scanner (or one
     * counting comments) reds here rather than reporting a comfortable roster.
     */
    @Test
    void theScannerCountsAPlantedConsumerAndNotItsComments(@TempDir Path fixture) throws IOException
    {
        Path pkg = Files.createDirectories(fixture.resolve("expr/eval"));
        Files.writeString(pkg.resolve("Planted.java"), String.join("\n", "package x;",
                "/** a javadoc naming tv.resolved() */", "class Planted {",
                "  Object a(TypedValue tv) { return tv.resolved(); } // tv.resolved() again",
                "  Object b(TypedValue tv) { return tv . resolved ( ) == null ? 1 : 2; }",
                "  String c = \"tv.resolved()\";", "  /* tv.resolved() */",
                "  Object d(ConstVector v) { return v.memberValue(); }", "}"),
                StandardCharsets.UTF_8);
        Files.writeString(pkg.resolve("Clean.java"), "class Clean { int x; }\n",
                StandardCharsets.UTF_8);
        int[] scanned = new int[1];
        assertEquals(Map.of("expr/eval/Planted.java", 2), scan(fixture, RESOLVED, scanned),
                "two code lines read .resolved(); the javadoc, the trailing comment, the string"
                        + " and the block comment are not consumers");
        assertEquals(2, scanned[0], "both planted files were walked");
        assertEquals(Map.of("expr/eval/Planted.java", 1), scan(fixture, MEMBER_VALUE, new int[1]));
        assertEquals(
                List.of(".resolved() ROSE in expr/eval/Planted.java: 2 > 0 — read the carrier"
                        + " (cell() / missing()), never the null projection"),
                movement(Map.of(), scan(fixture, RESOLVED, new int[1]), ".resolved()"));
    }


    private static int sum(Map<String, Integer> m)
    {
        return m.values().stream().mapToInt(Integer::intValue).sum();
    }


    private static List<String> movement(Map<String, Integer> ceiling, Map<String, Integer> found,
            String what)
    {
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, Integer> e : found.entrySet())
        {
            int allowed = ceiling.getOrDefault(e.getKey(), 0);
            if (e.getValue() > allowed)
            {
                out.add(what + " ROSE in " + e.getKey() + ": " + e.getValue() + " > " + allowed
                        + " — read the carrier (cell() / missing()), never the null projection");
            }
        }
        for (Map.Entry<String, Integer> e : ceiling.entrySet())
        {
            int now = found.getOrDefault(e.getKey(), 0);
            if (now < e.getValue())
            {
                out.add(what + " FELL in " + e.getKey() + ": " + now + " < " + e.getValue()
                        + " — lower the ceiling to the new count (the migration's progress)");
            }
        }
        return out;
    }


    /** The code lines matching {@code needle}, per {@code root}-relative file. */
    private static Map<String, Integer> scan(Path root, Pattern needle, int[] scanned)
        throws IOException
    {
        Map<String, Integer> out = new TreeMap<>();
        try (Stream<Path> files = Files.walk(root))
        {
            for (Path p : files.filter(f -> f.toString().endsWith(".java")).sorted().toList())
            {
                scanned[0]++;
                String code = stripComments(Files.readString(p, StandardCharsets.UTF_8));
                int n = 0;
                for (String line : code.split("\n", -1))
                {
                    if (needle.matcher(line).find())
                    {
                        n++;
                    }
                }
                if (n > 0)
                {
                    out.put(root.relativize(p).toString().replace('\\', '/'), n);
                }
            }
        }
        return out;
    }


    /**
     * {@code src} with every comment and the content of every string / char literal blanked —
     * newlines kept, so line numbers survive.
     */
    static String stripComments(String src)
    {
        StringBuilder b = new StringBuilder(src.length());
        int i = 0;
        int n = src.length();
        while (i < n)
        {
            char c = src.charAt(i);
            if (src.startsWith("//", i))
            {
                while (i < n && src.charAt(i) != '\n')
                {
                    i++;
                }
            }
            else if (src.startsWith("/*", i))
            {
                int end = src.indexOf("*/", i + 2);
                int stop = end < 0 ? n : end + 2;
                keepNewlines(b, src, i, stop);
                i = stop;
            }
            else if (src.startsWith("\"\"\"", i))
            {
                int end = src.indexOf("\"\"\"", i + 3);
                int stop = end < 0 ? n : end + 3;
                keepNewlines(b, src, i, stop);
                i = stop;
            }
            else if (c == '"' || c == '\'')
            {
                int j = i + 1;
                while (j < n && src.charAt(j) != c && src.charAt(j) != '\n')
                {
                    j += src.charAt(j) == '\\' ? 2 : 1;
                }
                b.append(c).append(c);
                i = Math.min(n, j + 1);
            }
            else
            {
                b.append(c);
                i++;
            }
        }
        return b.toString();
    }


    private static void keepNewlines(StringBuilder b, String src, int from, int to)
    {
        for (int k = from; k < to; k++)
        {
            if (src.charAt(k) == '\n')
            {
                b.append('\n');
            }
        }
    }
}
