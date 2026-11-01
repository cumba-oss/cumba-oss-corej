package net.cumba.corej.core.exec;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.cumba.corej.core.expr.ExpressionException;
import net.cumba.corej.core.expr.ExpressionPrinter;
import net.cumba.corej.core.expr.OperandKind;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.expr.eval.ArgumentBinder;
import net.cumba.corej.core.expr.eval.ComputedVector;
import net.cumba.corej.core.expr.eval.EvalRun;
import net.cumba.corej.core.expr.eval.FunctionDescriptor;
import net.cumba.corej.core.expr.eval.FunctionRegistry;
import net.cumba.corej.core.expr.eval.Parameter;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.datatable.DataTableMeta;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.merge.JoinToken;
import net.cumba.datatable.merge.KeyMatchIndex;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.GroupKeyPolicy;
import net.cumba.datatable.values.IDataValue;
import org.jspecify.annotations.Nullable;

/**
 * ⭐ Runbook W1b VA ({@code PLAN-engine-gap-value-addressed} V1, owner Q1–Q4 / Q9) — the
 * value-addressed record count {@code referenced_record_count(dataset, value, key_variable=,
 * keys=[…])}: per row, how many records of the dataset the row's {@code dataset} value names carry
 * the row's {@code value} in the column {@code key_variable} names and this row's {@code keys}
 * (same-named columns on both sides, a {@code Child} entry's standard keys). It is what a SUPP /
 * RELREC pointer or ADaM's {@code SRCDOM} / {@code SRCSEQ} traceability triple resolves to — a
 * count, never a merge: since {@code PLAN-merged-evaluation-table} a duplicate parent is
 * {@code n:m} (a {@code 1} side refuses it as a rule ERROR), so "resolves to exactly one record" is
 * observable only here.
 *
 * <p>
 * <b>What answers what.</b> A missing or blank {@code dataset}, {@code value} or column name
 * answers <b>missing</b>; a dataset no study member carries answers missing (Q4: "not loaded" is
 * {@code CDISC-AD0746}'s finding, not a broken pointer); a column the dataset lacks answers
 * {@code 0} (nothing can match); otherwise every matching record counts — a split family
 * ({@code lbch} / {@code lbhe}) sums its members. {@code key_variable} is either a per-row
 * expression naming the column ({@code IDVAR}) or a list of candidate templates resolved against
 * the <b>target</b> ({@code ["--SEQ", "ASEQ"]}: a leading {@code --} takes the target's domain
 * prefix, the first candidate the target carries wins — Q3; the bind-time resolver keeps the
 * templates, {@link ExprPrefixResolver#keepsTemplate}). A {@code keys} column absent on either side
 * is dropped from the key; a blank key component on either side matches nothing.
 * </p>
 *
 * <p>
 * <b>The target-side filter</b> ({@code filter=(…)}, G-303 —
 * {@code PLAN-corej-landing-engine-gaps}, owner ruling LG3 (a), 2026-10-27): an optional boolean
 * over the referenced dataset's own columns, the {@code record_count} vocabulary in its foreign
 * reading, applied when the target index is built — a row the filter rejects is not a record of the
 * referenced dataset, so it never counts. It is what ADaMIG-MD 1.0 §4.3.2's subject-level pointer
 * target needs: a device row's {@code SRCSEQ} naming a record whose blank {@code SPDEVID} "applies
 * to all devices" is reached with {@code keys=[USUBJID], filter=empty(SPDEVID)}, where the
 * device-keyed count matches no blank key component. A filter column the member lacks reads as the
 * absent-column constant (never-null doctrine: {@code empty(SPDEVID)} keeps every row of an
 * {@code SPDEVID}-less source — the "absent key dropped" reading, on both sides). The filter is
 * read in full at LOAD ({@link #readFilter}, through the loader's tailored reader
 * {@link #checkKeys}): a {@code $}-binding is refused (review fold F1: its printed text would be an
 * unsound shared-index key, the mask depends on the resolved value), every wildcard is refused — a
 * {@code --} template, an ADaM capture template, a {@code *} glob, a {@code ${…}} substitution —
 * (the referenced dataset is only known per row, so the bind-time specialiser and the wildcard
 * expander would resolve it against the record's own dataset — the wrong one), a qualified name is
 * refused (the filter reads the referenced dataset's own columns), and the filter is given by
 * keyword only (the keyword-keyed readers find it by name). The filter's printed text joins the
 * index shape key, so {@link JoinCache.SharedIndexCache} keeps one index per (member, pointer
 * column, keys, filter) and an unfiltered call never reads a filtered index.
 * </p>
 *
 * <p>
 * <b>Identity.</b> The pointer compares as the join token of the text-carried joins
 * ({@link JoinToken#normalize}: stripped, canonicalised when the target column is numeric —
 * {@code "01"} / {@code "1.0"} are {@code 1}); the keys compare by their text-join identity
 * ({@link GroupKeyPolicy#textKeyIdentity}), the RELREC / SUPP convention (ruling D2 (c)). The
 * target is indexed once per (dataset member, pointer column, key shape) through the datatable's
 * {@link KeyMatchIndex} (Q9) — memoised for the run in {@link JoinCache.SharedIndexCache}, shared
 * across rules and threads — and probed once per row. The index keys on a 52-bit hash of the
 * components' text-join identities (not on the index's own {@code CompositeKey}, which would hold a
 * component array per distinct key), held as one {@code Double} key identity per distinct key — 24
 * B, the same as the {@code PresentNumber} it replaces
 * ({@code PLAN-key-match-index-identity-rekey}), where the joined text was about 88 B (T2 fold,
 * review L2-L5b, memory first) — and every candidate row of a hit is verified component by
 * component, so a collision never counts a foreign record.
 * </p>
 */
