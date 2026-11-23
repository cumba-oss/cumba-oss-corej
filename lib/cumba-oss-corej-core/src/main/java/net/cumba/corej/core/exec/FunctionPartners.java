package net.cumba.corej.core.exec;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.Supplier;
import net.cumba.corej.core.expr.ExpressionException;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.metadata.CdiscDomainResolver;
import net.cumba.corej.core.model.CompiledBinding;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.merge.KeyColumn;
import net.cumba.datatable.merge.MergeStandard;
import net.cumba.datatable.report.FindingMerge;
import net.cumba.datatable.report.FindingMergePart;
import net.cumba.datatable.report.FindingMergePart.Selection;
import net.cumba.datatable.report.PartnerRowSlab;
import net.cumba.datatable.view.UnionDataTable;
import org.jspecify.annotations.Nullable;

/**
 * The partners a rule reads through a <b>keyed cross-dataset function</b>
 * ({@code PLAN-feature-finding-merge-function-partners}, FMV-G2): a call with {@code domain=D} and
 * {@code group=} — {@code read_value(COUNTRY, domain=DM, group=[USUBJID], mode="FIRST")},
 * {@code max_date(…, domain=…, group=…)}, {@code record_count(domain=APRELSUB, group=[APID])} —
 * becomes a part of the finding's merge ({@link FindingMergePart#function}), in one stage after the
 * execution's {@code Match_Datasets} stages, so <i>Show with Merges Applied</i> replays it as a
 * left keyed join of {@code D} on the call's keys.
 *
 * <h2>Which calls (FP-D1, FP-G6)</h2>
 * <p>
 * A <b>site</b> is a keyed call of one of the seven grouped families in a binding, the Check or a
 * level expression, decided by its <b>position in the expression tree</b>: it stands in no argument
 * of an enclosing grouped-family call (with or without {@code domain=}) and in no {@code filter=}.
 * Such a call is evaluated on the execution's own rows, so its group key is the evaluated record's
 * and its partner is that record's. A call inside another family's argument — {@code
 * min_date(min_date(EXSTDTC, domain=EX, group=[POOLID]), domain=POOLDEF, group=[USUBJID])}'s inner
 * call — is evaluated on the outer call's table: it names no partner of the evaluated record and is
 * no site. Read call-shape by call-shape:
 * </p>
 * <ul>
 * <li>{@code read_value}, {@code max}, {@code max_date}, {@code min_date} select one row per key:
 * {@link Selection#RECORD}, the partner row is recorded.</li>
 * <li>{@code record_count}, {@code distinct}, {@code sequence} read the key's group:
 * {@link Selection#GROUP}, never a row (FP-D4, FMV-R10).</li>
 * <li>Not a site, with their reason: an unkeyed call (FP-G1, FP-G2: no key, so no partner record);
 * a {@code group=} that splices a {@code $}-list (its key differs per context — none in the
 * corpus); a {@code record_count(…, regex=)} (a normalised key the replay cannot re-derive — none
 * in the corpus).</li>
 * </ul>
 * <p>
 * A site is identified at evaluation by its <b>canonical call text</b> — each family's memo key —
 * never by its node: compiled plans are shared across rules.
 * </p>
 *
 * <h2>What an execution records (FP-D4, FP-D6, FP-D7)</h2>
 * <ul>
 * <li><b>Reached.</b> A site is part of the merge when its group key was decided on the execution's
 * evaluation table ({@link GroupedAggregate#decidedSidedKey}, which {@code GroupKeyPrepass} reaches
 * before any row and every family's grouping reaches when it evaluates): the decision names the
 * {@code domain=} table and the key both sides carry. A site whose dataset is absent, whose target
 * column is absent or whose key no side carries is not reached and contributes no part.</li>
 * <li><b>The partner row.</b> For a reached {@code RECORD} site on a dataset that is not a split
 * union, the grouping builds a {@link Recording} beside its value map — the selected row per group
 * key, primitive ({@link ObjectIntIndex}) — and the sink reads the evaluated record's partner
 * through the record side's key. Every other call builds nothing and its value path is untouched. A
 * reached site whose grouping did not run in the execution (its key decided by the prepass, its
 * value served from elsewhere) handed in no recording: its part says
 * {@code partnerRecorded = false}, never a row it did not read.</li>
 * <li><b>The part count is fixed per execution</b> — the counted {@code Match_Datasets} parts plus
 * every site — because each level of a rule has its own sink and the levels' partner rows are
 * merged column by column; {@link Execution#compact} drops the columns of the sites that were not
 * reached once the execution is done.</li>
 * </ul>
 */
