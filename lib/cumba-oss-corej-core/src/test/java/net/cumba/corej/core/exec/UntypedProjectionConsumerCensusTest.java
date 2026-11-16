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
 * ⭐ The BAN on the untyped {@code null} projections in this module's main sources
 * ({@code PLAN-retire-untyped-resolved-view} P7, after
 * {@code PLAN-feature-null-free-value-channel-target} E13 (NV9, owner NV10 (a)) made it a ceiling).
 *
 * <p>
 * After NF §1 the value carrier is never {@code null}; what answered {@code null} was a
 * <b>projection</b> of a carrier that holds a {@code MissingValue} — {@code TypedValue.resolved()}
 * and its {@code ConstVector.value} / {@code memberValue()} forms, plus the wrapper
 * {@code Minus.rawOperand} that answered it one hop further. All four are deleted; every former
 * consumer reads the carrier ({@code missing()} / {@code isMissing()} first, then {@code cell()} or
 * {@code present()}, which refuses a missing). This census keeps them at <b>zero</b>: <b>code</b>
 * lines (comments stripped) per file, empty rosters, totals 0 — a planted consumer reds naming its
 * file (the sensitivity tests below), so a reintroduction under the old names cannot pass unseen.
 * </p>
 *
 * <p>
 * Two exact rosters stay, each may only fall (a RISE reds naming the file, a FALL reds too, so the
 * roster follows the code down): the {@code present()} readers (the named untyped-transport residue
 * the typed descriptor model of SPEC §1.6 retires), and the hand-over chain of residue (4) of NF §1
 * (RV-Q3 (ii), owner 2026-11-03: {@code firstValue} → {@code handOver} / {@code datasetLevelValue}
 * → {@code resolveVariable} → {@code definedVariable}, whose {@code null} for a missing is a
 * contract of its own, not banned here). The count is per LINE, the measure the plans' census used
 * (78 projection lines at {@code d275606e}, 0 after P7).
 * </p>
 */
class UntypedProjectionConsumerCensusTest
{

    /**
     * {@code .resolved()} — the untyped projection of {@code TypedValue} — or its method reference
     * {@code ::resolved} (review B LOW-4: a reference reads the projection as surely as a call).
     */
    private static final Pattern RESOLVED = Pattern
            .compile("\\.\\s*resolved\\s*\\(\\s*\\)|::\\s*resolved\\b");

    /**
     * {@code .memberValue()} — {@code ConstVector}'s fold of the same projection — or its
     * reference.
     */
    private static final Pattern MEMBER_VALUE = Pattern
            .compile("\\.\\s*memberValue\\s*\\(\\s*\\)|::\\s*memberValue\\b");

    /** The main sources, from the module directory Surefire runs in. */
    private static final Path MAIN = Path.of("src", "main", "java", "net", "cumba", "corej",
            "core");

    /**
     * A walk that sees materially fewer files has gone wrong (320 main files at {@code d275606e},
     * 2026-11-04).
     */
    private static final int MIN_MAIN_FILES = 300;

    /** {@code .resolved()} code lines, per file: BANNED, empty since P7 (2026-11-04). */
    private static final Map<String, Integer> RESOLVED_CEILING = Map.of();

    /** {@code .memberValue()} code lines, per file: BANNED, empty since P7 (2026-11-04). */
    private static final Map<String, Integer> MEMBER_VALUE_CEILING = Map.of();

    /** The totals the rosters add up to — asserted, so a roster edit cannot drift from them. */
    private static final int RESOLVED_TOTAL = 0;

    private static final int MEMBER_VALUE_TOTAL = 0;

