package net.cumba.corej.core.model;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * {@link MatchDataset#instantiatesTemplate}: the qualifier is the template's text before and after
 * the {@code --} with a NON-EMPTY domain in its place (Pack CJ-2 W7, the bounds and the arithmetic
 * of the prefix / suffix test). The shipped templates ({@code SUPP--}, {@code SQ--}) carry no
 * suffix, so the suffix arithmetic is exercised by a template with text on both sides.
 */
class MatchDatasetTemplateTest
{

    /** A bare {@code --} is a template whose every non-empty qualifier is an instance. */
    @Test
    void aBareDoubleDashIsATemplateOfEveryDomain()
    {
        assertTrue(MatchDataset.instantiatesTemplate("--", "AE"));
        assertFalse(MatchDataset.instantiatesTemplate("--", ""), "an empty domain");
    }


    /**
     * Prefix and suffix both match, ignoring letter case, around a domain of one or more letters.
     */
    @Test
    void aTemplateWithASuffixMatchesTheSuffixAtTheEnd()
    {
        assertTrue(MatchDataset.instantiatesTemplate("AB--CD", "ABXCD"));
        assertTrue(MatchDataset.instantiatesTemplate("AB--CD", "abxycd"));
        assertFalse(MatchDataset.instantiatesTemplate("AB--CD", "ABCD"),
                "prefix and suffix with no domain between them");
        assertFalse(MatchDataset.instantiatesTemplate("AB--CD", "ABXCE"), "the suffix differs");
        assertFalse(MatchDataset.instantiatesTemplate("AB--CD", "AXBCD"), "the prefix differs");
    }
}