public final class FunctionPartners
{

    private FunctionPartners()
    {
    }

    /**
     * One site of a rule, as authored.
     *
     * @param function
     *            the function's name
     * @param canonical
     *            the canonical call text — the call's memo key
     * @param dataset
     *            the authored {@code domain=} dataset
     * @param selects
     *            what the call reads per key
     * @param filtered
     *            whether the call has a {@code filter=}
     * @param target
     *            the column a {@code RECORD} call reads, as authored ({@code --} unresolved), or
     *            {@code null} (a computed target, a group read)
     * @param via
     *            the bindings the call stands in, in binding order
     * @param keepMissings
     *            the call's {@code keep_missings}: whether a blank-keyed row takes part (RV-P24a L2
     *            — the replay keeps or drops it as the call did)
     */
    record Site(String function, String canonical, String dataset, Selection selects,
            boolean filtered, @Nullable String target, List<String> via, boolean keepMissings)
    {

        Site
        {
            via = List.copyOf(via);
        }
    }

    /**
     * The sites of a rule (the class comment), in walk order — the bindings in authored order, then
     * the Check, then the level expressions — one per canonical call text, its {@code via} the
     * bindings it stands in.
     *
     * @param rule
     *            the rule, specialised for the dataset
     * @return the sites; empty for a rule without one (most rules)
     */
    static List<Site> sitesOf(Rule rule)
    {
        if (rule.groupKeyCalls().isEmpty())
        {
            return List.of();
        }
        Map<String, Site> sites = new LinkedHashMap<>();
        for (CompiledBinding binding : rule.bindingOrder())
        {
            collect(binding.expression(), binding.name(), false, sites);
        }
        if (rule.getCheckExpr() != null)
        {
            collect(rule.getCheckExpr(), null, false, sites);
        }
        Map<?, Expr> levels = rule.getCheckLevelExprs();
        if (levels != null)
        {
            for (Expr level : levels.values())
            {
                collect(level, null, false, sites);
            }
        }
        return List.copyOf(sites.values());
    }


    /**
     * Collects the sites of {@code e}; {@code enclosed} when {@code e} stands in an argument of a
     * grouped-family call or in a {@code filter=} (no site below).
     */
    private static void collect(Expr e, @Nullable String binding, boolean enclosed,
            Map<String, Site> out)
    {
        if (e instanceof Expr.Call call)
        {
            boolean family = GroupKeyPrepass.FAMILIES.contains(call.name());
            if (family && !enclosed)
            {
                Site site = siteOf(call);
                if (site != null)
                {
                    out.merge(site.canonical(), withVia(site, binding),
                            (had, now) -> withVia(had, binding));
                }
            }
            boolean inner = enclosed || family;
            for (Expr arg : call.args())
            {
                collect(arg, binding, inner, out);
            }
            for (Map.Entry<String, Expr> keyword : call.kwargs().entrySet())
            {
                collect(keyword.getValue(), binding,
                        inner || GroupedAggregate.FILTER_PARAMETER.equals(keyword.getKey()), out);
            }
            return;
        }
        for (Expr child : GroupKeyPrepass.children(e))
        {
            collect(child, binding, enclosed, out);
        }
    }


    private static Site withVia(Site site, @Nullable String binding)
    {
        if (binding == null || site.via().contains(binding))
        {
            return site;
        }
        List<String> via = new ArrayList<>(site.via());
        via.add(binding);
        return new Site(site.function(), site.canonical(), site.dataset(), site.selects(),
                site.filtered(), site.target(), via, site.keepMissings());
    }


