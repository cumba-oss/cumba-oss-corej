package net.cumba.corej.ruletest.cdt.ruletest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import net.cumba.corej.ruletest.cdt.CdtLoader;
import net.cumba.datatable.report.Severity;
import org.junit.jupiter.api.Test;

/**
 * Directive-level edges of {@link RuleTestCdt}: the boundaries of each directive's arity, the exact
 * diagnostics, the tokenizer's quoting, and the writer's layout and expectation order (CJ-2
 * ruletest).
 */
class RuleTestCdtDirectiveEdgesTest
{

    private static final String AE = """
            dataset AE
            col USUBJID type=Char
            col AESER type=Char
            ---
            01 | Y
            ---
            """;

    private static RuleTestScenario parse(String aDirectives)
    {
        return RuleTestCdt.parse("#!RuleTest\n" + aDirectives + "\n" + AE, "s.cdt", null);
    }


    private static String refusal(String aDirectives)
    {
        return assertThrows(RuleTestCdtException.class, () -> parse(aDirectives)).getMessage();
    }

    // ---- the frame of the file -------------------------------------------------------


    @Test
    void blankLinesBeforeTheShebangAreSkipped()
    {
        RuleTestScenario s = RuleTestCdt.parse(
                "\n  \n#!RuleTest\n#test CORE-1 expect=noViolation domain=AE\n" + AE, "s.cdt",
                null);
        assertEquals("CORE-1", s.getCoreId());
    }


    @Test
    void aFileOfDirectivesOnlyReachesTheDatasetParserWithAnEmptyBody()
    {
        // The directive scan stops at the last line; the empty dataset region is the CDT
        // parser's to refuse.
        CdtLoader.CdtParseException e = assertThrows(CdtLoader.CdtParseException.class,
                () -> RuleTestCdt.parse("#!RuleTest\n#test CORE-1 expect=noViolation domain=AE\n",
                        "s.cdt", null));
        // The line number is not asserted: it lies one past the CDT parser's own end-of-input
        // position for the same text (cj2-main-bugs R6, not pinned).
        assertTrue(e.getMessage().startsWith("s.cdt:"), e.getMessage());
        assertTrue(e.getMessage().endsWith(": file is empty or contains only comments"),
                e.getMessage());
    }


    /**
     * The body keeps the file's line numbers: an error in the dataset region is reported exactly
     * where the CDT parser reports it for the same text with the prelude blanked — here the
     * end-of-input position of an unfenced dataset ending a file without a trailing newline.
     */
    @Test
    void aBodyErrorOnTheLastLineKeepsTheFilesLineNumber()
    {
        String dataset = "dataset AE\ncol USUBJID type=Char";
        CdtLoader.CdtParseException viaScenario = assertThrows(CdtLoader.CdtParseException.class,
                () -> RuleTestCdt.parse(
                        "#!RuleTest\n#test CORE-1 expect=noViolation domain=AE\n" + dataset,
                        "s.cdt", null));
        // The same four lines, the two prelude lines as CDT comments.
        CdtLoader.CdtParseException direct = assertThrows(CdtLoader.CdtParseException.class,
                () -> CdtLoader.parseAll("#\n#\n" + dataset, "s.cdt"));
        assertEquals(direct.getMessage(), viaScenario.getMessage());
        assertTrue(
                direct.getMessage()
                        .endsWith(": missing fence line (e.g. '---') between metadata and data"),
                direct.getMessage());
    }

    // ---- arity boundaries --------------------------------------------------------------


    @Test
    void aZeroCountIsTheNoViolationPin()
    {
        RuleTestScenario s = parse(
                "#test CORE-1 expect=noViolation domain=AE\n#expectViolationCount 0");
        assertEquals(0, s.getExpectViolationCount());
    }


    @Test
    void libraryScalarFormWithOnePair()
    {
        RuleTestScenario s = parse(
                "#test CORE-1 expect=noViolation domain=AE\n#library standard=sdtmig");
        assertEquals("sdtmig", s.getLibrary().getStandard());
    }


    @Test
    void libraryKindsAtTheirMinimumArity()
    {
        RuleTestScenario s = parse("""
                #test CORE-1 expect=noViolation domain=AE
                #library expected-variables AE AESER USUBJID
                #library codelist-attributes sdtmct-2024-09-27 "Term CCODE"
                #library variable-metadata AE AETERM
                #library codelist-codes AE AESEV""");
        MapBackedLibraryMetadataProvider lib = s.getLibrary();
        assertEquals(List.of("AESER", "USUBJID"), lib.getExpectedVariables("AE"));
        assertEquals(List.of(), lib.getCodelistAttribute("sdtmct-2024-09-27", "Term CCODE"));
        assertEquals(Map.of("name", "AETERM"), lib.getVariableMetadata("AE", "AETERM"));
        assertEquals(Map.of(), lib.getCodelistCodeMap("AE", "AESEV"));
        assertEquals(Map.of("AE", Map.of("AESEV", Map.of())), lib.getCodelistCodesMap());
    }


