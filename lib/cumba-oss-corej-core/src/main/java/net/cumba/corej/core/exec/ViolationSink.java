package net.cumba.corej.core.exec;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Bounded collector for a single rule execution's {@link Violation}s. It materialises at most
 * {@code cap} findings while always counting the <em>true</em> total, so a high-cardinality rule
 * cannot exhaust the heap yet the report can still state how many violations actually occurred.
 *
 * <p>
 * One sink is created per rule execution (per dataset) and threaded across every emit site of that
 * rule — including the per-variable loop of Variable-Metadata rules — so the cap is per (rule,
 * dataset), not per variable. The canonical per-{@link java.util.BitSet} loop is:
 * </p>
 *
 * <pre>
 * int card = bits.cardinality();
 * int r = bits.nextSetBit(0);
 * int taken = 0;
 * while (r &gt;= 0 &amp;&amp; sink.wantsMore())
 * {
 *     sink.store(buildViolation(r));
 *     taken++;
 *     r = bits.nextSetBit(r + 1);
 * }
 * sink.recordSkipped(card - taken); // count the unmaterialised remainder
 * </pre>
 *
 * <p>
 * <b>De-duplication on an expanded table</b> ({@code PLAN-merged-evaluation-table} §3.8, MET #22,
 * P-4, P-18): a record-level site on a table whose rows repeat a primary record asks {@link #claim}
 * before it builds a finding, with the finding's <em>identity</em> — read from the cells at the
 * emit site, never from the rendered strings (a missing and a literal {@code "."} render alike). A
 * finding equal to one already stored is not stored and not counted: two expanded rows that report
 * the same thing are <b>one</b> finding, the first occurrence kept. {@link #wantsMore()} then
 * counts <b>distinct</b> findings. Nothing is claimed on a table whose rows are distinct records,
 * so there the sink is exactly what it always was. The identities kept are those of the stored
 * findings only (each one is claimed just before it is stored).
 * </p>
 *
 * <p>
 * ⚠ <b>Past the cap the total is an upper bound</b> on an expanded table (P-6): the rows the loop
 * no longer visits are counted by {@link #recordSkipped} as they are, duplicates included —
 * computing every identity past the cap would defeat the cap. Below the cap it is exact.
 * </p>
 *
 * <p>
 * <b>Partner records</b> ({@code PLAN-feature-finding-merge-view} FMV-R4, FMV-D15): a record-level
 * site of an execution on a merged view stores through
 * {@link #store(Violation, MergedEvaluation.Built, long)}, and the sink keeps the partner record of
 * each part in one growing {@code int} slab aligned with {@link #stored()} — no array and no object
 * per finding, and {@link Violation} carries nothing of it. The slab exists only once such a store
 * happened on a view that records a partner; every other execution allocates nothing. An execution
 * whose rule reads a partner through a keyed function stores through its
 * {@link FunctionPartners.Execution} instead
 * ({@code PLAN-feature-finding-merge-function-partners}), whose parts are the view's and the
 * function stage's.
 * </p>
 *
 * <p>
 * Not thread-safe: a sink belongs to one rule execution running on one thread.
 * </p>
 */
public final class ViolationSink
{

    private final int cap;

    private final List<Violation> stored;

    private long total;

    /** The identities claimed so far — {@code null} until the first {@link #claim}. */
    private @Nullable Set<Object> claimed;

    /**
     * The partner rows, {@link #partCount} per stored finding — {@code null} until the first
     * recording {@link #store(Violation, MergedEvaluation.Built, long)}.
     */
    private int @Nullable [] partners;

    private int partCount;

    /**
     * What records the partner rows of an execution's merge for one evaluation row
     * ({@code PLAN-feature-finding-merge-view} FMV-D15): the merged view
     * ({@link MergedEvaluation.Built}), or the execution's function partners with the view's parts
     * before them ({@code PLAN-feature-finding-merge-function-partners},
     * {@link FunctionPartners.Execution}). The part count is fixed for an execution.
     */
    interface PartnerSource
    {

        /**
         * The number of parts of the execution's merge — the entries {@link #partnerRows} writes.
         *
         * @return the part count
         */
        int partCount();


        /**
         * Whether any part's partner record can be recorded; when not, nothing is collected.
         *
         * @return whether {@link #partnerRows} can write a record
         */
        boolean recordsPartners();


        /**
         * Writes {@link #partCount()} entries from {@code offset}: each part's partner real row, or
         * {@link net.cumba.datatable.report.PartnerRowSlab#NONE}.
         *
         * @param evalRow
         *            a row of the execution's evaluation table
         * @param into
         *            receives the rows
         * @param offset
         *            the index of the first entry
         */
        void partnerRows(long evalRow, int[] into, int offset);
    }

    /**
     * @param cap
     *            maximum number of {@link Violation}s to materialise; {@link Integer#MAX_VALUE} (or
     *            any value larger than the dataset) means effectively unlimited.
     */
    public ViolationSink(int cap)
    {
        this.cap = Math.max(0, cap);
        this.stored = new ArrayList<>(Math.min(this.cap, 64));
    }


    /** {@code true} while the materialised list still has room (size &lt; cap). */
    public boolean wantsMore()
    {
        return stored.size() < cap;
    }


    /**
     * Materialises one finding and counts it. The caller must guard with {@link #wantsMore()}; this
     * keeps the (potentially expensive) {@link Violation} construction off the hot path once the
     * cap is reached.
     */
    public void store(Violation v)
    {
        padPartners();
        stored.add(v);
        total++;
    }


    /**
     * {@link #store(Violation)} for a <b>record-level</b> finding of an execution on a merged view
     * ({@code PLAN-feature-finding-merge-view} FMV-D15): the partner record of every part on the
     * finding's evaluation row is read into the sink's slab ({@link #partners()}), aligned with the
     * stored finding. A view that records no partner (its parts are supplemental qualifiers only)
     * stores exactly like {@link #store(Violation)}.
     *
     * @param v
     *            the finding
     * @param view
     *            the execution's merged view
     * @param evalRow
     *            the finding's row on the view's evaluation table
     * @throws IllegalStateException
     *             when an earlier store recorded another part count
     */
    public void store(Violation v, MergedEvaluation.Built view, long evalRow)
    {
        // through the interface: the Built overload is the more specific one
        PartnerSource source = view;
        store(v, source, evalRow);
    }


    /**
     * {@link #store(Violation, MergedEvaluation.Built, long)} over any {@link PartnerSource}: the
     * merged view alone, or an execution's merge with its function partners
     * ({@code PLAN-feature-finding-merge-function-partners}, {@link FunctionPartners.Execution}).
     *
     * @param v
     *            the finding
     * @param source
     *            what records the partner rows of the execution's merge
     * @param evalRow
     *            the finding's row on the execution's evaluation table
     * @throws IllegalStateException
     *             when an earlier store recorded another part count
     */
    void store(Violation v, PartnerSource source, long evalRow)
    {
        if (!source.recordsPartners())
        {
            store(v);
            return;
        }
        int parts = source.partCount();
        int at = stored.size() * parts;
        int[] slab = partners;
        if (slab == null)
        {
            // the first record: every finding stored so far was none (a filler each)
            partCount = parts;
            slab = new int[Math.max(at + parts, Math.min(cap, 64) * parts)];
            for (int i = 0; i < at; i += parts)
            {
                ViolationPartners.fill(slab, i, parts);
            }
        }
        else if (parts != partCount)
        {
            throw new IllegalStateException("one execution records the partners of one view: "
                    + partCount + " parts so far, now " + parts);
        }
        else if (at + parts > slab.length)
        {
            slab = Arrays.copyOf(slab, Math.max(at + parts, slab.length * 2));
        }
        partners = slab;
        source.partnerRows(evalRow, slab, at);
        stored.add(v);
        total++;
    }


    /** Keeps the slab aligned when a finding without a partner record joins {@link #stored}. */
    private void padPartners()
    {
        int[] slab = partners;
        if (slab == null)
        {
            return;
        }
        int at = stored.size() * partCount;
        if (at + partCount > slab.length)
        {
            slab = Arrays.copyOf(slab, Math.max(at + partCount, slab.length * 2));
            partners = slab;
        }
        ViolationPartners.fill(slab, at, partCount);
    }


    /**
     * Claims a finding's identity before the caller builds and {@linkplain #store stores} it:
     * answers {@code true} when no finding with an equal identity was stored yet — the caller then
     * stores it — and {@code false} for a duplicate, which the caller drops uncounted (§3.8: the
     * first occurrence is kept). Only the record-level sites of a table whose rows repeat a primary
     * record call it.
     *
     * @param identity
     *            the finding's identity — equal exactly when the two findings are one (P-4: by
     *            value identity, P-18: read from the cells)
     * @return whether the finding is new
     */
    public boolean claim(Object identity)
    {
        Set<Object> seen = claimed;
        if (seen == null)
        {
            seen = new HashSet<>();
            claimed = seen;
        }
        return seen.add(identity);
    }


    /**
     * Counts one finding, materialising it only if there is still room. Convenience for low-volume
     * emit sites (dataset-level / per-variable) where constructing the {@link Violation} is cheap.
     * High-cardinality per-row loops should instead guard with {@link #wantsMore()} +
     * {@link #store} and finish with {@link #recordSkipped} so no {@link Violation} is built past
     * the cap.
     */
    public void add(Violation v)
    {
        if (wantsMore())
        {
            padPartners();
            stored.add(v);
        }
        total++;
    }


    /**
     * Accounts for {@code n} findings that were counted but deliberately not materialised (the
     * fast-forward path once {@link #wantsMore()} is false). Pair with a BitSet's
     * {@code cardinality()} to record the true total without building the remaining objects.
     */
    public void recordSkipped(long n)
    {
        if (n > 0)
        {
            total += n;
        }
    }


    /**
     * The materialised findings (size &le; cap) as an immutable list. Copied defensively — the list
     * is bounded by the cap, so the copy is cheap and keeps the sink's internals encapsulated.
     */
    public List<Violation> stored()
    {
        return List.copyOf(stored);
    }


    /**
     * The partner records of the {@linkplain #stored() stored} findings, aligned with them, or
     * {@code null} when no record-level finding was stored on a view that records a partner
     * ({@code PLAN-feature-finding-merge-view} FMV-D15) — every execution without a merge.
     *
     * @return the partner records, or {@code null}
     */
    public @Nullable ViolationPartners partners()
    {
        int[] slab = partners;
        return slab == null ? null
                : new ViolationPartners(partCount, Arrays.copyOf(slab, stored.size() * partCount));
    }


    /** The true number of violations, which may exceed {@link #stored()} size. */
    public long total()
    {
        return total;
    }
}