    /** The site of a grouped-family call, or {@code null} when it is none (the class comment). */
    private static @Nullable Site siteOf(Expr.Call call)
    {
        try
        {
            return switch (call.name())
            {
            case ReadValue.NAME ->
            {
                ReadValue.Spec s = ReadValue.spec(call);
                String dataset = keyedDataset(s.members(), s.dataset());
                yield dataset == null ? null
                        : new Site(ReadValue.NAME, s.canonical(), dataset, Selection.RECORD,
                                s.filter() != null, s.column(), List.of(),
                                s.policy().keepMissings());
            }
            case GroupedAggregate.MAX, GroupedAggregate.MAX_DATE, GroupedAggregate.MIN_DATE ->
            {
                GroupedAggregate.Spec s = GroupedAggregate.spec(call);
                String dataset = keyedDataset(s.members(), s.dataset());
                yield dataset == null ? null
                        : new Site(s.function(), s.canonical(), dataset, Selection.RECORD,
                                s.filter() != null, columnOf(s.target()), List.of(),
                                s.policy().keepMissings());
            }
            case RecordCount.NAME ->
            {
                RecordCount.Spec s = RecordCount.spec(call);
                String dataset = keyedDataset(s.members(), s.dataset());
                yield dataset == null || s.regex() != null ? null
                        : group(RecordCount.NAME, s.canonical(), dataset, s.filter(), s.policy());
            }
            case Distinct.NAME ->
            {
                Distinct.Spec s = Distinct.spec(call);
                String dataset = keyedDataset(s.members(), s.dataset());
                yield dataset == null ? null
                        : group(Distinct.NAME, s.canonical(), dataset, s.filter(), s.policy());
            }
            case Sequence.NAME ->
            {
                Sequence.Spec s = Sequence.spec(call);
                String dataset = keyedDataset(s.members(), s.dataset());
                yield dataset == null ? null
                        : group(Sequence.NAME, s.canonical(), dataset, s.filter(), s.policy());
            }
            default -> null;
            };
        }
        catch (ExpressionException malformed)
        {
            // a call the reader refuses is the rule's load error, never evaluated
            return null;
        }
    }


    private static Site group(String function, String canonical, String dataset,
            @Nullable Expr filter, net.cumba.datatable.values.GroupKeyPolicy policy)
    {
        return new Site(function, canonical, dataset, Selection.GROUP, filter != null, null,
                List.of(), policy.keepMissings());
    }


    /**
     * The {@code domain=} dataset of a call keyed on it by a fixed member list, or {@code null}
     * when the call is unkeyed, reads its own rows or splices its members.
     */
    private static @Nullable String keyedDataset(List<GroupSplice.Member> members,
            @Nullable String dataset)
    {
        return dataset != null && !members.isEmpty() && !GroupSplice.splices(members) ? dataset
                : null;
    }


    /** The column a target names, or {@code null} for a computed target. */
    private static @Nullable String columnOf(Expr target)
    {
        if (!(target instanceof Expr.Ref ref))
        {
            return null;
        }
        return switch (ref.kind())
        {
        case COLUMN, WILDCARD_COLUMN -> ref.name();
        case DOTTED_REF -> ref.name().substring(ref.name().lastIndexOf('.') + 1);
        default -> null;
        };
    }


    /**
     * The function partners of one execution, or {@code null} when the rule has no site (every
     * execution of such a rule pays nothing).
     *
     * @param rule
     *            the rule, specialised for the dataset
     * @param table
     *            the execution's evaluation table
     * @param countedView
     *            the execution's merged view when its parts are the finding's merge (it merges a
     *            declared part or the rule reads one of its qualifiers), else {@code null}; asked
     *            only for a rule with a site
     * @param standard
     *            the run's merge standard
     * @param primaryDomain
     *            the primary's domain, for a merge of the function stage alone
     * @return the execution's partners, or {@code null}
     */
    static @Nullable Execution forExecution(Rule rule, IDataTable table,
            Supplier<MergedEvaluation.@Nullable Built> countedView, MergeStandard standard,
            @Nullable String primaryDomain)
    {
        List<Site> sites = sitesOf(rule);
        return sites.isEmpty() ? null
                : new Execution(sites, table, countedView.get(), standard, primaryDomain);
    }

    /**
     * The selected partner rows of a {@code RECORD} site's grouping: the real row of the record the
     * call read per group key, or {@link ObjectIntIndex#ABSENT} where it read none or several rows
     * tie at the extreme (FP-D4), and the record side's key derivation that finds an evaluated
     * record's group.
     */
    static final class Recording
    {

        private final GroupedAggregate.RowKey keyer;

        private final ObjectIntIndex rows;

        /**
         * @param aKeyer
         *            the record side's keyer of the grouping
         * @param aRows
         *            the selected real row per group key
         */
        Recording(GroupedAggregate.RowKey aKeyer, ObjectIntIndex aRows)
        {
            keyer = aKeyer;
            rows = aRows;
        }