    @Test
    void ctPackageListsAndTheNoneToken()
    {
        assertEquals(List.of(),
                parse("#test CORE-1 expect=noViolation domain=AE\n#ct-available none")
                        .getCtAvailable());
        assertEquals(List.of("sdtmct-2024-09-27"),
                parse("#test CORE-1 expect=noViolation domain=AE\n#ct-available sdtmct-2024-09-27")
                        .getCtAvailable());
        // `none` means "no package" only alone and only on #ct-available.
        assertEquals("s.cdt:3: #ct-packages: 'none' must be the only token when used",
                refusal("#test CORE-1 expect=noViolation domain=AE\n#ct-packages none"));
        assertEquals("s.cdt:3: #ct-available: 'none' must be the only token when used",
                refusal("#test CORE-1 expect=noViolation domain=AE\n"
                        + "#ct-available none sdtmct-2024-09-27"));
    }


    @Test
    void structureKeyedRequiredVariables()
    {
        RuleTestScenario s = parse("#test CORE-1 expect=noViolation domain=AE\n"
                + "#library required-variables-for-structure \"BASIC DATA STRUCTURE\" PARAM PARAMCD");
        assertEquals(List.of("PARAM", "PARAMCD"),
                s.getLibrary().getRequiredVariablesForStructure("BASIC DATA STRUCTURE", List.of()));
    }

    // ---- exact diagnostics ---------------------------------------------------------------


    @Test
    void anEmptyCtListNamesTheNoneTokenOnlyWhereItIsAllowed()
    {
        assertEquals(
                "s.cdt:3: #ct-available expects at least one CT package id (or the single"
                        + " token 'none'); omit the directive entirely for a blank field",
                refusal("#test CORE-1 expect=noViolation domain=AE\n#ct-available"));
        assertEquals(
                "s.cdt:3: #ct-packages expects at least one CT package id; omit the"
                        + " directive entirely for a blank field",
                refusal("#test CORE-1 expect=noViolation domain=AE\n#ct-packages"));
    }


    /**
     * A {@code key=value} token with an empty key is refused by the directive's own key switch,
     * which names the empty key.
     */
    @Test
    void anEmptyKeyIsRefusedAsAnUnknownKey()
    {
        assertEquals("s.cdt:2: #test: unknown key '' (expected 'expect' or 'domain')",
                refusal("#test CORE-1 =x expect=noViolation domain=AE"));
        assertEquals("s.cdt:3: #library: unknown scalar key '' (expected 'standard' or 'version')",
                refusal("#test CORE-1 expect=noViolation domain=AE\n#library =x"));
        assertEquals("s.cdt:3: #library: unknown scalar key '' (expected 'standard' or 'version')",
                refusal("#test CORE-1 expect=noViolation domain=AE\n#library standard=s =x"));
        assertEquals(
                // the documented key list; `companion` since PLAN-corej-engine-followups-0e D11,
                // `product` since PLAN-feature-cdt-multi-product-library-ref
                "s.cdt:3: #library-ref: unknown key '' (expected standard, version, ct,"
                        + " product, substandard, companion)",
                refusal("#test CORE-1 expect=noViolation domain=AE\n#library-ref =x"));
    }


    @Test
    void includeArityIsCountedInTheMessage()
    {
        assertEquals("s.cdt:3: #library-include: expected exactly one path (got 2)", refusal(
                "#test CORE-1 expect=noViolation domain=AE\n#library-include a.yaml b.yaml"));
    }


    @Test
    void singleValueArityIsCountedInTheMessage()
    {
        assertEquals("s.cdt:3: #expect-execution-error expects exactly one (quoted) value, got 2",
                refusal("#test CORE-1 expect=executionError domain=AE\n"
                        + "#expect-execution-error one two"));
    }


    @Test
    void anUnreadableSidecarNamesItsLine()
    {
        RuleTestCdtException e = assertThrows(RuleTestCdtException.class,
                () -> RuleTestCdt.parse("#!RuleTest\n#test CORE-1 expect=noViolation domain=AE\n"
                        + "#note n\n#library-include lib.yaml\n" + AE, "s.cdt", path ->
                        {
                            throw new IOException("disk on fire");
                        }));
        assertEquals("s.cdt:4: #library-include: cannot read 'lib.yaml': disk on fire",
                e.getMessage());
    }


