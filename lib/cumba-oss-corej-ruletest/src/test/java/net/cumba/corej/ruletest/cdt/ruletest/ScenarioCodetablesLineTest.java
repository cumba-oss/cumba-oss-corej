package net.cumba.corej.ruletest.cdt.ruletest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import net.cumba.cdisc.metadata.store.CodetableRole;
import org.junit.jupiter.api.Test;

/**
 * {@link ScenarioCodetables#parse} on the tokens of one {@code #codetable} line, and
 * {@link ScenarioCodetables#spell} of a line: the list-item reader at its edges (a leading or
 * trailing comma, an escape, a backslash ending an unterminated quoted item) and the writer quoting
 * an item on its own wherever the special character stands. Every parse is bounded: the item scan
 * is a hand-written loop, so a scan that stops advancing fails here instead of hanging.
 */
class ScenarioCodetablesLineTest
{

    private static ScenarioCodetables.Line parse(String... aTokens)
    {
        List<String> tokens = new ArrayList<>(List.of("codetable"));
        tokens.addAll(List.of(aTokens));
        return assertTimeoutPreemptively(Duration.ofSeconds(2),
                () -> ScenarioCodetables.parse(tokens));
    }


    private static String refusal(String... aTokens)
    {
        return assertThrows(IllegalArgumentException.class, () -> parse(aTokens)).getMessage();
    }


    /** A line with the given {@code terms=} list spelling, every other key valid. */
    private static ScenarioCodetables.Line withTerms(String aTerms)
    {
        return parse("DD", "edition=2023-06-30", "domain=DD", "key=DDTESTCD", "value=XXTEST2",
                "codelist=C66742", "terms=" + aTerms);
    }


    private static String termsRefusal(String aTerms)
    {
        return assertThrows(IllegalArgumentException.class, () -> withTerms(aTerms)).getMessage();
    }


    /** The id alone is a line with its keys missing, not a line without its id. */
    @Test
    void anIdWithoutKeysMissesItsKeys()
    {
        assertEquals("#codetable: missing required edition=", refusal("DD"));
        assertEquals("#codetable: expected key=value, got '=2023-06-30'",
                refusal("DD", "=2023-06-30"), "a token with no key before its '='");
    }


    @Test
    void listItemsAreSplitOnCommasAndQuotedItemsReadTheirEscapes()
    {
        assertEquals(List.of("N", "U", "Y"), withTerms("N,U,Y").terms());
        assertEquals(List.of("a\"b", "N"), withTerms("\"a\\\"b\",N").terms());
        assertEquals(List.of("Q AXIS, LEFT", "OTHER"), withTerms("\"Q AXIS, LEFT\",OTHER").terms());
    }


    @Test
    void anEmptyItemAtEitherEndIsRefused()
    {
        assertEquals("#codetable: an empty item in 'N,'", termsRefusal("N,"));
        assertEquals("#codetable: an empty item in ',N'", termsRefusal(",N"));
    }


    /** A backslash that ends the list escapes nothing: the quoted item is unterminated. */
    @Test
    void aBackslashEndingAQuotedItemLeavesItUnterminated()
    {
        assertEquals("#codetable: an unterminated quoted item in '\"ab\\'", termsRefusal("\"ab\\"));
    }


    /**
     * The writer quotes an item holding a comma, a quote, a backslash or an outer space on its own
     * — wherever the character stands, its first position included — so the list reads back as
     * written.
     */
    @Test
    void theWriterQuotesAnItemWhateverPositionItsSpecialCharacterHolds()
    {
        for (String term : List.of(",A", "\"A", "\\A", " A"))
        {
            ScenarioCodetables.Line line = new ScenarioCodetables.Line("DD", "2023-06-30", "DD",
                    List.of("DDTESTCD"), List.of("XXTEST2"), "C66742", List.of(term, "N"),
                    CodetableRole.RESULT);
            String spelled = ScenarioCodetables.spell(line);
            String own = "\"" + term.replace("\\", "\\\\").replace("\"", "\\\"") + "\",N";
            String terms = "\"" + own.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
            assertEquals("#codetable DD edition=2023-06-30 domain=DD key=DDTESTCD value=XXTEST2"
                    + " codelist=C66742 terms=" + terms, spelled, term);
            assertEquals(List.of(term, "N"), withTerms(own).terms(), "reads back: " + term);
        }
    }
}