    /**
     * ⭐ {@code PLAN-retire-untyped-resolved-view} (RV-T4): {@code .present()} — the non-null
     * successor of the projection for the consumers that test or pass on a present payload
     * ({@code TypedValue.present()}, which refuses a missing carrier) — or its reference. Its
     * readers are the named untyped-transport residue the typed descriptor model (SPEC §1.6)
     * retires: an EXACT roster, so a new reader reds (read {@code cell()} / {@code missing()}
     * first) and a retired one lowers it. Each read is classified by its receiver
     * ({@link #presentScan}, T2 fold L1): the record accessors that share the name
     * ({@link #ACCESSOR_TYPES}) are a roster of their own, so a carrier read added beside a retired
     * accessor read moves both rosters instead of keeping one per-file count.
     */
    private static final Pattern PRESENT = Pattern
            .compile("\\.\\s*present\\s*\\(\\s*\\)|::\\s*present\\b");

    /**
     * One {@code present()} read and its receiver: a call whose answer it reads ({@code keyPart(…)}
     * , {@code x.value(row)}), a name, a nested call, or the type of a method reference.
     */
    private static final Pattern PRESENT_READ = Pattern.compile(
            "(?:\\b(\\w+)\\s*\\([^()]*\\)|\\b([A-Za-z_]\\w*)|\\))\\s*\\.\\s*present\\s*\\(\\s*\\)"
                    + "|\\b(\\w+)\\s*::\\s*present\\b");

    /**
     * The record types with a component named {@code present} that are not the carrier: a receiver
     * declared as one of them (its nearest preceding declaration in the file) reads an accessor.
     */
    static final java.util.Set<String> ACCESSOR_TYPES = java.util.Set.of("KeyPart", "Grouping",
            "MemberSet", "UnknownStandardKey", "StrayElementKey");

    /**
     * The calls whose answer is one of {@link #ACCESSOR_TYPES} ({@code GroupSemantics.keyPart}).
     */
    static final java.util.Set<String> ACCESSOR_CALLS = java.util.Set.of("keyPart");

    /** The exact roster of the carrier's {@code .present()} code lines, per file. */
    private static final Map<String, Integer> PRESENT_ROSTER = ceiling("exec/BindingValue.java=2",
            "exec/DictionaryFunctions.java=1", "exec/FindVars.java=2",
            "exec/FindingIdentity.java=1", "exec/GroupReadTable.java=1",
            "exec/ListFunctionSupport.java=5", "exec/Minus.java=1", "exec/OrderedLists.java=1",
            "exec/ReferencedDatasetVariables.java=1", "exec/RuleRunner.java=2",
            "exec/ScalarMetadataFunctions.java=1", "expr/eval/CaseFold.java=1",
            "expr/eval/ComputedVector.java=1", "expr/eval/ConstVector.java=1",
            "expr/eval/DynamicColumnRead.java=2", "expr/eval/ElementwiseLift.java=4",
            "expr/eval/ExprCompiler.java=17", "expr/eval/InternKey.java=1",
            "expr/eval/ListArgument.java=2", "expr/eval/ListVector.java=1",
            "expr/eval/Primitives.java=14", "expr/eval/TextFunctions.java=3",
            "expr/eval/spi/BuiltinFunctions.java=6");

    /** The exact roster of the record accessors' {@code .present()} code lines, per file. */
    private static final Map<String, Integer> ACCESSOR_ROSTER = ceiling("RulePackageLoader.java=3",
            "exec/GroupSemantics.java=6", "exec/IndexHelper.java=2", "expr/eval/Primitives.java=4");

    private static final int ACCESSOR_TOTAL = 15;

    /**
     * {@code PLAN-in-cell-member-exact-value} (C7) lowered it by one: the per-row bound member
     * ({@code boundMembership}) and the dataset-level one ({@code memberSetOf}) read the carrier's
     * cell through one {@code memberItem}, which falls back to {@code present()} for a payload.
     * {@code PLAN-merged-table-scan-operators} T3 raised it by one: {@code Primitives.MemberProbe}
     * reads the member set's {@code MemberSet.present()} (the record accessor, not the carrier's)
     * once per membership call, to prepare its members. The T2 fold (L1) split the 87 lines by
     * receiver: 71 carrier reads, 16 record accessors ({@link #ACCESSOR_ROSTER}). PF-cumba-corej
     * round 3 lowered the accessors to 15: GroupSemantics.foldedKey's dead regex branch (the
     * {@code KeyPart.present()} test of a normalised key) is gone.
     */
    private static final int PRESENT_TOTAL = 71;

