package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * {@link IsoTimeComparison} — the {@code time}-type operator (SPEC §5.2 mirrored onto time-of-day,
 * phase 3b): the complete-vs-complete point compare at the coarser precision, the ∀-over-clipped-
 * hulls rule for hour partials, and §5.2(4)'s all-six-false verdict for unpositionable operands.
 */
class IsoTimeComparisonTest
{

    private static boolean eq(String a, String b)
    {
        return IsoTimeComparison.fires(a, b, 0, true, false);
    }


    private static boolean ne(String a, String b)
    {
        return IsoTimeComparison.fires(a, b, 0, true, true);
    }


    private static boolean lt(String a, String b)
    {
        return IsoTimeComparison.fires(a, b, -1, false, false);
    }


    private static boolean le(String a, String b)
    {
        return IsoTimeComparison.fires(a, b, -1, true, false);
    }


    private static boolean gt(String a, String b)
    {
        return IsoTimeComparison.fires(a, b, 1, false, false);
    }


    private static boolean ge(String a, String b)
    {
        return IsoTimeComparison.fires(a, b, 1, true, false);
    }


    @Test
    void completePointsCompareAtTheCoarserPrecision()
    {
        // The SPEC-CHOICE minute floor: 10:30 vs 10:30:45 is the time analogue of
        // 2012-06-15 vs 2012-06-15T14:00 — equal at the coarser precision, not a finding.
        assertTrue(eq("10:30", "10:30:45"));
        assertFalse(ne("10:30", "10:30:45"));
        assertTrue(ge("10:30", "10:30:45"));
        assertTrue(le("10:30", "10:30:45"));
        assertFalse(lt("10:30", "10:30:45"));
        assertTrue(eq("08:30:00", "08:30:00"));
        assertTrue(ne("08:30:00", "09:30:00"));
        assertTrue(lt("08:30:00", "09:30:00"));
        assertFalse(gt("08:30:00", "09:30:00"));
    }


    @Test
    void equalCompleteTimesSatisfyOrEqualOperators()
    {
        // The regression the date fast path exists for, mirrored: an equal pair must satisfy
        // >= and <=.
        assertTrue(ge("10:30", "10:30"));
        assertTrue(le("10:30", "10:30"));
        assertFalse(gt("10:30", "10:30"));
        assertFalse(lt("10:30", "10:30"));
    }


    @Test
    void hourPartialTakesTheHullRule()
    {
        // T10 spans [10:00:00, 10:59:59] (D22): nothing inside the hour is definite...
        assertFalse(eq("10", "10:30"));
        assertFalse(ne("10", "10:30"));
        assertFalse(lt("10", "10:30"));
        assertFalse(gt("10", "10:30"));
        // ...but a disjoint hour is definitely different and definitely ordered.
        assertTrue(ne("10", "11:30"));
        assertTrue(lt("10", "11:30"));
        assertTrue(gt("12", "11:30"));
        // Two equal hour partials are not definitely equal (both hulls span the hour).
        assertFalse(eq("10", "10"));
        assertFalse(ne("10", "10"));
        // ∀ boundary: every candidate of "10" is <= every candidate of "11" — adjacent hours.
        assertTrue(le("10", "11"));
        assertFalse(ge("10", "11"));
    }


    @Test
    void offsetsNormaliseBeforeComparing()
    {
        // D25 on the time family: 13:30+02:00 is 11:30Z.
        assertTrue(eq("13:30+02:00", "11:30"));
        assertTrue(eq("13:30:00+02:00", "T11:30:00Z"));
        assertFalse(ne("13:30+02:00", "11:30"));
    }


