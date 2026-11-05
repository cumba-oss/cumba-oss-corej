package net.cumba.corej.core.exec;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntUnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import net.cumba.corej.core.exec.group.GroupIndex;
import net.cumba.corej.core.exec.group.GroupingCounters;
import net.cumba.corej.core.exec.group.KeyColumn;
import net.cumba.corej.core.exec.group.KeyColumns;
import net.cumba.datatable.DataTableMeta;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.IDataTableColumn;
import net.cumba.datatable.values.GroupKeyPolicy;
import net.cumba.datatable.values.GroupKeyPolicy.KeyPart;
import net.cumba.datatable.values.IDataValue;
import net.cumba.datatable.values.MissingValue;
import org.jspecify.annotations.Nullable;

/**
 * Shared <i>group</i> semantics for the multi-row operators whose verdict depends on cross-row
 * state within a {@code within}-keyed partition (e.g. {@code has_multiple_values_for}).
 *
 * <p>
 * Like {@link ScalarSemantics} / {@link ArithmeticSemantics} for the per-row operators, this class
 * is the single home for the partitioning and per-group algorithms the native expression evaluator
 * (package {@code net.cumba.corej.core.expr.eval}) computes over. ⚑ Corrected 2026-09-25: this
 * paragraph used to say the retired legacy operator engine computed over the same code, so the two
 * backends agreed by construction; that engine is gone (see {@link OperatorRegistry}, whose name is
 * historical), so there is one engine and no two-backend parity.
 * </p>
 *
 * <p>
 * The partition is the engine's one grouping index ({@link GroupIndex},
 * {@code PLAN-corej-memory-footprint} §2.5) over the {@code within} columns — the identity
 * partition every grouping caller shares — and what a blank key component means is decided by a
 * {@link GroupKeyPolicy} rather than by each call site independently. The single entry point is
 * {@link #group(IDataTable, List, GroupKeyPolicy)}, which the {@code within:} operator family runs
 * under {@link GroupKeyPolicy#DROP_MISSING_KEYS}, its shipped default.
 * </p>
 */
public final class GroupSemantics
{

    private static final System.Logger LOGGER = System.getLogger(GroupSemantics.class.getName());

    private GroupSemantics()
    {
    }

    // -------------------------------------------------------------------------
    // Partitioning
    // -------------------------------------------------------------------------


    /**
     * <b>The single grouping primitive.</b> Every index-based grouping path in the engine goes
     * through this method, and the EC-44 absent-column contract (an absent column is ignored; if
     * none survives, one whole-table group) is applied <b>once</b>, here.
     *
     * <p>
     * The Check-level {@code within:} operator family runs this primitive under
     * {@link GroupKeyPolicy#DROP_MISSING_KEYS} — a group whose key has a missing/invalid component
     * is excluded — and {@code IndexHelper.groupByPresent} is its reporting-key twin under
     * {@link GroupKeyPolicy#KEEP_MISSING_KEYS}. ⚠ The EC-44 (Fix #134) contract holds here for the
     * {@code within:} operators: an absent column cannot differentiate any row from any other, so
     * it is ignored and the surviving columns partition; when none survives the whole table is one
     * group. Before this, any absent column returned {@code null} and the caller yielded no
     * violations, so a check silently stopped running on every study that did not collect an
     * optional (Perm/Cond) partitioning variable. Absence is not missingness: a missing
     * <em>value</em> in a column that <em>exists</em> is a key unknown relative to known peers, and
     * whether that drops its group is the {@link GroupKeyPolicy#keepMissings()} decision. Before
     * the unification each grouping path decided the blank-key question for itself, which is how
     * one authoring surface ({@code Operations[].group:}) ended up folding for five operators and
     * discarding for a sixth with nothing in the YAML to tell the author which they would get.
     * </p>
     *
     * <p>
     * ⭐ <b>The key identity is the {@code KeyPart} identity</b>
     * ({@code PLAN-grouping-key-identity}, read through {@link GroupIndex}'s key columns since
     * {@code PLAN-corej-memory-footprint} §2.5): exact, and {@code -0.0}-aware — the identity on
     * every axis this stack produces. So {@code 4.9999999999994} and {@code 5.0} are two groups
     * (register {@code D64h}), {@code -0.0} and {@code 0.0} are one (register {@code D84}, owner
     * Q4), a {@code LONG} beyond 2^53 is exact, and Long 2 and Double 2.0 are one (§1.3 item 8).
     * Until that plan the datatable index split the two zeros, and
     * {@code is_inconsistent_across_dataset} over them flagged nothing.
     * </p>
     *
     * @param table
     *            the dataset
     * @param keyCols
     *            the grouping column names; entries absent from the table are ignored
     * @param policy
     *            what a blank key component means
     * @return the row-index groups; never {@code null}, and empty only for an empty table
     */
    public static List<int[]> group(IDataTable table, List<String> keyCols, GroupKeyPolicy policy)
    {
        DataTableMeta meta = table.getMetaData();
        List<String> present = new ArrayList<>(keyCols.size());
        for (String col : keyCols)
        {
            if (col != null && meta.getColumnIndex(col) >= 0)
            {
                present.add(col);
            }
        }
        logWidened(keyCols, present);
        long rowCount = table.getRowCount();
        if (present.isEmpty())
        {
            // No surviving partition column ⇒ one group over the whole table (EC-44). Mirrors
            // RuleRunner.executeGrouped's whole-dataset fallback and pandas' groupby of an empty
            // key list.
            return rowCount == 0 ? List.of() : List.of(allRows(rowCount));
        }
        int[] keyIdx = new int[present.size()];
        for (int i = 0; i < present.size(); i++)
        {
            keyIdx[i] = meta.getColumnIndex(present.get(i));
        }
        // PLAN-corej-memory-footprint §2.5: the engine's one identity grouping. The disposition
        // still lives with the caller's policy: a keep-missings policy never asks the existence
        // question, a discarding one leaves a row with a blank key component in no group.
        GroupIndex index = IndexHelper.index(table, keyIdx, null, policy, "group");
        int count = index.groupCount();
        List<int[]> groups = new ArrayList<>(count);
        for (int g = 0; g < count; g++)
        {
            groups.add(index.rowsOf(g));
        }
        return groups;
    }


    /**
     * EC-44 visibility: a widened partition is a judgement call, so say so. Fix #133 made the
     * equivalent log non-optional on the operation evaluators ({@code IndexHelper.groupByPresent});
     * this is its Check-level twin. There is no rule or operation id at this level, so the message
     * names the columns only.
     */
    private static void logWidened(List<String> declared, List<String> present)
    {
        if (declared.size() == present.size() || !LOGGER.isLoggable(System.Logger.Level.INFO))
        {
            return;
        }
        List<String> dropped = new ArrayList<>(declared);
        dropped.removeAll(present);
        LOGGER.log(System.Logger.Level.INFO,
                "within column(s) {0} absent from the dataset — ignored for partitioning; "
                        + "partitioning by {1}",
                dropped, present.isEmpty() ? "the whole dataset (one group)" : present);
    }


    /**
     * Every row index of the table, as one group. Used by the EC-44 degenerate partitions.
     */
    private static int[] allRows(long rowCount)
    {
        int n = Math.toIntExact(rowCount);
        int[] rows = new int[n];
        for (int i = 0; i < n; i++)
        {
            rows[i] = i;
        }
        return rows;
    }


