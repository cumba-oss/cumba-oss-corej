package net.cumba.corej.core.metadata;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import net.cumba.cdisc.define.Alias;
import net.cumba.cdisc.define.CheckValue;
import net.cumba.cdisc.define.CodeList;
import net.cumba.cdisc.define.CodeListItem;
import net.cumba.cdisc.define.EnumeratedItem;
import net.cumba.cdisc.define.ItemDef;
import net.cumba.cdisc.define.ItemGroupDef;
import net.cumba.cdisc.define.ItemRef;
import net.cumba.cdisc.define.MetaDataVersion;
import net.cumba.cdisc.define.RangeCheck;
import net.cumba.cdisc.define.ValueListDef;
import net.cumba.cdisc.define.WhereClauseDef;
import net.cumba.cdisc.define.WhereClauseRef;
import net.cumba.datatable.ValueLevelCheck;
import net.cumba.datatable.ValueLevelMatch;
import net.cumba.datatable.ValueLevelOwners;
import net.cumba.datatable.ValueLevelReader;
import org.jspecify.annotations.Nullable;

/**
 * Per-record Define-XML <b>value-level metadata (VLM)</b> resolver. For a given (domain, variable,
 * record) it selects the applicable value-level {@link ItemDef} by navigating
 * {@code ItemDef.valueListRef -> ValueListDef.itemRefs -> ItemRef.whereClauseRefs ->
 * WhereClauseDef.rangeChecks} and evaluating the where-clause predicate against the record.
 *
 * <p>
 * The metadata surfaced by the matched {@link ItemDef} (data type / length / mandatory / codelist
 * coded values &amp; codes / codelist C-code) is what the {@code vlm_*(varname())} expression
 * accessors read (the {@code Value Check against Define XML VLM} rule type).
 * </p>
 *
 * <h2>Semantics (grounded in {@code plans/done/PLAN-engine-vlm.md} §5.3)</h2>
 * <p>
 * The where-clause predicate — the range checks of a {@link WhereClauseDef} AND-ed, the
 * comparators, the missing, absent and blank cells, the numeric parse — is {@link ValueLevelMatch},
 * shared with the value-level reader below the engine ({@code cumba-datatable-cdisc}'s
 * {@code DefineValueLevel}); its class comment is the one statement of it. Around it, as there:
 * several {@link WhereClauseRef}s on one {@link ItemRef} are alternative <b>slices</b>, a logical
 * <b>OR</b> (Define-XML 2.1 section 5.3.9.2.1; 2.0 section 5.3.8.2); a {@code WhereClauseRef} the
 * define does not resolve, and a {@link WhereClauseDef} without a {@link RangeCheck} (2.1 section
 * 5.3.10.1 requires one), are no slice and are skipped, and an ItemRef left with none never
 * matches; when several {@link ItemRef}s match a record, the <b>first by {@code OrderNumber}</b>
 * (none sorts last, ties keep the define's order) is chosen.
 * </p>
 *
 * <h2>Compiled once (PLAN-vlm-matcher-shared VM-3 (a))</h2>
 * <p>
 * {@link #from(MetaDataVersion)} compiles every value list a column names, once: its ItemRefs in
 * order, each with its slices as {@link ValueLevelCheck}s and its {@link VlmMatch} built once; the
 * code-list collections of a match are built once per {@link CodeList} and shared by every match
 * naming it. A caller looks a column's {@link CompiledValueList} up once per run ({@link #lookup})
 * and per record only evaluates it ({@link #resolve(CompiledValueList, ValueLevelReader, int)}).
 * The heap is held for the run whether or not a {@code vlm_*} rule runs; a malformed model element
 * fails here, not on a record.
 * </p>
 *
 * <p>
 * The resolver is immutable and thread-safe after construction. Structural inconsistencies in the
 * define (dangling {@code WhereClauseRef} / {@code RangeCheck.ItemOID}, a where clause without a
 * range check, or an ItemRef with no where-clause) are collected once at
 * {@link #from(MetaDataVersion)} time and exposed via {@link #structuralWarnings()} for the
 * define-load diagnostic channel, one line per kind with its count and the first five subjects;
 * they never abort evaluation. A Define-XML 1.0 define has no where clauses by construction, so it
 * gets one line for the whole define instead (UT-C6-5, PLAN-databrowser-ui-test-campaign).
 * </p>
 */