public final class ReferencedRecordCount
{

    /** The function name as authored. */
    public static final String NAME = "referenced_record_count";

    /** The dataset-naming parameter (a name slot: a string names the dataset). */
    public static final String DATASET_PARAMETER = "dataset";

    /** The pointer-value parameter. */
    public static final String VALUE_PARAMETER = "value";

    /** The pointer-column parameter: a per-row name, or the candidate templates (Q3). */
    public static final String KEY_VARIABLE_PARAMETER = "key_variable";

    /** The same-named key columns, a splice slot ({@link GroupSplice#KEYS_PARAMETER}). */
    public static final String KEYS_PARAMETER = GroupSplice.KEYS_PARAMETER;

    /**
     * The optional target-side row filter (G-303, LG3 (a)): a boolean over the referenced dataset's
     * own columns, {@code record_count}'s spelling ({@link GroupedAggregate#FILTER_PARAMETER}).
     */
    public static final String FILTER_PARAMETER = GroupedAggregate.FILTER_PARAMETER;

    private static final char SEPARATOR = '\0';

    private ReferencedRecordCount()
    {
    }


    /**
     * The refusal of a qualified {@code J.X} at {@code keys=} (runbook W1b fold, R5 P6-L1): a key
     * names a column of BOTH the record's dataset and the referenced one, and the referenced side
     * is a raw dataset with no join — a qualified name never matched there and the key silently
     * dropped. One sentence for the loader ({@link #checkKeys}) and the compiler.
     *
     * @param fn
     *            the function
     * @param name
     *            the qualified name as written
     * @return the message
     */
    public static String qualifiedKeyRefusal(String fn, String name)
    {
        return "argument '" + KEYS_PARAMETER + "' of '" + fn
                + "' takes the key columns unqualified, not the qualified " + name
                + " — write it bare (" + name.substring(name.lastIndexOf('.') + 1)
                + "): a key is a column of both the record's dataset and the referenced one,"
                + " matched by name";
    }