    @Test
    void anUnterminatedQuoteEndingInABackslashIsRefused()
    {
        assertTrue(refusal("#test CORE-1 expect=noViolation domain=AE\n#note \"abc\\")
                .endsWith(": unterminated quoted string"));
    }

    // ---- tokenizer ---------------------------------------------------------------------


    @Test
    void aQuotedValueLosesItsTrailingWhitespaceAsInCdtParser()
    {
        RuleTestScenario s = parse("#test CORE-1 expect=executionError domain=AE\n"
                + "#expect-execution-error \"division by zero  \"");
        assertEquals("division by zero", s.getExpectErrorMessage());
        RuleTestScenario escaped = parse("#test CORE-1 expect=executionError domain=AE\n"
                + "#expect-execution-error \"say \\\"hi\\\"\"");
        assertEquals("say \"hi\"", escaped.getExpectErrorMessage());
    }

    // ---- the writer ----------------------------------------------------------------------


    @Test
    void writerLaysOutDirectivesAndSeparatesDatasetsByOneBlankLine()
    {
        String file = """
                #!RuleTest
                #test CORE-1 expect=violation domain=AE
                #expectViolationAt AESER=""
                #ct-available none
                dataset AE
                col USUBJID type=Char
                col AESER type=Char
                ---
                01 | Y
                ---

                dataset DM
                col USUBJID type=Char
                ---
                01
                ---
                """;
        assertEquals(file, RuleTestCdt.toString(RuleTestCdt.parse(file, "s.cdt", null)));
    }


    @Test
    void writerQuotesCtIds()
    {
        RuleTestScenario s = parse("#test CORE-1 expect=noViolation domain=AE\n"
                + "#ct-available sdtmct-2024-09-27 \"odd id\"");
        assertTrue(
                RuleTestCdt.toString(s).contains("\n#ct-available sdtmct-2024-09-27 \"odd id\"\n"),
                RuleTestCdt.toString(s));
    }


    @Test
    void writerOrdersExpectationsByRowThenPinsThenSeverityThenNameOnly()
    {
        RuleTestScenario base = parse("#test CORE-1 expect=violation domain=AE");
        List<ExpectedViolation> shuffled = List.of(
                ExpectedViolation.builder().row(2).constraints(Map.of("A", "1")).build(),
                ExpectedViolation.builder().row(1).constraints(Map.of("B", "1")).build(),
                ExpectedViolation.builder().constraints(Map.of("Z", "1")).build(),
                ExpectedViolation.builder().constraints(Map.of("Y", "1")).severity(Severity.WARNING)
                        .build(),
                ExpectedViolation
                        .builder().constraints(Map.of("Y", "1")).severity(Severity.ERROR).build(),
                ExpectedViolation.builder().constraints(Map.of("Y", "1")).build(),
                ExpectedViolation.builder().constraints(Map.of("X", "1")).nameOnly(List.of("Q"))
                        .build(),
                ExpectedViolation.builder().constraints(Map.of("X", "1")).nameOnly(List.of("P"))
                        .build());
        RuleTestScenario s = base.toBuilder().clearExpectedViolations().expectedViolations(shuffled)
                .build();
        String text = RuleTestCdt.toString(s);
        String directives = text.substring(text.indexOf("#expectViolationAt"),
                text.indexOf("dataset "));
        assertEquals("""
                #expectViolationAt nameOnly=P X=1
                #expectViolationAt nameOnly=Q X=1
                #expectViolationAt Y=1
                #expectViolationAt severity=Error Y=1
                #expectViolationAt severity=Warning Y=1
                #expectViolationAt Z=1
                #expectViolationAt row=1 B=1
                #expectViolationAt row=2 A=1
                """, directives);
        // The written order reads back as written.
        assertEquals(text, RuleTestCdt.toString(RuleTestCdt.parse(text, "w.cdt", null)));
    }


    /**
     * RV-O12-M-A L2a: a column pinned twice on one {@code #expectViolationAt} line kept only the
     * last value, silently; the corpus census found no such line, so the parser refuses it, as it
     * refuses a column pinned both by value and by {@code nameOnly=}.
     */
    @Test
    void aColumnPinnedTwiceIsRefused()
    {
        String message = refusal("""
                #test CORE-1 expect=violation domain=AE
                #expectViolationAt AESER=Y AESER=N""");
        assertTrue(message.contains("#expectViolationAt: AESER is pinned twice"), message);
        assertEquals(1, parse("""
                #test CORE-1 expect=violation domain=AE
                #expectViolationAt AESER=Y USUBJID=01""").getExpectedViolations().size());
    }
}
