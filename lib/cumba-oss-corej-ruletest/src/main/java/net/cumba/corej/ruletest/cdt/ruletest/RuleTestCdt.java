package net.cumba.corej.ruletest.cdt.ruletest;

import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.TRUNCATE_EXISTING;
import static java.nio.file.StandardOpenOption.WRITE;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.exec.OperatorRegistry;
import net.cumba.corej.core.exec.ScopeMatcher;
import net.cumba.corej.core.exec.TigLegs;
import net.cumba.corej.ruletest.cdt.CdtLoader;
import net.cumba.corej.ruletest.cdt.ruletest.RuleTestScenario.Verdict;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.report.Severity;
import net.cumba.datatable.view.OverlayDataTable;
import org.jspecify.annotations.Nullable;

/**
 * Parser, loader, and writer for the extended-CDT "rule test scenario" format. A scenario file is a
 * plain {@code .cdt} file prefixed with a magic {@code #!RuleTest} shebang followed by one or more
 * directive lines ({@code #test ...}, {@code #note ...}). The dataset blocks that follow are handed
 * off verbatim to the CDT parser.
 *
 * <p>
 * This class lives inside the examples module and does not modify the CDT provider: plain
 * {@code CdtParser} can still read every scenario file as a normal multi-dataset CDT (the shebang
 * and directives survive as CDT comments).
 * </p>
 */
public final class RuleTestCdt
{

    /** The magic discriminator that must appear as the first non-empty line. */
    public static final String SHEBANG = "#!RuleTest";

    /**
     * Every directive keyword the parser accepts, without its {@code #}, in the order of the
     * parser's dispatch. The one source of the directive set: dispatch is gated by it (a keyword
     * missing here is refused as unknown even if a case exists for it), the unknown-directive
     * message lists it, the rule guide's directive reference is held to it
     * ({@code ScenarioDirectiveReferenceTest} in {@code cumba-corej-rules}), and the rule editor
     * serves it ({@code PLAN-feature-rule-editor-extras} C1). {@code setup} / {@code teardown} are
     * reserved, not directives.
     */
    public static final List<String> DIRECTIVES = List.of("test", "note", "library",
            "library-include", "library-ref", "codetable", "define", "define-include",
            "expectViolationCount", "expectViolationAt", "dictionaries", "runLevel", "define-xml",
            "ct-packages", "ct-available", "expect-abort", "expect-execution-error",
            "expect-skip-reason", "expect-ct-mismatch", "run-product", "use-case",
            "collected-dates", "reported-absent", "absent");

    /** The keywords reserved for a future version: refused with their own message. */
    private static final Set<String> RESERVED = Set.of("setup", "teardown");

    /**
     * The unknown-directive message's list of accepted spellings, built from {@link #DIRECTIVES}.
     */
    private static final String EXPECTED_DIRECTIVES = expectedDirectives();

    /** The {@code #library} kind that declares one term's CDISC synonyms. */
    private static final String CODELIST_TERM_SYNONYMS = "codelist-term-synonyms";

    /**
     * G-400: {@code #library model-qualifier-label NAME "LABEL"}, NAME the qualifier's name without
     * its {@code --} prefix; the same lines serve {@code model_qualifier_name} inverted (G-414).
     */
    private static final String MODEL_QUALIFIER_LABEL = "model-qualifier-label";

    /** The {@code #define} directive's label, as {@link #buildLibrary} hands it to the parser. */
    private static final String DEFINE_LABEL = "#define";

    private RuleTestCdt()
    {
    }


