package net.cumba.corej.core.exec;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.Value;
import lombok.With;
import net.cumba.datatable.report.Severity;
import org.jspecify.annotations.Nullable;

/**
 * One emitted violation. {@link #values} carries only the rule-projected {@code Output_Variables}
 * that have a <b>value</b>; the projected raw columns a finding lists <em>by name without a
 * value</em> ride in {@link #namedColumns} ({@code PLAN-finding-values-record-level-only}, V8 (b)).
 * Row-identity columns ({@code USUBJID}, {@code <DOMAIN>SEQ}) live in {@link #usubjid} and
 * {@link #seq} to mirror Python's {@code ValidationErrorEntity}, where USUBJID and SEQ are
 * top-level fields rather than entries in {@code value}. {@code ValidationReportBuilder} re-injects
 * them into the slab values map so {@code JsonReportWriter} keeps reading from the canonical keys;
 * the parity normaliser reads only {@code values} and therefore stays clean.
 *
 * <p>
 * <b>A raw column's value is printed only on a record-level finding</b> (owner, 2026-10-04:
 * <i>"values should only be printed on record level findings"</i>; V1–V5). "Record-level" is a
 * property of the <em>producing site</em>, never of the rule's {@code Sensitivity}: a
 * {@link Unit.Row} site and a per-(variable, row) {@link Unit.Column} site read the row's cells
 * into {@link #values}; a dataset verdict ({@link Unit#DATASET} — a broadcast fold, a {@code {}}
 * metadata broadcast, a non-Record rule's first firing row), a column-level {@link Unit.Column}
 * site with no row, and a Study rule list every raw column in {@link #namedColumns} instead. The
 * finding's own values always print: a binding ({@code $x}, V2 — but a per-row one is listed by
 * name on every non-record finding, column-level included, owner Q-C), the dataset-scope facts
 * ({@code record_count}, {@code dataset_name}, {@code ds_*}), the per-variable metadata
 * ({@code variable_*}, {@code library_variable_*}, {@code define_*}, V4). A <b>Group</b> finding
 * keeps D94c's per-group distinct sets for its raw columns (owner Q-A, 2026-10-05) and lists
 * nothing; what a report surface must drop from it is the anchor row's identity — see
 * {@link #isGroupFinding()}.
 * </p>
 */
@Value
public class Violation
{

    /**
     * The row of a finding about no record ({@code PLAN-corej-engine-sdtm-increment-gaps} D-ROW0,
     * owner 2026-11-03): a dataset verdict ({@link Unit.Dataset}). The report slab keeps it, and
     * every surface reads a negative row as "no row" ({@code ValidationFinding.hasRows},
     * {@code ReportAssembler}'s blank row cell); {@link #getRowNumber()} answers {@code 0} for it.
     */
    public static final long NO_ROW = -1L;

    long row;

    /**
     * The projected {@code Output_Variables} entries that carry a value, in the effective list's
     * order: a raw column's cell and a per-row binding's value on a record-level finding (owner
     * Q-C), every other binding, dataset fact and per-variable metadata value on any finding, a
     * group's distinct set on a Group finding. Never a {@code null} value (NK §1); never a key of
     * {@link #namedColumns}.
     */
    Map<String, String> values;

    /** USUBJID for the row, or {@code null} when not applicable. */
    @Nullable
    String usubjid;

    /** Value of {@code <DOMAIN>SEQ} for the row, or {@code null} when not applicable. */
    @Nullable
    String seq;

    /**
     * EC-40 record key for the row — ordered {@code variable name -> value}, or empty when no key
     * beyond {@link #usubjid} / {@link #seq} was resolved (which is always the case under the
     * default {@code corej.findingKeys=off}).
     *
     * <p>
     * <b>Never merged into {@link #values}.</b> That map is the spec contract — the rulespec
     * suite's {@code ViolationNormaliser} reads it verbatim as {@code output_variables} — so it
     * must stay exactly the rule's projected {@code Output_Variables} and nothing else. The keys
     * ride here for the same reason {@link #usubjid} / {@link #seq} do, and only
     * {@code ValidationReportBuilder} consumes them.
     * </p>
     */
    Map<String, String> keys;

