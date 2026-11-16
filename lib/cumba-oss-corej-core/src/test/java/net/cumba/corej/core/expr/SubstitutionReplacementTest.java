package net.cumba.corej.core.expr;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * The load-time replacement check's group-count refusal: the message is a load error (exact text),
 * so the group count it names is spelled in the singular for one group and in the plural otherwise.
 */
@Timeout(value = 3, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class SubstitutionReplacementTest
{

    @Test
    void aGroupNumberBeyondThePatternNamesTheGroupCountInTheSingularAndThePlural()
    {
        assertEquals("the replacement refers to $1 but the pattern defines 0 groups",
                SubstitutionReplacement.problem(Pattern.compile("abc"), "$1"));
        assertEquals("the replacement refers to $2 but the pattern defines 1 group",
                SubstitutionReplacement.problem(Pattern.compile("(a)bc"), "x$2"));
        assertEquals("the replacement refers to $3 but the pattern defines 2 groups",
                SubstitutionReplacement.problem(Pattern.compile("(a)(b)c"), "$3"));
        // the control: a group the pattern defines resolves
        assertNull(SubstitutionReplacement.problem(Pattern.compile("(a)bc"), "$1"));
    }


    /**
     * Every other refusal names its defect (Pack CJ-2 W5, the RETVAL rows of {@code problem}): a
     * dangling backslash, a bare or a non-reference {@code $}, an unclosed or an unknown
     * {@code ${name}} — and an escaped dollar and a known named group resolve.
     */
    @Test
    void eachDefectOfTheReplacementIsNamed()
    {
        Pattern named = Pattern.compile("(?<y>a)bc");
        assertEquals("the replacement ends with a dangling backslash",
                SubstitutionReplacement.problem(named, "x\\"));
        assertEquals("the replacement has a bare '$' (write \\$ for a literal dollar)",
                SubstitutionReplacement.problem(named, "x$"));
        assertEquals("the replacement's '${' is not closed",
                SubstitutionReplacement.problem(named, "${y"));
        assertEquals("the replacement refers to ${z} but the pattern defines no group of that name",
                SubstitutionReplacement.problem(named, "${z}"));
        assertEquals("the replacement has a '$' that starts no group reference (write \\$ for"
                + " a literal dollar)", SubstitutionReplacement.problem(named, "$x"));
        assertNull(SubstitutionReplacement.problem(named, "\\$${y}"));
    }


    /**
     * A group number extends over the DIGITS that follow it only: the character after the number is
     * scanned on its own, so a bare {@code $} or a dangling backslash right behind a group
     * reference is still named — also behind a pattern with enough groups that the character's code
     * would read as a valid wider group number.
     */
    @Test
    void theCharacterAfterAGroupNumberIsStillScanned()
    {
        assertEquals("the replacement has a bare '$' (write \\$ for a literal dollar)",
                SubstitutionReplacement.problem(Pattern.compile("(a)"), "$1$"));
        Pattern sixty = Pattern.compile("(a)".repeat(60));
        assertEquals("the replacement ends with a dangling backslash",
                SubstitutionReplacement.problem(sixty, "$1\\"));
        assertNull(SubstitutionReplacement.problem(sixty, "$12x$1"), "two digits read as group 12");
        assertNull(SubstitutionReplacement.problem(Pattern.compile("(a)"), "$12"),
                "group 1 followed by a literal 2");
    }


    /**
     * Both ends of the digit range start a group reference (Pack CJ-2 W7, the {@code '0'} / {@code
     * '9'} bounds): {@code $0} is the whole match, which every pattern defines, and {@code $9}
     * resolves under a pattern of nine groups — neither is the "starts no group reference" refusal.
     */
    @Test
    void groupZeroAndGroupNineAreReferences()
    {
        assertNull(SubstitutionReplacement.problem(Pattern.compile("abc"), "$0"));
        assertNull(SubstitutionReplacement.problem(Pattern.compile("(a)".repeat(9)), "x$9y"));
        assertEquals("the replacement refers to $9 but the pattern defines 8 groups",
                SubstitutionReplacement.problem(Pattern.compile("(a)".repeat(8)), "$9"));
    }


    /**
     * A group number widened over several digits ends the scan behind its last digit (Pack CJ-2 W7,
     * the scan's progress): under a pattern of 120 groups {@code $111} is one reference — the scan
     * terminates and finds nothing wrong, with a bare {@code $} after it still named.
     */
    @Test
    void aThreeDigitGroupNumberIsScannedOnce()
    {
        Pattern many = Pattern.compile("(a)".repeat(120));
        assertNull(assertTimeoutPreemptively(Duration.ofSeconds(3),
                () -> SubstitutionReplacement.problem(many, "$111")));
        assertEquals("the replacement has a bare '$' (write \\$ for a literal dollar)",
                assertTimeoutPreemptively(Duration.ofSeconds(3),
                        () -> SubstitutionReplacement.problem(many, "$111$")));
    }
}