    /**
     * Partitions the table rows by a list of key <b>components</b> (EC-24, coalesced grouping key).
     * Each component is one column tuple: a singleton {@code [COL]} keys on that column directly (a
     * blank component — a genuine missing or {@code ""}, one bucket since {@code W32-E3} / Fix #241
     * — drops the row; a whitespace-only value is a real key), while a multi-column
     * {@code [C0, C1, …]} coalesce-group keys on the <b>first populated</b> column (first {@code C}
     * that is non-missing <b>and</b> not {@code strip().isEmpty()}); if every column of a
     * coalesce-group is unpopulated the component is missing and the row drops. The row's group key
     * is the {@link KeyPart} tuple of its component identities, so distinct component tuples cannot
     * collide by construction (operator-examples.md D.1; {@code W38-A1}).
     *
     * <p>
     * When <b>no</b> component is a coalesce-group (every component is a singleton) this delegates
     * to the index-based {@link #group} over the flattened column list, so the result — group
     * membership and order — is <b>bit-for-bit identical</b> to the pre-EC-24 behaviour. Only the
     * presence of a genuine coalesce-group switches to the computed-key path.
     * </p>
     *
     * <p>
     * <b>Deliberate deviation.</b> Inside a coalesce-group, a <b>whitespace-only</b> value counts
     * as <i>unpopulated</i> alongside {@code ""} and a genuine missing
     * ({@link GroupKeyPolicy.Blankness#MISSING_OR_WHITESPACE} — an approved deviation, Q-5,
     * FDA-SE2279): pooled rows carry a blank {@code USUBJID} and identify by {@code POOLID}, so
     * {@code within: [[USUBJID, POOLID]]} must fall through the blank — even a space-filled —
     * {@code USUBJID} to {@code POOLID}. Singleton components share the group-wide
     * {@code MISSING_OR_EMPTY} notion instead ({@code W32-E3} / Fix #241), so for them a
     * whitespace-only value stays a real key.
     * </p>
     *
     * <p>
     * ⚠⚠ <b>Two blankness notions are load-bearing inside this one method</b> and the policy
     * carries only one of them. The {@code policy} governs <b>singleton</b> components — under
     * {@link GroupKeyPolicy#DROP_MISSING_KEYS} a blank component (a genuine missing or {@code ""} —
     * {@code MISSING_OR_EMPTY} since {@code W32-E3} / Fix #241) drops the row, and under a keeping
     * policy a kept blank keys its own {@link KeyPart} identity ({@code W38-A1} / Fix #249). A
     * <b>coalesce</b> component always uses {@link GroupKeyPolicy#COALESCE_COMPONENT}'s
     * whitespace-aware notion for deciding which column is populated, because that is what "fall
     * through to the next column" means (EC-24 / Q-5, {@code FDA-SE2279}); only its
     * {@link GroupKeyPolicy#keepMissings()} disposition — what happens when <em>no</em> column of
     * the component qualifies — follows {@code policy}. Collapsing the two notions would silently
     * change {@code FDA-SE2279}.
     * </p>
     *
     * @param table
     *            the dataset
     * @param components
     *            the key components (normalised; must be non-empty)
     * @param policy
     *            what a blank singleton component means, and the disposition for an all-unpopulated
     *            coalesce component
     * @return the row-index groups
     */
    public static List<int[]> partitionCoalesced(IDataTable table, List<List<String>> components,
            GroupKeyPolicy policy)
    {
        boolean anyCoalesce = false;
        List<String> flat = new ArrayList<>();
        for (List<String> comp : components)
        {
            if (comp.size() >= 2)
            {
                anyCoalesce = true;
            }
            flat.addAll(comp);
        }
        if (!anyCoalesce)
        {
            // Every component is a singleton -> identical to the pre-EC-24 index-based partition.
            return group(table, flat, policy);
        }

        DataTableMeta meta = table.getMetaData();
        // EC-24 addendum (2026-07-28, SE2279): a coalesce component tolerates ABSENT columns —
        // it groups by its present columns only (POOLID never collected => the plain per-USUBJID
        // check), keeping the populated-first coalesce semantics for the survivors (a blank
        // USUBJID still drops the row rather than forming a cross-pool "" group). A component
        // whose columns are all absent drops from the key entirely (the drop-and-regroup
        // convention); when no component survives, the whole table is one group — EC-44 / Fix #134
        // finished what this addendum started, so total absence no longer yields no flags.
        List<int[]> compIdsList = new ArrayList<>();
        List<Boolean> compIsCoalesce = new ArrayList<>();
        for (List<String> comp : components)
        {
            int[] ids = new int[comp.size()];
            int n = 0;
            for (String c : comp)
            {
                int idx = meta.getColumnIndex(c);
                if (idx >= 0)
                {
                    ids[n++] = idx;
                }
            }
            if (n == 0)
            {
                continue;
            }
            compIdsList.add(Arrays.copyOf(ids, n));
            compIsCoalesce.add(comp.size() >= 2);
        }
        if (compIdsList.isEmpty())
        {
            // EC-44 (Fix #134): no component survives ⇒ nothing can differentiate one row from
            // another ⇒ one group over the whole table, the same answer partition() gives when no
            // singleton column survives. Fix #133 left this branch returning null ("the previous
            // total-absence contract"); that inherited behaviour was the last place the engine
            // disagreed with its own documented contract.
            long rowCount = table.getRowCount();
            return rowCount == 0 ? List.of() : List.of(allRows(rowCount));
        }

        long rowCount = table.getRowCount();
        Map<List<KeyPart>, List<Integer>> keyed = new LinkedHashMap<>();
        for (int r = 0; r < rowCount; r++)
        {
            List<KeyPart> key = new ArrayList<>(compIdsList.size());
            boolean missing = false;
            for (int ci = 0; ci < compIdsList.size(); ci++)
            {
                KeyPart v = componentKeyValue(table, compIdsList.get(ci), r, compIsCoalesce.get(ci),
                        policy);
                if (v == null)
                {
                    missing = true;
                    break;
                }
                key.add(v);
            }
            if (missing)
            {
                // A missing component (genuine-missing singleton, or all-unpopulated coalesce
                // group) drops the row from grouping — the isBlockKeyMissing contract. Reached only
                // when the policy discards; a keep-missings policy resolves every component to a
                // KeyPart, so `missing` never becomes true (see componentKeyValue).
                continue;
            }
            keyed.computeIfAbsent(key, _ -> new ArrayList<>()).add(r);
        }
        List<int[]> out = new ArrayList<>(keyed.size());
        for (List<Integer> g : keyed.values())
        {
            int[] arr = new int[g.size()];
            for (int i = 0; i < arr.length; i++)
            {
                arr[i] = g.get(i);
            }
            out.add(arr);
        }
        return out;
    }


    /**
     * The EC-24 key identity of one component at absolute row {@code r}, or {@code null} when the
     * component is missing (the row then drops from grouping). A singleton component reads its
     * single column: a blank drops the row under a discarding policy and keeps its own
     * {@link KeyPart} identity under a keeping one ({@code W38-A1} / Fix #249 — a kept
     * {@code Missing(MIS)} used to render its display string {@code "."} here and key-collide with
     * a real {@code "."}, ruling part 4's named literal). A coalesce-group returns the first column
     * whose value is populated (non-missing and not {@code strip().isEmpty()}) as a
     * {@link KeyPart.Present}; if none qualifies the component is missing ({@code null}) under a
     * discarding policy and the single all-unpopulated bucket {@link KeyPart#EMPTY} under a keeping
     * one — the component is a <em>derived</em> "first populated" value, not a cell, so "nothing
     * populated" is one state, exactly the {@code ""} fold it replaces.
     */
    private static @Nullable KeyPart componentKeyValue(IDataTable table, int[] colIds, long r,
            boolean declaredCoalesce, GroupKeyPolicy policy)
    {
        if (!declaredCoalesce)
        {
            // Singleton component: the caller's policy decides both what counts as blank and what
            // happens to it. Under DROP_MISSING_KEYS (the shipped default) a blank key component
            // drops the row, matching the delegated index-based `group` path.
            //
            // ⭐ W32-E3 (owner, 2026-08-12): "blank" here now covers a literal "" as well as a
            // genuine missing marker. The comment this replaced said the opposite — "⚠
            // MISSING_ONLY,
            // not MISSING_OR_EMPTY: the blankness notion must NOT fold \"\" here" — and it was
            // correct until the ruling. It is kept in the record rather than deleted because the
            // constraint it protected still holds in a weaker form: this branch and the delegated
            // `group` path must agree about which cells are blank, and they now agree on
            // MISSING_OR_EMPTY. ⛔ They still must NOT adopt COALESCE_COMPONENT's whitespace notion,
            // which is the coalesce branch's alone (EC-24 / FDA-SE2279).
            KeyPart part = policy.keyPart(table.getColumn(colIds[0]).getDataValue(r));
            if (part.present())
            {
                return part;
            }
            return policy.keepMissings() ? part : null;
        }
        // ⚠⚠ A coalesce component uses COALESCE_COMPONENT's whitespace-aware notion regardless of
        // the caller's policy — "populated" is the question being asked, and a space-filled
        // USUBJID must fall through to POOLID (EC-24 / Q-5, FDA-SE2279). Only the disposition for
        // an all-unpopulated component follows the caller.
        for (int cid : colIds)
        {
            IDataValue dv = table.getColumn(cid).getDataValue(r);
            KeyPart p = GroupKeyPolicy.COALESCE_COMPONENT.keyPart(dv);
            if (p.present())
            {
                return p;
            }
        }
        // Every column of the component is unpopulated. Discarding drops the row (today's
        // behaviour, reachable by FDA-SE2279 alone); keeping resolves the component to the one
        // all-unpopulated bucket so the row groups with the other rows that have neither a
        // subject nor a pool.
        return policy.keepMissings() ? KeyPart.EMPTY : null;
    }

    // -------------------------------------------------------------------------
    // has_multiple_values_for (functional dependency)
    // -------------------------------------------------------------------------


    /**
     * The {@code has_multiple_values_for} functional-dependency check over a sequence of rows
     * addressed by {@code rowAt} (position {@code i} ⇒ absolute row {@code rowAt.applyAsInt(i)}).
     * Returns a {@link java.util.BitSet} over <i>positions</i> {@code [0, sequenceSize)} — the
     * caller maps a set position {@code i} back to its absolute row {@code rowAt.applyAsInt(i)}. A
     * position fires when its key value ({@code valueCol}) maps to more than one distinct dependent
     * value ({@code nameCol}) across the sequence.
     *
     * <p>
     * With {@code includeEmpty == false} a position whose key <b>or</b> dependent is blank
     * ({@code ""} or a genuine missing — not {@link KeyPart.Present}) is excluded from the
     * dependency entirely — it neither seeds a key nor ever fires (operator-examples.md D.13). With
     * {@code includeEmpty == true} (Fix #121, Java-only) the exclusion is disabled: a blank is a
     * real key and a real dependent value, so a key mapping to a populated dependent on one row and
     * a blank dependent on another has two distinct dependents and fires — including on the blank
     * rows. Since {@code W38-A1} (Fix #249) a participating blank keeps its own {@link KeyPart}
     * identity — {@code ""} and each missing marker are distinct keys and distinct dependent
     * values, exactly as they are distinct groups everywhere blanks are kept.
     *
     * @param nameCol
     *            the dependent column (the {@code name} operand)
     * @param valueCol
     *            the key column (the {@code value} operand)
     * @param rowAt
     *            position-to-row mapping
     * @param sequenceSize
     *            the number of positions
     * @param includeEmpty
     *            {@code true} to let {@code ""} keys and dependents participate
     * @return the violating positions
     */
    public static BitSet hasMultipleValuesForRows(IDataTableColumn nameCol,
            IDataTableColumn valueCol, IntUnaryOperator rowAt, int sequenceSize,
            boolean includeEmpty)
    {
        Map<KeyPart, Set<KeyPart>> keyToDependents = collectKeyToDependents(nameCol, valueCol,
                rowAt, sequenceSize, includeEmpty);
        Set<KeyPart> badKeys = keysWithMultipleDependents(keyToDependents);

        BitSet result = new BitSet(sequenceSize);
        if (badKeys.isEmpty())
        {
            return result;
        }
        for (int i = 0; i < sequenceSize; i++)
        {
            long r = rowAt.applyAsInt(i);
            KeyPart key = keyPart(valueCol, r);
            if (!includeEmpty && (!key.present() || !keyPart(nameCol, r).present()))
            {
                // D.13: a row with a blank key or dependent is excluded — it never fires. A TYPE
                // test, not a rendering test (W38-A1): Empty and Missing are excluded, whatever
                // they would render as.
                continue;
            }
            if (badKeys.contains(key))
            {
                result.set(i);
            }
        }
        return result;
    }


    private static Map<KeyPart, Set<KeyPart>> collectKeyToDependents(IDataTableColumn nameCol,
            IDataTableColumn valueCol, IntUnaryOperator rowAt, int sequenceSize,
            boolean includeEmpty)
    {
        Map<KeyPart, Set<KeyPart>> keyToDependents = new HashMap<>();
        for (int i = 0; i < sequenceSize; i++)
        {
            long r = rowAt.applyAsInt(i);
            KeyPart key = keyPart(valueCol, r);
            KeyPart dep = keyPart(nameCol, r);
            if (!includeEmpty && (!key.present() || !dep.present()))
            {
                // D.13: a blank key or dependent never enters the functional dependency (type
                // test — see hasMultipleValuesForRows).
                continue;
            }
            keyToDependents.computeIfAbsent(key, _ -> new HashSet<>()).add(dep);
        }
        return keyToDependents;
    }


