package net.cumba.corej.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import net.cumba.corej.authoring.RuleDiagnostic.TextRange;
import net.cumba.corej.authoring.RuleDiagnostic.YamlPath;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * {@link YamlLocations.ValueLocation#rangeAt(int)} offset by offset, for every scalar style the
 * re-scan reproduces, and the verify-or-nothing guard for every way a re-scan can disagree with the
 * parsed text.
 *
 * <p>
 * The {@link StylesFromTheParser} cases go through {@link YamlLocations#index(String)}, so the text
 * is Jackson's. The {@link VerifyOrNothing} cases build a {@link YamlLocations.ValueLocation}
 * directly with a text the source does not hold — the shape the guard exists for (a style the
 * scanner does not reproduce): the answer is then {@code null}, or a map whose every literal
 * character is the source's own, never a shifted position.
 * </p>
 */
class YamlLocationsScalarStylesTest
{

    /**
     * The bound on one re-scan: microseconds of work, so a scan that stops advancing (an escape or
     * a fold read again and again) fails here instead of hanging the run.
     */
    private static final Duration BOUND = Duration.ofSeconds(2);

    /** {@link YamlLocations.ValueLocation#rangeAt(int)} under {@link #BOUND}. */
    private static @Nullable TextRange bounded(YamlLocations.ValueLocation aValue, int aOffset)
    {
        return assertTimeoutPreemptively(BOUND, () -> aValue.rangeAt(aOffset));
    }

    /** A value built directly on line 1, column 1, whose re-scan is bounded. */
    private record Raw(YamlLocations.ValueLocation value)
    {

        @Nullable
        TextRange rangeAt(int aOffset)
        {
            return bounded(value, aOffset);
        }
    }

    /**
     * Every offset of the value at {@code aPath}, 0 to the text's length inclusive, as
     * {@code "offset=line:column"} (or {@code offset=null}).
     */
    private static String offsets(String aDoc, String aPath)
    {
        YamlLocations.ValueLocation v = YamlLocations.index(aDoc).valueOf(YamlPath.of(aPath));
        assertNotNull(v, aPath + " is indexed");
        return offsets(v);
    }


    private static String offsets(YamlLocations.ValueLocation aValue)
    {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i <= aValue.text().length(); i++)
        {
            TextRange r = bounded(aValue, i);
            if (i > 0)
            {
                sb.append(' ');
            }
            sb.append(i).append('=')
                    .append(r == null ? "null" : r.startLine() + ":" + r.startColumn());
        }
        return sb.toString();
    }


    private static String expression(String aDoc)
    {
        return offsets(aDoc, "Check/expression");
    }


    private static String offsets(Raw aValue)
    {
        return offsets(aValue.value());
    }


    /** A value built directly on line 1, column 1 of {@code aLines}. */
    private static Raw raw(String aText, String... aLines)
    {
        return new Raw(new YamlLocations.ValueLocation(aLines, 1, 1, aText));
    }

    @Nested
    class StylesFromTheParser
    {

        @Test
        void theAccessorsAnswerTheValuesFirstToken()
        {
            YamlLocations.ValueLocation v = YamlLocations.index("Check:\n  expression: 'X'\n")
                    .valueOf(YamlPath.of("Check/expression"));
            assertNotNull(v);
            assertEquals(2, v.line());
            assertEquals(15, v.column());
            assertEquals("X", v.text());
            assertEquals("ValueLocation[2:15]", v.toString());
        }


        /** The offset just past the end is the position after the last character. */
        @Test
        void theOffsetPastTheEndIsAfterTheLastCharacter()
        {
            assertEquals("0=1:13 1=1:14 2=1:15 3=1:16 4=1:17 5=1:18 6=1:19",
                    offsets("expression: X == Y\n", "expression"));
            assertNull(
                    YamlLocations.index("Check:\n  expression: 'X'\n")
                            .valueOf(YamlPath.of("Check/expression")).rangeAt(2),
                    "two past the end");
        }


        /**
         * Flow-sequence elements on a line of their own (line 3, indented past the key): each maps
         * from its own column. Line 1 and column 1 are covered by the root-level value above and by
         * the {@code ValueLocation}s built on line 1, column 1 below.
         */
        @Test
        void flowSequenceElementsOnTheirOwnLineAreMapped()
        {
            String doc = "Check:\n  expression: [\n    X, Y]\n";
            assertEquals("0=3:5 1=3:6", offsets(doc, "Check/expression/0"));
            assertEquals("0=3:8 1=3:9", offsets(doc, "Check/expression/1"));
        }


        @Test
        void anExplicitIndentationIndicatorKeepsTheExtraIndentation()
        {
            assertEquals("0=3:5 1=3:6 2=3:7 3=3:8 4=3:9 5=3:10 6=3:11 7=3:12 8=3:13 9=3:14",
                    expression("Check:\n  expression: |2\n      X == Y\n"));
            assertEquals("0=3:5 1=3:6 2=3:7 3=3:8 4=3:9 5=3:10 6=3:11 7=3:12 8=3:13",
                    expression("Check:\n  expression: |-2\n      X == Y\n"));
            assertEquals("0=3:5 1=3:6 2=3:7 3=3:8 4=3:9 5=3:10 6=3:11 7=3:12 8=3:13 9=3:14",
                    expression("Check:\n  expression: |+2\n      X == Y\n"));
            assertEquals("0=3:4 1=3:5 2=3:6 3=3:7",
                    expression("Check:\n  expression: |1\n    X\n"));
            assertEquals("0=3:12 1=3:13 2=3:14 3=3:15",
                    expression("Check:\n  expression: >9\n" + " ".repeat(12) + "X\n"));
        }


        /** A more-indented line of a folded block keeps its breaks and its leading blanks. */
        @Test
        void aMoreIndentedFoldedLineIsNotFolded()
        {
            assertEquals("0=3:5 1=3:6 2=4:5 3=4:6 4=4:7 5=4:8 6=5:5 7=5:6 8=5:7",
                    expression("Check:\n  expression: >\n    a\n      b\n    c\n"));
        }


        /** Keep chomping: the final break, then one break per trailing empty line. */
        @Test
        void keepChompingMapsEveryTrailingBreak()
        {
            assertEquals("0=3:5 1=3:6 2=4:1 3=5:1 4=5:2",
                    expression("Check:\n  expression: |+\n    X\n\n\nNext: 1\n"));
        }


        @Test
        void leadingEmptyLinesOfABlockAreItsFirstBreaks()
        {
            assertEquals("0=3:1 1=4:1 2=5:5 3=5:6 4=5:7",
                    expression("Check:\n  expression: |\n\n\n    X\n"));
        }


        @Test
        void emptyLinesInsideABlockAreBreaks()
        {
            // literal: the break ending "a" survives, then one per empty line
            assertEquals("0=3:5 1=3:6 2=4:1 3=5:1 4=6:5 5=6:6 6=6:7",
                    expression("Check:\n  expression: |\n    a\n\n\n    b\n"));
            // folded: the break ending "a" is folded away, the empty lines stay
            assertEquals("0=3:5 1=4:1 2=5:1 3=6:5 4=6:6",
                    expression("Check:\n  expression: >-\n    a\n\n\n    b\n"));
        }


        @Test
        void aBlockWithNoContentHasNoRange()
        {
            assertEquals("0=null", expression("Check:\n  expression: |\n"));
        }


        @Test
        void emptyLinesInAQuotedScalarAreBreaks()
        {
            assertEquals("0=2:16 1=2:17 2=3:1 3=4:1 4=5:5 5=5:6 6=5:7",
                    expression("Check:\n  expression: \"ab\n\n\n    cd\"\n"));
            assertEquals("0=2:16 1=2:17 2=3:1 3=4:5 4=4:6 5=4:7",
                    expression("Check:\n  expression: 'ab\n\n    cd'\n"));
        }


        /** Trailing blanks before a fold are not content; the fold sits at the line's end. */
        @Test
        void trailingBlanksBeforeAFoldAreDropped()
        {
            assertEquals("0=2:16 1=2:17 2=2:20 3=3:5 4=3:6 5=3:7",
                    expression("Check:\n  expression: \"ab  \n    cd\"\n"));
            assertEquals("0=2:16 1=2:17 2=2:20 3=3:5 4=3:6 5=3:7",
                    expression("Check:\n  expression: 'ab  \n    cd'\n"));
            assertEquals("0=2:15 1=2:16 2=2:17 3=2:18 4=2:22 5=3:5 6=3:6",
                    expression("Check:\n  expression: X ==   \n    Y\n"));
        }


        /** Blanks that end a quoted scalar are content, up to its closing quote. */
        @Test
        void trailingBlanksInsideQuotesAreContent()
        {
            assertEquals("0=2:16 1=2:17 2=2:18 3=2:19",
                    expression("Check:\n  expression: 'X  '\n"));
            assertEquals("0=2:16 1=2:17 2=2:18 3=2:19",
                    expression("Check:\n  expression: \"X  \"\n"));
        }


        /** A doubled quote maps to its second quote. */
        @Test
        void aDoubledSingleQuoteMapsToItsSecondQuote()
        {
            assertEquals("0=2:16 1=2:18 2=2:19 3=2:20",
                    expression("Check:\n  expression: 'a''z'\n"));
        }


        /**
         * A hex escape maps every character it produces to its backslash; a two-character escape
         * maps to its second character, which is checked only where it is the produced character.
         */
        @Test
        void escapesMapOntoTheirSource()
        {
            assertEquals("0=2:16 1=2:17 2=2:21 3=2:22",
                    expression("Check:\n  expression: \"a\\x41z\"\n"));
            assertEquals("0=2:16 1=2:17 2=2:23 3=2:24",
                    expression("Check:\n  expression: \"a\\u00e9z\"\n"));
            assertEquals("0=2:16 1=2:17 2=2:17 3=2:27 4=2:28",
                    expression("Check:\n  expression: \"a\\U0001F600z\"\n"));
            assertEquals("0=2:16 1=2:18 2=2:19 3=2:20",
                    expression("Check:\n  expression: \"a\\\"z\"\n"));
            assertEquals("0=2:16 1=2:18 2=2:19 3=2:20",
                    expression("Check:\n  expression: \"a\\nz\"\n"));
            // a hex escape that ends its line, the scalar folding on
            assertEquals("0=2:16 1=2:17 2=2:21 3=3:5 4=3:6",
                    expression("Check:\n  expression: \"a\\x41\n    b\"\n"));
        }


        /** An anchor or a tag before the scalar on its line is skipped, not mapped. */
        @Test
        void aPropertyBeforeTheScalarIsSkipped()
        {
            assertEquals("0=2:18 1=2:19", expression("Check:\n  expression: &a X\n"));
            assertEquals("0=2:21 1=2:22", expression("Check:\n  expression: !!str X\n"));
            assertEquals("0=2:24 1=2:25", expression("Check:\n  expression: !!str &a X\n"));
        }


        /** An anchor or a tag that ends its line: the scalar's own line is not re-scanned. */
        @Test
        void aPropertyThatEndsItsLineHasNoRange()
        {
            assertEquals("0=null 1=null 2=null 3=null 4=null 5=null 6=null",
                    expression("Check:\n  expression: &a\n    X == Y\n"));
            assertEquals("0=null 1=null 2=null 3=null 4=null 5=null 6=null",
                    expression("Check:\n  expression: !!str\n    X == Y\n"));
        }
    }


    @Nested
    class VerifyOrNothing
    {

        @Test
        void aPositionOutsideTheSourceHasNoRange()
        {
            assertNull(new YamlLocations.ValueLocation(new String[]
            {
                    "a"
            }, 2, 1, "a").rangeAt(0), "line past the source");
            assertNull(new YamlLocations.ValueLocation(new String[]
            {
                    "ab"
            }, 1, 3, "").rangeAt(0), "column at the line's end, empty text");
            assertNull(new YamlLocations.ValueLocation(new String[]
            {
                    "ab"
            }, 1, 3, "x").rangeAt(0), "column at the line's end, a text to map");
            assertNull(raw("x", "  ").rangeAt(0), "a blank source");
        }


        /** The source's characters are compared one by one with the text, from the first. */
        @Test
        void aSourceCharacterTheTextLacksRefusesTheMap()
        {
            assertNull(raw("bc", "\"abc\"").rangeAt(0));
        }


        /**
         * CJ-2 A3: only an exact match maps anything, as the class javadoc states — a text that is
         * a PREFIX of its quoted or plain source (it ends after a non-blank character, where the
         * scan used to stop and map the prefix) is refused like every other disagreement.
         */
        @Test
        void aTextThatIsOnlyAPrefixOfItsSourceIsRefused()
        {
            assertNull(raw("ab", "\"abc\"").rangeAt(0), "double-quoted");
            assertNull(raw("ab", "'abc'").rangeAt(0), "single-quoted");
            assertNull(raw("ab", "abc").rangeAt(0), "plain");
        }


        /**
         * More source than text where the text runs out on a blank, a doubled quote, an escape or a
         * fold: refused, not truncated.
         */
        @Test
        void aQuotedSourceLongerThanTheTextIsRefused()
        {
            assertNull(raw(" ", "\"  x\"").rangeAt(0), "a second blank");
            assertNull(raw(" ", "\" b\"").rangeAt(0), "a character after the blank");
            assertNull(raw(" ", "\" \\").rangeAt(0), "an escaped break after the blank");
            assertNull(raw(" ", "\" \\q\"").rangeAt(0), "an unknown escape after the blank");
            assertNull(raw(" ", "'  x'").rangeAt(0), "single-quoted: a second blank");
            assertNull(raw(" ", "' b'").rangeAt(0), "single-quoted: a character after the blank");
            assertNull(raw(" ", "' '''").rangeAt(0),
                    "single-quoted: a doubled quote after the blank");
            assertNull(raw("ab\n", "\"ab", "", "", "cd\"").rangeAt(0), "a second empty line");
            assertNull(raw("ab\n", "'ab", "", "", "cd'").rangeAt(0),
                    "single-quoted: a second empty line");
        }


        @Test
        void aQuotedScalarThatRunsOutOfSourceIsRefused()
        {
            assertNull(raw("ab x", "\"ab", "").rangeAt(0), "only empty lines follow");
            assertNull(raw("ab x", "\"ab").rangeAt(0), "no line follows");
            assertNull(raw("abc", "\"ab\\").rangeAt(0), "an escaped break on the last line");
            assertNull(raw("abX", "\"ab\\", "   ").rangeAt(0),
                    "an escaped break onto a blank line");
        }


        /** A quoted scalar whose source never closes its quote is refused. */
        @Test
        void aQuotedScalarWithoutItsClosingQuoteIsRefused()
        {
            assertNull(raw("ab", "\"ab").rangeAt(0), "double-quoted");
            assertNull(raw("ab", "'ab").rangeAt(0), "single-quoted");
        }


        /**
         * A single-quoted scalar ends at a quote that is not the first of a doubled one, whatever
         * follows it.
         */
        @Test
        void aSingleQuotedScalarEndsAtAnUndoubledQuote()
        {
            assertEquals("0=1:2 1=1:3 2=1:4", offsets(raw("ab", "'ab':")));
            assertEquals("0=1:2 1=1:3 2=1:4", offsets(raw("ab", "'ab'")));
            assertNull(raw("ab", "'ab''").rangeAt(0), "a doubled quote continues the scalar");
        }


        /** A plain scalar may end at a key's {@code ":"} — before a blank or the line's end. */
        @Test
        void aPlainScalarEndsAtAKeyIndicator()
        {
            assertEquals("0=1:1 1=1:2 2=1:3", offsets(raw("ab", "ab: 1")));
            assertEquals("0=1:1 1=1:2 2=1:3", offsets(raw("ab", "ab:")));
            assertEquals("0=1:1 1=1:2 2=1:3", offsets(raw("ab", "ab, c")));
            assertNull(raw("ab", "ab:c").rangeAt(0), "a ':' inside the scalar");
        }


        /**
         * Two escapes in a row each map to their own source; an escape the text disagrees with, one
         * that is not an escape at all, or a hex escape that names no code point refuses the map
         * even before the text is complete.
         */
        @Test
        void escapesAreReadOnceEach()
        {
            assertEquals("0=1:3 1=1:5 2=1:6", offsets(raw("\n\n", "\"\\n\\n\"")));
            assertNull(raw("\uD83D\uD83D\uDE00", "\"\\U0001F600\"").rangeAt(0),
                    "the second half of a surrogate pair the text lacks");
            assertNull(raw("A", "\"\\q\"").rangeAt(0), "an unknown escape");
            assertNull(raw("A", "\"\\xZZ\"").rangeAt(0), "not hex");
            assertNull(raw("A", "\"\\U00110000\"").rangeAt(0), "not a code point");
        }


        @Test
        void aBadHexEscapeIsRefused()
        {
            assertNull(raw("A", "\"\\x4").rangeAt(0), "too few digits");
            assertNull(raw(" ", "\" \\x4").rangeAt(0), "too few digits after the text");
            assertNull(raw(" ", "\" \\xZZ\"").rangeAt(0), "not hex");
            assertNull(raw(" ", "\" \\U00110000\"").rangeAt(0), "not a code point");
            assertNull(raw(" ", "\" \\x41\"").rangeAt(0), "a character past the text");
            assertNull(raw("\uD83D", "\"\\U0001F600\"").rangeAt(0), "half a surrogate pair");
        }


        /** A plain scalar's line ends at a {@code " #"} comment. */
        @Test
        void aCommentIsNotPlainContent()
        {
            assertNull(raw("X #c", "X #c").rangeAt(0));
            // a '#' that opens the line's content is not a comment marker
            assertEquals(TextRange.at(2, 3, 1), raw("ab #c", "ab", "  #c").rangeAt(3));
        }


        /**
         * A fold that lands back on an earlier line would re-emit it: the text {@code "abab"} is
         * not {@code "ab"} said twice.
         */
        @Test
        void aPlainScalarIsNeverReadTwice()
        {
            assertNull(raw("abab", "ab").rangeAt(2), "no line to fold onto");
            assertNull(raw("abab", "ab", "cd").rangeAt(2), "the fold's space is not the text's");
            assertNull(raw("abab", "ab", "", "cd").rangeAt(2),
                    "the fold's break is not the text's");
            assertNull(raw("ab\n", "ab", "", "", "cd").rangeAt(0), "a second empty line");
        }


        /** A text that ends with a fold's last break is mapped up to its length. */
        @Test
        void aPlainTextEndingOnAFoldIsMapped()
        {
            assertEquals("0=1:1 1=1:2 2=2:1 3=2:2", offsets(raw("ab\n", "ab", "", "cd")));
        }


        /** A block's content indentation is its first content line's, even column 1. */
        @Test
        void aBlockMayBeIndentedByNothing()
        {
            assertEquals("0=2:1 1=2:2 2=2:3", offsets(raw("X\n", "|", "X", " Y")));
        }


        @Test
        void aBlockSourceThatDisagreesWithTheTextIsRefused()
        {
            assertNull(raw("a\n", "|", " a", "", "", " b").rangeAt(0),
                    "an empty line past the text");
            assertNull(raw("\n", "|", "", "", " a").rangeAt(0),
                    "a leading empty line past the text");
            assertNull(raw("ab", ">", " a", " b").rangeAt(0), "a fold the text lacks");
            assertNull(raw("ab", "|", " a", "", " b").rangeAt(0), "a break the text lacks");
            assertNull(raw("X\n\n\n\n", "|+", " X", "", "").rangeAt(0), "more breaks than lines");
        }


        /** A content character, a final break or a trailing break the text does not hold. */
        @Test
        void aMismatchInsideTheContentIsRefused()
        {
            assertNull(raw("ab", "ax").rangeAt(0), "plain");
            assertNull(raw("ab", "|", " ax").rangeAt(0), "block content");
            assertNull(raw("ab", "|", " a").rangeAt(0), "block final break");
            assertNull(raw("a\nb", "|", " a", "").rangeAt(0), "block trailing break");
        }
    }
}
