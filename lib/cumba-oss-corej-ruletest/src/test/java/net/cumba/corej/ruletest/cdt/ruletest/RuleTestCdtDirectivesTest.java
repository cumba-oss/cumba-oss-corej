package net.cumba.corej.ruletest.cdt.ruletest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * {@link RuleTestCdt#DIRECTIVES}, the one source of the directive set
 * ({@code PLAN-feature-rule-editor-extras} RX1, RV-O12-H2 / M1): the parser's dispatch is gated by
 * the list in both directions, and the unknown-directive message lists every entry.
 */
class RuleTestCdtDirectivesTest
{

    private static final String DATASET = """
            dataset AE
            col A
            ---
            x
            ---
            """;

    /** The sidecars the include directives name, served by the test's resolver. */
    private static final Map<String, String> SIDECARS = Map.of("lib.yaml", """
            domains:
              AE:
                variable-metadata:
                  A: { role: "Topic" }
            """, "define.yaml", """
            domains:
              AE:
                variable-metadata:
                  A: { label: "A label" }
            """);

    /**
     * One minimal scenario per directive: its {@code expect=} verdict and its directive lines. A
     * directive's own line comes last, after any line it depends on ({@code #codetable} needs a
     * {@code #library-ref}).
     */
    private static final Map<String, List<String>> MINIMAL = minimal();

    private static Map<String, List<String>> minimal()
    {
        Map<String, List<String>> m = new LinkedHashMap<>();
        m.put("test", List.of("violation"));
        m.put("note", List.of("violation", "#note \"why this scenario exists\""));
        m.put("library", List.of("violation", "#library standard=sdtmig version=3-4"));
        m.put("library-include", List.of("violation", "#library-include lib.yaml"));
        m.put("library-ref", List.of("violation", "#library-ref standard=sdtmig version=3-4"));
        m.put("codetable",
                List.of("violation",
                        "#library-ref standard=sdtmig version=3-4 ct=sdtmct-2026-03-27",
                        "#codetable DD edition=2023-06-30 domain=DD key=DDTESTCD value=XXTEST"
                                + " codelist=C127262 terms=*"));
        m.put("define", List.of("violation", "#define variable-metadata AE A label=\"A label\""));
        m.put("define-include", List.of("violation", "#define-include define.yaml"));
        m.put("expectViolationCount", List.of("violation", "#expectViolationCount 1"));
        m.put("expectViolationAt", List.of("violation", "#expectViolationAt row=1"));
        m.put("dictionaries", List.of("violation", "#dictionaries dummy"));
        m.put("runLevel", List.of("violation", "#runLevel Info"));
        m.put("define-xml", List.of("violation", "#define-xml define.xml"));
        m.put("ct-packages", List.of("violation", "#ct-packages sdtmct-2023-12-15"));
        m.put("ct-available", List.of("violation", "#ct-available none"));
        m.put("expect-abort", List.of("skipped", "#expect-abort \"sdtmct-2023-12-15\""));
        m.put("expect-execution-error",
                List.of("executionError", "#expect-execution-error \"Cardinality\""));
        m.put("expect-skip-reason", List.of("skipped", "#expect-skip-reason \"AESTDTC\""));
        m.put("expect-ct-mismatch",
                List.of("violation", "#expect-ct-mismatch \"define declares sdtmct-2023-12-15\""));
        m.put("run-product", List.of("violation", "#run-product sdtmig/3-4"));
        m.put("use-case", List.of("violation", "#use-case INDH"));
        m.put("collected-dates", List.of("violation", "#collected-dates layout=DD.MM.YYYY"));
        m.put("reported-absent", List.of("violation", "#reported-absent DM"));
        m.put("absent", List.of("skipped", "#expect-skip-reason \"dataset EX is not in the study\"",
                "#absent EX"));
        return m;
    }


    private static String scenario(List<String> aSpec)
    {
        StringBuilder sb = new StringBuilder("#!RuleTest\n#test CORE-1 expect=")
                .append(aSpec.getFirst()).append(" domain=AE\n");
        for (String line : aSpec.subList(1, aSpec.size()))
        {
            sb.append(line).append('\n');
        }
        return sb.append(DATASET).toString();
    }


    private static RuleTestScenario parse(String aContent)
    {
        return RuleTestCdt.parse(aContent, "t",
                path -> SIDECARS.containsKey(path)
                        ? new ByteArrayInputStream(
                                SIDECARS.get(path).getBytes(StandardCharsets.UTF_8))
                        : null);
    }


    /**
     * RV-O12-M1: the message's literal named 21 directives; {@code #expectViolationCount} and
     * {@code #expectViolationAt} were missing. It is built from the list now and names all of them,
     * in the list's order.
     */
    @Test
    void theUnknownDirectiveMessageNamesEveryDirective()
    {
        String message = assertThrows(RuleTestCdtException.class,
                () -> parse(scenario(List.of("violation", "#frobnicate yes")))).getMessage();
        assertTrue(message.contains("unknown directive: #frobnicate"), message);
        assertTrue(message.contains("#expectViolationCount"), message);
        assertTrue(message.contains("#expectViolationAt"), message);
        int at = -1;
        for (String keyword : RuleTestCdt.DIRECTIVES)
        {
            int next = message.indexOf(
                    "#" + keyword + (keyword.equals(RuleTestCdt.DIRECTIVES.getLast()) ? ")" : ","),
                    at + 1);
            assertTrue(next > at, () -> "#" + keyword + " in list order: " + message);
            at = next;
        }
    }


    /**
     * The gate, as far as a test can hold it: every listed keyword reaches a case (a minimal
     * scenario using it parses; a list entry without a case throws {@link IllegalStateException}
     * and reds here), and the minimal-scenario roster equals the list, so a keyword added to the
     * list without a minimal scenario reds here too. A case added to the {@code switch} without a
     * list entry is unreachable (refused as unknown): it reds only through its own scenario tests,
     * not here.
     */
    @Test
    void everyDirectiveParsesInAMinimalScenario()
    {
        assertEquals(RuleTestCdt.DIRECTIVES, List.copyOf(MINIMAL.keySet()),
                "one minimal scenario per directive, in the list's order");
        List<String> failures = new ArrayList<>();
        for (Map.Entry<String, List<String>> e : MINIMAL.entrySet())
        {
            try
            {
                assertNotNull(parse(scenario(e.getValue())));
            }
            catch (RuntimeException ex)
            {
                failures.add("#" + e.getKey() + ": " + ex);
            }
        }
        assertEquals(List.of(), failures);
    }


    @Test
    void theListHoldsNoDuplicateAndNoReservedKeyword()
    {
        assertEquals(RuleTestCdt.DIRECTIVES.size(),
                RuleTestCdt.DIRECTIVES.stream().distinct().count());
        assertEquals(24, RuleTestCdt.DIRECTIVES.size());
        for (String reserved : List.of("setup", "teardown"))
        {
            assertFalse(RuleTestCdt.DIRECTIVES.contains(reserved), reserved);
            String message = assertThrows(RuleTestCdtException.class,
                    () -> parse(scenario(List.of("violation", "#" + reserved + " x"))))
                            .getMessage();
            assertTrue(message.contains("reserved for a future version"), message);
        }
    }
}
