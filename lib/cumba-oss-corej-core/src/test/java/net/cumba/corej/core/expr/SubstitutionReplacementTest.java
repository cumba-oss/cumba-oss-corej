package net.cumba.corej.core.expr;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * The load-time replacement check's group-count refusal: the message is a load error (exact text),
 * so the group count it names is spelled in the singular for one group and in the plural otherwise.
 */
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
}