    /**
     * The loader's seam of {@code referenced_record_count} / {@code referenced_key_is_unique}
     * ({@code RulePackageLoader}'s tailored readers): a qualified key is a load error on every
     * surface — the compiler meets the call only at evaluation. Since G-303 the seam also reads the
     * {@code filter=} in full ({@link #readFilter}; a descriptor without the parameter, the key
     * verdict's, has none to read).
     *
     * @param call
     *            the authored call
     * @throws ExpressionException
     *             for a qualified key, or a malformed filter
     */
    public static void checkKeys(Expr.Call call)
    {
        FunctionDescriptor descriptor = FunctionRegistry.descriptor(call.name());
        if (descriptor == null)
        {
            return;
        }
        List<Parameter> params = descriptor.parameters();
        List<@Nullable Expr> bound = ArgumentBinder.bind(descriptor, call);
        for (int i = 0; i < params.size() && i < bound.size(); i++)
        {
            if (KEYS_PARAMETER.equals(params.get(i).name()) && bound.get(i) instanceof Expr.Lit lit
                    && lit.value() instanceof List<?> items)
            {
                for (Object item : items)
                {
                    if (item instanceof Expr.Ref ref && ref.kind() == OperandKind.DOTTED_REF)
                    {
                        throw new ExpressionException(qualifiedKeyRefusal(call.name(), ref.name()));
                    }
                }
            }
        }
        readFilter(call);
    }


    /**
     * The {@code filter=} of a call, read and checked in full (G-303; review fold F1 / F3 / F5):
     * absent ⇒ {@code null}; a positional filter (keyword only), the retired {@code filter(K="v")}
     * call form, a bare reference or a literal, a {@code $}-binding, any wildcard (a {@code --}
     * template, an ADaM capture template, a {@code *} glob, a {@code ${…}} substitution) and a
     * qualified name are each a load error with this function's own message — see the class doc for
     * why each is refused. Run at load from the loader's seam ({@link #checkKeys}) on the raw
     * authored call, and again by the compiler arm, which hands the result to {@link #evaluate}.
     *
     * @param call
     *            the authored call
     * @return the filter, or {@code null} when the call has none
     * @throws ExpressionException
     *             for a malformed filter
     */
    public static @Nullable Expr readFilter(Expr.Call call)
    {
        FunctionDescriptor descriptor = FunctionRegistry.descriptor(call.name());
        if (descriptor == null)
        {
            return null;
        }
        Expr filter = GroupedAggregate.slot(ArgumentBinder.bind(descriptor, call),
                descriptor.parameters(), FILTER_PARAMETER);
        if (filter == null)
        {
            return null;
        }
        String fn = call.name();
        int filterSlot = 0;
        while (!FILTER_PARAMETER.equals(descriptor.parameters().get(filterSlot).name()))
        {
            filterSlot++;
        }
        if (call.args().size() > filterSlot)
        {
            // fold 1 (review R-ENG L2): the keyword-keyed readers (OutputVariableDeriver,
            // ListOperandLevel) find the filter by name only, so a positional one is refused as
            // the grouped readers refuse theirs
            throw new ExpressionException(fn + "'s filter= is given by keyword — write"
                    + " filter=(…), not a positional argument");
        }
        if (filter instanceof Expr.Call c && FILTER_PARAMETER.equals(c.name()))
        {
            throw new ExpressionException(fn + "'s filter= is a boolean expression over the"
                    + " referenced dataset's columns, written filter=(COLUMN == \"value\"),"
                    + " not filter(COLUMN=\"value\")");
        }
        if (filter instanceof Expr.Lit || filter instanceof Expr.Ref)
        {
            throw new ExpressionException(fn + "'s filter= is a boolean expression over the"
                    + " referenced dataset's columns, e.g. filter=empty(SPDEVID)");
        }
        checkFilterRefs(fn, filter);
        return filter;
    }