    /**
     * The severity level that <b>claimed</b> this row, or {@code null} when the producing site did
     * not resolve one (in which case the reader falls back to the rule's effective severity).
     *
     * <p>
     * ⛔ <b>Never merged into {@link #values}</b>, for exactly the reason {@link #keys} is not: that
     * map is the rulespec contract, read verbatim as {@code output_variables} by the
     * {@code rulespec} drift-guard suite's {@code ViolationNormaliser}. The level rides as a
     * sibling field, like {@link #usubjid} and {@link #seq}.
     * </p>
     *
     * <p>
     * ⚑ <b>Why it must live here at all.</b> {@code ValidationReportBuilder} is the wrong place to
     * <em>decide</em> the level: the {@code .cdt} scenario checker
     * {@code ViolationLocationCheck.verify} is handed a {@code RuleExecutionResult} and reads
     * {@code Violation} objects — it never sees a {@code ValidationFinding}. A severity attached
     * only in the report builder would be invisible to all 8 824 scenarios and
     * {@code #expectViolationAt severity=…} could never be asserted.
     * </p>
     *
     * <p>
     * In phase 2 every violation carries the rule's single effective severity. Per-level claiming
     * (Plan C §3.4) arrives in phase 4 and populates this field per row.
     * </p>
     */
    @Nullable
    @With
    Severity level;

    /**
     * The <b>finding unit</b> this violation reports on, stamped by the <em>producing</em> site —
     * or {@code null} when the producing site stamped none (every single-level execution, and any
     * external producer).
     *
     * <p>
     * &#9873; <b>Why the producer stamps it.</b> Per-level first-claim (Plan C &#167;3.4 step 4)
     * needs to know when two levels' violations report <em>the same thing</em>. Reconstructing that
     * from the materialised violation is wrong in three measured ways: a grouped rule anchors the
     * group at <em>the level's</em> first flagged row (two levels &rArr; two rows &rArr; the group
     * reported twice); a dataset-broadcast verdict and a row verdict can collide on
     * {@code (0, values)} when the domain has no {@code USUBJID}; and a per-(column, row) finding
     * loses the column when {@code variable_name} is not projected into {@link #values}. Only the
     * site that produced the violation knows which unit it meant, so it says so here.
     * </p>
     *
     * <p>
     * &#9888; Like {@link #keys} and {@link #level}, this rides as a sibling field and is <b>never
     * merged into {@link #values}</b> — that map is the rulespec contract, read verbatim as
     * {@code output_variables} by the {@code rulespec} drift-guard suite's
     * {@code ViolationNormaliser}.
     * </p>
     */
    @Nullable
    Unit unit;

    /**
     * <b>D29 / D66a (phase 5b)</b> — the grouping key of the block this violation reports on:
     * ordered {@code grouping variable -> block value} (a missing key cell reports its marker —
     * {@code RuleRunner.reportedValue}), <b>empty</b> when the whole dataset is one group (no
     * grouping column present), and {@code null} on every non-grouped path.
     *
     * <p>
     * D29 rules that a Group-sensitivity finding is <em>located by its group variables</em>, not by
     * the anchor row's record key — the anchor row is a per-level accident (see
     * {@link Unit.Group}). {@code ValidationReportBuilder} prefers this over the EC-40 record key
     * for the finding's key channel, with key source {@code GROUP}; the <b>v2</b> report then keys
     * the group finding by its group variables while <b>v1</b> keeps anchoring at the first flagged
     * row (D66/D66a — v1 is frozen and never reads the key channel).
     * </p>
     *
     * <p>
     * &#9888; Like {@link #keys}, {@link #level} and {@link #unit}, this rides as a sibling field
     * and is <b>never merged into {@link #values}</b> — that map is the rulespec contract.
     * </p>
     */
    @Nullable
    Map<String, String> groupKey;