    /**
     * ⭐ {@code PLAN-retire-untyped-resolved-view} P7 (RV-T2): the retired wrapper
     * {@code Minus.rawOperand} — it answered the projection one hop further — is BANNED: no code
     * line in the main sources calls it (its successor {@code Minus.operandValue} answers the
     * carrier).
     */
    private static final Pattern RAW_OPERAND = Pattern.compile("\\brawOperand\\s*\\(");

    /**
     * ⭐ RV-Q3 (ii), owner 2026-11-03 — <b>residue (4) of NF §1</b>: the hand-over value of a
     * dataset-level binding answers {@code null} for a missing ({@code BindingValue.firstValue},
     * which writes it out, and the chain it heads: {@code handOver}, {@code datasetLevelValue},
     * {@code EvaluationContext.resolveVariable}, {@code ExprCompiler.definedVariable}). Not banned
     * — the raw-value hand-over vocabulary is a contract of its own — but its code lines
     * (declarations and calls) are an EXACT roster that may only fall; its retirement is a plan of
     * its own.
     */
    private static final Pattern HAND_OVER = Pattern.compile(
            "\\b(?:firstValue|handOver|datasetLevelValue|resolveVariable|definedVariable)\\s*\\(");

    /**
     * The exact hand-over roster, per file (49 lines at the retirement; 48 since RuleRunner hands
     * every VAR binding over against the cursor).
     */
    private static final Map<String, Integer> HAND_OVER_ROSTER = ceiling("exec/BindingValue.java=4",
            "exec/EvaluationContext.java=2", "exec/GroupSplice.java=8",
            "exec/GroupedAggregate.java=1", "exec/OperatorRegistry.java=2",
            "exec/RuleRunner.java=1", "expr/eval/BroadcastFold.java=5",
            "expr/eval/ExprCompiler.java=23", "expr/eval/spi/BuiltinFunctions.java=2");

    private static final int HAND_OVER_TOTAL = 48;

    /**
     * T2 fold L5 (coordinator ruling by precedent: residue (4)'s roster above) —
     * {@code ListFunctionSupport.staticString}, the reader of a static string argument that answers
     * {@code null} for an absent optional argument AND for a missing value (RV-T2's target would
     * retire that second {@code null}), is kept: its code lines (the two declarations and every
     * call) are an EXACT roster that may only fall.
     */
    private static final Pattern STATIC_STRING = Pattern.compile("\\bstaticString\\s*\\(");

    /** The exact {@code staticString} roster, per file, at the T2 fold (18 lines). */
    private static final Map<String, Integer> STATIC_STRING_ROSTER = ceiling(
            "exec/LibraryLists.java=9", "exec/ListFunctionSupport.java=2",
            "exec/ScalarMetadataFunctions.java=7");