public final class VlmResolver
{

    private static final String EXT_CODE_ID = "nci:ExtCodeID";

    /**
     * The metadata a matched value-level {@link ItemDef} contributes to the {@code vlm_*}
     * accessors.
     */
    public record VlmMatch(@Nullable String dataType, @Nullable Integer length,
            @Nullable String mandatory, List<String> codedValues, List<String> codedCodes,
            @Nullable String codelistCCode, Map<String, String> codeDecodeMap, boolean hasMethod,
            boolean hasComment, String originType)
    {

        /** Defensively copies the collection components so the record is genuinely immutable. */
        public VlmMatch
        {
            codedValues = List.copyOf(codedValues);
            codedCodes = List.copyOf(codedCodes);
            codeDecodeMap = Map.copyOf(codeDecodeMap);
        }
    }

    /** How many subjects one structural warning names before "and N more". */
    private static final int SHOWN_SUBJECTS = 5;

    /** domain-key (ItemGroupDef name and/or domain) -&gt; variable name -&gt; its compiled list. */
    private final Map<String, VarKeyed> valueListByVar;

    private final List<String> structuralWarnings;

    private VlmResolver(Map<String, VarKeyed> valueListByVar, List<String> structuralWarnings)
    {
        this.valueListByVar = valueListByVar;
        this.structuralWarnings = structuralWarnings;
    }

    /**
     * One value list compiled for evaluation: its ItemRefs in {@code OrderNumber} order. Immutable
     * and opaque; obtained from {@link #lookup} and evaluated by
     * {@link VlmResolver#resolve(CompiledValueList, ValueLevelReader, int)}.
     */
    public static final class CompiledValueList
    {

        private final CompiledRef[] refs;

        private CompiledValueList(List<CompiledRef> aRefs)
        {
            refs = aRefs.toArray(new CompiledRef[0]);
        }
    }


    /**
     * One value-level ItemRef, compiled: its {@code OrderNumber} ({@link Integer#MAX_VALUE} when
     * none), its slices (each the AND-ed checks of one where clause; OR-ed; empty when the ItemRef
     * can never match) and its match, built once.
     */
    record CompiledRef(int order, List<List<ValueLevelCheck>> slices, VlmMatch match)
    {

        /** Copies the slices. */
        CompiledRef
        {
            slices = List.copyOf(slices);
        }
    }