    /**
     * <b>V8 (b)</b> — the projected raw columns this finding lists <em>by name, without a
     * value</em>: every raw column (bare, {@code --}-resolved, SUPP-delivered or dotted joined —
     * pattern and template entries after expansion) of the effective {@code Output_Variables} that
     * the dataset carries, on a finding that is <b>not record-level</b> (V1, V5): a dataset
     * verdict, a non-Record rule's first firing row, a Study rule, a column-level per-variable
     * finding (where such an entry used to be omitted — 5b's hand-over list). In the effective
     * list's order.
     *
     * <p>
     * <b>Empty</b> ({@code List.of()}, the shared constant — no per-row allocation) on every
     * record-level finding, every Group finding (D94c sets stay, Q-A), every {@code __error__}
     * sentinel, and whenever no raw column is projected. Never {@code null}, immutable, each name
     * once (P1 review L-1), never a metadata name, never a name that is also a key of
     * {@link #values}; an absent column is in neither (NK §1 case 1). A {@code $} name appears only
     * as a <b>per-row binding</b> on a non-record finding (owner Q-C, 2026-10-05: <i>"agree, name
     * only"</i>) — its value at the finding's row is a record's value through the binding channel;
     * a dataset-scope binding always carries its value (V2).
     * </p>
     *
     * <p>
     * ⚠ Like {@link #keys}, {@link #level}, {@link #unit} and {@link #groupKey}, this rides as a
     * sibling field and is <b>never merged into {@link #values}</b> — that map is the rulespec
     * contract, and the no-null ruling (5b §2.1) admits no marker value for "no value": the
     * {@code .cdt} checker, the rulespec normaliser and the report model read this list as a state
     * of its own (V6 — never {@code ""}, {@code MIS} or {@code null}).
     * </p>
     */
    List<String> namedColumns;

    /**
     * The finding-unit discriminator (Plan C &#167;3.4 step 4). Each variant identifies one unit of
     * one (rule, dataset) execution; two violations report the same unit iff their stamps are
     * equal. The variants are disjoint types, so a dataset verdict can never collide with a row
     * finding whatever their row indices are.
     */
    public sealed interface Unit
    {

        /**
         * The single dataset-level unit — a broadcast verdict on the whole dataset that a
         * dataset-constant leaf decided (a presence fact, a dataset fact, a runtime scalar).
         */
        Unit DATASET = new Dataset(false);

        /**
         * The dataset-level unit of a <b>fold</b>: the absent-column fold decided the Check (D111,
         * {@code PLAN-message-folded-corpus-alignment} P4), or the present-but-empty collapse
         * reduced the row findings to one (C7 D5). The report prints {@code Outcome.Message_Folded}
         * for exactly this unit ({@code ValidationReportBuilder.messageOf}); a plain
         * {@link #DATASET} verdict of the same rule prints {@code Message}. The two are ONE unit
         * for the cross-level first claim ({@code RuleRunner.FindingUnit} normalises the flag
         * away): a rule has at most one dataset verdict per level, whatever decided it.
         */
        Unit DATASET_FOLDED = new Dataset(true);

        /**
         * The whole dataset; at most one per (rule, dataset, level) execution.
         *
         * @param folded
         *            whether the absent-column fold or the present-but-empty collapse produced it
         *            ({@link #DATASET_FOLDED}) rather than a dataset-constant leaf
         *            ({@link #DATASET})
         */
        record Dataset(boolean folded) implements Unit
        {
        }


