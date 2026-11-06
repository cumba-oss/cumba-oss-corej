package net.cumba.corej.core;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-engine-lf-output} LE6: no engine source writes the platform line separator. Linux
 * CI's separator is {@code \n}, so no output test can see a writer that ends lines with
 * {@code \r\n} on Windows; only a source scan can. Reads every {@code .java} file of every module's
 * {@code src/main/java} and {@code src/test/java}, module directories normalised
 * ({@code cumba-oss-corej-X} is {@code cumba-corej-X}) so one byte-identical file serves both
 * twins.
 *
 * <p>
 * Comments are blanked by a lexer that knows string, char and text-block literals (a {@code //}
 * inside a literal is not a comment); a file the lexer does not leave outside every literal reds.
 * Each statement (to the next {@code ;}, <code>{</code> or <code>}</code>) is matched with the
 * whitespace outside literals removed, so a wrapped statement matches like an unwrapped one;
 * {@code import} statements are skipped. The forbidden shapes are {@link #FORBIDDEN};
 * {@code INDENT_OUTPUT} and a new {@code DefaultPrettyPrinter} are accepted only in the same
 * statement as the {@code \n} printer ({@link LfJson}). Exemptions are keyed by module-relative
 * path, shape and EXACT count, every {@code Files.write(} call by path and exact count
 * ({@link #FILES_WRITE}); a count that no longer matches reds, so a stale entry cannot become a
 * blind allowlist.
 * </p>
 *
 * <p>
 * Not scanned (a new file writer of these shapes is a review item): {@code PrintWriter.println} and
 * {@code String.format} with a platform-newline conversion (console output and the opt-in level
 * trace use the first legitimately), {@code Properties.store}, a static-imported
 * {@code Files.write}. An exact count cannot see a swap inside an exempted file (one legitimate use
 * removed, one writer use added); each reason names what its uses are.
 * </p>
 */
class EngineLineEndingGuardTest
{

    /** The six engine modules, module-relative names. */
    private static final List<String> MODULES = List.of("cumba-corej-core", "cumba-corej-authoring",
            "cumba-corej-define-conformance", "cumba-corej-report-json", "cumba-corej-report-xlsx",
            "cumba-corej-ruletest");

    /**
     * Per-module {main, test} floors: 90 % of the lower twin's file count at the plan's start
     * check, rounded down.
     */
    private static final Map<String, int[]> FLOORS = Map.of("cumba-corej-core", new int[]
    {
            286, 771
    }, "cumba-corej-authoring", new int[]
    {
            11, 14
    }, "cumba-corej-define-conformance", new int[]
    {
            45, 40
    }, "cumba-corej-report-json", new int[]
    {
            2, 8
    }, "cumba-corej-report-xlsx", new int[]
    {
            1, 12
    }, "cumba-corej-ruletest", new int[]
    {
            23, 40
    });

    private static final String SELF = "cumba-corej-core/src/test/java/net/cumba/corej/core/"
            + "EngineLineEndingGuardTest.java";

    private static final String LF_JSON = "cumba-corej-core/src/main/java/net/cumba/corej/core/"
            + "LfJson.java";

    /** Files the scan must have read, by exact module-relative path. */
    private static final List<String> SIGHTED = List.of(SELF,
            "cumba-corej-core/src/main/java/net/cumba/corej/core/RulePackageManifest.java",
            "cumba-corej-define-conformance/src/main/java/net/cumba/corej/define/conformance/"
                    + "engine/JsonReportWriter.java");

    private static final String LINE_SEPARATOR = "System.lineSeparator()";

    private static final String INDENT_OUTPUT = "INDENT_OUTPUT";

    private static final String NEW_PRINTER = "newDefaultPrettyPrinter(";

    private static final String PRETTY = "writerWithDefaultPrettyPrinter(";

    private static final String SYSTEM_EOL = "SYSTEM_LINEFEED_INSTANCE";

    private static final String FILES_WRITE_SHAPE = "Files.write(";

    /**
     * Shapes that end lines with the platform separator, in whitespace-free form:
     * {@code JsonNode.toPrettyString()} prints through Jackson's default printer, and
     * {@code DefaultIndenter.SYS_LF} is the platform separator itself (a static import reads the
     * bare name).
     */
    static final List<String> FORBIDDEN = List.of(PRETTY, "withDefaultPrettyPrinter(",
            "useDefaultPrettyPrinter(", SYSTEM_EOL, "newDefaultIndenter()", LINE_SEPARATOR,
            "getProperty(\"line.separator\"", ".newLine()", "OutputKeys.INDENT", "toPrettyString(",
            "SYS_LF");

    /** The accepted printer forms, whitespace-free. */
    private static final String LF_PRINTER_CALL = "PrettyPrinter(LfJson.prettyPrinter())";

    private static final String LF_INDENTER_LITERAL = "newDefaultIndenter(\"  \",\"\\n\")";

    private static final String RULETEST = "cumba-corej-ruletest/src/test/java/net/cumba/corej/"
            + "ruletest/cdt/ruletest/";

    private static final String CORE_TEST = "cumba-corej-core/src/test/java/net/cumba/corej/core/";

    private static final String AUTHORING_TEST = "cumba-corej-authoring/src/test/java/net/cumba/"
            + "corej/authoring/";

    private static final String DEFINE_TEST = "cumba-corej-define-conformance/src/test/java/net/"
            + "cumba/corej/define/conformance/engine/";

    private static final String HOST_CHECK = "the forked-JVM test's host check: it adds "
            + "-Dline.separator=\\r\\n only off Windows, and runs assertion 4 only on a \\n host";

    private static final String RECORD = "the fork entry's anti-vacuity record of the separator "
            + "the forked JVM really ran on";

    /** One exempted shape in one file, with its exact count. */
    private record Exemption(String path, String shape, int count, String reason)
    {
    }

    private static final List<Exemption> EXEMPTIONS = List.of(
            new Exemption(RULETEST + "ScenarioCaptureSiblingsTest.java", LINE_SEPARATOR, 1,
                    "asserts the console line ScenarioCapture prints with println"),
            new Exemption(RULETEST + "ScenarioRunnerEdgesTest.java", LINE_SEPARATOR, 1,
                    "asserts a parser message that embeds the platform separator"),
            new Exemption(RULETEST + "ScenarioLocationBackfillTest.java", LINE_SEPARATOR, 1,
                    "builds a platform-separator fixture: the backfill keeps a file's own "
                            + "terminator"),
            new Exemption(
                    "cumba-corej-report-xlsx/src/test/java/net/cumba/corej/core/report/xlsx/"
                            + "XlsxReportGoldenTest.java",
                    LINE_SEPARATOR, 1, "the forked Windows render's host check"),
            new Exemption(CORE_TEST + "RulePackageManifestLineEndingTest.java", LINE_SEPARATOR, 1,
                    HOST_CHECK),
            new Exemption(CORE_TEST + "RulePackageManifestLineEndingTest.java", INDENT_OUTPUT, 1,
                    "assertion 4 rebuilds the pre-fix manifest writer"),
            new Exemption(CORE_TEST + "ManifestWindowsSeparatorWrite.java", LINE_SEPARATOR, 1,
                    RECORD),
            new Exemption(CORE_TEST + "ManifestWindowsSeparatorWrite.java", SYSTEM_EOL, 1, RECORD),
            new Exemption(AUTHORING_TEST + "PackageLineEndingTest.java", LINE_SEPARATOR, 1,
                    HOST_CHECK),
            new Exemption(AUTHORING_TEST + "PackageLineEndingTest.java", INDENT_OUTPUT, 1,
                    "assertion 4 rebuilds the pre-fix AuthoredRuleAssembler.serialize"),
            new Exemption(AUTHORING_TEST + "PackageLineEndingTest.java", PRETTY, 1,
                    "assertion 4 rebuilds the pre-fix RulePackageConverter.writePackage"),
            new Exemption(AUTHORING_TEST + "PackageWindowsSeparatorWrite.java", LINE_SEPARATOR, 1,
                    RECORD),
            new Exemption(AUTHORING_TEST + "PackageWindowsSeparatorWrite.java", SYSTEM_EOL, 1,
                    RECORD),
            new Exemption(DEFINE_TEST + "JsonReportLineEndingTest.java", LINE_SEPARATOR, 1,
                    HOST_CHECK),
            new Exemption(DEFINE_TEST + "JsonReportLineEndingTest.java", PRETTY, 1,
                    "assertion 4 rebuilds the pre-fix JsonReportWriter.write"),
            new Exemption(DEFINE_TEST + "JsonReportWindowsSeparatorWrite.java", LINE_SEPARATOR, 1,
                    RECORD),
            new Exemption(DEFINE_TEST + "JsonReportWindowsSeparatorWrite.java", SYSTEM_EOL, 1,
                    RECORD));

    /**
     * Every {@code Files.write(} call, by path and exact count — each a byte-array write. The lines
     * overloads end every line with the platform separator, and a pattern cannot type the
     * arguments, so a new call reds until it is listed here with its reason.
     */
    private static final Map<String, Integer> FILES_WRITE = Map.of(
            CORE_TEST + "run/StudyValidationServiceResultContentTest.java", 1, // 2 500 zero bytes
            CORE_TEST + "metadata/store/StoreMetadataProviderFactoryAdamTest.java", 2, // pickles
            CORE_TEST + "exec/MedDraCodeTermPairProvidersTest.java", 1, // an XPT file's bytes
            "cumba-corej-report-xlsx/src/test/java/net/cumba/corej/core/report/xlsx/"
                    + "XlsxWindowsSeparatorRender.java",
            1, // the rendered workbook's bytes
            DEFINE_TEST + "DefineConformanceEngineEdgesTest.java", 1); // a hostile XML's bytes

    private static Scan scan;

    /** One file's lexed statements. */
    record Segment(int line, String text)
    {
    }


    /** The lexer's result: the statements, or the reason the file did not lex to its end. */
    record Lexed(List<Segment> segments, String error)
    {
    }


    /** What the scan of the tree found. */
    private record Scan(List<String> violations, List<String> lexErrors, List<String> stale,
            Map<String, Integer> filesWrite, Map<String, int[]> perModule, TreeSet<String> seen,
            List<String> unknownModules)
    {
    }

    @BeforeAll
    static void scanTheEngine() throws IOException
    {
        Path lib = Path.of("").toAbsolutePath().getParent();
        List<String> violations = new ArrayList<>();
        List<String> lexErrors = new ArrayList<>();
        Map<String, Map<String, Integer>> exemptCounts = new TreeMap<>();
        Map<String, Integer> filesWrite = new TreeMap<>();
        Map<String, int[]> perModule = new TreeMap<>();
        TreeSet<String> seen = new TreeSet<>();
        List<String> unknown = new ArrayList<>();
        try (Stream<Path> modules = Files.list(lib))
        {
            for (Path module : modules.filter(m -> Files.isDirectory(m.resolve("src"))).toList())
            {
                String name = module.getFileName().toString().replace("cumba-oss-corej-",
                        "cumba-corej-");
                if (!MODULES.contains(name))
                {
                    unknown.add(name);
                    continue;
                }
                for (int tree = 0; tree < 2; tree++)
                {
                    Path root = module.resolve(tree == 0 ? "src/main/java" : "src/test/java");
                    if (!Files.isDirectory(root))
                    {
                        continue;
                    }
                    for (Path file : javaFiles(root))
                    {
                        perModule.computeIfAbsent(name, k -> new int[2])[tree]++;
                        String path = name + "/"
                                + module.relativize(file).toString().replace('\\', '/');
                        seen.add(path);
                        Lexed lexed = lex(Files.readString(file, StandardCharsets.UTF_8));
                        if (lexed.error() != null)
                        {
                            lexErrors.add(path + ": " + lexed.error());
                            continue;
                        }
                        if (SELF.equals(path))
                        {
                            continue;
                        }
                        record(path, lexed, violations, exemptCounts, filesWrite);
                    }
                }
            }
        }
        List<String> stale = new ArrayList<>();
        for (Exemption e : EXEMPTIONS)
        {
            int actual = exemptCounts.getOrDefault(e.path(), Map.of()).getOrDefault(e.shape(), 0);
            if (actual != e.count())
            {
                stale.add(e.path() + " " + e.shape() + ": exempted " + e.count() + ", found "
                        + actual + " (" + e.reason() + ")");
            }
        }
        scan = new Scan(violations, lexErrors, stale, filesWrite, perModule, seen, unknown);
    }


    private static List<Path> javaFiles(Path aRoot) throws IOException
    {
        try (Stream<Path> walk = Files.walk(aRoot))
        {
            return walk.filter(p -> p.toString().endsWith(".java")).sorted().toList();
        }
    }


    private static void record(String aPath, Lexed aLexed, List<String> aViolations,
            Map<String, Map<String, Integer>> aExemptCounts, Map<String, Integer> aFilesWrite)
    {
        Map<String, Integer> exempted = new TreeMap<>();
        for (Exemption e : EXEMPTIONS)
        {
            if (e.path().equals(aPath))
            {
                exempted.put(e.shape(), 0);
            }
        }
        for (Segment segment : aLexed.segments())
        {
            int writes = count(segment.text(), FILES_WRITE_SHAPE);
            if (writes > 0)
            {
                aFilesWrite.merge(aPath, writes, Integer::sum);
            }
            for (String shape : violations(aPath, segment.text()))
            {
                if (exempted.containsKey(shape))
                {
                    exempted.merge(shape, 1, Integer::sum);
                }
                else
                {
                    aViolations.add(aPath + ":" + segment.line() + " " + shape);
                }
            }
        }
        if (!exempted.isEmpty())
        {
            aExemptCounts.put(aPath, exempted);
        }
    }


    /**
     * The platform-line-end shapes of one whitespace-free statement, one entry per occurrence.
     */
    static List<String> violations(String aPath, String aStatement)
    {
        List<String> found = new ArrayList<>();
        for (String shape : FORBIDDEN)
        {
            for (int i = count(aStatement, shape); i > 0; i--)
            {
                found.add(shape);
            }
        }
        if (!aStatement.contains(LF_PRINTER_CALL))
        {
            for (int i = count(aStatement, INDENT_OUTPUT); i > 0; i--)
            {
                found.add(INDENT_OUTPUT);
            }
        }
        boolean lfIndenter = aStatement.contains("LfJson.INDENTER")
                || aStatement.contains(LF_INDENTER_LITERAL)
                || (LF_JSON.equals(aPath) && aStatement.contains("(INDENTER)"));
        if (!(aStatement.contains("withObjectIndenter(") && lfIndenter))
        {
            for (int i = count(aStatement, NEW_PRINTER); i > 0; i--)
            {
                found.add(NEW_PRINTER);
            }
        }
        return found;
    }


    /** The violations of a whole source text, for the self-tests. */
    static List<String> violationsOf(String aPath, String aSource)
    {
        Lexed lexed = lex(aSource);
        assertEquals(null, lexed.error(), "the self-test source must lex");
        List<String> found = new ArrayList<>();
        for (Segment segment : lexed.segments())
        {
            found.addAll(violations(aPath, segment.text()));
        }
        return found;
    }


    private static int count(String aText, String aShape)
    {
        int n = 0;
        for (int at = aText.indexOf(aShape); at >= 0; at = aText.indexOf(aShape, at + 1))
        {
            n++;
        }
        return n;
    }


    /**
     * Splits a Java source into statements with comments removed, whitespace outside literals
     * removed and literals kept verbatim; {@code import} and {@code package} statements dropped.
     * The error is non-null when the text ends inside a literal or a block comment.
     */
    static Lexed lex(String aSource)
    {
        List<Segment> segments = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int line = 1;
        int start = 1;
        boolean skip = false;
        int n = aSource.length();
        int i = 0;
        while (i < n)
        {
            char c = aSource.charAt(i);
            char next = i + 1 < n ? aSource.charAt(i + 1) : '\0';
            int end;
            if (c == '/' && next == '/')
            {
                end = aSource.indexOf('\n', i);
                i = end < 0 ? n : end;
                continue;
            }
            if (c == '/' && next == '*')
            {
                end = aSource.indexOf("*/", i + 2);
                if (end < 0)
                {
                    return new Lexed(segments, "unterminated block comment at line " + line);
                }
                line += newlines(aSource, i, end);
                i = end + 2;
                continue;
            }
            if (c == '"' || c == '\'')
            {
                boolean block = aSource.startsWith("\"\"\"", i);
                end = literalEnd(aSource, i, block);
                if (end < 0)
                {
                    return new Lexed(segments, "unterminated literal at line " + line);
                }
                if (current.isEmpty())
                {
                    start = line;
                }
                current.append(aSource, i, end);
                line += newlines(aSource, i, end);
                i = end;
                continue;
            }
            if (c == ';' || c == '{' || c == '}')
            {
                flush(segments, current, start, skip);
                skip = false;
                i++;
                continue;
            }
            if (Character.isWhitespace(c))
            {
                line += c == '\n' ? 1 : 0;
                i++;
                continue;
            }
            if (current.isEmpty())
            {
                start = line;
                skip = isKeyword(aSource, i, "import") || isKeyword(aSource, i, "package");
            }
            current.append(c);
            i++;
        }
        flush(segments, current, start, skip);
        return new Lexed(segments, null);
    }


    /** The index just past the literal opening at {@code aFrom}, or -1 if it never closes. */
    private static int literalEnd(String aSource, int aFrom, boolean aBlock)
    {
        char quote = aSource.charAt(aFrom);
        int n = aSource.length();
        int j = aFrom + (aBlock ? 3 : 1);
        while (j < n)
        {
            char ch = aSource.charAt(j);
            if (ch == '\\')
            {
                j += 2;
            }
            else if (aBlock && aSource.startsWith("\"\"\"", j))
            {
                return j + 3;
            }
            else if (!aBlock && ch == quote)
            {
                return j + 1;
            }
            else if (!aBlock && ch == '\n')
            {
                return -1;
            }
            else
            {
                j++;
            }
        }
        return -1;
    }


    private static boolean isKeyword(String aSource, int aAt, String aWord)
    {
        int after = aAt + aWord.length();
        return aSource.startsWith(aWord, aAt) && after < aSource.length()
                && Character.isWhitespace(aSource.charAt(after));
    }


    private static int newlines(String aSource, int aFrom, int aTo)
    {
        int n = 0;
        for (int k = aFrom; k < aTo; k++)
        {
            n += aSource.charAt(k) == '\n' ? 1 : 0;
        }
        return n;
    }


    private static void flush(List<Segment> aSegments, StringBuilder aCurrent, int aLine,
            boolean aSkip)
    {
        if (!aCurrent.isEmpty() && !aSkip)
        {
            aSegments.add(new Segment(aLine, aCurrent.toString()));
        }
        aCurrent.setLength(0);
    }

    // ---- the scan --------------------------------------------------------------------------


    @Test
    void noEngineSourceWritesThePlatformLineSeparator()
    {
        assertTrue(scan.violations().isEmpty(),
                () -> scan.violations().size() + " platform line-end writer(s) — end lines with \\n"
                        + " (LfJson.prettyPrinter(), a literal \"\\n\"):\n  "
                        + String.join("\n  ", scan.violations()));
    }


    @Test
    void everyExemptionCountIsExact()
    {
        assertTrue(scan.stale().isEmpty(),
                () -> "stale or outgrown exemption(s):\n  " + String.join("\n  ", scan.stale()));
    }


    @Test
    void everyFilesWriteCallIsRostered()
    {
        assertEquals(new TreeMap<>(FILES_WRITE), scan.filesWrite(),
                "a Files.write( call changed: list it with its reason (a byte-array write only;"
                        + " the lines overloads end lines with the platform separator)");
    }


    @Test
    void everySourceLexesToItsEnd()
    {
        assertTrue(scan.lexErrors().isEmpty(),
                () -> "the guard's lexer did not end outside every literal:\n  "
                        + String.join("\n  ", scan.lexErrors()));
    }


    @Test
    void theScanSeesEveryModuleInBothTrees()
    {
        List<String> belowFloor = new ArrayList<>();
        for (String module : MODULES)
        {
            int[] floor = FLOORS.get(module);
            int[] actual = scan.perModule().getOrDefault(module, new int[2]);
            if (actual[0] < floor[0] || actual[1] < floor[1])
            {
                belowFloor.add(module + " read " + actual[0] + " main / " + actual[1]
                        + " test files, floor " + floor[0] + " / " + floor[1]);
            }
        }
        List<String> unsighted = SIGHTED.stream().filter(p -> !scan.seen().contains(p)).toList();
        assertAll(
                () -> assertEquals(List.of(), scan.unknownModules(),
                        "a module the guard does not know"),
                () -> assertEquals(List.of(), unsighted, "not sighted by exact path"),
                () -> assertEquals(List.of(), belowFloor, "a module below its floor"));
    }

    // ---- self-sight: the matcher and the lexer ----------------------------------------------

    private static final String ANY = "cumba-corej-core/src/main/java/net/cumba/corej/core/X.java";

    @Test
    void theMatcherSeesEveryForbiddenShape()
    {
        List<String> sources = List.of("MAPPER.writerWithDefaultPrettyPrinter()",
                "MAPPER.writer().withDefaultPrettyPrinter()", "g.useDefaultPrettyPrinter()",
                "DefaultIndenter.SYSTEM_LINEFEED_INSTANCE", "new DefaultIndenter()",
                "System.lineSeparator()", "System.getProperty(\"line.separator\")", "w.newLine()",
                "t.setOutputProperty(OutputKeys.INDENT, \"yes\")", "root.toPrettyString()",
                "new DefaultIndenter(\"  \", DefaultIndenter.SYS_LF)");
        assertEquals(FORBIDDEN.size(), sources.size());
        for (int k = 0; k < sources.size(); k++)
        {
            assertEquals(List.of(FORBIDDEN.get(k)),
                    violationsOf(ANY, "class A {\n  Object x = " + sources.get(k) + ";\n}\n"),
                    sources.get(k));
        }
        assertEquals(List.of(INDENT_OUTPUT), violationsOf(ANY,
                "class A { ObjectMapper m = new ObjectMapper()\n .enable(SerializationFeature"
                        + ".INDENT_OUTPUT); }"));
        assertEquals(List.of(NEW_PRINTER),
                violationsOf(ANY, "class A { Object p = new DefaultPrettyPrinter(); }"));
        assertEquals(List.of(NEW_PRINTER), violationsOf(ANY,
                "class A { Object p = new DefaultPrettyPrinter().withObjectIndenter(INDENTER); }"),
                "the bare INDENTER is accepted in LfJson.java only");
        assertEquals(List.of("SYS_LF"), violationsOf(ANY,
                "class A { Object p = LfJson.prettyPrinter().withObjectIndenter(new DefaultIndenter("
                        + "\"  \", DefaultIndenter.SYS_LF)); }"),
                "the platform separator inside an accepted statement");
        assertEquals(List.of("SYS_LF"), violationsOf(LF_JSON,
                "class A { static final DefaultIndenter INDENTER = new DefaultIndenter(\"  \","
                        + " SYS_LF); }"),
                "LfJson's own indenter on the (static-imported) platform separator");
    }


    @Test
    void theAcceptedFormsAreNotViolationsEvenWrapped()
    {
        assertEquals(List.of(), violationsOf(ANY, "class A {\n  static final ObjectMapper M ="
                + " new ObjectMapper()\n      .enable(SerializationFeature.INDENT_OUTPUT)\n"
                + "      .setDefaultPrettyPrinter(\n          LfJson.prettyPrinter());\n}\n"));
        assertEquals(List.of(), violationsOf(ANY, "class A { Object p = new DefaultPrettyPrinter()"
                + "\n    .withObjectIndenter(new DefaultIndenter(\"  \",\n    \"\\n\")); }"));
        assertEquals(List.of(),
                violationsOf(ANY,
                        "class A { Object p = new DefaultPrettyPrinter().withObjectIndenter(LfJson"
                                + ".INDENTER); }"));
        assertEquals(List.of(), violationsOf(LF_JSON,
                "class A { Object p() { return new DefaultPrettyPrinter().withObjectIndenter("
                        + "INDENTER); } }"));
        assertEquals(List.of(), violationsOf(ANY, "import static com.fasterxml.jackson.databind"
                + ".SerializationFeature.INDENT_OUTPUT;\nclass A {}\n"));
    }


    @Test
    void aSecondBareMapperBesideTheAcceptedOneIsSeen()
    {
        assertEquals(List.of(INDENT_OUTPUT), violationsOf(ANY, "class A {\n  ObjectMapper a = new "
                + "ObjectMapper().enable(INDENT_OUTPUT).setDefaultPrettyPrinter(LfJson"
                + ".prettyPrinter());\n  ObjectMapper b = new ObjectMapper().enable(INDENT_OUTPUT);"
                + "\n}\n"));
        assertEquals(List.of("newDefaultIndenter()"), violationsOf(ANY,
                "class A { Object p = new DefaultPrettyPrinter().withObjectIndenter(LfJson.INDENTER)"
                        + ".withArrayIndenter(new DefaultIndenter()); }"));
    }


    @Test
    void commentsAreBlankedAndLiteralsAreNotComments()
    {
        assertEquals(List.of(),
                violationsOf(ANY, "class A {\n  // MAPPER"
                        + ".writerWithDefaultPrettyPrinter()\n  /* System.lineSeparator() */\n"
                        + "  /** w.newLine() */\n  int x = 1;\n}\n"));
        String hard = "class A {\n  String g = \"**/*.java\";\n  char q = '\"';\n  char a = '\\'';\n"
                + "  String e = \"\\\"\";\n  String b = \"\\\\\";\n  String t = \"\"\"\n"
                + "      holds \" and \\\"\"\" and // no comment\n      \"\"\";\n"
                + "  Object x = MAPPER.writerWithDefaultPrettyPrinter();\n}\n";
        assertEquals(List.of(PRETTY), violationsOf(ANY, hard));
        Lexed lexed = lex(hard);
        assertEquals(10, lexed.segments().stream().filter(s -> s.text().contains(PRETTY))
                .findFirst().orElseThrow().line(), "line numbers survive the blanking");
        assertEquals(List.of(LINE_SEPARATOR), violationsOf(ANY,
                "class A { String s = \"/*\"; String n = System.lineSeparator(); String u = \"*/\"; }"));
        assertEquals(List.of(".newLine()"),
                violationsOf(ANY, "class A { void f() { String s = \"//\"; w.newLine(); } }"));
    }


    @Test
    void aFileThatEndsInsideALiteralReds()
    {
        assertNotNull(lex("class A { String s = \"abc;\n }").error(), "string");
        assertNotNull(lex("class A { String t = \"\"\"\n abc; }").error(), "text block");
        assertNotNull(lex("class A { /* never closed }").error(), "block comment");
        assertEquals(null, lex("class A { int x; } // trailing comment").error());
    }

}
