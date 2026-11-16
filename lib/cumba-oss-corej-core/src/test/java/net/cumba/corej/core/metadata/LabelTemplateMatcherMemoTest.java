package net.cumba.corej.core.metadata;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * {@link LabelTemplateMatch.TemplateMatcher}'s one-entry memo answers for the template it is asked
 * about: a new template recompiles, so one matcher scanning two templates in turn agrees with
 * {@link LabelTemplateMatch#matches} on each.
 */
class LabelTemplateMatcherMemoTest
{

    /** A second, different template is compiled anew; returning to the first recompiles it. */
    @Test
    void aNewTemplateIsCompiledAnew()
    {
        LabelTemplateMatch.TemplateMatcher matcher = new LabelTemplateMatch.TemplateMatcher();
        assertTrue(LabelTemplateMatch.matches("Study Day", "Study Day"), "the oracle");
        assertFalse(LabelTemplateMatch.matches("Study Day", "Analysis Value"), "the oracle");
        assertTrue(matcher.matches("Study Day", "Study Day"));
        assertFalse(matcher.matches("Study Day", "Analysis Value"));
        assertTrue(matcher.matches("Analysis Value", "Analysis Value"), "the memo is reused");
        assertTrue(matcher.matches("Study Day", "Study Day"));
    }
}