        /**
         * One data row, identified by its real (uncollapsed) row index — and, on an expanded table
         * only, by the cells of the merged entries its finding reads (P-5).
         *
         * <p>
         * &#9733; <b>The merged-part discriminator</b> ({@code PLAN-merged-evaluation-table} §3.8,
         * P-5, MET #22): on a table whose one-to-many merge gives a primary record several rows,
         * those rows are the record with <em>different related records</em>, and a weaker level's
         * finding on a different related record is a different finding — so first-claim must not
         * let a stricter level's claim on one of them suppress it. The discriminator is the
         * merged-cell part of the finding's §3.8 identity ({@code FindingIdentity}): the value
         * identities of the merged entries its {@code Output_Variables} read, in effective order —
         * never the merged row that happened to claim it first (T2 review MED-1: that made the
         * count depend on the related records' order, and widening a weaker level lowered it). Two
         * findings that print the same thing are one unit across levels exactly as within one. It
         * is {@code null} on every other table, and on an expanded table whose findings read no
         * merged entry (the real row then decides everything the finding prints); never the level
         * and never the {@code values} map.
         * </p>
         *
         * @param row
         *            the real row index
         * @param merged
         *            the merged entries' cell identities on an expanded table, else {@code null}
         */
        record Row(long row, @Nullable List<Object> merged) implements Unit
        {

            /** An unmodifiable view (the identity's own list is one already: no copy, no wrap). */
            public Row
            {
                merged = merged == null ? null : java.util.Collections.unmodifiableList(merged);
            }


            /**
             * A row of a table whose rows are distinct records.
             *
             * @param row
             *            the real row index
             */
            public Row(long row)
            {
                this(row, null);
            }


            /**
             * This unit discriminated by the merged entries' cells ({@code null} keeps it as it
             * is).
             *
             * @param aMerged
             *            the merged entries' cell identities, or {@code null}
             * @return the discriminated unit
             */
            public Row onMerged(@Nullable List<Object> aMerged)
            {
                return aMerged == null ? this : new Row(row, aMerged);
            }
        }


        /**
         * One (column, row) — the unit of the per-variable paths. For a metadata finding with no
         * row cursor, {@code row} is {@link Violation#NO_ROW} (D-ROW0, review REV-A M3) and the
         * column name alone identifies the unit; within one rule every level uses the same
         * convention, so the stamps compare like with like.
         *
         * @param column
         *            the column (or Define ItemDef) name
         * @param row
         *            the real row index, or the site's row-key convention where no row exists
         * @param merged
         *            the merged entries' cell identities of a per-(column, row) finding on an
         *            expanded table (P-5, see {@link Row}), else {@code null}
         */
        record Column(String column, long row, @Nullable List<Object> merged) implements Unit
        {

            /** An unmodifiable view (the identity's own list is one already: no copy, no wrap). */
            public Column
            {
                merged = merged == null ? null : java.util.Collections.unmodifiableList(merged);
            }


            /**
             * A (column, row) unit of a table whose rows are distinct records, or a column-level
             * unit.
             *
             * @param column
             *            the column (or Define ItemDef) name
             * @param row
             *            the real row index, or the site's row-key convention
             */
            public Column(String column, long row)
            {
                this(column, row, null);
            }


            /**
             * This unit discriminated by the merged entries' cells ({@code null} keeps it as it
             * is).
             *
             * @param aMerged
             *            the merged entries' cell identities, or {@code null}
             * @return the discriminated unit
             */
            public Column onMerged(@Nullable List<Object> aMerged)
            {
                return aMerged == null ? this : new Column(column, row, aMerged);
            }
        }


        /**
         * One grouping block, identified by its resolved grouping-key tuple — <b>not</b> by the
         * anchor row, which is a per-level accident (each level anchors at <em>its own</em> first
         * flagged row of the block).
         *
         * @param key
         *            the block's key components in grouping-column order, each an exact identity: a
         *            present value as its text, a missing key cell as its
         *            {@code Primitives.MissingMember} (so {@code MIS} and {@code MIS_A} are two
         *            blocks, as the grouping forms them — D11); empty when no grouping column is
         *            present and the whole dataset is one group
         */
        record Group(List<Object> key) implements Unit
        {

            /**
             * Defensive, null-element-tolerant copy (a future caller could still hand in a
             * {@code null}, which {@code List.copyOf} would reject), so the stamp is immutable
             * however the caller built its list.
             */
            public Group
            {
                key = java.util.Collections.unmodifiableList(new java.util.ArrayList<>(key));
            }
        }
    }

