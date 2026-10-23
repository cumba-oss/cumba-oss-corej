package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;

import net.cumba.corej.core.expr.eval.IsoDateBounds;
import org.junit.jupiter.api.Test;

/**
 * CJ-2 W6 (LOGIC / NULL): {@link Extremes.DateExtreme}'s precise mode ({@code ties="precise"}) fed
 * hand-built hulls through its test seam — the refined tie-break of a max and the T11 bookkeeping
 * of the undetermined candidates that may block the refined value. The labels stand for raw cells;
 * the hulls are what the accumulator ranks.
 */
class ExtremesDateExtremeReachTest
{

    private static IsoDateBounds.Hull determined(String lower, String upper)
    {
        return new IsoDateBounds.Hull(lower, upper, true);
    }


    private static IsoDateBounds.Hull undetermined(String lower, String upper)
    {
        return new IsoDateBounds.Hull(lower, upper, false);
    }


    /** A precise max over the hull winner {@code A} [06-01, 06-30] and the atom {@code B} 06-25. */
    private static Extremes.DateExtreme preciseMaxOverAAndB()
    {
        Extremes.DateExtreme max = new Extremes.DateExtreme(true, false, true);
        max.add("A", determined("2012-06-01", "2012-06-30"));
        max.add("B", determined("2012-06-25", "2012-06-25"));
        return max;
    }


    /**
     * DT1 (a) for a max: on an equal lower bound the EARLIER upper refines — the narrower hull —
     * whatever the texts' lengths (the text key decides only an equal hull).
     */
    @Test
    void aMaxRefinesOnAnEqualLowerByTheEarlierUpper()
    {
        Extremes.DateExtreme max = new Extremes.DateExtreme(true, false, true);
        max.add("WIDE-LONGER-TEXT", determined("2012-06-30", "2012-06-30T23:59"));
        max.add("N", determined("2012-06-30", "2012-06-30T12:00"));
        assertEquals("N", max.result());
    }


    /** Control: with no undetermined candidate the refined atom answers. */
    @Test
    void withoutUndeterminedCandidatesTheRefinedAtomAnswers()
    {
        assertEquals("B", preciseMaxOverAAndB().result());
    }


    /**
     * T11: a second-best undetermined candidate whose upper bound passes the atom's lower bound
     * could be later than the atom, so the refined value is blocked and the hull winner answers.
     */
    @Test
    void aSecondBestUndeterminedCandidateBlocksTheAtom()
    {
        Extremes.DateExtreme max = preciseMaxOverAAndB();
        max.add("U1", undetermined("2012-06-01", "2012-06-30"));
        max.add("U2", undetermined("2012-06-10", "2012-06-28"));
        assertEquals("A", max.result());
    }


    /**
     * T11, a better undetermined candidate after a worse one: it takes the best slot (the worse one
     * becomes the second best), and as it starts after the winner's lower bound it does not contain
     * the winner and reaches past the atom — the atom is blocked.
     */
    @Test
    void aLaterBetterUndeterminedCandidateTakesTheBestSlot()
    {
        Extremes.DateExtreme max = preciseMaxOverAAndB();
        max.add("ULOW", undetermined("2012-06-01", "2012-06-20"));
        max.add("UHIGH", undetermined("2012-06-10", "2012-06-30"));
        assertEquals("A", max.result());
    }


    /**
     * T11: a later undetermined candidate better than the current second best replaces it — so the
     * second best is the 06-28 one, which passes the atom and blocks it.
     */
    @Test
    void aBetterSecondBestReplacesTheEarlierOne()
    {
        Extremes.DateExtreme max = preciseMaxOverAAndB();
        max.add("U1", undetermined("2012-06-01", "2012-06-30"));
        max.add("U2", undetermined("2012-06-01", "2012-06-20"));
        max.add("U3", undetermined("2012-06-10", "2012-06-28"));
        assertEquals("A", max.result());
    }
}