    /**
     * Reads {@code col} at the absolute row {@code r} as its {@link KeyPart} identity under
     * {@link GroupKeyPolicy#FOLD_BLANK_KEYS} — the treatment of the grouping operators that
     * <em>keep</em> a blank as a real value. Until {@code W38-A1} (Fix #249) this folded every
     * blank to the one string {@code ""}; a blank now keeps its own identity ({@code Empty} vs
     * {@code Missing(marker)}), so kept blanks form separate groups and no missing marker can equal
     * a real value (see {@link KeyPart}).
     */
    private static KeyPart keyPart(IDataTableColumn col, long r)
    {
        return keyComponent(col, r, GroupKeyPolicy.FOLD_BLANK_KEYS);
    }


    /**
     * One <b>grouping-key</b> component: the {@link KeyPart} identity of {@code col} at absolute
     * row {@code r} under {@code policy} ({@link GroupKeyPolicy#keyPart}). Under
     * {@link GroupKeyPolicy#FOLD_BLANK_KEYS} this is exactly
     * {@link #keyPart(IDataTableColumn, long)} — which is the point:
     * {@code targetIsNotSortedByViolations} carried an inline <em>copy</em> of the old fold rather
     * than a call to it, so the engine had two implementations of one idea. Both now call here.
     *
     * <p>
     * ⚠ This is the <b>group-membership</b> axis only. It is deliberately <em>not</em> used for the
     * D.13 / D.2 <em>value-participation</em> decisions in {@link #hasMultipleValuesForRows} and
     * {@code flagInconsistentGroupMinority}, which decide whether a blank <em>target</em> counts as
     * a value — a different question, governed by {@code include_empty} (Fix #121), and one that
     * {@code keep_missings} must not silently reach. (Those sites test the {@code KeyPart}'s
     * <em>type</em>, never a rendering — the arm1 bug class this type retired.)
     * </p>
     */
    private static KeyPart keyComponent(IDataTableColumn col, long r, GroupKeyPolicy policy)
    {
        return policy.keyPart(col.getDataValue(r));
    }


    /**
     * {@code true} when {@code policy} discards blank keys and any of {@code keyColIds} is blank at
     * row {@code r} — the per-row twin of {@code IndexHelper.isBlockKeyMissing} for the key
     * builders that compute keys row by row instead of over index blocks. Always {@code false}
     * under a keep-missings policy, so the shipped fold sites are unaffected.
     */
    private static boolean rowKeyDiscarded(IDataTable table, int[] keyColIds, long r,
            GroupKeyPolicy policy)
    {
        if (policy.keepMissings())
        {
            return false;
        }
        for (int cid : keyColIds)
        {
            if (policy.isBlankKeyComponent(table.getColumn(cid).getDataValue(r)))
            {
                return true;
            }
        }
        return false;
    }


    /**
     * Builds the composite tuple key for row {@code r} over {@code keyColIds} — one {@link KeyPart}
     * per key column, so distinct tuples cannot collide by construction ({@code W38-A1}; record
     * equality is component-wise, no string joining is involved). For each key column with a
     * non-{@code null} {@code colPattern} entry, a {@link KeyPart.Present} value is first replaced
     * by its first regex match; a non-matching (or empty-matching) cell becomes
     * {@link KeyPart#EMPTY} — the bucket a literal-{@code ""} cell of that column occupies.
     * (Pre-W38-A1 every blank shared that bucket; a marker-missing cell now keeps its own identity,
     * so a non-matching value merges with {@code ""} cells but no longer with genuine missings —
     * the ruled identity, applied to the normalized value.) Blank cells are never regex-normalized:
     * whether to normalize is a question about a <em>value</em>, so it is answered by the
     * component's type, not by its rendering. Mirrors Python {@code is_unique_set}'s per-column
     * {@code apply_regex} normalization.
     *
     * @param table
     *            the dataset
     * @param keyColIds
     *            the key column indices
     * @param colPattern
     *            per-key-column pattern (parallel to {@code keyColIds}); {@code null} entry ⇒ no
     *            normalization for that column
     * @param r
     *            the absolute row
     * @return the composite key — the per-column {@link KeyPart} tuple (list equality is the key
     *         identity)
     */
    private static List<KeyPart> foldedKey(IDataTable table, int[] keyColIds,
            @Nullable Pattern[] colPattern, long r, GroupKeyPolicy policy)
    {
        List<KeyPart> parts = new ArrayList<>(keyColIds.length);
        for (int i = 0; i < keyColIds.length; i++)
        {
            KeyPart v = keyComponent(table.getColumn(keyColIds[i]), r, policy);
            Pattern p = colPattern[i];
            if (p != null && v.present())
            {
                // A regex-extracted key is a DERIVED text identity, for numeric components too —
                // the pattern always matched the rendered text before D84a, and a computed key's
                // drift is the author's problem (D64g).
                Matcher m = p.matcher(v.reportingForm());
                String g = m.find() ? m.group() : "";
                v = g.isEmpty() ? KeyPart.EMPTY : new KeyPart.Present(g);
            }
            parts.add(v);
        }
        return parts;
    }


    /**
     * For each key column, the {@link Pattern} to normalize it with, or {@code null} to leave it
     * verbatim. Mirrors Python {@code is_unique_set}: a column is normalized only when its first
     * non-missing value matches {@code regex} (so e.g. a non-date column under a date pattern is
     * left alone). A {@code null} / empty / invalid pattern disables normalization for every column
     * (the lenient legacy contract — a bad pattern never throws here).
     *
     * @param table
     *            the dataset
     * @param keyColIds
     *            the key column indices
     * @param rowCount
     *            the row count
     * @param regex
     *            the {@code regex=} kwarg, or {@code null}
     * @return a per-key-column pattern array (parallel to {@code keyColIds}), all {@code null} when
     *         normalization is disabled
     */
    static @Nullable Pattern[] regexColumnPatterns(IDataTable table, int[] keyColIds, int rowCount,
            @Nullable String regex)
    {
        Pattern[] out = new Pattern[keyColIds.length];
        if (regex == null || regex.isEmpty())
        {
            return out;
        }
        Pattern p;
        try
        {
            p = Pattern.compile(regex);
        }
        catch (PatternSyntaxException _)
        {
            return out;
        }
        for (int i = 0; i < keyColIds.length; i++)
        {
            IDataTableColumn col = table.getColumn(keyColIds[i]);
            for (int r = 0; r < rowCount; r++)
            {
                KeyPart part = keyPart(col, r);
                if (part.present())
                {
                    // Gate on the first non-blank value only (Python's sample_value), matching
                    // the whole-column normalize-or-leave decision. A type test: a blank never
                    // supplies the sample, whatever it would render as (W38-A1). The sample is
                    // the rendered text either way — the pattern question is textual.
                    if (p.matcher(part.reportingForm()).find())
                    {
                        out[i] = p;
                    }
                    break;
                }
            }
        }
        return out;
    }


    /**
     * The subset of keys whose dependent-value set has more than one distinct entry — the "key maps
     * to multiple values" predicate shared by {@code has_multiple_values_for} and the bidirectional
     * {@code not is_unique_relationship}.
     *
     * @param <K>
     *            the key identity type ({@link KeyPart}, a {@code KeyPart} tuple, …)
     * @param <V>
     *            the dependent identity type
     * @param keyToDependents
     *            key ⇒ distinct-dependent-values map
     * @return the keys with two or more distinct dependents
     */
    public static <K, V> Set<K> keysWithMultipleDependents(Map<K, Set<V>> keyToDependents)
    {
        Set<K> badKeys = new HashSet<>();
        for (Map.Entry<K, Set<V>> e : keyToDependents.entrySet())
        {
            if (e.getValue().size() > 1)
            {
                badKeys.add(e.getKey());
            }
        }
        return badKeys;
    }

    // -------------------------------------------------------------------------
    // present_on_multiple_rows_within / not_present_on_multiple_rows_within
    // -------------------------------------------------------------------------


