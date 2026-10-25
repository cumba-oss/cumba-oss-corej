package net.cumba.corej.core.exec;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.expr.eval.ComputedVector;
import net.cumba.corej.core.expr.eval.EvalRun;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.GroupKeyPolicy;
import org.jspecify.annotations.Nullable;

/**
 * ⭐ Runbook W1b VA ({@code PLAN-engine-gap-value-addressed} V4, owner Q5) — the value-addressed
 * uniqueness verdict {@code referenced_key_is_unique(dataset, key_variable=, keys=[…],
 * keep_missings=)}: per row, whether the dataset the row's {@code dataset} value names has at most
 * one record per ({@code keys}, the column {@code key_variable} names) — RELREC's
 * {@code RELTYPE = "ONE"} declaration, checked against the dataset it is made for (sketch G). The
 * verdict is computed once per distinct (dataset, column) through
 * {@link GroupSemantics#hasDuplicateKeyAcross}' key folding under the policy {@code keep_missings=}
 * declares ({@code PLAN-corej-engine-followups-0e} EF1 (b), catalog Q158 / Q165 — the literal-only
 * switch every grouped function takes, {@code GMK §4} point 2): the default {@code true} is the
 * shipped {@link GroupKeyPolicy#FOLD_BLANK_KEYS} — {@code ""} and a missing are real, distinct key
 * components, as {@code is_unique_set} gives (Q5); {@code false} is
 * {@link GroupKeyPolicy#DROP_MISSING_KEYS} — a record whose tuple has a blank component (the
 * pointer column or a key, all-or-none per {@code GMK §4} point 5) takes part in no relationship
 * and is not judged, which is how SDTMIG 3.4 §8.3 states a ONE declaration (over the records that
 * carry a value of {@code IDVAR}) and how SENDIG 3.1.1 §8.3 keeps a pooled record (blank
 * {@code USUBJID}) out of every domain-to-domain relationship. A pointer or key column the dataset
 * does not carry (or a candidate list none of its columns matches) is the constant {@code ""} on
 * every record (D34 #3; J-a fold R2, EF1 (b) point 5): under the default it is one real component
 * every tuple shares, which partitions exactly as dropping the column did; under {@code false}
 * every record carries a blank component and drops — nothing is judged, the answer is {@code true}.
 * A split family is judged as the ONE domain it is (SDTMIG: a split domain's {@code --SEQ} is
 * unique across its split datasets; runbook W1b fold, R5 P6-M2): the keys are folded across every
 * member, so a key carried by two members is a {@code false} — as {@link ReferencedRecordCount}
 * sums the members. A missing or blank {@code dataset} or column name, and a dataset no study
 * member carries, answer missing. {@code key_variable} and {@code keys} are read exactly as
 * {@link ReferencedRecordCount} reads them (a per-row name or the candidate templates; the spliced
 * same-named keys).
 */
public final class ReferencedKeyUniqueness
{

    /** The function name as authored. */
    public static final String NAME = "referenced_key_is_unique";

    /** The position of {@code keys} in the descriptor (dataset, key_variable, keys). */
    private static final int KEYS_POSITION = 2;

    /** The position of {@code keep_missings} in the descriptor — the slot the compiler reads. */
    private static final int KEEP_MISSINGS_POSITION = 3;

    private ReferencedKeyUniqueness()
    {
    }


    /**
     * The key policy a call declares: {@code keep_missings} absent or {@code true} ⇒
     * {@link GroupKeyPolicy#FOLD_BLANK_KEYS} (Q5), {@code false} ⇒
     * {@link GroupKeyPolicy#DROP_MISSING_KEYS}; anything but a boolean literal is refused (the
     * grouped functions' reader, {@code GroupedAggregate.readPolicy}).
     *
     * @param keepMissings
     *            the bound {@code keep_missings} argument, or {@code null}
     * @return the policy
     * @throws net.cumba.corej.core.expr.ExpressionException
     *             when the argument is not a boolean literal
     */
    public static GroupKeyPolicy policy(@Nullable Expr keepMissings)
    {
        return GroupedAggregate.readPolicy(NAME, keepMissings).keepMissings()
                ? GroupKeyPolicy.FOLD_BLANK_KEYS
                : GroupKeyPolicy.DROP_MISSING_KEYS;
    }


    /**
     * The loader's tailored strict reader of a call ({@code RulePackageLoader}): the qualified-key
     * refusal of {@link ReferencedRecordCount#checkKeys} and the literal-only {@code keep_missings}
     * — read at load so an inline Check gets a load error, never a degraded rule (the compiler's
     * own refusal would only degrade it).
     *
     * @param call
     *            the authored call
     * @throws net.cumba.corej.core.expr.ExpressionException
     *             on a qualified key or a non-literal {@code keep_missings}
     */
    public static void checkCall(Expr.Call call)
    {
        ReferencedRecordCount.checkKeys(call);
        // J-a fold R2 LOW: read the BOUND slot, so a positional keep_missings (position 3) is
        // judged exactly like the keyword — the keyword lookup alone let a positional column
        // through to the compiler's refusal, which only degrades the rule
        net.cumba.corej.core.expr.eval.FunctionDescriptor descriptor = java.util.Objects
                .requireNonNull(net.cumba.corej.core.expr.eval.FunctionRegistry.descriptor(NAME));
        List<@Nullable Expr> bound = net.cumba.corej.core.expr.eval.ArgumentBinder.bind(descriptor,
                call);
        policy(bound.size() > KEEP_MISSINGS_POSITION ? bound.get(KEEP_MISSINGS_POSITION) : null);
    }