    /**
     * Builds a resolver from a parsed {@link MetaDataVersion}, or returns {@code null} when the
     * model carries no value-level metadata (no {@code ValueListDef}s) so callers can leave
     * {@code EvaluationContext.vlmResolver} unset (VLM rules then SKIP via the DEFINE provider
     * gate, exactly as when no Define-XML is supplied).
     */
    public static @Nullable VlmResolver from(@Nullable MetaDataVersion mdv)
    {
        if (mdv == null || mdv.getValueListDefs() == null || mdv.getValueListDefs().isEmpty())
        {
            return null;
        }
        Map<String, ItemDef> itemDefs = index(mdv.getItemDefs(), ItemDef::getOid);
        Map<String, WhereClauseDef> whereClauses = index(mdv.getWhereClauseDefs(),
                WhereClauseDef::getOid);
        Map<String, CodeList> codeLists = index(mdv.getCodeLists(), CodeList::getOid);
        Map<String, ValueListDef> valueLists = index(mdv.getValueListDefs(), ValueListDef::getOid);
        // the owner sets, before any list compiles (PLAN-bugfix-vlm-matcher-missing-ne 4.2); one
        // compiled list per (value list, domain), by identity: a list shared by the groups of one
        // domain is built once, a list shared across domains once per domain (its owner sets
        // differ); one set of code-list collections per CodeList OID, shared by every match
        ValueLevelOwners owners = owners(mdv.getItemGroupDefs(), itemDefs);
        IdentityHashMap<ValueListDef, Map<String, CompiledValueList>> compiled = new IdentityHashMap<>();
        Map<String, CodeListPayload> payloads = new LinkedHashMap<>();

        Map<String, VarKeyed> byVar = new LinkedHashMap<>();
        List<String> warnings = new ArrayList<>();
        if (mdv.getItemGroupDefs() != null)
        {
            for (ItemGroupDef igd : mdv.getItemGroupDefs())
            {
                if (igd.getItemRefs() == null)
                {
                    continue;
                }
                String domainKey = ValueLevelOwners.domainKey(group(igd));
                Map<String, CompiledValueList> vars = new LinkedHashMap<>();
                for (ItemRef ref : igd.getItemRefs())
                {
                    ItemDef def = itemDefs.get(ref.getItemOID());
                    if (def == null || def.getValueListRef() == null || def.getName() == null)
                    {
                        continue;
                    }
                    String listOid = def.getValueListRef().getValueListOID();
                    ValueListDef vl = valueLists.get(listOid);
                    if (vl != null)
                    {
                        vars.put(def.getName(),
                                compiled.computeIfAbsent(vl, _ -> new LinkedHashMap<>())
                                        .computeIfAbsent(domainKey,
                                                k -> new Compiler(itemDefs, whereClauses, codeLists,
                                                        payloads, owners, listOid, k).compile(vl)));
                    }
                }
                if (!vars.isEmpty())
                {
                    putDomainKey(byVar, igd.getName(), vars);
                    putDomainKey(byVar, igd.getDomain(), vars);
                }
            }
        }
        if (isDefine10(mdv))
        {
            // a 1.0 ValueListDef has no WhereClauseRef by construction: one line for the define,
            // not a "can never match a record" warning per ItemRef
            warnings.add(define10Note(valueLists.values()));
        }
        else
        {
            validateStructure(valueLists.values(), whereClauses, itemDefs, warnings);
        }
        return new VlmResolver(byVar, List.copyOf(warnings));
    }


    /**
     * Resolves the value-level metadata applicable to a record of {@code variable} in
     * {@code domain}.
     *
     * @param domain
     *            the dataset name / domain being evaluated
     * @param variable
     *            the target variable (e.g. {@code LBSTRESC})
     * @param reader
     *            reads the record's cell of a where-clause variable ({@link ValueLevelReader})
     * @param row
     *            the record's row
     * @return the matched value-level metadata, or {@code null} when no where-clause matches (⇒ the
     *         {@code vlm_*} accessor yields {@code null} ⇒ the predicate does not fire)
     */
    public @Nullable VlmMatch resolve(@Nullable String domain, @Nullable String variable,
            ValueLevelReader reader, int row)
    {
        return resolve(lookup(domain, variable), reader, row);
    }


    /**
     * The compiled value list of a column. It does not depend on the record, so a caller looks it
     * up once per run and evaluates it per record with
     * {@link #resolve(CompiledValueList, ValueLevelReader, int)}.
     *
     * @param domain
     *            the dataset name / domain being evaluated
     * @param variable
     *            the target variable (e.g. {@code LBSTRESC}), probed by its exact spelling, else by
     *            the first declared case-insensitive one
     * @return the compiled list, or {@code null} when the column has no value list
     */
    public @Nullable CompiledValueList lookup(@Nullable String domain, @Nullable String variable)
    {
        if (domain == null || variable == null)
        {
            return null;
        }
        VarKeyed vars = valueListByVar.get(domain);
        return vars == null ? null : vars.get(variable);
    }


    /**
     * The value-level metadata of the first ItemRef of a compiled list any of whose slices holds
     * for the record.
     *
     * @param list
     *            the compiled list ({@link #lookup}), or {@code null}
     * @param reader
     *            reads the record's cell of a where-clause variable ({@link ValueLevelReader}; it
     *            allocates nothing, so neither does a resolve)
     * @param row
     *            the record's row
     * @return the match, or {@code null} when none holds (or {@code list} is {@code null})
     */
    public static @Nullable VlmMatch resolve(@Nullable CompiledValueList list,
            ValueLevelReader reader, int row)
    {
        if (list == null)
        {
            return null;
        }
        for (CompiledRef ref : list.refs)
        {
            List<List<ValueLevelCheck>> slices = ref.slices();
            for (int i = 0, n = slices.size(); i < n; i++)
            {
                if (ValueLevelMatch.holds(slices.get(i), reader, row))
                {
                    return ref.match();
                }
            }
        }
        return null;
    }