    /**
     * Flags every row of each group whose size matches the {@code flagMultiple} predicate:
     * {@code flagMultiple == true} fires groups of size &ge; 2 ({@code present_on_multiple_rows_
     * within}), {@code false} fires singletons ({@code not_present_on_multiple_rows_within}). The
     * groups are partitioned on the composite {@code (within, name)} key, so a "group" is the set
     * of rows sharing both the {@code within} value and the {@code name} value.
     *
     * @param groups
     *            the composite-key row groups (from {@link #group})
     * @param flagMultiple
     *            fire size&ge;2 groups when {@code true}, singletons when {@code false}
     * @param result
     *            the absolute-row violation set to populate
     */
    public static void flagGroupsBySize(List<int[]> groups, boolean flagMultiple, BitSet result)
    {
        for (int[] g : groups)
        {
            if (flagMultiple == (g.length >= 2))
            {
                for (int r : g)
                {
                    result.set(r);
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // empty_within_except_last_row
    // -------------------------------------------------------------------------


    /**
     * For one group, orders the rows by {@code orderCol} ({@link #sortByOrderColumn}:
     * {@link CellOrder}) and flags every row except the last whose {@code nameCol} value is
     * missing/empty ({@code empty_within_except_last_row}).
     *
     * @param nameCol
     *            the checked column
     * @param orderCol
     *            the ordering column
     * @param rows
     *            the group's absolute row indices (sorted in place)
     * @param result
     *            the absolute-row violation set to populate
     */
    public static void flagEmptyExceptLastRow(IDataTableColumn nameCol, IDataTableColumn orderCol,
            int[] rows, BitSet result)
    {
        flagEmptyExceptLastRow(nameCol, orderCol, false, rows, result);
    }


    /**
     * {@link #flagEmptyExceptLastRow(IDataTableColumn, IDataTableColumn, int[], BitSet)} with a
     * {@code num(COL)} key ({@code PLAN-feature-engine-language} EL1): {@code numeric} orders the
     * group by the converted cells.
     *
     * @param nameCol
     *            the checked column
     * @param orderCol
     *            the ordering column
     * @param numeric
     *            {@code true} for a {@code num(COL)} key
     * @param rows
     *            the group's absolute row indices (sorted in place)
     * @param result
     *            the absolute-row violation set to populate
     */
    public static void flagEmptyExceptLastRow(IDataTableColumn nameCol, IDataTableColumn orderCol,
            boolean numeric, int[] rows, BitSet result)
    {
        sortByOrderColumn(rows, orderCol, numeric);
        for (int i = 0; i < rows.length - 1; i++)
        {
            int r = rows[i];
            IDataValue dv = nameCol.getDataValue(r);
            if (ScalarSemantics.isMissing(dv) || dv.getValueAsString().isEmpty())
            {
                result.set(r);
            }
        }
    }

    // -------------------------------------------------------------------------
    // does_not_have_next_corresponding_record
    // -------------------------------------------------------------------------

    /**
     * EC-87 — the relation two neighbouring cells must stand in for a "corresponding record" to
     * exist. {@link #identityCorresponds} is the shipped default and the {@code W38-A1} contract; a
     * comparison relation supplied by {@code ExprCompiler} (the {@code relation=} kwarg) is applied
     * <b>in disjunction with</b> it, never instead of it (design decision D-1 of
     * {@code PLAN-next-record-value-comparison.md}), so a relation can only ever <em>widen</em>
     * what corresponds.
     *
     * <p>
     * ⚑ The relation is injected rather than computed here on purpose: the comparison primitives
     * live in {@code expr.eval} ({@code IsoDateComparison}, the numeric order), and the dependency
     * direction is {@code expr.eval → exec}. Calling them from this package would make the two
     * mutually dependent. Do not "simplify" this into a {@code String} relation parameter — that is
     * the same inversion. Since {@code SVY OQ9} (B5 S9, 2026-10-16) the caller chooses the
     * comparison arm <b>once per run from the two operand columns' declared kinds</b> (Num/Num
     * numeric, Char/Char the ISO hull, a mixed pair the rule's ERROR; an all-blank column takes no
     * part) and hands the chosen relation in; this seam sees one relation per run, never a per-cell
     * dispatch.
     * </p>
     */
    @FunctionalInterface
    public interface NeighbourRelation
    {

        /**
         * Decides whether the next ordered row corresponds to the current one.
         *
         * @param current
         *            the current row's {@code nameCol} cell
         * @param next
         *            the next ordered row's {@code valueCol} cell
         * @return {@code true} iff a corresponding record exists (i.e. the row does NOT fire)
         */
        boolean corresponds(IDataValue current, IDataValue next);
    }

    /**
     * The shipped, relation-free correspondence: {@link KeyPart} identity under
     * {@link GroupKeyPolicy#FOLD_BLANK_KEYS}. {@code "" == ""} means a corresponding record exists
     * and does not fire (operator-examples.md D.5), and since {@code W38-A1} (Fix #249) a genuine
     * missing corresponds only to the <em>same</em> missing marker — never to {@code ""} and never
     * to any real value.
     */
    public static boolean identityCorresponds(IDataValue aCurrent, IDataValue aNext)
    {
        return GroupKeyPolicy.FOLD_BLANK_KEYS.keyPart(aCurrent)
                .equals(GroupKeyPolicy.FOLD_BLANK_KEYS.keyPart(aNext));
    }


    /**
     * For one group, orders the rows by {@code orderCol} ({@link #sortByOrderColumn}:
     * {@link CellOrder}) and flags every row (except the last) whose {@code nameCol} value does not
     * correspond to the {@code valueCol} value on the next ordered row
     * ({@code does_not_have_next_corresponding_record}), the correspondence supplied by the caller
     * (EC-87, {@code relation=}).
     *
     * @param nameCol
     *            the current-row column
     * @param valueCol
     *            the next-row comparison column
     * @param orderCol
     *            the ordering column
     * @param rows
     *            the group's absolute row indices (sorted in place)
     * @param result
     *            the absolute-row violation set to populate
     * @param relation
     *            see {@link NeighbourRelation}; a rule that authors no {@code relation=} runs under
     *            {@link #identityCorresponds} — the two cells compared as their {@link KeyPart}
     *            identities
     */
    public static void flagNoNextCorrespondingRecord(IDataTableColumn nameCol,
            IDataTableColumn valueCol, IDataTableColumn orderCol, int[] rows, BitSet result,
            NeighbourRelation relation)
    {
        flagNoNextCorrespondingRecord(nameCol, valueCol, orderCol, false, rows, result, relation);
    }


    /**
     * {@link #flagNoNextCorrespondingRecord(IDataTableColumn, IDataTableColumn, IDataTableColumn, int[], BitSet, NeighbourRelation)}
     * with a {@code num(COL)} key ({@code PLAN-feature-engine-language} EL1).
     *
     * @param nameCol
     *            the current record's column
     * @param valueCol
     *            the next record's column
     * @param orderCol
     *            the ordering column
     * @param numeric
     *            {@code true} for a {@code num(COL)} key
     * @param rows
     *            the group's absolute row indices (sorted in place)
     * @param result
     *            the absolute-row violation set to populate
     * @param relation
     *            the correspondence
     */
    public static void flagNoNextCorrespondingRecord(IDataTableColumn nameCol,
            IDataTableColumn valueCol, IDataTableColumn orderCol, boolean numeric, int[] rows,
            BitSet result, NeighbourRelation relation)
    {
        sortByOrderColumn(rows, orderCol, numeric);
        for (int i = 0; i < rows.length - 1; i++)
        {
            int currentRow = rows[i];
            int nextRow = rows[i + 1];
            if (!relation.corresponds(nameCol.getDataValue(currentRow),
                    valueCol.getDataValue(nextRow)))
            {
                result.set(currentRow);
            }
        }
    }

    // -------------------------------------------------------------------------
    // Ordering
    // -------------------------------------------------------------------------


    /**
     * Sorts a group's row indices in place by the one ascending key {@code orderCol} — the
     * {@link CellOrder} order of {@code is_sorted_by} and {@code sequence}
     * ({@link SortKeys#sortRowsByColumn}; {@code PLAN-by-key-numeric-order}, owner BK1): the key
     * classified over the group's cells, a numeric key by value ({@code 9} before {@code 10}), any
     * other ISO part by part with the UTC offset applied first, then text; the blank ({@code ""},
     * whitespace only) and missing cells first, tied. The sort is stable, so rows with equal keys
     * keep their original relative order. ⚠ Before, the cells' text was compared whatever the
     * column's type ({@code "10"} before {@code "9"}). A group of fewer than two rows is already in
     * order and is left as it is, undecorated.
     *
     * @param rows
     *            the absolute row indices to sort in place
     * @param orderCol
     *            the ordering column
     */
    public static void sortByOrderColumn(int[] rows, IDataTableColumn orderCol)
    {
        sortByOrderColumn(rows, orderCol, false);
    }


    /**
     * {@link #sortByOrderColumn(int[], IDataTableColumn)} with a {@code num(COL)} key
     * ({@code PLAN-feature-engine-language} EL1): {@code numeric} orders by the converted cells, an
     * unconvertible cell first with the missings.
     *
     * @param rows
     *            the absolute row indices to sort in place
     * @param orderCol
     *            the ordering column
     * @param numeric
     *            {@code true} for a {@code num(COL)} key
     */
    public static void sortByOrderColumn(int[] rows, IDataTableColumn orderCol, boolean numeric)
    {
        if (rows.length < 2)
        {
            return;
        }
        int[] ordered = SortKeys.sortRowsByColumn(orderCol, numeric, rows);
        System.arraycopy(ordered, 0, rows, 0, rows.length);
    }

    // -------------------------------------------------------------------------
    // target_is_not_sorted_by
    // -------------------------------------------------------------------------


    /**
     * The {@code target_is_not_sorted_by} verdict: groups rows by the composite {@link KeyPart}
     * tuple of the {@code withinCols} present in the table ({@code PLAN-engine-corpus-unowned-gaps}
     * UG-1, UG-D1: one column or several; an absent member drops out, EC-44 — one whole-table
     * bucket when the list is empty or no member is present; under the shipped
     * {@link GroupKeyPolicy#FOLD_BLANK_KEYS} blank within values are kept, each blank kind its own
     * bucket — {@code W38-A1}), and within each group of &ge; 2 rows orders by the {@code keys} —
     * {@link CellOrder} per key, classified over the group's cells (a numeric key by value, any
     * other ISO-then-text; runbook W2 SB2, the total order {@code sequence} reads), each key in its
     * own direction, a blank or missing key cell placed by the key's {@code nulls=} — first unless
     * {@code nulls="last"}, whatever the direction, two of them tied (runbook W2 SB1;
     * {@link SortKeys#sortRowsPlacingNulls}); if the {@code targetCol} is then not monotonically
     * non-decreasing — compared numeric-first, string-fallback (so {@code "2" < "10"}) — every row
     * of that group is flagged. Empty {@code keys}, a missing target column, or
     * {@code rowCount <= 1} yields no violations; an absent key column orders nothing.
     *
     * <p>
     * This deliberately uses its own value-keyed grouping (not {@link #group}) because blank within
     * values are KEPT rather than dropped — each blank kind its own bucket ({@code W38-A1}), where
     * {@link #group} under a discarding policy excludes a blank-keyed row. (The retired legacy
     * operator pooled every blank into one {@code ""} bucket; W38-A1 replaced that pooling with the
     * per-kind buckets.)
     * </p>
     *
     * <p>
     * ⚠ Keeping blanks is questionable for an <em>ordering</em> operator and this is the surface
     * where that shows most sharply: pooling the blank-keyed rows (all-{@code ""}, or
     * all-one-marker) fabricates a record chain, so one subject's last row is compared against
     * another subject's first and the operator reports a sort violation that the data never
     * asserted. Five shipped rules reach this site ({@code CDISC-CG0620}, {@code CDISC-CG0662},
     * {@code CDISC-SEND-0130}, {@code CDISC-SEND-0130.1}, {@code CDISC-SEND-0354}). Correcting them
     * is an <b>authoring</b> change — declaring {@code keep_missings: false} — and is deliberately
     * <em>not</em> done by changing this default, so that the change is visible per rule and its
     * finding delta attributable.
     * </p>
     *
     * @param withinCols
     *            the {@code within=} members (empty = no partition)
     * @param policy
     *            what a blank {@code within} key component means
     */
    public static BitSet targetIsNotSortedByViolations(IDataTable table, int rowCount,
            @Nullable String targetCol, List<SortKeys.ResolvedKey> keys, List<String> withinCols,
            GroupKeyPolicy policy)
    {
        if (targetCol == null || keys.isEmpty())
        {
            return new BitSet();
        }
        DataTableMeta meta = table.getMetaData();
        int targetIdx = meta.getColumnIndex(targetCol);
        if (targetIdx < 0 || rowCount <= 1)
        {
            return new BitSet();
        }
        // UG-1 (UG-D1): the within key is the composite tuple of the members present (EC-44: an
        // absent member drops out; none left = the whole table one group), built by the one tuple
        // builder — an array of nulls, never null: foldedKey reads colPattern[i] unguarded
        int[] withinKeyIdx = presentColumnIds(meta, withinCols);
        @Nullable
        Pattern[] verbatim = new Pattern[withinKeyIdx.length];
        Map<List<KeyPart>, List<Integer>> groups = new LinkedHashMap<>();
        for (int r = 0; r < rowCount; r++)
        {
            if (rowKeyDiscarded(table, withinKeyIdx, r, policy))
            {
                // A discarding policy drops a blank-keyed row rather than chaining it to the other
                // blank-keyed rows. Never reached under the shipped FOLD_BLANK_KEYS default.
                continue;
            }
            groups.computeIfAbsent(foldedKey(table, withinKeyIdx, verbatim, r, policy),
                    _ -> new ArrayList<>()).add(r);
        }

        BitSet result = new BitSet(rowCount);
        for (List<Integer> groupRows : groups.values())
        {
            if (groupRows.size() < 2)
            {
                continue;
            }
            int[] members = new int[groupRows.size()];
            for (int i = 0; i < members.length; i++)
            {
                members[i] = groupRows.get(i);
            }
            // SB2: CellOrder per key, decorated once per group (never a re-read per comparison)
            int[] ordered = SortKeys.sortRowsPlacingNulls(table, keys, members);
            String prevTarget = null;
            for (int r : ordered)
            {
                IDataValue dv = table.getColumn(targetIdx).getDataValue(r);
                String cur = ScalarSemantics.isMissing(dv) ? "" : dv.getValueAsString();
                if (prevTarget != null && compareNumericFirstStringFallback(prevTarget, cur) > 0)
                {
                    for (int rr : groupRows)
                    {
                        result.set(rr);
                    }
                    break;
                }
                prevTarget = cur;
            }
        }
        return result;
    }


    /**
     * Comparator for {@link #targetIsNotSortedByViolations}. SDTM {@code --SEQ} values are integers
     * stored as strings; a plain string compare would mis-order {@code "10"} vs {@code "2"}. Prefer
     * numeric comparison, falling back to string when either value is non-numeric.
     */
    private static int compareNumericFirstStringFallback(String a, String b)
    {
        try
        {
            return Double.compare(Double.parseDouble(a), Double.parseDouble(b));
        }
        catch (NumberFormatException _)
        {
            return a.compareTo(b);
        }
    }

    // -------------------------------------------------------------------------
    // not is_unique_relationship (bidirectional 1:1)
    // -------------------------------------------------------------------------


    /**
     * The {@code not is_unique_relationship(NAME, keys=[V1, V2, …])} verdict: flags rows whose
     * {@code nameColName} value and the <i>tuple</i> {@code (valueColNames…)} are not a 1:1
     * (bijective) mapping — some name maps to multiple distinct value tuples, or some value tuple
     * maps to multiple names (a single {@code keys=[V]} is the plain two-column relation). A value
     * column absent from the table is dropped (the legacy contract); if none remain the
     * relationship has no comparator side and nothing fires. A row whose name <i>or any</i> value
     * component is blank — empty or genuine-missing, i.e. not {@link KeyPart.Present} — is excluded
     * as a non-participant: such a cell is neither a key nor ever flagged. (This is the
     * key-exclusion half of Python's {@code dropna(how="all")} + empty-key skip; Java does not
     * additionally implement Python's {@code has_null} decode-present/code-blank flag — that signal
     * is owned by the dedicated decode/code coverage rules, see plan J1/1b.)
     *
     * @param table
     *            the dataset
     * @param rowCount
     *            the row count
     * @param nameColName
     *            the name (target) column
     * @param valueColNames
     *            the comparator tuple columns
     * @return the violating absolute rows
     */
    public static BitSet relationshipNotUniqueViolations(IDataTable table, int rowCount,
            @Nullable String nameColName, List<String> valueColNames)
    {
        if (nameColName == null || rowCount <= 0)
        {
            return new BitSet();
        }
        DataTableMeta meta = table.getMetaData();
        int nameIdx = meta.getColumnIndex(nameColName);
        // EC-53: unlike uniqueSetViolations this early-out is a FAST PATH, not a carve-out — it
        // agrees with the all-missing contract instead of overriding it. An absent name column is
        // blank on every row, and a blank cell is a NON-PARTICIPANT here (see `participates`
        // below), so the relation would end up with zero participants and flag nothing. Same
        // answer, computed in O(1). Pinned by
        // GroupSemanticsRelationshipTest.absentNameColumnMatchesAllBlankNameColumn.
        // ⚠ blank-vs-whitespace: `participates` is a KeyPart TYPE test, so a WHITESPACE-ONLY cell
        // (Present(" ")) does participate — unlike participatingTarget() below, which also
        // excludes whitespace-only values. That distinction does not affect this early-out (an
        // absent column is blank, never " "), but do not paraphrase the two as the same test.
        if (nameIdx < 0)
        {
            return new BitSet();
        }
        int[] valueIdx = valueColNames.stream().mapToInt(meta::getColumnIndex).filter(c -> c >= 0)
                .toArray();
        if (valueIdx.length == 0)
        {
            return new BitSet();
        }
        // PLAN-corej-memory-footprint §2.5 (sink D's census row 5): the two sides as two identity
        // GroupIndex instances over the PARTICIPATING rows — the name, and the value tuple
        // (component-wise
        // KeyPart identity, so distinct tuples cannot collide, W38-A1) — instead of a KeyPart, a
        // List<KeyPart> and two map-of-set entries per row. A row participates when the name and
        // every value component is PRESENT (a KeyPart TYPE test: a blank or missing cell is a
        // non-participant, a whitespace-only one participates). A name with more than one
        // distinct value tuple — or a tuple with more than one name — is exactly a group of one
        // side whose rows do not all share the other side's group.
        long start = GroupingCounters.start();
        KeyColumn[] name = KeyColumns.of(table, rowCount, new int[]
        {
                nameIdx
        }, null, "is_unique_relationship");
        KeyColumn[] values = KeyColumns.of(table, rowCount, valueIdx, null,
                "is_unique_relationship");
        java.util.function.IntPredicate participates = r -> !KeyColumns.anyBlank(name, r,
                GroupKeyPolicy.FOLD_BLANK_KEYS)
                && !KeyColumns.anyBlank(values, r, GroupKeyPolicy.FOLD_BLANK_KEYS);
        GroupIndex byName = GroupIndex.build(rowCount, name, participates);
        GroupIndex byValues = GroupIndex.build(rowCount, values, r -> byName.groupOf(r) >= 0);
        if (start != 0)
        {
            // only when the instrument is on: the combined key column array exists for the
            // instrument alone (no allocation while it is off)
            int[] keyColumns = new int[valueIdx.length + 1];
            keyColumns[0] = nameIdx;
            System.arraycopy(valueIdx, 0, keyColumns, 1, valueIdx.length);
            GroupingCounters.built(start, table, keyColumns, null, "is_unique_relationship");
        }
        boolean[] nameNotUnique = mixedPartner(byName, byValues);
        boolean[] valuesNotUnique = mixedPartner(byValues, byName);
        BitSet result = new BitSet(rowCount);
        for (int r = 0; r < rowCount; r++)
        {
            int a = byName.groupOf(r);
            if (a >= 0 && (nameNotUnique[a] || valuesNotUnique[byValues.groupOf(r)]))
            {
                result.set(r);
            }
        }
        return result;
    }


    /**
     * Per group of {@code side}: whether its rows fall into more than one group of {@code other} —
     * the "more than one distinct dependent" of a 1:1 relation's one side, without a set.
     */
    private static boolean[] mixedPartner(GroupIndex side, GroupIndex other)
    {
        boolean[] mixed = new boolean[side.groupCount()];
        for (int g = 0; g < mixed.length; g++)
        {
            int partner = other.groupOf(side.representative(g));
            for (int i = 1, n = side.size(g); i < n; i++)
            {
                if (other.groupOf(side.rowAt(g, i)) != partner)
                {
                    mixed[g] = true;
                    break;
                }
            }
        }
        return mixed;
    }

    // -------------------------------------------------------------------------
    // not is_unique_set / is_unique_set (key-tuple uniqueness)
    // -------------------------------------------------------------------------


    /**
     * The {@code not is_unique_set} ({@code flagDuplicates == true}) / {@code is_unique_set}
     * ({@code false}) verdict over the key tuple {@code keyCols}. <b>No member is privileged</b>
     * (owner requirement #1, 2026-08-23, {@code is_unique_set([V1, V2, …])}): a member absent from
     * the table is dropped and the check regroups on the survivors — including the first (EC-53 /
     * Fix #143, now stated without a "target"); a {@code null} member (an unresolved operand — a
     * {@code $}-ref that resolved to nothing, a non-column expression) takes the <em>same</em> drop
     * (D-4), because a member resolving to nothing cannot discriminate any more than an absent
     * column can. {@code ""} and a genuine missing are real, distinct key components (D.1 keep
     * axis; {@code W38-A1}). When every member drops the tuple is empty and every row shares one
     * key — the documented degenerate case ({@code flagDuplicates} floods, its complement is
     * empty); an <em>authored</em> empty list is rejected at load instead
     * ({@code RulePackageLoader.validateInlineUniqueSetShape}).
     *
     * <p>
     * <b>Why an absent member is dropped rather than treated as a carve-out (EC-53 / Fix #143).</b>
     * The house contract is that an absent column is a column whose values are all missing (EC-43 /
     * Fix #139), and D.1 makes {@code ""} a real key value here — so a present-but-all-blank member
     * contributes the <em>same</em> component to every row's tuple and cannot tell two rows apart.
     * Dropping it is therefore exact, not an approximation: it is the identical partition. Before
     * Fix #143 the first member ("target") answered absence with an empty {@code BitSet} for both
     * polarities ("not applicable"); that was the last surviving carve-out from the all-missing
     * contract. The over-firing shape those defects were filed for does <b>not</b> return: the
     * rules exposed to it ({@code CDISC-CG0536}, {@code CDISC-CG0562} — the authority-successors of
     * the rules the defects named) guard their member with {@code exists}, and the regrouped check
     * flags a row only when some other row carries the same surviving key tuple. ⚠ "successor" does
     * <em>not</em> mean "same expression" in both cases, and the asymmetry is disclosed here rather
     * than glossed: {@code CDISC-CG0562}'s Check and Bindings are identical to
     * {@code CORE-001034}'s ({@code CENSUS-core-rule-disposition.tsv}:
     * {@code expression-identical}), but {@code CDISC-CG0536} is <b>not</b> {@code CORE-000213}'s
     * expression — it adds a fourth key {@code DSCAT} to {@code [EPOCH, USUBJID, DSSCAT]} and
     * declares a {@code Grouping.Variables} block the predecessor had none of (census:
     * {@code C-authority-only}). What this paragraph actually relies on holds for both: each guards
     * its member, {@code CG0536} with {@code var_exists("DSSCAT")}.
     * </p>
     *
     * <p>
     * <b>⚠ The degenerate case is not a defect but it is loud.</b> When every member is absent the
     * tuple is empty, so every row carries the same key and they are <b>all</b> duplicates of one
     * another — the whole dataset fires, exactly as a table of present-but-all-blank key columns
     * would. A <em>single-member</em> {@code not is_unique_set([X])} over an absent {@code X}
     * therefore reports one finding per record; the corpus's six single-member sites guard it with
     * {@code exists} (the sixth, {@code CDISC-AD0054}, was granted the absent-column policy's Q2
     * exception, user 2026-08-04, and carries both an {@code exists} leaf and a
     * {@code Scope.Variables.Include}). See EC-53 in {@code PLAN-rule-review-engine-changes.md}.
     * </p>
     *
     * <p>
     * Under {@link GroupKeyPolicy#FOLD_BLANK_KEYS} — the shipped behaviour — {@code ""} and a
     * genuine missing are both kept as real key components (operator-examples.md D.1's keep axis),
     * each with its own {@link KeyPart} identity since {@code W38-A1} (Fix #249). Under a
     * discarding policy a row with any blank key component takes no part in the uniqueness check at
     * all: it is neither a duplicate nor a unique candidate.
     * </p>
     *
     * @param table
     *            the dataset
     * @param rowCount
     *            the row count
     * @param keyCols
     *            the key tuple's members, in authored order; a {@code null} or absent member is
     *            dropped
     * @param regex
     *            the optional {@code regex=} normalization pattern, or {@code null}
     * @param flagDuplicates
     *            {@code true} flags duplicate tuples, {@code false} flags unique tuples
     * @param policy
     *            what a blank key-tuple component means
     * @return the violating absolute rows
     */
    public static BitSet uniqueSetViolations(IDataTable table, int rowCount,
            List<? extends @Nullable String> keyCols, @Nullable String regex,
            boolean flagDuplicates, GroupKeyPolicy policy)
    {
        if (rowCount <= 0)
        {
            return new BitSet();
        }
        int[] keyColIds = keyColumnIds(table, keyCols);

        // Optional regex= normalization (mirrors Python is_unique_set): a key column whose first
        // non-missing value matches the (anchored) pattern is collapsed to its first regex match
        // before grouping (so e.g. a datetime key groups at date granularity); columns whose sample
        // does not match — and the no-regex case — are left verbatim.
        @Nullable
        Pattern[] colPattern = regexColumnPatterns(table, keyColIds, rowCount, regex);

        // PLAN-corej-memory-footprint §2.5 (sink D): the rows partitioned by their folded key's
        // identity in one GroupIndex — no List<KeyPart> and no map entry per row. Both "" and a
        // genuine missing are real, DISTINCT key components (operator-examples.md D.1's keep axis,
        // W38-A1 / Fix #249). A discarding policy takes a row with a blank component out of the
        // uniqueness question entirely — neither a duplicate nor a unique candidate (never reached
        // under the shipped FOLD_BLANK_KEYS default).
        GroupIndex index = IndexHelper.index(table, keyColIds, colPattern, policy, "is_unique_set");
        BitSet out = new BitSet(rowCount);
        for (int r = 0; r < rowCount; r++)
        {
            int g = index.groupOf(r);
            if (g >= 0 && (index.size(g) > 1) == flagDuplicates)
            {
                out.set(r);
            }
        }
        return out;
    }


    /**
     * The column indices of a key tuple's present columns, in tuple order — an absent column, and a
     * {@code null} member, dropped from the tuple.
     */
    private static int[] keyColumnIds(IDataTable table, List<? extends @Nullable String> keyCols)
    {
        DataTableMeta meta = table.getMetaData();
        int[] keyColIds = new int[keyCols.size()];
        int n = 0;
        for (String col : keyCols)
        {
            // The ONLY semantic edit of the 2026-08-23 flattening: a null member takes the same
            // drop as an absent column, where the old signature returned an empty BitSet for the
            // whole check when its first operand was null.
            int idx = col == null ? -1 : meta.getColumnIndex(col);
            if (idx >= 0)
            {
                keyColIds[n++] = idx;
            }
        }
        return n < keyColIds.length ? Arrays.copyOf(keyColIds, n) : keyColIds;
    }


    /**
     * Whether two records of the {@code tables} — taken together as ONE dataset, a split domain's
     * members — share a folded key ({@link #uniqueSetViolations}' folding, no {@code regex=}): the
     * uniqueness question asked of the union, never member by member (runbook W1b fold, R5 P6-M2).
     *
     * @param tables
     *            the members
     * @param keyCols
     *            per member, its key tuple's column names (an absent column or {@code null}
     *            dropped)
     * @param policy
     *            the group-key policy
     * @return {@code true} when some key occurs twice across the members
     */
    public static boolean hasDuplicateKeyAcross(List<IDataTable> tables,
            List<? extends List<? extends @Nullable String>> keyCols, GroupKeyPolicy policy)
    {
        Set<List<KeyPart>> seen = new HashSet<>();
        for (int t = 0; t < tables.size(); t++)
        {
            IDataTable table = tables.get(t);
            int[] ids = keyColumnIds(table, keyCols.get(t));
            @Nullable
            Pattern[] verbatim = new Pattern[ids.length];
            long rows = table.getRowCount();
            for (long r = 0; r < rows; r++)
            {
                if (!rowKeyDiscarded(table, ids, r, policy)
                        && !seen.add(foldedKey(table, ids, verbatim, r, policy)))
                {
                    return true;
                }
            }
        }
        return false;
    }

    // -------------------------------------------------------------------------
    // is_not_unique_member_set (group against group: equal member sets)
    // -------------------------------------------------------------------------


    /**
     * The {@code is_not_unique_member_set(members=[…], group=[…])} verdict (runbook W1b SS1,
     * {@code PLAN-engine-gap-set-of-sets} §5, Q1–Q5): every row of each group — by the
     * {@code groupCols} tuple — whose <b>member set</b>, the set of distinct {@code memberCols}
     * tuples over its rows, equals the member set of at least one <em>other</em> group fires (Q4).
     * Two {@code POOLID}s pooling the same subjects, two {@code NHOID}s carrying the same
     * ({@code OIPARMCD}, {@code OIVAL}) taxonomy. The comparison is <b>set against set</b>: a tuple
     * repeated inside one group counts once (a multiset would make {@code CDISC-SEND-0262}'s defect
     * this one's), the row order is irrelevant, and the whole set must agree — one differing pair
     * is a different set, a subject listed in two different pools is no finding.
     *
     * <p>
     * Identity is {@link #uniqueSetViolations}' (Q3): each tuple is the per-column {@link KeyPart}
     * list under {@code policy}, so {@code ""} and each missing marker are real, distinct
     * components of the member tuple and of the group key; under a discarding policy
     * ({@code keep_missings=false}) a row with a blank group or member component takes no part. An
     * absent {@code members} column is dropped wherever it sits (D-4, as {@code is_unique_set} —
     * the same partition as its removal); an absent {@code group} column partitions nothing: one
     * group, nothing to compare, no finding. When <em>every</em> member drops, each group's set is
     * the one empty tuple and every group shares it — the documented degenerate flood, exactly
     * {@code is_unique_set}'s (an authored empty list is refused at load).
     * </p>
     *
     * <p>
     * One pass over the rows builds each group's set ({@code HashSet} of tuples — equal sets hash
     * and compare equal whatever their insertion order, so the set itself is the canonical key; no
     * sort, no per-row allocation beyond the two tuples); a second pass over the groups collects
     * the groups per set. {@code O(n)} expected.
     * </p>
     *
     * @param table
     *            the dataset
     * @param rowCount
     *            the row count
     * @param memberCols
     *            the member tuple's columns, in authored order; a {@code null} or absent member is
     *            dropped
     * @param groupCols
     *            the group key's columns; a {@code null} or absent one is dropped
     * @param policy
     *            what a blank component means
     * @return the violating absolute rows
     */
    public static BitSet notUniqueMemberSetViolations(IDataTable table, int rowCount,
            List<? extends @Nullable String> memberCols, List<? extends @Nullable String> groupCols,
            GroupKeyPolicy policy)
    {
        BitSet out = new BitSet();
        if (rowCount <= 0)
        {
            return out;
        }
        DataTableMeta meta = table.getMetaData();
        int[] memberIds = presentColumnIds(meta, memberCols);
        int[] groupIds = presentColumnIds(meta, groupCols);
        if (groupIds.length == 0)
        {
            return out;
        }
        @Nullable
        Pattern[] noMemberPattern = new Pattern[memberIds.length];
        @Nullable
        Pattern[] noGroupPattern = new Pattern[groupIds.length];
        Map<List<KeyPart>, Set<List<KeyPart>>> setsByGroup = new LinkedHashMap<>();
        Map<List<KeyPart>, BitSet> rowsByGroup = new HashMap<>();
        for (int r = 0; r < rowCount; r++)
        {
            if (rowKeyDiscarded(table, groupIds, r, policy)
                    || rowKeyDiscarded(table, memberIds, r, policy))
            {
                continue;
            }
            List<KeyPart> group = foldedKey(table, groupIds, noGroupPattern, r, policy);
            List<KeyPart> member = foldedKey(table, memberIds, noMemberPattern, r, policy);
            setsByGroup.computeIfAbsent(group, _ -> new HashSet<>()).add(member);
            rowsByGroup.computeIfAbsent(group, _ -> new BitSet()).set(r);
        }
        Map<Set<List<KeyPart>>, List<List<KeyPart>>> groupsBySet = new HashMap<>();
        for (Map.Entry<List<KeyPart>, Set<List<KeyPart>>> e : setsByGroup.entrySet())
        {
            groupsBySet.computeIfAbsent(e.getValue(), _ -> new ArrayList<>(2)).add(e.getKey());
        }
        for (List<List<KeyPart>> sharing : groupsBySet.values())
        {
            if (sharing.size() > 1)
            {
                for (List<KeyPart> group : sharing)
                {
                    out.or(rowsByGroup.get(group));
                }
            }
        }
        return out;
    }


    /** The indices of the present columns among {@code cols}, in order; absent ones dropped. */
    private static int[] presentColumnIds(DataTableMeta meta, List<? extends @Nullable String> cols)
    {
        int[] ids = new int[cols.size()];
        int n = 0;
        for (String col : cols)
        {
            int idx = col == null ? -1 : meta.getColumnIndex(col);
            if (idx >= 0)
            {
                ids[n++] = idx;
            }
        }
        return n < ids.length ? Arrays.copyOf(ids, n) : ids;
    }

    // -------------------------------------------------------------------------
    // is_inconsistent_across_dataset (one value per group)
    // -------------------------------------------------------------------------


    /**
     * The {@code is_inconsistent_across_dataset} verdict: groups rows by {@code groupColNames}
     * (silently dropping any column absent from the table, the legacy contract), and within each
     * inconsistent group (more than one distinct non-blank {@code nameColName} value) flags the
     * <b>minority</b> rows — those not holding the group's most-common value, all rows on a tie —
     * matching Python {@code _check_inconsistency} (operator-examples.md D.2). Under the shipped
     * {@link GroupKeyPolicy#DROP_MISSING_KEYS} a group whose key carries a genuine missing marker
     * is skipped.
     *
     * <p>
     * With {@code includeEmpty == false} a blank target (empty, genuine missing, or
     * whitespace-only) is excluded from both the count and the flag pass — a deliberate
     * emptiness-exception. With {@code includeEmpty == true} (Fix #121, Java-only) a blank target
     * participates as a real value: every blank flavour contributes the single canonical blank
     * value ({@link KeyPart#EMPTY}) — mirroring the operator's own whitespace-aware blankness
     * notion — which counts toward the group's distinct values and is flagged when it is a minority
     * (or on a tie) like any other value.
     * </p>
     *
     * <p>
     * ⚠ {@code policy} is the <b>group-membership</b> axis and {@code includeEmpty} is the
     * <b>value-participation</b> axis; they are independent and must not be conflated.
     * {@code includeEmpty} (Fix #121) decides whether a blank <em>target</em> counts as a value,
     * {@code policy} decides whether a row with a blank <em>key</em> is in a group at all.
     * </p>
     *
     * @param policy
     *            what a blank grouping key means
     */
    public static BitSet inconsistentAcrossDatasetViolations(IDataTable table,
            @Nullable String nameColName, List<String> groupColNames, int rowCount,
            boolean includeEmpty, GroupKeyPolicy policy)
    {
        if (nameColName == null)
        {
            return new BitSet();
        }
        DataTableMeta meta = table.getMetaData();
        int nameIdx = meta.getColumnIndex(nameColName);
        // EC-53 (the plan's Q3): a FAST PATH, not a carve-out. An absent target folds to a blank
        // on every row, and flagInconsistentGroupMinority answers a blank target the same way
        // under either emptiness switch — with includeEmpty == false the D.2 exception drops
        // every row so `counts` is empty; with includeEmpty == true (Fix #121) every row folds to
        // the single value "" so `counts.size() == 1`. Both hit `counts.size() <= 1` and flag
        // nothing, in every group. Same answer, computed in O(1). Pinned by
        // GroupSemanticsCoalesceTest.absentTargetMatchesAllBlankTargetInBothEmptinessModes.
        // ⚠ The plan's Q3 asked this because it believed is_inconsistent_across_dataset shared
        // is_unique_set's membership of the fork's ABSENT_TARGET_AWARE_OPERATORS. IT DOES NOT —
        // that set holds `inconsistent_enumerated_columns`, a different operator (verified in
        // check_operators/dataframe_operators.py:76-88). So this operator was never in the
        // carve-out class on either lane, and the two lanes still agree here. The conclusion the
        // plan reached is right; its premise was not.
        if (nameIdx < 0)
        {
            return new BitSet();
        }
        IDataTableColumn nameCol = table.getColumn(nameIdx);
        List<String> validGroupCols = new ArrayList<>();
        for (String col : groupColNames)
        {
            if (meta.getColumnIndex(col) >= 0)
            {
                validGroupCols.add(col);
            }
        }
        // EC-44 (Fix #134): no early return when every comparator is absent. partition() now
        // answers that case with one whole-table group — an absent comparator cannot tell two rows
        // apart, so they are all in one consistency class. The pre-Fix-#134 all-False here was
        // inherited from EC-25 / Fix #116, which introduced it only to stop the fork's
        // `groupby([])` raising on conformant data; one group avoids that raise just as well.
        List<int[]> groups = group(table, validGroupCols, policy);
        BitSet result = new BitSet(rowCount);
        for (int[] g : groups)
        {
            flagInconsistentGroupMinority(nameCol, g, result, includeEmpty);
        }
        return result;
    }


    /**
     * For one {@code is_inconsistent_across_dataset} group: a blank target value (empty, genuine
     * missing, or whitespace-only — see {@link #participatingTarget}) is a deliberate
     * emptiness-exception — it neither counts toward the group's distinct values nor is ever
     * flagged (operator-examples.md D.2). When the remaining non-blank targets hold more than one
     * distinct value, flag the minority non-blank rows — every non-blank row whose value is not the
     * unique most-common value of the group; on a tie for most-common (no strict majority winner)
     * every non-blank row is flagged. A group with at most one distinct non-blank value flags
     * nothing. The blankness notion (whitespace-only counts as blank) mirrors Python
     * {@code _check_inconsistency} exactly.
     *
     * <p>
     * With {@code includeEmpty == true} (Fix #121) the emptiness-exception is disabled: every blank
     * flavour contributes the one canonical blank value ({@link KeyPart#EMPTY}), which participates
     * in the count and the flag pass as one real value.
     * </p>
     */
    private static void flagInconsistentGroupMinority(IDataTableColumn nameCol, int[] g,
            BitSet result, boolean includeEmpty)
    {
        Map<KeyPart, Integer> counts = new HashMap<>();
        for (int r : g)
        {
            KeyPart v = participatingTarget(nameCol, r, includeEmpty);
            if (v != null)
            {
                counts.merge(v, 1, Integer::sum);
            }
        }
        if (counts.size() <= 1)
        {
            return;
        }
        int maxCount = 0;
        int maxCountOccurrences = 0;
        for (int c : counts.values())
        {
            if (c > maxCount)
            {
                maxCount = c;
                maxCountOccurrences = 1;
            }
            else if (c == maxCount)
            {
                maxCountOccurrences++;
            }
        }
        // A unique most-common value exists only when exactly one value holds maxCount; otherwise
        // it is a tie and every non-blank row is a "minority" → flag all.
        boolean tie = maxCountOccurrences > 1;
        for (int r : g)
        {
            KeyPart v = participatingTarget(nameCol, r, includeEmpty);
            if (v == null)
            {
                // A blank target neither conflicts nor is flagged (D.2 emptiness-exception).
                continue;
            }
            if (tie || counts.getOrDefault(v, 0) < maxCount)
            {
                result.set(r);
            }
        }
    }


    /**
     * The value row {@code r} contributes to the {@code is_inconsistent_across_dataset} group, or
     * {@code null} when it is excluded. A non-blank cell contributes its {@link KeyPart.Present}
     * identity. A blank cell — {@code Empty}, {@code Missing}, or a whitespace-only {@code Present}
     * — is excluded under the D.2 emptiness-exception ({@code includeEmpty == false}), and
     * contributes the canonical {@link KeyPart#EMPTY} with {@code includeEmpty == true} (Fix #121)
     * so all blank flavours are one real value.
     *
     * <p>
     * ⚠ The blank/non-blank split is a {@code KeyPart} <b>type test</b> plus the whitespace check
     * on a {@code Present} value — never a test of a rendered string ({@code W38-A1}; the old
     * {@code strip().isEmpty()} on the folded rendering is exactly what turned every missing into a
     * participating value under a distinct-as-strings encoding). The whitespace half is a real
     * property of a real value, so testing it on {@code Present.value} infers nothing from a
     * rendering.
     * </p>
     */
    private static @Nullable KeyPart participatingTarget(IDataTableColumn nameCol, long r,
            boolean includeEmpty)
    {
        KeyPart v = keyPart(nameCol, r);
        if (v.present() && !v.reportingForm().isBlank())
        {
            return v;
        }
        return includeEmpty ? KeyPart.EMPTY : null;
    }

    // -------------------------------------------------------------------------
    // inconsistent_enumerated_columns (gaps in TSVAL/TSVAL1/TSVAL2…)
    // -------------------------------------------------------------------------


    /**
     * The {@code inconsistent_enumerated_columns} verdict: for a base column {@code baseName} and
     * its numbered variants {@code baseName1, baseName2, …} (in order, stopping at the first absent
     * variant), flags a row where a lower-numbered column is missing but a higher-numbered one is
     * populated (a gap).
     *
     * @param table
     *            the dataset
     * @param baseName
     *            the base column name
     * @param rowCount
     *            the row count
     * @return the violating absolute rows
     */
    public static BitSet inconsistentEnumeratedColumnsViolations(IDataTable table,
            @Nullable String baseName, int rowCount)
    {
        if (baseName == null)
        {
            return new BitSet();
        }
        DataTableMeta meta = table.getMetaData();
        List<Integer> colIndices = new ArrayList<>();
        int baseIdx = meta.getColumnIndex(baseName);
        if (baseIdx >= 0)
        {
            colIndices.add(baseIdx);
        }
        for (int num = 1; num <= 99; num++)
        {
            int idx = meta.getColumnIndex(baseName + num);
            if (idx < 0)
            {
                break;
            }
            colIndices.add(idx);
        }
        if (colIndices.size() <= 1)
        {
            return new BitSet();
        }
        BitSet result = new BitSet(rowCount);
        for (int r = 0; r < rowCount; r++)
        {
            boolean sawEmpty = false;
            for (int ci : colIndices)
            {
                IDataValue dv = table.getColumn(ci).getDataValue(r);
                if (ScalarSemantics.isMissing(dv))
                {
                    sawEmpty = true;
                }
                else if (sawEmpty)
                {
                    result.set(r);
                    break;
                }
            }
        }
        return result;
    }

    // -------------------------------------------------------------------------
    // has_same_values / not contains_all (whole-column aggregates)
    // -------------------------------------------------------------------------


    /**
     * The {@code has_same_values} verdict: when every value in {@code nameColName} is identical
     * (exactly one distinct value over all {@code rowCount} rows) the categorization is
     * meaningless, so all rows are flagged; otherwise none are. {@code ""} and a genuine missing
     * both count as a real value (operator-examples.md D.3), each with its own {@link KeyPart}
     * identity since {@code W38-A1} (Fix #249) — a column holding one {@code ""} row and one
     * missing-marker row has <em>two</em> distinct values.
     *
     * @param table
     *            the dataset
     * @param nameColName
     *            the checked column
     * @param rowCount
     *            the row count
     * @return the violating absolute rows
     */
    public static BitSet hasSameValuesViolations(IDataTable table, @Nullable String nameColName,
            int rowCount)
    {
        if (nameColName == null)
        {
            return new BitSet();
        }
        int colIdx = table.getMetaData().getColumnIndex(nameColName);
        if (colIdx < 0)
        {
            return new BitSet();
        }
        IDataTableColumn col = table.getColumn(colIdx);
        Set<KeyPart> distinctValues = new HashSet<>();
        for (int r = 0; r < rowCount; r++)
        {
            distinctValues.add(keyPart(col, r));
            if (distinctValues.size() > 1)
            {
                return new BitSet();
            }
        }
        return distinctValues.size() == 1 ? allSet(rowCount) : new BitSet();
    }


    /**
     * The distinct values of {@code colName}, in first-seen order, counting {@code ""} and a
     * genuine missing as real values (operator-examples.md D.6); {@code null} when {@code colName}
     * is {@code null} or absent from the table (the source the legacy {@code not contains_all}
     * treats as "certainly does not contain all").
     *
     * <p>
     * The set holds each cell as a
     * {@linkplain net.cumba.corej.core.expr.eval.Primitives#keyComponent key component}: a present
     * value as its {@link KeyPart#reportingForm()} text, {@code ""} as {@code ""}, and a genuine
     * missing as its {@link net.cumba.corej.core.expr.eval.Primitives.MissingMember} — an identity
     * no string can equal. So {@code ""} satisfies a required {@code ""}, distinct missing markers
     * stay distinct, and a missing cell can never satisfy a required real value such as {@code "."}
     * ({@code W38-A1} part 4). ⭐ Since {@code PLAN-member-set-identity-hardening} review round 2
     * (M1) the missing is an object, not the U+0001-prefixed token string it used to be: a token is
     * still a string, and it leaked into report text wherever such a set was rendered.
     * </p>
     *
     * @param table
     *            the dataset
     * @param colName
     *            the source column name
     * @param rowCount
     *            the row count
     * @return the distinct values, or {@code null} when the column is absent
     */
    public static @Nullable Set<Object> distinctColumnValues(IDataTable table, String colName,
            int rowCount)
    {
        int idx = table.getMetaData().getColumnIndex(colName);
        if (idx < 0)
        {
            return null;
        }
        IDataTableColumn col = table.getColumn(idx);
        Set<Object> distinctValues = new LinkedHashSet<>();
        for (int r = 0; r < rowCount; r++)
        {
            distinctValues.add(componentOf(keyPart(col, r)));
        }
        return distinctValues;
    }


    /**
     * The {@code not contains_all} verdict: flags all rows when the {@code distinctValues} source
     * is absent ({@code null}) or does not contain every entry of {@code requiredValues}; otherwise
     * flags none.
     *
     * @param distinctValues
     *            the source's distinct values, or {@code null} when the source is absent
     * @param requiredValues
     *            the values that must all be present
     * @param rowCount
     *            the row count
     * @return the violating absolute rows
     */
    public static BitSet notContainsAllVerdict(@Nullable Set<?> distinctValues,
            List<?> requiredValues, int rowCount)
    {
        if (distinctValues == null || !distinctValues.containsAll(requiredValues))
        {
            return allSet(rowCount);
        }
        return new BitSet();
    }


    /**
     * Verdict of {@code not shares_elements_with}. Both operands are converted to key-component
     * sets ({@code Collection} → per-element {@code Primitives.keyComponent}, scalar → singleton —
     * a missing element is its identity, never {@code "."}, {@code D34 #5-2}); when <b>either</b>
     * operand is unresolvable ({@code null}) every row is flagged; when the two sets share at least
     * one element no row is flagged; otherwise (disjoint sets) every row is flagged. The verdict is
     * row-independent (broadcast).
     */
    public static BitSet sharesNoElementsVerdict(@Nullable Object nameSet,
            @Nullable Object valueSet, int rowCount)
    {
        if (nameSet == null || valueSet == null)
        {
            return allSet(rowCount);
        }
        Set<Object> setA = toKeySet(nameSet);
        Set<Object> setB = toKeySet(valueSet);
        for (Object s : setA)
        {
            if (setB.contains(s))
            {
                return new BitSet(); // shared element found → not flagged
            }
        }
        return allSet(rowCount); // no shared elements → flag all
    }


    /**
     * Verdict of {@code not is_ordered_subset_of}. Both operands are converted to key-component
     * lists (a missing element is its identity, never {@code "."}, {@code D34 #5-2}); when
     * <b>either</b> operand is unresolvable ({@code null}) no row is flagged; when the {@code name}
     * list appears in the same order within the {@code value} list (gaps allowed) no row is
     * flagged; otherwise every row is flagged. Row-independent (broadcast).
     */
    public static BitSet isNotOrderedSubsetVerdict(@Nullable Object nameVal,
            @Nullable Object valueVal, int rowCount)
    {
        if (nameVal == null || valueVal == null)
        {
            return new BitSet();
        }
        List<Object> subset = toKeyList(nameVal);
        List<Object> superList = toKeyList(valueVal);
        int superIdx = 0;
        for (Object item : subset)
        {
            boolean found = false;
            while (superIdx < superList.size())
            {
                if (superList.get(superIdx).equals(item))
                {
                    found = true;
                    superIdx++;
                    break;
                }
                superIdx++;
            }
            if (!found)
            {
                return allSet(rowCount); // not an ordered subset
            }
        }
        return new BitSet(); // is an ordered subset
    }


    /**
     * The distinct string values of a resolved {@code $}-operation source for
     * {@code not contains_all} — the {@code $}-branch of the distinct-source-value contract: a
     * {@code Collection} maps per-element {@code toString} (insertion order kept; no element is
     * {@code null} — the result passed the list producer's {@code ListValueGuard}, register
     * {@code NNL §1}); an absent or non-collection value yields the <b>empty</b> set (so any
     * non-empty requirement flags every row). A missing element is its
     * {@link net.cumba.corej.core.expr.eval.Primitives.MissingMember} identity, never its
     * {@code "."} display string — the identity {@link #distinctColumnValues} keeps for the column
     * source ({@code W38-A1} part 4), so a missing member never satisfies a real {@code "."} token
     * or required value, and satisfies only the same missing ({@code D13}, {@code D34 #5-2};
     * {@code PLAN-member-set-identity-hardening} review rounds 1–2, R3/M1).
     */
    public static Set<Object> distinctOperationValues(@Nullable Object resolved)
    {
        if (resolved instanceof java.util.Collection<?> col)
        {
            Set<Object> out = LinkedHashSet.newLinkedHashSet(col.size());
            for (Object item : ListValueGuard.elements(col))
            {
                out.add(net.cumba.corej.core.expr.eval.Primitives.keyComponent(item));
            }
            return out;
        }
        return Set.of();
    }


    /**
     * A {@link KeyPart} as a key component: {@code Missing} as its
     * {@link net.cumba.corej.core.expr.eval.Primitives.MissingMember}, anything else as its
     * reporting text ({@code ""} for {@code Empty}).
     */
    private static Object componentOf(KeyPart part)
    {
        return part instanceof KeyPart.Missing(MissingValue marker)
                ? new net.cumba.corej.core.expr.eval.Primitives.MissingMember(marker)
                : part.reportingForm();
    }


    /**
     * The string list of a resolved {@code $}-operation value — the {@code $}-branch of the
     * string-list contract: a {@code Collection} maps per-element {@code toString} (no element is
     * {@code null}: the result passed the list producer's {@code ListValueGuard}, register
     * {@code NNL §1}); a present scalar is a singleton; an absent value yields the empty list. A
     * missing element is its {@code MissingMember} identity, as in
     * {@link #distinctOperationValues}, so a required missing is satisfied only by the same
     * missing.
     */
    public static List<Object> operationStringList(@Nullable Object resolved)
    {
        if (resolved instanceof java.util.Collection<?> col)
        {
            List<Object> out = new ArrayList<>(col.size());
            for (Object item : ListValueGuard.elements(col))
            {
                out.add(net.cumba.corej.core.expr.eval.Primitives.keyComponent(item));
            }
            return out;
        }
        return resolved != null
                ? List.of(net.cumba.corej.core.expr.eval.Primitives.keyComponent(resolved))
                : List.of();
    }


    /**
     * The key-component set of a {@code Collection} value ({@code Primitives.keyComponent} per
     * element); a scalar → the singleton of its component. A missing element is its
     * {@code MissingMember} identity, so it meets only the same missing and never a present
     * {@code "."} ({@code D34 #5-2}). No element is {@code null} (register {@code NNL §1}).
     *
     * <p>
     * ⚠ Corrected by {@code PLAN-no-null-list-elements} review round 1 ({@code FINDINGS} §E): this
     * was a per-element {@code toString} set, and {@code MissingValue.MIS.toString()} is
     * {@code "."}, so a missing element and a present {@code "."} were one member.
     * </p>
     */
    private static Set<Object> toKeySet(Object value)
    {
        Set<Object> result = new HashSet<>();
        if (value instanceof java.util.Collection<?> col)
        {
            for (Object item : ListValueGuard.elements(col))
            {
                result.add(net.cumba.corej.core.expr.eval.Primitives.keyComponent(item));
            }
        }
        else
        {
            result.add(net.cumba.corej.core.expr.eval.Primitives.keyComponent(value));
        }
        return result;
    }


    /**
     * The key-component list of a {@code Collection} value, in order; a scalar → the singleton of
     * its component. As {@link #toKeySet}: a missing element is its identity, never its {@code "."}
     * display string ({@code D34 #5-2}; {@code FINDINGS} §E, corrected with it). No element is
     * {@code null} (register {@code NNL §1}).
     */
    private static List<Object> toKeyList(Object value)
    {
        List<Object> result = new ArrayList<>();
        if (value instanceof java.util.Collection<?> col)
        {
            for (Object item : ListValueGuard.elements(col))
            {
                result.add(net.cumba.corej.core.expr.eval.Primitives.keyComponent(item));
            }
        }
        else
        {
            result.add(net.cumba.corej.core.expr.eval.Primitives.keyComponent(value));
        }
        return result;
    }


    private static BitSet allSet(int rowCount)
    {
        BitSet bs = new BitSet(rowCount);
        if (rowCount > 0)
        {
            bs.set(0, rowCount);
        }
        return bs;
    }

}