    /** {@code #test, #note, …, or #absent}: every directive, in list order. */
    private static String expectedDirectives()
    {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < DIRECTIVES.size(); i++)
        {
            if (i > 0)
            {
                sb.append(i == DIRECTIVES.size() - 1 ? ", or " : ", ");
            }
            sb.append('#').append(DIRECTIVES.get(i));
        }
        return sb.toString();
    }

    // ---- Entry points --------------------------------------------------------------


    /**
     * Returns {@code true} iff {@code aContent} starts with the {@code #!RuleTest} shebang. Leading
     * UTF-8 BOM and leading blank lines are tolerated (matches §2.3 of the format spec).
     */
    @SuppressWarnings("PMD.AvoidBranchingStatementAsLastInLoop")
    public static boolean hasShebang(String aContent)
    {
        if (aContent == null)
        {
            return false;
        }
        String c = stripLeadingBom(aContent);
        for (String line : c.split("\\R", -1))
        {
            String t = line.trim();
            if (t.isEmpty())
            {
                continue;
            }
            return SHEBANG.equals(t);
        }
        return false;
    }

    /**
     * Resolves a {@code #library-include} sidecar path (relative to the scenario's location) to an
     * input stream. Supplied by {@link #load(Path)}. A {@code null} resolver passed to
     * {@link #parse(String, String, IncludeResolver)} makes {@code #library-include} a hard error,
     * since there is no base location to resolve against.
     */
    @FunctionalInterface
    public interface IncludeResolver
    {

        /** Open the named sidecar, or return {@code null} if it does not exist. */
        @Nullable
        InputStream open(String aRelativePath) throws IOException;
    }

    /**
     * Parse a scenario, resolving any {@code #library-include} sidecar through {@code aResolver}.
     * Strict entry point.
     */
    public static RuleTestScenario parse(String aContent, String aSource,
            @Nullable IncludeResolver aResolver)
    {
        if (aContent == null)
        {
            throw error(aSource, 0, "empty content");
        }
        String[] lines = stripLeadingBom(aContent).split("\\R", -1);

        int shebangIdx = firstNonEmpty(lines);
        if (shebangIdx < 0 || !SHEBANG.equals(lines[shebangIdx].trim()))
        {
            throw error(aSource, 0,
                    "not a RuleTest file: missing '" + SHEBANG + "' shebang on line 1");
        }

        // Collect directive lines up to the first non-comment, non-blank line.
        List<Directive> directives = new ArrayList<>();
        int datasetRegionStart = lines.length;
        for (int i = shebangIdx + 1; i < lines.length; i++)
        {
            String t = lines[i].trim();
            if (t.isEmpty())
            {
                continue;
            }
            if (t.charAt(0) != '#')
            {
                datasetRegionStart = i;
                break;
            }
            // A '#'-prefixed line whose first non-'#' character is whitespace (or which
            // is just "#" alone) is a plain comment: skip but do not end the directive
            // block. Directives have the keyword immediately after '#'
            // (e.g. "#test ..."); comments have a space (e.g. "# note about ...").
            String afterHash = t.substring(1);
            if (afterHash.isEmpty() || Character.isWhitespace(afterHash.charAt(0)))
            {
                continue;
            }
            directives.add(new Directive(i, afterHash));
        }

        // Parse directives.
        String coreId = null;
        Verdict expect = null;
        String domain = null;
        String note = null;
        boolean sawTest = false;
        boolean sawNote = false;
        // Library directives are buffered and applied after the loop so sidecars (#library-include)
        // can be merged first and inline #library directives override them per key, independent of
        // line order (Decision D2).
        List<LibLine> inlineLibrary = new ArrayList<>();
        List<IncludeRef> includes = new ArrayList<>();
        // #library-ref directives are buffered like #library and merged after the loop. They are
        // mutually exclusive with inline #library / #library-include (a scenario tests either the
        // synthetic in-memory provider or the real CDISC Library, never a blend).
        List<LibLine> libraryRefLines = new ArrayList<>();
        // #define / #define-include: the Define-XML level, same grammar and merge order as the
        // library channel (sidecars first, inline overrides per key). Combines freely with any
        // library channel — the define and library axes are independent.
        List<LibLine> inlineDefine = new ArrayList<>();
        List<IncludeRef> defineIncludes = new ArrayList<>();
        // #expectViolationCount / #expectViolationAt are buffered and validated after the loop,
        // where the verdict (testExpect) is known — the verdict-consistency checks need it and the
        // directives may appear in any order relative to #test.
        List<LibLine> expectAtLines = new ArrayList<>();
        Integer expectCount = null;
        int expectCountLine = -1;
        // #dictionaries: opt-in external-dictionary bundle for the scenario run.
        String dictionaries = null;
        // #define-xml: a real Define-XML sidecar serving define_* AND define_vlm_* accessors.
        String defineXml = null;
        int defineXmlLine = -1;
        Severity runLevel = null;
        // Run-level CT-selection directives (define-ct plan P6). Null = directive absent.
        List<String> ctPackages = null;
        List<String> ctAvailable = null;
        String expectAbort = null;
        int expectAbortLine = -1;
        String expectErrorMessage = null;
        int expectErrorMessageLine = -1;
        String expectSkipReason = null;
        int expectSkipReasonLine = -1;
        String expectCtMismatch = null;
        int expectCtMismatchLine = -1;
        String runProduct = null;
        String useCase = null;
        // #collected-dates: the run's declared collected-date convention (P10b, G-511)
        net.cumba.corej.core.expr.eval.CollectedDateTokens collectedDates = null;
        // #reported-absent: the datasets the scenario declares absent AND reported (Fix #222).
        List<String> reportedAbsent = null;
        int reportedAbsentLine = -1;
        // #absent: the datasets the rule's scope names and the study lacks (D-AR-8)
        List<String> absent = null;
        int absentLine = -1;
        List<ScenarioCodetables.Line> codetableLines = new ArrayList<>();
        int codetableLine = -1;

        for (Directive d : directives)
        {
            List<String> tokens = tokenize(d.body, aSource, d.lineIdx);
            if (tokens.isEmpty())
            {
                throw error(aSource, d.lineIdx, "empty directive");
            }
            String keyword = tokens.get(0);
            if (!DIRECTIVES.contains(keyword) && !RESERVED.contains(keyword))
            {
                throw error(aSource, d.lineIdx, "unknown directive: #" + keyword + " (expected "
                        + EXPECTED_DIRECTIVES + ")");
            }
            switch (keyword)
            {
            case "test" ->
            {
                if (sawTest)
                {
                    throw error(aSource, d.lineIdx, "duplicate #test directive");
                }
                sawTest = true;
                TestPayload tp = parseTestPayload(tokens, aSource, d.lineIdx);
                coreId = tp.coreId;
                expect = tp.expect;
                domain = tp.domain;
            }
            case "note" ->
            {
                if (sawNote)
                {
                    throw error(aSource, d.lineIdx, "duplicate #note directive");
                }
                sawNote = true;
                note = parseNotePayload(tokens, aSource, d.lineIdx);
            }
            case "library" -> inlineLibrary.add(new LibLine(tokens, d.lineIdx));
            case "library-include" -> includes.add(
                    new IncludeRef(parseIncludePayload(tokens, aSource, d.lineIdx), d.lineIdx));
            case "library-ref" -> libraryRefLines.add(new LibLine(tokens, d.lineIdx));
            case "codetable" ->
            {
                try
                {
                    codetableLines.add(ScenarioCodetables.parse(tokens));
                }
                catch (IllegalArgumentException ex)
                {
                    throw error(aSource, d.lineIdx, String.valueOf(ex.getMessage()), ex);
                }
                codetableLine = d.lineIdx;
            }
            case "define" -> inlineDefine.add(new LibLine(tokens, d.lineIdx));
            case "define-include" -> defineIncludes.add(
                    new IncludeRef(parseIncludePayload(tokens, aSource, d.lineIdx), d.lineIdx));
            case "expectViolationCount" ->
            {
                if (expectCount != null)
                {
                    throw error(aSource, d.lineIdx, "duplicate #expectViolationCount directive");
                }
                expectCount = parseExpectCount(tokens, aSource, d.lineIdx);
                expectCountLine = d.lineIdx;
            }
            case "expectViolationAt" -> expectAtLines.add(new LibLine(tokens, d.lineIdx));
            case "dictionaries" ->
            {
                if (dictionaries != null)
                {
                    throw error(aSource, d.lineIdx, "duplicate #dictionaries directive");
                }
                dictionaries = parseDictionariesPayload(tokens, aSource, d.lineIdx);
            }
            case "runLevel" ->
            {
                if (runLevel != null)
                {
                    throw error(aSource, d.lineIdx, "duplicate #runLevel directive");
                }
                runLevel = parseRunLevelPayload(tokens, aSource, d.lineIdx);
            }
            case "define-xml" ->
            {
                if (defineXml != null)
                {
                    throw error(aSource, d.lineIdx, "duplicate #define-xml directive");
                }
                defineXml = parseDefineXmlPayload(tokens, aSource, d.lineIdx);
                defineXmlLine = d.lineIdx;
            }
            case "ct-packages" ->
            {
                if (ctPackages != null)
                {
                    throw error(aSource, d.lineIdx, "duplicate #ct-packages directive");
                }
                ctPackages = parseCtIdListPayload(tokens, "#ct-packages", false, aSource,
                        d.lineIdx);
            }
            case "ct-available" ->
            {
                if (ctAvailable != null)
                {
                    throw error(aSource, d.lineIdx, "duplicate #ct-available directive");
                }
                ctAvailable = parseCtIdListPayload(tokens, "#ct-available", true, aSource,
                        d.lineIdx);
            }
            case "expect-abort" ->
            {
                if (expectAbort != null)
                {
                    throw error(aSource, d.lineIdx, "duplicate #expect-abort directive");
                }
                expectAbort = parseSingleValuePayload(tokens, "#expect-abort", aSource, d.lineIdx);
                expectAbortLine = d.lineIdx;
            }
            case "expect-execution-error" ->
            {
                if (expectErrorMessage != null)
                {
                    throw error(aSource, d.lineIdx, "duplicate #expect-execution-error directive");
                }
                expectErrorMessage = parseSingleValuePayload(tokens, "#expect-execution-error",
                        aSource, d.lineIdx);
                expectErrorMessageLine = d.lineIdx;
            }
            case "expect-skip-reason" ->
            {
                if (expectSkipReason != null)
                {
                    throw error(aSource, d.lineIdx, "duplicate #expect-skip-reason directive");
                }
                expectSkipReason = parseSingleValuePayload(tokens, "#expect-skip-reason", aSource,
                        d.lineIdx);
                expectSkipReasonLine = d.lineIdx;
            }
            case "expect-ct-mismatch" ->
            {
                if (expectCtMismatch != null)
                {
                    throw error(aSource, d.lineIdx, "duplicate #expect-ct-mismatch directive");
                }
                expectCtMismatch = parseSingleValuePayload(tokens, "#expect-ct-mismatch", aSource,
                        d.lineIdx);
                expectCtMismatchLine = d.lineIdx;
            }
            case "run-product" ->
            {
                if (runProduct != null)
                {
                    throw error(aSource, d.lineIdx, "duplicate #run-product directive");
                }
                runProduct = parseRunProductPayload(tokens, aSource, d.lineIdx);
            }
            case "use-case" ->
            {
                if (useCase != null)
                {
                    throw error(aSource, d.lineIdx, "duplicate #use-case directive");
                }
                useCase = parseUseCasePayload(tokens, aSource, d.lineIdx);
            }
            case "collected-dates" ->
            {
                if (collectedDates != null)
                {
                    throw error(aSource, d.lineIdx, "duplicate #collected-dates directive");
                }
                collectedDates = parseCollectedDatesPayload(tokens, aSource, d.lineIdx);
            }
            case "reported-absent" ->
            {
                if (reportedAbsent != null)
                {
                    throw error(aSource, d.lineIdx, "duplicate #reported-absent directive");
                }
                reportedAbsent = parseReportedAbsentPayload(tokens, aSource, d.lineIdx);
                reportedAbsentLine = d.lineIdx;
            }
            case "absent" ->
            {
                if (absent != null)
                {
                    throw error(aSource, d.lineIdx, "duplicate #absent directive");
                }
                absent = parseAbsentPayload(tokens, aSource, d.lineIdx);
                absentLine = d.lineIdx;
            }
            case "setup", "teardown" -> throw error(aSource, d.lineIdx, "directive '#" + keyword
                    + "' is reserved for a future version and not implemented in v1");
            // gated above: a keyword reaching here is in DIRECTIVES but has no case
            default -> throw new IllegalStateException(
                    "directive in DIRECTIVES without a case: #" + keyword);
            }
        }
        if (!sawTest)
        {
            throw error(aSource, shebangIdx, "missing required #test directive");
        }
        // sawTest implies the #test case ran and assigned all three from a non-null TestPayload
        // (see parseTestPayload, which throws if any are absent); NullAway can't track that
        // flag-to-assignment invariant, so capture the non-null values explicitly here.
        String testCoreId = Objects.requireNonNull(coreId, "coreId set by #test");
        Verdict testExpect = Objects.requireNonNull(expect, "expect set by #test");
        String testDomain = Objects.requireNonNull(domain, "domain set by #test");

        // Slice the body: replace the prelude with blank lines so CdtParseException line
        // numbers still match the original file. With no dataset region the prelude is the whole
        // file, whose n elements are n - 1 line breaks — one blank line fewer, or the CDT parser's
        // end-of-input error lands one line too far (CJ-2 R6).
        StringBuilder body = new StringBuilder();
        int blankLines = datasetRegionStart == lines.length ? lines.length - 1 : datasetRegionStart;
        for (int i = 0; i < blankLines; i++)
        {
            body.append('\n');
        }
        for (int i = datasetRegionStart; i < lines.length; i++)
        {
            body.append(lines[i]);
            if (i < lines.length - 1)
            {
                body.append('\n');
            }
        }

        List<OverlayDataTable> datasets = CdtLoader.parseAll(body.toString(), aSource);

        // Repeated dataset names would collide in the resolver — reject.
        Set<String> seen = new HashSet<>();
        for (OverlayDataTable t : datasets)
        {
            String n = t.getMetaData().getName();
            if (n == null || n.isBlank())
            {
                throw error(aSource, shebangIdx, "dataset is missing a name");
            }
            if (!seen.add(n.toUpperCase(Locale.ROOT)))
            {
                throw error(aSource, shebangIdx, "duplicate dataset name: " + n);
            }
        }

        // Domain must match at least one dataset (case-insensitive per §2.4).
        boolean domainMatches = false;
        for (OverlayDataTable t : datasets)
        {
            if (testDomain.equalsIgnoreCase(t.getMetaData().getName()))
            {
                domainMatches = true;
                break;
            }
        }
        if (!domainMatches)
        {
            throw error(aSource, shebangIdx,
                    "#test domain=" + testDomain + " does not match any dataset in the file");
        }

        // #reported-absent says the dataset is ABSENT: listing one the scenario supplies would make
        // the directive a silent no-op (the engine only silences a reading of a dataset that does
        // not resolve), so it is a load error. "Supplied" is the engine's presence fact, the one
        // ds_exists evaluates (OperatorRegistry.existsAsDataset): a split domain (LBCH + LBHE for
        // LB) or a split supplemental family (SUPPAE1 + SUPPAE2 for SUPPAE) is present too, and
        // AbsentDatasetSkip.decide never silences it.
        if (reportedAbsent != null)
        {
            EvaluationContext presence = null;
            for (String name : reportedAbsent)
            {
                if (seen.contains(name))
                {
                    throw error(aSource, reportedAbsentLine, "#reported-absent " + name
                            + ": the scenario supplies this dataset (the directive declares a "
                            + "dataset absent)");
                }
                if (presence == null)
                {
                    presence = EvaluationContext.builder()
                            .datasetResolver(ScenarioResolver.of(datasets)).build();
                }
                if (OperatorRegistry.existsAsDataset(presence, name))
                {
                    throw error(aSource, reportedAbsentLine,
                            "#reported-absent " + name
                                    + ": the scenario supplies this dataset as a split domain or "
                                    + "supplemental family (ds_exists(\"" + name
                                    + "\") is true, so the " + "engine never treats it as absent)");
                }
            }
        }

        // #absent (PLAN-feature-engine-absent-dataset-record D-AR-8): the scenario is judged on the
        // engine's absence record, so it must state the skip contract and the reason it pins — a
        // bare #absent with expect=noViolation would pass on zero findings, the evidence EG-C5
        // forbids — and it may not hold the dataset it declares absent.
        if (absent != null)
        {
            checkAbsent(absent, absentLine, testExpect, expectSkipReason, seen, aSource);
        }

        LibraryRef libraryRef = buildLibraryRef(libraryRefLines, aSource);
        checkTigLegsAgree(libraryRef, runProduct, libraryRefLines, aSource);

        // D2: a scenario tests either the inline synthetic provider or the real CDISC Library,
        // never a blend. Reject any mix of #library-ref with #library / #library-include.
        if (libraryRef != null && (!inlineLibrary.isEmpty() || !includes.isEmpty()))
        {
            throw error(aSource, libraryRefLines.get(0).lineIdx(),
                    "#library-ref cannot be combined with #library / #library-include");
        }

        MapBackedLibraryMetadataProvider library = buildLibrary(includes, inlineLibrary, aResolver,
                aSource, "#library");
        MapBackedLibraryMetadataProvider define = buildLibrary(defineIncludes, inlineDefine,
                aResolver, aSource, DEFINE_LABEL);

        // A scenario tests either the real parsed Define-XML sidecar or the synthetic map-backed
        // define double, never a blend (both would compete for the define-provider slot).
        if (defineXml != null && define != null)
        {
            throw error(aSource, defineXmlLine,
                    "#define-xml cannot be combined with #define / #define-include");
        }

        // Build + validate the location expectations now that the verdict (testExpect) is known.
        List<ExpectedViolation> expectedViolations = new ArrayList<>();
        for (LibLine line : expectAtLines)
        {
            expectedViolations.add(parseExpectAt(line.tokens(), aSource, line.lineIdx()));
        }
        boolean wantsLocation = !expectedViolations.isEmpty()
                || (expectCount != null && expectCount > 0);
        if (wantsLocation && testExpect != Verdict.VIOLATION)
        {
            throw error(aSource, shebangIdx,
                    "#expectViolationAt / #expectViolationCount>0 require expect=violation");
        }
        if (expectCount != null && expectCount == 0)
        {
            if (!expectedViolations.isEmpty())
            {
                throw error(aSource, expectCountLine,
                        "#expectViolationCount 0 forbids #expectViolationAt");
            }
            if (testExpect != Verdict.NO_VIOLATION)
            {
                throw error(aSource, expectCountLine,
                        "#expectViolationCount 0 requires expect=noViolation");
            }
        }
        if (expectCount != null && !expectedViolations.isEmpty()
                && expectCount != expectedViolations.size())
        {
            throw error(aSource, expectCountLine,
                    "#expectViolationCount " + expectCount + " disagrees with "
                            + expectedViolations.size() + " #expectViolationAt line(s)");
        }

        // R7: the error-message substring only means anything next to the verdict it qualifies.
        // On any other verdict it would be dead text that reads like an assertion — the author
        // believes the message is pinned and nothing checks it.
        if (expectErrorMessage != null && testExpect != Verdict.EXECUTION_ERROR)
        {
            throw error(aSource, expectErrorMessageLine,
                    "#expect-execution-error requires expect=executionError");
        }

        // review REV-A M2: the skip-reason substring qualifies a skip contract only
        if (expectSkipReason != null && testExpect != Verdict.SKIPPED)
        {
            throw error(aSource, expectSkipReasonLine,
                    "#expect-skip-reason requires expect=skipped");
        }

        // Run-level CT directives: an aborted run reaches no rule and writes no report, so the
        // verdict must honestly read "skipped" and no mismatch expectation can accompany it.
        if (!codetableLines.isEmpty() && libraryRef == null)
        {
            // G-350 (ENG-D26): the lines replace the store's codetable part; a hermetic #library
            // serves no codetables, so a line without #library-ref would be silently inert
            throw error(aSource, codetableLine,
                    "#codetable requires #library-ref (a hermetic #library serves no codetables)");
        }
        if (!codetableLines.isEmpty())
        {
            try
            {
                ScenarioCodetables.toPart(codetableLines);
            }
            catch (IllegalArgumentException ex)
            {
                throw error(aSource, codetableLine, "#codetable: " + ex.getMessage(), ex);
            }
        }
        if (expectAbort != null && testExpect != Verdict.SKIPPED)
        {
            throw error(aSource, expectAbortLine,
                    "#expect-abort requires expect=skipped (the run aborts before the rule runs)");
        }
        if (expectAbort != null && expectSkipReason != null)
        {
            throw error(aSource, expectSkipReasonLine,
                    "#expect-skip-reason cannot be combined with #expect-abort (an aborted run "
                            + "reaches no rule, so no rule's skip reason)");
        }
        if (expectAbort != null && expectCtMismatch != null)
        {
            throw error(aSource, expectCtMismatchLine,
                    "#expect-ct-mismatch cannot be combined with #expect-abort (an aborted run "
                            + "produces no report)");
        }

        return RuleTestScenario.builder().coreId(testCoreId).expect(testExpect).domain(testDomain)
                .note(note).datasets(datasets).source(aSource).library(library)
                .libraryRef(libraryRef).define(define).defineXml(defineXml)
                .dictionaries(dictionaries).runLevel(runLevel).expectViolationCount(expectCount)
                .expectedViolations(expectedViolations).ctPackages(ctPackages)
                .ctAvailable(ctAvailable).expectAbort(expectAbort)
                .expectCtMismatch(expectCtMismatch).expectErrorMessage(expectErrorMessage)
                .expectSkipReason(expectSkipReason).runProduct(runProduct).useCase(useCase)
                .collectedDates(collectedDates).codetables(codetableLines)
                .reportedAbsent(reportedAbsent == null ? List.of() : reportedAbsent)
                .absentDatasets(absent == null ? List.of() : absent).build();
    }


    /**
     * The {@code #absent} parse refusals (D-AR-8): {@code expect=skipped} and
     * {@code #expect-skip-reason} are required, and no name may be a dataset block of the file. ⚠
     * The texts are frozen at the plan's hand-over H-AR (the rule round's scenarios pin them).
     */
    private static void checkAbsent(List<String> aAbsent, int aLine, Verdict aExpect,
            @Nullable String aExpectSkipReason, Set<String> aDatasetNames, String aSource)
    {
        if (aExpect != Verdict.SKIPPED)
        {
            throw error(aSource, aLine,
                    "#absent requires expect=skipped (the rule never runs on"
                            + " a dataset its scope does not name; declared expect="
                            + aExpect.token() + ")");
        }
        if (aExpectSkipReason == null)
        {
            throw error(aSource, aLine, "#absent requires #expect-skip-reason (the text the"
                    + " engine's absence record must contain, e.g. #expect-skip-reason \"dataset "
                    + aAbsent.get(0) + " is not in the study\")");
        }
        for (String name : aAbsent)
        {
            if (aDatasetNames.contains(name))
            {
                throw error(aSource, aLine, "#absent " + name + ": the fixture holds " + name
                        + " (the directive declares the dataset absent from the study)");
            }
        }
    }


    /**
     * {@code #absent DS [DS ...]}: one or more dataset names, upper-cased, in file order. An empty
     * list and a name given twice are errors.
     */
    private static List<String> parseAbsentPayload(List<String> aTokens, String aSource,
            int aLineIdx)
    {
        if (aTokens.size() < 2)
        {
            throw error(aSource, aLineIdx,
                    "#absent expects one or more dataset names, e.g. '#absent EX'");
        }
        List<String> names = new ArrayList<>();
        for (String tok : aTokens.subList(1, aTokens.size()))
        {
            String name = tok.toUpperCase(Locale.ROOT);
            if (name.isBlank())
            {
                throw error(aSource, aLineIdx, "#absent: empty dataset name");
            }
            if (names.contains(name))
            {
                throw error(aSource, aLineIdx, "#absent: duplicate dataset " + name);
            }
            names.add(name);
        }
        return List.copyOf(names);
    }


    /**
     * {@code #reported-absent DS [DS ...]}: one or more dataset names, upper-cased (the engine's
     * coverage set and its candidates are upper case), in file order. An empty list and a name
     * given twice are errors.
     */
    private static List<String> parseReportedAbsentPayload(List<String> aTokens, String aSource,
            int aLineIdx)
    {
        if (aTokens.size() < 2)
        {
            throw error(aSource, aLineIdx,
                    "#reported-absent expects one or more dataset names, e.g. '#reported-absent TS'");
        }
        List<String> names = new ArrayList<>();
        for (String tok : aTokens.subList(1, aTokens.size()))
        {
            String name = tok.toUpperCase(Locale.ROOT);
            if (name.isBlank())
            {
                throw error(aSource, aLineIdx, "#reported-absent: empty dataset name");
            }
            if (names.contains(name))
            {
                throw error(aSource, aLineIdx, "#reported-absent: duplicate dataset " + name);
            }
            names.add(name);
        }
        return List.copyOf(names);
    }


    /**
     * Merge sidecars then inline {@code #library} directives into a single provider. Sidecars are
     * applied first (in appearance order) and inline directives override them per key (Decision
     * D2). Returns {@code null} when the scenario declares no library metadata at all.
     */
    private static @Nullable MapBackedLibraryMetadataProvider buildLibrary(
            List<IncludeRef> aIncludes, List<LibLine> aInline, @Nullable IncludeResolver aResolver,
            String aSource, String aLabel)
    {
        if (aIncludes.isEmpty() && aInline.isEmpty())
        {
            return null;
        }
        MapBackedLibraryMetadataProvider.Builder builder = MapBackedLibraryMetadataProvider
                .builder();
        for (IncludeRef inc : aIncludes)
        {
            if (aResolver == null)
            {
                throw error(aSource, inc.lineIdx(),
                        aLabel + "-include requires loading from a file or classpath resource");
            }
            try (InputStream in = aResolver.open(inc.path()))
            {
                if (in == null)
                {
                    throw error(aSource, inc.lineIdx(),
                            aLabel + "-include: sidecar not found: " + inc.path());
                }
                LibraryYaml.merge(builder, in, aSource + " -> " + inc.path());
            }
            catch (IOException e)
            {
                throw new RuleTestCdtException(
                        aSource + ":" + (inc.lineIdx() + 1) + ": " + aLabel
                                + "-include: cannot read '" + inc.path() + "': " + e.getMessage(),
                        e);
            }
        }
        for (LibLine line : aInline)
        {
            parseLibraryPayload(builder, line.tokens(), aSource, line.lineIdx(), aLabel);
        }
        checkSynonymTerms(builder, aInline, aSource, aLabel);
        return builder.build();
    }


    /**
     * Every {@code codelist-term-synonyms} line names a codelist the merged declarations give
     * {@code codelist-terms}, and a term among them. The provider materialises a codelist's entries
     * from its {@code codelist-terms} list, so a synonym of any other term would be accepted and
     * then served by nothing — the scenario would SKIP for a reason its text does not show. Checked
     * after every line (and sidecar) is applied, so the order of the lines does not matter.
     */
    private static void checkSynonymTerms(MapBackedLibraryMetadataProvider.Builder aBuilder,
            List<LibLine> aInline, String aSource, String aLabel)
    {
        for (LibLine line : aInline)
        {
            List<String> tokens = line.tokens();
            if (tokens.size() < 4 || !CODELIST_TERM_SYNONYMS.equals(tokens.get(1)))
            {
                continue;
            }
            String codelist = tokens.get(2);
            String term = tokens.get(3);
            List<String> terms = aBuilder.declaredCodelistTerms(codelist);
            if (terms == null)
            {
                throw error(aSource, line.lineIdx(),
                        aLabel + " " + CODELIST_TERM_SYNONYMS + ": unknown codelist '" + codelist
                                + "' (declare its terms with '" + aLabel + " codelist-terms "
                                + codelist + " ...')");
            }
            if (!terms.contains(term))
            {
                throw error(aSource, line.lineIdx(), aLabel + " " + CODELIST_TERM_SYNONYMS + ": '"
                        + term + "' is not a term of codelist '" + codelist + "' " + terms);
            }
        }
    }


    /**
     * Build a {@link LibraryRef} from one or more buffered {@code #library-ref} directive lines.
     * Scalar keys ({@code standard}, {@code version}, {@code substandard}, {@code companion})
     * overwrite across lines; {@code ct=} and {@code product=} accumulate. {@code standard} and
     * {@code version} are required; {@code companion} takes {@code none} only (the opt-out of the
     * host's declared companion product, {@code PLAN-corej-engine-followups-0e} D11);
     * {@code product=} names an extra ADaM metadata product, canonicalised by
     * {@link #canonicalProduct} and checked after the loop ({@code standard=} may come on a later
     * line): only on an ADaM ref, never the primary, never twice
     * ({@code PLAN-feature-cdt-multi-product-library-ref} MP-Q1/Q4, T1/T2). Returns {@code null}
     * when no {@code #library-ref} line was seen.
     *
     * <pre>{@code
     * #library-ref standard=adamig version=1-3
     * #library-ref standard=adamig version=1-3 companion=none
     * #library-ref standard=adamig version=1-1 product=adam/adam-adae-1-0
     * #library-ref standard=sdtmig version=3-4 ct=sdtmct-2024-09-27
     * #library-ref standard=tig version=1-0 substandard=send ct=sendct-2024-09-27
     * }</pre>
     *
     * <p>
     * {@code substandard=} is the TIG leg ({@code PLAN-engine-tig-standard-runs} TX-D9): required
     * on a {@code standard=tig} ref and one of {@code sdtm}, {@code send}, {@code cdash},
     * {@code adam}; a parse error on any other standard (it would be silently inert there).
     * </p>
     */
    private static @Nullable LibraryRef buildLibraryRef(List<LibLine> aLines, String aSource)
    {
        if (aLines.isEmpty())
        {
            return null;
        }
        var builder = LibraryRef.builder();
        String standard = null;
        String version = null;
        String substandard = null;
        String companion = null;
        List<String> products = new ArrayList<>();
        List<Integer> productLines = new ArrayList<>();
        for (LibLine line : aLines)
        {
            List<String> tokens = line.tokens();
            for (int i = 1; i < tokens.size(); i++)
            {
                String tok = tokens.get(i);
                int eq = tok.indexOf('=');
                if (eq < 0)
                {
                    throw error(aSource, line.lineIdx(),
                            "#library-ref: expected key=value, got '" + tok + "'");
                }
                String k = tok.substring(0, eq);
                String v = tok.substring(eq + 1);
                switch (k)
                {
                case "standard" -> standard = v;
                case "version" -> version = v;
                case "ct" -> builder.ctPackage(v);
                case "product" ->
                {
                    products.add(canonicalProduct(v, aSource, line.lineIdx()));
                    productLines.add(line.lineIdx());
                }
                case "substandard" -> substandard = v;
                case "companion" ->
                {
                    if (!LibraryRef.COMPANION_NONE.equals(v))
                    {
                        throw error(aSource, line.lineIdx(), "#library-ref: companion='" + v
                                + "' is not supported — the only value is companion=none (the"
                                + " opt-out of the host's declared companion product); the"
                                + " companion itself comes from the packaging"
                                + " (package-standards.json), never from the scenario");
                    }
                    companion = v;
                }
                default -> throw error(aSource, line.lineIdx(), "#library-ref: unknown key '" + k
                        + "' (expected standard, version, ct, product, substandard, companion)");
                }
            }
        }
        int firstLine = aLines.get(0).lineIdx();
        if (standard == null || standard.isBlank())
        {
            throw error(aSource, firstLine, "#library-ref: missing required standard=");
        }
        if (version == null || version.isBlank())
        {
            throw error(aSource, firstLine, "#library-ref: missing required version=");
        }
        substandard = checkSubstandard(standard, substandard, aSource, firstLine);
        checkProducts(standard, version, substandard, products, productLines, aSource);
        return builder.standard(standard).version(version).products(products)
                .substandard(substandard).companion(companion).build();
    }


    /**
     * T1 of {@code PLAN-feature-cdt-multi-product-library-ref}: a {@code product=} value in its
     * canonical form, without a store — lower-cased, a leading {@code standards/} stripped, and a
     * bare id (no {@code /}) read as {@code adam/<id>} only when it starts with {@code adam} (every
     * plain ADaM-family product lives at {@code standards/adam/<id>}; the only other ADaM-family
     * shape, {@code tig/<v>/adam}, contains a {@code /}). Anything that is not then an ADaM-family
     * key is a parse error naming the line (MP-Q4 (a): a silently skipped key would test less than
     * the scenario says).
     */
    private static String canonicalProduct(String aValue, String aSource, int aLineIdx)
    {
        String key = aValue.toLowerCase(Locale.ROOT);
        if (key.startsWith("standards/"))
        {
            key = key.substring("standards/".length());
        }
        if (key.indexOf('/') < 0)
        {
            if (!key.startsWith("adam"))
            {
                throw error(aSource, aLineIdx,
                        "#library-ref: product=" + aValue
                                + " is not an ADaM metadata product — a bare id must name one"
                                + " (adamig-…, adam-…); write adam/<id>, or tig/<v>/adam");
            }
            key = "adam/" + key;
        }
        if (!net.cumba.cdisc.metadata.store.MetadataProductKeys.isAdamFamily("standards/" + key))
        {
            throw error(aSource, aLineIdx, "#library-ref: product=" + aValue
                    + " is not an ADaM-family metadata product (adam/<id> or tig/<v>/adam) — an"
                    + " extra product only extends an ADaM ref");
        }
        // a plain ADaM product id names a product (adamig-…, adam-adae-…); adamct-… is a CT
        // package, which would otherwise pass as adam/adamct-… and skip the scenario silently
        if (key.startsWith("adam/") && !net.cumba.cdisc.metadata.store.MetadataProductKeys
                .isAdamProductId(key.substring("adam/".length())))
        {
            throw error(aSource, aLineIdx, "#library-ref: product=" + aValue
                    + " names no ADaM product — an id starts with adamig-, adam-adae-, adam-md-,"
                    + " adam-nca-, adam-occds-, adam-tte- or adam-poppk-; a CT package goes in ct=");
        }
        return key;
    }


    /**
     * T2 of {@code PLAN-feature-cdt-multi-product-library-ref}: the {@code product=} checks that
     * need {@code standard=} / {@code version=}, which may come on a later line — each a parse
     * error naming the product's line: an extra on a non-ADaM ref, the primary product itself, a
     * key given twice ({@code DeclaredAdamProducts} would silently skip or dedupe each).
     */
    private static void checkProducts(String aStandard, String aVersion,
            @Nullable String aSubstandard, List<String> aProducts, List<Integer> aLines,
            String aSource)
    {
        // a TIG ADaM-leg ref (substandard=adam) is an ADaM ref: its primary is the leg's product
        // (PLAN-engine-tig-standard-runs X-41)
        String family = TigLegs.isTig(aStandard)
                ? Objects.requireNonNullElse(TigLegs.familyOfLeg(aSubstandard), "")
                : aStandard.toLowerCase(Locale.ROOT);
        String primary = net.cumba.cdisc.metadata.store.MetadataProductKeys.standardsKey(aStandard,
                TigLegs.isTig(aStandard) ? TigLegs.legQualified(aVersion, aSubstandard) : aVersion)
                .toLowerCase(Locale.ROOT);
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < aProducts.size(); i++)
        {
            String product = aProducts.get(i);
            int line = aLines.get(i);
            if (!family.startsWith("adam"))
            {
                throw error(aSource, line,
                        "#library-ref: product=" + product + " needs an ADaM" + " ref — standard="
                                + aStandard + " is not ADaM, and an SDTM/SEND ref"
                                + " resolves one IG only");
            }
            if (("standards/" + product).equals(primary))
            {
                throw error(aSource, line,
                        "#library-ref: product=" + product + " is the primary"
                                + " product (standard=" + aStandard + " version=" + aVersion
                                + ") — name only the extra products");
            }
            if (!seen.add(product))
            {
                throw error(aSource, line, "#library-ref: product=" + product + " is given twice");
            }
        }
    }


    private static String parseIncludePayload(List<String> aTokens, String aSource, int aLineIdx)
    {
        if (aTokens.size() != 2)
        {
            throw error(aSource, aLineIdx, "#" + aTokens.get(0) + ": expected exactly one path "
                    + "(got " + (aTokens.size() - 1) + ")");
        }
        return aTokens.get(1);
    }


    /**
     * Load a scenario from a file path. Strict entry point. {@code #library-include} /
     * {@code #define-include} sidecars resolve <b>beside the scenario</b>: the resolver is
     * {@link SidecarResolver} confined to {@code aPath}'s own directory, so {@code ..}, an absolute
     * path and a link are refused (pack-2 review 8a-B M2 — the default used to be an unconfined
     * {@code base.resolve(rel)}). Every corpus sidecar sits beside its scenario; a caller whose
     * sidecars live elsewhere in a tree passes that tree's resolver to
     * {@link #load(Path, SidecarResolver)}.
     */
    public static RuleTestScenario load(Path aPath) throws IOException
    {
        Path base = aPath.toAbsolutePath().getParent();
        if (base == null)
        {
            throw new IOException("scenario file has no parent directory: " + aPath);
        }
        return load(aPath, SidecarResolver.rootedAt(base));
    }


    /**
     * Load a scenario from a file path, its includes resolved through {@code aSidecars}.
     *
     * @param aPath
     *            the scenario file
     * @param aSidecars
     *            the confined resolver its sidecars resolve through
     * @return the scenario
     * @throws IOException
     *             when the file cannot be read
     */
    public static RuleTestScenario load(Path aPath, SidecarResolver aSidecars) throws IOException
    {
        String content = Files.readString(aPath, StandardCharsets.UTF_8);
        return parse(content, aPath.toString(), aSidecars.includeResolver(aPath));
    }


    /**
     * Write the scenario to {@code aPath}, overwriting any existing content.
     */
    public static void write(RuleTestScenario aScenario, Path aPath) throws IOException
    {
        try (Writer w = Files.newBufferedWriter(aPath, StandardCharsets.UTF_8, WRITE, CREATE,
                TRUNCATE_EXISTING))
        {
            writeTo(aScenario, w);
        }
    }


    /**
     * Serialise the scenario to a string in extended-CDT format.
     */
    public static String toString(RuleTestScenario aScenario)
    {
        StringWriter sw = new StringWriter();
        try
        {
            writeTo(aScenario, sw);
        }
        catch (IOException e)
        {
            // StringWriter never throws.
            throw new IllegalStateException(e);
        }
        return sw.toString();
    }

    // ---- Writer internals ----------------------------------------------------------


    private static void writeTo(RuleTestScenario aScenario, Writer aOut) throws IOException
    {
        aOut.write(SHEBANG);
        aOut.write('\n');

        aOut.write("#test ");
        aOut.write(aScenario.getCoreId());
        aOut.write(" expect=");
        aOut.write(aScenario.getExpect().token());
        aOut.write(" domain=");
        aOut.write(quoteIfNeeded(aScenario.getDomain()));
        aOut.write('\n');

        String note = aScenario.getNote();
        if (note != null && !note.isBlank())
        {
            aOut.write("#note ");
            aOut.write(quoteIfNeeded(note));
            aOut.write('\n');
        }

        Integer count = aScenario.getExpectViolationCount();
        if (count != null)
        {
            aOut.write("#expectViolationCount ");
            aOut.write(Integer.toString(count));
            aOut.write('\n');
        }
        for (ExpectedViolation ev : sortExpectations(aScenario.getExpectedViolations()))
        {
            aOut.write("#expectViolationAt");
            if (ev.getRow() != null)
            {
                aOut.write(" row=");
                aOut.write(Integer.toString(ev.getRow()));
            }
            // Plan C: `severity=` is a RESERVED key, not a column constraint, so it has to be
            // emitted explicitly — the constraint loop below cannot carry it. Without this the
            // writer silently drops a pin the parser accepted, and a parse -> write round-trip
            // loses it (the since-deleted ScenarioTrimmer was the round-trip that first showed it).
            if (ev.getSeverity() != null)
            {
                aOut.write(" severity=");
                aOut.write(ev.getSeverity().getJsonValue());
            }
            // nameOnly= is reserved too (PLAN-finding-values-record-level-only): emitted here, in
            // file order, for the same reason severity= is — the constraint loop cannot carry it.
            for (String name : ev.getNameOnly())
            {
                aOut.write(" nameOnly=");
                aOut.write(quoteIfNeeded(name));
            }
            // TreeMap for a stable key order so back-filled / regenerated files diff cleanly.
            for (var e : new java.util.TreeMap<>(ev.getConstraints()).entrySet())
            {
                aOut.write(' ');
                aOut.write(quoteIfNeeded(e.getKey()));
                aOut.write('=');
                aOut.write(quoteIfNeeded(e.getValue()));
            }
            aOut.write('\n');
        }

        // #library-ref and inline #library are mutually exclusive (enforced at parse time), so emit
        // whichever the scenario carries.
        LibraryRef ref = aScenario.getLibraryRef();
        if (ref != null)
        {
            writeLibraryRef(aOut, ref);
            for (ScenarioCodetables.Line line : aScenario.getCodetables())
            {
                aOut.write(ScenarioCodetables.spell(line));
                aOut.write('\n');
            }
        }
        else
        {
            MapBackedLibraryMetadataProvider lib = aScenario.getLibrary();
            if (lib != null)
            {
                writeLibrary(aOut, lib);
            }
        }

        String defineXml = aScenario.getDefineXml();
        if (defineXml != null)
        {
            aOut.write("#define-xml ");
            aOut.write(quoteIfNeeded(defineXml));
            aOut.write('\n');
        }

        String dictionaries = aScenario.getDictionaries();
        if (dictionaries != null)
        {
            aOut.write("#dictionaries ");
            aOut.write(dictionaries);
            aOut.write('\n');
        }

        Severity runLevel = aScenario.getRunLevel();
        if (runLevel != null)
        {
            aOut.write("#runLevel ");
            aOut.write(runLevel.getJsonValue());
            aOut.write('\n');
        }

        List<String> ctPackages = aScenario.getCtPackages();
        if (ctPackages != null)
        {
            aOut.write("#ct-packages");
            for (String id : ctPackages)
            {
                aOut.write(' ');
                aOut.write(quoteIfNeeded(id));
            }
            aOut.write('\n');
        }
        List<String> ctAvailable = aScenario.getCtAvailable();
        if (ctAvailable != null)
        {
            aOut.write("#ct-available");
            if (ctAvailable.isEmpty())
            {
                aOut.write(" none");
            }
            for (String id : ctAvailable)
            {
                aOut.write(' ');
                aOut.write(quoteIfNeeded(id));
            }
            aOut.write('\n');
        }
        String expectAbort = aScenario.getExpectAbort();
        if (expectAbort != null)
        {
            aOut.write("#expect-abort ");
            aOut.write(quoteIfNeeded(expectAbort));
            aOut.write('\n');
        }
        String expectErrorMessage = aScenario.getExpectErrorMessage();
        if (expectErrorMessage != null)
        {
            aOut.write("#expect-execution-error ");
            aOut.write(quoteIfNeeded(expectErrorMessage));
            aOut.write('\n');
        }
        String expectSkipReason = aScenario.getExpectSkipReason();
        if (expectSkipReason != null)
        {
            aOut.write("#expect-skip-reason ");
            aOut.write(quoteIfNeeded(expectSkipReason));
            aOut.write('\n');
        }
        String expectCtMismatch = aScenario.getExpectCtMismatch();
        if (expectCtMismatch != null)
        {
            aOut.write("#expect-ct-mismatch ");
            aOut.write(quoteIfNeeded(expectCtMismatch));
            aOut.write('\n');
        }
        String runProduct = aScenario.getRunProduct();
        if (runProduct != null)
        {
            aOut.write("#run-product ");
            aOut.write(runProduct);
            aOut.write('\n');
        }
        String useCase = aScenario.getUseCase();
        if (useCase != null)
        {
            aOut.write("#use-case ");
            aOut.write(useCase);
            aOut.write('\n');
        }
        net.cumba.corej.core.expr.eval.CollectedDateTokens collectedDates = aScenario
                .getCollectedDates();
        if (collectedDates != null)
        {
            aOut.write(collectedDatesDirective(collectedDates));
            aOut.write('\n');
        }
        List<String> reportedAbsent = aScenario.getReportedAbsent();
        if (!reportedAbsent.isEmpty())
        {
            aOut.write("#reported-absent");
            for (String name : reportedAbsent)
            {
                aOut.write(' ');
                aOut.write(quoteIfNeeded(name));
            }
            aOut.write('\n');
        }
        List<String> absent = aScenario.getAbsentDatasets();
        if (!absent.isEmpty())
        {
            aOut.write("#absent");
            for (String name : absent)
            {
                aOut.write(' ');
                aOut.write(quoteIfNeeded(name));
            }
            aOut.write('\n');
        }

        boolean first = true;
        for (IDataTable t : aScenario.getDatasets())
        {
            if (!first)
            {
                aOut.write('\n');
            }
            first = false;
            net.cumba.datatable.provider.cdt.CdtWriter.writeDataset(t, null, null, null, aOut);
        }
    }


    /**
     * Order expectations deterministically — by row (rowless entries first), then by the
     * canonicalised constraint map — so back-filled / regenerated files produce stable diffs.
     */
    private static List<ExpectedViolation> sortExpectations(List<ExpectedViolation> aList)
    {
        List<ExpectedViolation> sorted = new ArrayList<>(aList);
        sorted.sort(java.util.Comparator
                .comparingInt((ExpectedViolation e) -> e.getRow() == null ? -1 : e.getRow())
                .thenComparing(e -> new java.util.TreeMap<>(e.getConstraints()).toString())
                .thenComparing(e -> e.getSeverity() == null ? "" : e.getSeverity().name())
                .thenComparing(e -> e.getNameOnly().toString()));
        return sorted;
    }


    /**
     * Emit a {@link LibraryRef} as a single {@code #library-ref} directive line. Mirrors the shape
     * accepted by {@link #buildLibraryRef(List, String)} so the scenario round-trips.
     */
    private static void writeLibraryRef(Writer aOut, LibraryRef aRef) throws IOException
    {
        aOut.write("#library-ref standard=");
        aOut.write(quoteIfNeeded(aRef.getStandard()));
        aOut.write(" version=");
        aOut.write(quoteIfNeeded(aRef.getVersion()));
        for (String ct : aRef.getCtPackages())
        {
            aOut.write(" ct=");
            aOut.write(quoteIfNeeded(ct));
        }
        for (String product : aRef.getProducts())
        {
            aOut.write(" product=");
            aOut.write(quoteIfNeeded(product));
        }
        writeOptional(aOut, "substandard", aRef.getSubstandard());
        writeOptional(aOut, "companion", aRef.getCompanion());
        aOut.write('\n');
    }


    /** Emit a {@code key=value} pair when the value is non-null; a no-op otherwise. */
    private static void writeOptional(Writer aOut, String aKey, @Nullable String aValue)
        throws IOException
    {
        if (aValue != null)
        {
            aOut.write(' ');
            aOut.write(aKey);
            aOut.write('=');
            aOut.write(quoteIfNeeded(aValue));
        }
    }


    /**
     * Emit the {@link MapBackedLibraryMetadataProvider} state as a series of
     * {@code #library <kind>} directive lines. Mirrors the shape accepted by
     * {@link #parseLibraryPayload(MapBackedLibraryMetadataProvider.Builder, List, String, int, String)}.
     */
    private static void writeLibrary(Writer aOut, MapBackedLibraryMetadataProvider aLib)
        throws IOException
    {
        // Always emit the scalar standard/version line so an otherwise-empty library (used
        // to signal "run rule with empty library metadata") still round-trips as non-null.
        aOut.write("#library");
        String standard = aLib.getStandard();
        if (standard != null)
        {
            aOut.write(" standard=");
            aOut.write(quoteIfNeeded(standard));
        }
        String version = aLib.getVersion();
        if (version != null)
        {
            aOut.write(" version=");
            aOut.write(quoteIfNeeded(version));
        }
        aOut.write('\n');
        writeStringListMap(aOut, "required-variables", aLib.getRequiredVariablesMap());
        writeStringListMap(aOut, "expected-variables", aLib.getExpectedVariablesMap());
        writeStringListMap(aOut, "column-order", aLib.getColumnOrderMap());
        writeStringListMap(aOut, "model-column-order", aLib.getModelColumnOrderMap());
        if (!aLib.getCustomDomainsSet().isEmpty())
        {
            aOut.write("#library custom-domain");
            for (String d : aLib.getCustomDomainsSet())
            {
                aOut.write(' ');
                aOut.write(quoteIfNeeded(d));
            }
            aOut.write('\n');
        }
        writeStringListMap(aOut, "codelist-terms", aLib.getCodelistTermsMap());
        for (var e : new java.util.TreeMap<>(aLib.getCodelistExtensibleMap()).entrySet())
        {
            aOut.write("#library codelist-extensible ");
            aOut.write(quoteIfNeeded(e.getKey()));
            aOut.write(' ');
            aOut.write(Boolean.TRUE.equals(e.getValue()) ? "true" : "false");
            aOut.write('\n');
        }
        for (var e : new java.util.TreeMap<>(aLib.getCodelistTermMappingsMap()).entrySet())
        {
            aOut.write("#library codelist-term-mappings ");
            aOut.write(quoteIfNeeded(e.getKey()));
            writeKeyValues(aOut, e.getValue());
            aOut.write('\n');
        }
        for (var e : new java.util.TreeMap<>(aLib.getCodelistTermCcodesMap()).entrySet())
        {
            aOut.write("#library codelist-term-ccodes ");
            aOut.write(quoteIfNeeded(e.getKey()));
            writeKeyValues(aOut, e.getValue());
            aOut.write('\n');
        }
        for (var cl : new java.util.TreeMap<>(aLib.getCodelistTermSynonymsMap()).entrySet())
        {
            for (var term : new java.util.TreeMap<>(cl.getValue()).entrySet())
            {
                aOut.write("#library " + CODELIST_TERM_SYNONYMS + " ");
                aOut.write(quoteIfNeeded(cl.getKey()));
                aOut.write(' ');
                aOut.write(quoteIfNeeded(term.getKey()));
                for (String synonym : term.getValue())
                {
                    aOut.write(' ');
                    aOut.write(quoteIfNeeded(synonym));
                }
                aOut.write('\n');
            }
        }
        for (var e : new java.util.TreeMap<>(aLib.getCodelistMetaMap()).entrySet())
        {
            aOut.write("#library codelist-meta ");
            aOut.write(quoteIfNeeded(e.getKey()));
            writeKeyValues(aOut, e.getValue());
            aOut.write('\n');
        }
        writeVarListMap(aOut, "domain-variables", aLib.getDomainVariablesMap());
        writeVarListMap(aOut, "model-variables", aLib.getModelVariablesMap());
        writeVarListMap(aOut, "model-class-variables", aLib.getModelClassVariablesMap());
        for (var e : new java.util.TreeMap<>(aLib.getModelQualifierLabelsMap()).entrySet())
        {
            aOut.write("#library " + MODEL_QUALIFIER_LABEL + " ");
            aOut.write(quoteIfNeeded(e.getKey()));
            aOut.write(' ');
            aOut.write(quoteIfNeeded(e.getValue()));
            aOut.write('\n');
        }
        for (var de : new java.util.TreeMap<>(aLib.getVariableMetadataMap()).entrySet())
        {
            for (var ve : new java.util.TreeMap<>(de.getValue()).entrySet())
            {
                aOut.write("#library variable-metadata ");
                aOut.write(quoteIfNeeded(de.getKey()));
                aOut.write(' ');
                aOut.write(quoteIfNeeded(ve.getKey()));
                writeKeyValues(aOut, ve.getValue());
                aOut.write('\n');
            }
        }
        for (var de : new java.util.TreeMap<>(aLib.getCodelistCodesMap()).entrySet())
        {
            for (var ve : new java.util.TreeMap<>(de.getValue()).entrySet())
            {
                aOut.write("#library codelist-codes ");
                aOut.write(quoteIfNeeded(de.getKey()));
                aOut.write(' ');
                aOut.write(quoteIfNeeded(ve.getKey()));
                writeKeyValues(aOut, ve.getValue());
                aOut.write('\n');
            }
        }
        for (var e : new java.util.TreeMap<>(aLib.getDatasetMetadataMap()).entrySet())
        {
            Map<String, String> md = e.getValue();
            String cls = md.get("className");
            if (cls != null && md.size() == 1)
            {
                aOut.write("#library dataset-class ");
                aOut.write(quoteIfNeeded(e.getKey()));
                aOut.write(' ');
                aOut.write(quoteIfNeeded(cls));
                aOut.write('\n');
            }
            else if (!md.isEmpty())
            {
                aOut.write("#library dataset-metadata ");
                aOut.write(quoteIfNeeded(e.getKey()));
                writeKeyValues(aOut, md);
                aOut.write('\n');
            }
        }
        for (var pkg : aLib.getCodelistAttributesMap().entrySet())
        {
            for (var attribute : pkg.getValue().entrySet())
            {
                aOut.write("#library codelist-attributes ");
                aOut.write(quoteIfNeeded(pkg.getKey()));
                aOut.write(' ');
                aOut.write(quoteIfNeeded(attribute.getKey()));
                for (String value : attribute.getValue())
                {
                    aOut.write(' ');
                    aOut.write(quoteIfNeeded(value));
                }
                aOut.write('\n');
            }
        }
        if (!aLib.getPublishedCtPackagesList().isEmpty())
        {
            aOut.write("#library published-ct-packages");
            for (String p : aLib.getPublishedCtPackagesList())
            {
                aOut.write(' ');
                aOut.write(quoteIfNeeded(p));
            }
            aOut.write('\n');
        }
        // Fix #147. Written whenever the list is NON-NULL, including when it is EMPTY: for
        // `known_domain_only` expansion, "declared as empty" (the library attests no domains) and
        // "not declared" (undecidable, skip with a reason) are different states, and a round-trip
        // that collapsed the first into the second would silently change a scenario's verdict.
        List<String> standardDomains = aLib.getStandardDatasetNames();
        if (standardDomains != null)
        {
            aOut.write("#library standard-domains");
            for (String d : standardDomains)
            {
                aOut.write(' ');
                aOut.write(quoteIfNeeded(d));
            }
            aOut.write('\n');
        }
        // W4 (PLAN-list-functions D-W4-15): the same null-vs-empty discipline for the standard
        // variable names behind variable_names().
        List<String> standardVariables = aLib.getStandardVariableNames();
        if (standardVariables != null)
        {
            aOut.write("#library standard-variable-names");
            for (String v : standardVariables)
            {
                aOut.write(' ');
                aOut.write(quoteIfNeeded(v));
            }
            aOut.write('\n');
        }
    }


    private static void writeStringListMap(Writer aOut, String aKind,
            Map<String, List<String>> aMap)
        throws IOException
    {
        for (var e : aMap.entrySet())
        {
            aOut.write("#library ");
            aOut.write(aKind);
            aOut.write(' ');
            aOut.write(quoteIfNeeded(e.getKey()));
            for (String v : e.getValue())
            {
                aOut.write(' ');
                aOut.write(quoteIfNeeded(v));
            }
            aOut.write('\n');
        }
    }


    /**
     * Emit a {@code key=value} map as space-prefixed tokens, entries sorted by key for a stable
     * round-trip. Keys are simple identifiers (written verbatim); values are quoted when needed.
     */
    private static void writeKeyValues(Writer aOut, Map<String, String> aMap) throws IOException
    {
        for (var kv : new java.util.TreeMap<>(aMap).entrySet())
        {
            aOut.write(' ');
            // Quote the key too so a key with whitespace/quotes survives the round-trip. Keys
            // containing '=' cannot round-trip (parseKeyValues splits on the first '='); the YAML
            // loader rejects those, and inline directives can never produce one.
            aOut.write(quoteIfNeeded(kv.getKey()));
            aOut.write('=');
            aOut.write(quoteIfNeeded(kv.getValue()));
        }
    }


    private static void writeVarListMap(Writer aOut, String aKind,
            Map<String, List<Map<String, String>>> aMap)
        throws IOException
    {
        for (var e : aMap.entrySet())
        {
            aOut.write("#library ");
            aOut.write(aKind);
            aOut.write(' ');
            aOut.write(quoteIfNeeded(e.getKey()));
            for (Map<String, String> v : e.getValue())
            {
                aOut.write(' ');
                String name = v.getOrDefault("name", "");
                String role = v.getOrDefault("role", "");
                aOut.write(quoteIfNeeded(name + ":" + role));
            }
            aOut.write('\n');
        }
    }


    /**
     * Same semantics as {@code CdtWriter.quoteIfNeeded}, duplicated here so the writer stays
     * decoupled from the CDT provider. Any value containing whitespace, {@code =}, {@code "},
     * {@code '}, or that is empty, is wrapped in double quotes and backslash-escaped.
     */
    private static String quoteIfNeeded(String aValue)
    {
        if (aValue.isEmpty())
        {
            return "\"\"";
        }
        boolean needQuote = false;
        for (int i = 0; i < aValue.length(); i++)
        {
            char ch = aValue.charAt(i);
            if (Character.isWhitespace(ch) || ch == '=' || ch == '"' || ch == '\'')
            {
                needQuote = true;
                break;
            }
        }
        if (!needQuote)
        {
            return aValue;
        }
        String esc = aValue.replace("\\", "\\\\").replace("\"", "\\\"");
        return "\"" + esc + "\"";
    }

    // ---- Directive parsing ---------------------------------------------------------


    private static TestPayload parseTestPayload(List<String> aTokens, String aSource, int aLineIdx)
    {
        String coreId = null;
        Verdict expect = null;
        String domain = null;
        for (int i = 1; i < aTokens.size(); i++)
        {
            String tok = aTokens.get(i);
            int eq = tok.indexOf('=');
            if (eq < 0)
            {
                if (coreId != null)
                {
                    throw error(aSource, aLineIdx,
                            "#test: unexpected positional token after coreId: " + tok);
                }
                coreId = tok;
                continue;
            }
            String key = tok.substring(0, eq);
            String value = tok.substring(eq + 1);
            switch (key)
            {
            case "expect" ->
            {
                expect = Verdict.parse(value);
                if (expect == null)
                {
                    throw error(aSource, aLineIdx,
                            "#test: invalid expect=" + value
                                    + " (expected 'violation', 'noViolation', 'skipped' or"
                                    + " 'executionError')");
                }
            }
            case "domain" ->
            {
                if (value.isEmpty())
                {
                    throw error(aSource, aLineIdx, "#test: empty domain=");
                }
                domain = value;
            }
            default -> throw error(aSource, aLineIdx,
                    "#test: unknown key '" + key + "' (expected 'expect' or 'domain')");
            }
        }
        if (coreId == null)
        {
            throw error(aSource, aLineIdx, "#test: missing coreId (first positional token)");
        }
        if (expect == null)
        {
            throw error(aSource, aLineIdx, "#test: missing required expect=");
        }
        if (domain == null)
        {
            throw error(aSource, aLineIdx, "#test: missing required domain=");
        }
        return new TestPayload(coreId, expect, domain);
    }


    /** Parse a {@code #expectViolationCount <N>} payload into a non-negative integer. */
    private static int parseExpectCount(List<String> aTokens, String aSource, int aLineIdx)
    {
        if (aTokens.size() != 2)
        {
            throw error(aSource, aLineIdx, "#expectViolationCount: expected a single integer");
        }
        try
        {
            int n = Integer.parseInt(aTokens.get(1));
            if (n < 0)
            {
                throw new NumberFormatException();
            }
            return n;
        }
        catch (NumberFormatException _)
        {
            throw error(aSource, aLineIdx,
                    "#expectViolationCount: not a non-negative integer: " + aTokens.get(1));
        }
    }


    /**
     * Parse a {@code #expectViolationAt [row=N] [severity=LEVEL] [nameOnly=COL ...] [COL=value
     * ...]} directive into one {@link ExpectedViolation}.
     *
     * <p>
     * <b>Three</b> reserved keys: {@code row} becomes {@link ExpectedViolation#getRow()},
     * {@code severity} becomes {@link ExpectedViolation#getSeverity()}, and the repeatable
     * {@code nameOnly} collects into {@link ExpectedViolation#nameOnly} — the columns the violation
     * lists by name without a value ({@code PLAN-finding-values-record-level-only} V8 (b)). Every
     * other {@code key=value} token is a column constraint.
     * </p>
     *
     * <p>
     * ⛔⛔ {@code severity} <b>must</b> be reserved here. Left unreserved it falls through to
     * {@code constraints.put}, and {@code #expectViolationAt severity=ERROR} then silently declares
     * a constraint on a column named {@code severity} — matching nothing on most fixtures, and
     * matching the wrong thing on any fixture that has such a column. A test that only asserts the
     * parsed level would pass while the key <em>also</em> sat in {@code constraints}, so
     * {@code RuleTestCdtSeverityKeyTest} asserts {@code constraints.isEmpty()} explicitly.
     * </p>
     */
    private static ExpectedViolation parseExpectAt(List<String> aTokens, String aSource,
            int aLineIdx)
    {
        Integer row = null;
        Severity severity = null;
        Map<String, String> constraints = new java.util.LinkedHashMap<>();
        List<String> nameOnly = new ArrayList<>();
        for (int i = 1; i < aTokens.size(); i++)
        {
            String tok = aTokens.get(i);
            int eq = tok.indexOf('=');
            // F-corej-L3-05: eq == 0 means an EMPTY key ("=value") — a constraint on the empty
            // column name matches nothing and fails the scenario without naming the typo.
            if (eq <= 0)
            {
                throw error(aSource, aLineIdx,
                        "#expectViolationAt: expected key=value, got '" + tok + "'");
            }
            String key = tok.substring(0, eq);
            String value = tok.substring(eq + 1);
            if (key.equals("row"))
            {
                if (row != null)
                {
                    throw error(aSource, aLineIdx, "#expectViolationAt: duplicate row=");
                }
                row = parseRow(value, aSource, aLineIdx);
            }
            else if (key.equals("severity"))
            {
                if (severity != null)
                {
                    throw error(aSource, aLineIdx, "#expectViolationAt: duplicate severity=");
                }
                severity = parseSeverity(value, aSource, aLineIdx);
            }
            else if (key.equals("nameOnly"))
            {
                // Reserved like severity=, and for the same reason: unreserved it would declare a
                // constraint on a column named `nameOnly`. Repeatable — one token per column.
                if (value.isEmpty())
                {
                    throw error(aSource, aLineIdx, "#expectViolationAt: nameOnly= needs a column");
                }
                if (nameOnly.contains(value) || constraints.containsKey(value))
                {
                    throw error(aSource, aLineIdx, "#expectViolationAt: " + value
                            + " is pinned twice (nameOnly= and / or a value pin)");
                }
                nameOnly.add(value);
            }
            else
            {
                // a column pinned twice kept only its last value; the corpus census found none
                // (RV-O12-M-A L2a), so a second pin is refused as nameOnly's twin already is
                if (nameOnly.contains(key) || constraints.containsKey(key))
                {
                    throw error(aSource, aLineIdx, "#expectViolationAt: " + key
                            + " is pinned twice (nameOnly= and / or a value pin)");
                }
                constraints.put(key, value);
            }
        }
        // ⚑ severity= counts as a pin. Without this arm, reserving the key would turn the
        // previously-working spelling `#expectViolationAt severity=ERROR` into a parse error.
        if (row == null && severity == null && constraints.isEmpty() && nameOnly.isEmpty())
        {
            throw error(aSource, aLineIdx,
                    "#expectViolationAt: needs at least one of row=, severity=, nameOnly= or"
                            + " COL=value");
        }
        return ExpectedViolation.builder().row(row).constraints(constraints).severity(severity)
                .nameOnly(List.copyOf(nameOnly)).build();
    }


    /**
     * Parse a {@code severity=} value as one of the four authorable levels, case-insensitively.
     *
     * <p>
     * ⚠ Deliberately narrower than the report enum, which also carries {@code NOTICE} — a
     * report-only kind no rule authors and no scenario may pin.
     * </p>
     */
    private static Severity parseSeverity(String aValue, String aSource, int aLineIdx)
    {
        Severity s = Severity.parseOrNull(aValue);
        if (s == null || s == Severity.NOTICE)
        {
            throw error(aSource, aLineIdx, "#expectViolationAt: unknown severity '" + aValue
                    + "' (expected REJECT, ERROR, WARNING or INFO)");
        }
        return s;
    }


    /** Parse a {@code row=} value as a strict 1-based positive integer. */
    private static int parseRow(String aValue, String aSource, int aLineIdx)
    {
        try
        {
            int n = Integer.parseInt(aValue);
            if (n < 1)
            {
                throw new NumberFormatException();
            }
            return n;
        }
        catch (NumberFormatException _)
        {
            throw error(aSource, aLineIdx,
                    "#expectViolationAt: row= must be a 1-based integer, got '" + aValue + "'");
        }
    }


    /**
     * Parse a {@code #library <kind> ...} directive and fold it into the shared builder. Supported
     * kinds are the keyword forms below.
     *
     * <pre>{@code
     * #library standard=sdtmig version=3-4
     * #library required-variables    DOMAIN VAR VAR ...
     * #library required-variables-for-structure "STRUCTURE TOKEN" VAR VAR ...
     * #library expected-variables    DOMAIN VAR VAR ...
     * #library column-order          DOMAIN VAR VAR ...
     * #library model-column-order    DOMAIN VAR VAR ...
     * #library custom-domain         DOMAIN [DOMAIN ...]
     * #library codelist-terms        CODELIST TERM TERM ...
     * #library codelist-term-ccodes  CODELIST TERM=Cxxxxx TERM=Cxxxxx ...
     * #library codelist-term-synonyms CODELIST TERM SYNONYM [SYNONYM ...]   (one line per term)
     * #library codelist-meta         CODELIST ccode=Cxxxxx pref="NCI Preferred Term"
     * #library published-ct-packages PKG [PKG ...]
     * #library codelist-attributes   PKG "ATTRIBUTE" VALUE VALUE ...
     * #library standard-domains      DOMAIN [DOMAIN ...]
     * #library standard-variable-names NAME [NAME ...]
     * #library dataset-class         DOMAIN CLASSNAME
     * #library domain-variables      DOMAIN NAME:ROLE NAME:ROLE ...
     * #library model-variables       DOMAIN NAME:ROLE NAME:ROLE ...
     * #library model-class-variables CLASS NAME:ROLE NAME:ROLE ...
     * #library model-qualifier-label NAME "LABEL"
     * #library codelist-codes        DOMAIN VARIABLE TERM=Cxxxxxx TERM=Cxxxxxx ...
     * }</pre>
     */
    private static void parseLibraryPayload(MapBackedLibraryMetadataProvider.Builder aBuilder,
            List<String> aTokens, String aSource, int aLineIdx, String aLabel)
    {
        if (aTokens.size() < 2)
        {
            throw error(aSource, aLineIdx, aLabel + ": missing kind (e.g. 'standard=')");
        }
        // A single-line form allowing multiple scalar key=value pairs:
        // #library standard=sdtmig version=3-4
        String second = aTokens.get(1);
        if (second.indexOf('=') >= 0)
        {
            for (int i = 1; i < aTokens.size(); i++)
            {
                String tok = aTokens.get(i);
                int eq = tok.indexOf('=');
                if (eq < 0)
                {
                    throw error(aSource, aLineIdx,
                            aLabel + ": expected key=value, got '" + tok + "'");
                }
                String k = tok.substring(0, eq);
                String v = tok.substring(eq + 1);
                switch (k)
                {
                case "standard" -> aBuilder.standard(v);
                case "version" -> aBuilder.version(v);
                default -> throw error(aSource, aLineIdx, aLabel + ": unknown scalar key '" + k
                        + "' (expected 'standard' or 'version')");
                }
            }
            return;
        }

        String kind = second;
        List<String> rest = aTokens.subList(2, aTokens.size());
        switch (kind)
        {
        case "required-variables" -> applyDomainVars(aBuilder::requiredVariables, rest, aSource,
                aLineIdx, kind);
        case "expected-variables" -> applyDomainVars(aBuilder::expectedVariables, rest, aSource,
                aLineIdx, kind);
        // Fix #368: keyed by ADaM DATA STRUCTURE. The token is multi-word, so it is quoted:
        // #library required-variables-for-structure "BASIC DATA STRUCTURE" PARAM PARAMCD
        case "required-variables-for-structure" -> applyDomainVars(
                aBuilder::requiredVariablesForStructure, rest, aSource, aLineIdx, kind);
        case "column-order" -> applyDomainVars(aBuilder::columnOrder, rest, aSource, aLineIdx,
                kind);
        case "model-column-order" -> applyDomainVars(aBuilder::modelColumnOrder, rest, aSource,
                aLineIdx, kind);
        case "custom-domain" ->
        {
            if (rest.isEmpty())
            {
                throw error(aSource, aLineIdx, aLabel + " custom-domain: missing domain");
            }
            for (String d : rest)
            {
                aBuilder.customDomain(d);
            }
        }
        case "codelist-terms" -> applyDomainVars(aBuilder::codelistTerms, rest, aSource, aLineIdx,
                kind);
        case "published-ct-packages" -> aBuilder.publishedCtPackages(rest.toArray(new String[0]));
        // PLAN-binding-expressions: the per-CT-package attribute values get_codelist_attributes
        // unions (CDISC-CG0288) — PKG, then the quoted attribute name, then its values.
        case "codelist-attributes" ->
        {
            if (rest.size() < 2)
            {
                throw error(aSource, aLineIdx,
                        aLabel + " codelist-attributes: expected PKG \"ATTRIBUTE\" VALUE ...");
            }
            aBuilder.codelistAttributes(rest.get(0), rest.get(1), rest.subList(2, rest.size()));
        }
        // Fix #147: the canonical dataset names an `Expansion: known_domain_only` filter reads.
        // Declaring the kind at all — even with no names — makes the filter decidable.
        case "standard-domains" -> aBuilder.standardDatasetNames(rest.toArray(new String[0]));
        // W4: the IG's variable-name union behind variable_names() (D-W4-15).
        case "standard-variable-names" -> aBuilder
                .standardVariableNames(rest.toArray(new String[0]));
        case "dataset-class" ->
        {
            if (rest.size() != 2)
            {
                throw error(aSource, aLineIdx,
                        aLabel + " dataset-class: expected DOMAIN CLASSNAME");
            }
            aBuilder.datasetClass(rest.get(0), rest.get(1));
        }
        case "domain-variables" -> applyVarList(aBuilder::domainVariables, rest, aSource, aLineIdx,
                kind);
        case "model-variables" -> applyVarList(aBuilder::modelVariables, rest, aSource, aLineIdx,
                kind);
        // EC-85: CLASS-keyed where model-variables is DOMAIN-keyed; same NAME:ROLE payload,
        // `--` left unsubstituted for the executor's fallback path to resolve.
        case "model-class-variables" -> applyVarList(aBuilder::modelClassVariables, rest, aSource,
                aLineIdx, kind);
        // G-400 (PLAN-corej-engine-sdtm-increment-gaps): the label of the model's Events /
        // Interventions qualifier --NAME, behind model_qualifier_label(); the same lines serve
        // model_qualifier_name() inverted (G-414). Declaring none serves no model (the rule
        // SKIPs); an undeclared name is then not a qualifier, an undeclared label names none.
        case MODEL_QUALIFIER_LABEL ->
        {
            if (rest.size() != 2 || rest.get(0).isEmpty() || rest.get(1).isBlank())
            {
                throw error(aSource, aLineIdx,
                        aLabel + " " + MODEL_QUALIFIER_LABEL + ": expected NAME \"LABEL\"");
            }
            aBuilder.modelQualifierLabel(rest.get(0), rest.get(1));
        }
        case "codelist-extensible" ->
        {
            if (rest.size() != 2)
            {
                throw error(aSource, aLineIdx,
                        aLabel + " codelist-extensible: expected CODELIST true|false");
            }
            aBuilder.codelistExtensible(rest.get(0),
                    parseBool(rest.get(1), aSource, aLineIdx, aLabel));
        }
        case "codelist-term-mappings" ->
        {
            if (rest.isEmpty())
            {
                throw error(aSource, aLineIdx,
                        aLabel + " codelist-term-mappings: missing codelist");
            }
            aBuilder.codelistTermMappings(rest.get(0),
                    parseKeyValues(rest.subList(1, rest.size()), aSource, aLineIdx, kind));
        }
        // Term submission value -> NCI concept id ("C-code"), the term-conceptId channel of
        // codelist_terms(level="term", returntype="code"). Deliberately NOT named
        // codelist-term-codes: the unrelated, (domain, variable)-scoped 'codelist-codes' kind
        // below is one word away and the two must not be conflated.
        case "codelist-term-ccodes" ->
        {
            if (rest.isEmpty())
            {
                throw error(aSource, aLineIdx, aLabel + " codelist-term-ccodes: missing codelist");
            }
            aBuilder.codelistTermCcodes(rest.get(0),
                    parseKeyValues(rest.subList(1, rest.size()), aSource, aLineIdx, kind));
        }
        // A term's CDISC synonyms, the term-synonym channel of codelist_terms(level="term",
        // returntype="synonym"): one line per term, CODELIST TERM SYN [SYN ...]. That the term is
        // one of the codelist's codelist-terms is checked once every line is applied
        // (checkSynonymTerms), so line order and a sidecar's terms do not matter.
        case CODELIST_TERM_SYNONYMS ->
        {
            // The define slot serves no CT synonyms: codelist_terms(returntype="synonym") reads
            // the library, so the line would parse and be served by nothing.
            if (DEFINE_LABEL.equals(aLabel))
            {
                throw error(aSource, aLineIdx, aLabel + " " + CODELIST_TERM_SYNONYMS
                        + ": CT synonyms are library metadata, not define metadata (declare "
                        + "them with '#library " + CODELIST_TERM_SYNONYMS + "')");
            }
            if (rest.size() < 3)
            {
                throw error(aSource, aLineIdx, aLabel + " " + CODELIST_TERM_SYNONYMS
                        + ": expected CODELIST TERM SYNONYM [SYNONYM ...]");
            }
            aBuilder.codelistTermSynonyms(rest.get(0), rest.get(1), rest.subList(2, rest.size()));
        }
        // The codelist's OWN attributes (its submission value is the directive key):
        // ccode=<NCI concept id>, pref=<NCI preferred term>.
        case "codelist-meta" ->
        {
            if (rest.isEmpty())
            {
                throw error(aSource, aLineIdx, aLabel + " codelist-meta: missing codelist");
            }
            Map<String, String> meta = parseKeyValues(rest.subList(1, rest.size()), aSource,
                    aLineIdx, kind);
            for (String k : meta.keySet())
            {
                if (!"ccode".equals(k) && !"pref".equals(k))
                {
                    throw error(aSource, aLineIdx, aLabel + " codelist-meta: unknown key '" + k
                            + "' (expected 'ccode' or 'pref')");
                }
            }
            aBuilder.codelistMeta(rest.get(0), meta);
        }
        case "variable-metadata" ->
        {
            if (rest.size() < 2)
            {
                throw error(aSource, aLineIdx,
                        aLabel + " variable-metadata: expected DOMAIN VAR key=value ...");
            }
            aBuilder.variableMetadata(rest.get(0), rest.get(1),
                    parseKeyValues(rest.subList(2, rest.size()), aSource, aLineIdx, kind));
        }
        // CT2003: the (domain, variable) submission-value -> NCI concept-id map behind
        // library_variable_code_pair_matches. Same DOMAIN VAR key=value shape as
        // variable-metadata; declaring it twice for one (domain, variable) replaces the map.
        case "codelist-codes" ->
        {
            if (rest.size() < 2)
            {
                throw error(aSource, aLineIdx,
                        aLabel + " codelist-codes: expected DOMAIN VAR TERM=CODE ...");
            }
            aBuilder.codelistCodes(rest.get(0), rest.get(1),
                    parseKeyValues(rest.subList(2, rest.size()), aSource, aLineIdx, kind));
        }
        case "dataset-metadata" ->
        {
            if (rest.isEmpty())
            {
                throw error(aSource, aLineIdx, aLabel + " dataset-metadata: missing domain");
            }
            aBuilder.datasetMetadata(rest.get(0),
                    parseKeyValues(rest.subList(1, rest.size()), aSource, aLineIdx, kind));
        }
        default -> throw error(aSource, aLineIdx, aLabel + ": unknown kind '" + kind + "'");
        }
    }


    /**
     * Parse a strict {@code true}/{@code false} token (case-insensitive). Any other value is a
     * directive error.
     */
    private static boolean parseBool(String aTok, String aSource, int aLineIdx, String aLabel)
    {
        return switch (aTok.toLowerCase(Locale.ROOT))
        {
        case "true" -> true;
        case "false" -> false;
        default -> throw error(aSource, aLineIdx,
                aLabel + ": expected true|false, got '" + aTok + "'");
        };
    }


    /**
     * Parse a list of {@code key=value} tokens into an insertion-ordered map. Each token must
     * contain at least one {@code '='}; the split is on the <em>first</em> {@code '='} so values
     * may themselves contain {@code '='}. A token without {@code '='} is a directive error.
     */
    private static Map<String, String> parseKeyValues(List<String> aToks, String aSource,
            int aLineIdx, String aKind)
    {
        Map<String, String> m = new java.util.LinkedHashMap<>();
        for (String tok : aToks)
        {
            int eq = tok.indexOf('=');
            // F-corej-L3-05 (same hole): an empty key ("=value") must not be silently absorbed
            // into the metadata map — most consumers of this map never re-validate its keys.
            if (eq <= 0)
            {
                throw error(aSource, aLineIdx,
                        "#library " + aKind + ": expected key=value, got '" + tok + "'");
            }
            m.put(tok.substring(0, eq), tok.substring(eq + 1));
        }
        return m;
    }

    @FunctionalInterface
    private interface DomainVarsFn
    {

        void apply(String aDomain, String... aVars);
    }

    private static void applyDomainVars(DomainVarsFn aFn, List<String> aRest, String aSource,
            int aLineIdx, String aKind)
    {
        if (aRest.isEmpty())
        {
            throw error(aSource, aLineIdx, "#library " + aKind + ": missing domain");
        }
        String domain = aRest.get(0);
        String[] vars = aRest.subList(1, aRest.size()).toArray(new String[0]);
        aFn.apply(domain, vars);
    }

    @FunctionalInterface
    private interface VarListFn
    {

        void apply(String aDomain, List<Map<String, String>> aVars);
    }

    private static void applyVarList(VarListFn aFn, List<String> aRest, String aSource,
            int aLineIdx, String aKind)
    {
        if (aRest.isEmpty())
        {
            throw error(aSource, aLineIdx, "#library " + aKind + ": missing "
                    + (aKind.startsWith("model-class") ? "class" : "domain"));
        }
        String domain = aRest.get(0);
        List<Map<String, String>> vars = new ArrayList<>();
        for (int i = 1; i < aRest.size(); i++)
        {
            String tok = aRest.get(i);
            int colon = tok.indexOf(':');
            // an empty NAME (`:ROLE`) is refused like parseKeyValues' `=value` (F-corej-L3-05: an
            // empty key must not be silently absorbed), CJ-2 R2
            if (colon <= 0)
            {
                throw error(aSource, aLineIdx,
                        "#library " + aKind + ": expected NAME:ROLE, got '" + tok + "'");
            }
            vars.add(MapBackedLibraryMetadataProvider.var(tok.substring(0, colon),
                    tok.substring(colon + 1)));
        }
        aFn.apply(domain, vars);
    }


    /**
     * Parse a CT package id list directive ({@code #ct-packages} / {@code #ct-available}, define-ct
     * plan P6). {@code #ct-available} additionally accepts the single token {@code none}, meaning
     * "the store holds no CT package at all" (an empty list) — spelled out because an id-less
     * {@code #ct-available} line would be indistinguishable from an authoring slip.
     */
    private static List<String> parseCtIdListPayload(List<String> aTokens, String aLabel,
            boolean aAllowNone, String aSource, int aLineIdx)
    {
        if (aTokens.size() < 2)
        {
            throw error(aSource, aLineIdx,
                    aLabel + " expects at least one CT package id"
                            + (aAllowNone ? " (or the single token 'none')" : "")
                            + "; omit the directive entirely for a blank field");
        }
        List<String> ids = aTokens.subList(1, aTokens.size());
        if (aAllowNone && ids.size() == 1 && "none".equals(ids.get(0)))
        {
            return List.of();
        }
        for (String id : ids)
        {
            if ("none".equals(id))
            {
                throw error(aSource, aLineIdx,
                        aLabel + ": 'none' must be the only token when used");
            }
        }
        return List.copyOf(ids);
    }


    /**
     * {@code #use-case <CODE>} ({@code PLAN-engine-tig-standard-runs} TX-D9): the run's use case,
     * one code of the shape a rule's {@code Scope.Use_Case} accepts
     * ({@link ScopeMatcher#isWellFormedUseCaseValue}), as typed.
     */
    private static String parseUseCasePayload(List<String> aTokens, String aSource, int aLineIdx)
    {
        if (aTokens.size() != 2 || aTokens.get(1).contains(",")
                || !ScopeMatcher.isWellFormedUseCaseValue(aTokens.get(1)))
        {
            throw error(aSource, aLineIdx,
                    "#use-case expects exactly one use case code, e.g. '#use-case INDH' (a run has"
                            + " one use case; a rule's Scope.Use_Case may list several)");
        }
        return aTokens.get(1);
    }


    /**
     * TX-D9: {@code substandard=} is the TIG leg — required on a {@code standard=tig} ref and one
     * of the four legs, lower-cased; on any other standard it would be silently inert, so a parse
     * error. Returns the canonical leg ({@code null} on a non-TIG ref).
     */
    private static @Nullable String checkSubstandard(String aStandard,
            @Nullable String aSubstandard, String aSource, int aLineIdx)
    {
        if (!TigLegs.isTig(aStandard))
        {
            if (aSubstandard != null)
            {
                throw error(aSource, aLineIdx, "#library-ref: substandard=" + aSubstandard
                        + " is only meaningful on a standard=tig ref (it names the TIG leg);"
                        + " standard=" + aStandard + " has no legs");
            }
            return null;
        }
        String leg = aSubstandard == null ? null : aSubstandard.toLowerCase(Locale.ROOT);
        if (leg == null || TigLegs.familyOfLeg(leg) == null)
        {
            throw error(aSource, aLineIdx, "#library-ref: standard=tig needs substandard=<leg>"
                    + " (sdtm, send, cdash or adam), got "
                    + (aSubstandard == null ? "none" : "'" + aSubstandard + "'")
                    + " — the leg decides the scenario's metadata product, CT roots and package");
        }
        return leg;
    }


    /**
     * TX-D9: a scenario naming its TIG leg twice — {@code #run-product tig/<v>/<leg>} and
     * {@code #library-ref standard=tig … substandard=<leg>} — must name the same leg; both resolve
     * through {@link TigLegs}, so a mismatch is the author's, and a parse error. The run product's
     * leg is read as a product key's ({@code standards/tig/<v>/<leg>}), so a two-part
     * {@code tig/<v>} is refused as naming no leg rather than read as the leg {@code <v>} (R-TX
     * TX-R2).
     */
    private static void checkTigLegsAgree(@Nullable LibraryRef aRef, @Nullable String aRunProduct,
            List<LibLine> aRefLines, String aSource)
    {
        if (aRef == null || aRunProduct == null || !aRef.isTig()
                || !aRunProduct.startsWith(TigLegs.TIG + "/"))
        {
            return;
        }
        String runLeg = net.cumba.cdisc.metadata.store.MetadataProductKeys
                .tigLegOf("standards/" + aRunProduct);
        if (runLeg == null)
        {
            throw error(aSource, aRefLines.get(0).lineIdx(),
                    "#run-product on tig must name a leg: '" + aRunProduct
                            + "' (tig/<version>/<leg>, e.g. tig/1-0/sdtm)");
        }
        if (!Objects.equals(runLeg, aRef.getSubstandard()))
        {
            throw error(aSource, aRefLines.get(0).lineIdx(),
                    "#library-ref substandard=" + aRef.getSubstandard() + " and #run-product "
                            + aRunProduct + " name different TIG legs");
        }
    }


    /**
     * Parse the {@code #run-product} payload (PLAN-ct-packages-default-and-ts-source C11): exactly
     * one metadata product key, {@code <group>/<version>[/<leg>]} — e.g. {@code sendig/3-1-1},
     * {@code adam/adamig-1-3}, {@code tig/1-0/sdtm} — with or without the {@code standards/}
     * prefix, which is stripped. Lower-cased: product keys are.
     */
    private static String parseRunProductPayload(List<String> aTokens, String aSource, int aLineIdx)
    {
        if (aTokens.size() != 2)
        {
            throw error(aSource, aLineIdx,
                    "#run-product expects exactly one metadata product key, e.g. "
                            + "'#run-product sendig/3-1-1'");
        }
        String key = aTokens.get(1).toLowerCase(Locale.ROOT);
        if (key.startsWith("standards/"))
        {
            key = key.substring("standards/".length());
        }
        int slash = key.indexOf('/');
        if (slash <= 0 || slash == key.length() - 1)
        {
            throw error(aSource, aLineIdx, "#run-product '" + aTokens.get(1)
                    + "' is not a metadata product key (<group>/<version>, e.g. sendig/3-1-1)");
        }
        return key;
    }

    /** The {@code #collected-dates} key of a declared month-name table (one table per key). */
    static final String MONTH_NAMES_KEY = "month-names";

    /** The {@code #collected-dates} key of a declared collected layout (one layout per key). */
    static final String LAYOUT_KEY = "layout";

    /**
     * Parse the {@code #collected-dates} payload ({@code PLAN-corej-engine-pack-l-gaps} P10b,
     * G-511, EP-Q1 (a)): the study's collected-date convention, as the CLI declares it — one or
     * more {@code key=value} tokens, each key repeatable:
     * <ul>
     * <li>{@code month-names=ENE,FEB,MAR,ABR,MAY,JUN,JUL,AGO,SEP,OCT,NOV,DIC} — one table of twelve
     * names, January first ({@code --date-month-names});</li>
     * <li>{@code layout=DD.MM.YYYY} — one collected layout ({@code --date-layout});</li>
     * <li>{@code day=}, {@code month=}, {@code year=} — the part's unknown-part tokens, comma
     * separated, replacing its default set; an empty value declares none
     * ({@code --date-unknown-token}).</li>
     * </ul>
     * The value is the engine's own {@code CollectedDateTokens}, built from the house defaults in
     * the order written; a declaration the engine refuses (a table not of twelve names, a name
     * naming two months, a layout outside the vocabulary, a token holding a declared separator) is
     * this directive's parse error, in the engine's words. An empty payload is refused: a scenario
     * that declares nothing omits the directive.
     */
    private static net.cumba.corej.core.expr.eval.CollectedDateTokens parseCollectedDatesPayload(
            List<String> aTokens, String aSource, int aLineIdx)
    {
        if (aTokens.size() < 2)
        {
            throw error(aSource, aLineIdx, "#collected-dates expects one or more key=value tokens"
                    + " (month-names=, layout=, day=, month=, year=), e.g. '#collected-dates"
                    + " layout=DD.MM.YYYY'");
        }
        net.cumba.corej.core.expr.eval.CollectedDateTokens out = net.cumba.corej.core.expr.eval.CollectedDateTokens.DEFAULT;
        for (String tok : aTokens.subList(1, aTokens.size()))
        {
            int eq = tok.indexOf('=');
            if (eq <= 0)
            {
                throw error(aSource, aLineIdx,
                        "#collected-dates: expected key=value, got '" + tok + "'");
            }
            String key = tok.substring(0, eq);
            String value = tok.substring(eq + 1);
            try
            {
                out = switch (key)
                {
                case MONTH_NAMES_KEY -> out.withMonthNames(commaList(value));
                case LAYOUT_KEY -> out.withLayout(value);
                case "day", "month", "year" -> out.with(key, Set.copyOf(commaList(value)));
                default -> throw error(aSource, aLineIdx, "#collected-dates: unknown key '" + key
                        + "' (expected month-names, layout, day, month or year)");
                };
            }
            catch (IllegalArgumentException ex)
            {
                throw error(aSource, aLineIdx,
                        "#collected-dates " + key + "=" + value + ": " + ex.getMessage(), ex);
            }
        }
        return out;
    }


    /** The comma-separated items of {@code aValue}; an empty value is no item. */
    private static List<String> commaList(String aValue)
    {
        return aValue.isEmpty() ? List.of() : List.of(aValue.split(",", -1));
    }


    /**
     * The {@code #collected-dates} line that declares {@code aTokens} — month-name tables and
     * layouts in their declared order, then each part whose tokens differ from the house defaults
     * (sorted, so the line is deterministic) — parsing back to an equal value.
     */
    static String collectedDatesDirective(
            net.cumba.corej.core.expr.eval.CollectedDateTokens aTokens)
    {
        StringBuilder line = new StringBuilder("#collected-dates");
        for (List<String> table : aTokens.monthNames())
        {
            line.append(' ').append(MONTH_NAMES_KEY).append('=').append(String.join(",", table));
        }
        for (net.cumba.corej.core.expr.eval.CollectedDateLayout layout : aTokens.layouts())
        {
            line.append(' ').append(LAYOUT_KEY).append('=').append(layout.spelling());
        }
        net.cumba.corej.core.expr.eval.CollectedDateTokens house = net.cumba.corej.core.expr.eval.CollectedDateTokens.DEFAULT;
        List<Set<String>> parts = List.of(aTokens.day(), aTokens.month(), aTokens.year());
        List<Set<String>> defaults = List.of(house.day(), house.month(), house.year());
        for (int i = 0; i < parts.size(); i++)
        {
            if (!parts.get(i).equals(defaults.get(i)))
            {
                line.append(' ')
                        .append(net.cumba.corej.core.expr.eval.CollectedDateTokens.PARTS.get(i))
                        .append('=')
                        .append(String.join(",", new java.util.TreeSet<>(parts.get(i))));
            }
        }
        if (line.length() == "#collected-dates".length())
        {
            // the house convention re-declared: written as one default token set, never an empty
            // directive the parser refuses
            line.append(" day=").append(String.join(",", new java.util.TreeSet<>(house.day())));
        }
        return line.toString();
    }


    /** Parse a directive carrying exactly one (possibly quoted) value. */
    private static String parseSingleValuePayload(List<String> aTokens, String aLabel,
            String aSource, int aLineIdx)
    {
        if (aTokens.size() != 2)
        {
            throw error(aSource, aLineIdx,
                    aLabel + " expects exactly one (quoted) value, got " + (aTokens.size() - 1));
        }
        return aTokens.get(1);
    }


    /**
     * Parse the {@code #define-xml} payload: exactly one value token — the sidecar file name,
     * resolved by the runner against the scenario file's directory.
     */
    private static String parseDefineXmlPayload(List<String> aTokens, String aSource, int aLineIdx)
    {
        if (aTokens.size() != 2)
        {
            throw error(aSource, aLineIdx,
                    "#define-xml expects exactly one file name, e.g. '#define-xml my-define.xml'");
        }
        return aTokens.get(1);
    }


    /**
     * Parse the {@code #dictionaries} payload: exactly one value token naming the dictionary
     * bundle. Only {@code dummy} (the checked-in dummy dictionaries) is supported.
     */
    private static String parseDictionariesPayload(List<String> aTokens, String aSource,
            int aLineIdx)
    {
        if (aTokens.size() != 2)
        {
            throw error(aSource, aLineIdx,
                    "#dictionaries expects exactly one value, e.g. '#dictionaries dummy'");
        }
        String value = aTokens.get(1);
        if (!"dummy".equals(value))
        {
            throw error(aSource, aLineIdx,
                    "unsupported #dictionaries value: " + value + " (only 'dummy' is supported)");
        }
        return value;
    }


    /**
     * Parse a {@code #runLevel <LEVEL>} directive — the scenario's <b>run severity threshold</b>
     * (Plan C &#167;3.4, ruling 4): the weakest check level this scenario evaluates.
     *
     * <p>
     * The {@code .cdt} face of the CLI's {@code --severity-level} and the REST
     * {@code CheckRunRequest.severityThreshold}; all three set the same value. A scenario that
     * declares none runs at the engine default, {@code Warning} — so every baseline in this suite
     * is a default-threshold baseline, and a scenario that pins a non-default one has to say so.
     * </p>
     *
     * @param aTokens
     *            the directive's tokens, {@code ["runLevel", "<LEVEL>"]}
     * @param aSource
     *            source label for error messages
     * @param aLineIdx
     *            0-based line index for error messages
     * @return the parsed threshold
     */
    private static Severity parseRunLevelPayload(List<String> aTokens, String aSource, int aLineIdx)
    {
        if (aTokens.size() != 2)
        {
            throw error(aSource, aLineIdx,
                    "#runLevel expects exactly one value, e.g. '#runLevel Error'");
        }
        Severity level = Severity.parseOrNull(aTokens.get(1));
        if (level == null || level == Severity.NOTICE)
        {
            throw error(aSource, aLineIdx, "#runLevel: unknown level '" + aTokens.get(1)
                    + "' (expected Reject, Error, Warning or Info)");
        }
        return level;
    }


    private static String parseNotePayload(List<String> aTokens, String aSource, int aLineIdx)
    {
        if (aTokens.size() < 2)
        {
            throw error(aSource, aLineIdx, "#note: missing text");
        }
        // Allow unquoted multi-word notes: join remaining tokens with single space. Quoted
        // notes come through as a single token unchanged, so round-trip via the writer
        // (which always quotes values containing whitespace) preserves the exact text.
        if (aTokens.size() == 2)
        {
            return aTokens.get(1);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i < aTokens.size(); i++)
        {
            if (i > 1)
            {
                sb.append(' ');
            }
            sb.append(aTokens.get(i));
        }
        return sb.toString();
    }

    // ---- Lexer ---------------------------------------------------------------------


    /**
     * Whitespace-separated tokenizer with double-quote grouping and backslash escapes inside
     * quotes. Mirrors the tokenizer in {@code CdtParser} so directive values use the same quoting
     * rules as CDT dataset/col lines.
     */
    private static List<String> tokenize(String aLine, String aSource, int aLineIdx)
    {
        List<String> tokens = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inQuotes = false;
        boolean sawAnything = false;

        for (int i = 0; i < aLine.length(); i++)
        {
            char c = aLine.charAt(i);
            if (c == '"')
            {
                inQuotes = !inQuotes;
                sawAnything = true;
                continue;
            }
            if (inQuotes)
            {
                if (c == '\\' && i + 1 < aLine.length())
                {
                    cur.append(aLine.charAt(++i));
                    sawAnything = true;
                    continue;
                }
                cur.append(c);
                sawAnything = true;
                continue;
            }
            if (Character.isWhitespace(c))
            {
                if (sawAnything)
                {
                    tokens.add(stripTrailing(cur.toString()));
                    cur.setLength(0);
                    sawAnything = false;
                }
                continue;
            }
            cur.append(c);
            sawAnything = true;
        }
        if (inQuotes)
        {
            throw error(aSource, aLineIdx, "unterminated quoted string");
        }
        if (sawAnything)
        {
            tokens.add(stripTrailing(cur.toString()));
        }
        return tokens;
    }


    private static String stripTrailing(String aValue)
    {
        int end = aValue.length();
        while (end > 0 && Character.isWhitespace(aValue.charAt(end - 1)))
        {
            end--;
        }
        return end == aValue.length() ? aValue : aValue.substring(0, end);
    }

    // ---- Misc helpers --------------------------------------------------------------


    private static int firstNonEmpty(String[] aLines)
    {
        for (int i = 0; i < aLines.length; i++)
        {
            // trim(), not isBlank(): a line of control characters (below U+0020) counts as empty.
            String trimmed = aLines[i].trim();
            if (!trimmed.isEmpty())
            {
                return i;
            }
        }
        return -1;
    }


    private static String stripLeadingBom(String aContent)
    {
        if (!aContent.isEmpty() && aContent.charAt(0) == '\uFEFF')
        {
            return aContent.substring(1);
        }
        return aContent;
    }


    private static RuleTestCdtException error(String aSource, int aLineIdx, String aMessage)
    {
        return new RuleTestCdtException(aSource + ":" + (aLineIdx + 1) + ": " + aMessage);
    }


    /** {@link #error(String, int, String)} keeping the cause's stack trace. */
    private static RuleTestCdtException error(String aSource, int aLineIdx, String aMessage,
            Throwable aCause)
    {
        return new RuleTestCdtException(aSource + ":" + (aLineIdx + 1) + ": " + aMessage, aCause);
    }

    // ---- Small carriers ------------------------------------------------------------

    private record Directive(int lineIdx, String body)
    {
    }


    private record TestPayload(String coreId, Verdict expect, String domain)
    {
    }


    /**
     * A buffered inline {@code #library} directive (tokens + source line) applied after parsing.
     */
    private record LibLine(List<String> tokens, int lineIdx)
    {
    }


    /** A buffered {@code #library-include} sidecar reference (path + source line). */
    private record IncludeRef(String path, int lineIdx)
    {
    }
}
