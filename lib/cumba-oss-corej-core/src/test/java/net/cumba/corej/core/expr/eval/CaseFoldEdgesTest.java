package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Edge pins for {@link CaseFold}: the upper fold of a key component (a text, a nested tuple, a set
 * of them), and {@link CaseFold.Members}' table — sized for its members and probed on the fly below
 * the fast limit, where a hash hit is confirmed text for text (two texts of one hash, of equal or
 * of different length, are not one member).
 */
class CaseFoldEdgesTest
{

    /** A text component folds to upper case, a tuple component by component, nested included. */
    @Test
    void foldComponentFoldsTextsAndTuples()
    {
        assertEquals("AB", CaseFold.foldComponent("ab"));
        assertEquals(List.of("A", List.of("B", 7L)),
                CaseFold.foldComponent(List.of("a", List.of("b", 7L))));
        assertEquals(7L, CaseFold.foldComponent(7L));
    }


    /** A set of components folds member for member; an absent source stays absent. */
    @Test
    void foldComponentsFoldsEachMember()
    {
        assertEquals(Set.of("A", "B"), CaseFold.foldComponents(Set.of("a", "B")));
        assertNull(CaseFold.foldComponents((Set<?>) null));
    }


    /** A members table holds every member and answers them all, promptly. */
    @Test
    void membersTableHoldsEveryMember()
    {
        CaseFold.Members members = assertTimeoutPreemptively(Duration.ofSeconds(2),
                () -> CaseFold.Members.ofStrings(List.of("A", "B", "C"), true));
        assertTimeoutPreemptively(Duration.ofSeconds(2), () ->
        {
            assertTrue(members.containsRaw("a"));
            assertTrue(members.containsRaw("c"));
            assertFalse(members.containsRaw("d"));
        });
    }


    /**
     * {@code "\u0000a"} folds to a text whose hash is {@code "A"}'s, yet it is longer: no member.
     */
    @Test
    void hashHitOfAnotherLengthIsNoMember()
    {
        assertEquals("A".hashCode(), "\u0000A".hashCode());
        CaseFold.Members members = CaseFold.Members.ofStrings(List.of("A"), true);
        assertFalse(members.containsRaw("\u0000a"));
        assertTrue(members.containsRaw("a"));
    }


    /**
     * {@code "b@"} folds to {@code "B@"}, whose hash is {@code "A_"}'s ((+1, -31) on neighbouring
     * characters), yet the texts differ: no member.
     */
    @Test
    void hashHitOfAnotherTextIsNoMember()
    {
        assertEquals("A_".hashCode(), "B@".hashCode());
        CaseFold.Members members = CaseFold.Members.ofStrings(List.of("A_"), true);
        assertFalse(members.containsRaw("b@"));
        assertTrue(members.containsRaw("a_"));
    }
}