    /**
     * Every reference inside the filter is a bare column of the referenced dataset; a
     * {@code $}-binding, any wildcard (a {@code --} template, an ADaM capture template such as
     * {@code AyIND}, a {@code *} glob, a {@code ${…}} substitution) and a qualified name are
     * refused — the class doc says why each.
     */
    private static void checkFilterRefs(String fn, Expr e)
    {
        switch (e)
        {
        case Expr.Ref ref -> checkFilterRef(fn, ref);
        case Expr.Call call ->
        {
            call.args().forEach(a -> checkFilterRefs(fn, a));
            call.kwargs().values().forEach(a -> checkFilterRefs(fn, a));
        }
        case Expr.Binary binary ->
        {
            checkFilterRefs(fn, binary.left());
            checkFilterRefs(fn, binary.right());
        }
        case Expr.And and -> and.parts().forEach(p -> checkFilterRefs(fn, p));
        case Expr.Or or -> or.parts().forEach(p -> checkFilterRefs(fn, p));
        case Expr.Not not -> checkFilterRefs(fn, not.inner());
        case Expr.Lit lit ->
        {
            if (lit.kind() == Expr.LitKind.LIST && lit.value() instanceof List<?> items)
            {
                for (Object item : items)
                {
                    if (item instanceof Expr inner)
                    {
                        checkFilterRefs(fn, inner);
                    }
                }
            }
        }
        }
    }


    private static void checkFilterRef(String fn, Expr.Ref ref)
    {
        switch (ref.kind())
        {
        case COLUMN ->
        {
            // a bare column of the referenced dataset — the one admitted shape
        }
        case OPERATION_REF -> throw new ExpressionException(fn + "'s filter= admits no binding ("
                + ref.name() + "): the filter is applied once per referenced dataset and keys"
                + " its shared index by its text, so it reads the referenced dataset's own"
                + " columns and literals only");
        // fold 1 (review R-ENG M1): EVERY wildcard — a `--` prefix, an ADaM capture template
        // (AyIND), a `*` glob, a ${…} substitution — would be expanded or resolved against the
        // record's own dataset (WildcardExpander collects the wildcards of every argument,
        // ExprPrefixResolver resolves `--` inside dotted names too), never the referenced one
        case WILDCARD_COLUMN -> throw new ExpressionException(fn + "'s filter= takes no wildcard ("
                + ref.name() + "): it would be expanded against the record's own dataset, not the"
                + " referenced one — the referenced dataset is only known per row, so name its"
                + " column explicitly");
        case DOTTED_REF -> throw new ExpressionException(fn + "'s filter= names " + ref.name()
                + " qualified, but it reads the referenced dataset's own columns only — write it"
                + " bare (" + ref.name().substring(ref.name().lastIndexOf('.') + 1) + ")");
        default -> throw new ExpressionException(fn + "'s filter= takes plain column references"
                + " of the referenced dataset; " + ref.name() + " is not one");
        }
    }

    /**
     * The compiled {@code key_variable}: the per-row vector of column names, or the candidate
     * templates written as a string list (exactly one of the two). Built through the two factories;
     * read by the two readers of this package.
     */
    public static final class KeyVariable
    {

        private final @Nullable Vector perRow;

        private final @Nullable List<String> candidates;

        private KeyVariable(@Nullable Vector aPerRow, @Nullable List<String> aCandidates)
        {
            perRow = aPerRow;
            candidates = aCandidates;
        }


        /**
         * The per-row form: each row's cell names the column.
         *
         * @param aPerRow
         *            the names, one per row
         * @return the key variable
         */
        public static KeyVariable perRow(Vector aPerRow)
        {
            return new KeyVariable(aPerRow, null);
        }


        /**
         * The candidate form: the templates resolved against the referenced dataset (Q3).
         *
         * @param aCandidates
         *            the templates, in order (copied)
         * @return the key variable
         */
        public static KeyVariable candidates(List<String> aCandidates)
        {
            return new KeyVariable(null, List.copyOf(aCandidates));
        }


