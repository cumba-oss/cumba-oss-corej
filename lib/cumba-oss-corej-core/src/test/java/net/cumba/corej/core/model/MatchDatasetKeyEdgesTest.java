package net.cumba.corej.core.model;

import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

/**
 * {@link MatchDataset} key edges: an entry declaring no keys answers {@code null} for both sides
 * (the historical accessor's contract, not an empty list).
 */
class MatchDatasetKeyEdgesTest
{

    @Test
    void anEntryWithoutKeysAnswersNullForBothSides()
    {
        MatchDataset entry = new MatchDataset();
        assertNull(entry.getKeys());
        assertNull(entry.getRightKeys());
    }
}
