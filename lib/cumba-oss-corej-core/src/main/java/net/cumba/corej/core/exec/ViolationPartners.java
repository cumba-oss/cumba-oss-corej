package net.cumba.corej.core.exec;

import java.util.Arrays;
import net.cumba.datatable.report.FindingMerge;
import net.cumba.datatable.report.PartnerRowSlab;

/**
 * The partner records of one execution's materialised violations
 * ({@code PLAN-feature-finding-merge-view} FMV-R4, FMV-D15): one {@code int} per part of the
 * execution's {@link FindingMerge} per violation, row-major and aligned with the violation list of
 * its {@link RuleExecutionResult} — violation {@code i} owns the entries
 * {@code [i * partCount, (i + 1) * partCount)}. Columnar on purpose: no array and no object per
 * violation, and {@link Violation} carries nothing of it.
 *
 * <p>
 * An entry is the partner's <b>real</b> row, or {@link PartnerRowSlab#NONE} where the part supplied
 * no record on the violation's row or is not recorded at all (a SUPP part, a split-domain union). A
 * violation that is not a record-level occurrence — a dataset verdict, a Group finding, a finding
 * about a variable — has no partner record by definition (FMV-D5); it holds a filler so the
 * alignment stays, and {@link #isRecorded} answers {@code false} for it.
 * </p>
 *
 * <p>
 * Immutable.
 * </p>
 */
public final class ViolationPartners
{

    /** The first entry of a violation that is no record-level occurrence. */
    static final int NOT_RECORDED = Integer.MIN_VALUE;

    private final int partCount;

    private final int[] rows;

    /**
     * @param aPartCount
     *            the number of parts per violation, at least 1
     * @param aRows
     *            the entries, row-major; kept, not copied — the caller hands the array over
     */
    ViolationPartners(int aPartCount, int[] aRows)
    {
        if (aPartCount < 1 || aRows.length % aPartCount != 0)
        {
            throw new IllegalArgumentException(
                    aRows.length + " partner entries do not divide into " + aPartCount + " parts");
        }
        partCount = aPartCount;
        rows = aRows;
    }


    /**
     * The number of parts per violation — {@code FindingMerge.getParts().size()} of the execution.
     *
     * @return the part count
     */
    public int partCount()
    {
        return partCount;
    }


    /**
     * The number of violations the entries cover.
     *
     * @return the violation count
     */
    public int size()
    {
        return rows.length / partCount;
    }


    /**
     * Whether a violation is a record-level occurrence whose partner records were read.
     *
     * @param aViolation
     *            the violation's index in the execution's list
     * @return {@code false} for a filler
     * @throws IndexOutOfBoundsException
     *             for an invalid index
     */
    public boolean isRecorded(int aViolation)
    {
        return rows[offsetOf(aViolation)] != NOT_RECORDED;
    }


    /**
     * The partner's real row of one part on one violation.
     *
     * @param aViolation
     *            the violation's index in the execution's list
     * @param aPart
     *            the part's index in {@link FindingMerge#getParts()}
     * @return the real row, or {@link PartnerRowSlab#NONE} (also for a filler)
     * @throws IndexOutOfBoundsException
     *             for an invalid index
     */
    public int rowAt(int aViolation, int aPart)
    {
        if (aPart < 0 || aPart >= partCount)
        {
            throw new IndexOutOfBoundsException("part " + aPart + " of " + partCount);
        }
        int row = rows[offsetOf(aViolation) + aPart];
        return row == NOT_RECORDED ? PartnerRowSlab.NONE : row;
    }


    /**
     * Appends a recorded violation's partner rows to a finding's slab, without an array per
     * occurrence.
     *
     * @param aSlab
     *            the slab builder, of this part count
     * @param aRowIndex
     *            the occurrence's row index, as given to the finding's row slab
     * @param aViolation
     *            the violation's index in the execution's list
     * @throws IllegalStateException
     *             when the violation is a filler
     */
    public void addTo(PartnerRowSlab.Builder aSlab, int aRowIndex, int aViolation)
    {
        if (!isRecorded(aViolation))
        {
            throw new IllegalStateException(
                    "violation " + aViolation + " is no record-level occurrence");
        }
        aSlab.addRow(aRowIndex, rows, offsetOf(aViolation));
    }


    /** Copies one violation's entries (a filler included) into {@code aInto} at {@code aOffset}. */
    void copyTo(int aViolation, int[] aInto, int aOffset)
    {
        System.arraycopy(rows, offsetOf(aViolation), aInto, aOffset, partCount);
    }


    /** Writes a filler — a violation that is no record-level occurrence — at {@code aOffset}. */
    static void fill(int[] aInto, int aOffset, int aPartCount)
    {
        Arrays.fill(aInto, aOffset, aOffset + aPartCount, PartnerRowSlab.NONE);
        aInto[aOffset] = NOT_RECORDED;
    }


    private int offsetOf(int aViolation)
    {
        if (aViolation < 0 || aViolation >= size())
        {
            throw new IndexOutOfBoundsException("violation " + aViolation + " of " + size());
        }
        return aViolation * partCount;
    }


    @Override
    public boolean equals(Object aObj)
    {
        return this == aObj || (aObj instanceof ViolationPartners other
                && partCount == other.partCount && Arrays.equals(rows, other.rows));
    }


    @Override
    public int hashCode()
    {
        return 31 * partCount + Arrays.hashCode(rows);
    }


    @Override
    public String toString()
    {
        return "ViolationPartners(violations=" + size() + ", parts=" + partCount + ")";
    }
}