        @Nullable
        Vector perRow()
        {
            return perRow;
        }


        @Nullable
        List<String> candidates()
        {
            return candidates;
        }
    }


    /** One member of the referenced dataset with the pointer column resolved on it. */
    record Member(IDataTable table, int pointerColumn, boolean numeric)
    {
    }


    /** The resolved target of one distinct dataset value: its members, or none. */
    record Target(List<IDataTable> tables)
    {

        boolean absent()
        {
            return tables.isEmpty();
        }

    }

    /**
     * The function body: the count per row, as a {@code LONG} vector with the missing arms above.
     *
     * @param run
     *            the evaluation run
     * @param dataset
     *            the dataset-name vector
     * @param value
     *            the pointer-value vector
     * @param keyVariable
     *            the pointer column
     * @param keys
     *            the key members (spliced here; may be empty)
     * @param filter
     *            the target-side row filter ({@link #readFilter}), or {@code null} for none
     * @return the per-row count
     */
    public static Vector evaluate(EvalRun run, Vector dataset, Vector value,
            KeyVariable keyVariable, List<GroupSplice.Member> keys, @Nullable Expr filter)
    {
        EvaluationContext ctx = run.ctx();
        DatasetResolver resolver = ctx.getDatasetResolver();
        int rowCount = run.rowCount();
        List<String> keyNames = keyNames(NAME, keys, ctx);
        IDataTable primary = ctx.getTable();
        Map<String, Target> targets = new HashMap<>();
        Map<String, List<@Nullable Probe>> probes = new HashMap<>();
        long[] counts = new long[rowCount];
        boolean[] missing = new boolean[rowCount];
        for (int row = 0; row < rowCount; row++)
        {
            String datasetText = text(dataset.value(row).cell());
            String valueText = text(value.value(row).cell());
            String column = keyVariable.perRow() == null ? null
                    : text(keyVariable.perRow().value(row).cell());
            if (datasetText == null || valueText == null
                    || (keyVariable.perRow() != null && column == null))
            {
                missing[row] = true;
                continue;
            }
            Target target = targets.computeIfAbsent(datasetText,
                    d -> new Target(tablesNamed(resolver, d)));
            if (target.absent())
            {
                missing[row] = true;
                continue;
            }
            String probeKey = datasetText + SEPARATOR + (column == null ? "" : column);
            List<@Nullable Probe> members = probes.computeIfAbsent(probeKey, _ -> probesOf(ctx,
                    target, column, keyVariable.candidates(), keyNames, primary, filter));
            long count = 0;
            for (Probe probe : members)
            {
                if (probe != null)
                {
                    count += probe.count(primary, row, valueText);
                }
            }
            counts[row] = count;
        }
        return ComputedVector.ofKind(rowCount, DataValueType.LONG,
                net.cumba.corej.core.expr.eval.ColumnTypeGate.Kind.NUMERIC, null,
                row -> missing[row] ? ScalarSemantics.computedMissing() : (Object) counts[row]);
    }

    /**
     * One member's index and the key column pairs the probe reads: {@code primaryKeys[i]} on the
     * evaluated table against {@code targetKeys[i]}, the same-named column on the member, and the
     * member's pointer column. The index keys on a HASH of the key text (T2 fold, review L2-L5b),
     * so every candidate row of a hit is verified against the probe's own components - a hash
     * collision never counts a foreign record.
     */
    static final class Probe
    {

        private final KeyMatchIndex index;

        private final IDataTable target;

        private final int[] primaryKeys;

        private final int[] targetKeys;

        private final int pointerColumn;

        private final boolean numeric;

        private final int bits;

        /** The probe row's key components, reused across rows (one evaluation, one thread). */
        private final String[] scratch;

