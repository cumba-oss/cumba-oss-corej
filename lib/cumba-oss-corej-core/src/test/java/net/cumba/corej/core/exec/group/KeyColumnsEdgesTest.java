package net.cumba.corej.core.exec.group;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.regex.Pattern;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.GroupKeyPolicy;
import net.cumba.datatable.values.MissingValue;
import org.junit.jupiter.api.Test;

/**
 * Literal pins of the {@link KeyColumns} columns where {@code GroupIndexTest}'s reader-independence
 * comparison is blind (both sides fold through the very same column): the raw blankness a FOLDED
 * column keeps per policy, its fold-id identity, and that each column's hash discriminates distinct
 * components (direct, missing and slow), so distinct keys never share a probe chain by
 * construction.
 */
class KeyColumnsEdgesTest
{

    /** One STRING column: a present text, whitespace, empty, a missing, another text. */
    private static IDataTable strings()
    {
        return GroupingFixtures.table("K", new String[]
        {
                "S"
        }, new DataValueType[]
        {
                DataValueType.STRING
        }, new Object[]
        {
                "A1", "  ", "", MissingValue.MIS, "B2", "A7"
        });
    }


    private static KeyColumn foldedLetter()
    {
        return KeyColumns.of(strings(), 6, new int[]
        {
                0
        }, new Pattern[]
        {
                Pattern.compile("[A-Z]")
        }, "test")[0];
    }


    /**
     * A folded column answers blankness on the RAW cell: empty and missing are blank under every
     * policy, whitespace-only only under a whitespace-blank policy, a present text never.
     */
    @Test
    void aFoldedColumnKeepsTheRawBlankness()
    {
        KeyColumn c = foldedLetter();
        GroupKeyPolicy ws = GroupKeyPolicy.COALESCE_COMPONENT;
        GroupKeyPolicy empty = GroupKeyPolicy.DROP_MISSING_KEYS;
        boolean[] underWs = new boolean[6];
        boolean[] underEmpty = new boolean[6];
        for (int r = 0; r < 6; r++)
        {
            underWs[r] = c.blank(r, ws);
            underEmpty[r] = c.blank(r, empty);
        }
        assertArrayEquals(new boolean[]
        {
                false, true, true, true, false, false
        }, underWs, "MISSING_OR_WHITESPACE");
        assertArrayEquals(new boolean[]
        {
                false, false, true, true, false, false
        }, underEmpty, "MISSING_OR_EMPTY");
    }


    /**
     * A folded column's identity is the fold: {@code A1} and {@code A7} fold to {@code A} and are
     * one component, {@code B2} is another; the fold id is the hash, so different folds hash apart.
     */
    @Test
    void aFoldedColumnsIdentityIsItsFold()
    {
        KeyColumn c = foldedLetter();
        assertTrue(c.same(0, 5), "A1 ~ A7");
        assertFalse(c.same(0, 4), "A1 vs B2");
        assertEquals(c.hash(0), c.hash(5));
        assertNotEquals(c.hash(0), c.hash(4), "different folds hash apart");
        GroupIndex index = GroupIndex.build(6, new KeyColumn[]
        {
                c
        }, null);
        assertEquals(index.groupOf(0), index.groupOf(5));
        assertNotEquals(index.groupOf(0), index.groupOf(4));
    }


    /** The direct reader's hash tells distinct texts and distinct missing kinds apart. */
    @Test
    void theDirectHashDiscriminatesTextsAndMissingKinds()
    {
        IDataTable t = GroupingFixtures.table("K", new String[]
        {
                "S"
        }, new DataValueType[]
        {
                DataValueType.STRING
        }, new Object[]
        {
                "A", "B", MissingValue.MIS, MissingValue.MIS_A
        });
        assertEquals("direct", KeyColumns.kindOf(t.reader(0)), "the fixture reads directly");
        KeyColumn c = KeyColumns.of(t, 4, new int[]
        {
                0
        }, null, "test")[0];
        assertNotEquals(c.hash(0), c.hash(1), "A vs B");
        assertNotEquals(c.hash(2), c.hash(3), "MIS vs MIS_A");
    }


    /** The slow reader's hash (the boxed key identity's) tells distinct texts apart. */
    @Test
    void theSlowHashDiscriminatesTexts()
    {
        IDataTable slow = GroupIndexTest.slowView(strings());
        assertEquals("slow", KeyColumns.kindOf(slow.reader(0)), "the view reads the slow way");
        KeyColumn c = KeyColumns.of(slow, 6, new int[]
        {
                0
        }, null, "test")[0];
        assertNotEquals(c.hash(0), c.hash(4), "A1 vs B2");
        assertEquals(c.hash(0), KeyColumns.of(slow, 6, new int[]
        {
                0
        }, null, "test")[0].hash(0), "a stable hash");
    }

}
