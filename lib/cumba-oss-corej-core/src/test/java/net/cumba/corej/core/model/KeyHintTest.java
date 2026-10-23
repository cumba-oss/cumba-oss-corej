package net.cumba.corej.core.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * {@link KeyHint}: the <i>did you mean</i> hint of the unknown-key load errors. The distance is the
 * optimal-string-alignment edit distance capped at 2; the border row and column of its table are
 * what make a drop or an insert at the very START of a key cost one edit.
 */
class KeyHintTest
{

    @Test
    void anEditAtTheStartOfEitherKeyCostsOneEdit()
    {
        assertEquals(1, KeyHint.editDistance("x", ""), "one character dropped");
        assertEquals(1, KeyHint.editDistance("", "x"), "one character added");
        assertEquals(1, KeyHint.editDistance("xoutcome", "outcome"), "a leading character dropped");
        assertEquals(1, KeyHint.editDistance("outcome", "xoutcome"), "a leading character added");
        assertEquals(1, KeyHint.editDistance("ab", "b"));
        assertEquals(1, KeyHint.editDistance("b", "ab"));
    }


    @Test
    void theDistanceCountsEachKindOfEditAndIsCappedAtTwo()
    {
        assertEquals(0, KeyHint.editDistance("", ""));
        assertEquals(0, KeyHint.editDistance("outcome", "outcome"));
        assertEquals(1, KeyHint.editDistance("outcom", "outcome"), "dropped at the end");
        assertEquals(1, KeyHint.editDistance("mesage", "message"), "dropped inside");
        assertEquals(1, KeyHint.editDistance("versoin", "version"), "transposed");
        assertEquals(1, KeyHint.editDistance("versiin", "version"), "changed");
        assertEquals(2, KeyHint.editDistance("vrsoin", "version"), "two edits");
        assertEquals(2, KeyHint.editDistance("a", "abcd"), "lengths three apart");
    }


    @Test
    void aLeadingTypoIsHinted()
    {
        Set<String> bound = Set.of("Outcome", "Check");
        assertEquals("Outcome", KeyHint.nearest("Xoutcome", bound, Set.of(), Set.of()));
        assertEquals("Outcome", KeyHint.nearest("utcome", bound, Set.of(), Set.of()));
        assertEquals("; did you mean 'Check'?", KeyHint.clause("hCeck", bound, Set.of(), Set.of()));
        assertNull(KeyHint.nearest("Unrelated", bound, Set.of(), Set.of()));
    }
}