    /**
     * The canonical constructor, which refuses the states the report model cannot store, at the
     * producer — inside {@code LibraryValidator.executeRule}'s per-rule containment, so a defect
     * ERRORs one rule instead of surfacing in the report build (P2 review MED-1 (b)):
     * <ul>
     * <li>{@code values} holds no {@code null} value (NK §1, 5b §2.1: <i>"nothing can be
     * null"</i>);</li>
     * <li>{@code namedColumns} is required and stored as an immutable copy ({@code List.copyOf}:
     * the shared {@code List.of()} constant and an already-immutable list are kept as they are, so
     * a record-level finding allocates nothing — and a {@code null} element is refused); P1 review
     * L-4.</li>
     * </ul>
     *
     * @throws NullPointerException
     *             naming the key, when a value of {@code values} is {@code null}, or when
     *             {@code namedColumns} is {@code null}
     */
    public Violation(long row, Map<String, String> values, @Nullable String usubjid,
            @Nullable String seq, Map<String, String> keys, @Nullable Severity level,
            @Nullable Unit unit, @Nullable Map<String, String> groupKey, List<String> namedColumns)
    {
        requireNoNullValue(row, values);
        this.row = row;
        this.values = values;
        this.usubjid = usubjid;
        this.seq = seq;
        this.keys = keys;
        this.level = level;
        this.unit = unit;
        this.groupKey = groupKey;
        this.namedColumns = List.copyOf(Objects.requireNonNull(namedColumns, "namedColumns"));
    }


    /**
     * Refuses a {@code null} value in {@code values} (a {@code null} map is tolerated — the report
     * builder's {@code withIdentity} reads it as empty).
     */
    private static void requireNoNullValue(long row, Map<String, String> values)
    {
        if (values == null)
        {
            return;
        }
        for (Map.Entry<String, String> e : values.entrySet())
        {
            Objects.requireNonNull(e.getValue(), () -> "Violation value of " + e.getKey()
                    + " is null at row " + row + " — an entry with no value is omitted, carries"
                    + " its typed default, or is listed by name (NK §1, 5b §2.1): " + values);
        }
    }


    /**
     * Compatibility constructor for sites with no per-row identity — the {@code __error__}
     * sentinels and external producers. Lists nothing by name.
     */
    public Violation(long row, Map<String, String> values)
    {
        this(row, values, null, null, Map.of(), null, null, null, List.of());
    }


    /**
     * Compatibility constructor for record-level sites that stamp a unit but no group key (the row
     * paths); such a finding lists nothing by name.
     */
    public Violation(long row, Map<String, String> values, @Nullable String usubjid,
            @Nullable String seq, Map<String, String> keys, @Nullable Severity level,
            @Nullable Unit unit)
    {
        this(row, values, usubjid, seq, keys, level, unit, null, List.of());
    }


    /** Compatibility constructor for Group sites: a Group finding lists nothing by name (Q-A). */
    public Violation(long row, Map<String, String> values, @Nullable String usubjid,
            @Nullable String seq, Map<String, String> keys, @Nullable Severity level,
            @Nullable Unit unit, @Nullable Map<String, String> groupKey)
    {
        this(row, values, usubjid, seq, keys, level, unit, groupKey, List.of());
    }


    /**
     * The 1-based row number of the finding (the stored row index plus one), as reports show it.
     *
     * @return the row number
     */
    public long getRowNumber()
    {
        return row + 1;
    }


    /**
     * Whether this is a <b>Group</b>-sensitivity finding — one {@link #groupKey} was stamped on
     * (every grouped path stamps it, an empty map when the whole dataset is one group). Its
     * {@link #usubjid}, {@link #seq} and EC-40 {@link #keys} describe the <em>anchor row</em> (the
     * group's first flagged row, a per-level accident — D29), not the finding: a report surface
     * that keys a group finding by its group variables (v2, the data browser) drops them unless the
     * name is a group key; v1 keeps anchoring at the first flagged row (frozen, D66/D66a). Owner
     * Q-A, 2026-10-05.
     */
    public boolean isGroupFinding()
    {
        return groupKey != null;
    }

}
