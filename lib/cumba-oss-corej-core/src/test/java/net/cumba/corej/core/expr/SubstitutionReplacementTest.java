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
}