        Probe(KeyMatchIndex aIndex, IDataTable aTarget, int[] aPrimaryKeys, int[] aTargetKeys,
                int aPointerColumn, boolean aNumeric, int aBits)
        {
            index = aIndex;
            target = aTarget;
            primaryKeys = aPrimaryKeys;
            targetKeys = aTargetKeys;
            pointerColumn = aPointerColumn;
            numeric = aNumeric;
            bits = aBits;
            scratch = new String[aPrimaryKeys.length];
        }


        long count(IDataTable primary, int row, String valueText)
        {
            long hash = HASH_SEED;
            for (int k = 0; k < primaryKeys.length; k++)
            {
                IDataValue cell = primary.getColumn(primaryKeys[k]).getDataValue(row);
                if (GroupKeyPolicy.FOLD_BLANK_KEYS.isBlankKeyComponent(cell))
                {
                    return 0; // a blank key component matches nothing
                }
                scratch[k] = String.valueOf(GroupKeyPolicy.FOLD_BLANK_KEYS.textKeyIdentity(cell));
                hash = mix(hash, scratch[k]);
            }
            String token = JoinToken.normalize(valueText, numeric);
            if (token == null || token.isEmpty())
            {
                return 0;
            }
            int id = index.find(hashPart(mix(hash, token), bits));
            if (id == KeyMatchIndex.NOT_FOUND)
            {
                return 0;
            }
            long count = 0;
            for (int pos = index.start(id); pos < index.end(id); pos++)
            {
                if (matches(index.row(pos), token))
                {
                    count++;
                }
            }
            return count;
        }


        /** Whether target row {@code r} carries exactly the probe's components and token. */
        private boolean matches(int r, String token)
        {
            for (int k = 0; k < targetKeys.length; k++)
            {
                Object identity = GroupKeyPolicy.FOLD_BLANK_KEYS
                        .textKeyIdentity(target.getColumn(targetKeys[k]).getDataValue(r));
                if (!scratch[k].equals(String.valueOf(identity)))
                {
                    return false;
                }
            }
            return token.equals(JoinToken
                    .normalize(text(target.getColumn(pointerColumn).getDataValue(r)), numeric));
        }
    }

    /** The seed of the key hash (FNV-1a's offset basis). */
    private static final long HASH_SEED = 0xcbf29ce484222325L;

    /** FNV-1a's prime. */
    private static final long HASH_PRIME = 0x100000001b3L;

    /** Mixed in after each component, outside the {@code char} range: (ab, c) is not (a, bc). */
    private static final long COMPONENT_END = 0x10000L;

    /**
     * The bits of the key hash an index keys on: 52, so the hash is held exactly by a
     * {@code double} - the one compact key identity the datatable offers (a canonical
     * {@code Double}, {@link GroupKeyPolicy#numberKeyIdentity}; the {@code KeyMatchIndex} keys on
     * identities since {@code PLAN-key-match-index-identity-rekey}).
     */
    static final int HASH_BITS = 52;

    /** {@code hash} folded with one component's text and its end marker. */
    private static long mix(long hash, String component)
    {
        long h = hash;
        for (int i = 0; i < component.length(); i++)
        {
            h ^= component.charAt(i);
            h *= HASH_PRIME;
        }
        h ^= COMPONENT_END;
        return h * HASH_PRIME;
    }


    /**
     * The index key of a hash: its top {@code bits} after a final avalanche, as a number's key
     * identity (a non-negative integral {@code double}, so never {@code -0.0} or a {@code NaN}).
     */
    private static Double hashPart(long hash, int bits)
    {
        long h = hash;
        h ^= h >>> 33;
        h *= 0xff51afd7ed558ccdL;
        h ^= h >>> 33;
        h *= 0xc4ceb9fe1a85ec53L;
        h ^= h >>> 33;
        return GroupKeyPolicy.numberKeyIdentity((double) (h >>> (Long.SIZE - bits)));
    }