        /** The partner's real row of an evaluated row, or {@link PartnerRowSlab#NONE}. */
        int rowOf(IDataTable table, long evalRow)
        {
            int row = rows.get(keyer.of(table.getMetaData(), table, Math.toIntExact(evalRow)));
            return row < 0 ? PartnerRowSlab.NONE : row;
        }


        /** The index — its size is the grouping's block count. */
        ObjectIntIndex rows()
        {
            return rows;
        }
    }


    /** A reached site: the table its key decision named, and its partner rows once evaluated. */
    private static final class Reached
    {

        private final IDataTable grouped;

        private final String dataset;

        private final List<KeyColumn> keys;

        private final @Nullable String target;

        private volatile @Nullable Recording recording;

        private Reached(IDataTable aGrouped, String aDataset, List<KeyColumn> aKeys,
                @Nullable String aTarget)
        {
            grouped = aGrouped;
            dataset = aDataset;
            keys = List.copyOf(aKeys);
            target = aTarget;
        }
    }


    /**
     * The function partners of one (rule, dataset) execution: which sites were reached on its
     * evaluation table, their recordings, and — for the sink — the partner rows of an evaluated row
     * across the counted {@code Match_Datasets} parts and every site. Its sites are written by the
     * key decisions and the groupings of the one execution, read by its sink and its stamp.
     */
    public static final class Execution implements ViolationSink.PartnerSource
    {

        private final List<Site> sites;

        private final Map<String, Integer> byCanonical;

        private final IDataTable table;

        private final MergedEvaluation.@Nullable Built built;

        private final int builtParts;

        private final boolean recordsPartners;

        private final MergeStandard standard;

        private final @Nullable String primaryDomain;

        private final AtomicReferenceArray<@Nullable Reached> reached;

        /** The recordings groupings handed in — one per reached {@code RECORD} site (T7b). */
        private final java.util.concurrent.atomic.AtomicInteger handedIn = new java.util.concurrent.atomic.AtomicInteger();

        private Execution(List<Site> aSites, IDataTable aTable,
                MergedEvaluation.@Nullable Built aBuilt, MergeStandard aStandard,
                @Nullable String aPrimaryDomain)
        {
            sites = List.copyOf(aSites);
            Map<String, Integer> index = new HashMap<>();
            boolean anyRecord = false;
            for (int i = 0; i < sites.size(); i++)
            {
                index.put(sites.get(i).canonical(), i);
                anyRecord |= sites.get(i).selects() == Selection.RECORD;
            }
            byCanonical = Map.copyOf(index);
            table = aTable;
            built = aBuilt != null && aBuilt.findingMerge() != null ? aBuilt : null;
            builtParts = built == null ? 0 : built.partCount();
            recordsPartners = anyRecord || (built != null && built.recordsPartners());
            standard = aStandard;
            primaryDomain = aPrimaryDomain;
            reached = new AtomicReferenceArray<>(sites.size());
        }


        /** The execution's evaluation table: the rows the sink's evaluation rows index. */
        IDataTable table()
        {
            return table;
        }


        /** The sites, in slab order after the counted parts. */
        List<Site> sites()
        {
            return sites;
        }


        /**
         * A key decision ({@link GroupedAggregate#decidedSidedKey}): reaches the site of
         * {@code memoKey} when it was decided on the execution's evaluation table.
         *
         * @param ctx
         *            the deciding context
         * @param memoKey
         *            the call's memo key
         * @param grouped
         *            the {@code domain=} table
         * @param key
         *            the decided key
         */
        void keyDecided(EvaluationContext ctx, String memoKey, IDataTable grouped,
                GroupedAggregate.SidedKey key)
        {
            Integer at = ctx.getTable() == table ? byCanonical.get(memoKey) : null;
            if (at == null || reached.get(at) != null)
            {
                return;
            }
            Site site = sites.get(at);
            List<KeyColumn> keys = new ArrayList<>(key.groupedNames().size());
            int[] onRecord = key.recordColumns();
            List<String> recordNames = key.recordNames();
            for (int i = 0; i < onRecord.length; i++)
            {
                // a member neither side carries keys "" on both: it partitions nothing, and a
                // replay could not join on it
                if (onRecord[i] >= 0)
                {
                    String left = recordNames.get(i);
                    String right = key.groupedNames().get(i);
                    keys.add(
                            left.equals(right) ? KeyColumn.of(left) : KeyColumn.sided(left, right));
                }
            }
            String target = site.target() == null ? null
                    : GroupedAggregate.resolvePrefix(site.target(), ctx);
            // RV-P57T2 LOW-2: domain="--" reads the family keyed on the TWO-argument domain
            // code (SDF-D5), so its part is named by that code, never the one-argument
            // datasetName answer (a DOMAIN-less LBCH the Define declares LB is LB's member)
            String dataset = GroupedAggregate.isOwnFamily(site.dataset())
                    ? CdiscDomainResolver.cdiscDomainOf(ctx.getTable(), ctx.getDatasetResolver())
                            .toUpperCase(Locale.ROOT)
                    : GroupedAggregate.datasetName(site.dataset(), ctx);
            reached.compareAndSet(at, null, new Reached(grouped, dataset, keys, target));
        }