    private static final int STATIC_STRING_TOTAL = 18;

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
    }


    /**
     * The {@code present()} code lines per {@code root}-relative file, split by receiver: [0] the
     * carrier's, [1] a record accessor's — a read whose receiver is a call in
     * {@link #ACCESSOR_CALLS}, a method reference of a type in {@link #ACCESSOR_TYPES}, or a name
     * whose NEAREST preceding declaration in the file has such a type; every other read (a
     * {@code TypedValue}, a {@code var}, a chained call, an undeclared name) counts as the
     * carrier's. A line holding both counts in both. Textual: held to the rosters exactly and to
     * the sensitivity arm below.
     */
    static List<Map<String, Integer>> presentScan(Path root) throws IOException
    {
        Map<String, Integer> carrier = new TreeMap<>();
        Map<String, Integer> accessor = new TreeMap<>();
        try (Stream<Path> files = Files.walk(root))
        {
            for (Path p : files.filter(f -> f.toString().endsWith(".java")).sorted().toList())
            {
                String code = stripComments(Files.readString(p, StandardCharsets.UTF_8));
                java.util.Set<Integer> carrierLines = new java.util.TreeSet<>();
                java.util.Set<Integer> accessorLines = new java.util.TreeSet<>();
                java.util.regex.Matcher read = PRESENT_READ.matcher(code);
                while (read.find())
                {
                    boolean isAccessor;
                    if (read.group(3) != null)
                    {
                        isAccessor = ACCESSOR_TYPES.contains(read.group(3));
                    }
                    else if (read.group(1) != null)
                    {
                        isAccessor = ACCESSOR_CALLS.contains(read.group(1));
                    }
                    else
                    {
                        isAccessor = read.group(2) != null && ACCESSOR_TYPES.contains(
                                declaredType(code.substring(0, read.start()), read.group(2)));
                    }
                    (isAccessor ? accessorLines : carrierLines).add(lineOf(code, read.start()));
                }
                String rel = root.relativize(p).toString().replace('\\', '/');
                if (!carrierLines.isEmpty())
                {
                    carrier.put(rel, carrierLines.size());
                }
                if (!accessorLines.isEmpty())
                {
                    accessor.put(rel, accessorLines.size());
                }
            }
        }
        return List.of(carrier, accessor);
    }


    /**
     * The simple name of the type {@code name}'s nearest declaration in {@code code} declares
     * ({@code Type name}, qualified or generic), {@code "var"} for a {@code var}, else {@code ""}.
     */
    private static String declaredType(String code, String name)
    {
        java.util.regex.Matcher decl = Pattern.compile("\\b([A-Z][\\w.]*(?:<[^>]*>)?)\\s+"
                + Pattern.quote(name) + "\\b|\\bvar\\s+" + Pattern.quote(name) + "\\b")
                .matcher(code);
        String type = "";
        while (decl.find())
        {
            type = decl.group(1) == null ? "var" : decl.group(1);
        }
        int generic = type.indexOf('<');
        String raw = generic < 0 ? type : type.substring(0, generic);
        return raw.substring(raw.lastIndexOf('.') + 1);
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


    /** P7: the retired wrapper is banned; the hand-over chain (residue (4)) is an exact roster. */
    @Test
    void theRetiredWrapperIsBannedAndTheHandOverChainIsExact() throws IOException
    {
        assertEquals(Map.of(), scan(MAIN, RAW_OPERAND, new int[1]),
                "Minus.rawOperand is retired — read Minus.operandValue (the carrier)");
        assertEquals(HAND_OVER_TOTAL, sum(HAND_OVER_ROSTER), "the hand-over roster's total");
        assertEquals(List.of(), movement(HAND_OVER_ROSTER, scan(MAIN, HAND_OVER, new int[1]),
                "the hand-over chain"), "the hand-over chain (residue (4)) moved");
        assertEquals(STATIC_STRING_TOTAL, sum(STATIC_STRING_ROSTER),
                "the staticString roster's total");
        assertEquals(List.of(),
                movement(STATIC_STRING_ROSTER, scan(MAIN, STATIC_STRING, new int[1]),
                        "staticString"),
                "the null-answering static string reader moved (it may only fall)");
    }


    /** P7's sensitivity arm: a planted wrapper call and a planted hand-over call are counted. */
    @Test
    void aPlantedWrapperCallAndAPlantedHandOverAreCounted(@TempDir Path fixture) throws IOException
    {
        Path pkg = Files.createDirectories(fixture.resolve("exec"));
        Files.writeString(pkg.resolve("Planted.java"),
                String.join("\n", "package x;", "class Planted {",
                        "  Object a(Vector v) { return Minus.rawOperand(v, 1); }",
                        "  Object b(Vector v) { return BindingValue.handOver(v); } // handOver(v)",
                        "  Object c(Vector v) { return reportedHandOver(v); }", "}") + "\n",
                StandardCharsets.UTF_8);
        assertEquals(Map.of("exec/Planted.java", 1), scan(fixture, RAW_OPERAND, new int[1]));
        assertEquals(Map.of("exec/Planted.java", 1), scan(fixture, HAND_OVER, new int[1]),
                "handOver counts once; the comment and reportedHandOver do not");
    }


    /**
     * RV-T4: the carrier's {@code present()} readers, exactly — they may only fall — and the record
     * accessors of the same name, exactly (T2 fold L1); together every {@code present()} line.
     */
    @Test
    void thePresentReadersAreExactlyTheRoster() throws IOException
    {
        assertEquals(PRESENT_TOTAL, sum(PRESENT_ROSTER), "the .present() roster's total");
        assertEquals(ACCESSOR_TOTAL, sum(ACCESSOR_ROSTER), "the accessor roster's total");
        List<Map<String, Integer>> found = presentScan(MAIN);
        assertEquals(List.of(), movement(PRESENT_ROSTER, found.get(0), ".present()"),
                "the present() readers moved");
        assertEquals(List.of(), movement(ACCESSOR_ROSTER, found.get(1), "an accessor present()"),
                "the record accessors named present() moved");
        Map<String, Integer> every = scan(MAIN, PRESENT, new int[1]);
        assertEquals(PRESENT_TOTAL + ACCESSOR_TOTAL, sum(every),
                "every present() line is classified once (no line carries both kinds today)");
    }


    /**
     * L1's sensitivity arm: the receiver decides — a carrier read, a chained read, a {@code var}
     * and the carrier's method reference count as the carrier's; a {@code MemberSet} /
     * {@code KeyPart} receiver, a {@code keyPart(…)} call and the accessor's method reference as an
     * accessor; a comment as neither.
     */
    @Test
    void thePresentScanSplitsCarrierFromAccessorReads(@TempDir Path fixture) throws IOException
    {
        Path pkg = Files.createDirectories(fixture.resolve("exec"));
        Files.writeString(pkg.resolve("Readers.java"), String.join("\n", "package x;",
                "class Readers {", "  Object a(TypedValue tv) { return tv.present(); }",
                "  boolean b(MemberSet set) { return set.present().isEmpty(); }",
                "  boolean c(GroupKeyPolicy.KeyPart part) { return part.present(); }",
                "  Object d(Vector v) { return v.value(0).present(); }",
                "  boolean e(Object col) { return keyPart(col, 0).present(); }",
                "  java.util.function.Function<TypedValue, Object> f = TypedValue::present;",
                "  java.util.function.Function<MemberSet, Object> g = MemberSet::present;",
                "  Object h() { var x = make(); return x.present(); }",
                "  // tv.present() and set.present() in a comment", "}"), StandardCharsets.UTF_8);
        List<Map<String, Integer>> found = presentScan(fixture);
        assertEquals(Map.of("exec/Readers.java", 4), found.get(0),
                "a, d, f and h read the carrier");
        assertEquals(Map.of("exec/Readers.java", 4), found.get(1),
                "b, c, e and g read an accessor");
    }


    /**
     * The method references of the two banned projections count (the scan's second alternative); a
     * comment does not.
     */
    @Test
    void theMethodReferencesOfTheBannedProjectionsCount(@TempDir Path fixture) throws IOException
    {
        Path pkg = Files.createDirectories(fixture.resolve("expr/eval"));
        Files.writeString(pkg.resolve("Refs.java"), String.join("\n", "package x;", "class Refs {",
                "  java.util.function.Function<TypedValue, Object> r = TypedValue::resolved;",
                "  java.util.function.Function<ConstVector, Object> m = ConstVector::memberValue;",
                "  // TypedValue::resolved in a comment", "}"), StandardCharsets.UTF_8);
        assertEquals(Map.of("expr/eval/Refs.java", 1), scan(fixture, RESOLVED, new int[1]));
        assertEquals(Map.of("expr/eval/Refs.java", 1), scan(fixture, MEMBER_VALUE, new int[1]));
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