    /**
     * The compiled ItemRefs of a column, in order (PLAN-vlm-matcher-shared arm B compares them with
     * the reader below the engine).
     */
    List<CompiledRef> compiled(@Nullable String domain, @Nullable String variable)
    {
        CompiledValueList list = lookup(domain, variable);
        return list == null ? List.of() : List.of(list.refs);
    }


    /**
     * The structural-integrity warnings discovered at construction (dangling refs, missing
     * clauses): one line per kind, with its count and the first five subjects. For a Define-XML 1.0
     * define, the one line saying that its value-level metadata has no where clauses. Diagnostics
     * only: nothing reads them into a rule result.
     */
    public List<String> structuralWarnings()
    {
        return structuralWarnings;
    }


    /** Whether a where clause states a condition: Define-XML requires at least one RangeCheck. */
    private static boolean isSlice(WhereClauseDef wc)
    {
        return wc.getRangeChecks() != null && !wc.getRangeChecks().isEmpty();
    }

    /** The code-list collections of a match, built once per {@link CodeList}, immutable. */
    private record CodeListPayload(List<String> codedValues, List<String> codedCodes,
            Map<String, String> codeDecodeMap, @Nullable String cCode)
    {

        static CodeListPayload of(CodeList cl)
        {
            // qualified: the record's own accessors shadow the outer helpers of the same name
            return new CodeListPayload(List.copyOf(VlmResolver.codedValues(cl)),
                    List.copyOf(VlmResolver.codedCodes(cl)),
                    Map.copyOf(VlmResolver.codeDecodeMap(cl)), extCodeId(cl));
        }
    }


    /** Compiles the value lists of one {@link MetaDataVersion} (used by {@link #from} only). */
    private record Compiler(Map<String, ItemDef> itemDefs, Map<String, WhereClauseDef> whereClauses,
            Map<String, CodeList> codeLists, Map<String, CodeListPayload> payloads,
            ValueLevelOwners owners, String list, String domainKey)
    {

        CompiledValueList compile(ValueListDef vl)
        {
            if (vl.getItemRefs() == null)
            {
                return new CompiledValueList(List.of());
            }
            List<ItemRef> refs = new ArrayList<>(vl.getItemRefs());
            // stable: equal order numbers keep the define's order
            refs.sort(Comparator.comparingInt(VlmResolver::orderOf));
            List<CompiledRef> out = new ArrayList<>(refs.size());
            for (ItemRef ref : refs)
            {
                out.add(new CompiledRef(orderOf(ref), slices(ref), toMatch(ref)));
            }
            return new CompiledValueList(out);
        }


        /**
         * The slices of an ItemRef, one per where clause the define has that states a condition,
         * each its range checks in order: the variable is the condition ItemDef's name
         * ({@code null} when the ItemOID does not resolve or the ItemDef has no name), the
         * comparator as stated ({@code ""} for none), the check values with text.
         */
        private List<List<ValueLevelCheck>> slices(ItemRef ref)
        {
            if (ref.getWhereClauseRefs() == null)
            {
                return List.of();
            }
            List<List<ValueLevelCheck>> out = new ArrayList<>(ref.getWhereClauseRefs().size());
            for (WhereClauseRef wcr : ref.getWhereClauseRefs())
            {
                WhereClauseDef wc = whereClauses.get(wcr.getWhereClauseOID());
                if (wc == null || !isSlice(wc))
                {
                    continue;
                }
                List<ValueLevelCheck> checks = new ArrayList<>(wc.getRangeChecks().size());
                for (RangeCheck rc : wc.getRangeChecks())
                {
                    ItemDef condVar = itemDefs.get(rc.getItemOID());
                    String comparator = rc.getComparator();
                    checks.add(new ValueLevelCheck(variable(rc.getItemOID(), condVar),
                            comparator == null ? "" : comparator, values(rc.getCheckValues())));
                }
                out.add(List.copyOf(checks));
            }
            return out;
        }


        /**
         * The variable a check reads for this (list, domain): own plain, another dataset's
         * qualified ({@link ValueLevelOwners#variable}), {@code null} when unresolved.
         */
        private @Nullable String variable(@Nullable String itemOid, @Nullable ItemDef def)
        {
            String name = def == null ? null : def.getName();
            return itemOid == null ? name : owners.variable(list, domainKey, itemOid, name);
        }


        private VlmMatch toMatch(ItemRef ref)
        {
            ItemDef vd = itemDefs.get(ref.getItemOID());
            String dataType = vd == null ? null : vd.getDataType();
            Integer length = vd == null ? null : vd.getLength();
            CodeList cl = vd != null && vd.getCodeListRef() != null
                    ? codeLists.get(vd.getCodeListRef().getCodeListOID())
                    : null;
            CodeListPayload codes = cl == null ? null
                    : payloads.computeIfAbsent(cl.getOid(), _ -> CodeListPayload.of(cl));
            // runbook W1b DV (PLAN-engine-gap-define-vlm-method §4.1): the value-level ItemRef's
            // MethodOID, the value-level ItemDef's CommentOID (read as var_has_comment reads it)
            // and its origin type under the one variable-level rule
            // (OdmDefineXMLProvider.originType: def:Origin/@Type, else the v1.0 @Origin, else "")
            boolean hasMethod = ref.getMethodOID() != null;
            boolean hasComment = vd != null && vd.getCommentOID() != null;
            String originType = vd == null ? "" : OdmDefineXMLProvider.originType(vd);
            return codes == null
                    ? new VlmMatch(dataType, length, ref.getMandatory(), List.of(), List.of(), null,
                            Map.of(), hasMethod, hasComment, originType)
                    : new VlmMatch(dataType, length, ref.getMandatory(), codes.codedValues(),
                            codes.codedCodes(), codes.cCode(), codes.codeDecodeMap(), hasMethod,
                            hasComment, originType);
        }
    }