        /**
         * Whether the grouping of {@code memoKey} on {@code grouped} records its partner rows: a
         * reached {@code RECORD} site, evaluated on the execution's table, whose dataset is not a
         * split union (FP-D4: a union's position is no member record, FMV-D16).
         *
         * @param ctx
         *            the evaluating context
         * @param memoKey
         *            the call's memo key
         * @param grouped
         *            the grouped table
         * @return whether to build a {@link Recording}
         */
        boolean records(EvaluationContext ctx, String memoKey, IDataTable grouped)
        {
            Integer at = ctx.getTable() == table ? byCanonical.get(memoKey) : null;
            return at != null && sites.get(at).selects() == Selection.RECORD
                    && reached.get(at) != null && !(grouped instanceof UnionDataTable);
        }


        /**
         * Hands the grouping's {@link Recording} of a site {@link #records} said yes to.
         *
         * @param ctx
         *            the evaluating context
         * @param memoKey
         *            the call's memo key
         * @param recording
         *            the recording
         */
        void recorded(EvaluationContext ctx, String memoKey, Recording recording)
        {
            handedIn.incrementAndGet();
            Integer at = ctx.getTable() == table ? byCanonical.get(memoKey) : null;
            Reached site = at == null ? null : reached.get(at);
            if (site != null && site.recording == null)
            {
                site.recording = recording;
            }
        }


        /**
         * The recording of the site at {@code index}, or {@code null} (not reached, not a
         * {@code RECORD} site, a union, not evaluated).
         */
        @Nullable
        Recording recordingOf(int index)
        {
            Reached site = reached.get(index);
            return site == null ? null : site.recording;
        }


        /**
         * How many recordings the groupings of this execution built and handed in — exactly the
         * reached {@code RECORD} sites on a dataset that is not a union; any other call builds none
         * (the allocation gate, T7b).
         */
        int recordingsHandedIn()
        {
            return handedIn.get();
        }


        /** Whether the site at {@code index} was reached on the execution's table. */
        boolean isReached(int index)
        {
            return reached.get(index) != null;
        }


        @Override
        public int partCount()
        {
            return builtParts + sites.size();
        }


        @Override
        public boolean recordsPartners()
        {
            return recordsPartners;
        }


        @Override
        public void partnerRows(long evalRow, int[] into, int offset)
        {
            MergedEvaluation.Built view = built;
            if (view != null)
            {
                view.partnerRows(evalRow, into, offset);
            }
            for (int i = 0; i < sites.size(); i++)
            {
                Recording recording = recordingOf(i);
                into[offset + builtParts + i] = recording == null ? PartnerRowSlab.NONE
                        : recording.rowOf(table, evalRow);
            }
        }


        /**
         * The execution's merge: the counted view's stages, then one stage of the reached sites'
         * parts; {@code null} when there is neither. A site is numbered {@code <function>:<D>},
         * then {@code #2}, {@code #3} for a further reached site of the same function on the same
         * dataset (FP-D3).
         *
         * @return the merge, or {@code null}
         */
        @Nullable
        FindingMerge merge()
        {
            List<FindingMergePart> parts = new ArrayList<>();
            Map<String, Integer> seen = new HashMap<>();
            for (int i = 0; i < sites.size(); i++)
            {
                Reached r = reached.get(i);
                if (r == null || r.keys.isEmpty())
                {
                    continue;
                }
                Site site = sites.get(i);
                String base = site.function() + ":" + r.dataset;
                int n = seen.merge(base, 1, Integer::sum);
                boolean record = site.selects() == Selection.RECORD;
                parts.add(FindingMergePart.function(site.function(), n == 1 ? base : base + "#" + n,
                        sourceOf(r.grouped, r.dataset), r.dataset, membersOf(r.grouped, r.dataset),
                        r.keys, site.selects(), site.filtered(), record ? r.target : null,
                        site.via(), site.keepMissings(), recordsRows(i)));
            }
            FindingMerge base = built == null ? null : built.findingMerge();
            if (parts.isEmpty())
            {
                return base;
            }
            return base != null ? base.toBuilder().stage(parts).build()
                    : FindingMerge.builder().stage(parts)
                            .standard(MergedEvaluation.recordedStandard(standard, List.of(parts)))
                            .primaryDomain(primaryDomain).build();
        }


