package net.cumba.corej.core.exec.group;

import net.cumba.datatable.values.GroupKeyPolicy;

/**
 * One key column of a {@link GroupIndex}: the row's key COMPONENT, seen only through its hash and
 * its equality with another row's component ({@code PLAN-corej-memory-footprint} §2.5). Equal
 * components are equal {@code KeyPart} identities after any fold the column applies, so a partition
 * built on {@link #same} is the identity partition every grouping caller agrees on (§1.3 item 8:
 * {@code value-semantics.md} — "'Identical' has ONE meaning, GroupKey identity"). A column never
 * hands out a per-row object it would have to allocate: the index keeps no component, only row
 * numbers.
 */
public interface KeyColumn
{

    /**
     * The hash of the row's component: equal components hash equal.
     *
     * @param row
     *            the row
     * @return the hash
     */
    int hash(int row);


    /**
     * Whether two rows carry the same component.
     *
     * @param a
     *            a row
     * @param b
     *            another row
     * @return {@code true} when the two components are one key identity
     */
    boolean same(int a, int b);


    /**
     * Whether the row's RAW cell is a blank key component under {@code policy} — the question a
     * discarding policy ({@code keep_missings = false}) asks of every key column; answered on the
     * cell before any fold, as every grouping reader asks it.
     *
     * @param row
     *            the row
     * @param policy
     *            the caller's policy
     * @return {@code true} when the cell is blank
     */
    boolean blank(int row, GroupKeyPolicy policy);

}