    /** The owner-set index of a define's groups (the pre-pass of section 4.2). */
    private static ValueLevelOwners owners(@Nullable List<ItemGroupDef> groups,
            Map<String, ItemDef> itemDefs)
    {
        List<ValueLevelOwners.Group> out = new ArrayList<>();
        if (groups != null)
        {
            for (ItemGroupDef igd : groups)
            {
                out.add(group(igd));
            }
        }
        return ValueLevelOwners.of(out, oid ->
        {
            ItemDef d = itemDefs.get(oid);
            return d != null && d.getValueListRef() != null ? d.getValueListRef().getValueListOID()
                    : null;
        });
    }


    private static ValueLevelOwners.Group group(ItemGroupDef igd)
    {
        List<String> oids = new ArrayList<>();
        if (igd.getItemRefs() != null)
        {
            for (ItemRef r : igd.getItemRefs())
            {
                if (r.getItemOID() != null)
                {
                    oids.add(r.getItemOID());
                }
            }
        }
        return new ValueLevelOwners.Group(igd.getName(), igd.getDomain(), oids);
    }


    private static int orderOf(ItemRef ref)
    {
        return ref.getOrderNumber() == null ? Integer.MAX_VALUE : ref.getOrderNumber();
    }


    /**
     * The value-level codelist's coded value → decode mapping, built from {@code CodeListItem}s
     * only (each carries both a {@code CodedValue} and a {@code Decode}) so the pair is always
     * aligned — the source for the CT2003/CT2006 code/decode pairing check.
     */
    private static Map<String, String> codeDecodeMap(CodeList cl)
    {
        // Fix #123: shared with OdmDefineXMLProvider's variable-level reading so the value-level
        // and variable-level code/decode expectations can never drift apart.
        return CodeListDecodes.codeDecodeMap(cl);
    }


