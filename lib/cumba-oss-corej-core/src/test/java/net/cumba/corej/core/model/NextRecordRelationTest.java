package net.cumba.corej.core.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * {@link NextRecordRelation}: the {@code relation=} spellings, their order in the error messages,
 * and the lookup back from a spelling.
 */
class NextRecordRelationTest
{

    @Test
    void eachRelationHasItsSpellingAndDirection()
    {
        assertEquals("==", NextRecordRelation.IDENTITY.spelling());
        assertEquals("<=", NextRecordRelation.AT_MOST.spelling());
        assertEquals(">=", NextRecordRelation.AT_LEAST.spelling());
        assertEquals(List.of(0, -1, 1), List.of(NextRecordRelation.IDENTITY.direction(),
                NextRecordRelation.AT_MOST.direction(), NextRecordRelation.AT_LEAST.direction()));
        assertEquals(List.of("==", "<=", ">=", "same_or_next_day"), NextRecordRelation.SPELLINGS);
    }


    /** EL4: the word-spelled day window has no comparison direction and is the only dayWindow(). */
    @Test
    void sameOrNextDayIsTheOnlyDayWindow()
    {
        assertEquals(NextRecordRelation.SAME_OR_NEXT_DAY,
                NextRecordRelation.fromSpelling("same_or_next_day"));
        assertEquals(0, NextRecordRelation.SAME_OR_NEXT_DAY.direction());
        for (NextRecordRelation r : NextRecordRelation.values())
        {
            assertEquals(r == NextRecordRelation.SAME_OR_NEXT_DAY, r.dayWindow(), r.name());
        }
        assertNull(NextRecordRelation.fromSpelling("SAME_OR_NEXT_DAY"), "spellings are exact");
    }


    @Test
    void aSpellingResolvesToItsRelationAndNothingElseResolves()
    {
        for (NextRecordRelation r : NextRecordRelation.values())
        {
            assertEquals(r, NextRecordRelation.fromSpelling(r.spelling()));
        }
        assertNull(NextRecordRelation.fromSpelling("="));
        assertNull(NextRecordRelation.fromSpelling(""));
        assertNull(NextRecordRelation.fromSpelling(null));
    }
}
