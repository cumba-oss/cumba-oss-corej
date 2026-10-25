package net.cumba.corej.core.expr.eval;

import java.util.BitSet;

/**
 * The complement of a predicate's rows over a run — how the tests of a retired negative twin
 * ({@code does_not_contain}, {@code is_not_integer}, … {@code PLAN-language-retirements}) read its
 * replacement {@code not <positive>(…)}, a structural flip of the positive's answer.
 */
public final class TestBitSets
{

    private TestBitSets()
    {
    }


    /**
     * {@code bits} flipped over {@code [0, rowCount)}, as {@code not} answers.
     *
     * @param bits
     *            the positive's rows
     * @param rowCount
     *            the run's row count
     * @return a new set
     */
    public static BitSet complement(BitSet bits, int rowCount)
    {
        BitSet out = (BitSet) bits.clone();
        out.flip(0, rowCount);
        return out;
    }
}