    private static List<String> values(@Nullable List<CheckValue> checkValues)
    {
        if (checkValues == null)
        {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (CheckValue cv : checkValues)
        {
            // a text-less <CheckValue/> parses to null: the define's spelling of "no value", kept
            // as "" (ruling BF-Q2; the CDISC MSG define pairs DSSCAT NE <blank> with EQ <blank>)
            String v = cv.getValue();
            out.add(v != null ? v : "");
        }
        return out;
    }


    /**
     * The value-level codelist's coded values. An item without a {@code CodedValue}, or with a
     * blank one, names no term and is skipped (register {@code NNL §1};
     * {@code PLAN-no-null-list-elements} review round 2, MEDIUM-1), exactly as
     * {@code OdmDefineXMLProvider}'s variable-level read skips it.
     */
    private static List<String> codedValues(CodeList cl)
    {
        List<String> out = new ArrayList<>();
        if (cl.getCodeListItems() != null)
        {
            for (CodeListItem it : cl.getCodeListItems())
            {
                String coded = it.getCodedValue();
                if (coded != null && !coded.isBlank())
                {
                    out.add(coded);
                }
            }
        }
        if (cl.getEnumeratedItems() != null)
        {
            for (EnumeratedItem it : cl.getEnumeratedItems())
            {
                String coded = it.getCodedValue();
                if (coded != null && !coded.isBlank())
                {
                    out.add(coded);
                }
            }
        }
        return out;
    }


    private static List<String> codedCodes(CodeList cl)
    {
        List<String> codes = new ArrayList<>();
        if (cl.getCodeListItems() != null)
        {
            for (CodeListItem it : cl.getCodeListItems())
            {
                addAliasNames(codes, it.getAliases());
            }
        }
        if (cl.getEnumeratedItems() != null)
        {
            for (EnumeratedItem it : cl.getEnumeratedItems())
            {
                addAliasNames(codes, it.getAliases());
            }
        }
        return codes;
    }


    private static void addAliasNames(List<String> codes, @Nullable List<Alias> aliases)
    {
        if (aliases != null)
        {
            for (Alias a : aliases)
            {
                if (a.getName() != null)
                {
                    codes.add(a.getName());
                }
            }
        }
    }


    private static @Nullable String extCodeId(CodeList cl)
    {
        if (cl.getAliases() == null)
        {
            return null;
        }
        for (Alias a : cl.getAliases())
        {
            if (EXT_CODE_ID.equals(a.getContext()))
            {
                return a.getName();
            }
        }
        return null;
    }


    private static <T> Map<String, T> index(@Nullable List<T> items, Function<T, String> key)
    {
        Map<String, T> out = new LinkedHashMap<>();
        if (items != null)
        {
            for (T item : items)
            {
                String k = key.apply(item);
                if (k != null)
                {
                    out.put(k, item);
                }
            }
        }
        return out;
    }


    private static void putDomainKey(Map<String, VarKeyed> byVar, @Nullable String domainKey,
            Map<String, CompiledValueList> vars)
    {
        if (domainKey != null)
        {
            byVar.computeIfAbsent(domainKey, _ -> new VarKeyed()).putAll(vars);
        }
    }

    /**
     * A domain's compiled value lists by variable NAME. resolve() is probed with the dataset's own
     * column spelling (register CIT §1), so a lowercase {@code lbstresc} reads {@code LBSTRESC}'s
     * ValueListDef. When two ItemDefs differ only in case, an exact spelling wins, and otherwise
     * the FIRST declared spelling — the rule {@code DefineXmlMetadataProvider.getVariableMetadata}
     * and {@code ExprCompiler.resolveDecodePartner} follow too. The exact map keeps its own
     * semantics (a later ItemGroupDef of the same domain key replaces an identically spelled
     * entry).
     */
    private static final class VarKeyed
    {

        private final Map<String, CompiledValueList> exact = new LinkedHashMap<>();

        private final Map<String, String> firstSpelling = new TreeMap<>(
                String.CASE_INSENSITIVE_ORDER);

        void putAll(Map<String, CompiledValueList> vars)
        {
            vars.forEach((name, vl) ->
            {
                exact.put(name, vl);
                firstSpelling.putIfAbsent(name, name);
            });
        }


        @Nullable
        CompiledValueList get(String name)
        {
            CompiledValueList vl = exact.get(name);
            if (vl != null)
            {
                return vl;
            }
            String spelling = firstSpelling.get(name);
            return spelling == null ? null : exact.get(spelling);
        }
    }

    /** Whether the define is a Define-XML 1.0 one ({@code def:DefineVersion} 1.x). */
    private static boolean isDefine10(MetaDataVersion mdv)
    {
        String version = mdv.getDefineVersion();
        return version != null && ("1".equals(version) || version.startsWith("1."));
    }


    /** The one line for a Define-XML 1.0 define: its value lists and their items, counted. */
    private static String define10Note(Collection<ValueListDef> valueLists)
    {
        int items = 0;
        for (ValueListDef vl : valueLists)
        {
            items += vl.getItemRefs() == null ? 0 : vl.getItemRefs().size();
        }
        // StudyValidationService logs it after "Define-XML value-level metadata: "
        return "Define-XML 1.0 defines no where clauses ("
                + counted(valueLists.size(), "value list", "value lists") + ", "
                + counted(items, "item", "items") + "); vlm_* reads find no entry";
    }


    private static void validateStructure(Iterable<ValueListDef> valueLists,
            Map<String, WhereClauseDef> whereClauses, Map<String, ItemDef> itemDefs,
            List<String> warnings)
    {
        // one subject set per kind, each in define order and without repeats
        Set<String> noWhere = new LinkedHashSet<>();
        Set<String> danglingWhere = new LinkedHashSet<>();
        Set<String> noRange = new LinkedHashSet<>();
        Set<String> danglingRange = new LinkedHashSet<>();
        for (ValueListDef vl : valueLists)
        {
            if (vl.getItemRefs() == null)
            {
                continue;
            }
            for (ItemRef ref : vl.getItemRefs())
            {
                if (ref.getWhereClauseRefs() == null || ref.getWhereClauseRefs().isEmpty())
                {
                    noWhere.add("ValueListDef " + vl.getOid() + " ItemRef " + ref.getItemOID());
                    continue;
                }
                for (WhereClauseRef wcr : ref.getWhereClauseRefs())
                {
                    WhereClauseDef wc = whereClauses.get(wcr.getWhereClauseOID());
                    if (wc == null)
                    {
                        danglingWhere
                                .add(wcr.getWhereClauseOID() + " in ValueListDef " + vl.getOid());
                    }
                    else if (!isSlice(wc))
                    {
                        noRange.add(String.valueOf(wc.getOid()));
                    }
                    else
                    {
                        for (RangeCheck rc : wc.getRangeChecks())
                        {
                            if (!itemDefs.containsKey(rc.getItemOID()))
                            {
                                danglingRange
                                        .add(rc.getItemOID() + " in WhereClauseDef " + wc.getOid());
                            }
                        }
                    }
                }
            }
        }
        summarise(warnings, noWhere,
                "no WhereClauseRef on " + counted(noWhere.size(), "ItemRef", "ItemRefs")
                        + "; such an ItemRef can never match a record");
        summarise(warnings, danglingWhere, counted(danglingWhere.size(), "dangling WhereClauseRef",
                "dangling WhereClauseRefs"));
        summarise(warnings, noRange,
                "no RangeCheck in " + counted(noRange.size(), "WhereClauseDef", "WhereClauseDefs")
                        + "; such a clause selects no record");
        summarise(warnings, danglingRange, counted(danglingRange.size(),
                "dangling RangeCheck ItemOID", "dangling RangeCheck ItemOIDs"));
    }


    /**
     * Adds one warning for a kind: its head, then the first five subjects and how many more there
     * are. Nothing when the kind has no subject.
     */
    private static void summarise(List<String> warnings, Set<String> subjects, String head)
    {
        if (subjects.isEmpty())
        {
            return;
        }
        StringBuilder line = new StringBuilder(head).append(": ");
        int shown = 0;
        for (String subject : subjects)
        {
            if (shown == SHOWN_SUBJECTS)
            {
                break;
            }
            if (shown > 0)
            {
                line.append(", ");
            }
            line.append(subject);
            shown++;
        }
        if (subjects.size() > shown)
        {
            line.append(" and ").append(subjects.size() - shown).append(" more");
        }
        warnings.add(line.toString());
    }


    private static String counted(int count, String one, String many)
    {
        return count + " " + (count == 1 ? one : many);
    }

}