    /**
     * The parts of a call that are reads of the evaluated row - every argument but the
     * {@code keys=} slot (positional 2 or the keyword), whose members name columns of the TARGET
     * (T2 fold, review L1-M2). {@code parts} are aligned with the call's arguments then its keyword
     * values, as the level calculi walk them ({@code DomainScan}, {@code StageAChecker}).
     *
     * @param <T>
     *            the part type
     * @param call
     *            the call
     * @param parts
     *            one part per argument, then one per keyword value
     * @return the parts without the keys slot
     */
    public static <T> List<T> withoutKeys(Expr.Call call, List<T> parts)
    {
        List<T> out = new ArrayList<>(parts.size());
        int i = 0;
        for (int a = 0; a < call.args().size() && i < parts.size(); a++, i++)
        {
            if (a != KEYS_POSITION)
            {
                out.add(parts.get(i));
            }
        }
        for (String keyword : call.kwargs().keySet())
        {
            if (i < parts.size() && !ReferencedRecordCount.KEYS_PARAMETER.equals(keyword))
            {
                out.add(parts.get(i));
            }
            i++;
        }
        return out;
    }


    /**
     * The function body: the verdict per row, as a {@code BOOLEAN} vector with the missing arms
     * above.
     *
     * @param run
     *            the evaluation run
     * @param dataset
     *            the dataset-name vector
     * @param keyVariable
     *            the pointer column
     * @param keys
     *            the key members (spliced here; may be empty)
     * @param policy
     *            the key policy {@code keep_missings=} declares ({@link #policy})
     * @return the per-row verdict
     */
    public static Vector evaluate(EvalRun run, Vector dataset,
            ReferencedRecordCount.KeyVariable keyVariable, List<GroupSplice.Member> keys,
            GroupKeyPolicy policy)
    {
        EvaluationContext ctx = run.ctx();
        DatasetResolver resolver = ctx.getDatasetResolver();
        int rowCount = run.rowCount();
        List<String> keyNames = ReferencedRecordCount.keyNames(NAME, keys, ctx);
        Map<String, @Nullable Boolean> verdicts = new HashMap<>();
        Object[] cells = new Object[rowCount];
        for (int row = 0; row < rowCount; row++)
        {
            String datasetText = ReferencedRecordCount.text(dataset.value(row).cell());
            String column = keyVariable.perRow() == null ? null
                    : ReferencedRecordCount.text(keyVariable.perRow().value(row).cell());
            if (datasetText == null || (keyVariable.perRow() != null && column == null))
            {
                cells[row] = ScalarSemantics.computedMissing();
                continue;
            }
            String key = datasetText + '\0' + (column == null ? "" : column);
            Boolean verdict = verdicts.computeIfAbsent(key, _ -> verdict(resolver, datasetText,
                    column, keyVariable.candidates(), keyNames, policy));
            cells[row] = verdict == null ? ScalarSemantics.computedMissing() : verdict;
        }
        return new ComputedVector(rowCount, DataValueType.BOOLEAN, row -> cells[row]);
    }


    /**
     * The verdict of one (dataset, column) pair, or {@code null} for an absent dataset. Under a
     * dropping policy {@code GroupSemantics.rowKeyDiscarded} leaves out every record with a blank
     * component before the keys are compared — and a member whose pointer or key column is absent
     * (or whose candidate list resolves to no column) contributes no record at all: that column is
     * the constant {@code ""} on every one of its records (D34 #3), so every record drops (J-a fold
     * R2, EF1 (b) point 5). Under the folding policy the constant is one shared component, which
     * the tuple without the column partitions identically, so the column is left out as before.
     */
    private static @Nullable Boolean verdict(@Nullable DatasetResolver resolver, String dataset,
            @Nullable String column, @Nullable List<String> candidates, List<String> keyNames,
            GroupKeyPolicy policy)
    {
        List<IDataTable> tables = ReferencedRecordCount.tablesNamed(resolver, dataset);
        if (tables.isEmpty())
        {
            return null;
        }
        List<IDataTable> judged = new ArrayList<>(tables.size());
        List<List<@Nullable String>> tuples = new ArrayList<>(tables.size());
        for (IDataTable table : tables)
        {
            String pointer = column;
            if (pointer == null && candidates != null && resolver != null)
            {
                pointer = ReferencedRecordCount.candidateColumn(table, resolver, candidates);
            }
            boolean absent = pointer == null || table.getMetaData().getColumnIndex(pointer) < 0;
            for (String key : keyNames)
            {
                // J-a fold 2 (LOW): an absent KEY column takes the same reading as the pointer —
                // the constant "" on every record, all-or-none (functions.md)
                absent |= table.getMetaData().getColumnIndex(key) < 0;
            }
            if (absent && policy == GroupKeyPolicy.DROP_MISSING_KEYS)
            {
                // the constant "" on every record of this member: every record drops
                continue;
            }
            List<@Nullable String> tuple = new ArrayList<>(keyNames.size() + 1);
            tuple.addAll(keyNames);
            tuple.add(pointer); // folding: the shared constant partitions as the tuple without it
            judged.add(table);
            tuples.add(tuple);
        }
        return !GroupSemantics.hasDuplicateKeyAcross(judged, tuples, policy);
    }
}