    /**
     * The probes of one (dataset, pointer column) pair, one per member that carries the pointer
     * column ({@code null} for a member that does not — it contributes 0). With a {@code filter}
     * the member's mask ({@link GroupedAggregate#filterMask}, the member's own context) is built
     * when its index is built — once per (member, pointer column, keys, filter text) through the
     * shared cache, the filter's printed text being part of the shape key — and a masked-out row
     * leaves the index exactly as a row with a blank key component does.
     */
    private static List<@Nullable Probe> probesOf(EvaluationContext ctx, Target target,
            @Nullable String column, @Nullable List<String> candidates, List<String> keyNames,
            IDataTable primary, @Nullable Expr filter)
    {
        List<@Nullable Probe> out = new ArrayList<>(target.tables().size());
        DataTableMeta primaryMeta = primary.getMetaData();
        for (IDataTable table : target.tables())
        {
            Member member = member(table, ctx.getDatasetResolver(), column, candidates);
            if (member == null)
            {
                out.add(null);
                continue;
            }
            DataTableMeta meta = table.getMetaData();
            List<int[]> pairs = new ArrayList<>(keyNames.size());
            for (String name : keyNames)
            {
                int onPrimary = primaryMeta.getColumnIndex(name);
                int onTarget = meta.getColumnIndex(name);
                if (onPrimary >= 0 && onTarget >= 0)
                {
                    pairs.add(new int[]
                    {
                            onPrimary, onTarget
                    });
                }
            }
            int[] primaryKeys = new int[pairs.size()];
            int[] targetKeys = new int[pairs.size()];
            StringBuilder shape = new StringBuilder(NAME).append(":h").append(HASH_BITS).append(':')
                    .append(member.pointerColumn()).append(':').append(member.numeric());
            for (int i = 0; i < pairs.size(); i++)
            {
                primaryKeys[i] = pairs.get(i)[0];
                targetKeys[i] = pairs.get(i)[1];
                shape.append(',').append(targetKeys[i]);
            }
            if (filter != null)
            {
                // G-303 (review fold F1): the filter text is part of the shape, so an unfiltered
                // call never reads a filtered index and two filter texts never share one
                shape.append("|filter=").append(ExpressionPrinter.print(filter));
            }
            JoinCache.SharedIndexCache cache = ctx.getSharedIndexCache();
            KeyMatchIndex index = cache != null
                    ? cache.getOrBuildPointerIndex(table, shape.toString(),
                            t -> index(t, member.pointerColumn(), member.numeric(), targetKeys,
                                    HASH_BITS, GroupedAggregate.filterMask(ctx, t, filter, true)))
                    : index(table, member.pointerColumn(), member.numeric(), targetKeys, HASH_BITS,
                            GroupedAggregate.filterMask(ctx, table, filter, true));
            out.add(new Probe(index, table, primaryKeys, targetKeys, member.pointerColumn(),
                    member.numeric(), HASH_BITS));
        }
        return out;
    }


    /**
     * The index of {@code table} on ({@code keys}, the pointer column), the text-join identity -
     * keyed on the {@code bits}-bit hash of the key text (T2 fold, review L2-L5b: the text itself,
     * a {@code String} of every component per distinct key, was ~88 B retained per key against 24 B
     * for its {@code Double} identity since {@code PLAN-key-match-index-identity-rekey}, the same
     * as the {@code PresentNumber} it replaces; the probe verifies each candidate row,
     * {@link Probe#matches}). Package-private with {@code bits} for the collision test.
     */
    static KeyMatchIndex index(IDataTable table, int pointerColumn, boolean numeric, int[] keys,
            int bits)
    {
        return index(table, pointerColumn, numeric, keys, bits, null);
    }