        /**
         * The partner rows of the execution's violations, reduced to the parts {@link #merge}
         * keeps: the counted view's columns, then the reached sites' columns; a violation that is
         * no record-level occurrence stays a filler. When no kept part can record a row — the view
         * records none and every kept site reads a group or a split union — there are no partner
         * rows at all, as for a view that records none (FMV-D16).
         *
         * @param partners
         *            the sink's rows, of {@link #partCount()} parts, or {@code null}
         * @return the rows, or {@code null} when there are none or no kept part records one
         */
        @Nullable
        ViolationPartners compact(@Nullable ViolationPartners partners)
        {
            if (partners == null || !keepsARecordingPart())
            {
                return null;
            }
            int[] keep = keptColumns();
            if (keep.length == partners.partCount())
            {
                return partners;
            }
            if (keep.length == 0)
            {
                return null;
            }
            int size = partners.size();
            int[] all = new int[partners.partCount()];
            int[] out = new int[size * keep.length];
            for (int v = 0; v < size; v++)
            {
                int at = v * keep.length;
                if (!partners.isRecorded(v))
                {
                    ViolationPartners.fill(out, at, keep.length);
                    continue;
                }
                partners.copyTo(v, all, 0);
                for (int k = 0; k < keep.length; k++)
                {
                    out[at + k] = all[keep[k]];
                }
            }
            return new ViolationPartners(keep.length, out);
        }


        /**
         * Whether a part {@link #merge} keeps can record a row: the counted view records one, or a
         * reached {@code RECORD} site recorded its rows ({@link #recordsRows}).
         */
        private boolean keepsARecordingPart()
        {
            if (built != null && built.recordsPartners())
            {
                return true;
            }
            for (int i = 0; i < sites.size(); i++)
            {
                Reached r = reached.get(i);
                if (r != null && !r.keys.isEmpty() && recordsRows(i))
                {
                    return true;
                }
            }
            return false;
        }


        /**
         * Whether the site at {@code index} recorded its partner rows: a reached {@code RECORD}
         * site whose grouping handed in its {@link Recording} — never a group read, a split union
         * (FP-D4) or a site whose key was decided but whose grouping never ran in this execution
         * (RV-P24a L5: such a part names no row, so it never claims {@code partnerRecorded}).
         */
        private boolean recordsRows(int index)
        {
            return sites.get(index).selects() == Selection.RECORD && recordingOf(index) != null;
        }


        /** The slab columns {@link #merge} keeps, in order. */
        private int[] keptColumns()
        {
            int[] keep = new int[partCount()];
            int n = 0;
            for (int p = 0; p < builtParts; p++)
            {
                keep[n++] = p;
            }
            for (int i = 0; i < sites.size(); i++)
            {
                Reached r = reached.get(i);
                if (r != null && !r.keys.isEmpty())
                {
                    keep[n++] = builtParts + i;
                }
            }
            return java.util.Arrays.copyOf(keep, n);
        }


        private static String sourceOf(IDataTable grouped, String dataset)
        {
            return Objects.requireNonNullElse(grouped.getMetaData().getName(), dataset);
        }


        /** The members a split union was built from, else the table's own name (FMV-D16). */
        private static List<String> membersOf(IDataTable grouped, String dataset)
        {
            if (grouped instanceof UnionDataTable union)
            {
                List<String> names = new ArrayList<>(union.memberCount());
                for (int m = 0; m < union.memberCount(); m++)
                {
                    names.add(Objects.requireNonNullElse(union.member(m).getMetaData().getName(),
                            dataset));
                }
                return names;
            }
            return List.of(sourceOf(grouped, dataset));
        }
    }

}