    @Test
    void unpositionableOperandsAnswerFalseOnFivePredicatesAndFireOnNotEqual()
    {
        // SPEC §5.2(4): blank, junk, out-of-range and date-shaped operands have an unbounded
        // hull, so every PREDICATE answers false. ⭐ H1b (owner, 2026-09-17): `negate` then flips
        // it, so time_not_equal_to FIRES and complementarity is broken for the order family only.
        // The time class mirrors the date class here deliberately — see IsoTimeComparison's
        // branch (4) comment for why the two must not be allowed to diverge.
        for (String junk : new String[]
        {
                "", "  ", "UNKNOWN", "25:00", "10:60", "2012-06-15T10:30"
        })
        {
            assertFalse(eq("10:30", junk), junk);
            assertTrue(ne("10:30", junk), junk);
            assertFalse(lt("10:30", junk), junk);
            assertFalse(le("10:30", junk), junk);
            assertFalse(gt("10:30", junk), junk);
            assertFalse(ge("10:30", junk), junk);
            assertFalse(eq(junk, "10:30"), junk);
            assertTrue(ne(junk, "10:30"), junk);
        }
    }


    /**
     * The hull rule's order operators keep {@code >} apart from {@code >=} and {@code <} apart from
     * {@code <=} on the boundary candidate (Pack CJ-2 W6, the {@code orEqual} survivors of
     * {@code fires}): {@code T10}'s earliest candidate 10:00 equals a 10:00 operand, its latest
     * 10:59 equals a 10:59 operand.
     */
    @Test
    void theHullRuleSeparatesTheStrictFromTheInclusiveOrderAtTheBoundary()
    {
        assertTrue(ge("10", "10:00"), "every candidate of T10 is at or after 10:00");
        assertFalse(gt("10", "10:00"), "10:00 itself is a candidate of T10");
        assertTrue(le("10", "10:59"), "every candidate of T10 is at or before 10:59");
        assertFalse(lt("10", "10:59"), "10:59 itself is a candidate of T10");
        assertTrue(le("10:00", "10"));
        assertFalse(lt("10:00", "10"));
        assertTrue(ge("10:59", "10"));
        assertFalse(gt("10:59", "10"));
    }


    /**
     * The clip precision is the finer of the two operands' tiers, the complete operand's own tier
     * included (Pack CJ-2 W6, the {@code Side.precision} survivor): 10:59:30 against {@code T10} is
     * compared at the second, where the candidate 10:59:45 lies after it — at the minute both would
     * read 10:59 and {@code >=} would hold.
     */
    @Test
    void aCompleteOperandKeepsItsOwnPrecisionAgainstAnHourPartial()
    {
        assertFalse(ge("10:59:30", "10"), "T10 holds candidates after 10:59:30");
        assertTrue(ge("11:00:00", "10"));
        assertFalse(le("10:00:30", "10"), "T10 holds candidates before 10:00:30");
        assertTrue(le("09:59:59", "10"));
    }


    /**
     * An hour partial is never equal to a point, in either operand order (Pack CJ-2 W6, the
     * {@code samePoint} survivors): its candidates span the hour, the point is only one of them —
     * the hour's first minute included.
     */
    @Test
    void anHourPartialIsNeverEqualToOneOfItsCandidates()
    {
        assertFalse(eq("10", "10:00"));
        assertFalse(eq("10:00", "10"));
        assertFalse(eq("10", "10:00:00"));
        assertFalse(eq("10:00:00", "10"));
        assertFalse(ne("10", "10:00"), "nor definitely different from it");
    }


    /**
     * {@code !=} under the hull rule needs disjoint candidate sets, and touching sets are not
     * disjoint (Pack CJ-2 W7, the BOUND row of {@code disjoint}): {@code T10}'s latest candidate
     * 10:59 equals a 10:59 operand and its earliest 10:00 a 10:00 operand, in either order.
     */
    @Test
    void touchingHullsAreNotDefinitelyDifferent()
    {
        assertFalse(ne("10", "10:59"), "10:59 is a candidate of T10");
        assertFalse(ne("10:59", "10"));
        assertFalse(ne("10:00", "10"));
        assertTrue(ne("10", "11:00"), "one minute past the hull");
        assertTrue(ne("09:59", "10"));
    }
}