    /**
     * {@link #index(IDataTable, int, boolean, int[], int)} under a {@code filter=} mask (G-303): a
     * row the mask clears is left out of the index, exactly as a row with a blank key component;
     * {@code null} for no filter.
     */
    static KeyMatchIndex index(IDataTable table, int pointerColumn, boolean numeric, int[] keys,
            int bits, @Nullable BitSet keep)
    {
        int rows = Math.toIntExact(table.getRowCount());
        return KeyMatchIndex.build(rows, row ->
        {
            if (keep != null && !keep.get(row))
            {
                return null;
            }
            long hash = HASH_SEED;
            for (int col : keys)
            {
                IDataValue cell = table.getColumn(col).getDataValue(row);
                if (GroupKeyPolicy.FOLD_BLANK_KEYS.isBlankKeyComponent(cell))
                {
                    return null;
                }
                hash = mix(hash,
                        String.valueOf(GroupKeyPolicy.FOLD_BLANK_KEYS.textKeyIdentity(cell)));
            }
            String token = JoinToken
                    .normalize(text(table.getColumn(pointerColumn).getDataValue(row)), numeric);
            if (token == null || token.isEmpty())
            {
                return null;
            }
            return hashPart(mix(hash, token), bits);
        });
    }


    /**
     * The pointer column of {@code table}: the per-row {@code column} when the table carries it,
     * else the first {@code candidates} template the table carries, resolved against the table (a
     * leading {@code --} is the table's domain prefix); {@code null} when none is carried.
     */
    static @Nullable Member member(IDataTable table, DatasetResolver resolver,
            @Nullable String column, @Nullable List<String> candidates)
    {
        DataTableMeta meta = table.getMetaData();
        String name = column;
        if (name == null && candidates != null)
        {
            name = candidateColumn(table, resolver, candidates);
        }
        int index = name == null ? -1 : meta.getColumnIndex(name);
        if (index < 0)
        {
            return null;
        }
        DataValueType type = meta.getColumn(index).getType();
        return new Member(table, index, type == DataValueType.LONG || type == DataValueType.DOUBLE);
    }


    /**
     * The first candidate template {@code table} carries, resolved against it, or {@code null}.
     */
    static @Nullable String candidateColumn(IDataTable table, DatasetResolver resolver,
            List<String> candidates)
    {
        DataTableMeta meta = table.getMetaData();
        String prefix = null;
        boolean prefixResolved = false;
        for (String candidate : candidates)
        {
            String name = candidate;
            if (candidate.startsWith("--"))
            {
                if (!prefixResolved)
                {
                    String dataset = meta.getName();
                    prefix = dataset == null ? null
                            : DatasetIdentity.domainOfDataset(dataset, resolver);
                    prefixResolved = true;
                }
                if (prefix == null || prefix.isEmpty())
                {
                    continue;
                }
                name = prefix.toUpperCase(Locale.ROOT) + candidate.substring(2);
            }
            if (meta.getColumnIndex(name) >= 0)
            {
                return name;
            }
        }
        return null;
    }


    /** The spliced key names of a {@code keys=} slot (empty for none). */
    static List<String> keyNames(String fn, List<GroupSplice.Member> keys, EvaluationContext ctx)
    {
        return keys.isEmpty() ? List.of()
                : GroupSplice.splice(fn, "keys= member", keys, ctx, false, "a keys= member of " + fn
                        + " is a column of the dataset under evaluation, written bare");
    }


    /**
     * The members a dataset value names ({@link ReferencedDatasetVariables}' resolution: the one
     * dataset of that name, else the split family's members, else a SUPP family's).
     */
    static List<IDataTable> tablesNamed(@Nullable DatasetResolver resolver, String dataset)
    {
        return ReferencedDatasetVariables.tablesNamed(resolver, dataset);
    }


    /**
     * The stripped text of a cell, or {@code null} for a missing or blank one — the reading of a
     * value that names a dataset or a column (shared with the computed accessor forms of V2).
     */
    public static @Nullable String text(IDataValue cell)
    {
        if (cell.isMissingOrInvalid())
        {
            return null;
        }
        String text = cell.getValueAsString();
        return text == null || text.isBlank() ? null : text.strip();
    }
}
