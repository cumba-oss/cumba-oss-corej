package net.cumba.corej.core.metadata;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
 * <ul>
 * <li>A {@link WhereClauseDef} with multiple {@link RangeCheck}s is a logical <b>AND</b> — every
 * range check must hold (this matches the Define-XML model; the Python reference engine is patched
 * to the same behaviour, previously reading {@code RangeCheck[0]} only).</li>
 * <li>Comparators: {@code EQ, NE, IN, NOTIN} (string membership) and {@code LT, LE, GT, GE}
 * (numeric-aware, falling back to lexical compare for non-numeric operands).</li>
 * <li>Several {@link WhereClauseRef}s on one {@link ItemRef} are alternative <b>slices</b>, a
 * logical <b>OR</b> (Define-XML 2.1 section 5.3.9.2.1: they "are interpreted as a logical OR";
 * section 4.5.1; 2.0 section 5.3.8.2: the value list "applies for multiple Slices"): the ItemRef
 * matches a record when any of its where clauses holds. A {@code WhereClauseRef} the define does
 * not resolve, and a {@link WhereClauseDef} without a {@link RangeCheck} (2.1 section 5.3.10.1
 * requires one), are no slice and are skipped; an ItemRef left with no slice never matches. This is
 * the reading of {@code cumba-datatable-cdisc}'s {@code DefineValueLevel}.</li>
 * <li>When more than one {@link ItemRef} matches a record, the <b>first by {@code OrderNumber}</b>
 * is chosen (well-formed defines have mutually-exclusive where-clauses), whichever of its slices
 * holds.</li>
 * <li>A {@code null} record cell never satisfies a range check.</li>
 * </ul>
 *
 * <p>
 * The resolver is immutable and thread-safe after construction. Structural inconsistencies in the
 * define (dangling {@code WhereClauseRef} / {@code RangeCheck.ItemOID}, a where clause without a
 * range check, or an ItemRef with no where-clause) are collected once at
 * {@link #from(MetaDataVersion)} time and exposed via {@link #structuralWarnings()} for the
 * define-load diagnostic channel; they never abort evaluation.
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

    private final Map<String, ItemDef> itemDefsByOid;

    private final Map<String, WhereClauseDef> whereClausesByOid;

    private final Map<String, CodeList> codeListsByOid;

    /** domain-key (ItemGroupDef name and/or domain) -&gt; variable name -&gt; its ValueListDef. */
    private final Map<String, VarKeyed> valueListByVar;

    private final List<String> structuralWarnings;

    private VlmResolver(Map<String, ItemDef> itemDefsByOid,
            Map<String, WhereClauseDef> whereClausesByOid, Map<String, CodeList> codeListsByOid,
            Map<String, VarKeyed> valueListByVar, List<String> structuralWarnings)
    {
        this.itemDefsByOid = itemDefsByOid;
        this.whereClausesByOid = whereClausesByOid;
        this.codeListsByOid = codeListsByOid;
        this.valueListByVar = valueListByVar;
        this.structuralWarnings = structuralWarnings;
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
                Map<String, ValueListDef> vars = new LinkedHashMap<>();
                for (ItemRef ref : igd.getItemRefs())
                {
                    ItemDef def = itemDefs.get(ref.getItemOID());
                    if (def == null || def.getValueListRef() == null || def.getName() == null)
                    {
                        continue;
                    }
                    ValueListDef vl = valueLists.get(def.getValueListRef().getValueListOID());
                    if (vl != null)
                    {
                        vars.put(def.getName(), vl);
                    }
                }
                if (!vars.isEmpty())
                {
                    putDomainKey(byVar, igd.getName(), vars);
                    putDomainKey(byVar, igd.getDomain(), vars);
                }
            }
        }
        validateStructure(valueLists.values(), whereClauses, itemDefs, warnings);
        return new VlmResolver(itemDefs, whereClauses, codeLists, byVar, List.copyOf(warnings));
    }


    /**
     * Resolves the value-level metadata applicable to a record of {@code variable} in
     * {@code domain}.
     *
     * @param domain
     *            the dataset name / domain being evaluated
     * @param variable
     *            the target variable (e.g. {@code LBSTRESC})
     * @param cell
     *            reads the record's value of an arbitrary variable name (the where-clause
     *            operands); returns {@code null} for an absent column
     * @return the matched value-level metadata, or {@code null} when no where-clause matches (⇒ the
     *         {@code vlm_*} accessor yields {@code null} ⇒ the predicate does not fire)
     */
    public @Nullable VlmMatch resolve(@Nullable String domain, @Nullable String variable,
            Function<String, @Nullable String> cell)
    {
        if (domain == null || variable == null)
        {
            return null;
        }
        VarKeyed vars = valueListByVar.get(domain);
        ValueListDef vl = vars == null ? null : vars.get(variable);
        if (vl == null || vl.getItemRefs() == null)
        {
            return null;
        }
        return vl.getItemRefs().stream()
                .sorted(Comparator.comparingInt(
                        r -> r.getOrderNumber() == null ? Integer.MAX_VALUE : r.getOrderNumber()))
                .filter(ref -> matches(ref, cell)).findFirst().map(this::toMatch).orElse(null);
    }


    /**
     * The structural-integrity warnings discovered at construction (dangling refs, missing
     * clauses).
     */
    public List<String> structuralWarnings()
    {
        return structuralWarnings;
    }


    /**
     * Whether a record falls in one of the ItemRef's slices: its where clauses are OR-ed, each one
     * the AND of its range checks. A where clause the define lacks, or one without a range check,
     * is no slice and is skipped; an ItemRef left with none never matches.
     */
    private boolean matches(ItemRef ref, Function<String, @Nullable String> cell)
    {
        if (ref.getWhereClauseRefs() == null)
        {
            return false;
        }
        for (WhereClauseRef wcr : ref.getWhereClauseRefs())
        {
            WhereClauseDef wc = whereClausesByOid.get(wcr.getWhereClauseOID());
            if (wc != null && isSlice(wc) && holds(wc, cell))
            {
                return true;
            }
        }
        return false;
    }


    /** Whether a where clause states a condition: Define-XML requires at least one RangeCheck. */
    private static boolean isSlice(WhereClauseDef wc)
    {
        return wc.getRangeChecks() != null && !wc.getRangeChecks().isEmpty();
    }


    /** Whether every range check of {@code wc} holds for the record. */
    private boolean holds(WhereClauseDef wc, Function<String, @Nullable String> cell)
    {
        for (RangeCheck rc : wc.getRangeChecks())
        {
            ItemDef condVar = itemDefsByOid.get(rc.getItemOID());
            String col = condVar == null ? null : condVar.getName();
            String actual = col == null ? null : cell.apply(col);
            if (!compare(rc.getComparator(), actual, values(rc.getCheckValues())))
            {
                return false;
            }
        }
        return true;
    }


    private VlmMatch toMatch(ItemRef ref)
    {
        ItemDef vd = itemDefsByOid.get(ref.getItemOID());
        String dataType = vd == null ? null : vd.getDataType();
        Integer length = vd == null ? null : vd.getLength();
        List<String> codedValues = List.of();
        List<String> codedCodes = List.of();
        Map<String, String> codeDecodeMap = Map.of();
        String cCode = null;
        CodeList cl = vd != null && vd.getCodeListRef() != null
                ? codeListsByOid.get(vd.getCodeListRef().getCodeListOID())
                : null;
        if (cl != null)
        {
            codedValues = codedValues(cl);
            codedCodes = codedCodes(cl);
            codeDecodeMap = codeDecodeMap(cl);
            cCode = extCodeId(cl);
        }
        // runbook W1b DV (PLAN-engine-gap-define-vlm-method §4.1): the value-level ItemRef's
        // MethodOID, the value-level ItemDef's CommentOID (read as var_has_comment reads it) and
        // its origin type under the one variable-level rule (OdmDefineXMLProvider.originType:
        // def:Origin/@Type, else the v1.0 @Origin, else "")
        boolean hasMethod = ref.getMethodOID() != null;
        boolean hasComment = vd != null && vd.getCommentOID() != null;
        String originType = vd == null ? "" : OdmDefineXMLProvider.originType(vd);
        return new VlmMatch(dataType, length, ref.getMandatory(), codedValues, codedCodes, cCode,
                codeDecodeMap, hasMethod, hasComment, originType);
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


    private static boolean compare(@Nullable String comparator, @Nullable String actual,
            List<String> checkValues)
    {
        if (actual == null || comparator == null)
        {
            return false;
        }
        return switch (comparator.trim().toUpperCase(Locale.ROOT))
        {
        case "EQ" -> !checkValues.isEmpty() && actual.equals(checkValues.get(0));
        case "NE" -> !checkValues.isEmpty() && !actual.equals(checkValues.get(0));
        case "IN" -> checkValues.contains(actual);
        case "NOTIN" -> !checkValues.contains(actual);
        // An ordering comparator with no bound (a structurally-broken RangeCheck) never matches,
        // and a blank cell satisfies none (C125, owner 2026-10-23 (a)): it is no value to order —
        // it used to sort before every bound and match every LT / LE. The equality family above
        // compares it as "" like any value.
        case "LT" -> ordered(actual, checkValues) && numericAware(actual, checkValues) < 0;
        case "LE" -> ordered(actual, checkValues) && numericAware(actual, checkValues) <= 0;
        case "GT" -> ordered(actual, checkValues) && numericAware(actual, checkValues) > 0;
        case "GE" -> ordered(actual, checkValues) && numericAware(actual, checkValues) >= 0;
        default -> false;
        };
    }


    /**
     * Whether an ordering RangeCheck can judge {@code actual}: a bound exists and the cell is no
     * blank.
     */
    private static boolean ordered(String actual, List<String> checkValues)
    {
        return !checkValues.isEmpty() && !actual.isBlank();
    }


    /**
     * Compares {@code actual} to the first check value numerically when both parse, else lexically.
     * The caller guards against an empty {@code checkValues}.
     */
    private static int numericAware(String actual, List<String> checkValues)
    {
        String bound = checkValues.get(0);
        Double a = parseDouble(actual);
        Double b = parseDouble(bound);
        if (a != null && b != null)
        {
            return Double.compare(a, b);
        }
        return actual.compareTo(bound);
    }


    private static @Nullable Double parseDouble(@Nullable String s)
    {
        if (s == null || s.isBlank())
        {
            return null;
        }
        try
        {
            return Double.valueOf(s.trim());
        }
        catch (NumberFormatException _)
        {
            return null;
        }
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
            if (cv.getValue() != null)
            {
                out.add(cv.getValue());
            }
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
            Map<String, ValueListDef> vars)
    {
        if (domainKey != null)
        {
            byVar.computeIfAbsent(domainKey, _ -> new VarKeyed()).putAll(vars);
        }
    }

    /**
     * A domain's value-list definitions by variable NAME. resolve() is probed with the dataset's
     * own column spelling (register CIT §1), so a lowercase {@code lbstresc} reads
     * {@code LBSTRESC}'s ValueListDef. When two ItemDefs differ only in case, an exact spelling
     * wins, and otherwise the FIRST declared spelling — the rule
     * {@code DefineXmlMetadataProvider.getVariableMetadata} and
     * {@code ExprCompiler.resolveDecodePartner} follow too. The exact map keeps its own semantics
     * (a later ItemGroupDef of the same domain key replaces an identically spelled entry).
     */
    private static final class VarKeyed
    {

        private final Map<String, ValueListDef> exact = new LinkedHashMap<>();

        private final Map<String, String> firstSpelling = new TreeMap<>(
                String.CASE_INSENSITIVE_ORDER);

        void putAll(Map<String, ValueListDef> vars)
        {
            vars.forEach((name, vl) ->
            {
                exact.put(name, vl);
                firstSpelling.putIfAbsent(name, name);
            });
        }


        @Nullable
        ValueListDef get(String name)
        {
            ValueListDef vl = exact.get(name);
            if (vl != null)
            {
                return vl;
            }
            String spelling = firstSpelling.get(name);
            return spelling == null ? null : exact.get(spelling);
        }
    }

    private static void validateStructure(Iterable<ValueListDef> valueLists,
            Map<String, WhereClauseDef> whereClauses, Map<String, ItemDef> itemDefs,
            List<String> warnings)
    {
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
                    warnings.add("ValueListDef " + vl.getOid() + " ItemRef " + ref.getItemOID()
                            + " has no WhereClauseRef; it can never match a record");
                    continue;
                }
                for (WhereClauseRef wcr : ref.getWhereClauseRefs())
                {
                    WhereClauseDef wc = whereClauses.get(wcr.getWhereClauseOID());
                    if (wc == null)
                    {
                        warnings.add("dangling WhereClauseRef " + wcr.getWhereClauseOID()
                                + " in ValueListDef " + vl.getOid());
                        continue;
                    }
                    if (!isSlice(wc))
                    {
                        warnings.add("WhereClauseDef " + wc.getOid()
                                + " has no RangeCheck; it selects no record");
                        continue;
                    }
                    for (RangeCheck rc : wc.getRangeChecks())
                    {
                        if (!itemDefs.containsKey(rc.getItemOID()))
                        {
                            warnings.add("dangling RangeCheck ItemOID " + rc.getItemOID()
                                    + " in WhereClauseDef " + wc.getOid());
                        }
                    }
                }
            }
        }
    }

}
